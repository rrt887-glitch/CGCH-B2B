package cn.iocoder.yudao.module.channel.service.socialapi;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.dal.dataobject.socialapi.ChannelSocialApiBrandDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.socialapi.ChannelSocialApiBrandMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.framework.socialapi.ChannelSocialApiProperties;
import cn.iocoder.yudao.module.channel.service.event.ChannelInboundEvent;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import cn.iocoder.yudao.module.system.service.tenant.TenantService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;

/**
 * SocialAPI（官方 Meta 托管连接器）接入：
 * 客户走 Facebook 官方授权（零安装），我们通过 webhook 收私信、通过 REST 发私信。
 */
@Service
@Slf4j
public class ChannelSocialApiService {

    private static final String STATE_KEY = "cgch:socialapi:state:";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Resource
    private ChannelSocialApiProperties props;
    @Resource
    private ChannelSocialApiBrandMapper brandMapper;
    @Resource
    private ChannelWaAccountMapper accountMapper;
    @Resource
    private ChannelWaConversationMapper conversationMapper;
    @Resource
    private ChannelWaMessageMapper messageMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private ApplicationEventPublisher eventPublisher;
    @Resource
    private TenantService tenantService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantGuard channelTenantGuard;

    public boolean enabled() {
        return props.ready();
    }

    /** 后端启动后异步把历史 tenant-xxx 品牌自动同步为真实租户名称，无需手动重新绑定渠道 */
    @EventListener(ApplicationReadyEvent.class)
    public void syncExistingBrandNamesOnStartup() {
        if (!props.ready()) {
            return;
        }
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                List<ChannelSocialApiBrandDO> localBrands = TenantUtils.executeIgnore(() -> brandMapper.selectList());
                Map<String, Long> tenantByBrandId = new java.util.HashMap<>();
                if (localBrands != null) {
                    for (ChannelSocialApiBrandDO row : localBrands) {
                        if (row.getTenantId() != null && StrUtil.isNotBlank(row.getBrandId())) {
                            tenantByBrandId.put(row.getBrandId(), row.getTenantId());
                        }
                    }
                }
                JsonNode remoteList = SocialApiClient.listBrands(props);
                JsonNode data = remoteList.path("data");
                log.info("[syncBrandNames][开始同步 SocialAPI 品牌名称：远端 {} 个，本地映射 {} 条]",
                        data.isArray() ? data.size() : 0, tenantByBrandId.size());
                if (!data.isArray()) {
                    return;
                }
                for (JsonNode b : data) {
                    String brandId = StrUtil.trim(b.path("id").asText(""));
                    String currentName = StrUtil.trim(b.path("name").asText(""));
                    if (StrUtil.isBlank(brandId)) {
                        continue;
                    }
                    // 优先按本地映射找租户；若远端仍叫 tenant-123（如历史残留未入表），直接解析编号兜底
                    Long tenantId = tenantByBrandId.get(brandId);
                    if (tenantId == null && currentName.matches("tenant-\\d+")) {
                        tenantId = Long.valueOf(currentName.substring("tenant-".length()));
                    }
                    if (tenantId == null) {
                        continue;
                    }
                    String desiredName = resolveBrandName(tenantId);
                    if (!desiredName.equals(currentName) && !desiredName.equals("tenant-" + tenantId)) {
                        try {
                            SocialApiClient.updateBrand(props, brandId, desiredName);
                            log.info("[syncBrandNames][启动同步：已将 SocialAPI 品牌 {}（{}）重命名为「{}」]",
                                    brandId, currentName, desiredName);
                        } catch (Exception e) {
                            log.warn("[syncBrandNames][SocialAPI 品牌 {} 重命名为「{}」失败：{}]",
                                    brandId, desiredName, e.getMessage());
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[syncBrandNames][启动同步 SocialAPI 品牌名称失败：{}]", e.getMessage());
            }
        });
    }

    // ==================== 连接 ====================

    /** 第 1 步：给当前租户建 brand（没有的话），返回授权地址 */
    public Map<String, Object> startConnect(Long userId, String platform) {
        if (!props.ready()) {
            throw ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL,
                    "还没有配置 SocialAPI（cgch.socialapi.api-key）");
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        String brandId = ensureBrand(tenantId);
        String targetPlatform = StrUtil.blankToDefault(platform, "facebook");
        // 重新绑定前自动清理 SocialAPI 侧残留的孤儿账号（本地已解绑但远端仍为 Connected 的账号），避免重绑冲突
        cleanupOrphanedRemoteAccounts(brandId, targetPlatform);
        String state = IdUtil.fastSimpleUUID();
        stringRedisTemplate.opsForValue().set(STATE_KEY + state, tenantId + ":" + userId, 30, TimeUnit.MINUTES);
        String base = StrUtil.removeSuffix(StrUtil.blankToDefault(props.getPublicBase(), ""), "/");
        if (StrUtil.isBlank(base)) {
            throw ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL,
                    "没有配置对外访问地址（PUBLIC_BASE_URL），无法生成 Facebook 回调地址");
        }
        String redirect = base + props.getCallbackPath();
        JsonNode r;
        try {
            r = SocialApiClient.connect(props, targetPlatform, brandId, redirect, state);
        } catch (SocialApiClient.SocialApiException e) {
            throw ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL, e.getMessage());
        }
        String authUrl = r.path("auth_url").asText("");
        if (StrUtil.isBlank(authUrl)) {
            throw ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL,
                    "SocialAPI 没有返回授权地址：" + r.path("message").asText(""));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("authUrl", authUrl);
        return m;
    }

    private String resolveBrandName(Long tenantId) {
        try {
            TenantDO tenant = TenantUtils.executeIgnore(() -> tenantService.getTenant(tenantId));
            if (tenant != null && StrUtil.isNotBlank(tenant.getName())) {
                return StrUtil.maxLength(StrUtil.trim(tenant.getName()), 120);
            }
        } catch (Exception e) {
            log.warn("[resolveBrandName][查询租户 {} 名称失败，回退默认名] {}", tenantId, e.getMessage());
        }
        return "tenant-" + tenantId;
    }

    private String ensureBrand(Long tenantId) {
        String desiredName = resolveBrandName(tenantId);
        ChannelSocialApiBrandDO saved = brandMapper.selectById(tenantId);
        if (saved != null && StrUtil.isNotBlank(saved.getBrandId())) {
            // 校验品牌在 SocialAPI 侧是否还存在（后台手动删除、账号切换都会让它失效）
            try {
                JsonNode list = SocialApiClient.listBrands(props);
                JsonNode matched = null;
                for (JsonNode b : list.path("data")) {
                    if (saved.getBrandId().equals(b.path("id").asText())) {
                        matched = b;
                        break;
                    }
                }
                if (matched != null) {
                    String currentName = StrUtil.trim(matched.path("name").asText(""));
                    if (!desiredName.equals(currentName) && !desiredName.equals("tenant-" + tenantId)) {
                        try {
                            SocialApiClient.updateBrand(props, saved.getBrandId(), desiredName);
                            log.info("[ensureBrand][已将 SocialAPI 品牌 {} 同步命名为「{}」]", saved.getBrandId(), desiredName);
                        } catch (Exception ignored) {
                            // SocialAPI 侧不支持或暂不可改名时静默保留原名，不影响授权流程
                        }
                    }
                    return saved.getBrandId();
                }
                log.warn("[ensureBrand][本地记录的品牌 {} 在 SocialAPI 已不存在，重新创建]", saved.getBrandId());
            } catch (Exception e) {
                // 查询失败时不要乱建品牌，先用本地记录（避免网络抖动导致品牌翻倍）
                log.warn("[ensureBrand][查询品牌失败，沿用本地记录 {}：{}]", saved.getBrandId(), e.getMessage());
                return saved.getBrandId();
            }
        }
        String brandId = SocialApiClient.createBrand(props, desiredName);
        if (StrUtil.isBlank(brandId)) {
            throw new IllegalStateException("SocialAPI 创建品牌失败");
        }
        if (saved != null) {
            brandMapper.updateById(new ChannelSocialApiBrandDO().setTenantId(tenantId).setBrandId(brandId));
        } else {
            brandMapper.insert(ChannelSocialApiBrandDO.builder().tenantId(tenantId).brandId(brandId).build());
        }
        return brandId;
    }

    /** 第 2 步：授权回调。status=success 直接绑；selection_required 自动勾选所有可分配 Page */
    @Transactional(rollbackFor = Exception.class)
    public Long handleCallback(String status, String accountId, String connectionId, String state) {
        String saved = StrUtil.isBlank(state) ? null : stringRedisTemplate.opsForValue().getAndDelete(STATE_KEY + state);
        if (saved == null) {
            throw new IllegalStateException("授权链接已过期，请回到渠道页重新连接");
        }
        String[] parts = saved.split(":");
        Long tenantId = Long.valueOf(parts[0]);
        Long userId = Long.valueOf(parts[1]);
        String resolvedAccountId = accountId;
        if ("selection_required".equals(status)) {
            JsonNode pending = SocialApiClient.pending(props, connectionId);
            ArrayNode pageIds = JSON.createArrayNode();
            for (JsonNode p : pending.path("pages")) {
                if (p.path("assignable").asBoolean(true)) {
                    pageIds.add(p.path("platform_page_id").asText());
                }
            }
            if (pageIds.isEmpty()) {
                throw new IllegalStateException("这个 Facebook 登录没有可接入的 Page");
            }
            JsonNode sel = SocialApiClient.selectPages(props, connectionId, pageIds);
            resolvedAccountId = sel.path("account_id").asText("");
        }
        if (StrUtil.isBlank(resolvedAccountId)) {
            throw new IllegalStateException("授权没有返回账号编号");
        }
        String accId = resolvedAccountId;
        return TenantUtils.execute(tenantId, () -> bindAccount(accId, userId));
    }

    /** SocialAPI 平台 → 本地渠道平台 */
    private static String localPlatform(JsonNode acc) {
        String platform = acc.path("platform").asText("");
        return switch (platform) {
            case "instagram" -> ChannelWaAccountDO.PLATFORM_INSTAGRAM;
            case "tiktok" -> ChannelWaAccountDO.PLATFORM_TIKTOK;
            default -> ChannelWaAccountDO.PLATFORM_MESSENGER;
        };
    }

    public record ReleaseResult(int accounts, boolean brandDeleted) {}

    /**
     * 释放指定租户在 SocialAPI 占用的全部托管账号与品牌（Brand），保留本地历史会话记录。
     * 用于：租户到期超 15 天宽限期自动回收、删除租户、或平台运营手动点击「释放渠道」。
     */
    public ReleaseResult releaseTenantResources(Long tenantId) {
        if (!props.ready() || tenantId == null) {
            return new ReleaseResult(0, false);
        }
        return TenantUtils.execute(tenantId, () -> {
            int releasedAccounts = 0;
            java.util.Set<String> disconnectedIds = new java.util.HashSet<>();
            // 1. 断开本地记录的 SocialAPI 渠道账号，并标记本地账号停用（保留历史会话可查）
            List<ChannelWaAccountDO> localAccounts = accountMapper.selectList();
            if (localAccounts != null) {
                for (ChannelWaAccountDO a : localAccounts) {
                    if (!a.isSocialApi()) {
                        continue;
                    }
                    boolean activeLocal = Boolean.TRUE.equals(a.getEnabled())
                            || !ChannelWaAccountDO.CONN_CLOSE.equals(a.getConnState());
                    if (activeLocal && StrUtil.isNotBlank(a.getPhoneNumberId())) {
                        try {
                            SocialApiClient.disconnect(props, a.getPhoneNumberId());
                            releasedAccounts++;
                            disconnectedIds.add(a.getPhoneNumberId());
                        } catch (Exception e) {
                            log.info("[releaseTenantResources][租户 {} 断开账号 {}] {}",
                                    tenantId, a.getPhoneNumberId(), e.getMessage());
                        }
                        accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId())
                                .setEnabled(false).setConnState(ChannelWaAccountDO.CONN_CLOSE));
                    }
                }
            }
            // 2. 清理该租户在 SocialAPI 的 Brand（先断开该 Brand 下残余远端账号，再删 Brand 与本地映射）
            boolean brandDeleted = false;
            ChannelSocialApiBrandDO brand = brandMapper.selectCurrent();
            if (brand != null && StrUtil.isNotBlank(brand.getBrandId())) {
                String brandId = brand.getBrandId();
                try {
                    JsonNode remoteAccs = SocialApiClient.listAccounts(props, brandId);
                    JsonNode arr = remoteAccs.isArray() ? remoteAccs : remoteAccs.path("data");
                    if (arr.isArray()) {
                        for (JsonNode item : arr) {
                            String aid = StrUtil.trim(item.path("id").asText(""));
                            if (StrUtil.isNotBlank(aid) && disconnectedIds.add(aid)) {
                                try {
                                    SocialApiClient.disconnect(props, aid);
                                    releasedAccounts++;
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    log.info("[releaseTenantResources][租户 {} 拉取品牌 {} 残余账号失败] {}",
                            tenantId, brandId, e.getMessage());
                }
                try {
                    SocialApiClient.deleteBrand(props, brandId);
                    // 该表主键是 tenant_id（一个租户一行），没有 id 字段
                    brandMapper.deleteById(brand.getTenantId());
                    brandDeleted = true;
                    log.info("[releaseTenantResources][租户 {} 已释放 SocialAPI 品牌 {} 及 {} 个账号]",
                            tenantId, brandId, releasedAccounts);
                } catch (Exception e) {
                    log.warn("[releaseTenantResources][租户 {} 删除品牌 {} 失败] {}",
                            tenantId, brandId, e.getMessage());
                }
            }
            return new ReleaseResult(releasedAccounts, brandDeleted);
        });
    }

    /** 绑定（或更新）一个 SocialAPI 账号到本租户（严格校验跨租户归属，防劫持） */
    public Long bindAccount(String accountId, Long userId) {
        Long currentTenantId = TenantContextHolder.getTenantId();
        JsonNode acc = fetchAccount(accountId);
        // 1. 若当前租户已映射 SocialAPI brand_id，且远端账号携带 brand_id，校验归属一致
        String remoteBrandId = StrUtil.trim(acc.path("brand_id").asText(""));
        if (StrUtil.isNotBlank(remoteBrandId)) {
            ChannelSocialApiBrandDO localBrand = brandMapper.selectCurrent();
            if (localBrand != null && StrUtil.isNotBlank(localBrand.getBrandId())
                    && !remoteBrandId.equals(localBrand.getBrandId())) {
                throw ServiceExceptionUtil.exception(AI_LLM_FAIL, "该 SocialAPI 账号不属于当前公司，禁止跨公司绑定");
            }
        }
        // 2. 全局跨租户查重，防止把其他租户已绑定的账号抢绑到当前租户
        ChannelWaAccountDO globalExist = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(accountId));
        if (globalExist != null && currentTenantId != null && !currentTenantId.equals(globalExist.getTenantId())) {
            throw ServiceExceptionUtil.exception(AI_LLM_FAIL, "该渠道账号已绑定到其他公司，无法重复绑定");
        }
        String name = StrUtil.blankToDefault(acc.path("name").asText(null), acc.path("username").asText(null));
        String platform = localPlatform(acc);
        ChannelWaAccountDO exist = accountMapper.selectByPhoneNumberId(accountId);
        if (exist == null) {
            ChannelWaAccountDO row = ChannelWaAccountDO.builder()
                    .platform(platform)
                    .authType(ChannelWaAccountDO.AUTH_SOCIALAPI)
                    .phoneNumberId(accountId)
                    .displayPhone(StrUtil.subPre(StrUtil.blankToDefault(name, accountId), 64))
                    .userId(userId)
                    .enabled(true)
                    .connState(ChannelWaAccountDO.CONN_OPEN)
                    .build();
            accountMapper.insert(row);
            log.info("[bindAccount][租户 {} 接入 SocialAPI 账号 {}]", currentTenantId, accountId);
            return row.getId();
        }
        accountMapper.updateById(new ChannelWaAccountDO().setId(exist.getId())
                .setAuthType(ChannelWaAccountDO.AUTH_SOCIALAPI)
                .setPlatform(localPlatform(acc))
                .setDisplayPhone(StrUtil.subPre(StrUtil.blankToDefault(name, accountId), 64))
                .setConnState(ChannelWaAccountDO.CONN_OPEN).setEnabled(true));
        return exist.getId();
    }

    private JsonNode fetchAccount(String accountId) {
        try {
            return SocialApiClient.getAccount(props, accountId);
        } catch (Exception e) {
            // 单查不支持时退回列表查
            JsonNode list = SocialApiClient.listAccounts(props, null);
            for (JsonNode a : list.path("data")) {
                if (accountId.equals(a.path("id").asText())) {
                    return a;
                }
            }
            throw new IllegalStateException("SocialAPI 查不到账号 " + accountId + "：" + e.getMessage());
        }
    }

    // ==================== Webhook ====================

    /** 处理 webhook（调用方已验签）：返回 true 表示已处理 */
    @Transactional(rollbackFor = Exception.class)
    public boolean handleWebhook(String rawBody) {
        JsonNode root;
        try {
            root = JSON.readTree(rawBody);
        } catch (Exception e) {
            return false;
        }
        String event = root.path("event").asText("");
        JsonNode data = root.path("data");
        switch (event) {
            case "dm.received" -> ingest(data, true);
            case "dm.sent" -> ingest(data, false);
            case "comment.received" -> ingestComment(data);
            case "account.connected" -> onAccountState(data, ChannelWaAccountDO.CONN_OPEN);
            case "account.disconnected" -> onAccountState(data, ChannelWaAccountDO.CONN_CLOSE);
            default -> {
                return false;
            }
        }
        return true;
    }

    private void onAccountState(JsonNode data, String state) {
        String accountId = data.path("account_id").asText("");
        if (StrUtil.isBlank(accountId)) {
            return;
        }
        ChannelWaAccountDO acc = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(accountId));
        if (acc == null) {
            return;
        }
        TenantUtils.execute(acc.getTenantId(), () ->
                accountMapper.updateById(new ChannelWaAccountDO().setId(acc.getId()).setConnState(state)));
    }

    /** 把一条私信写进会话；同一个 platform_id 只写一次 */
    private void ingest(JsonNode d, boolean inbound) {
        String accountId = d.path("account_id").asText("");
        if (StrUtil.isBlank(accountId)) {
            return;
        }
        ChannelWaAccountDO acc = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(accountId));
        if (acc == null) {
            log.debug("[ingest][未找到 SocialAPI 账号 {}，忽略]", accountId);
            return;
        }
        String platformId = d.path("platform_id").asText("");
        String conversationId = d.path("conversation_id").asText("");
        String text = d.path("content").path("text").asText("");
        JsonNode author = d.path("author");
        String authorId = StrUtil.blankToDefault(author.path("id").asText(""), "unknown");
        String authorName = StrUtil.blankToDefault(author.path("name").asText(null), author.path("username").asText(null));
        LocalDateTime time = parseTime(d.path("received_at").asText(""));

        if (!channelTenantGuard.isActive(acc.getTenantId())) {
            return; // 租户已停用或已到期，忽略外部消息推送
        }
        TenantUtils.execute(acc.getTenantId(), () -> {
            ChannelWaConversationDO conv = StrUtil.isBlank(conversationId) ? null
                    : conversationMapper.selectListByAccountIdAndProviderChatId(acc.getId(), conversationId)
                            .stream().findFirst().orElse(null);
            if (conv == null) {
                conv = conversationMapper.selectByAccountIdAndWaId(acc.getId(), authorId);
            }
            if (conv == null) {
                ChannelWaConversationDO row = ChannelWaConversationDO.builder()
                        .accountId(acc.getId())
                        .platform(StrUtil.blankToDefault(acc.getPlatform(), ChannelWaAccountDO.PLATFORM_MESSENGER))
                        .waId(authorId)
                        .providerChatId(StrUtil.blankToDefault(conversationId, null))
                        .profileName(StrUtil.maxLength(authorName, 100))
                        .unreadCount(0)
                        .build();
                try {
                    conversationMapper.insert(row);
                } catch (Exception e) {
                    row = conversationMapper.selectByAccountIdAndWaId(acc.getId(), authorId);
                }
                conv = row;
            }
            if (conv == null) {
                return;
            }
            if (StrUtil.isBlank(conv.getProviderChatId()) && StrUtil.isNotBlank(conversationId)) {
                conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                        .setProviderChatId(conversationId));
            }
            if (StrUtil.isNotBlank(platformId) && messageMapper.selectByWaMessageId(acc.getId(), platformId) != null) {
                return; // 重复投递
            }
            LocalDateTime msgTime = time == null ? LocalDateTime.now() : time;
            // dm.sent 回显去重：本系统通过 sendText 发出的消息已即时入库，若 SocialAPI 返回的 ID 与 webhook platform_id 不一致，
            // 按「最近 3 分钟内同方向同正文」合并回填 waMessageId，防止会话窗出现两条一模一样的蓝色发出气泡。
            if (!inbound && StrUtil.isNotBlank(text)) {
                String trimmed = text.trim();
                List<ChannelWaMessageDO> recent = messageMapper.selectRecent(conv.getId(), null, 8);
                for (int i = recent.size() - 1; i >= 0; i--) {
                    ChannelWaMessageDO existing = recent.get(i);
                    if (existing.getDirection() != null
                            && existing.getDirection() == ChannelWaMessageDO.DIRECTION_OUT
                            && existing.getTextBody() != null
                            && existing.getTextBody().trim().equals(trimmed)
                            && existing.getMessageTime() != null
                            && Math.abs(java.time.Duration.between(existing.getMessageTime(), msgTime).getSeconds()) <= 180) {
                        if (StrUtil.isNotBlank(platformId)
                                && (StrUtil.isBlank(existing.getWaMessageId())
                                || existing.getWaMessageId().startsWith("sapi_out_"))) {
                            messageMapper.updateById(new ChannelWaMessageDO()
                                    .setId(existing.getId())
                                    .setWaMessageId(platformId));
                        }
                        return;
                    }
                }
            }
            ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                    .accountId(acc.getId()).conversationId(conv.getId())
                    .direction(inbound ? ChannelWaMessageDO.DIRECTION_IN : ChannelWaMessageDO.DIRECTION_OUT)
                    .waMessageId(StrUtil.blankToDefault(platformId, null))
                    .type("text").textBody(StrUtil.maxLength(text, 4000))
                    .senderName(authorName)
                    .messageTime(msgTime)
                    .status(ChannelWaMessageDO.STATUS_SENT)
                    .build();
            messageMapper.insert(msg);
            ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                    .setLastMessageTime(msg.getMessageTime())
                    .setLastMessagePreview(StrUtil.maxLength(text, 100))
                    .setProviderChatId(StrUtil.blankToDefault(conv.getProviderChatId(), conversationId));
            if (inbound) {
                upd.setLastInboundTime(msg.getMessageTime())
                        .setUnreadCount((conv.getUnreadCount() == null ? 0 : conv.getUnreadCount()) + 1);
            }
            conversationMapper.updateById(upd);
            if (inbound) {
                eventPublisher.publishEvent(new ChannelInboundEvent("whatsapp", conv.getId(), msg.getId(), acc.getTenantId()));
            }
        });
    }

    private static LocalDateTime parseTime(String iso) {
        if (StrUtil.isBlank(iso)) {
            return null;
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(iso), ZoneId.systemDefault());
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 评论（TikTok） ====================

    /** 评论事件：按「评论人」建会话，消息里带评论编号与视频编号，回复时按评论回复 */
    private void ingestComment(JsonNode d) {
        String accountId = d.path("account_id").asText("");
        if (StrUtil.isBlank(accountId)) {
            return;
        }
        ChannelWaAccountDO acc = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(accountId));
        if (acc == null) {
            log.debug("[ingestComment][未找到 SocialAPI 账号 {}，忽略]", accountId);
            return;
        }
        String commentId = d.path("id").asText("");
        String postId = d.path("platform_post_id").asText("");
        String text = d.path("content").path("text").asText("");
        JsonNode author = d.path("author");
        String authorId = StrUtil.blankToDefault(author.path("id").asText(""), "unknown");
        String authorName = StrUtil.blankToDefault(author.path("name").asText(null), author.path("username").asText(null));
        String waId = "tt_" + authorId;
        LocalDateTime time = parseTime(d.path("received_at").asText(""));

        if (!channelTenantGuard.isActive(acc.getTenantId())) {
            return; // 租户已停用或已到期，忽略外部消息推送
        }
        TenantUtils.execute(acc.getTenantId(), () -> {
            ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(acc.getId(), waId);
            if (conv == null) {
                ChannelWaConversationDO row = ChannelWaConversationDO.builder()
                        .accountId(acc.getId())
                        .platform(ChannelWaAccountDO.PLATFORM_TIKTOK)
                        .waId(waId)
                        .providerChatId(StrUtil.blankToDefault(postId, null))
                        .profileName(StrUtil.maxLength(authorName, 100))
                        .unreadCount(0)
                        .build();
                try {
                    conversationMapper.insert(row);
                } catch (Exception e) {
                    row = conversationMapper.selectByAccountIdAndWaId(acc.getId(), waId);
                }
                conv = row;
            }
            if (conv == null) {
                return;
            }
            if (StrUtil.isNotBlank(commentId) && messageMapper.selectByWaMessageId(acc.getId(), commentId) != null) {
                return; // 重复投递
            }
            ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                    .accountId(acc.getId()).conversationId(conv.getId())
                    .direction(ChannelWaMessageDO.DIRECTION_IN)
                    .waMessageId(StrUtil.blankToDefault(commentId, null))
                    .mediaId(StrUtil.blankToDefault(postId, null))
                    .type("text").textBody(StrUtil.maxLength(text, 4000))
                    .senderName(authorName)
                    .messageTime(time == null ? LocalDateTime.now() : time)
                    .status(ChannelWaMessageDO.STATUS_SENT)
                    .build();
            messageMapper.insert(msg);
            ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                    .setLastMessageTime(msg.getMessageTime())
                    .setLastMessagePreview(StrUtil.maxLength(text, 100))
                    .setProviderChatId(StrUtil.blankToDefault(postId, conv.getProviderChatId()))
                    .setLastInboundTime(msg.getMessageTime())
                    .setUnreadCount((conv.getUnreadCount() == null ? 0 : conv.getUnreadCount()) + 1);
            conversationMapper.updateById(upd);
        });
    }

    /** 回复 TikTok 评论：用会话里最后一条来信的评论编号 */
    public String replyComment(ChannelWaAccountDO account, ChannelWaConversationDO conv, String text) {
        java.util.List<ChannelWaMessageDO> recent = messageMapper.selectRecent(conv.getId(), null, 50);
        ChannelWaMessageDO last = null;
        for (int i = recent.size() - 1; i >= 0; i--) {
            ChannelWaMessageDO m = recent.get(i);
            if (ChannelWaMessageDO.DIRECTION_IN == (m.getDirection() == null ? 0 : m.getDirection())
                    && StrUtil.isNotBlank(m.getWaMessageId())) {
                last = m;
                break;
            }
        }
        if (last == null) {
            throw new IllegalStateException("这个会话里还没有可回复的评论");
        }
        String postId = StrUtil.blankToDefault(last.getMediaId(), conv.getProviderChatId());
        JsonNode r = SocialApiClient.replyComment(props, account.getPhoneNumberId(), postId,
                last.getWaMessageId(), text);
        String id = r.path("comment_id").asText("");
        return StrUtil.blankToDefault(id, "sapi_cmt_out_" + IdUtil.fastSimpleUUID());
    }

    // ==================== 发送 ====================

    /** 在会话里发一条文本（会话必须已有 providerChatId） */
    public String sendText(ChannelWaAccountDO account, ChannelWaConversationDO conv, String text) {
        if (!account.isSocialApi()) {
            throw new IllegalStateException("不是 SocialAPI 账号");
        }
        if (StrUtil.isBlank(account.getPhoneNumberId())) {
            throw new IllegalStateException("该社媒账号缺少 SocialAPI account_id，请重新授权绑定");
        }
        if (StrUtil.isBlank(conv.getProviderChatId())) {
            throw new IllegalStateException("这个会话还没有 SocialAPI 会话编号，等客户先发一条消息");
        }
        JsonNode r = SocialApiClient.sendMessage(props, account.getPhoneNumberId(), conv.getProviderChatId(), text);
        String id = StrUtil.blankToDefault(r.path("platform_id").asText(""),
                StrUtil.blankToDefault(r.path("data").path("platform_id").asText(""),
                        StrUtil.blankToDefault(r.path("message_id").asText(""),
                                r.path("data").path("message_id").asText(""))));
        return StrUtil.blankToDefault(id, "sapi_out_" + IdUtil.fastSimpleUUID());
    }

    /** 断开账号：严格同步断开 SocialAPI 侧连接，避免本地删除后远端仍残留 Connected 导致无法重绑 */
    public void disconnect(ChannelWaAccountDO account) {
        if (!props.ready() || account == null) {
            return;
        }
        String remoteId = StrUtil.trim(account.getPhoneNumberId());
        if (StrUtil.isNotBlank(remoteId)) {
            try {
                SocialApiClient.disconnect(props, remoteId);
                log.info("[disconnect][SocialAPI 已断开账号 {} (platform={})]", remoteId, account.getPlatform());
                return;
            } catch (Exception e) {
                log.warn("[disconnect][SocialAPI 直接断开 {} 失败，尝试按品牌检索匹配账号：{}]", remoteId, e.getMessage());
                // 若按 phoneNumberId 直接断开失败，尝试从当前租户品牌下检索匹配的远端账号再断开
                boolean cleaned = tryDisconnectFromBrand(account, remoteId);
                if (!cleaned) {
                    throw ServiceExceptionUtil.exception(AI_LLM_FAIL,
                            "SocialAPI 侧解除绑定失败，请稍后重试：" + e.getMessage());
                }
            }
        }
    }

    private boolean tryDisconnectFromBrand(ChannelWaAccountDO account, String localRemoteId) {
        ChannelSocialApiBrandDO brand = brandMapper.selectCurrent();
        if (brand == null || StrUtil.isBlank(brand.getBrandId())) {
            return false;
        }
        try {
            JsonNode remoteAccs = SocialApiClient.listAccounts(props, brand.getBrandId());
            JsonNode arr = remoteAccs.isArray() ? remoteAccs : remoteAccs.path("data");
            if (!arr.isArray()) {
                return false;
            }
            String targetPlatform = normalizeSocialApiPlatform(account.getPlatform());
            for (JsonNode item : arr) {
                String aid = StrUtil.trim(item.path("id").asText(""));
                String plat = normalizeSocialApiPlatform(item.path("platform").asText(""));
                String name = StrUtil.trim(item.path("name").asText(""));
                String username = StrUtil.trim(item.path("username").asText(""));
                boolean matched = aid.equals(localRemoteId)
                        || (plat.equals(targetPlatform) && StrUtil.isNotBlank(account.getDisplayPhone())
                        && (account.getDisplayPhone().equalsIgnoreCase(name)
                        || account.getDisplayPhone().equalsIgnoreCase(username)));
                if (matched && StrUtil.isNotBlank(aid)) {
                    SocialApiClient.disconnect(props, aid);
                    log.info("[disconnect][按品牌检索并断开 SocialAPI 账号 {} (brand={})]", aid, brand.getBrandId());
                    return true;
                }
            }
        } catch (Exception ex) {
            log.warn("[disconnect][按品牌检索 SocialAPI 账号失败：{}]", ex.getMessage());
        }
        return false;
    }

    /** 清理当前租户品牌下「本地已解绑但 SocialAPI 侧仍处于 Connected」的残留孤儿账号 */
    private void cleanupOrphanedRemoteAccounts(String brandId, String targetPlatform) {
        if (StrUtil.isBlank(brandId)) {
            return;
        }
        try {
            JsonNode remoteAccs = SocialApiClient.listAccounts(props, brandId);
            JsonNode arr = remoteAccs.isArray() ? remoteAccs : remoteAccs.path("data");
            if (!arr.isArray()) {
                return;
            }
            java.util.Set<String> localIds = new java.util.HashSet<>();
            List<ChannelWaAccountDO> locals = accountMapper.selectList();
            if (locals != null) {
                for (ChannelWaAccountDO a : locals) {
                    if (a.isSocialApi() && StrUtil.isNotBlank(a.getPhoneNumberId())) {
                        localIds.add(a.getPhoneNumberId().trim());
                    }
                }
            }
            String normTarget = normalizeSocialApiPlatform(targetPlatform);
            for (JsonNode item : arr) {
                String aid = StrUtil.trim(item.path("id").asText(""));
                String plat = normalizeSocialApiPlatform(item.path("platform").asText(""));
                if (StrUtil.isBlank(aid) || !normTarget.equals(plat)) {
                    continue;
                }
                if (!localIds.contains(aid)) {
                    try {
                        SocialApiClient.disconnect(props, aid);
                        log.info("[startConnect][已自动清理 SocialAPI 残留孤儿账号 {} (brand={}, platform={})]",
                                aid, brandId, plat);
                    } catch (Exception ex) {
                        log.warn("[startConnect][清理 SocialAPI 残留账号 {} 失败：{}]", aid, ex.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[startConnect][检查 SocialAPI 残留账号失败，继续授权流程：{}]", e.getMessage());
        }
    }

    private static String normalizeSocialApiPlatform(String p) {
        String s = StrUtil.trim(StrUtil.nullToEmpty(p)).toLowerCase();
        if ("messenger".equals(s) || "fb".equals(s)) {
            return "facebook";
        }
        return s;
    }

    /** 最近一条消息（补偿同步用，暂时不用） */
    public List<ChannelWaMessageDO> emptyList() {
        return List.of();
    }
}
