package cn.iocoder.yudao.module.channel.service.evolution;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.service.file.ChannelFileHelper;
import cn.iocoder.yudao.module.channel.framework.oauth.ChannelOAuthProperties;
import cn.iocoder.yudao.module.channel.service.whatsapp.ChannelWhatsAppService;
import cn.iocoder.yudao.module.channel.service.whatsapp.WaGraphClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_API_FAIL;

/**
 * WhatsApp 扫码接入（Evolution API，WhatsApp 网页版协议），与原网站「WhatsApp」渠道的接入方式一致：
 * 客户输入手机号拿到 8 位配对码，在手机 WhatsApp「关联设备 → 改用电话号码关联」输入；或切换为二维码，用手机扫码。
 * <p>
 * 流程：建 Evolution 实例（名称 cgch-{租户}-{成员}-{随机}，待绑定信息存 Redis）→ 前端轮询二维码 / 配对码 →
 * 手机确认后 Evolution 推送 connection.update（state=open）或轮询时查到已连接 → 建立渠道账号。
 * 之后客户消息、手机端发出的消息、发送状态由 Evolution 推送过来，转换成 Meta 消息结构后复用 WhatsApp 的入库、AI 回复与线索建档。
 */
@Service
@Slf4j
public class ChannelEvolutionService {

    public static final String WEBHOOK_PATH = "/admin-api/channel/evolution/webhook";
    private static final String NAME_PREFIX = "cgch-";
    private static final String PENDING_KEY = "cgch:evo:pending:";
    private static final Duration PENDING_TTL = Duration.ofMinutes(20);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Resource
    private ChannelOAuthProperties channelOAuthProperties;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private ChannelWaAccountMapper accountMapper;
    @Resource
    private ChannelWaConversationMapper conversationMapper;
    @Resource
    private ChannelFileHelper fileHelper;
    @Resource
    @Lazy
    private ChannelWhatsAppService whatsAppService;
    @Resource
    private ChannelEvolutionProxyService proxyService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.realtime.ChannelRealtimeService channelRealtimeService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantGuard channelTenantGuard;

    private ChannelOAuthProperties.Evolution cfg() {
        return channelOAuthProperties.getEvolution();
    }

    public boolean enabled() {
        return cfg().configured();
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw exception(AI_LLM_FAIL, "WhatsApp 扫码接入还没有开通，请联系管理员");
        }
    }

    private String webhookUrl() {
        String base = StrUtil.blankToDefault(StrUtil.trim(cfg().getWebhookBase()), channelOAuthProperties.getRedirectBase());
        return StrUtil.removeSuffix(base, "/") + WEBHOOK_PATH;
    }

    // ==================== 待绑定 ====================

    /** 待绑定：建实例时记下租户、成员、推送校验令牌、实例令牌；重新扫码时带上原账号编号 */
    record Pending(Long tenantId, Long userId, String token, String hash, Long accountId) {
    }

    private void savePending(String name, Pending p) {
        ObjectNode n = JSON.createObjectNode().put("tenantId", p.tenantId()).put("userId", p.userId())
                .put("token", p.token()).put("hash", p.hash());
        if (p.accountId() != null) {
            n.put("accountId", p.accountId());
        }
        stringRedisTemplate.opsForValue().set(PENDING_KEY + name, n.toString(), PENDING_TTL);
    }

    private Pending pending(String name) {
        String s = stringRedisTemplate.opsForValue().get(PENDING_KEY + name);
        if (StrUtil.isBlank(s)) {
            return null;
        }
        try {
            JsonNode n = JSON.readTree(s);
            return new Pending(n.path("tenantId").asLong(), n.path("userId").asLong(), n.path("token").asText(null),
                    n.path("hash").asText(null), n.hasNonNull("accountId") ? n.path("accountId").asLong() : null);
        } catch (Exception e) {
            return null;
        }
    }

    private String sessionPrefix(Long userId) {
        return NAME_PREFIX + TenantContextHolder.getRequiredTenantId() + "-" + userId + "-";
    }

    // ==================== 扫码 / 配对码 ====================

    /**
     * 连接进度。status：connecting 等待手机确认（附二维码或配对码）；open 已连接；expired 已失效（需重新开始）
     */
    public record Session(String session, String status, String qr, String pairingCode, Long accountId, String displayPhone) {
        static Session expired(String session) {
            return new Session(session, "expired", null, null, null, null);
        }
    }

    /**
     * 开始连接
     *
     * @param number    手机号（含国家码，纯数字）：填了返回配对码，不填返回二维码
     * @param accountId 重新扫码时原账号编号（连接后沿用原账号与会话）
     */
    public Session start(Long userId, String number, Long accountId) {
        requireEnabled();
        String phone = StrUtil.isBlank(number) ? null : EvolutionClient.digits(number);
        if (phone != null && (phone.length() < 8 || phone.length() > 15)) {
            throw exception(AI_LLM_FAIL, "请输入正确的手机号（含国家码）");
        }
        if (accountId != null) {
            ChannelWaAccountDO a = whatsAppService.validateAccount(userId, accountId);
            if (!a.isEvolution()) {
                throw exception(AI_LLM_FAIL, "这个账号不是扫码接入的");
            }
        }
        String name = sessionPrefix(userId) + IdUtil.fastSimpleUUID().substring(0, 10);
        String token = IdUtil.fastSimpleUUID();
        try {
            EvolutionClient.Created c = EvolutionClient.createInstance(cfg(), name, phone, webhookUrl(), token);
            // 先设置这家客户的出口代理，再让手机扫码：否则第一次连接会用平台服务器的 IP
            proxyService.applyToNewInstance(name);
            savePending(name, new Pending(TenantContextHolder.getRequiredTenantId(), userId, token, c.token(), accountId));
            return new Session(name, "connecting", c.qr().base64(), c.qr().pairingCode(), null, null);
        } catch (WaGraphClient.WaApiException e) {
            CompletableFuture.runAsync(() -> quietDelete(name));
            throw exception(WA_API_FAIL, e.getMessage());
        }
    }

    /** 轮询连接进度 */
    public Session status(Long userId, String session) {
        if (StrUtil.isBlank(session) || !session.startsWith(sessionPrefix(userId))) {
            return Session.expired(session);
        }
        ChannelWaAccountDO a = findAccount(session);
        if (a != null && ChannelWaAccountDO.CONN_OPEN.equals(a.getConnState())) {
            return new Session(session, "open", null, null, a.getId(), a.getDisplayPhone());
        }
        Pending p = pending(session);
        if (p == null) {
            return Session.expired(session);
        }
        try {
            String state = EvolutionClient.connectionState(cfg(), session);
            if ("open".equals(state)) { // 推送还没到（或推送不通）：直接查实例信息完成绑定
                EvolutionClient.Info info = EvolutionClient.fetchInstance(cfg(), session);
                ChannelWaAccountDO bound = bind(session, p, info.ownerJid(), info.profileName());
                return bound == null ? Session.expired(session)
                        : new Session(session, "open", null, null, bound.getId(), bound.getDisplayPhone());
            }
            if (state == null || "close".equals(state) || "refused".equals(state)) {
                return Session.expired(session);
            }
            EvolutionClient.QrCode qr = EvolutionClient.currentQr(cfg(), session);
            return new Session(session, "connecting", qr.base64(), qr.pairingCode(), null, null);
        } catch (WaGraphClient.WaApiException e) {
            throw exception(WA_API_FAIL, e.getMessage());
        }
    }

    /** 关闭弹窗、放弃连接：删除还没绑定的实例 */
    public void cancel(Long userId, String session) {
        if (StrUtil.isBlank(session) || !session.startsWith(sessionPrefix(userId)) || findAccount(session) != null) {
            return;
        }
        stringRedisTemplate.delete(PENDING_KEY + session);
        CompletableFuture.runAsync(() -> quietDelete(session));
    }

    private ChannelWaAccountDO findAccount(String instance) {
        ChannelWaAccountDO a = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(instance));
        return a != null && a.isEvolution() ? a : null;
    }

    /**
     * 连接成功：建立 / 更新渠道账号。同一企业里同一个号码重新扫码时沿用原账号（保留会话），并删除旧实例。
     * 推送和轮询可能同时到达，加锁避免重复建账号。
     */
    synchronized ChannelWaAccountDO bind(String instance, Pending p, String ownerJid, String profileName) {
        ChannelWaAccountDO done = findAccount(instance);
        if (done != null) {
            if (!ChannelWaAccountDO.CONN_OPEN.equals(done.getConnState())) {
                TenantUtils.execute(done.getTenantId(), () -> accountMapper.updateById(
                        new ChannelWaAccountDO().setId(done.getId()).setConnState(ChannelWaAccountDO.CONN_OPEN)));
                done.setConnState(ChannelWaAccountDO.CONN_OPEN);
            }
            return done;
        }
        String digits = EvolutionClient.digits(ownerJid);
        if (digits.isEmpty()) {
            log.warn("[bind][实例 {} 已连接但没有号码]", instance);
            return null;
        }
        String phone = "+" + digits;
        ChannelWaAccountDO[] result = new ChannelWaAccountDO[1];
        TenantUtils.execute(p.tenantId(), () -> {
            ChannelWaAccountDO old = p.accountId() == null ? null : accountMapper.selectById(p.accountId());
            boolean explicitReconnect = p.accountId() != null && old != null && old.isEvolution();
            if (!explicitReconnect) {
                old = accountMapper.selectOne(new LambdaQueryWrapperX<ChannelWaAccountDO>()
                        .eq(ChannelWaAccountDO::getAuthType, ChannelWaAccountDO.AUTH_EVOLUTION)
                        .eq(ChannelWaAccountDO::getDisplayPhone, phone).last("LIMIT 1"));
            }
            // 仅在显式点击「重新连接」原账号时保留旧归属人；成员全新扫码绑定已解绑/历史号码时，归属人必须更新为当前扫码成员 p.userId()
            Long targetUserId = explicitReconnect ? old.getUserId() : p.userId();
            ChannelWaAccountDO a = ChannelWaAccountDO.builder().userId(targetUserId)
                    .name(StrUtil.blankToDefault(profileName, "WhatsApp " + phone))
                    .platform(ChannelWaAccountDO.PLATFORM_WHATSAPP).authType(ChannelWaAccountDO.AUTH_EVOLUTION)
                    .phoneNumberId(instance).displayPhone(phone).accessToken(p.hash()).appSecret(p.token())
                    .connState(ChannelWaAccountDO.CONN_OPEN).enabled(true).build();
            if (old == null) {
                accountMapper.insert(a);
                log.info("[bind][租户 {} 成员 {} 扫码接入 WhatsApp {}]", p.tenantId(), p.userId(), phone);
            } else {
                a.setId(old.getId());
                if (!java.util.Objects.equals(old.getUserId(), targetUserId)) {
                    // 换绑给新成员时，清空原归属人配置的接待成员列表并重置存量会话归属，避免旧成员继续看到或收到推送
                    a.setAssignUserIds("");
                    conversationMapper.update(null,
                            new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                                    .eq(ChannelWaConversationDO::getAccountId, old.getId())
                                    .set(ChannelWaConversationDO::getOwnerUserId, null));
                }
                accountMapper.updateById(a);
                String oldInstance = old.getPhoneNumberId();
                if (!instance.equals(oldInstance)) {
                    CompletableFuture.runAsync(() -> quietDelete(oldInstance));
                }
                log.info("[bind][租户 {} 账号 {} 绑定 WhatsApp {}，归属成员 {} -> {}]",
                        p.tenantId(), old.getId(), phone, old.getUserId(), targetUserId);
            }
            result[0] = a;
        });
        stringRedisTemplate.delete(PENDING_KEY + instance);
        if (result[0] != null) {
            scheduleHistory(result[0]);
        }
        return result[0];
    }

    /**
     * 释放指定租户在 Evolution 里的所有 WhatsApp 实例（释放服务器内存，保留本地历史会话）。
     * 用于：租户到期超 15 天宽限期、删除租户、或平台运营手动点击「释放渠道」。
     */
    public int releaseTenantInstances(Long tenantId) {
        if (!enabled() || tenantId == null) {
            return 0;
        }
        return TenantUtils.execute(tenantId, () -> {
            int count = 0;
            java.util.List<ChannelWaAccountDO> accounts = accountMapper.selectList();
            if (accounts != null) {
                for (ChannelWaAccountDO a : accounts) {
                    if (!a.isEvolution()) {
                        continue;
                    }
                    boolean activeLocal = Boolean.TRUE.equals(a.getEnabled())
                            || !ChannelWaAccountDO.CONN_CLOSE.equals(a.getConnState());
                    if (activeLocal && StrUtil.isNotBlank(a.getPhoneNumberId())) {
                        quietDelete(a.getPhoneNumberId());
                        accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId())
                                .setEnabled(false).setConnState(ChannelWaAccountDO.CONN_CLOSE));
                        count++;
                    }
                }
            }
            if (count > 0) {
                log.info("[releaseTenantInstances][租户 {} 已释放 {} 个 Evolution WhatsApp 实例]", tenantId, count);
            }
            return count;
        });
    }

    private void quietDelete(String instance) {
        try {
            EvolutionClient.deleteInstance(cfg(), instance);
        } catch (Exception e) {
            log.info("[quietDelete][删除实例 {}] {}", instance, e.getMessage());
        }
    }

    // ==================== 聊天记录 ====================

    /** 最多导入的历史消息条数 */
    /** 一次最多补多少条历史消息（20 万会把 CPU/数据库打满；改成可配置，默认 15000） */
    @org.springframework.beans.factory.annotation.Value("${cgch.evolution.history-max:15000}")
    private int historyMax;
    /** 按会话补拉缺失老会话时，单次同步最多补拉多少个会话（避免超大账号一次拖慢任务） */
    @org.springframework.beans.factory.annotation.Value("${cgch.evolution.missing-chat-max:300}")
    private int missingChatMax;
    private static final int MISSING_CHAT_MSG_LIMIT = 20;
    private static final int HISTORY_PAGE = 200;
    private final java.util.concurrent.ScheduledExecutorService historyExecutor =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "channel-evolution-history");
                t.setDaemon(true);
                return t;
            });

    /**
     * 关联后手机会分几批把聊天记录发给 Evolution（存进它的数据库），推送可能因为太大而发不过来，
     * 所以连接成功后分几次从 Evolution 数据库拉取，按消息编号去重。
     */
    private void scheduleHistory(ChannelWaAccountDO a) {
        for (int delay : new int[]{15, 60, 180, 600}) {
            historyExecutor.schedule(() -> {
                try {
                    ChannelWaAccountDO fresh = findAccount(a.getPhoneNumberId());
                    if (fresh != null) {
                        TenantUtils.execute(fresh.getTenantId(), () -> {
                            syncHistory(fresh);
                            refreshAvatars(fresh);
                        });
                    }
                } catch (Exception e) {
                    log.warn("[scheduleHistory][账号 {} 拉取聊天记录失败] {}", a.getId(), e.getMessage());
                }
            }, delay, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    /** 手动同步：聊天记录可能很多，放到后台执行，立即返回 */
    public void syncHistoryAsync(ChannelWaAccountDO a) {
        requireEnabled();
        historyExecutor.execute(() -> {
            try {
                TenantUtils.execute(a.getTenantId(), () -> syncHistory(a));
                TenantUtils.execute(a.getTenantId(), () -> refreshAvatars(a));
            } catch (Exception e) {
                log.warn("[syncHistoryAsync][账号 {} 拉取聊天记录失败] {}", a.getId(), e.getMessage());
                TenantUtils.execute(a.getTenantId(), () -> whatsAppService.accountMapperInternal().updateById(new ChannelWaAccountDO()
                        .setId(a.getId()).setHistorySyncTime(java.time.LocalDateTime.now())
                        .setHistorySyncError(StrUtil.maxLength(StrUtil.blankToDefault(e.getMessage(), "拉取失败"), 250))));
            }
        });
    }

    /** 从 Evolution 数据库拉取聊天记录入库（不计未读、不触发 AI），返回新导入的条数 */
    public int syncHistory(ChannelWaAccountDO a) {
        requireEnabled();
        try {
            if (EvolutionClient.allowGroups(cfg(), a.getPhoneNumberId())) {
                log.info("[syncHistory][账号 {} 改为接收群聊消息]", a.getId());
            }
        } catch (Exception e) {
            log.info("[syncHistory][账号 {} 修改群聊设置失败] {}", a.getId(), e.getMessage());
        }
        try {
            if (EvolutionClient.ensureWebhookEvents(cfg(), a.getPhoneNumberId(), webhookUrl(), a.getAppSecret())) {
                log.info("[syncHistory][账号 {} 已补齐联系人/会话备注变更 Webhook 订阅]", a.getId());
            }
        } catch (Exception e) {
            log.info("[syncHistory][账号 {} 补齐 Webhook 订阅失败] {}", a.getId(), e.getMessage());
        }
        java.util.List<JsonNode> all = new java.util.ArrayList<>();
        try {
            for (int page = 1; all.size() < historyMax; page++) {
                EvolutionClient.MessagePage mp = EvolutionClient.findMessages(cfg(), a.getPhoneNumberId(), page, HISTORY_PAGE);
                int remaining = historyMax - all.size();
                all.addAll(mp.records().subList(0, Math.min(remaining, mp.records().size())));
                if (mp.records().size() < HISTORY_PAGE || page >= mp.pages()) {
                    break;
                }
            }
        } catch (WaGraphClient.WaApiException e) {
            throw exception(WA_API_FAIL, e.getMessage());
        }
        all.sort(java.util.Comparator.comparingLong(d -> d.path("messageTimestamp").asLong(0))); // 按时间先后入库，会话里按顺序显示
        int n = 0;
        int noNumber = 0;
        // 每 200 条批量查一次已入库的消息编号；以前是每条消息查一次数据库，几万条就会把数据库和 CPU 打满
        final int BATCH = 200;
        java.util.Set<String> existing = new java.util.HashSet<>();
        java.util.Map<String, String> lidToPhone = new java.util.HashMap<>();
        for (int i = 0; i < all.size(); i += BATCH) {
            java.util.List<JsonNode> chunk = all.subList(i, Math.min(all.size(), i + BATCH));
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (JsonNode d : chunk) {
                JsonNode key = d.path("key");
                String lid = lidKey(key);
                String customer = contact(key);
                if (lid != null && customer != null && !lid.equals(customer)
                        && !customer.endsWith("@lid") && !ChannelWaConversationDO.isGroup(customer)) {
                    lidToPhone.put(lid, customer);
                }
                String id = key.path("id").asText("");
                if (!id.isEmpty()) {
                    ids.add(id);
                }
            }
            existing.addAll(whatsAppService.existingMessageIds(a.getId(), ids));
            for (JsonNode d : chunk) {
                String id = d.path("key").path("id").asText("");
                if (!id.isEmpty() && existing.contains(id)) {
                    continue; // 已经在库里，跳过
                }
                if (lidWithoutNumber(d)) {
                    noNumber++; // 隐藏号码的联系人：按隐藏编号建会话，对方再来消息带上真实号码时自动合并
                }
                if (history(a, d)) {
                    n++;
                }
            }
        }
        // 按会话维度补拉系统里缺失的老会话（避免活跃账号被全局 historyMax 截断而漏掉早期会话）
        n += backfillMissingChats(a, lidToPhone);
        // 即便消息早已入库，也补做一次历史 @lid -> 真实号码合并，修复之前漏合的老会话
        lidToPhone.forEach((lid, phone) -> whatsAppService.mergeLidConversation(a, lid, phone));
        refreshGroupNames(a);
        refreshContactProfiles(a);
        log.info("[syncHistory][账号 {} 从 Evolution 拉取 {} 条，可入库 {} 条，隐藏号码无法导入 {} 条]", a.getId(), all.size(), n, noNumber);
        whatsAppService.accountMapperInternal().updateById(new ChannelWaAccountDO().setId(a.getId())
                .setHistorySyncTime(java.time.LocalDateTime.now()).setHistoryFetched(all.size())
                .setHistoryImported(n).setHistoryNoNumber(noNumber).setHistorySyncError(""));
        return n;
    }

    /**
     * 对比 Evolution 全量会话列表（findChats）与系统已入库会话：
     * 对缺失的会话逐个补拉最近 20 条消息入库，彻底解决活跃账号被全局条数上限截断导致部分会话同步不到的问题。
     */
    private int backfillMissingChats(ChannelWaAccountDO a, java.util.Map<String, String> lidToPhone) {
        if (missingChatMax <= 0) {
            return 0;
        }
        java.util.List<EvolutionClient.ChatInfo> remoteChats;
        try {
            remoteChats = EvolutionClient.chats(cfg(), a.getPhoneNumberId());
        } catch (Exception e) {
            log.info("[backfillMissingChats][账号 {} 拉取会话列表失败，跳过按会话补拉] {}", a.getId(), e.getMessage());
            return 0;
        }
        if (remoteChats.isEmpty()) {
            return 0;
        }
        java.util.Set<String> existingWaIds = new java.util.HashSet<>();
        for (ChannelWaConversationDO c : conversationMapper.selectList(
                new LambdaQueryWrapperX<ChannelWaConversationDO>()
                        .select(ChannelWaConversationDO::getWaId)
                        .eq(ChannelWaConversationDO::getAccountId, a.getId()))) {
            if (StrUtil.isNotBlank(c.getWaId())) {
                existingWaIds.add(c.getWaId());
            }
        }
        int missingTotal = 0;
        int backfilledChats = 0;
        int importedMsgs = 0;
        for (EvolutionClient.ChatInfo chat : remoteChats) {
            String wa1 = chatJidToWaId(chat.jid());
            String wa2 = chatJidToWaId(chat.altJid());
            if (wa1 == null) {
                continue;
            }
            if (existingWaIds.contains(wa1) || (wa2 != null && existingWaIds.contains(wa2))) {
                continue;
            }
            missingTotal++;
            if (backfilledChats >= missingChatMax) {
                continue;
            }
            try {
                java.util.List<JsonNode> msgs = EvolutionClient.findMessagesByRemoteJid(
                        cfg(), a.getPhoneNumberId(), chat.jid(), MISSING_CHAT_MSG_LIMIT);
                if (msgs.isEmpty() && StrUtil.isNotBlank(chat.altJid())) {
                    msgs = EvolutionClient.findMessagesByRemoteJid(
                            cfg(), a.getPhoneNumberId(), chat.altJid(), MISSING_CHAT_MSG_LIMIT);
                }
                if (msgs.isEmpty()) {
                    continue;
                }
                msgs.sort(java.util.Comparator.comparingLong(d -> d.path("messageTimestamp").asLong(0)));
                java.util.List<String> ids = new java.util.ArrayList<>(msgs.size());
                for (JsonNode d : msgs) {
                    JsonNode key = d.path("key");
                    String lid = lidKey(key);
                    String customer = contact(key);
                    if (lid != null && customer != null && !lid.equals(customer)
                            && !customer.endsWith("@lid") && !ChannelWaConversationDO.isGroup(customer)) {
                        lidToPhone.put(lid, customer);
                    }
                    String id = key.path("id").asText("");
                    if (!id.isEmpty()) {
                        ids.add(id);
                    }
                }
                java.util.Set<String> dupIds = whatsAppService.existingMessageIds(a.getId(), ids);
                int chatImported = 0;
                for (JsonNode d : msgs) {
                    String id = d.path("key").path("id").asText("");
                    if (!id.isEmpty() && dupIds.contains(id)) {
                        continue;
                    }
                    if (history(a, d)) {
                        chatImported++;
                    }
                }
                if (chatImported > 0) {
                    importedMsgs += chatImported;
                    backfilledChats++;
                    existingWaIds.add(wa1);
                    if (wa2 != null) {
                        existingWaIds.add(wa2);
                    }
                }
            } catch (Exception e) {
                log.debug("[backfillMissingChats][账号 {} 补拉会话 {} 失败] {}", a.getId(), chat.jid(), e.getMessage());
            }
        }
        if (missingTotal > 0) {
            log.info("[backfillMissingChats][账号 {} 发现 {} 个未入库会话，本次补拉 {} 个会话共 {} 条消息]",
                    a.getId(), missingTotal, backfilledChats, importedMsgs);
        }
        return importedMsgs;
    }

    /** 将 Evolution chat.jid 转为系统会话 waId（支持单聊号码、@lid 隐藏号、@g.us 群聊；过滤广播/频道） */
    private static String chatJidToWaId(String jid) {
        if (StrUtil.isBlank(jid) || jid.contains("status@broadcast") || jid.endsWith("@newsletter") || jid.endsWith("@broadcast")) {
            return null;
        }
        if (jid.endsWith("@g.us")) {
            return jid;
        }
        if (jid.endsWith("@lid")) {
            String d = EvolutionClient.digits(jid);
            return d.isEmpty() ? null : d + "@lid";
        }
        if (jid.endsWith("@s.whatsapp.net")) {
            String d = EvolutionClient.digits(jid);
            return isCustomer(d) ? d : null;
        }
        return null;
    }

    // ==================== 自动同步 ====================

    /** 自动同步的间隔：启动后先同步一次，之后定时补齐（按消息编号去重，重复执行没有副作用） */
    private static final long AUTO_SYNC_FIRST_SECONDS = 120;
    private static final long AUTO_SYNC_INTERVAL_SECONDS = 6 * 3600;

    /** 自动补历史的总开关；出问题时可设 CGCH_EVOLUTION_AUTO_SYNC_ENABLED=false 临时关掉 */
    @org.springframework.beans.factory.annotation.Value("${cgch.evolution.auto-sync-enabled:true}")
    private boolean autoSyncEnabled;

    @EventListener(ApplicationReadyEvent.class)
    public void startAutoSync() {
        historyExecutor.scheduleWithFixedDelay(this::syncAllAccounts, AUTO_SYNC_FIRST_SECONDS, AUTO_SYNC_INTERVAL_SECONDS,
                java.util.concurrent.TimeUnit.SECONDS);
    }

    /** 所有已连接的扫码号码：补齐聊天记录和客户头像（升级后、重启后、漏掉推送时都能自动补上，不用手动点同步） */
    void syncAllAccounts() {
        if (!enabled() || !autoSyncEnabled) {
            return;
        }
        java.util.List<ChannelWaAccountDO> list;
        try {
            list = TenantUtils.executeIgnore(() -> accountMapper.selectList(new LambdaQueryWrapperX<ChannelWaAccountDO>()
                    .eq(ChannelWaAccountDO::getAuthType, ChannelWaAccountDO.AUTH_EVOLUTION)
                    .eq(ChannelWaAccountDO::getEnabled, true)
                    .eq(ChannelWaAccountDO::getConnState, ChannelWaAccountDO.CONN_OPEN)));
        } catch (Exception e) {
            log.warn("[syncAllAccounts][查询扫码号码失败] {}", e.getMessage());
            return;
        }
        for (ChannelWaAccountDO a : list) {
            // 轻量升级：无论是否在 12 小时内同步过，先补齐 Webhook 改备注订阅并刷新最新联系人备注（只读 Evolution 库，耗时极低）
            try {
                TenantUtils.execute(a.getTenantId(), () -> {
                    try {
                        EvolutionClient.ensureWebhookEvents(cfg(), a.getPhoneNumberId(), webhookUrl(), a.getAppSecret());
                    } catch (Exception ignored) {
                        // 单个实例补订阅失败不阻塞后续同步
                    }
                    refreshContactProfiles(a);
                });
            } catch (Exception e) {
                log.info("[syncAllAccounts][账号 {} 同步联系人备注失败] {}", a.getId(), e.getMessage());
            }
            // 12 小时内已经补过就不再重复：频繁部署/重启时每次都全量跑，会把 CPU 打满
            if (a.getHistorySyncTime() != null
                    && a.getHistorySyncTime().isAfter(java.time.LocalDateTime.now().minusHours(12))) {
                continue;
            }
            try {
                TenantUtils.execute(a.getTenantId(), () -> {
                    syncHistory(a);
                    refreshAvatars(a);
                });
            } catch (Exception e) {
                log.warn("[syncAllAccounts][账号 {} 自动同步失败] {}", a.getId(), e.getMessage());
            }
        }
    }

    // ==================== 客户头像 ====================

    /** 头像多久更新一次；没有头像的联系人隔一天再看（联系人资料可能稍后才同步到） */
    private static final Duration AVATAR_REFRESH = Duration.ofDays(7);
    private static final Duration AVATAR_RETRY = Duration.ofDays(1);
    private static final int AVATAR_BATCH = 300;
    private static final int AVATAR_MAX_BYTES = 2 * 1024 * 1024;
    /** 联系人资料里没有头像地址时，每次最多向 WhatsApp 单独查询几位、间隔多久（慢慢补齐，避免短时间大量查询） */
    private static final int AVATAR_LOOKUP_PER_RUN = 60;
    private static final long AVATAR_LOOKUP_GAP_MS = 2000;
    private static final java.net.http.HttpClient AVATAR_HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build();
    /** 新客户来消息后稍等一会儿再取头像（Evolution 要先更新联系人资料），同一号码合并成一次 */
    private final java.util.Set<Long> avatarPending = java.util.concurrent.ConcurrentHashMap.newKeySet();

    void avatarSoon(ChannelWaAccountDO a) {
        if (a.getId() == null || !avatarPending.add(a.getId())) {
            return;
        }
        historyExecutor.schedule(() -> {
            avatarPending.remove(a.getId());
            try {
                TenantUtils.execute(a.getTenantId(), () -> refreshAvatars(a));
            } catch (Exception e) {
                log.info("[avatarSoon][账号 {} 获取头像失败] {}", a.getId(), e.getMessage());
            }
        }, 90, java.util.concurrent.TimeUnit.SECONDS);
    }

    // ==================== 群名称 ====================

    private final java.util.Set<Long> groupNamePending = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 新群来消息后稍等一会儿取群名称，同一号码合并成一次 */
    void groupNamesSoon(ChannelWaAccountDO a) {
        if (a.getId() == null || !groupNamePending.add(a.getId())) {
            return;
        }
        historyExecutor.schedule(() -> {
            groupNamePending.remove(a.getId());
            try {
                TenantUtils.execute(a.getTenantId(), () -> refreshGroupNames(a));
            } catch (Exception e) {
                log.info("[groupNamesSoon][账号 {} 获取群名称失败] {}", a.getId(), e.getMessage());
            }
        }, 20, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** 更新群聊会话的名称（群名改了也会跟着更新）；返回更新的群数 */
    public int refreshGroupNames(ChannelWaAccountDO a) {
        if (!enabled() || !a.isEvolution()) {
            return 0;
        }
        java.util.List<ChannelWaConversationDO> groups = conversationMapper.selectList(new LambdaQueryWrapperX<ChannelWaConversationDO>()
                .eq(ChannelWaConversationDO::getAccountId, a.getId()).likeLeft(ChannelWaConversationDO::getWaId, "@g.us"));
        if (groups.isEmpty()) {
            return 0;
        }
        java.util.Map<String, String> names;
        try {
            names = EvolutionClient.groups(cfg(), a.getPhoneNumberId());
        } catch (Exception e) {
            log.info("[refreshGroupNames][账号 {} 读取群列表失败] {}", a.getId(), e.getMessage());
            return 0;
        }
        int n = 0;
        for (ChannelWaConversationDO c : groups) {
            String name = names.get(c.getWaId());
            if (name != null && !name.equals(c.getProfileName())) {
                conversationMapper.updateById(new ChannelWaConversationDO().setId(c.getId()).setProfileName(StrUtil.maxLength(name, 200)));
                n++;
            }
        }
        return n;
    }

    /**
     * 从 Evolution 本地数据库（findChats + findContacts）同步联系人备注与昵称，并自动合并已拿到真实号码的 @lid 会话。
     * - 通讯录/WhatsApp 备注名（savedName）优先级最高：即使会话已有旧名字，也会同步更新为最新备注；
     * - 对方自设昵称（pushName）仅在会话尚无名称时补齐，避免覆盖已改好的备注。
     */
    public int refreshContactProfiles(ChannelWaAccountDO a) {
        if (!enabled() || !a.isEvolution()) {
            return 0;
        }
        java.util.Map<String, String> savedNameByJid = new java.util.HashMap<>();
        java.util.Map<String, String> pushNameByJid = new java.util.HashMap<>();
        // 1. 从 findChats 提取 @lid <-> 真实号码双向映射及会话备注/昵称
        try {
            for (EvolutionClient.ChatInfo chat : EvolutionClient.chats(cfg(), a.getPhoneNumberId())) {
                String j1 = chat.jid();
                String j2 = chat.altJid();
                if (j2 != null) {
                    String lid = j1.endsWith("@lid") ? EvolutionClient.digits(j1) + "@lid"
                            : j2.endsWith("@lid") ? EvolutionClient.digits(j2) + "@lid" : null;
                    String phone = j1.endsWith("@s.whatsapp.net") ? EvolutionClient.digits(j1)
                            : j2.endsWith("@s.whatsapp.net") ? EvolutionClient.digits(j2) : null;
                    if (lid != null && phone != null && isCustomer(lid) && isCustomer(phone)) {
                        whatsAppService.mergeLidConversation(a, lid, phone);
                    }
                }
                String cleanSaved = cleanNickname(chat.savedName());
                if (cleanSaved != null) {
                    savedNameByJid.put(j1, cleanSaved);
                    if (j2 != null) {
                        savedNameByJid.put(j2, cleanSaved);
                    }
                }
                String cleanPush = cleanNickname(chat.pushName());
                if (cleanPush != null) {
                    pushNameByJid.putIfAbsent(j1, cleanPush);
                    if (j2 != null) {
                        pushNameByJid.putIfAbsent(j2, cleanPush);
                    }
                }
            }
        } catch (Exception e) {
            log.info("[refreshContactProfiles][账号 {} 读取会话列表失败] {}", a.getId(), e.getMessage());
        }
        // 2. 从 findContacts 提取通讯录备注（savedName 优先）与对方昵称（pushName）
        try {
            EvolutionClient.contacts(cfg(), a.getPhoneNumberId()).forEach((jid, info) -> {
                String cleanSaved = cleanNickname(info.savedName());
                if (cleanSaved != null) {
                    savedNameByJid.put(jid, cleanSaved);
                }
                String cleanPush = cleanNickname(info.pushName());
                if (cleanPush != null) {
                    pushNameByJid.put(jid, cleanPush);
                }
            });
        } catch (Exception e) {
            log.info("[refreshContactProfiles][账号 {} 读取联系人资料失败] {}", a.getId(), e.getMessage());
        }
        if (savedNameByJid.isEmpty() && pushNameByJid.isEmpty()) {
            return 0;
        }
        java.util.List<ChannelWaConversationDO> convs = conversationMapper.selectList(
                new LambdaQueryWrapperX<ChannelWaConversationDO>()
                        .select(ChannelWaConversationDO::getId, ChannelWaConversationDO::getWaId, ChannelWaConversationDO::getProfileName)
                        .eq(ChannelWaConversationDO::getAccountId, a.getId()));
        int updated = 0;
        for (ChannelWaConversationDO c : convs) {
            if (ChannelWaConversationDO.isGroup(c.getWaId())) {
                continue;
            }
            String jid = jidOf(c.getWaId());
            String saved = savedNameByJid.get(jid);
            String target = null;
            if (saved != null && !saved.equals(c.getProfileName())) {
                // WhatsApp 通讯录备注变更：无条件同步到系统
                target = saved;
            } else if (StrUtil.isBlank(c.getProfileName())) {
                target = pushNameByJid.get(jid);
            }
            if (target != null) {
                conversationMapper.updateById(new ChannelWaConversationDO()
                        .setId(c.getId()).setProfileName(StrUtil.maxLength(target, 200)));
                updated++;
            }
        }
        if (updated > 0) {
            log.info("[refreshContactProfiles][账号 {} 同步联系人备注/昵称 {} 个]", a.getId(), updated);
        }
        return updated;
    }

    /** 过滤掉纯数字/纯号码占位符，保留有效昵称 */
    private static String cleanNickname(String raw) {
        String n = StrUtil.trim(StrUtil.nullToEmpty(raw));
        if (n.isEmpty() || n.replaceAll("[\\s+\\-()]", "").chars().allMatch(Character::isDigit)) {
            return null;
        }
        return n;
    }

    /**
     * 更新客户头像：从 Evolution 读取联系人头像地址（只读它的数据库，不向 WhatsApp 逐个查询，避免被判定为异常），
     * 由服务器下载后存到本系统，前端显示本系统地址。返回更新了头像的会话数。
     */
    public int refreshAvatars(ChannelWaAccountDO a) {
        if (!enabled() || !a.isEvolution()) {
            return 0;
        }
        refreshContactProfiles(a);
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        java.util.List<ChannelWaConversationDO> todo = conversationMapper.selectList(new LambdaQueryWrapperX<ChannelWaConversationDO>()
                .eq(ChannelWaConversationDO::getAccountId, a.getId())
                .and(w -> w.isNull(ChannelWaConversationDO::getAvatarTime).or().lt(ChannelWaConversationDO::getAvatarTime, now.minus(AVATAR_REFRESH)))
                .orderByDesc(ChannelWaConversationDO::getLastMessageTime)
                .last("LIMIT " + AVATAR_BATCH));
        if (todo.isEmpty()) {
            return 0;
        }
        java.util.Map<String, String> pics;
        try {
            pics = EvolutionClient.contactPictures(cfg(), a.getPhoneNumberId());
        } catch (Exception e) {
            log.info("[refreshAvatars][账号 {} 读取联系人失败] {}", a.getId(), e.getMessage());
            return 0;
        }
        int n = 0;
        int lookups = 0;
        for (ChannelWaConversationDO c : todo) {
            String url = pics.get(jidOf(c.getWaId()));
            if (url == null && lookups < AVATAR_LOOKUP_PER_RUN) {
                // 联系人资料里没有（例如关联前就有的老联系人）：单独查一次，查询之间留间隔
                if (lookups++ > 0) {
                    try {
                        Thread.sleep(AVATAR_LOOKUP_GAP_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                try {
                    url = EvolutionClient.profilePicture(cfg(), a.getPhoneNumberId(), jidOf(c.getWaId()));
                } catch (Exception e) {
                    log.info("[refreshAvatars][会话 {} 查询头像失败] {}", c.getId(), e.getMessage());
                }
            } else if (url == null) {
                continue; // 这次查询额度用完，下次再查（不记时间）
            }
            ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(c.getId());
            if (url == null) {
                // 没有头像（对方未设置、隐私设置不公开，或联系人资料还没同步）：一天后再看
                conversationMapper.updateById(upd.setAvatarTime(now.minus(AVATAR_REFRESH).plus(AVATAR_RETRY)));
                continue;
            }
            String key = sha256(StrUtil.subBefore(url, "?", false));
            if (key.equals(c.getAvatarKey()) && StrUtil.isNotBlank(c.getAvatarUrl())) {
                conversationMapper.updateById(upd.setAvatarTime(now)); // 头像没换
                continue;
            }
            try {
                byte[] img = downloadImage(url);
                String saved = fileHelper.save(img, "avatar-" + c.getId() + ".jpg", "wa-avatar", "image/jpeg");
                conversationMapper.updateById(upd.setAvatarUrl(saved).setAvatarKey(key).setAvatarTime(now));
                n++;
            } catch (Exception e) {
                // 地址过期（WhatsApp 图片地址带有效期）等：一天后再试
                conversationMapper.updateById(upd.setAvatarTime(now.minus(AVATAR_REFRESH).plus(AVATAR_RETRY)));
                log.info("[refreshAvatars][会话 {} 下载头像失败] {}", c.getId(), e.getMessage());
            }
        }
        log.info("[refreshAvatars][账号 {} 待更新 {} 个，联系人资料里有头像 {} 个，单独查询 {} 个，更新头像 {} 个]",
                a.getId(), todo.size(), pics.size(), lookups, n);
        return n;
    }

    static String sha256(String s) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 会话的客户编号 → Evolution 联系人 jid */
    static String jidOf(String waId) {
        if (StrUtil.isBlank(waId)) {
            return "";
        }
        return waId.endsWith("@lid") || waId.endsWith("@g.us") ? waId : waId + "@s.whatsapp.net";
    }

    private static byte[] downloadImage(String url) throws Exception {
        java.net.http.HttpResponse<java.io.InputStream> resp = AVATAR_HTTP.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(Duration.ofSeconds(20)).GET().build(), java.net.http.HttpResponse.BodyHandlers.ofInputStream());
        try (java.io.InputStream in = resp.body()) {
            if (resp.statusCode() >= 300) {
                throw new IllegalStateException("HTTP " + resp.statusCode());
            }
            String type = resp.headers().firstValue("Content-Type").orElse("");
            if (!type.isEmpty() && !type.startsWith("image/")) {
                throw new IllegalStateException("不是图片：" + type);
            }
            byte[] b = in.readNBytes(AVATAR_MAX_BYTES + 1);
            if (b.length == 0 || b.length > AVATAR_MAX_BYTES) {
                throw new IllegalStateException("图片大小不对：" + b.length);
            }
            return b;
        }
    }

    /** 删除账号时退出手机上的关联设备并删除实例 */
    public void remove(ChannelWaAccountDO a) {
        if (enabled() && StrUtil.isNotBlank(a.getPhoneNumberId())) {
            quietDelete(a.getPhoneNumberId());
        }
    }

    // ==================== 推送 ====================

    /** @return false 表示校验令牌不对 */
    public boolean handleWebhook(byte[] raw, String token) {
        JsonNode e = EvolutionClient.parse(raw);
        String instance = e.path("instance").asText("");
        String event = e.path("event").asText("");
        JsonNode data = e.path("data");
        if (instance.isEmpty()) {
            return true;
        }
        ChannelWaAccountDO a = findAccount(instance);
        if (a != null) {
            if (!same(a.getAppSecret(), token)) {
                log.warn("[handleWebhook][实例 {} 推送令牌不对]", instance);
                return false;
            }
            if (!channelTenantGuard.isActive(a.getTenantId())) {
                return true; // 租户已停用或已到期，静默忽略外部 Webhook，不再入库和触发 AI 回复
            }
            TenantUtils.execute(a.getTenantId(), () -> onAccountEvent(a, event, data));
            return true;
        }
        Pending p = pending(instance);
        if (p == null) {
            return true; // 已放弃或已过期的连接
        }
        if (!same(p.token(), token)) {
            log.warn("[handleWebhook][实例 {} 推送令牌不对]", instance);
            return false;
        }
        if ("connection.update".equals(event) && "open".equals(data.path("state").asText())) {
            bind(instance, p, data.path("wuid").asText(null), data.path("profileName").asText(null));
        } else if ("messages.set".equals(event) || "messages.upsert".equals(event)) {
            // 关联后聊天记录可能比连接成功的推送先到：先查实例信息完成绑定，再入库
            ChannelWaAccountDO bound = null;
            try {
                if ("open".equals(EvolutionClient.connectionState(cfg(), instance))) {
                    EvolutionClient.Info info = EvolutionClient.fetchInstance(cfg(), instance);
                    bound = bind(instance, p, info.ownerJid(), info.profileName());
                }
            } catch (Exception ex) {
                log.warn("[handleWebhook][实例 {} 绑定失败] {}", instance, ex.getMessage());
            }
            if (bound != null) {
                ChannelWaAccountDO b = bound;
                TenantUtils.execute(b.getTenantId(), () -> onAccountEvent(b, event, data));
            }
        }
        return true;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private void onAccountEvent(ChannelWaAccountDO a, String event, JsonNode data) {
        switch (event) {
            case "connection.update" -> {
                String state = data.path("state").asText("");
                String conn = "open".equals(state) ? ChannelWaAccountDO.CONN_OPEN
                        : "close".equals(state) || "refused".equals(state) ? ChannelWaAccountDO.CONN_CLOSE : null;
                if (conn != null && !conn.equals(a.getConnState())) {
                    accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId()).setConnState(conn));
                    log.info("[onAccountEvent][账号 {} 连接状态 {}]", a.getId(), conn);
                }
            }
            case "messages.upsert" -> {
                if (!Boolean.TRUE.equals(a.getEnabled())) {
                    return;
                }
                if (data.isArray()) {
                    data.forEach(d -> upsert(a, d));
                } else {
                    upsert(a, data);
                }
            }
            case "messages.set" -> { // 关联时同步过来的最近聊天记录：只入库，不计未读、不触发 AI 回复
                JsonNode raw = data.isArray() ? data : data.path("messages");
                java.util.List<JsonNode> list = new java.util.ArrayList<>();
                raw.forEach(list::add);
                list.sort(java.util.Comparator.comparingLong(d -> d.path("messageTimestamp").asLong(0))); // 按时间先后入库
                int n = 0;
                for (JsonNode d : list) {
                    if (history(a, d)) {
                        n++;
                    }
                }
                log.info("[onAccountEvent][账号 {} 同步聊天记录 {} 条]", a.getId(), n);
            }
            case "messages.update" -> {
                if (data.isArray()) {
                    data.forEach(d -> statusUpdate(a, d));
                } else {
                    statusUpdate(a, data);
                }
            }
            case "contacts.upsert", "contacts.update", "chats.upsert", "chats.update" -> {
                if (data.isArray()) {
                    // 首次关联手机/换机时 Evolution 会推整本通讯录（可达数千条）：
                    // 同步处理会占满 webhook 线程并被重试放大，这里只处理前 200 条，
                    // 其余由每 6 小时的 refreshContactProfiles 全量对账补齐
                    int size = data.size();
                    int limit = Math.min(size, 200);
                    if (size > limit) {
                        log.warn("[handleWebhook][账号 {} 的 {} 事件 {} 条，本次只同步前 {} 条，其余由定时对账补齐]",
                                a.getId(), event, size, limit);
                    }
                    java.util.Map<String, ChannelWaConversationDO> convCache = new java.util.HashMap<>();
                    java.util.Set<String> waKeys = new java.util.LinkedHashSet<>();
                    for (int i = 0; i < limit; i++) {
                        collectRemarkWaKeys(data.get(i), waKeys);
                    }
                    if (!waKeys.isEmpty()) {
                        conversationMapper.selectByAccountIdAndWaIds(a.getId(), waKeys)
                                .forEach(c -> convCache.put(c.getWaId(), c));
                    }
                    for (int i = 0; i < limit; i++) {
                        contactRemarkUpdate(a, data.get(i), convCache);
                    }
                } else if (data.isObject()) {
                    contactRemarkUpdate(a, data, new java.util.HashMap<>());
                }
            }
            default -> {
            }
        }
    }

    /** 收集一条事件涉及的会话 key（供批量预取） */
    private void collectRemarkWaKeys(JsonNode d, java.util.Set<String> keys) {
        if (d == null || !d.isObject()) {
            return;
        }
        String jid = StrUtil.trim(StrUtil.blankToDefault(d.path("remoteJid").asText(null), d.path("id").asText("")));
        String altJid = StrUtil.trim(StrUtil.blankToDefault(d.path("remoteJidAlt").asText(null), d.path("senderPn").asText("")));
        for (String waId : new String[]{chatJidToWaId(jid), chatJidToWaId(altJid)}) {
            if (waId != null && !ChannelWaConversationDO.isGroup(waId)) {
                keys.add(ChannelWhatsAppService.waKey(waId));
            }
        }
    }

    /** 实时同步 WhatsApp 手机端/网页端修改的联系人备注名（CONTACTS_UPDATE / CHATS_UPDATE） */
    private void contactRemarkUpdate(ChannelWaAccountDO a, JsonNode d,
                                     java.util.Map<String, ChannelWaConversationDO> convCache) {
        if (d == null || !d.isObject()) {
            return;
        }
        String jid = StrUtil.trim(StrUtil.blankToDefault(d.path("remoteJid").asText(null), d.path("id").asText("")));
        String altJid = StrUtil.trim(StrUtil.blankToDefault(d.path("remoteJidAlt").asText(null), d.path("senderPn").asText("")));
        String wa1 = chatJidToWaId(jid);
        String wa2 = chatJidToWaId(altJid);
        if (wa1 != null && wa2 != null && !wa1.equals(wa2)) {
            String lid = wa1.endsWith("@lid") ? wa1 : wa2.endsWith("@lid") ? wa2 : null;
            String phone = !wa1.endsWith("@lid") && !ChannelWaConversationDO.isGroup(wa1) ? wa1
                    : !wa2.endsWith("@lid") && !ChannelWaConversationDO.isGroup(wa2) ? wa2 : null;
            if (lid != null && phone != null) {
                whatsAppService.mergeLidConversation(a, lid, phone);
            }
        }
        String savedName = cleanNickname(d.path("name").asText(null));
        String pushName = cleanNickname(StrUtil.blankToDefault(d.path("pushName").asText(null), d.path("notify").asText("")));
        if (savedName == null && pushName == null) {
            return;
        }
        for (String waId : new String[]{wa1, wa2}) {
            if (waId == null || ChannelWaConversationDO.isGroup(waId)) {
                continue;
            }
            String cacheKey = ChannelWhatsAppService.waKey(waId);
            ChannelWaConversationDO conv = convCache.get(cacheKey);
            if (conv == null) {
                conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), cacheKey);
                if (conv != null) {
                    convCache.put(cacheKey, conv);
                }
            }
            if (conv == null) {
                continue;
            }
            String next = savedName != null ? savedName : (StrUtil.isBlank(conv.getProfileName()) ? pushName : null);
            if (next != null && !next.equals(conv.getProfileName())) {
                conversationMapper.updateById(new ChannelWaConversationDO()
                        .setId(conv.getId()).setProfileName(StrUtil.subPre(next, 200)));
                channelRealtimeService.conversationChanged(conv.getId(), null, "remark");
                log.info("[contactRemarkUpdate][账号 {} 会话 {} 备注同步为「{}」]", a.getId(), conv.getId(), next);
            }
        }
    }

    private void upsert(ChannelWaAccountDO a, JsonNode d) {
        try {
            JsonNode key = d.path("key");
            String customer = contact(key);
            if (customer == null) {
                return; // 状态、频道
            }
            String lid = lidKey(key);
            if (lid != null && !lid.equals(customer)) {
                whatsAppService.mergeLidConversation(a, lid, customer); // 之前按隐藏号码导入的会话，换成真实号码
            }
            ObjectNode m = toMeta(d, customer);
            if (!isCustomer(customer) || m == null) {
                return;
            }
            boolean group = ChannelWaConversationDO.isGroup(customer);
            boolean fromMe = key.path("fromMe").asBoolean(false);
            if (group && !fromMe) {
                putSender(m, d);
            }
            if (fromMe) {
                whatsAppService.evolutionSynced(a, m, customer); // 手机上发出的消息（系统发出的按消息编号去重）
            } else {
                // 群聊的会话名是群名称（另外获取），不用发消息成员的昵称
                whatsAppService.evolutionInbound(a, m, group ? null : pushName(d));
            }
            ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), ChannelWhatsAppService.waKey(customer));
            if (conv != null && !group && (conv.getAvatarTime() == null || StrUtil.isBlank(conv.getProfileName()))) {
                avatarSoon(a); // 新会话（含手机端主动外发）：90 秒后补齐头像、昵称与 @lid 号码映射
            }
            if (group && conv != null && StrUtil.isBlank(conv.getProfileName())) {
                groupNamesSoon(a); // 新群：稍后取群名称
            }
        } catch (Exception e) {
            log.warn("[upsert][账号 {}] 消息处理失败 {}", a.getId(), d, e);
        }
    }

    /** 一条历史消息入库；返回是否是可入库的私聊消息 */
    /**
     * 会话的客户编号：普通联系人是号码（纯数字）；隐藏了手机号的联系人（@lid）有真实号码时用号码，
     * 没有时用「隐藏编号@lid」（可以照常收发消息，对方以后带上真实号码时会合并到号码会话）；
     * 群聊用「群编号@g.us」。状态、频道等返回 null。
     */
    static String contact(JsonNode key) {
        String jid = key.path("remoteJid").asText("");
        if (jid.endsWith("@g.us")) {
            return jid.trim().toLowerCase(); // 群聊：会话编号就是「群编号@g.us」
        }
        if (jid.endsWith("@lid")) {
            String alt = StrUtil.blankToDefault(key.path("remoteJidAlt").asText(null), key.path("senderPn").asText(""));
            if (alt.endsWith("@s.whatsapp.net")) {
                String phone = EvolutionClient.digits(alt);
                if (isCustomer(phone)) {
                    return phone;
                }
            }
            String lid = EvolutionClient.digits(jid);
            return isCustomer(lid) ? lid + "@lid" : null;
        }
        if (!jid.endsWith("@s.whatsapp.net")) {
            return null;
        }
        String phone = EvolutionClient.digits(jid);
        return isCustomer(phone) ? phone : null;
    }

    /** 群聊消息：在消息里记下是群里哪位成员发的（号码优先，没有号码时用隐藏编号@lid）和昵称 */
    static void putSender(ObjectNode m, JsonNode d) {
        JsonNode key = d.path("key");
        String alt = StrUtil.blankToDefault(key.path("participantAlt").asText(null), key.path("participantPn").asText(""));
        String p = key.path("participant").asText("");
        String sender = alt.endsWith("@s.whatsapp.net") ? EvolutionClient.digits(alt)
                : p.endsWith("@lid") ? EvolutionClient.digits(p) + "@lid"
                : p.endsWith("@s.whatsapp.net") ? EvolutionClient.digits(p) : null;
        if (sender != null) {
            m.put("sender", sender);
        }
        String name = pushName(d);
        if (name != null) {
            m.put("sender_name", name);
        }
    }

    /** 对方的昵称；没设置昵称时 WhatsApp 会用号码或隐藏编号代替，这种不当作昵称 */
    static String pushName(JsonNode d) {
        String n = StrUtil.trim(d.path("pushName").asText(""));
        if (n.isEmpty() || n.replaceAll("[\\s+\\-()]", "").chars().allMatch(Character::isDigit)) {
            return null;
        }
        return n;
    }

    /** 记录中带有隐藏号码标识（无论在 remoteJid、remoteJidAlt 还是 senderLid）时返回「隐藏编号@lid」，否则 null */
    static String lidKey(JsonNode key) {
        for (String field : new String[]{"remoteJid", "remoteJidAlt", "senderLid"}) {
            String jid = key.path(field).asText("");
            if (jid.endsWith("@lid")) {
                String digits = EvolutionClient.digits(jid);
                if (!digits.isEmpty()) {
                    return digits + "@lid";
                }
            }
        }
        return null;
    }

    /** 联系人是隐藏号码（@lid）且记录里没有附带真实号码（会按隐藏编号建会话） */
    static boolean lidWithoutNumber(JsonNode d) {
        JsonNode key = d.path("key");
        return key.path("remoteJid").asText("").endsWith("@lid")
                && StrUtil.isBlank(key.path("remoteJidAlt").asText(null)) && StrUtil.isBlank(key.path("senderPn").asText(null));
    }

    private boolean history(ChannelWaAccountDO a, JsonNode d) {
        try {
            JsonNode key = d.path("key");
            String customer = contact(key);
            if (customer == null) {
                return false; // 状态、频道
            }
            String lid = lidKey(key);
            if (lid != null && !lid.equals(customer)) {
                whatsAppService.mergeLidConversation(a, lid, customer);
            }
            ObjectNode m = toMeta(d, customer);
            if (!isCustomer(customer) || m == null || "reaction".equals(m.path("type").asText())) {
                return false;
            }
            boolean fromMe = key.path("fromMe").asBoolean(false);
            boolean group = ChannelWaConversationDO.isGroup(customer);
            if (group && !fromMe) {
                putSender(m, d);
            }
            return whatsAppService.evolutionHistory(a, m, customer, fromMe,
                    fromMe || group ? null : pushName(d));
        } catch (Exception e) {
            log.warn("[history][账号 {}] 聊天记录处理失败 {}", a.getId(), d, e);
            return false;
        }
    }

    private void statusUpdate(ChannelWaAccountDO a, JsonNode d) {
        if (!d.path("fromMe").asBoolean(false)) {
            return;
        }
        String status = switch (d.path("status").asText("")) {
            case "SERVER_ACK" -> "sent";
            case "DELIVERY_ACK" -> "delivered";
            case "READ", "PLAYED" -> "read";
            case "ERROR" -> "failed";
            default -> null;
        };
        String id = d.path("keyId").asText(d.path("key").path("id").asText(""));
        if (status != null && !id.isEmpty()) {
            whatsAppService.evolutionStatus(a, id, status);
        }
    }

    /** 真实客户号码：排除 WhatsApp 官方系统账号（0@s.whatsapp.net 等）这类过短的号码 */
    static boolean isCustomer(String id) {
        if (id == null) {
            return false;
        }
        if (id.endsWith("@g.us")) {
            return id.length() > 10;
        }
        String d = id.endsWith("@lid") ? id.substring(0, id.length() - 4) : id;
        return d.length() >= 6 && d.chars().allMatch(Character::isDigit);
    }

    /** 阅后即焚、限时消息、动态贴纸、评论/艾特/AI转发包装等外层壳里取出真正的消息 */
    private static final java.util.List<String> WRAPPERS = java.util.List.of("ephemeralMessage", "viewOnceMessage",
            "viewOnceMessageV2", "viewOnceMessageV2Extension", "documentWithCaptionMessage", "editedMessage",
            "lottieStickerMessage", "associatedChildMessage", "botInvokeMessage", "botForwardedMessage",
            "groupMentionedMessage", "commentMessage");

    /** Evolution（Baileys）消息转成 Meta 消息结构；不需要入库的消息（协议消息、投票等）返回 null */
    static ObjectNode toMeta(JsonNode d, String customer) {
        JsonNode msg = d.path("message");
        String type = d.path("messageType").asText("");
        boolean wasLottieWrapper = "lottieStickerMessage".equals(type);
        for (int i = 0; i < 4 && WRAPPERS.contains(type); i++) {
            if ("lottieStickerMessage".equals(type)) {
                wasLottieWrapper = true;
            }
            JsonNode wrapped = msg.path(type).path("message");
            if (wrapped.isMissingNode() || !wrapped.isObject()) {
                // lottieStickerMessage 本身在下方 switch 里可作为贴纸处理；其余空壳包装（无内层 message）直接静默忽略，避免落入「特殊消息」废气泡
                if ("lottieStickerMessage".equals(type)) {
                    break;
                }
                return null;
            }
            msg = wrapped;
            // editedMessage 内层常见 protocolMessage.editedMessage 嵌套
            if (msg.has("protocolMessage") && msg.path("protocolMessage").has("editedMessage")) {
                msg = msg.path("protocolMessage").path("editedMessage");
            }
            String inner = null;
            for (java.util.Iterator<String> it = msg.fieldNames(); it.hasNext(); ) {
                String f = it.next();
                // 群聊包装壳内常伴随 messageContextInfo / senderKeyDistributionMessage，必须跳过才能取到真正的正文/媒体字段
                if (!"messageContextInfo".equals(f) && !"senderKeyDistributionMessage".equals(f)) {
                    inner = f;
                    break;
                }
            }
            if (inner == null) {
                return null;
            }
            type = inner;
        }
        String id = d.path("key").path("id").asText("");
        if (id.isEmpty()) {
            return null;
        }
        ObjectNode o = JSON.createObjectNode();
        o.put("id", id);
        o.put("from", customer);
        o.put("timestamp", String.valueOf(d.path("messageTimestamp").asLong(System.currentTimeMillis() / 1000)));
        switch (type) {
            case "conversation", "extendedTextMessage" -> text(o, StrUtil.blankToDefault(msg.path("conversation").asText(null),
                    msg.path("extendedTextMessage").path("text").asText("")));
            case "imageMessage", "videoMessage", "ptvMessage", "audioMessage", "documentMessage", "stickerMessage", "lottieStickerMessage" -> {
                String kind = switch (type) {
                    case "lottieStickerMessage" -> "sticker";
                    case "ptvMessage" -> "video";
                    default -> type.replace("Message", "");
                };
                JsonNode src = msg.path(type);
                ObjectNode media = o.putObject(kind);
                media.put("id", "evo:" + id);
                String mime = src.path("mimetype").asText(null);
                if (StrUtil.isBlank(mime) && (wasLottieWrapper || "lottieStickerMessage".equals(type) || src.path("isLottie").asBoolean(false))) {
                    mime = "application/was";
                }
                media.put("mime_type", mime);
                if (src.hasNonNull("caption")) {
                    media.put("caption", src.path("caption").asText());
                }
                if (src.hasNonNull("fileName")) {
                    media.put("filename", src.path("fileName").asText());
                }
                o.put("type", kind);
            }
            case "locationMessage", "liveLocationMessage" -> {
                JsonNode src = msg.path(type);
                o.put("type", "location");
                o.putObject("location").put("latitude", src.path("degreesLatitude").asText())
                        .put("longitude", src.path("degreesLongitude").asText())
                        .put("name", src.path("name").asText("")).put("address", src.path("address").asText(""));
            }
            case "reactionMessage" -> {
                o.put("type", "reaction");
                o.putObject("reaction").put("emoji", msg.path("reactionMessage").path("text").asText(""));
            }
            case "contactMessage" -> {
                o.put("type", "contacts");
                com.fasterxml.jackson.databind.node.ArrayNode arr = o.putArray("contacts");
                arr.add(parseVcardContact(msg.path("contactMessage")));
            }
            case "contactsArrayMessage" -> {
                o.put("type", "contacts");
                com.fasterxml.jackson.databind.node.ArrayNode arr = o.putArray("contacts");
                JsonNode list = msg.path("contactsArrayMessage").path("contacts");
                if (list.isArray() && !list.isEmpty()) {
                    for (JsonNode c : list) {
                        arr.add(parseVcardContact(c));
                    }
                } else {
                    arr.add(parseVcardContact(msg.path("contactsArrayMessage")));
                }
            }
            case "buttonsResponseMessage" -> text(o, msg.path(type).path("selectedDisplayText").asText(""));
            case "templateButtonReplyMessage" -> text(o, msg.path(type).path("selectedDisplayText").asText(""));
            case "listResponseMessage" -> text(o, msg.path(type).path("title").asText(""));
            // 商家发来的按钮、列表、模板、互动消息：取出正文显示
            case "interactiveMessage" -> text(o, StrUtil.blankToDefault(msg.path(type).path("body").path("text").asText(null),
                    StrUtil.blankToDefault(msg.path(type).path("header").path("title").asText(null), "[互动消息]")));
            case "buttonsMessage" -> text(o, StrUtil.blankToDefault(msg.path(type).path("contentText").asText(null), "[按钮消息]"));
            case "listMessage" -> text(o, StrUtil.blankToDefault(msg.path(type).path("description").asText(null),
                    StrUtil.blankToDefault(msg.path(type).path("title").asText(null), "[列表消息]")));
            case "templateMessage" -> {
                JsonNode t = msg.path(type).path("hydratedTemplate");
                if (t.isMissingNode()) {
                    t = msg.path(type).path("hydratedFourRowTemplate");
                }
                text(o, StrUtil.blankToDefault(t.path("hydratedContentText").asText(null), "[模板消息]"));
            }
            // WhatsApp 还没把这条消息的内容同步到关联设备（常见于关联前的旧消息）
            case "placeholderMessage" -> text(o, PLACEHOLDER_TEXT);
            case "interactiveResponseMessage" -> text(o, StrUtil.blankToDefault(
                    msg.path(type).path("body").path("text").asText(null), "[互动回复]"));
            // 投票消息
            case "pollCreationMessage", "pollCreationMessageV2", "pollCreationMessageV3" -> {
                JsonNode poll = msg.path(type);
                String title = StrUtil.blankToDefault(poll.path("name").asText(null), "投票");
                java.util.List<String> opts = new java.util.ArrayList<>();
                JsonNode optArr = poll.path("options");
                if (optArr.isArray()) {
                    for (JsonNode opt : optArr) {
                        String name = opt.path("optionName").asText("");
                        if (StrUtil.isNotBlank(name)) {
                            opts.add(name);
                        }
                    }
                }
                text(o, opts.isEmpty() ? "[投票] " + title : "[投票] " + title + "\n选项：" + String.join(" / ", opts));
            }
            // WhatsApp Business 商品目录卡片
            case "productMessage" -> {
                JsonNode prod = msg.path(type).path("product");
                String title = StrUtil.blankToDefault(prod.path("title").asText(null), "商品");
                String currency = prod.path("currencyCode").asText("");
                long amt1000 = prod.path("priceAmount1000").asLong(0);
                String price = amt1000 > 0 ? String.format(" %s %.2f", currency, amt1000 / 1000.0).trim() : "";
                String desc = StrUtil.trimToEmpty(prod.path("description").asText(""));
                StringBuilder sb = new StringBuilder("[商品] ").append(title);
                if (StrUtil.isNotBlank(price)) {
                    sb.append("（").append(price).append("）");
                }
                if (StrUtil.isNotBlank(desc)) {
                    sb.append("\n").append(StrUtil.maxLength(desc, 160));
                }
                text(o, sb.toString());
            }
            // WhatsApp Business 购物车询盘订单
            case "orderMessage" -> {
                JsonNode ord = msg.path(type);
                int count = ord.path("itemCount").asInt(0);
                String currency = ord.path("totalCurrencyCode").asText("");
                long amt1000 = ord.path("totalAmount1000").asLong(0);
                String msgText = StrUtil.trimToEmpty(ord.path("message").asText(""));
                StringBuilder sb = new StringBuilder("[询盘订单]");
                if (count > 0) {
                    sb.append(" 共 ").append(count).append(" 件商品");
                }
                if (amt1000 > 0) {
                    sb.append("，合计 ").append(StrUtil.blankToDefault(currency, "")).append(String.format(" %.2f", amt1000 / 1000.0));
                }
                if (StrUtil.isNotBlank(msgText)) {
                    sb.append("\n").append(msgText);
                }
                text(o, sb.toString());
            }
            // 群聊邀请卡片
            case "groupInviteMessage" -> {
                JsonNode inv = msg.path(type);
                String gName = StrUtil.blankToDefault(inv.path("groupName").asText(null), "WhatsApp 群聊");
                String code = inv.path("inviteCode").asText("");
                String cap = StrUtil.trimToEmpty(inv.path("caption").asText(""));
                StringBuilder sb = new StringBuilder("[群聊邀请] ").append(gName);
                if (StrUtil.isNotBlank(cap)) {
                    sb.append("\n").append(cap);
                }
                if (StrUtil.isNotBlank(code)) {
                    sb.append("\nhttps://chat.whatsapp.com/").append(code);
                }
                text(o, sb.toString());
            }
            // 日历日程 / 会议邀请
            case "eventMessage" -> {
                JsonNode ev = msg.path(type);
                String name = StrUtil.blankToDefault(ev.path("name").asText(null), "日程邀请");
                String desc = StrUtil.trimToEmpty(ev.path("description").asText(""));
                String loc = StrUtil.trimToEmpty(ev.path("location").path("name").asText(""));
                StringBuilder sb = new StringBuilder("[日程] ").append(name);
                if (StrUtil.isNotBlank(loc)) {
                    sb.append("\n地点：").append(loc);
                }
                if (StrUtil.isNotBlank(desc)) {
                    sb.append("\n").append(desc);
                }
                text(o, sb.toString());
            }
            // WhatsApp 频道邀请卡片
            case "newsletterAdminInviteMessage", "newsletterFollowerInviteMessageV2" -> {
                JsonNode inv = msg.path(type);
                String nName = StrUtil.blankToDefault(inv.path("newsletterName").asText(null), "WhatsApp 频道");
                String cap = StrUtil.trimToEmpty(inv.path("caption").asText(""));
                text(o, StrUtil.isNotBlank(cap) ? "[频道邀请] " + nName + "\n" + cap : "[频道邀请] " + nName);
            }
            // 语音 / 视频通话记录
            case "call", "callLogMesssage", "callLogMessage", "bcallMessage" -> text(o, "[语音/视频通话]");
            // 纯协议、相册头、群动态提醒、加密子回执类消息：静默忽略，不产生空白或报错气泡
            case "protocolMessage", "senderKeyDistributionMessage", "messageContextInfo", "pollUpdateMessage",
                 "keepInChatMessage", "pinInChatMessage", "albumMessage", "encReactionMessage",
                 "encEventResponseMessage", "eventResponseMessage", "encCommentMessage",
                 "statusMentionMessage", "groupStatusMentionMessage", "groupStatusMessage", "groupStatusMessageV2",
                 "secretEncryptedMessage", "stickerSyncRmrMessage", "messageHistoryBundle", "messageHistoryNotice",
                 "limitSharingMessage", "requestPhoneNumberMessage", "sharePhoneNumberMessage", "unknown", "" -> {
                return null;
            }
            default -> {
                // 兜底：若未知消息类型内部含常见文本字段则尽量提取，避免直接报错
                JsonNode raw = msg.path(type);
                String fallback = StrUtil.blankToDefault(raw.path("text").asText(null),
                        StrUtil.blankToDefault(raw.path("caption").asText(null),
                                StrUtil.blankToDefault(raw.path("title").asText(null),
                                        raw.path("body").path("text").asText(null))));
                if (StrUtil.isNotBlank(fallback)) {
                    text(o, fallback);
                } else {
                    o.put("type", type);
                }
            }
        }
        return o;
    }

    static final String PLACEHOLDER_TEXT = "[这条消息在电脑端看不到，请在手机 WhatsApp 上查看]";

    /** 解析 WhatsApp contactMessage / contactsArrayMessage 里的 vCard，转换为标准 Meta contacts 结构 */
    private static ObjectNode parseVcardContact(JsonNode src) {
        ObjectNode contact = JSON.createObjectNode();
        String displayName = StrUtil.trimToEmpty(src.path("displayName").asText(""));
        String vcard = src.path("vcard").asText("");
        String fn = "";
        String org = "";
        com.fasterxml.jackson.databind.node.ArrayNode phones = contact.putArray("phones");
        com.fasterxml.jackson.databind.node.ArrayNode emails = contact.putArray("emails");
        java.util.Set<String> seenPhones = new java.util.LinkedHashSet<>();

        if (StrUtil.isNotBlank(vcard)) {
            // 展开 vCard 折行（CRLF/LF 后跟空格或 Tab）
            String unfolded = vcard.replaceAll("\\r?\\n[ \\t]", "");
            for (String rawLine : unfolded.split("\\r?\\n")) {
                int colon = rawLine.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String left = rawLine.substring(0, colon).trim();
                String val = rawLine.substring(colon + 1).trim();
                if (val.isEmpty()) {
                    continue;
                }
                // 去掉 item1. / item2. 等 iOS/WhatsApp 分组前缀
                String upperLeft = left.toUpperCase();
                int dot = upperLeft.indexOf('.');
                String propFull = dot >= 0 ? upperLeft.substring(dot + 1) : upperLeft;
                String propName = propFull.contains(";") ? propFull.substring(0, propFull.indexOf(';')) : propFull;

                if ("FN".equals(propName) && fn.isEmpty()) {
                    fn = val;
                } else if ("ORG".equals(propName) && org.isEmpty()) {
                    org = val.replaceAll(";+$", "").replace(';', ' ').trim();
                } else if ("EMAIL".equals(propName)) {
                    emails.addObject().put("email", val);
                } else if ("TEL".equals(propName)) {
                    String waid = "";
                    java.util.regex.Matcher wm = java.util.regex.Pattern.compile("(?i)waid=([0-9]+)").matcher(left);
                    if (wm.find()) {
                        waid = wm.group(1);
                    }
                    String digits = val.replaceAll("[^0-9]", "");
                    String key = StrUtil.blankToDefault(waid, digits);
                    if (StrUtil.isNotBlank(key) && seenPhones.add(key)) {
                        ObjectNode p = phones.addObject();
                        p.put("phone", val);
                        if (StrUtil.isNotBlank(waid)) {
                            p.put("wa_id", waid);
                        }
                    }
                }
            }
        }
        String finalName = StrUtil.blankToDefault(displayName, StrUtil.blankToDefault(fn, "联系人"));
        contact.putObject("name").put("formatted_name", finalName);
        if (StrUtil.isNotBlank(org)) {
            contact.putObject("org").put("company", org);
        }
        return contact;
    }

    private static void text(ObjectNode o, String body) {
        o.put("type", "text");
        o.putObject("text").put("body", body);
    }

    // ==================== 发送与媒体 ====================

    /**
     * 查询号码是否已注册 WhatsApp（仅扫码接入的 Evolution 账号可查）。
     * 返回 true 已注册、false 未注册、null 无法确定（缺项 / 非布尔 / 畸形）；
     * HTTP 错误、超时等抛 {@link WaGraphClient.WaApiException}，由调用方按「暂时无法验证」降级处理。
     */
    public Boolean checkNumber(ChannelWaAccountDO a, String digits) {
        requireEnabled();
        return EvolutionClient.checkNumber(cfg(), a.getPhoneNumberId(), digits);
    }

    public String sendText(ChannelWaAccountDO a, String to, String text) {
        requireEnabled();
        return EvolutionClient.sendText(cfg(), a.getPhoneNumberId(), to, text);
    }

    /** 建群，返回群 JID */
    public String createGroup(ChannelWaAccountDO a, String subject, java.util.List<String> participants) {
        requireEnabled();
        return EvolutionClient.createGroup(cfg(), a.getPhoneNumberId(), subject, participants);
    }

    public String sendMedia(ChannelWaAccountDO a, String to, String kind, byte[] content, String mimeType,
                            String fileName, String caption) {
        requireEnabled();
        return EvolutionClient.sendMedia(cfg(), a.getPhoneNumberId(), to, kind, content, mimeType, fileName, caption);
    }

    public EvolutionClient.Media download(ChannelWaAccountDO a, String messageId) {
        return download(a, messageId, null, null);
    }

    public EvolutionClient.Media download(ChannelWaAccountDO a, String messageId, String remoteJid, Boolean fromMe) {
        requireEnabled();
        return EvolutionClient.downloadMedia(cfg(), a.getPhoneNumberId(), messageId, remoteJid, fromMe);
    }

}
