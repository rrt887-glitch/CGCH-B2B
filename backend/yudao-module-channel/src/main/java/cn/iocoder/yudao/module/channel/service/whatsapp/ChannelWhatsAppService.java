package cn.iocoder.yudao.module.channel.service.whatsapp;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.*;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationEventDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.service.file.ChannelFileHelper;
import org.springframework.web.multipart.MultipartFile;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import cn.iocoder.yudao.module.channel.service.event.ChannelInboundEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.*;

/**
 * Meta 即时通讯渠道：WhatsApp（官方 Cloud API）、Facebook 主页私信（Messenger）、Instagram 私信。
 * 三个平台共用账号、会话、消息表（以 platform 区分），AI 接待、线索建档、看板等能力因此直接复用。
 * 账号归属于业务员本人，接口只能访问自己的账号。
 */
@Service
@Slf4j
public class ChannelWhatsAppService {

    /** 客服窗口：客户最后一条消息后 24 小时内可发任意内容 */
    public static final int WINDOW_HOURS = 24;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> STATUS_ORDER = List.of(
            ChannelWaMessageDO.STATUS_SENT, ChannelWaMessageDO.STATUS_DELIVERED, ChannelWaMessageDO.STATUS_READ);

    @Resource
    private cn.iocoder.yudao.module.channel.service.assign.ChannelAssignService channelAssignService;
    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.dashboard.ChannelDashboardService channelDashboardService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.realtime.ChannelRealtimeService channelRealtimeService;
    @Resource
    private cn.iocoder.yudao.module.system.api.user.AdminUserApi adminUserApi;
    @Resource
    private cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService channelSendPolicyService;
    @Resource
    private ChannelWaAccountMapper accountMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantGuard channelTenantGuard;
    @Resource
    private ChannelWaConversationMapper conversationMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationEventMapper conversationEventMapper;
    @Resource
    private ChannelWaMessageMapper messageMapper;
    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.socialapi.ChannelSocialApiService socialApiService;
    @Resource
    private CrmClueMapper crmClueMapper;
    @Resource
    private ChannelFileHelper fileHelper;
    @Resource
    private ApplicationEventPublisher eventPublisher;
    @Resource
    private cn.iocoder.yudao.module.channel.framework.oauth.ChannelOAuthProperties channelOAuthProperties;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.social.ChannelSocialService channelSocialService;

    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.evolution.ChannelEvolutionService evolutionService;

    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.quickreply.ChannelQuickReplyService quickReplyService;


    /** 会话平台：取号码的平台，没填按 WhatsApp 处理 */
    /**
     * 新建会话；并发或不同入口同时建同一个客户时，撞唯一索引就复用已存在的那条，
     * 保证「一个号码上的同一个客户只有一个会话窗口」。
     */
    private ChannelWaConversationDO insertConversationOrGet(ChannelWaConversationDO conv) {
        try {
            conversationMapper.insert(conv);
            return conv;
        } catch (Exception e) {
            ChannelWaConversationDO exist = conversationMapper.selectByAccountIdAndWaId(
                    conv.getAccountId(), conv.getWaId());
            if (exist != null) {
                return exist;
            }
            throw e;
        }
    }
    private static String platformOf(ChannelWaAccountDO a) {
        return a == null || a.getPlatform() == null ? ChannelWaAccountDO.PLATFORM_WHATSAPP : a.getPlatform();
    }

    /** 号码是否扫码接入（接入方式创建后不变，缓存起来供客服窗口判断） */
    private final java.util.Map<Long, Boolean> evolutionAccounts = new java.util.concurrent.ConcurrentHashMap<>();

    private boolean isEvolutionAccount(Long accountId) {
        if (accountId == null) {
            return false;
        }
        return evolutionAccounts.computeIfAbsent(accountId, id -> {
            ChannelWaAccountDO a = TenantUtils.executeIgnore(() -> accountMapper.selectById(id));
            return a != null && a.isEvolution();
        });
    }

    private static final Set<String> PLATFORMS = Set.of(ChannelWaAccountDO.PLATFORM_WHATSAPP,
            ChannelWaAccountDO.PLATFORM_MESSENGER, ChannelWaAccountDO.PLATFORM_INSTAGRAM);

    private static String platformOf(String p) {
        String v = StrUtil.blankToDefault(StrUtil.trim(p), ChannelWaAccountDO.PLATFORM_WHATSAPP);
        if (!PLATFORMS.contains(v)) {
            throw exception(META_PLATFORM_INVALID, v);
        }
        return v;
    }

    private static String platformLabel(ChannelWaAccountDO a) {
        if (a.isWhatsApp()) {
            return "WhatsApp";
        }
        return ChannelWaAccountDO.PLATFORM_INSTAGRAM.equals(a.getPlatform()) ? "Instagram" : "Facebook Messenger";
    }

    // ==================== 号码 ====================

    public Long createAccount(Long userId, ChannelWaAccountSaveReqVO req) {
        if (StrUtil.hasBlank(req.getAccessToken(), req.getAppSecret())) {
            throw exception(WA_TOKEN_REQUIRED);
        }
        if (TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(req.getPhoneNumberId().trim())) != null) {
            throw exception(WA_ACCOUNT_EXISTS);
        }
        String platform = platformOf(req.getPlatform());
        if (ChannelWaAccountDO.PLATFORM_WHATSAPP.equals(platform) && StrUtil.isBlank(req.getWabaId())) {
            throw exception(WA_WABA_REQUIRED);
        }
        ChannelWaAccountDO a = BeanUtils.toBean(req, ChannelWaAccountDO.class).setId(null).setUserId(userId)
                .setPlatform(platform).setAuthType(ChannelWaAccountDO.AUTH_MANUAL)
                .setPhoneNumberId(req.getPhoneNumberId().trim()).setWabaId(StrUtil.trimToNull(req.getWabaId()))
                .setEnabled(req.getEnabled() == null || req.getEnabled());
        normalize(a);
        a.setDisplayPhone(fetchDisplayPhone(a));
        accountMapper.insert(a);
        return a.getId();
    }

    public void updateAccount(Long userId, ChannelWaAccountSaveReqVO req) {
        ChannelWaAccountDO old = validateAccount(userId, req.getId());
        if (old.isWeb() || old.isEvolution() || cn.iocoder.yudao.module.channel.service.social.ChannelSocialService.isSocial(old.getPlatform())) { // 官网 IM、评论渠道在这里只能启用 / 停用
            accountMapper.updateById(new ChannelWaAccountDO().setId(old.getId()).setEnabled(req.getEnabled()));
            return;
        }
        ChannelWaAccountDO same = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(req.getPhoneNumberId().trim()));
        if (same != null && !same.getId().equals(old.getId())) {
            throw exception(WA_ACCOUNT_EXISTS);
        }
        if (old.isWhatsApp() && StrUtil.isBlank(req.getWabaId())) {
            throw exception(WA_WABA_REQUIRED);
        }
        ChannelWaAccountDO a = BeanUtils.toBean(req, ChannelWaAccountDO.class)
                .setPlatform(null).setAuthType(null) // 平台和接入方式创建后不能改
                .setPhoneNumberId(req.getPhoneNumberId().trim()).setWabaId(StrUtil.trimToNull(req.getWabaId()));
        if (StrUtil.isBlank(req.getAccessToken())) {
            a.setAccessToken(null);
        }
        if (StrUtil.isBlank(req.getAppSecret())) {
            a.setAppSecret(null);
        }
        if (a.getWabaId() == null) {
            a.setWabaId(null);
        }
        if (StrUtil.isBlank(req.getVerifyToken())) {
            a.setVerifyToken(null);
        }
        normalize(a);
        ChannelWaAccountDO merged = BeanUtils.toBean(old, ChannelWaAccountDO.class);
        BeanUtil.copyProperties(a, merged, CopyOptions.create().ignoreNullValue());
        a.setDisplayPhone(fetchDisplayPhone(merged));
        accountMapper.updateById(a);
    }

    public void deleteAccount(Long userId, Long id) {
        ChannelWaAccountDO del = validateAccount(userId, id);
        if (del.isEvolution()) {
            evolutionService.remove(del); // 手机上的关联设备一并退出
        }
          if (del.isSocialApi()) {
              socialApiService.disconnect(del); // 同时在 SocialAPI 侧断开
          }
        accountMapper.deleteById(id);
        conversationMapper.delete(new LambdaQueryWrapperX<ChannelWaConversationDO>().eq(ChannelWaConversationDO::getAccountId, id));
        messageMapper.delete(new LambdaQueryWrapperX<ChannelWaMessageDO>().eq(ChannelWaMessageDO::getAccountId, id));
        if (del.isSocialApi()) {
            // 解绑/删除最后一个 SocialAPI 账号后立即删除空品牌，避免继续占用 SocialAPI 套餐的品牌名额
            socialApiService.cleanupEmptyBrandForCurrentTenant();
        }
    }

    /** 删除账号及其会话、消息（不校验归属，供 Meta 数据删除回调使用） */
    public void deleteAccountInternal(Long id) {
        accountMapper.deleteById(id);
        conversationMapper.delete(new LambdaQueryWrapperX<ChannelWaConversationDO>().eq(ChannelWaConversationDO::getAccountId, id));
        messageMapper.delete(new LambdaQueryWrapperX<ChannelWaMessageDO>().eq(ChannelWaMessageDO::getAccountId, id));
    }

    /**
     * 能看到的渠道账号：管理员（数据权限为全部）看本公司全部账号，主管看自己和下属名下的，
     * 成员只看自己名下的。避免「同事扫好码，换个人登录就一个账号都看不到」。
     */
    public List<ChannelWaAccountDO> visibleAccounts(Long userId) {
        List<ChannelWaAccountDO> all = accountMapper.selectList();
        Set<Long> team = teamUsers(userId);
        if (team == null) {
            return all; // 管理员：本公司全部
        }
        Set<Long> owners = new HashSet<>(team);
        owners.add(userId);
        return all.stream().filter(a -> a.getUserId() != null && owners.contains(a.getUserId())).toList();
    }

    public List<ChannelWaAccountRespVO> listAccounts(Long userId) {
        return listAccounts(userId, false);
    }

    /** 已下线渠道的历史账号：不再展示，避免会话页出现重复/无效渠道 */
    private static boolean isLegacyAccount(ChannelWaAccountDO a) {
        if (a == null) {
            return false;
        }
        return "unipile".equals(StrUtil.blankToDefault(a.getAuthType(), ""))
                || ChannelWaAccountDO.PLATFORM_LINKEDIN.equals(StrUtil.blankToDefault(a.getPlatform(), ""))
                || ChannelWaAccountDO.PLATFORM_TELEGRAM.equals(StrUtil.blankToDefault(a.getPlatform(), ""));
    }

    public List<ChannelWaAccountRespVO> listAccounts(Long userId, boolean mineOnly) {
        List<ChannelWaAccountDO> rows = mineOnly
                ? accountMapper.selectList(new LambdaQueryWrapperX<ChannelWaAccountDO>()
                        .eq(ChannelWaAccountDO::getUserId, userId))
                : visibleAccounts(userId);
        Map<Long, String> names = new HashMap<>();
        return rows.stream().filter(a -> !isLegacyAccount(a)).map(a -> {
            ChannelWaAccountRespVO vo = BeanUtils.toBean(a, ChannelWaAccountRespVO.class);
            vo.setUserId(a.getUserId());
            if (a.getUserId() != null) {
                vo.setUserName(names.computeIfAbsent(a.getUserId(), uid -> {
                    cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO u = adminUserApi.getUser(uid);
                    return u == null ? null : u.getNickname();
                }));
            }
            vo.setPlatform(StrUtil.blankToDefault(a.getPlatform(), ChannelWaAccountDO.PLATFORM_WHATSAPP));
            vo.setAuthType(StrUtil.blankToDefault(a.getAuthType(), ChannelWaAccountDO.AUTH_MANUAL));
            vo.setWebhookPath(ChannelWaAccountDO.AUTH_OAUTH.equals(a.getAuthType())
                    ? "/admin-api/channel/meta/webhook" : "/admin-api/channel/whatsapp/webhook/" + a.getId());
            vo.setHasAccessToken(StrUtil.isNotBlank(a.getAccessToken()));
            vo.setHasAppSecret(StrUtil.isNotBlank(a.getAppSecret()));
            // 回调配置弹窗要用这个值去 Meta 后台验证，不能是空或「-」
            vo.setVerifyToken(ensureVerifyToken(a));
            return vo;
        }).toList();
    }

    public ChannelWaAccountDO validateAccount(Long userId, Long id) {
        ChannelWaAccountDO a = id == null ? null : accountMapper.selectById(id);
        if (a == null) {
            throw exception(WA_ACCOUNT_NOT_EXISTS);
        }
        // 自己名下的直接放行；否则看是否在可见范围内（管理员能操作本公司任何账号，与「能看全部会话」一致）
        if (!Objects.equals(a.getUserId(), userId)
                && visibleAccounts(userId).stream().noneMatch(x -> Objects.equals(x.getId(), id))) {
            throw exception(WA_ACCOUNT_NOT_EXISTS);
        }
        return a;
    }

    /**
     * 写入口校验：明确停用（enabled=false）的号码不能再预检、发起新对话或发送（含已打开会话、AI / 系统发送、媒体）；
     * enabled 为空的历史数据按启用处理。只在各写入口单独调用，validateAccount 本身保持不变，历史会话仍可读取。
     */
    private static void requireAccountEnabled(ChannelWaAccountDO a) {
        if (a != null && Boolean.FALSE.equals(a.getEnabled())) {
            throw exception(WA_ACCOUNT_DISABLED);
        }
    }

    private static void normalize(ChannelWaAccountDO a) {
        if (a.getApiBase() != null) {
            a.setApiBase(StrUtil.blankToDefault(a.getApiBase().trim(), WaGraphClient.DEFAULT_API_BASE));
        }
        if (a.getApiVersion() != null) {
            a.setApiVersion(StrUtil.blankToDefault(a.getApiVersion().trim(), WaGraphClient.DEFAULT_API_VERSION));
        }
        if (a.getId() == null) {
            a.setApiBase(StrUtil.blankToDefault(a.getApiBase(), WaGraphClient.DEFAULT_API_BASE));
            a.setApiVersion(StrUtil.blankToDefault(a.getApiVersion(), WaGraphClient.DEFAULT_API_VERSION));
            a.setVerifyToken(StrUtil.blankToDefault(a.getVerifyToken(), IdUtil.fastSimpleUUID()));
        }
    }

    /** 用令牌查一次账号信息：既验证配置，又取到展示用号码 / 主页名称 / Instagram 用户名 */
    private static String fetchDisplayPhone(ChannelWaAccountDO a) {
        try {
            return a.isWhatsApp() ? WaGraphClient.getDisplayPhone(a) : WaGraphClient.getMessagingProfile(a);
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            throw exception(WA_API_FAIL, e.getMessage());
        }
    }

    public JsonNode listTemplates(Long userId, Long accountId) {
        ChannelWaAccountDO a = validateAccount(userId, accountId);
        if (!a.isWhatsApp()) {
            throw exception(META_TEMPLATE_UNSUPPORTED, platformLabel(a));
        }
        if (a.isEvolution()) {
            throw exception(AI_LLM_FAIL, "扫码接入的号码没有消息模板，可以直接发送消息");
        }
        try {
            return WaGraphClient.listTemplates(a);
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            // 原始第三方 message / code 只写日志，避免把底层细节（可能含令牌、号码）透给前端
            log.warn("[listTemplates][账号({}) 拉取模板失败] {}", a.getId(), e.getMessage());
            throw exception(WA_TEMPLATE_LIST_FAILED);
        }
    }

    // ==================== Webhook ====================

    /** Meta 配置回调地址时的验证：令牌匹配则返回 challenge，否则返回 null */
    /**
     * 取号码的 Webhook 验证令牌；历史上 SocialAPI / 官网 IM 账号建库时写的是占位符「-」，
     * 导致「回调配置」弹窗里令牌为空、Meta 后台无法点「验证并保存」。
     * 这里对空值/「-」懒生成一次真令牌并落库，之后再读就是真值。
     */
    public String ensureVerifyToken(ChannelWaAccountDO a) {
        if (a == null) {
            return null;
        }
        String cur = a.getVerifyToken();
        if (StrUtil.isNotBlank(cur) && !"-".equals(cur.trim())) {
            return cur;
        }
        String token = IdUtil.fastSimpleUUID();
        ChannelWaAccountDO upd = new ChannelWaAccountDO();
        upd.setId(a.getId());
        upd.setVerifyToken(token);
        accountMapper.updateById(upd);
        a.setVerifyToken(token);
        log.info("[verifyToken] 为号码 {} 生成 Webhook 验证令牌", a.getId());
        return token;
    }

    public String verifyWebhook(Long accountId, String mode, String token, String challenge) {
        ChannelWaAccountDO a = TenantUtils.executeIgnore(() -> accountMapper.selectById(accountId));
        if (a == null || !"subscribe".equals(mode) || StrUtil.isBlank(token)
                || StrUtil.isBlank(a.getVerifyToken()) || "-".equals(a.getVerifyToken().trim())
                || !token.equals(a.getVerifyToken())) {
            return null;
        }
        return challenge;
    }

    /**
     * 处理 Webhook 推送。签名不对返回 false（调用方回 401），其余情况都返回 true，
     * 让 Meta 不再重试；单条消息处理失败只记日志。
     */
    public boolean handleWebhook(Long accountId, byte[] rawBody, String signature) {
        ChannelWaAccountDO a = TenantUtils.executeIgnore(() -> accountMapper.selectById(accountId));
        if (a == null || !WaGraphClient.verifySignature(appSecret(a), rawBody, signature)) {
            return false;
        }
        if (!Boolean.TRUE.equals(a.getEnabled())) {
            return true;
        }
        JsonNode root = WaGraphClient.parse(rawBody);
        if (!a.isWhatsApp()) {
            for (JsonNode entry : root.path("entry")) {
                if (a.getPhoneNumberId().equals(entry.path("id").asText())) {
                    handleMessagingEntry(a, entry);
                }
            }
            return true;
        }
        if (!channelTenantGuard.isActive(a.getTenantId())) {
            return true; // 租户已停用或已到期，忽略外部 Webhook
        }
        TenantUtils.execute(a.getTenantId(), () -> {
            for (JsonNode entry : root.path("entry")) {
                for (JsonNode change : entry.path("changes")) {
                    JsonNode value = change.path("value");
                    String phoneNumberId = value.path("metadata").path("phone_number_id").asText("");
                    if (StrUtil.isNotBlank(phoneNumberId) && !phoneNumberId.equals(a.getPhoneNumberId())) {
                        continue; // 同一应用下其他号码的推送
                    }
                    processWaChange(a, change.path("field").asText("messages"), value);
                }
            }
            accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId()).setLastWebhookTime(LocalDateTime.now()));
        });
        return true;
    }

    /** 处理一条 WhatsApp 推送（messages / statuses，以及共存模式的同步推送），调用方已切换到账号所属租户 */
    private void processWaChange(ChannelWaAccountDO a, String field, JsonNode value) {
        if (!"messages".equals(field)) {
            processCoexistChange(a, field, value);
            return;
        }
        Map<String, String> names = new HashMap<>();
        for (JsonNode c : value.path("contacts")) {
            names.put(c.path("wa_id").asText(), c.path("profile").path("name").asText(null));
        }
        for (JsonNode m : value.path("messages")) {
            try {
                saveInbound(a, m, names.get(m.path("from").asText()));
            } catch (Exception e) {
                log.warn("[handleWebhook][{}] 消息处理失败 {}", a.getId(), m, e);
            }
        }
        for (JsonNode s : value.path("statuses")) {
            try {
                applyStatus(a, s);
            } catch (Exception e) {
                log.warn("[handleWebhook][{}] 状态处理失败 {}", a.getId(), s, e);
            }
        }
    }

    /** 手动接入的账号用自己填写的应用密钥；Facebook 登录授权的账号用服务器配置的 Meta 应用密钥 */
    private String appSecret(ChannelWaAccountDO a) {
        return StrUtil.blankToDefault(a.getAppSecret(), channelOAuthProperties.getMeta().getClientSecret());
    }

    /** 应用级 Webhook（Facebook 登录授权的主页与 Instagram 共用一个回调地址）的验证 */
    public String verifyAppWebhook(String mode, String token, String challenge) {
        String expected = channelOAuthProperties.getMeta().getVerifyToken();
        if (!"subscribe".equals(mode) || StrUtil.isBlank(expected) || !expected.equals(token)) {
            return null;
        }
        return challenge;
    }

    /**
     * 应用级 Webhook：按 entry.id（主页编号或 Instagram 账号编号）找到账号再处理。
     * 签名用服务器配置的 Meta 应用密钥校验，不对返回 false。
     */
    public boolean handleAppWebhook(byte[] rawBody, String signature) {
        if (!WaGraphClient.verifySignature(channelOAuthProperties.getMeta().getClientSecret(), rawBody, signature)) {
            return false;
        }
        JsonNode root = WaGraphClient.parse(rawBody);
        if ("whatsapp_business_account".equals(root.path("object").asText())) {
            handleAppWhatsApp(root);
            return true;
        }
        String platform = "instagram".equals(root.path("object").asText()) ? ChannelWaAccountDO.PLATFORM_INSTAGRAM
                : "page".equals(root.path("object").asText()) ? ChannelWaAccountDO.PLATFORM_MESSENGER : null;
        if (platform == null) {
            return true;
        }
        for (JsonNode entry : root.path("entry")) {
            String id = entry.path("id").asText("");
            ChannelWaAccountDO a = TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(id));
            if (a == null || !platform.equals(a.getPlatform()) || !Boolean.TRUE.equals(a.getEnabled())) {
                continue;
            }
            handleMessagingEntry(a, entry);
        }
        return true;
    }

    /** 应用级 Webhook 中的 WhatsApp 推送（客户通过嵌入式注册开通的号码）：按 phone_number_id 找账号 */
    private void handleAppWhatsApp(JsonNode root) {
        for (JsonNode entry : root.path("entry")) {
            for (JsonNode change : entry.path("changes")) {
                JsonNode value = change.path("value");
                String pnid = value.path("metadata").path("phone_number_id").asText("");
                ChannelWaAccountDO a = StrUtil.isBlank(pnid) ? null
                        : TenantUtils.executeIgnore(() -> accountMapper.selectByPhoneNumberId(pnid));
                if (a == null || !a.isWhatsApp() || !Boolean.TRUE.equals(a.getEnabled())) {
                    continue;
                }
                if (!channelTenantGuard.isActive(a.getTenantId())) {
                    continue;
                }
                TenantUtils.execute(a.getTenantId(), () -> {
                    processWaChange(a, change.path("field").asText("messages"), value);
                    accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId()).setLastWebhookTime(LocalDateTime.now()));
                });
            }
        }
    }

    // ==================== Messenger / Instagram 推送 ====================

    private void handleMessagingEntry(ChannelWaAccountDO a, JsonNode entry) {
        if (!channelTenantGuard.isActive(a.getTenantId())) {
            return;
        }
        TenantUtils.execute(a.getTenantId(), () -> {
            for (JsonNode ev : entry.path("messaging")) {
                try {
                    handleMessagingEvent(a, ev);
                } catch (Exception e) {
                    log.warn("[handleMessagingEntry][{}] 事件处理失败 {}", a.getId(), ev, e);
                }
            }
            accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId()).setLastWebhookTime(LocalDateTime.now()));
        });
    }

    private void handleMessagingEvent(ChannelWaAccountDO a, JsonNode ev) {
        String sender = ev.path("sender").path("id").asText("");
        String recipient = ev.path("recipient").path("id").asText("");
        LocalDateTime time = epochMillis(ev.path("timestamp").asLong(0));
        if (ev.has("delivery")) {
            for (JsonNode mid : ev.path("delivery").path("mids")) {
                ChannelWaMessageDO m = messageMapper.selectByWaMessageId(a.getId(), mid.asText());
                if (m != null && ChannelWaMessageDO.STATUS_SENT.equals(m.getStatus())) {
                    messageMapper.updateById(new ChannelWaMessageDO().setId(m.getId()).setStatus(ChannelWaMessageDO.STATUS_DELIVERED));
                }
            }
            return;
        }
        if (ev.has("read")) {
            ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), sender);
            if (conv == null) {
                return;
            }
            JsonNode read = ev.path("read");
            LocalDateTime watermark = read.has("watermark") ? epochMillis(read.path("watermark").asLong()) : null;
            if (read.has("mid")) { // Instagram 回执带的是消息编号
                ChannelWaMessageDO m = messageMapper.selectByWaMessageId(a.getId(), read.path("mid").asText());
                watermark = m == null ? null : m.getMessageTime();
            }
            if (watermark != null) {
                messageMapper.markReadBefore(conv.getId(), watermark);
            }
            return;
        }
        JsonNode message = ev.path("message");
        String text;
        String mid;
        if (ev.has("postback")) { // 点了按钮
            JsonNode pb = ev.path("postback");
            mid = pb.path("mid").asText("pb-" + sender + "-" + ev.path("timestamp").asText());
            text = StrUtil.blankToDefault(pb.path("title").asText(null), pb.path("payload").asText(""));
            saveMessagingInbound(a, sender, mid, "button", text, null, time);
            return;
        }
        if (message.isMissingNode() || message.path("is_deleted").asBoolean(false)) {
            return; // 已撤回、表情回应等不需要处理
        }
        mid = message.path("mid").asText("");
        if (StrUtil.isBlank(mid)) {
            return;
        }
        text = message.path("text").asText(null);
        if (message.path("is_echo").asBoolean(false)) {
            // 回显：主页一方发出的消息。系统自己发出的已入库；在 Meta 后台或手机上人工回复的补记为发出消息
            if (ECHO.equals(message.path("metadata").asText(null)) || messageMapper.selectByWaMessageId(a.getId(), mid) != null) {
                return;
            }
            saveMessagingOutbound(a, recipient, mid, text, message.path("attachments"), time);
            return;
        }
        JsonNode atts = message.path("attachments");
        if (atts.isArray() && !atts.isEmpty()) {
            for (int i = 0; i < atts.size(); i++) {
                JsonNode att = atts.get(i);
                String type = attachmentType(att.path("type").asText("file"));
                String url = att.path("payload").path("url").asText(null);
                String body = i == 0 ? text : null;
                if (body == null && !"image".equals(type) && !"video".equals(type) && !"audio".equals(type) && !"document".equals(type)) {
                    body = attachmentText(att);
                }
                saveMessagingInbound(a, sender, i == 0 ? mid : mid + "#" + i, type, body, url, time);
            }
            return;
        }
        saveMessagingInbound(a, sender, mid, "text", StrUtil.blankToDefault(text, "[暂不支持的消息类型]"), null, time);
    }

    private static final String ECHO = WaGraphClient.ECHO_METADATA;

    private static String attachmentType(String t) {
        return switch (t) {
            case "image", "video", "audio" -> t;
            case "file" -> "document";
            case "location" -> "location";
            default -> t; // fallback（分享链接）、story_mention、share、template、ig_reel 等
        };
    }

    private static String attachmentText(JsonNode att) {
        String t = att.path("type").asText("");
        JsonNode p = att.path("payload");
        return switch (t) {
            case "location" -> StrUtil.format("位置：{}, {}", p.path("coordinates").path("lat").asText(),
                    p.path("coordinates").path("long").asText());
            case "fallback", "share", "ig_reel", "reel" -> "分享：" + StrUtil.blankToDefault(att.path("title").asText(null),
                    StrUtil.blankToDefault(p.path("title").asText(null), p.path("url").asText("")));
            case "story_mention" -> "在快拍中提到了你";
            default -> "[" + t + "]";
        };
    }

    private ChannelWaConversationDO messagingConversation(ChannelWaAccountDO a, String userId) {
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), userId);
        if (conv == null) {
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(a.getPlatform()).waId(userId)
                    .profileName(WaGraphClient.getMessagingUserName(a, userId)).unreadCount(0).build();
            conv.setOwnerUserId(channelAssignService.nextOwner(a)); // 按号码的接待成员轮流分配
            conv = insertConversationOrGet(conv);
        }
        return conv;
    }

    private void saveMessagingInbound(ChannelWaAccountDO a, String sender, String mid, String type, String text,
                                      String mediaUrl, LocalDateTime time) {
        if (StrUtil.isBlank(sender) || messageMapper.selectByWaMessageId(a.getId(), mid) != null) {
            return; // Meta 会重试推送，按 mid 去重
        }
        ChannelWaConversationDO conv = messagingConversation(a, sender);
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_IN)
                .waMessageId(mid).type(type).textBody(text).mediaId(mediaUrl)
                .status(ChannelWaMessageDO.STATUS_RECEIVED).messageTime(time).build();
        messageMapper.insert(msg);
        ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                .setLastInboundTime(max(conv.getLastInboundTime(), time))
                .setLastMessageTime(max(conv.getLastMessageTime(), time))
                .setLastMessagePreview(preview(msg))
                .setUnreadCount((conv.getUnreadCount() == null ? 0 : conv.getUnreadCount()) + 1).setArchived(false);
        if (StrUtil.isBlank(conv.getProfileName())) {
            upd.setProfileName(WaGraphClient.getMessagingUserName(a, sender));
        }
        conversationMapper.updateById(upd);
        preStoreInboundMedia(a, msg);
        if (mid.indexOf('#') < 0) { // 同一条消息的多个附件只触发一次
            eventPublisher.publishEvent(new ChannelInboundEvent("whatsapp", conv.getId(), msg.getId(), a.getTenantId()));
        }
    }

    private void saveMessagingOutbound(ChannelWaAccountDO a, String userId, String mid, String text, JsonNode atts, LocalDateTime time) {
        if (StrUtil.isBlank(userId)) {
            return;
        }
        ChannelWaConversationDO conv = messagingConversation(a, userId);
        String type = "text";
        String mediaUrl = null;
        if (atts.isArray() && !atts.isEmpty()) {
            type = attachmentType(atts.get(0).path("type").asText("file"));
            mediaUrl = atts.get(0).path("payload").path("url").asText(null);
        }
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_OUT)
                .waMessageId(mid).type(type).textBody(text).mediaId(mediaUrl)
                .status(ChannelWaMessageDO.STATUS_SENT).messageTime(time).aiGenerated(false).build();
        messageMapper.insert(msg);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(max(conv.getLastMessageTime(), time)).setLastMessagePreview(preview(msg)));
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
    }

    // ==================== Facebook / Instagram 聊天记录 ====================

    /**
     * 拉取最近 50 个会话、每个会话最近 20 条消息入库：按消息编号去重，不计未读、不触发 AI 回复。授权接入后自动执行一次，
     * 也可以在渠道页手动同步。返回新导入的消息数。
     */
    public int importMessagingHistory(ChannelWaAccountDO a) {
        if (a.isEvolution()) { // 扫码接入：从 Evolution 拉取关联时同步的聊天记录，条数可能很多，后台执行，返回 -1
            evolutionService.syncHistoryAsync(a);
            return -1;
        }
        if (a.isSocialApi()) {
            return socialApiService.syncAccountHistory(a);
        }
        boolean ig = ChannelWaAccountDO.PLATFORM_INSTAGRAM.equals(a.getPlatform());
        if (!ig && !ChannelWaAccountDO.PLATFORM_MESSENGER.equals(a.getPlatform())) {
            throw exception(AI_LLM_FAIL, "这个账号不需要同步聊天记录");
        }
        String self = a.getPhoneNumberId();
        try {
            // Instagram 的会话挂在关联的 Facebook 主页下：用主页令牌查出主页编号
            String pageId = ig ? WaGraphClient.call(a, "GET", "me?fields=id", null).path("id").asText("") : self;
            String fields = java.net.URLEncoder.encode("participants,updated_time,messages.limit(20){id,created_time,from,to,message,"
                    + "attachments{mime_type,name,file_url,image_data{url},video_data{url}}}", java.nio.charset.StandardCharsets.UTF_8);
            JsonNode list = WaGraphClient.call(a, "GET", pageId + "/conversations?platform=" + (ig ? "instagram" : "messenger")
                    + "&limit=50&fields=" + fields, null).path("data");
            int n = 0;
            for (JsonNode c : list) {
                String customer = null;
                String name = null;
                for (JsonNode p : c.path("participants").path("data")) {
                    String id = p.path("id").asText("");
                    if (!id.isEmpty() && !id.equals(self) && !id.equals(pageId)) {
                        customer = id;
                        name = StrUtil.blankToDefault(p.path("name").asText(null), p.path("username").asText(null));
                    }
                }
                if (customer == null) {
                    continue;
                }
                List<JsonNode> msgs = new ArrayList<>();
                c.path("messages").path("data").forEach(msgs::add);
                Collections.reverse(msgs); // 接口按时间倒序返回，按时间先后入库，会话里按顺序显示
                for (JsonNode m : msgs) {
                    if (saveMessagingHistory(a, customer, name, m, self, pageId)) {
                        n++;
                    }
                }
            }
            log.info("[importMessagingHistory][账号 {} 导入聊天记录 {} 条]", a.getId(), n);
            return n;
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            throw exception(WA_API_FAIL, e.getMessage());
        }
    }

    private boolean saveMessagingHistory(ChannelWaAccountDO a, String customer, String name, JsonNode m, String self, String pageId) {
        String mid = m.path("id").asText("");
        if (mid.isEmpty() || messageMapper.selectByWaMessageId(a.getId(), mid) != null) {
            return false;
        }
        String from = m.path("from").path("id").asText("");
        boolean out = from.equals(self) || from.equals(pageId);
        String type = "text";
        String url = null;
        String fileName = null;
        String mime = null;
        JsonNode att = m.path("attachments").path("data").path(0);
        if (att.isObject()) {
            mime = StrUtil.emptyToNull(att.path("mime_type").asText(null));
            url = StrUtil.blankToDefault(att.path("image_data").path("url").asText(null),
                    StrUtil.blankToDefault(att.path("video_data").path("url").asText(null), att.path("file_url").asText(null)));
            fileName = StrUtil.emptyToNull(att.path("name").asText(null));
            String mt = StrUtil.nullToEmpty(mime);
            type = att.has("image_data") || mt.startsWith("image/") ? "image" : att.has("video_data") || mt.startsWith("video/") ? "video"
                    : mt.startsWith("audio/") ? "audio" : "document";
        }
        String text = StrUtil.emptyToNull(m.path("message").asText(null));
        if (text == null && url == null) {
            return false;
        }
        LocalDateTime time;
        try {
            time = java.time.OffsetDateTime.parse(m.path("created_time").asText(""),
                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        } catch (Exception e) {
            time = LocalDateTime.now();
        }
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), customer);
        if (conv == null) {
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(a.getPlatform()).waId(customer)
                    .profileName(name).unreadCount(0).build();
            conv.setOwnerUserId(channelAssignService.nextOwner(a)); // 按号码的接待成员轮流分配
            conv = insertConversationOrGet(conv);
        }
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(out ? ChannelWaMessageDO.DIRECTION_OUT : ChannelWaMessageDO.DIRECTION_IN)
                .waMessageId(mid).type(type).textBody(text).mediaId(url).mimeType(mime).fileName(fileName)
                .status(out ? ChannelWaMessageDO.STATUS_SENT : ChannelWaMessageDO.STATUS_RECEIVED).messageTime(time).build();
        if (out) {
            msg.setAiGenerated(false);
        }
        messageMapper.insert(msg);
        ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId()).setLastMessageTime(max(conv.getLastMessageTime(), time));
        if (conv.getLastMessageTime() == null || !time.isBefore(conv.getLastMessageTime())) {
            upd.setLastMessagePreview(preview(msg));
        }
        if (!out) {
            upd.setLastInboundTime(max(conv.getLastInboundTime(), time));
        }
        if (StrUtil.isNotBlank(name) && StrUtil.isBlank(conv.getProfileName())) {
            upd.setProfileName(name);
        }
        conversationMapper.updateById(upd);
        conv.setLastMessageTime(upd.getLastMessageTime());
        return true;
    }

    private static LocalDateTime epochMillis(long ms) {
        return ms <= 0 ? LocalDateTime.now() : LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault());
    }

    // ==================== WhatsApp 推送 ====================

    private void saveInbound(ChannelWaAccountDO a, JsonNode m, String profileName) {
        String wamid = m.path("id").asText();
        if (StrUtil.isBlank(wamid) || messageMapper.selectByWaMessageId(a.getId(), wamid) != null) {
            return; // Meta 会重试推送，按 wamid 去重
        }
        // WhatsApp 的 waId 要归一化成纯数字；LinkedIn / Instagram / Telegram 的会话 id 是字母数字，保持原样
        String rawFrom = m.path("from").asText();
        String from = a.isWhatsApp() ? waKey(rawFrom) : StrUtil.trimToEmpty(rawFrom);
        String type = m.path("type").asText("unknown");
        LocalDateTime time = epoch(m.path("timestamp").asLong(0));
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).direction(ChannelWaMessageDO.DIRECTION_IN)
                .waMessageId(wamid).type(type).status(ChannelWaMessageDO.STATUS_RECEIVED).messageTime(time).build();
        fillBody(msg, m, type);
        fillSender(msg, m);
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), from);
        if (conv == null) {
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(platformOf(a))
                    .waId(from).profileName(profileName)
                    .customerId(findCustomerId(from)).unreadCount(0).build();
            conv.setOwnerUserId(channelAssignService.nextOwner(a)); // 按号码的接待成员轮流分配
            conv = insertConversationOrGet(conv);
        }
        msg.setConversationId(conv.getId());
        messageMapper.insert(msg);
        ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                .setLastInboundTime(max(conv.getLastInboundTime(), time))
                .setLastMessageTime(max(conv.getLastMessageTime(), time))
                .setLastMessagePreview(preview(msg))
                .setUnreadCount((conv.getUnreadCount() == null ? 0 : conv.getUnreadCount()) + 1).setArchived(false);
        if (StrUtil.isNotBlank(profileName) && StrUtil.isBlank(conv.getProfileName())) {
            upd.setProfileName(profileName);
        }
        if (conv.getCustomerId() == null) {
            upd.setCustomerId(findCustomerId(from));
        }
        conversationMapper.updateById(upd);
        preStoreInboundMedia(a, msg);
        if (!"reaction".equals(type)) { // 表情回应不需要回复
            eventPublisher.publishEvent(new ChannelInboundEvent("whatsapp", conv.getId(), msg.getId(), a.getTenantId()));
        }
    }

    /** 群聊消息：记下是群里哪位成员发的 */
    private static void fillSender(ChannelWaMessageDO msg, JsonNode m) {
        if (m.hasNonNull("sender")) {
            msg.setSenderWaId(StrUtil.maxLength(m.path("sender").asText(), 60));
        }
        if (m.hasNonNull("sender_name")) {
            msg.setSenderName(StrUtil.maxLength(m.path("sender_name").asText(), 100));
        }
    }

    /** 按消息类型填充正文 / 媒体字段（收到的消息、手机端发出的回显、历史记录共用） */
    private static void fillBody(ChannelWaMessageDO msg, JsonNode m, String type) {
        switch (type) {
            case "text" -> msg.setTextBody(m.path("text").path("body").asText());
            case "image", "video", "audio", "document", "sticker" -> {
                JsonNode media = m.path(type);
                msg.setMediaId(media.path("id").asText(null));
                msg.setMimeType(media.path("mime_type").asText(null));
                msg.setFileName(media.path("filename").asText(null));
                msg.setTextBody(media.path("caption").asText(null));
            }
            case "location" -> {
                JsonNode l = m.path("location");
                msg.setTextBody(StrUtil.format("位置：{} {}（{}, {}）", l.path("name").asText(""),
                        l.path("address").asText(""), l.path("latitude").asText(), l.path("longitude").asText()).trim());
            }
            case "button" -> msg.setTextBody(m.path("button").path("text").asText());
            case "interactive" -> {
                JsonNode i = m.path("interactive");
                JsonNode reply = i.has("button_reply") ? i.path("button_reply") : i.path("list_reply");
                msg.setTextBody(reply.path("title").asText(null));
            }
            case "reaction" -> msg.setTextBody("回应了表情 " + m.path("reaction").path("emoji").asText(""));
            case "contacts" -> msg.setTextBody(serializeContacts(m.path("contacts")));
            case "order" -> {
                JsonNode ord = m.path("order");
                int count = ord.path("product_items").isArray() ? ord.path("product_items").size() : 0;
                String note = ord.path("text").asText("");
                msg.setTextBody(StrUtil.isNotBlank(note) ? "[询盘订单] 共 " + count + " 项\n" + note : "[询盘订单] 共 " + count + " 项商品");
            }
            default -> msg.setTextBody("[收到一条特殊消息，请在手机 WhatsApp 查看]");
        }
    }

    // ==================== 共存模式：手机 WhatsApp Business App 与系统同时使用 ====================

    /**
     * 同步过来的消息（手机端发出的回显、接入前的聊天记录）：按 wamid 去重，不计未读、不触发 AI 回复。
     *
     * @param customer 客户的 WhatsApp 号码
     * @param outbound 是否是企业一方发出的
     */
    private void saveSynced(ChannelWaAccountDO a, JsonNode m, String customer, boolean outbound, String profileName) {
        saveSynced(a, m, customer, outbound, profileName, true);
    }

    private void saveSynced(ChannelWaAccountDO a, JsonNode m, String customer, boolean outbound, String profileName, boolean notify) {
        String wamid = m.path("id").asText();
        // 非 WhatsApp（LinkedIn / Instagram / Telegram）的会话 id 是字母数字，不能按号码归一化
        String waId = a.isWhatsApp() ? waKey(customer) : StrUtil.trimToEmpty(customer);
        if (StrUtil.isBlank(wamid) || StrUtil.isBlank(waId) || messageMapper.selectByWaMessageId(a.getId(), wamid) != null) {
            return;
        }
        String type = m.path("type").asText("unknown");
        if ("reaction".equals(type)) {
            return;
        }
        LocalDateTime time = epoch(m.path("timestamp").asLong(0));
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).direction(outbound ? ChannelWaMessageDO.DIRECTION_OUT : ChannelWaMessageDO.DIRECTION_IN)
                .waMessageId(wamid).type(type).messageTime(time)
                .status(outbound ? ChannelWaMessageDO.STATUS_SENT : ChannelWaMessageDO.STATUS_RECEIVED).build();
        if (outbound) {
            msg.setAiGenerated(false);
        }
        fillBody(msg, m, type);
        fillSender(msg, m);
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), waId);
        if (conv == null) {
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(platformOf(a))
                    .waId(waId).profileName(profileName).customerId(findCustomerId(waId)).unreadCount(0).build();
            conv.setOwnerUserId(channelAssignService.nextOwner(a)); // 按号码的接待成员轮流分配
            conv = insertConversationOrGet(conv);
        }
        msg.setConversationId(conv.getId());
        messageMapper.insert(msg);
        ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(max(conv.getLastMessageTime(), time));
        if (conv.getLastMessageTime() == null || !time.isBefore(conv.getLastMessageTime())) {
            upd.setLastMessagePreview(preview(msg));
        }
        if (!outbound) {
            upd.setLastInboundTime(max(conv.getLastInboundTime(), time));
        }
        if (StrUtil.isNotBlank(profileName) && StrUtil.isBlank(conv.getProfileName())) {
            upd.setProfileName(profileName);
        }
        conversationMapper.updateById(upd);
        if (notify) {
            channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
        }
    }

    /** 共存模式的推送：smb_message_echoes（手机端发出的消息）、history（聊天记录）、smb_app_state_sync（通讯录） */
    private void processCoexistChange(ChannelWaAccountDO a, String field, JsonNode value) {
        switch (field) {
            case "smb_message_echoes" -> {
                for (JsonNode m : value.path("message_echoes")) {
                    try {
                        saveSynced(a, m, m.path("to").asText(), true, null);
                    } catch (Exception e) {
                        log.warn("[processCoexistChange][{}] 回显处理失败 {}", a.getId(), m, e);
                    }
                }
            }
            case "history" -> {
                for (JsonNode h : value.path("history")) {
                    for (JsonNode t : h.path("threads")) {
                        String customer = t.path("id").asText();
                        for (JsonNode m : t.path("messages")) {
                            try {
                                // 线程编号是客户号码；不是客户发的就是企业一方在手机上发的
                                boolean out = !digits(m.path("from").asText()).equals(digits(customer));
                                saveSynced(a, m, customer, out, null);
                            } catch (Exception e) {
                                log.warn("[processCoexistChange][{}] 历史消息处理失败 {}", a.getId(), m, e);
                            }
                        }
                    }
                }
            }
            case "smb_app_state_sync" -> {
                for (JsonNode s : value.path("state_sync")) {
                    JsonNode c = s.path("contact");
                    String waId = digits(c.path("phone_number").asText());
                    String name = StrUtil.blankToDefault(c.path("full_name").asText(null), c.path("first_name").asText(null));
                    if (waId.isEmpty() || StrUtil.isBlank(name) || "remove".equals(s.path("action").asText())) {
                        continue;
                    }
                    ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), waId);
                    if (conv != null) {
                        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId()).setProfileName(name));
                    }
                }
            }
            default -> {
            }
        }
    }

    /** 发出消息的状态只前进不后退；failed 记录原因 */
    private void applyStatus(ChannelWaAccountDO a, JsonNode s) {
        ChannelWaMessageDO msg = messageMapper.selectByWaMessageId(a.getId(), s.path("id").asText());
        if (msg == null) {
            return;
        }
        String status = s.path("status").asText();
        ChannelWaMessageDO upd = new ChannelWaMessageDO().setId(msg.getId());
        if (ChannelWaMessageDO.STATUS_FAILED.equals(status)) {
            JsonNode err = s.path("errors").path(0);
            upd.setStatus(status).setErrorMessage(StrUtil.maxLength(StrUtil.blankToDefault(
                    err.path("error_data").path("details").asText(null), err.path("title").asText("发送失败")), 500));
        } else if (STATUS_ORDER.indexOf(status) > STATUS_ORDER.indexOf(msg.getStatus())) {
            upd.setStatus(status);
        } else {
            return;
        }
        messageMapper.updateById(upd);
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "status");
    }

    // ==================== 扫码接入（Evolution）推送，已转换成 Meta 消息结构 ====================

    /** 客户发来的消息 */
    public void evolutionInbound(ChannelWaAccountDO a, JsonNode metaMessage, String profileName) {
        saveInbound(a, metaMessage, profileName);
        accountMapper.updateById(new ChannelWaAccountDO().setId(a.getId()).setLastWebhookTime(LocalDateTime.now()));
    }

    /** 手机上发出的消息（系统发出的消息按消息编号去重） */
    public void evolutionSynced(ChannelWaAccountDO a, JsonNode metaMessage, String customer) {
        saveSynced(a, metaMessage, customer, true, null);
    }

    /** 关联时同步过来的聊天记录（双方的消息都有）：按消息编号去重，不计未读、不触发 AI 回复 */
    /** 批量查这些消息编号里哪些已经入库（历史同步用，避免每条消息查一次数据库） */
    public java.util.Set<String> existingMessageIds(Long accountId, java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return java.util.Set.of();
        }
        return messageMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelWaMessageDO>()
                        .eq(ChannelWaMessageDO::getAccountId, accountId)
                        .in(ChannelWaMessageDO::getWaMessageId, ids))
                .stream().map(ChannelWaMessageDO::getWaMessageId)
                .collect(java.util.stream.Collectors.toSet());
    }

    public boolean evolutionHistory(ChannelWaAccountDO a, JsonNode metaMessage, String customer, boolean fromMe, String profileName) {
        String id = metaMessage.path("id").asText("");
        if (id.isEmpty() || messageMapper.selectByWaMessageId(a.getId(), id) != null) {
            return false;
        }
        saveSynced(a, metaMessage, customer, fromMe, profileName, false);
        return true;
    }

    /** 发出消息的状态 */
    public void evolutionStatus(ChannelWaAccountDO a, String messageId, String status) {
        applyStatus(a, new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("id", messageId).put("status", status));
    }

    public ChannelWaAccountMapper accountMapperInternal() {
        return accountMapper;
    }

    // ==================== 发送 ====================

    public ChannelWaMessageRespVO send(Long userId, ChannelWaSendReqVO req) {
        return send(userId, req, false);
    }

    /** @param ai 是否由 AI 数字员工发出 */
    public ChannelWaMessageRespVO send(Long userId, ChannelWaSendReqVO req, boolean ai) {
        ChannelWaConversationDO conv;
        ChannelWaAccountDO a;
        if (req.getConversationId() != null) {
            // AI 数字员工以号码所属业务员的身份发送：会话可能已转交给别人，不按处理人校验
            conv = ai ? conversationMapper.selectById(req.getConversationId()) : validateConversation(userId, req.getConversationId());
            if (conv == null) {
                throw exception(WA_CONVERSATION_NOT_EXISTS);
            }
            a = accountMapper.selectById(conv.getAccountId());
            requireAccountEnabled(a);
        } else {
            a = validateAccount(userId, req.getAccountId());
            requireAccountEnabled(a);
            if (!a.isWhatsApp()) {
                throw exception(META_NEW_CONVERSATION_UNSUPPORTED, platformLabel(a));
            }
            String to = normalizeNewChatDigits(req.getTo());
            if (to.length() < 8 || to.length() > 15) {
                throw exception(WA_PHONE_INVALID);
            }
            if (isOwnAccountNumber(to)) {
                throw exception(WA_PHONE_IS_OWN);
            }
            conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), to);
            if (conv == null) {
                // 新号码首次发送：必须先通过注册状态预检（未注册 / 无法验证不建空会话、不发送）；
                // 已有会话的发送不做预检，由发送回执兜底。
                requireRegisteredForNewChat(a, to);
                conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(platformOf(a))
                        .waId(to).customerId(findCustomerId(to)).unreadCount(0).build();
                conv = insertConversationOrGet(conv);
            } else if (Boolean.TRUE.equals(conv.getArchived())) {
                // 从「新对话 / 对外模板」入口命中已有归档会话时，与 createConversation 一致恢复到收件箱；
                // 否则消息发出后会话仍留在归档里，用户会以为没有发出去。
                conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId()).setArchived(false));
                conv.setArchived(false);
            }
        }
        boolean template = StrUtil.isNotBlank(req.getTemplateName());
        if (template && !a.isWhatsApp()) {
            throw exception(META_TEMPLATE_UNSUPPORTED, platformLabel(a));
        }
        if (template && a.isEvolution()) {
            throw exception(AI_LLM_FAIL, "扫码接入的号码没有消息模板，可以直接发送消息");
        }
        if (!template && StrUtil.isBlank(req.getText())) {
            throw exception(WA_CONTENT_EMPTY);
        }
        if (!template && !a.isWeb() && !windowOpen(conv)) { // 官网 IM 没有 24 小时窗口，访客下次打开聊天窗口就能看到
            throw exception(sendWindowClosedError(a));
        }
        channelSendPolicyService.checkWhatsApp(a.getId(), conv.getWaId(), ai); // 退订 / 黑名单、发送频率
        String wamid;
        try {
            wamid = a.isWeb() ? "webout_" + cn.hutool.core.util.IdUtil.fastSimpleUUID()
                    : cn.iocoder.yudao.module.channel.service.social.ChannelSocialService.isSocial(a.getPlatform())
                    ? channelSocialService.reply(a, conv, req.getText())
                    : a.isSocialApi() && ChannelWaAccountDO.PLATFORM_TIKTOK.equals(a.getPlatform())
                    ? socialApiService.replyComment(a, conv, req.getText())
                : a.isSocialApi() ? socialApiService.sendText(a, conv, req.getText())
                : a.isEvolution() ? evolutionService.sendText(a, conv.getWaId(), req.getText())

                    : template
                    ? WaGraphClient.sendTemplate(a, conv.getWaId(), req.getTemplateName(),
                            StrUtil.blankToDefault(req.getTemplateLanguage(), "en_US"), req.getTemplateParams())
                    : a.isWhatsApp() ? WaGraphClient.sendText(a, conv.getWaId(), req.getText())
                    : WaGraphClient.sendMessagingText(a, conv.getWaId(), req.getText());
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            // 统一脱敏映射：窗口关闭 / 号码未注册 / 其他发送失败，原始底层信息只记日志
            throw friendlySendFailure(a, conv, e);
        }
        LocalDateTime now = LocalDateTime.now();
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_OUT)
                .waMessageId(wamid).type(template ? "template" : "text")
                .textBody(template ? StrUtil.blankToDefault(req.getTemplatePreview(), "[模板] " + req.getTemplateName()) : req.getText())
                .templateName(template ? req.getTemplateName() : null)
                .status(ChannelWaMessageDO.STATUS_SENT).messageTime(now).aiGenerated(ai).build();
        messageMapper.insert(msg);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(now).setLastMessagePreview(preview(msg)));
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
        if (conv.getCustomerId() != null && !ChannelWaConversationDO.isGroup(conv.getWaId())) {
            // 发送成功后同步发布事件，由 ChannelOutreachService 监听并（必要时）自动建 7 轮触达计划
            eventPublisher.publishEvent(new cn.iocoder.yudao.module.channel.service.event.ChannelOutboundSentEvent(
                    conv.getCustomerId(), StrUtil.blankToDefault(a.getPlatform(), "whatsapp"), conv.getId(), now));
        }
        return BeanUtils.toBean(msg, ChannelWaMessageRespVO.class);
    }

    // ==================== 媒体 ====================

    /** WhatsApp 对上传文件的大小限制：图片 5MB，音视频与文件 16MB（文件实际可到 100MB，这里统一从严） */
    private static final int IMAGE_LIMIT = 5 * 1024 * 1024;
    private static final int OTHER_LIMIT = 16 * 1024 * 1024;

    /** 取媒体文件地址：首次查看时从 Meta 下载并保存，之后直接返回 */
    public ChannelWaMessageRespVO getMedia(Long userId, Long messageId) {
        return getMedia(userId, messageId, false);
    }

    /**
     * @param force true 表示忽略已存的地址、强制重新下载（前端「重试」用：
     *              历史消息里可能存着一个已失效的地址，普通重试只会再拿同一条死链）
     */
    public ChannelWaMessageRespVO getMedia(Long userId, Long messageId, boolean force) {
        ChannelWaMessageDO m = messageMapper.selectById(messageId);
        if (m == null) {
            throw exception(WA_MESSAGE_NOT_EXISTS);
        }
        validateConversationReadable(userId, m.getConversationId()); // 转交后由处理人查看；公开给团队的同事也能看
        ChannelWaAccountDO a = accountMapper.selectById(m.getAccountId());
        if (force) {
            m.setFileUrl(null);
        }
        if (StrUtil.isBlank(m.getFileUrl())) {
            downloadAndStoreMedia(a, m);
        }
        return BeanUtils.toBean(m, ChannelWaMessageRespVO.class);
    }

    /**
     * 下载媒体并写入文件服务（数据库/对象存储），成功后回填 fileUrl。
     * 收到的图片会在入库时先用它预存一次，避免之后 Meta / Evolution 端媒体过期导致「图片加载失败」。
     */
    private String downloadAndStoreMedia(ChannelWaAccountDO a, ChannelWaMessageDO m) {
        boolean legacyLottie = "lottieStickerMessage".equals(m.getType()) && a.isEvolution() && StrUtil.isNotBlank(m.getWaMessageId());
        if (StrUtil.isBlank(m.getMediaId()) && !legacyLottie) {
            throw exception(WA_NO_MEDIA);
        }
        try {
            // Messenger / Instagram 推送里直接带文件地址；WhatsApp 需要先按媒体编号查地址
            byte[] bytes;
            String infoMime;
            if (a.isEvolution() && (legacyLottie || m.getMediaId().startsWith("evo:"))) { // 扫码接入：从 Evolution 下载
                ChannelWaConversationDO conv = m.getConversationId() == null ? null : conversationMapper.selectById(m.getConversationId());
                String remoteJid = null;
                if (conv != null && StrUtil.isNotBlank(conv.getWaId())) {
                    remoteJid = conv.getWaId().contains("@") ? conv.getWaId() : conv.getWaId() + "@s.whatsapp.net";
                }
                Boolean fromMe = m.getDirection() == null ? null : (m.getDirection() == ChannelWaMessageDO.DIRECTION_OUT);
                String evoMsgId = legacyLottie ? m.getWaMessageId() : m.getMediaId().substring(4);
                cn.iocoder.yudao.module.channel.service.evolution.EvolutionClient.Media em =
                        evolutionService.download(a, evoMsgId, remoteJid, fromMe);
                if (em.content().length > ChannelFileHelper.MAX_BYTES) {
                    throw new WaGraphClient.WaApiException("媒体文件过大");
                }
                bytes = em.content();
                infoMime = em.mimeType();
            } else {
                WaGraphClient.MediaInfo info = m.getMediaId().startsWith("http")
                        ? new WaGraphClient.MediaInfo(m.getMediaId(), null) : WaGraphClient.getMedia(a, m.getMediaId());
                bytes = WaGraphClient.download(a, info.url(), ChannelFileHelper.MAX_BYTES);
                infoMime = info.mimeType();
            }
            String targetType = legacyLottie ? "sticker" : m.getType();
            String mime = StrUtil.blankToDefault(StrUtil.blankToDefault(m.getMimeType(), infoMime), guessMime(targetType));
            if ("sticker".equals(targetType) || "application/was".equalsIgnoreCase(mime)) {
                StickerPayload unpacked = unpackStickerIfNeeded(bytes, mime);
                bytes = unpacked.bytes();
                mime = unpacked.mime();
            }
            String name = StrUtil.blankToDefault(m.getFileName(), targetType + "-" + m.getId() + extension(mime));
            String url = fileHelper.save(bytes, name, "whatsapp", mime);
            ChannelWaMessageDO upd = new ChannelWaMessageDO().setId(m.getId()).setFileUrl(url)
                    .setFileSize((long) bytes.length).setMimeType(mime);
            if (legacyLottie) {
                upd.setType("sticker").setTextBody("").setMediaId("evo:" + m.getWaMessageId());
                m.setType("sticker").setTextBody("").setMediaId("evo:" + m.getWaMessageId());
            }
            messageMapper.updateById(upd);
            m.setFileUrl(url).setFileSize((long) bytes.length).setMimeType(mime);
            return url;
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            throw exception(WA_API_FAIL, e.getMessage());
        }
    }

    private record StickerPayload(byte[] bytes, String mime) {}

    /**
     * WhatsApp 动态贴纸（lottieStickerMessage）下载后常为 application/was（本质是 ZIP，内含 animation/animation.json 或图片）。
     * 在落盘前自动解包为 Lottie JSON 或标准图片，前端即可直接流畅渲染。
     */
    private static StickerPayload unpackStickerIfNeeded(byte[] raw, String fallbackMime) {
        if (raw == null || raw.length < 4) {
            return new StickerPayload(raw == null ? new byte[0] : raw, fallbackMime);
        }
        // 1. ZIP 容器（.was / .lottie）：提取 animation.json（Lottie 动画）或内嵌图片
        if (raw[0] == 0x50 && raw[1] == 0x4B && raw[2] == 0x03 && raw[3] == 0x04) {
            byte[] lottieJson = null;
            byte[] fallbackImg = null;
            String fallbackImgMime = null;
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(raw))) {
                java.util.zip.ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String ename = entry.getName().toLowerCase();
                    if (ename.endsWith(".json")) {
                        byte[] data = zis.readAllBytes();
                        if (ename.endsWith("animation.json") || lottieJson == null) {
                            lottieJson = data;
                        }
                    } else if (fallbackImg == null && (ename.endsWith(".webp") || ename.endsWith(".png") || ename.endsWith(".gif"))) {
                        fallbackImg = zis.readAllBytes();
                        fallbackImgMime = ename.endsWith(".png") ? "image/png" : ename.endsWith(".gif") ? "image/gif" : "image/webp";
                    }
                }
            } catch (Exception ignored) {
                // 非标准 ZIP，按原样回退
            }
            if (lottieJson != null && lottieJson.length > 0) {
                return new StickerPayload(lottieJson, "application/json");
            }
            if (fallbackImg != null && fallbackImg.length > 0) {
                return new StickerPayload(fallbackImg, fallbackImgMime);
            }
        }
        // 2. 原始 Lottie JSON（直接以 '{' 开头）
        int first = 0;
        while (first < raw.length && (raw[first] == ' ' || raw[first] == '\n' || raw[first] == '\r' || raw[first] == '\t')) {
            first++;
        }
        if (first < raw.length && raw[first] == '{') {
            return new StickerPayload(raw, "application/json");
        }
        // 3. 标准静态/动态图片贴纸（WebP / PNG / GIF）
        if (raw.length >= 12 && raw[0] == 'R' && raw[1] == 'I' && raw[2] == 'F' && raw[3] == 'F'
                && raw[8] == 'W' && raw[9] == 'E' && raw[10] == 'B' && raw[11] == 'P') {
            return new StickerPayload(raw, "image/webp");
        }
        if (raw[0] == (byte) 0x89 && raw[1] == 0x50 && raw[2] == 0x4E && raw[3] == 0x47) {
            return new StickerPayload(raw, "image/png");
        }
        if (raw[0] == 'G' && raw[1] == 'I' && raw[2] == 'F' && raw[3] == '8') {
            return new StickerPayload(raw, "image/gif");
        }
        return new StickerPayload(raw, fallbackMime);
    }

    private static final java.util.concurrent.ScheduledExecutorService MEDIA_RETRY_SCHEDULER =
            java.util.concurrent.Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "wa-media-prestore-retry");
                t.setDaemon(true);
                return t;
            });

    /** 收到的图片/贴纸入库时预存到文件服务；若首次因竞态或代理抖动失败，自动在 3 秒与 15 秒后延迟重试落盘 */
    private void preStoreInboundMedia(ChannelWaAccountDO a, ChannelWaMessageDO msg) {
        if (!"image".equals(msg.getType()) && !"sticker".equals(msg.getType())) {
            return;
        }
        if (StrUtil.isNotBlank(msg.getFileUrl()) || StrUtil.isBlank(msg.getMediaId())) {
            return;
        }
        try {
            downloadAndStoreMedia(a, msg);
        } catch (Exception e) {
            log.warn("[preStoreInboundMedia] 首次预存媒体失败，将延迟重试 accountId={} msgId={} mediaId={}：{}",
                    a.getId(), msg.getId(), msg.getMediaId(), e.getMessage());
            Long tenantId = cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getTenantId();
            Long accountId = a.getId();
            Long messageId = msg.getId();
            if (tenantId != null && accountId != null && messageId != null) {
                scheduleMediaPreStoreRetry(tenantId, accountId, messageId, 3);
                scheduleMediaPreStoreRetry(tenantId, accountId, messageId, 15);
            }
        }
    }

    private void scheduleMediaPreStoreRetry(Long tenantId, Long accountId, Long messageId, long delaySeconds) {
        MEDIA_RETRY_SCHEDULER.schedule(() -> {
            try {
                cn.iocoder.yudao.framework.tenant.core.util.TenantUtils.execute(tenantId, () -> {
                    ChannelWaMessageDO latest = messageMapper.selectById(messageId);
                    if (latest == null || StrUtil.isNotBlank(latest.getFileUrl()) || StrUtil.isBlank(latest.getMediaId())) {
                        return;
                    }
                    ChannelWaAccountDO acc = accountMapper.selectById(accountId);
                    if (acc == null) {
                        return;
                    }
                    downloadAndStoreMedia(acc, latest);
                    log.info("[preStoreInboundMedia] 延迟 {}s 重试预存成功 msgId={}", delaySeconds, messageId);
                });
            } catch (Exception ex) {
                log.warn("[preStoreInboundMedia] 延迟 {}s 重试预存失败 msgId={}：{}", delaySeconds, messageId, ex.getMessage());
            }
        }, delaySeconds, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** 发送图片、视频、语音或文件（24 小时窗口内） */
    public ChannelWaMessageRespVO sendMedia(Long userId, Long conversationId, MultipartFile file, String caption) throws Exception {
        if (file == null || file.isEmpty()) {
            throw exception(WA_CONTENT_EMPTY);
        }
        return sendMediaBytes(userId, conversationId, file.getBytes(), file.getOriginalFilename(),
                file.getContentType(), null, caption);
    }

    /** 发送已存储在话术库或系统文件服务中的附件（避免浏览器重复下载再上传） */
    public ChannelWaMessageRespVO sendStoredMedia(Long userId, Long conversationId, String fileUrl,
                                                  String fileName, String mimeType, String caption) throws Exception {
        String cleanUrl = StrUtil.trim(fileUrl);
        if (StrUtil.isBlank(cleanUrl)) {
            throw exception(WA_CONTENT_EMPTY);
        }
        // 严格按 URL 路径判断是否本系统文件（不能用 contains：攻击者可用 ?u=/admin-api/infra/file/ 绕过白名单）
        boolean localInfraFile = ChannelFileHelper.isLocalInfraFileUrl(cleanUrl);
        if (!localInfraFile && !quickReplyService.isAttachmentUrlAllowed(userId, cleanUrl)) {
            throw exception(AI_LLM_FAIL, "附件地址无效或无权访问");
        }
        byte[] bytes = fileHelper.load(cleanUrl);
        if (bytes == null || bytes.length == 0) {
            throw exception(WA_CONTENT_EMPTY);
        }
        return sendMediaBytes(userId, conversationId, bytes, fileName, mimeType, cleanUrl, caption);
    }

    private ChannelWaMessageRespVO sendMediaBytes(Long userId, Long conversationId, byte[] bytes,
                                                  String originalFilename, String rawContentType,
                                                  String existingUrl, String caption) throws Exception {
        ChannelWaConversationDO conv = validateConversation(userId, conversationId);
        ChannelWaAccountDO a = accountMapper.selectById(conv.getAccountId());
        requireAccountEnabled(a);
        if (!a.isWeb() && !windowOpen(conv)) {
            throw exception(sendWindowClosedError(a));
        }
        if (bytes == null || bytes.length == 0) {
            throw exception(WA_CONTENT_EMPTY);
        }
        if (a.isWeb()) {
            return sendWebMediaBytes(a, conv, bytes, originalFilename, rawContentType, existingUrl, caption);
        }
        if (cn.iocoder.yudao.module.channel.service.social.ChannelSocialService.isSocial(a.getPlatform())) {
            throw exception(AI_LLM_FAIL, "视频评论只能回复文字，请先移除附件"); // 评论回复只能发文字
        }
        if (a.isSocialApi()) {
            throw exception(AI_LLM_FAIL, "当前 " + platformLabel(a) + " 托管连接暂不支持发送附件，请先移除附件");
        }
        if (!a.isWhatsApp()) {
            return sendMessagingMediaBytes(userId, a, conv, bytes, originalFilename, rawContentType, existingUrl, caption);
        }
        String mime = StrUtil.blankToDefault(rawContentType, "application/octet-stream");
        String kind = WaGraphClient.mediaKind(mime);
        if (bytes.length > ("image".equals(kind) ? IMAGE_LIMIT : OTHER_LIMIT)) {
            throw exception(WA_FILE_TOO_LARGE);
        }
        String uploadMime = mime;
        if ("document".equals(kind) && uploadMime.startsWith("image/")) {
            uploadMime = "application/octet-stream"; // 非 JPEG/PNG 的图片按文件发送
        }
        String name = StrUtil.blankToDefault(originalFilename, "file" + extension(uploadMime));
        channelSendPolicyService.checkWhatsApp(a.getId(), conv.getWaId(), false);
        String url = StrUtil.isNotBlank(existingUrl) ? existingUrl : fileHelper.save(bytes, name, "whatsapp", rawContentType);
        String wamid;
        try {
            if (a.isEvolution()) {
                wamid = evolutionService.sendMedia(a, conv.getWaId(), "sticker".equals(kind) ? "image" : kind, bytes, uploadMime, name, caption);
            } else {
                String mediaId = WaGraphClient.upload(a, bytes, name, uploadMime);
                wamid = WaGraphClient.sendMedia(a, conv.getWaId(), kind, mediaId, caption, name);
            }
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            // 统一脱敏映射：窗口关闭 / 号码未注册 / 其他发送失败，原始底层信息只记日志
            throw friendlySendFailure(a, conv, e);
        }
        LocalDateTime now = LocalDateTime.now();
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_OUT)
                .waMessageId(wamid).type(kind).textBody(StrUtil.emptyToNull(caption)).mimeType(rawContentType)
                .fileName(name).fileUrl(url).fileSize((long) bytes.length)
                .status(ChannelWaMessageDO.STATUS_SENT).messageTime(now).build();
        messageMapper.insert(msg);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(now).setLastMessagePreview(preview(msg)));
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
        if (conv.getCustomerId() != null && !ChannelWaConversationDO.isGroup(conv.getWaId())) {
            // 发送成功后同步发布事件，由 ChannelOutreachService 监听并（必要时）自动建 7 轮触达计划
            eventPublisher.publishEvent(new cn.iocoder.yudao.module.channel.service.event.ChannelOutboundSentEvent(
                    conv.getCustomerId(), StrUtil.blankToDefault(a.getPlatform(), "whatsapp"), conv.getId(), now));
        }
        return BeanUtils.toBean(msg, ChannelWaMessageRespVO.class);
    }

    /** Messenger：先发附件，再把说明文字作为单独一条文本发出（附件消息不支持说明文字） */
    private ChannelWaMessageRespVO sendMessagingMediaBytes(Long userId, ChannelWaAccountDO a, ChannelWaConversationDO conv,
                                                           byte[] bytes, String originalFilename, String rawContentType,
                                                           String existingUrl, String caption) throws Exception {
        if (ChannelWaAccountDO.PLATFORM_INSTAGRAM.equals(a.getPlatform())) {
            throw exception(META_MEDIA_UNSUPPORTED);
        }
        if (bytes.length > MESSENGER_LIMIT) {
            throw exception(WA_FILE_TOO_LARGE);
        }
        channelSendPolicyService.checkWhatsApp(a.getId(), conv.getWaId(), false);
        String mime = StrUtil.blankToDefault(rawContentType, "application/octet-stream");
        String kind = WaGraphClient.messagingKind(mime);
        String name = StrUtil.blankToDefault(originalFilename, "file" + extension(mime));
        String url = StrUtil.isNotBlank(existingUrl) ? existingUrl : fileHelper.save(bytes, name, "whatsapp", rawContentType);
        String mid;
        try {
            mid = WaGraphClient.sendMessagingAttachment(a, conv.getWaId(), kind, bytes, name, mime);
        } catch (WaGraphClient.WaApiException
                | cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient.SocialApiException
                | IllegalStateException e) {
            // Messenger / Instagram 媒体失败与文字一样统一脱敏；原始信息只写日志
            throw friendlySendFailure(a, conv, e);
        }
        LocalDateTime now = LocalDateTime.now();
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_OUT)
                .waMessageId(mid).type("file".equals(kind) ? "document" : kind).mimeType(rawContentType)
                .fileName(name).fileUrl(url).fileSize((long) bytes.length)
                .status(ChannelWaMessageDO.STATUS_SENT).messageTime(now).build();
        messageMapper.insert(msg);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(now).setLastMessagePreview(preview(msg)));
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
        if (StrUtil.isNotBlank(caption)) {
            send(userId, new ChannelWaSendReqVO().setConversationId(conv.getId()).setText(caption));
        }
        return BeanUtils.toBean(msg, ChannelWaMessageRespVO.class);
    }

    /** 官网 IM：文件存到本系统，访客聊天窗口里显示下载链接 */
    private ChannelWaMessageRespVO sendWebMediaBytes(ChannelWaAccountDO a, ChannelWaConversationDO conv,
                                                     byte[] bytes, String originalFilename, String rawContentType,
                                                     String existingUrl, String caption) {
        if (bytes.length > MESSENGER_LIMIT) {
            throw exception(WA_FILE_TOO_LARGE);
        }
        String mime = StrUtil.blankToDefault(rawContentType, "application/octet-stream");
        String name = StrUtil.blankToDefault(originalFilename, "file" + extension(mime));
        String url = StrUtil.isNotBlank(existingUrl) ? existingUrl : fileHelper.save(bytes, name, "webim", rawContentType);
        LocalDateTime now = LocalDateTime.now();
        ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                .accountId(a.getId()).conversationId(conv.getId()).direction(ChannelWaMessageDO.DIRECTION_OUT)
                .waMessageId("webout_" + cn.hutool.core.util.IdUtil.fastSimpleUUID())
                .type(mime.startsWith("image/") ? "image" : "document").textBody(StrUtil.emptyToNull(caption))
                .mimeType(rawContentType).fileName(name).fileUrl(url).fileSize((long) bytes.length)
                .status(ChannelWaMessageDO.STATUS_SENT).messageTime(now).build();
        messageMapper.insert(msg);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                .setLastMessageTime(now).setLastMessagePreview(preview(msg)));
        channelRealtimeService.conversationChanged(msg.getConversationId(), msg.getId(), "out");
        if (conv.getCustomerId() != null && !ChannelWaConversationDO.isGroup(conv.getWaId())) {
            // 发送成功后同步发布事件，由 ChannelOutreachService 监听并（必要时）自动建 7 轮触达计划
            eventPublisher.publishEvent(new cn.iocoder.yudao.module.channel.service.event.ChannelOutboundSentEvent(
                    conv.getCustomerId(), StrUtil.blankToDefault(a.getPlatform(), "whatsapp"), conv.getId(), now));
        }
        return BeanUtils.toBean(msg, ChannelWaMessageRespVO.class);
    }

    /** Messenger 附件上限 25MB */
    private static final int MESSENGER_LIMIT = 25 * 1024 * 1024;

    private static String guessMime(String type) {
        return switch (StrUtil.nullToEmpty(type)) {
            case "image" -> "image/jpeg";
            case "sticker" -> "image/webp";
            case "video" -> "video/mp4";
            case "audio" -> "audio/mpeg";
            default -> "application/octet-stream";
        };
    }

    private static String extension(String mime) {
        return switch (StrUtil.nullToEmpty(mime).toLowerCase()) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            case "application/json" -> ".json";
            case "video/mp4" -> ".mp4";
            case "audio/ogg", "audio/ogg; codecs=opus" -> ".ogg";
            case "audio/mpeg" -> ".mp3";
            case "application/pdf" -> ".pdf";
            default -> "";
        };
    }

    // ==================== 查询 ====================

    public PageResult<ChannelWaConversationRespVO> getConversationPage(Long userId, ChannelWaConversationPageReqVO req) {
        if (Boolean.TRUE.equals(req.getTeam())) {
            return getTeamConversationPage(userId, req);
        }
        boolean one = req.getAccountId() != null;
        if (one) {
            validateAccount(userId, req.getAccountId());
        }
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope scope =
                channelDashboardService.resolveScope(userId, null);
        boolean allScope = scope.isAll();
        // 管理员/进入客户后台：默认列表就是本公司全部会话（含成员负责的）；成员只看自己号码上的和转交给自己的
        Collection<Long> accountIds = one
                ? List.of(req.getAccountId())
                : allScope
                    ? accountMapper.selectList().stream().filter(x -> !isLegacyAccount(x))
                            .map(ChannelWaAccountDO::getId).toList()
                    : accountMapper.selectListByUserId(userId).stream().filter(x -> !isLegacyAccount(x))
                            .map(ChannelWaAccountDO::getId).toList();
        if (accountIds.isEmpty()) {
            accountIds = List.of(-1L); // 自己没有号码，但可能有别人转交过来的会话
        }
        PageResult<ChannelWaConversationDO> page = allScope
                ? conversationMapper.selectPageAll(req, accountIds)
                : conversationMapper.selectPage(req, accountIds, userId, one);
        // 同事之间互发消息会生成"内部会话"，不在客户会话列表里展示（CRM-03）
        page = dropInternalConversations(page);
        return new PageResult<>(toConversationVOs(page.getList()), page.getTotal());
    }

    /**
     * 团队会话：数据权限范围内其他同事负责的会话（主管查看、必要时接手），
     * 以及同事「公开给团队」的会话（全公司成员都能看到，成员只能看到这一部分）。
     */
    private PageResult<ChannelWaConversationRespVO> getTeamConversationPage(Long userId, ChannelWaConversationPageReqVO req) {
        // 团队会话 = 被显式「公开给团队」的会话：谁公开的都能在团队里看到，全公司可见
        PageResult<ChannelWaConversationDO> page = dropInternalConversations(
                conversationMapper.selectTeamPage(req, userId, null, null, null));
        List<ChannelWaConversationRespVO> list = toConversationVOs(page.getList());
        // 管理员能直接处理；其他人只能查看（要接手得由负责人转交）
        Map<Long, ChannelWaConversationDO> byId = page.getList().stream()
                .collect(Collectors.toMap(ChannelWaConversationDO::getId, Function.identity()));
        list.forEach(vo -> vo.setCanHandle(canHandle(userId, byId.get(vo.getId()))));
        return new PageResult<>(list, page.getTotal());
    }

    /** 本公司所有 WhatsApp 号码（纯数字），用于隐藏"同事之间互发消息"产生的内部会话（CRM-03） */
    private Set<String> ownNumberDigits() {
        Set<String> out = new HashSet<>();
        for (ChannelWaAccountDO a : accountMapper.selectList()) {
            String phone = StrUtil.blankToDefault(a.getDisplayPhone(), a.getPhoneNumberId());
            String digits = phone == null ? "" : phone.replaceAll("\\D", "");
            if (digits.length() >= 6) {
                out.add(digits);
            }
        }
        return out;
    }

    private boolean isInternalConversation(ChannelWaConversationDO c, Set<String> ownDigits) {
        if (!ChannelWaAccountDO.PLATFORM_WHATSAPP.equals(StrUtil.blankToDefault(c.getPlatform(),
                ChannelWaAccountDO.PLATFORM_WHATSAPP))) {
            return false;
        }
        String digits = StrUtil.nullToEmpty(c.getWaId()).replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return false;
        }
        return ownDigits.contains(digits) || ownDigits.contains(digits.substring(Math.max(0, digits.length() - 10)));
    }

    /** 过滤掉内部会话，并按过滤数量修正 total，避免翻页出现空页 */
    private PageResult<ChannelWaConversationDO> dropInternalConversations(PageResult<ChannelWaConversationDO> page) {
        Set<String> own = ownNumberDigits();
        if (own.isEmpty() || page.getList().isEmpty()) {
            return page;
        }
        List<ChannelWaConversationDO> kept = page.getList().stream()
                .filter(c -> !isInternalConversation(c, own)).toList();
        long removed = page.getList().size() - kept.size();
        return new PageResult<>(kept, Math.max(0, page.getTotal() - removed));
    }

    /** 空集合换成 [-1]：IN (-1) 不会命中任何数据，避免生成 IN () */
    private static <T extends Collection<Long>> Collection<Long> nonEmpty(T ids) {
        return ids == null ? null : ids.isEmpty() ? List.of(-1L) : ids;
    }

    /** 我的数据权限范围内的其他同事（不含自己）；null 表示可看全部（例如管理员） */
    private Set<Long> teamUsers(Long userId) {
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope s =
                channelDashboardService.resolveScope(userId, null);
        if (s.isAll()) {
            return null;
        }
        Set<Long> set = new HashSet<>(s.getUserIds());
        set.remove(userId);
        return set;
    }

    /** 设置号码的接待成员（按顺序轮流分配新客户） */
    public void setAssignees(Long userId, Long accountId, List<Long> userIds) {
        validateAccount(userId, accountId);
        accountMapper.updateById(new ChannelWaAccountDO().setId(accountId)
                .setAssignUserIds(channelAssignService.normalize(userIds)).setAssignCursor(0));
    }

    // ==================== 会话整理：归档、收藏、备注名、转交 ====================

    public void archiveConversation(Long userId, Long id, boolean archived) {
        validateConversation(userId, id);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setArchived(archived));
    }

    /** 群聊的 AI 自动回复开关：群聊默认不回复，需要的群手动开启 */
    public void setGroupAiEnabled(Long userId, Long id, boolean enabled) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        if (!ChannelWaConversationDO.isGroup(c.getWaId())) {
            throw exception(AI_LLM_FAIL, "此会话不是 WhatsApp 群聊");
        }
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setAiEnabled(enabled));
        logActivity(id, userId, enabled ? "开启了这个群的 AI 自动回复" : "关闭了这个群的 AI 自动回复");
    }

    public void setPrivateAiEnabled(Long userId, Long id, boolean enabled) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        if (!c.isWhatsApp() || ChannelWaConversationDO.isGroup(c.getWaId())) {
            throw exception(AI_LLM_FAIL, "此会话不是 WhatsApp 私聊");
        }
        if (c.allowsAiReply() == enabled) {
            return;
        }
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setPrivateAiEnabled(enabled));
        logActivity(id, userId, userName(userId) + (enabled ? " 开启了此会话的 AI 自动回复" : " 关闭了此会话的 AI 自动回复"));
        channelRealtimeService.conversationChanged(id, null, "private-ai");
    }

    /** 查询当前可见/可管理范围内所有未归档对话的 AI 托管汇总状态（COUNT 聚合，不再全量拉会话表） */
    public Map<String, Object> getBatchAiStatus(Long userId, Long accountId) {
        long total = conversationMapper.selectCount(manageableConversationsQuery(userId, accountId));
        long enabledCount = conversationMapper.selectCount(manageableAiEnabledQuery(userId, accountId));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("totalCount", total);
        res.put("enabledCount", enabledCount);
        res.put("allEnabled", total > 0 && enabledCount == total);
        res.put("anyEnabled", enabledCount > 0);
        return res;
    }

    /** 一键开启/关闭当前可见/可管理范围内所有未归档对话（含私聊与群聊）的 AI 托管（按 id 分批 UPDATE） */
    public Map<String, Object> setBatchAiEnabled(Long userId, Long accountId, boolean enabled) {
        // 先按「当前用户可见/可管理」的条件取出会话 id，再按 id 分批更新。
        // 不能直接按 accountId 全量 UPDATE：那会把同账号下其他同事的私有会话一起改掉（越权）。
        List<ChannelWaConversationDO> rows = conversationMapper.selectList(
                manageableConversationsQuery(userId, accountId)
                        .select(ChannelWaConversationDO::getId, ChannelWaConversationDO::getWaId,
                                ChannelWaConversationDO::getAiEnabled, ChannelWaConversationDO::getPrivateAiEnabled));
        List<Long> needIds = new ArrayList<>();
        long enabledBefore = 0;
        for (ChannelWaConversationDO c : rows) {
            if (c.allowsAiReply()) {
                enabledBefore++;
            }
            if (c.allowsAiReply() != enabled
                    || !Objects.equals(c.getPrivateAiEnabled(), enabled)
                    || !Objects.equals(c.getAiEnabled(), enabled)) {
                needIds.add(c.getId());
            }
        }
        final int batch = 500;
        for (int i = 0; i < needIds.size(); i += batch) {
            conversationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                    .in(ChannelWaConversationDO::getId, needIds.subList(i, Math.min(i + batch, needIds.size())))
                    .set(ChannelWaConversationDO::getPrivateAiEnabled, enabled)
                    .set(ChannelWaConversationDO::getAiEnabled, enabled));
        }
        long total = rows.size();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("totalCount", total);
        res.put("updatedCount", needIds.size());
        res.put("enabledCount", enabled ? total : 0);
        res.put("allEnabled", enabled && total > 0);
        res.put("enabled", enabled);
        return res;
    }

    /** 可管理/可见范围内的未归档会话（只构造条件，不做全量查询） */
    private LambdaQueryWrapperX<ChannelWaConversationDO> manageableConversationsQuery(Long userId, Long accountId) {
        boolean one = accountId != null;
        if (one) {
            validateAccount(userId, accountId);
        }
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope scope =
                channelDashboardService.resolveScope(userId, null);
        boolean allScope = scope.isAll();
        Collection<Long> accountIds = manageableAccountIds(userId, accountId);
        LambdaQueryWrapperX<ChannelWaConversationDO> q = allScope
                ? new LambdaQueryWrapperX<ChannelWaConversationDO>().in(ChannelWaConversationDO::getAccountId, accountIds)
                : conversationMapper.mineQuery(accountIds, userId, one);
        q.and(w -> w.isNull(ChannelWaConversationDO::getArchived).or().eq(ChannelWaConversationDO::getArchived, false));
        return q;
    }

    /** AI 托管已开启的会话条件：与 DO.allowsAiReply() 保持一致（WhatsApp 私聊默认开、群聊默认关；其它平台看 aiEnabled） */
    private LambdaQueryWrapperX<ChannelWaConversationDO> manageableAiEnabledQuery(Long userId, Long accountId) {
        LambdaQueryWrapperX<ChannelWaConversationDO> q = manageableConversationsQuery(userId, accountId);
        q.apply("((COALESCE(platform, 'whatsapp') = 'whatsapp' AND (wa_id IS NULL OR wa_id NOT LIKE '%@g.us') "
                + "AND COALESCE(private_ai_enabled, 1) = 1) OR COALESCE(ai_enabled, 0) = 1)");
        return q;
    }

    private Collection<Long> manageableAccountIds(Long userId, Long accountId) {
        boolean one = accountId != null;
        if (one) {
            return List.of(accountId);
        }
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope scope =
                channelDashboardService.resolveScope(userId, null);
        boolean allScope = scope.isAll();
        Collection<Long> accountIds = allScope
                ? accountMapper.selectList().stream().filter(x -> !isLegacyAccount(x))
                        .map(ChannelWaAccountDO::getId).toList()
                : accountMapper.selectListByUserId(userId).stream().filter(x -> !isLegacyAccount(x))
                        .map(ChannelWaAccountDO::getId).toList();
        return accountIds.isEmpty() ? List.of(-1L) : accountIds;
    }

    private List<ChannelWaConversationDO> listManageableConversations(Long userId, Long accountId) {
        boolean one = accountId != null;
        if (one) {
            validateAccount(userId, accountId);
        }
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope scope =
                channelDashboardService.resolveScope(userId, null);
        boolean allScope = scope.isAll();
        Collection<Long> accountIds = one
                ? List.of(accountId)
                : allScope
                    ? accountMapper.selectList().stream().filter(x -> !isLegacyAccount(x))
                            .map(ChannelWaAccountDO::getId).toList()
                    : accountMapper.selectListByUserId(userId).stream().filter(x -> !isLegacyAccount(x))
                            .map(ChannelWaAccountDO::getId).toList();
        if (accountIds.isEmpty()) {
            accountIds = List.of(-1L);
        }
        LambdaQueryWrapperX<ChannelWaConversationDO> q = allScope
                ? new LambdaQueryWrapperX<ChannelWaConversationDO>().in(ChannelWaConversationDO::getAccountId, accountIds)
                : conversationMapper.mineQuery(accountIds, userId, one);
        q.and(w -> w.isNull(ChannelWaConversationDO::getArchived).or().eq(ChannelWaConversationDO::getArchived, false));
        return conversationMapper.selectList(q);
    }

    public void starConversation(Long userId, Long id, boolean starred) {
        validateConversation(userId, id);
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setStarred(starred));
    }

    /**
     * 新建 WhatsApp 群聊：扫码接入的号码在 Evolution 里建群，然后落一条群会话，可选发第一句话。
     * 返回会话编号，前端直接打开它。
     */
    /** 发起私聊：只创建/复用会话，不发送消息 */
    /**
     * 发起新对话（新建会话或打开已有会话）。
     *
     * 规则（会话管理优化）：
     * - 号码统一成「纯数字国际格式」参与匹配：去空格/括号/连接符、去掉 00 国际前缀；
     * - 去重键 = 发送账号 + 客户国际号码：同账号同号码直接复用原会话（保留历史消息），不同账号各自独立；
     * - 空会话（还没发任何消息）也要出现在左侧列表顶部：写入 last_message_time = 创建时间
     *   （列表按 last_message_time DESC 排序，NULL 在 MySQL 里会排到最后，导致新会话"看不见"）；
     * - 不能给本公司自有号码发起会话（否则会被当成内部会话过滤掉，建完就消失）；
     * - 仅 WhatsApp 号码支持主动发起新对话。
     */
    public Long createConversation(Long userId, Long accountId, String to) {
        ChannelWaAccountDO a = validateAccount(userId, accountId);
        requireAccountEnabled(a);
        if (!a.isWhatsApp()) {
            throw exception(WA_NEW_CHAT_ONLY_WHATSAPP);
        }
        String digits = normalizeNewChatDigits(to);
        if (digits.length() < 8 || digits.length() > 15) {
            throw exception(WA_PHONE_INVALID);
        }
        if (isOwnAccountNumber(digits)) {
            throw exception(WA_PHONE_IS_OWN);
        }
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), digits);
        if (conv == null) {
            // 只有确实要新建会话时才做注册状态预检（已有会话直接返回，不因号码后来失效而拦住历史会话）；
            // 与 verify 接口共用缓存，刚校验完紧接着创建不会重复调用 Evolution。校验在插入会话之前。
            requireRegisteredForNewChat(a, digits);
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(platformOf(a))
                    .waId(digits).customerId(findCustomerId(digits)).unreadCount(0)
                    // 空会话按创建时间排在列表顶部；发出首条消息后会被真实消息时间覆盖
                    .lastMessageTime(LocalDateTime.now())
                    .build();
            conv = insertConversationOrGet(conv);
        } else {
            // 已有会话：不新建、保留全部历史消息；两种情况顺手修正，避免"创建成功却看不到"：
            // 1) 之前被归档 → 恢复到收件箱；
            // 2) 历史遗留的空会话（没有消息、last_message_time 为空）→ 补上当前时间使其排在列表顶部
            boolean archived = Boolean.TRUE.equals(conv.getArchived());
            boolean emptyLegacy = conv.getLastMessageTime() == null;
            if (archived || emptyLegacy) {
                ChannelWaConversationDO update = new ChannelWaConversationDO().setId(conv.getId());
                if (archived) {
                    update.setArchived(false);
                }
                if (emptyLegacy) {
                    update.setLastMessageTime(LocalDateTime.now());
                }
                conversationMapper.updateById(update);
            }
        }
        return conv.getId();
    }

    /** 新对话号码规范化：纯数字；去掉 00 国际前缀；+ 号本身由 digits 去除 */
    static String normalizeNewChatDigits(String raw) {
        String d = digits(raw);
        if (d.startsWith("00") && d.length() > 9) {
            d = d.substring(2);
        }
        return d;
    }

    // ==================== 号码注册状态校验（WhatsApp） ====================

    /** 校验结果状态：已注册 */
    public static final String NUMBER_STATUS_REGISTERED = "registered";
    /** 校验结果状态：未注册 */
    public static final String NUMBER_STATUS_UNREGISTERED = "unregistered";
    /** 校验结果状态：暂时无法验证（超时 / 5xx / 401 / 404 / 畸形 / 未启用 / 账号离线） */
    public static final String NUMBER_STATUS_UNKNOWN = "unknown";
    /** 校验结果状态：官方 Cloud API 不支持发送前预检 */
    public static final String NUMBER_STATUS_UNSUPPORTED = "unsupported";
    /** 校验结果状态：已有会话（直接打开，不再新建） */
    public static final String NUMBER_STATUS_EXISTING = "existing";

    /** 号码校验缓存：同一租户 + 发送账号 + 号码维度；verify 接口与 createConversation / send 兜底共用 */
    private static final String NUMBER_CHECK_KEY_PREFIX = "cgch:wa:number-check:";
    private static final Duration NUMBER_CHECK_REGISTERED_TTL = Duration.ofSeconds(600);
    private static final Duration NUMBER_CHECK_UNREGISTERED_TTL = Duration.ofSeconds(300);

    /** 号码注册状态校验的内部结果；existingConversationId 仅 status=existing 时非空 */
    public record NumberCheck(String status, String reason, Long existingConversationId) {
    }

    /**
     * 校验客户号码是否已注册 WhatsApp（新建会话 / 首次发送前的预检接口）。
     * <ul>
     *   <li>先查同账号同号码的已有会话：有则直接返回 existing，不调用 Evolution，也不因号码后来失效而拦住打开历史会话；</li>
     *   <li>官方 Cloud API 无法查询收件人注册状态 → unsupported（CLOUD_NO_PRECHECK），交给发送回执兜底；</li>
     *   <li>仅扫码接入（Evolution）的号码调用 Evolution 查询：true → registered、false → unregistered、null/异常 → unknown；</li>
     *   <li>registered 缓存 10 分钟、unregistered 缓存 5 分钟；unknown / unsupported / existing 不缓存；</li>
     *   <li>任何异常都按 unknown 返回，绝不误判为未注册；第三方原始 message / code 只记日志，不返回前端。</li>
     * </ul>
     */
    public ChannelWaNumberVerifyRespVO verifyNumber(Long userId, Long accountId, String phone) {
        ChannelWaAccountDO a = validateAccount(userId, accountId);
        requireAccountEnabled(a);
        if (!a.isWhatsApp()) {
            throw exception(WA_NEW_CHAT_ONLY_WHATSAPP);
        }
        String digits = normalizeNewChatDigits(phone);
        if (digits.length() < 8 || digits.length() > 15) {
            throw exception(WA_PHONE_INVALID);
        }
        NumberCheck result = checkWaNumber(a, digits);
        return ChannelWaNumberVerifyRespVO.builder()
                .status(result.status())
                .normalizedPhone("+" + digits)
                .accountId(a.getId())
                .existingConversationId(result.existingConversationId())
                .reason(result.reason())
                .build();
    }

    /**
     * 号码注册状态校验（verify 接口、createConversation、send 新号码分支共用）。
     *
     * @param a      已通过 validateAccount 校验并确认是 WhatsApp 的账号
     * @param digits 已规整的纯数字国际号码（8~15 位）
     */
    private NumberCheck checkWaNumber(ChannelWaAccountDO a, String digits) {
        ChannelWaConversationDO existing = conversationMapper.selectByAccountIdAndWaId(a.getId(), digits);
        if (existing != null) {
            return new NumberCheck(NUMBER_STATUS_EXISTING, null, existing.getId());
        }
        if (!a.isEvolution()) {
            // 官方 Cloud API 不提供收件人注册状态查询：不调用 Evolution，由发送回执兜底，避免把官方号码误判为未注册
            return new NumberCheck(NUMBER_STATUS_UNSUPPORTED, "CLOUD_NO_PRECHECK", null);
        }
        if (!evolutionService.enabled()) {
            return new NumberCheck(NUMBER_STATUS_UNKNOWN, "SERVICE_DISABLED", null);
        }
        if (!ChannelWaAccountDO.CONN_OPEN.equals(a.getConnState())) {
            return new NumberCheck(NUMBER_STATUS_UNKNOWN, "ACCOUNT_OFFLINE", null);
        }
        String cached = cachedNumberStatus(a, digits);
        if (cached != null) {
            return new NumberCheck(cached, null, null);
        }
        try {
            Boolean exists = evolutionService.checkNumber(a, digits);
            if (Boolean.TRUE.equals(exists)) {
                cacheNumberStatus(a, digits, NUMBER_STATUS_REGISTERED, NUMBER_CHECK_REGISTERED_TTL);
                return new NumberCheck(NUMBER_STATUS_REGISTERED, null, null);
            }
            if (Boolean.FALSE.equals(exists)) {
                cacheNumberStatus(a, digits, NUMBER_STATUS_UNREGISTERED, NUMBER_CHECK_UNREGISTERED_TTL);
                return new NumberCheck(NUMBER_STATUS_UNREGISTERED, null, null);
            }
            log.warn("[checkWaNumber][账号 {} 号码 {} 查询未返回明确的 exists，按无法验证处理]",
                    a.getId(), maskPhone(digits));
        } catch (Exception e) {
            log.warn("[checkWaNumber][账号 {} 号码 {} 校验异常，按无法验证处理] {}",
                    a.getId(), maskPhone(digits), e.getMessage());
        }
        return new NumberCheck(NUMBER_STATUS_UNKNOWN, "PROVIDER_ERROR", null);
    }

    private static String numberCheckKey(ChannelWaAccountDO a, String digits) {
        return NUMBER_CHECK_KEY_PREFIX + a.getTenantId() + ":" + a.getId() + ":" + digits;
    }

    /** 读号码校验缓存：只认 registered / unregistered；Redis 异常时当作未命中（不影响主流程） */
    private String cachedNumberStatus(ChannelWaAccountDO a, String digits) {
        try {
            String v = stringRedisTemplate.opsForValue().get(numberCheckKey(a, digits));
            return NUMBER_STATUS_REGISTERED.equals(v) || NUMBER_STATUS_UNREGISTERED.equals(v) ? v : null;
        } catch (Exception e) {
            log.debug("[checkWaNumber][读取号码校验缓存失败，改为实时查询] {}", e.getMessage());
            return null;
        }
    }

    private void cacheNumberStatus(ChannelWaAccountDO a, String digits, String status, Duration ttl) {
        try {
            stringRedisTemplate.opsForValue().set(numberCheckKey(a, digits), status, ttl);
        } catch (Exception e) {
            log.debug("[checkWaNumber][写入号码校验缓存失败，忽略] {}", e.getMessage());
        }
    }

    /** 日志里的号码脱敏：保留前 2 位与后 4 位，例如 +86******5407 */
    static String maskPhone(String raw) {
        String d = digits(raw);
        if (d.length() <= 6) {
            return "****";
        }
        return "+" + d.substring(0, 2) + "******" + d.substring(d.length() - 4);
    }

    /** 发送在新建会话前遇到未注册 / 无法验证时，转成对应错误码（不插入空会话、不发送） */
    private void requireRegisteredForNewChat(ChannelWaAccountDO a, String digits) {
        if (!a.isEvolution()) {
            return; // 官方账号无法预检，交给发送回执兜底
        }
        NumberCheck check = checkWaNumber(a, digits);
        if (NUMBER_STATUS_UNREGISTERED.equals(check.status())) {
            throw exception(WA_PHONE_NOT_REGISTERED);
        }
        if (NUMBER_STATUS_UNKNOWN.equals(check.status())) {
            throw exception(WA_PHONE_VERIFY_UNAVAILABLE);
        }
    }

    /**
     * 发送失败统一映射：原始异常只写日志，不把第三方 message / code 暴露给用户。
     * 窗口关闭类仅对 WhatsApp 保持 WA_WINDOW_CLOSED（文案仍含「24 小时」「模板」，触达服务据此识别），
     * 非 WhatsApp 走 MESSAGE_SEND_FAILED；高置信未注册类仅对 WhatsApp → WA_PHONE_NOT_REGISTERED；
     * 其他 → WA_SEND_FAILED / MESSAGE_SEND_FAILED 固定友好文案。
     */
    RuntimeException friendlySendFailure(ChannelWaAccountDO a, ChannelWaConversationDO conv, Exception e) {
        String raw = StrUtil.nullToEmpty(e.getMessage());
        String lower = raw.toLowerCase(Locale.ROOT);
        log.warn("[send][账号 {} 会话 {} 号码 {} 发送失败] {}",
                a == null ? null : a.getId(), conv == null ? null : conv.getId(),
                maskPhone(conv == null ? "" : conv.getWaId()), raw);
        boolean wa = a != null && a.isWhatsApp();
        if (wa && isWindowClosedSendError(lower)) {
            return exception(WA_WINDOW_CLOSED);
        }
        if (wa && isUnregisteredSendError(lower)) {
            return exception(WA_PHONE_NOT_REGISTERED);
        }
        // 非 WhatsApp（Messenger / Instagram 等）不要出现 WhatsApp 措辞
        return exception(wa ? WA_SEND_FAILED : MESSAGE_SEND_FAILED);
    }

    static boolean isWindowClosedSendError(String lower) {
        return lower.contains("131047") || lower.contains("24 小时") || lower.contains("24小时")
                || lower.contains("window") || lower.contains("re-engagement") || lower.contains("reengagement");
    }

    /**
     * 前置窗口校验失败时按渠道选择文案：WhatsApp 有「已审核模板」可发；
     * Messenger / Instagram 不支持模板，不能套用「只能发送模板消息」。
     */
    static ErrorCode sendWindowClosedError(ChannelWaAccountDO a) {
        return a != null && a.isWhatsApp() ? WA_WINDOW_CLOSED : MESSAGE_WINDOW_CLOSED;
    }

    /**
     * 「号码未注册」只按高置信特征判断；实例 / 会话不存在等配置问题不能当成未注册。
     * 131026（Message Undeliverable）还可能是未接受条款、客户端版本过低等原因，不能据此判定未注册，走通用失败。
     */
    static boolean isUnregisteredSendError(String lower) {
        if (lower.contains("not a whatsapp user") || lower.contains("not on whatsapp")) {
            return true;
        }
        if (lower.contains("not exist")) {
            if (lower.contains("instance") || lower.contains("session")) {
                return false;
            }
            return lower.contains("number") || lower.contains("whatsapp") || lower.contains("contact")
                    || lower.contains("jid") || lower.contains("recipient") || lower.contains("phone")
                    || lower.contains("user") || lower.contains("chat");
        }
        return false;
    }

    public Long createGroup(Long userId,
                            cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaGroupCreateReqVO req) {
        ChannelWaAccountDO a = validateAccount(userId, req.getAccountId());
        requireAccountEnabled(a);
        if (!a.isEvolution()) {
            throw exception(WA_GROUP_ONLY_EVOLUTION);
        }
        java.util.List<String> parts = req.getParticipants().stream()
                .map(cn.iocoder.yudao.module.channel.service.evolution.EvolutionClient::digits)
                .filter(StrUtil::isNotBlank).distinct().toList();
        if (parts.isEmpty()) {
            throw exception(WA_GROUP_NO_PARTICIPANTS);
        }
        String jid = evolutionService.createGroup(a, StrUtil.trim(req.getSubject()), parts);
        if (StrUtil.isBlank(jid)) {
            throw exception(WA_GROUP_CREATE_FAILED);
        }
        String waId = waKey(jid);
        ChannelWaConversationDO conv = conversationMapper.selectByAccountIdAndWaId(a.getId(), waId);
        Long convId;
        if (conv == null) {
            conv = ChannelWaConversationDO.builder().accountId(a.getId()).platform(platformOf(a))
                    .waId(waId).profileName(StrUtil.maxLength(req.getSubject(), 200))
                    .customerId(null).unreadCount(0).build();
            conv.setOwnerUserId(userId);
            conv = insertConversationOrGet(conv);
            convId = conv.getId();
        } else {
            convId = conv.getId();
            conversationMapper.updateById(new ChannelWaConversationDO().setId(convId)
                    .setProfileName(StrUtil.maxLength(req.getSubject(), 200)));
        }
        if (StrUtil.isNotBlank(req.getMessage())) {
            var send = new cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaSendReqVO();
            send.setConversationId(convId);
            send.setText(StrUtil.trim(req.getMessage()));
            send(userId, send);
        }
        return convId;
    }

    /**
     * 合并两个重复会话（同一个人因为不同 id 建出了两个窗口）：
     * 把 source 的消息与事件并到 target，再把 source 删掉。返回 target 编号。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Long mergeConversations(Long userId, Long sourceId, Long targetId) {
        if (sourceId == null || targetId == null || sourceId.equals(targetId)) {
            throw exception(WA_CONVERSATION_MERGE_INVALID);
        }
        ChannelWaConversationDO source = conversationMapper.selectById(sourceId);
        ChannelWaConversationDO target = conversationMapper.selectById(targetId);
        if (source == null || target == null || !Objects.equals(source.getAccountId(), target.getAccountId())) {
            throw exception(WA_CONVERSATION_MERGE_INVALID);
        }
        validateAccount(userId, source.getAccountId());

        // 消息与事件改挂到 target
        messageMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaMessageDO>()
                .eq(ChannelWaMessageDO::getConversationId, sourceId)
                .set(ChannelWaMessageDO::getConversationId, targetId));
        conversationEventMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationEventDO>()
                        .eq(ChannelWaConversationEventDO::getConversationId, sourceId)
                        .set(ChannelWaConversationEventDO::getConversationId, targetId));

        // target 补上 source 的 chat_id（如果自己没有）
        ChannelWaConversationDO patch = new ChannelWaConversationDO().setId(targetId)
                .setLastInboundTime(max(target.getLastInboundTime(), source.getLastInboundTime()))
                .setUnreadCount((target.getUnreadCount() == null ? 0 : target.getUnreadCount())
                        + (source.getUnreadCount() == null ? 0 : source.getUnreadCount()));
        if (StrUtil.isBlank(target.getProviderChatId()) && StrUtil.isNotBlank(source.getProviderChatId())) {
            patch.setProviderChatId(source.getProviderChatId());
        }
        if (target.isWhatsApp() && !ChannelWaConversationDO.isGroup(target.getWaId())
                && Boolean.FALSE.equals(source.getPrivateAiEnabled())) {
            patch.setPrivateAiEnabled(false);
        }
        // 最新一条消息的时间与预览
        ChannelWaMessageDO latest = messageMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelWaMessageDO>()
                .eq(ChannelWaMessageDO::getConversationId, targetId)
                .orderByDesc(ChannelWaMessageDO::getMessageTime).last("limit 1"));
        if (latest != null) {
            patch.setLastMessageTime(latest.getMessageTime());
            patch.setLastMessagePreview(StrUtil.maxLength(
                    StrUtil.blankToDefault(latest.getTextBody(), "[" + latest.getType() + "]"), 200));
        }
        conversationMapper.updateById(patch);
        conversationMapper.deleteById(sourceId);
        log.info("[mergeConversations][{} 并入 {}，操作人 {}]", sourceId, targetId, userId);
        return targetId;
    }

    private static String cleanPlainText(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String r = s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("\uFFFD", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(\\d+);").matcher(r);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            try {
                int cp = Integer.parseInt(m.group(1));
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                        cp > 31 && Character.isValidCodePoint(cp) ? Character.toString(cp) : m.group(0)));
            } catch (Exception ignore) {
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public void renameConversation(Long userId, Long id, String remarkName) {
        validateConversation(userId, id);
        String cleaned = cleanPlainText(StrUtil.trim(remarkName));
        conversationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                .eq(ChannelWaConversationDO::getId, id)
                .set(ChannelWaConversationDO::getRemarkName, StrUtil.emptyToNull(StrUtil.maxLength(cleaned, 100))));
    }

    /** 转交给同事：之后由对方处理（看得到、能回复），自己不再看到；转回号码所属业务员时清空负责人 */
    /**
     * 把号码转交给同事：号码归属人和他名下（未转交出去的）会话一起换人。
     * 只有管理员能转交别人的号码；普通成员只能转交自己名下的号码。
     * 返回一起转交的会话数。
     */
    /**
     * 离职检查：成员名下还有多少号码、会话、客户。
     * 停用/删除成员前用它提示管理员先转交，避免「人走了，号码和客户没人接」。
     */
    public java.util.Map<String, Object> handoverCheck(Long operatorId, Long userId) {
        boolean allScope = channelDashboardService.resolveScope(operatorId, null).isAll();
        if (!allScope && !Objects.equals(operatorId, userId)) {
            throw exception(WA_ACCOUNT_TRANSFER_FORBIDDEN);
        }
        java.util.List<ChannelWaAccountDO> accounts = accountMapper.selectList(
                new LambdaQueryWrapperX<ChannelWaAccountDO>().eq(ChannelWaAccountDO::getUserId, userId));
        java.util.List<Long> accountIds = accounts.stream().map(ChannelWaAccountDO::getId).toList();
        long conversations;
        if (accountIds.isEmpty()) {
            conversations = conversationMapper.selectCount(new LambdaQueryWrapperX<ChannelWaConversationDO>()
                    .eq(ChannelWaConversationDO::getOwnerUserId, userId));
        } else {
            conversations = conversationMapper.selectCount(new LambdaQueryWrapperX<ChannelWaConversationDO>()
                    .and(w -> w.eq(ChannelWaConversationDO::getOwnerUserId, userId)
                            .or(o -> o.isNull(ChannelWaConversationDO::getOwnerUserId)
                                    .in(ChannelWaConversationDO::getAccountId, accountIds))));
        }
        long customers = customerMapper.selectCount(
                new LambdaQueryWrapperX<cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO>()
                        .eq(cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO::getOwnerUserId, userId));
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("accounts", accounts.size());
        m.put("conversations", conversations);
        m.put("customers", customers);
        return m;
    }

    /**
     * 把号码转交给同事：号码归属人和他名下（未转交出去的）会话一起换人。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public int transferAccount(Long userId, Long accountId, Long toUserId) {
        ChannelWaAccountDO a = validateAccount(userId, accountId);
        cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO to =
                toUserId == null ? null : adminUserApi.getUser(toUserId);
        if (to == null || !cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.isEnable(to.getStatus())) {
            throw exception(WA_ACCOUNT_TRANSFER_INVALID, "请选择要转交的同事");
        }
        boolean allScope = channelDashboardService.resolveScope(userId, null).isAll();
        if (!allScope && !Objects.equals(a.getUserId(), userId)) {
            throw exception(WA_ACCOUNT_TRANSFER_FORBIDDEN);
        }
        Long from = a.getUserId();
        accountMapper.updateById(new ChannelWaAccountDO().setId(accountId).setUserId(toUserId));
        int moved = 0;
        if (from != null && !from.equals(toUserId)) {
            moved = conversationMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                            .eq(ChannelWaConversationDO::getAccountId, accountId)
                            .eq(ChannelWaConversationDO::getOwnerUserId, from)
                            .set(ChannelWaConversationDO::getOwnerUserId, toUserId));
        }
        log.info("[transferAccount][号码 {} 由 {} 转交给 {}，同时转交 {} 个会话]", accountId, from, toUserId, moved);
        return moved;
    }
    public void transferConversation(Long userId, Long id, Long toUserId) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        ChannelWaAccountDO a = accountMapper.selectById(c.getAccountId());
        cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO to = toUserId == null ? null : adminUserApi.getUser(toUserId);
        if (to == null || !cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.isEnable(to.getStatus())) {
            throw exception(AI_LLM_FAIL, "请选择要转交的同事");
        }
        Long owner = Objects.equals(toUserId, a.getUserId()) ? null : toUserId;
        conversationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                .eq(ChannelWaConversationDO::getId, id).set(ChannelWaConversationDO::getOwnerUserId, owner));
        log.info("[transferConversation][会话 {} 由用户 {} 转交给 {}]", id, userId, toUserId);
        logActivity(id, userId, userName(userId) + " 把会话转交给 " + StrUtil.blankToDefault(to.getNickname(), "同事"));
    }

    // ==================== 收件箱：状态、优先级、内部备注、动态 ====================

    private static final Map<String, String> STATUS_LABEL = Map.of(
            ChannelWaConversationDO.STATUS_OPEN, "进行中", ChannelWaConversationDO.STATUS_PENDING, "待处理",
            ChannelWaConversationDO.STATUS_RESOLVED, "已解决");
    private static final String[] PRIORITY_LABEL = {"无", "低", "中", "高", "紧急"};

    /** 改会话状态：进行中 / 待处理 / 已解决，记一条动态 */
    public void updateConversationStatus(Long userId, Long id, String status) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        if (!STATUS_LABEL.containsKey(status)) {
            throw exception(AI_LLM_FAIL, "会话状态不对");
        }
        String old = StrUtil.blankToDefault(c.getStatus(), ChannelWaConversationDO.STATUS_OPEN);
        if (old.equals(status)) {
            return;
        }
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setStatus(status));
        String verb = ChannelWaConversationDO.STATUS_RESOLVED.equals(status) ? "把会话标记为已解决"
                : ChannelWaConversationDO.STATUS_PENDING.equals(status) ? "把会话标记为待处理" : "重新打开了会话";
        logActivity(id, userId, userName(userId) + " " + verb);
    }

    /** 改优先级：0 无、1 低、2 中、3 高、4 紧急 */
    public void updateConversationPriority(Long userId, Long id, Integer priority) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        int p = priority == null ? 0 : priority;
        if (p < 0 || p >= PRIORITY_LABEL.length) {
            throw exception(AI_LLM_FAIL, "优先级不对");
        }
        if (Objects.equals(c.getPriority() == null ? 0 : c.getPriority(), p)) {
            return;
        }
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setPriority(p));
        logActivity(id, userId, userName(userId) + (p == 0 ? " 取消了优先级" : " 把优先级设为「" + PRIORITY_LABEL[p] + "」"));
    }

    /** 内部备注：只给团队看，不发给客户 */
    public ChannelWaConversationEventRespVO addConversationNote(Long userId, Long id, String content) {
        validateConversationReadable(userId, id); // 公开给团队的会话，同事也可以写内部备注帮忙
        String text = cleanPlainText(StrUtil.trim(content));
        if (StrUtil.isBlank(text)) {
            throw exception(AI_LLM_FAIL, "请填写备注内容");
        }
        ChannelWaConversationEventDO e = ChannelWaConversationEventDO.builder().conversationId(id)
                .kind(ChannelWaConversationEventDO.KIND_NOTE).content(StrUtil.maxLength(text, 1990)).userId(userId).build();
        conversationEventMapper.insert(e);
        channelRealtimeService.conversationChanged(id, null, "note");
        return toEventVOs(List.of(conversationEventMapper.selectById(e.getId()))).get(0);
    }

    /** 会话的内部备注和动态（按时间正序），前端按时间穿插到聊天记录里 */
    public List<ChannelWaConversationEventRespVO> getConversationEvents(Long userId, Long id) {
        validateConversationReadable(userId, id);
        return toEventVOs(conversationEventMapper.selectRecent(id, 200));
    }

    /** 删除自己写的内部备注 */
    public void deleteConversationNote(Long userId, Long eventId) {
        ChannelWaConversationEventDO e = conversationEventMapper.selectById(eventId);
        if (e == null || !ChannelWaConversationEventDO.KIND_NOTE.equals(e.getKind())) {
            throw exception(WA_CONVERSATION_NOT_EXISTS);
        }
        validateConversation(userId, e.getConversationId());
        if (!Objects.equals(e.getUserId(), userId)) {
            throw exception(AI_LLM_FAIL, "只能删除自己写的备注");
        }
        conversationEventMapper.deleteById(eventId);
    }

    /** 记一条会话动态；userId 为空表示系统 */
    public void logActivity(Long conversationId, Long userId, String content) {
        try {
            conversationEventMapper.insert(ChannelWaConversationEventDO.builder().conversationId(conversationId)
                    .kind(ChannelWaConversationEventDO.KIND_ACTIVITY).content(StrUtil.maxLength(content, 1990)).userId(userId).build());
        } catch (Exception e) {
            log.warn("[logActivity][会话 {} 记录动态失败] {}", conversationId, e.getMessage());
        }
    }

    /** 客户再来消息：已解决 / 待处理的会话自动回到进行中 */
    @org.springframework.context.event.EventListener
    public void reopenOnInbound(ChannelInboundEvent e) {
        if ("mail".equals(e.channel()) || e.refId() == null) {
            return;
        }
        try {
            ChannelWaConversationDO c = conversationMapper.selectById(e.refId());
            if (c == null || StrUtil.isBlank(c.getStatus()) || ChannelWaConversationDO.STATUS_OPEN.equals(c.getStatus())) {
                return;
            }
            conversationMapper.updateById(new ChannelWaConversationDO().setId(c.getId()).setStatus(ChannelWaConversationDO.STATUS_OPEN));
            logActivity(c.getId(), null, "客户发来新消息，会话回到进行中");
        } catch (Exception ex) {
            log.warn("[reopenOnInbound][会话 {} 重新打开失败] {}", e.refId(), ex.getMessage());
        }
    }

    /** 收件箱数量：我的会话各状态、团队进行中、每个号码的未读（只算未归档的） */
    public ChannelWaInboxCountsRespVO getInboxCounts(Long userId) {
        boolean allScope = channelDashboardService.resolveScope(userId, null).isAll();
        List<Long> mine = (allScope ? accountMapper.selectList() : accountMapper.selectListByUserId(userId))
                .stream().filter(x -> !isLegacyAccount(x))
                .map(ChannelWaAccountDO::getId).toList();
        Collection<Long> accountIds = mine.isEmpty() ? List.of(-1L) : mine;
        // 内部会话（同事之间互发消息）不展示，也不能计入未读/各状态数量（CRM-03）
        Set<String> ownNumbers = ownNumberDigits();
        ChannelWaInboxCountsRespVO r = new ChannelWaInboxCountsRespVO();
        for (String st : List.of(ChannelWaConversationDO.STATUS_OPEN, ChannelWaConversationDO.STATUS_PENDING, ChannelWaConversationDO.STATUS_RESOLVED)) {
            ChannelWaConversationPageReqVO req = new ChannelWaConversationPageReqVO();
            req.setStatus(st);
            LambdaQueryWrapperX<ChannelWaConversationDO> baseQuery = allScope
                    ? new LambdaQueryWrapperX<ChannelWaConversationDO>()
                            .in(ChannelWaConversationDO::getAccountId, accountIds)
                    : conversationMapper.mineQuery(accountIds, userId, false);
            long n = conversationMapper.selectCount(conversationMapper.applyFilters(baseQuery, req))
                    - countInternalConversations(accountIds, userId, req, ownNumbers);
            if (n < 0) n = 0;
            switch (st) {
                case ChannelWaConversationDO.STATUS_OPEN -> r.setOpen(n);
                case ChannelWaConversationDO.STATUS_PENDING -> r.setPending(n);
                default -> r.setResolved(n);
            }
        }
        // 团队进行中：主管 / 管理员是范围内同事的会话 + 公开给团队的会话；成员只有公开给团队的会话
        Set<Long> team = teamUsers(userId);
        List<Long> teamAccounts = team == null ? List.of() : accountMapper.selectList().stream()
                .filter(a -> a.getUserId() != null && team.contains(a.getUserId())).map(ChannelWaAccountDO::getId).toList();
        ChannelWaConversationPageReqVO teamReq = new ChannelWaConversationPageReqVO();
        teamReq.setStatus(ChannelWaConversationDO.STATUS_OPEN);
        r.setTeamOpen(conversationMapper.selectCount(conversationMapper.applyFilters(conversationMapper.teamQuery(userId, nonEmpty(team),
                nonEmpty(teamAccounts), accountIds), teamReq)));
        ChannelWaConversationPageReqVO unread = new ChannelWaConversationPageReqVO();
        unread.setUnreadOnly(true);
        Map<Long, Integer> byAccount = new HashMap<>();
        LambdaQueryWrapperX<ChannelWaConversationDO> unreadBase = allScope
                ? new LambdaQueryWrapperX<ChannelWaConversationDO>()
                        .in(ChannelWaConversationDO::getAccountId, accountIds)
                : conversationMapper.mineQuery(accountIds, userId, false);
        conversationMapper.selectList(conversationMapper.applyFilters(unreadBase, unread))
                .forEach(c -> byAccount.merge(c.getAccountId(), c.getUnreadCount() == null ? 0 : c.getUnreadCount(), Integer::sum));
        if (!ownNumbers.isEmpty()) {
            LambdaQueryWrapperX<ChannelWaConversationDO> internalQ = conversationMapper.mineQuery(accountIds, userId, false);
            conversationMapper.applyFilters(internalQ, unread);
            internalQ.eq(ChannelWaConversationDO::getPlatform, ChannelWaAccountDO.PLATFORM_WHATSAPP)
                    .in(ChannelWaConversationDO::getWaId, ownNumbers);
            conversationMapper.selectList(internalQ).forEach(c -> byAccount.merge(c.getAccountId(),
                    -1 * (c.getUnreadCount() == null ? 0 : c.getUnreadCount()), Integer::sum));
        }
        r.setUnreadByAccount(byAccount);
        return r;
    }

    /** 统计某个筛选条件下的内部会话数量（用于从角标里扣掉，CRM-03） */
    private long countInternalConversations(Collection<Long> accountIds, Long userId,
                                            ChannelWaConversationPageReqVO req, Set<String> ownNumbers) {
        if (ownNumbers.isEmpty()) {
            return 0;
        }
        LambdaQueryWrapperX<ChannelWaConversationDO> q = conversationMapper.mineQuery(accountIds, userId, false);
        conversationMapper.applyFilters(q, req);
        q.eq(ChannelWaConversationDO::getPlatform, ChannelWaAccountDO.PLATFORM_WHATSAPP)
                .in(ChannelWaConversationDO::getWaId, ownNumbers);
        return conversationMapper.selectCount(q);
    }

    private String userName(Long userId) {
        if (userId == null) {
            return "系统";
        }
        cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO u = adminUserApi.getUser(userId);
        return u == null || StrUtil.isBlank(u.getNickname()) ? "同事" : u.getNickname();
    }

    private List<ChannelWaConversationEventRespVO> toEventVOs(List<ChannelWaConversationEventDO> list) {
        Map<Long, String> names = new HashMap<>();
        return list.stream().map(e -> {
            ChannelWaConversationEventRespVO vo = BeanUtils.toBean(e, ChannelWaConversationEventRespVO.class);
            vo.setContent(cleanPlainText(vo.getContent()));
            if (e.getUserId() != null) {
                vo.setUserName(names.computeIfAbsent(e.getUserId(), this::userName));
            }
            return vo;
        }).toList();
    }

    /** 会话消息（按时间正序），并清零未读 */
    public List<ChannelWaMessageRespVO> getMessages(Long userId, Long conversationId, Long beforeId, Integer limit) {
        ChannelWaConversationDO conv = validateConversationReadable(userId, conversationId);
        // 只有能处理的人查看时才清零未读；同事查看公开会话不影响负责人的未读提醒
        if (conv.getUnreadCount() != null && conv.getUnreadCount() > 0 && beforeId == null && canHandle(userId, conv)) {
            conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId()).setUnreadCount(0));
        }
        int n = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
        return BeanUtils.toBean(messageMapper.selectRecent(conv.getId(), beforeId, n), ChannelWaMessageRespVO.class);
    }

    public ChannelWaConversationRespVO getConversation(Long userId, Long id) {
        ChannelWaConversationDO c = validateConversationReadable(userId, id);
        ChannelWaConversationRespVO vo = toConversationVOs(List.of(c)).get(0);
        vo.setCanHandle(canHandle(userId, c));
        // 拉黑（发送策略黑名单）要在会话里可见：AI 不会自动回复，手动外发也会被拦截
        vo.setSuppressed(ChannelWaAccountDO.PLATFORM_WHATSAPP.equals(StrUtil.blankToDefault(c.getPlatform(),
                ChannelWaAccountDO.PLATFORM_WHATSAPP))
                && channelSendPolicyService.isWhatsAppSuppressed(c.getWaId()));
        return vo;
    }

    /**
     * 能看和操作会话的人：处理人（转交给了别人就是负责人，否则是号码所属的业务员），
     * 以及数据权限范围包含处理人的主管（在「团队会话」里查看、必要时接手回复）。
     */
    private ChannelWaConversationDO validateConversation(Long userId, Long id) {
        ChannelWaConversationDO c = id == null ? null : conversationMapper.selectById(id);
        if (c == null || !canHandle(userId, c)) {
            throw exception(WA_CONVERSATION_NOT_EXISTS);
        }
        return c;
    }

    /**
     * 能查看会话的人：能处理的人（见 {@link #validateConversation}），以及会话已「公开给团队」时本公司的全部成员。
     * 公开的会话其他成员只能看消息、写内部备注，不能回复客户或改状态、转交。
     */
    private ChannelWaConversationDO validateConversationReadable(Long userId, Long id) {
        ChannelWaConversationDO c = id == null ? null : conversationMapper.selectById(id);
        if (c == null || !(Boolean.TRUE.equals(c.getTeamPublic()) || canHandle(userId, c))) {
            throw exception(WA_CONVERSATION_NOT_EXISTS);
        }
        return c;
    }

    /** 处理人本人，或数据权限范围包含处理人的主管 / 管理员 */
    private boolean canHandle(Long userId, ChannelWaConversationDO c) {
        Long handler = c.getOwnerUserId();
        if (handler == null) {
            ChannelWaAccountDO a = accountMapper.selectById(c.getAccountId());
            handler = a == null ? null : a.getUserId();
        }
        if (Objects.equals(handler, userId)) {
            return true;
        }
        Set<Long> team = handler == null ? Set.of() : teamUsers(userId);
        return team == null || team.contains(handler);
    }

    /** 公开给团队：开启后本公司全部成员都能在「团队」里看到这个会话；只有负责人或管理员（主管）能开关 */
    public void setTeamPublic(Long userId, Long id, boolean enabled) {
        ChannelWaConversationDO c = validateConversation(userId, id);
        if (Boolean.TRUE.equals(c.getTeamPublic()) == enabled) {
            return;
        }
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setTeamPublic(enabled));
        logActivity(id, userId, userName(userId) + (enabled ? " 把会话公开给团队" : " 取消了公开，团队成员不再能看到"));
        channelRealtimeService.conversationChanged(id, null, "team-public");
    }

    private List<ChannelWaConversationRespVO> toConversationVOs(List<ChannelWaConversationDO> list) {
        Set<Long> clueIds = list.stream().map(ChannelWaConversationDO::getClueId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, CrmClueDO> clues = clueIds.isEmpty() ? Map.of()
                : crmClueMapper.selectByIds(clueIds).stream().collect(Collectors.toMap(CrmClueDO::getId, Function.identity(), (a, b) -> a));
        Set<Long> ids = new HashSet<>();
        for (ChannelWaConversationDO c : list) {
            if (c.getCustomerId() != null) {
                ids.add(c.getCustomerId());
            } else if (c.getClueId() != null) {
                CrmClueDO cl = clues.get(c.getClueId());
                if (cl != null && cl.getCustomerId() != null) {
                    ids.add(cl.getCustomerId());
                }
            }
        }
        Map<Long, CrmCustomerDO> customers = CollUtil.isEmpty(ids) ? Map.of()
                : customerMapper.selectByIds(ids).stream().collect(Collectors.toMap(CrmCustomerDO::getId, Function.identity()));
        Set<Long> accIds = list.stream().map(ChannelWaConversationDO::getAccountId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, ChannelWaAccountDO> accounts = accIds.isEmpty() ? Map.of()
                : accountMapper.selectByIds(accIds).stream().collect(Collectors.toMap(ChannelWaAccountDO::getId, Function.identity()));
        // 处理人昵称一次批量查（原来每个不同处理人都调一次 getUser，列表大时是 N+1）
        Set<Long> handlerIds = new HashSet<>();
        for (ChannelWaConversationDO c : list) {
            Long h = c.handlerUserId(accounts.get(c.getAccountId()));
            if (h != null) {
                handlerIds.add(h);
            }
        }
        Map<Long, String> handlerNames = handlerIds.isEmpty() ? Map.of()
                : adminUserApi.getUserMap(handlerIds).entrySet().stream()
                        .filter(e -> e.getValue() != null)
                        .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getNickname()));
        return list.stream().map(c -> {
            ChannelWaConversationRespVO vo = BeanUtils.toBean(c, ChannelWaConversationRespVO.class);
            vo.setRemarkName(cleanPlainText(vo.getRemarkName()));
            vo.setProfileName(cleanPlainText(vo.getProfileName()));
            vo.setPlatform(StrUtil.blankToDefault(c.getPlatform(), ChannelWaAccountDO.PLATFORM_WHATSAPP));
            CrmClueDO cl = c.getClueId() == null ? null : clues.get(c.getClueId());
            Long resolvedCustomerId = c.getCustomerId();
            if (resolvedCustomerId == null && cl != null && cl.getCustomerId() != null) {
                // 只用于本次返回展示：列表接口不做写库（原实现每行 update，列表越大约慢）
                resolvedCustomerId = cl.getCustomerId();
                vo.setCustomerId(resolvedCustomerId);
            }
            CrmCustomerDO cu = resolvedCustomerId == null ? null : customers.get(resolvedCustomerId);
            // 客户/线索已被删除时，不要把一个失效的 id 返回给前端，否则会话页会点开一个不存在的客户
            if (resolvedCustomerId != null && cu == null) {
                resolvedCustomerId = null;
                vo.setCustomerId(null);
            }
            if (c.getClueId() != null && cl == null) {
                vo.setClueId(null);
            }
            vo.setCustomerName(cu == null ? null : cu.getName());
            vo.setCustomerLevel(cu == null ? null : cu.getLevel());
            vo.setClueName(cl == null ? null : cl.getName());
            String cc = cu != null && StrUtil.isNotBlank(cu.getCountryCode()) ? cu.getCountryCode()
                    : cl != null && StrUtil.isNotBlank(cl.getCountryCode()) ? cl.getCountryCode()
                    : c.isWhatsApp() && !c.isHiddenNumber() && !ChannelWaConversationDO.isGroup(c.getWaId())
                    ? cn.iocoder.yudao.module.channel.service.lead.LeadInference.countryFromPhone(c.getWaId())
                    : null;
            if (StrUtil.isBlank(cc) && StrUtil.isNotBlank(c.getLastMessagePreview())) {
                cc = cn.iocoder.yudao.module.channel.service.lead.ChannelPlatformLeadService
                        .parseLabels(c.getLastMessagePreview(), null).countryCode();
            }
            vo.setCountryCode(cc);
            Long handler = c.handlerUserId(accounts.get(c.getAccountId()));
            vo.setHandlerUserId(handler);
            if (handler != null) {
                vo.setHandlerName(handlerNames.get(handler));
            }
            vo.setGroup(ChannelWaConversationDO.isGroup(c.getWaId()));
            vo.setAiEnabled(c.isWhatsApp() ? c.allowsAiReply() : Boolean.TRUE.equals(c.getAiEnabled()));
            vo.setWindowOpen(windowOpen(c));
            vo.setWindowExpireTime(c.getLastInboundTime() == null || c.isWeb() ? null : c.getLastInboundTime().plusHours(WINDOW_HOURS));
            return vo;
        }).toList();
    }

    // ==================== 供 AI 使用 ====================

    public void updateIntentInternal(Long id, String intent) {
        conversationMapper.updateById(new ChannelWaConversationDO().setId(id).setIntent(intent));
    }

    /**
     * 对方号码是不是本公司已接入的某个 WhatsApp 账号。
     * 同事之间互发消息时，入口一样会进来信事件；这种内部对话不能当买家进「待甄别」/ 建客户。
     */
    public boolean isOwnAccountNumber(String waId) {
        String target = normalizeDigits(waId);
        if (target.length() < 8) {
            return false;
        }
        for (ChannelWaAccountDO a : accountMapper.selectList()) {
            String p = normalizeDigits(a.getDisplayPhone());
            if (p.length() < 8) {
                continue;
            }
            if (p.equals(target)) {
                return true;
            }
            // 有的号码带国家码、有的不带：后 10 位相同也视为同一个号码
            if (p.length() >= 10 && target.length() >= 10
                    && p.substring(p.length() - 10).equals(target.substring(target.length() - 10))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeDigits(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public ChannelWaConversationDO getConversationInternal(Long id) {
        return conversationMapper.selectById(id);
    }

    public ChannelWaAccountDO getAccountInternal(Long id) {
        return accountMapper.selectById(id);
    }

    public List<ChannelWaMessageDO> getRecentMessagesInternal(Long conversationId, int limit) {
        return messageMapper.selectRecent(conversationId, null, limit);
    }

    public boolean isWindowOpen(ChannelWaConversationDO c) {
        return windowOpen(c);
    }

    // ==================== 工具 ====================

    private boolean windowOpen(ChannelWaConversationDO c) {
        if (c.isWeb() || cn.iocoder.yudao.module.channel.service.social.ChannelSocialService.isSocial(c.getPlatform())
                || isEvolutionAccount(c.getAccountId())) {
            return true; // 官网 IM、视频评论、扫码接入的 WhatsApp 没有客服窗口限制
        }
        return c.getLastInboundTime() != null
                && c.getLastInboundTime().plusHours(WINDOW_HOURS).isAfter(LocalDateTime.now());
    }

    /**
     * 按 WhatsApp 号码匹配 CRM 客户：比较去掉空格、横线、括号等符号后的纯数字。
     * 业务员录入的号码常带分隔符，所以数据库里只按最后 4 位粗筛，再在内存里精确比对。
     */
    private Long findCustomerId(String waId) {
        if (StrUtil.length(waId) < 8 || ChannelWaConversationDO.isGroup(waId)) { // 群聊不对应某一个客户
            return null;
        }
        String number = digits(waId);
        // 先走 065 加的纯数字生成列索引精确匹配（绝大多数号码直接命中，不再全表 LIKE '%尾号'）
        if (StrUtil.isNotBlank(number)) {
            List<CrmCustomerDO> exact = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                    .and(w -> w.apply("wa_digits = {0}", number).or().apply("mobile_digits = {0}", number))
                    .orderByDesc(CrmCustomerDO::getId).last("LIMIT 5"));
            for (CrmCustomerDO c : exact) {
                if (number.equals(digits(c.getWhatsapp())) || number.equals(digits(c.getMobile()))) {
                    return c.getId();
                }
            }
        }
        String tail = waId.substring(waId.length() - 4);
        List<CrmCustomerDO> list = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .and(w -> w.likeLeft(CrmCustomerDO::getWhatsapp, tail).or().likeLeft(CrmCustomerDO::getMobile, tail))
                .orderByDesc(CrmCustomerDO::getId).last("LIMIT 200"));
        return list.stream()
                .filter(c -> waId.equals(digits(c.getWhatsapp())) || waId.equals(digits(c.getMobile())))
                .map(CrmCustomerDO::getId).findFirst().orElse(null);
    }

    static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    /** 会话的客户编号：号码只保留数字；隐藏了手机号的联系人保留「隐藏编号@lid」 */
    public static String waKey(String s) {
        if (s != null && s.endsWith("@g.us")) {
            return s.trim().toLowerCase(); // 群聊：「群编号@g.us」
        }
        return s != null && s.endsWith("@lid") ? digits(s) + "@lid" : digits(s);
    }

    /**
     * 隐藏号码的联系人后来带上了真实号码：把按「隐藏编号@lid」建的会话换成号码；
     * 号码会话已经有了（例如对方先用号码发过消息），就把消息并过去，删除隐藏编号的会话。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void mergeLidConversation(ChannelWaAccountDO a, String lidKey, String phone) {
        ChannelWaConversationDO lid = conversationMapper.selectByAccountIdAndWaId(a.getId(), lidKey);
        if (lid == null || StrUtil.isBlank(phone) || phone.endsWith("@lid")) {
            return;
        }
        ChannelWaConversationDO target = conversationMapper.selectByAccountIdAndWaId(a.getId(), phone);
        if (target == null) {
            ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(lid.getId()).setWaId(phone);
            if (lid.getCustomerId() == null) {
                upd.setCustomerId(findCustomerId(phone));
            }
            conversationMapper.updateById(upd);
            return;
        }
        messageMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaMessageDO>()
                .set(ChannelWaMessageDO::getConversationId, target.getId()).eq(ChannelWaMessageDO::getConversationId, lid.getId()));
        conversationEventMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationEventDO>()
                        .eq(ChannelWaConversationEventDO::getConversationId, lid.getId())
                        .set(ChannelWaConversationEventDO::getConversationId, target.getId()));
        ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(target.getId())
                .setLastMessageTime(max(target.getLastMessageTime(), lid.getLastMessageTime()))
                .setLastInboundTime(max(target.getLastInboundTime(), lid.getLastInboundTime()))
                .setUnreadCount((target.getUnreadCount() == null ? 0 : target.getUnreadCount())
                        + (lid.getUnreadCount() == null ? 0 : lid.getUnreadCount()));
        if (lid.getLastMessageTime() != null && (target.getLastMessageTime() == null || lid.getLastMessageTime().isAfter(target.getLastMessageTime()))) {
            upd.setLastMessagePreview(lid.getLastMessagePreview());
        }
        if (StrUtil.isBlank(target.getProfileName()) && StrUtil.isNotBlank(lid.getProfileName())) {
            upd.setProfileName(lid.getProfileName());
        }
        if (StrUtil.isBlank(target.getRemarkName()) && StrUtil.isNotBlank(lid.getRemarkName())) {
            upd.setRemarkName(lid.getRemarkName());
        }
        if (target.getCustomerId() == null && lid.getCustomerId() != null) {
            upd.setCustomerId(lid.getCustomerId());
        }
        if (target.getClueId() == null && lid.getClueId() != null) {
            upd.setClueId(lid.getClueId());
        }
        if (Boolean.TRUE.equals(lid.getStarred())) {
            upd.setStarred(true);
        }
        if (Boolean.TRUE.equals(lid.getTeamPublic())) {
            upd.setTeamPublic(true);
        }
        if (StrUtil.isBlank(target.getAvatarUrl()) && StrUtil.isNotBlank(lid.getAvatarUrl())) {
            upd.setAvatarUrl(lid.getAvatarUrl()).setAvatarKey(lid.getAvatarKey()).setAvatarTime(lid.getAvatarTime());
        }
        // 隐藏号码会话已由人工接手时，合并后也继续暂停 AI。
        if (Boolean.FALSE.equals(lid.getPrivateAiEnabled())) {
            upd.setPrivateAiEnabled(false);
        }
        conversationMapper.updateById(upd);
        conversationMapper.deleteById(lid.getId());
    }

    private static LocalDateTime epoch(long seconds) {
        return seconds <= 0 ? LocalDateTime.now() : LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds), ZoneId.systemDefault());
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a == null || (b != null && b.isAfter(a)) ? b : a;
    }

    private static String serializeContacts(JsonNode contactsNode) {
        com.fasterxml.jackson.databind.node.ArrayNode out = JSON.createArrayNode();
        if (contactsNode != null && contactsNode.isArray()) {
            for (JsonNode c : contactsNode) {
                ObjectNode item = out.addObject();
                String name = StrUtil.blankToDefault(
                        c.path("name").path("formatted_name").asText(null),
                        StrUtil.blankToDefault(c.path("name").path("first_name").asText(null), "联系人"));
                item.put("name", name);
                String org = c.path("org").path("company").asText("");
                if (StrUtil.isNotBlank(org)) {
                    item.put("org", org);
                }
                com.fasterxml.jackson.databind.node.ArrayNode phones = item.putArray("phones");
                JsonNode pArr = c.path("phones");
                if (pArr.isArray()) {
                    for (JsonNode p : pArr) {
                        String phone = StrUtil.trimToEmpty(p.path("phone").asText(""));
                        String waId = StrUtil.trimToEmpty(p.path("wa_id").asText(""));
                        if (StrUtil.isNotBlank(phone) || StrUtil.isNotBlank(waId)) {
                            ObjectNode po = phones.addObject();
                            po.put("phone", StrUtil.blankToDefault(phone, "+" + waId));
                            if (StrUtil.isNotBlank(waId)) {
                                po.put("waId", waId);
                            }
                        }
                    }
                }
                JsonNode eArr = c.path("emails");
                if (eArr.isArray() && !eArr.isEmpty()) {
                    String email = eArr.get(0).path("email").asText("");
                    if (StrUtil.isNotBlank(email)) {
                        item.put("email", email);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String preview(ChannelWaMessageDO m) {
        if ("contacts".equals(m.getType()) && StrUtil.isNotBlank(m.getTextBody())) {
            try {
                JsonNode arr = JSON.readTree(m.getTextBody());
                if (arr.isArray() && !arr.isEmpty()) {
                    String first = arr.get(0).path("name").asText("联系人");
                    return arr.size() > 1 ? "[名片] " + first + " 等 " + arr.size() + " 人" : "[名片] " + first;
                }
            } catch (Exception ignored) {
                // fall through
            }
            return "[名片]";
        }
        String t = StrUtil.isNotBlank(m.getTextBody()) ? m.getTextBody() : typeLabel(m.getType());
        return StrUtil.maxLength(t.replaceAll("\\s+", " "), 120);
    }

    /** 消息类型的中文占位（AUD-04：会话列表不要出现 [sticker] 这种原始类型名） */
    private static String typeLabel(String type) {
        return switch (StrUtil.nullToEmpty(type)) {
            case "image" -> "[图片]";
            case "video" -> "[视频]";
            case "audio" -> "[语音]";
            case "sticker" -> "[表情]";
            case "document" -> "[文件]";
            case "location" -> "[位置]";
            case "contacts" -> "[名片]";
            default -> "[" + StrUtil.nullToEmpty(type) + "]";
        };
    }

}
