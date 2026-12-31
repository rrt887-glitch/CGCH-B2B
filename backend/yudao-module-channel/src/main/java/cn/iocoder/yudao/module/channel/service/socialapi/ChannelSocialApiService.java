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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /** 授权回调「绑定进行中」标记：防止回调处理期间（账号还没落库）空品牌清理误删正在绑定的品牌 */
    private static final String BINDING_KEY = "cgch:socialapi:binding:";
    /** 空品牌清理宽限期（分钟）：授权链接 state 有效期 30 分钟，超过该时长仍 0 账号的品牌视为已放弃 */
    private static final long EMPTY_BRAND_GRACE_MINUTES = 40;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final java.net.http.HttpClient MEDIA_HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
            .build();
    /** 媒体转存线程池：SocialAPI 要求 webhook 10 秒内返回 2xx（超时会重试），媒体下载不能卡在回调事务里 */
    private static final java.util.concurrent.ExecutorService MEDIA_POOL = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "socialapi-media");
        t.setDaemon(true);
        return t;
    });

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
    @Resource
    private cn.iocoder.yudao.module.channel.service.file.ChannelFileHelper fileHelper;
    @Resource
    private cn.iocoder.yudao.module.channel.service.realtime.ChannelRealtimeService channelRealtimeService;

    /** 独立守护线程池：收到 Facebook/IG 客户来信后延迟几秒异步补拉官方自动回复，绝不阻塞实时收信与推送 */
    private final java.util.concurrent.ScheduledExecutorService echoSyncExecutor =
            java.util.concurrent.Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "socialapi-echo-sync");
                t.setDaemon(true);
                return t;
            });
    /** 按会话防抖：同一会话 10 秒内连续来多条消息只补拉一次 */
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> lastEchoScheduleMs =
            new java.util.concurrent.ConcurrentHashMap<>();

    @jakarta.annotation.PreDestroy
    public void shutdownEchoSync() {
        echoSyncExecutor.shutdown();
    }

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

    // ==================== 空品牌回收（套餐按 Brand 数量计名额，0 账号的空品牌不应一直占名额） ====================

    /** 正在走授权/绑定的租户（Redis 里还有未过期的 state 或绑定标记），清理空品牌时必须跳过 */
    private Set<Long> activeOAuthTenants() {
        try {
            Set<Long> tenants = new HashSet<>();
            Set<String> stateKeys = stringRedisTemplate.keys(STATE_KEY + "*");
            if (stateKeys != null) {
                for (String key : stateKeys) {
                    String value = stringRedisTemplate.opsForValue().get(key);
                    if (StrUtil.isBlank(value)) {
                        continue;
                    }
                    String[] parts = value.split(":");
                    if (parts.length > 0 && StrUtil.isNotBlank(parts[0])) {
                        try {
                            tenants.add(Long.valueOf(parts[0].trim()));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            Set<String> bindingKeys = stringRedisTemplate.keys(BINDING_KEY + "*");
            if (bindingKeys != null) {
                for (String key : bindingKeys) {
                    try {
                        tenants.add(Long.valueOf(key.substring(BINDING_KEY.length())));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            return tenants;
        } catch (Exception e) {
            log.warn("[activeOAuthTenants][读取进行中的授权失败，本轮跳过空品牌清理：{}]", e.getMessage());
            return null;
        }
    }

    /** 远端品牌是否没有任何绑定账号（优先用列表里的 accounts_count，缺失时再查一次账号列表） */
    private boolean isEmptyRemoteBrand(String brandId, JsonNode brandNode) {
        JsonNode count = brandNode.path("accounts_count");
        if (count.isNumber()) {
            return count.asInt() <= 0;
        }
        try {
            JsonNode accs = SocialApiClient.listAccounts(props, brandId);
            JsonNode arr = accs.isArray() ? accs : accs.path("data");
            return !arr.isArray() || arr.size() == 0;
        } catch (Exception e) {
            log.warn("[isEmptyRemoteBrand][品牌 {} 查询账号失败，按非空保留：{}]", brandId, e.getMessage());
            return false;
        }
    }

    /** 品牌是否还在宽限期内（刚点「连接」建的品牌要留出完成授权的时间） */
    private boolean isRecentBrand(JsonNode brandNode) {
        String createdAt = StrUtil.trim(brandNode.path("created_at").asText(""));
        if (StrUtil.isBlank(createdAt)) {
            return true; // 没有创建时间时保守跳过，避免误删
        }
        try {
            return Instant.parse(createdAt).isAfter(Instant.now().minusSeconds(EMPTY_BRAND_GRACE_MINUTES * 60));
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 清理没有绑定任何账号的空品牌，释放 SocialAPI 套餐的品牌名额（套餐按品牌数量计，不按账号数量）。
     * 触发时机：启动后、每小时定时、解绑最后一个 SocialAPI 账号后。
     * 保护规则：仍在授权/绑定流程中的租户、刚创建未过宽限期的品牌、本地或远端还有账号的品牌都不删。
     * @return 本轮删除的空品牌数量
     */
    public int cleanupEmptyBrands() {
        if (!props.ready()) {
            return 0;
        }
        Set<Long> activeTenants = activeOAuthTenants();
        if (activeTenants == null) {
            return 0; // Redis 异常时保守跳过，避免误删正在授权的品牌
        }
        JsonNode data;
        try {
            data = SocialApiClient.listBrands(props).path("data");
        } catch (Exception e) {
            log.warn("[cleanupEmptyBrands][拉取 SocialAPI 品牌失败：{}]", e.getMessage());
            return 0;
        }
        if (!data.isArray()) {
            return 0;
        }
        List<ChannelSocialApiBrandDO> localBrands = TenantUtils.executeIgnore(() -> brandMapper.selectList());
        Map<String, ChannelSocialApiBrandDO> localByBrandId = new HashMap<>();
        if (localBrands != null) {
            for (ChannelSocialApiBrandDO local : localBrands) {
                if (local != null && StrUtil.isNotBlank(local.getBrandId())) {
                    localByBrandId.put(local.getBrandId(), local);
                }
            }
        }
        List<ChannelWaAccountDO> localAccounts = TenantUtils.executeIgnore(() -> accountMapper.selectList());
        Set<Long> tenantsWithLocalAccounts = new HashSet<>();
        if (localAccounts != null) {
            for (ChannelWaAccountDO a : localAccounts) {
                if (a != null && a.isSocialApi() && a.getTenantId() != null) {
                    tenantsWithLocalAccounts.add(a.getTenantId());
                }
            }
        }
        Set<String> remoteIds = new HashSet<>();
        int deleted = 0;
        for (JsonNode b : data) {
            String brandId = StrUtil.trim(b.path("id").asText(""));
            if (StrUtil.isBlank(brandId)) {
                continue;
            }
            remoteIds.add(brandId);
            ChannelSocialApiBrandDO local = localByBrandId.get(brandId);
            Long tenantId = local == null ? null : local.getTenantId();
            if (tenantId != null && (activeTenants.contains(tenantId) || tenantsWithLocalAccounts.contains(tenantId))) {
                continue; // 正在授权/绑定，或本地还有绑定账号
            }
            if (!isEmptyRemoteBrand(brandId, b) || isRecentBrand(b)) {
                continue;
            }
            try {
                SocialApiClient.deleteBrand(props, brandId);
                if (local != null) {
                    TenantUtils.executeIgnore(() -> brandMapper.clearBrandMapping(local.getTenantId()));
                }
                deleted++;
                log.info("[cleanupEmptyBrands][删除空品牌 {}（{}，{}），释放 SocialAPI 品牌名额]",
                        brandId, b.path("name").asText(""), tenantId == null ? "未映射本地租户" : "租户 " + tenantId);
            } catch (Exception e) {
                log.warn("[cleanupEmptyBrands][删除空品牌 {} 失败：{}]", brandId, e.getMessage());
            }
        }
        // 远端已不存在但本地仍保留映射的，顺手清掉本地映射（下次连接会自动重建）
        if (localBrands != null) {
            for (ChannelSocialApiBrandDO local : localBrands) {
                if (local == null || StrUtil.isBlank(local.getBrandId()) || remoteIds.contains(local.getBrandId())) {
                    continue;
                }
                try {
                    TenantUtils.executeIgnore(() -> brandMapper.clearBrandMapping(local.getTenantId()));
                    log.info("[cleanupEmptyBrands][清理失效的本地品牌映射 tenant={} brand={}]",
                            local.getTenantId(), local.getBrandId());
                } catch (Exception e) {
                    log.warn("[cleanupEmptyBrands][清理本地品牌映射 tenant={} 失败：{}]", local.getTenantId(), e.getMessage());
                }
            }
        }
        if (deleted > 0) {
            log.info("[cleanupEmptyBrands][本轮共删除 {} 个空品牌，释放品牌名额]", deleted);
        }
        return deleted;
    }

    /** 解绑/删除一个 SocialAPI 账号后调用：若当前租户已没有任何绑定账号，立即删除空品牌，不再占用套餐名额 */
    public boolean cleanupEmptyBrandForCurrentTenant() {
        if (!props.ready()) {
            return false;
        }
        try {
            ChannelSocialApiBrandDO brand = brandMapper.selectCurrent();
            if (brand == null || StrUtil.isBlank(brand.getBrandId())) {
                return false;
            }
            Long tenantId = TenantContextHolder.getTenantId();
            Set<Long> active = activeOAuthTenants();
            if (active == null || (tenantId != null && active.contains(tenantId))) {
                return false;
            }
            List<ChannelWaAccountDO> locals = accountMapper.selectList();
            if (locals != null && locals.stream().anyMatch(a -> a != null && a.isSocialApi())) {
                return false;
            }
            JsonNode accs = SocialApiClient.listAccounts(props, brand.getBrandId());
            JsonNode arr = accs.isArray() ? accs : accs.path("data");
            if (arr.isArray() && arr.size() > 0) {
                return false;
            }
            SocialApiClient.deleteBrand(props, brand.getBrandId());
            brandMapper.clearBrandMapping(brand.getTenantId());
            log.info("[cleanupEmptyBrandForCurrentTenant][租户 {} 已无 SocialAPI 绑定账号，释放空品牌 {}]",
                    tenantId, brand.getBrandId());
            return true;
        } catch (Exception e) {
            log.warn("[cleanupEmptyBrandForCurrentTenant][清理空品牌失败（不影响解绑）：{}]", e.getMessage());
            return false;
        }
    }

    /** 启动后异步清理没有绑定账号的空品牌（释放品牌名额） */
    @EventListener(ApplicationReadyEvent.class)
    public void cleanupEmptyBrandsOnStartup() {
        if (!props.ready()) {
            return;
        }
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                cleanupEmptyBrands();
            } catch (Exception e) {
                log.warn("[cleanupEmptyBrandsOnStartup][清理空品牌失败：{}]", e.getMessage());
            }
        });
    }

    /** 每小时清理一次空品牌：授权未完成或解绑后留下的空品牌不应一直占用套餐品牌名额 */
    @Scheduled(cron = "${cgch.socialapi.empty-brand-cleanup-cron:0 23 * * * ?}")
    public void cleanupEmptyBrandsScheduled() {
        if (!props.ready()) {
            return;
        }
        try {
            cleanupEmptyBrands();
        } catch (Exception e) {
            log.warn("[cleanupEmptyBrandsScheduled][清理空品牌失败：{}]", e.getMessage());
        }
    }

    /** 第 1 步：给当前租户建 brand（没有的话），返回授权地址 */
    public Map<String, Object> startConnect(Long userId, String platform) {
        if (!props.ready()) {
            throw ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL,
                    "还没有配置 SocialAPI（cgch.socialapi.api-key）");
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        String targetPlatform = StrUtil.blankToDefault(platform, "facebook");
        // 先登记「授权进行中」再建品牌：防止空品牌清理把刚建好、正准备授权的品牌删掉
        String state = IdUtil.fastSimpleUUID();
        stringRedisTemplate.opsForValue().set(STATE_KEY + state, tenantId + ":" + userId, 30, TimeUnit.MINUTES);
        String brandId = ensureBrand(tenantId);
        // 重新绑定前自动清理 SocialAPI 侧残留的孤儿账号（本地已解绑但远端仍为 Connected 的账号），避免重绑冲突
        cleanupOrphanedRemoteAccounts(brandId, targetPlatform);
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
        // 登记「绑定进行中」：防止回调处理期间（账号还没落库）空品牌清理把品牌删掉
        stringRedisTemplate.opsForValue().set(BINDING_KEY + tenantId, "1", 5, TimeUnit.MINUTES);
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
                    brandMapper.clearBrandMapping(brand.getTenantId());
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
        String text = extractText(d);
        List<ParsedAttachment> attachments = extractAttachments(d);
        JsonNode author = d.path("author");
        String authorId = StrUtil.blankToDefault(author.path("id").asText(""), "unknown");
        String authorName = StrUtil.blankToDefault(author.path("name").asText(null), author.path("username").asText(null));
        LocalDateTime time = parseTime(d.path("received_at").asText(""));

        // 兜底：既无正文也无有效附件时（如表情赞、贴纸、广告卡片、分享等），生成可读提示，避免前端渲染空白气泡
        final String fallbackLabel = (StrUtil.isBlank(text) && attachments.isEmpty())
                ? buildNonTextFallback(d)
                : null;
        if (fallbackLabel != null) {
            log.info("[ingest][SocialAPI 非文本消息无正文/附件，降级展示] account={} conv={} label={} rawKeys={}",
                    accountId, conversationId, fallbackLabel, d.toString().length() > 300 ? d.toString().substring(0, 300) : d.toString());
        }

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
            String primaryType = "text";
            String primaryFileUrl = null;
            String primaryFileName = null;
            String primaryMime = null;
            Long primaryFileSize = null;
            String primaryText = StrUtil.isNotBlank(text) ? text : StrUtil.nullToEmpty(fallbackLabel);

            List<PendingMedia> pendingMedia = new java.util.ArrayList<>();
            if (!attachments.isEmpty()) {
                ParsedAttachment first = attachments.get(0);
                primaryType = first.type();
                // 先落库平台原始直链（页面立即可看），媒体由事务提交后的异步任务转存并回填本地地址。
                // 不在 webhook 事务里同步下载：SocialAPI 要求 10 秒内返回 2xx，超时会重试并可能重复入库。
                primaryFileUrl = StrUtil.emptyToNull(StrUtil.trim(first.url()));
                primaryFileName = first.fileName();
                primaryMime = first.mimeType();
                if (StrUtil.isBlank(primaryText) && StrUtil.isNotBlank(first.caption())) {
                    primaryText = first.caption();
                }
            }

            ChannelWaMessageDO msg = ChannelWaMessageDO.builder()
                    .accountId(acc.getId()).conversationId(conv.getId())
                    .direction(inbound ? ChannelWaMessageDO.DIRECTION_IN : ChannelWaMessageDO.DIRECTION_OUT)
                    .waMessageId(StrUtil.blankToDefault(platformId, null))
                    .type(primaryType)
                    .textBody(StrUtil.isBlank(primaryText) ? null : StrUtil.maxLength(primaryText, 4000))
                    .fileUrl(primaryFileUrl)
                    .fileName(StrUtil.maxLength(primaryFileName, 250))
                    .mimeType(primaryMime)
                    .fileSize(primaryFileSize)
                    .senderName(authorName)
                    .messageTime(msgTime)
                    .status(ChannelWaMessageDO.STATUS_SENT)
                    .build();
            messageMapper.insert(msg);
            if (!attachments.isEmpty() && isDownloadable(attachments.get(0).url())) {
                pendingMedia.add(new PendingMedia(msg.getId(), attachments.get(0)));
            }

            // 若单条消息含多个附件（如客户一次发多张产品图），为其余附件补插媒体消息，避免漏图
            ChannelWaMessageDO lastInserted = msg;
            for (int idx = 1; idx < attachments.size(); idx++) {
                ParsedAttachment extra = attachments.get(idx);
                String extraMid = StrUtil.isNotBlank(platformId) ? StrUtil.maxLength(platformId, 120) + "#" + idx : null;
                ChannelWaMessageDO extraMsg = ChannelWaMessageDO.builder()
                        .accountId(acc.getId()).conversationId(conv.getId())
                        .direction(inbound ? ChannelWaMessageDO.DIRECTION_IN : ChannelWaMessageDO.DIRECTION_OUT)
                        .waMessageId(extraMid)
                        .type(extra.type())
                        .textBody(StrUtil.isBlank(extra.caption()) ? null : StrUtil.maxLength(extra.caption(), 4000))
                        .fileUrl(StrUtil.emptyToNull(StrUtil.trim(extra.url())))
                        .fileName(StrUtil.maxLength(extra.fileName(), 250))
                        .mimeType(extra.mimeType())
                        .senderName(authorName)
                        .messageTime(msgTime)
                        .status(ChannelWaMessageDO.STATUS_SENT)
                        .build();
                messageMapper.insert(extraMsg);
                if (isDownloadable(extra.url())) {
                    pendingMedia.add(new PendingMedia(extraMsg.getId(), extra));
                }
                lastInserted = extraMsg;
            }
            scheduleMediaDownload(acc.getTenantId(), pendingMedia);

            String previewText = buildPreview(primaryText, lastInserted.getType());
            ChannelWaConversationDO upd = new ChannelWaConversationDO().setId(conv.getId())
                    .setLastMessageTime(lastInserted.getMessageTime())
                    .setLastMessagePreview(StrUtil.maxLength(previewText, 100))
                    .setProviderChatId(StrUtil.blankToDefault(conv.getProviderChatId(), conversationId));
            if (inbound) {
                upd.setLastInboundTime(lastInserted.getMessageTime())
                        .setUnreadCount((conv.getUnreadCount() == null ? 0 : conv.getUnreadCount()) + 1);
            }
            conversationMapper.updateById(upd);
            if (inbound) {
                eventPublisher.publishEvent(new ChannelInboundEvent("whatsapp", conv.getId(), lastInserted.getId(), acc.getTenantId()));
                // 延迟 6 秒异步补拉：同步 Facebook/IG 官方后台自动回复（不推 webhook 回显的消息），绝不影响当前实时同步
                String remoteConvId = StrUtil.blankToDefault(conv.getProviderChatId(), conversationId);
                if (StrUtil.isNotBlank(remoteConvId)) {
                    scheduleEchoSync(acc.getTenantId(), acc.getId(), conv.getId(), remoteConvId);
                }
            } else {
                // 外部在 Facebook 后台手动回复触发的 dm.sent 回显，实时通知前端刷新会话窗
                channelRealtimeService.conversationChanged(conv.getId(), lastInserted.getId(), "out");
            }
        });
    }

    private void scheduleEchoSync(Long tenantId, Long accountId, Long convId, String remoteConvId) {
        if (!props.ready() || tenantId == null || accountId == null || convId == null || StrUtil.isBlank(remoteConvId)) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        Long prev = lastEchoScheduleMs.get(convId);
        if (prev != null && (nowMs - prev) < 10_000L) {
            return; // 10 秒防抖，避免客户连发多条消息重复拉取
        }
        if (lastEchoScheduleMs.size() > 5000) {
            lastEchoScheduleMs.clear();
        }
        lastEchoScheduleMs.put(convId, nowMs);
        echoSyncExecutor.schedule(() -> {
            try {
                if (!channelTenantGuard.isActive(tenantId)) {
                    return;
                }
                TenantUtils.execute(tenantId, () -> {
                    ChannelWaAccountDO acc = accountMapper.selectById(accountId);
                    ChannelWaConversationDO conv = conversationMapper.selectById(convId);
                    if (acc == null || conv == null || !acc.isSocialApi() || !Boolean.TRUE.equals(acc.getEnabled())) {
                        return;
                    }
                    syncConversationMessages(acc, conv, true);
                });
            } catch (Exception e) {
                log.debug("[scheduleEchoSync][延迟补拉会话 {} 失败（忽略，不影响实时同步）] {}", convId, e.getMessage());
            }
        }, 6, TimeUnit.SECONDS);
    }

    /** 渠道页「同步历史消息」：拉取该 SocialAPI 账号最近会话与消息（含 Facebook 官方自动回复与历史漏推） */
    public int syncAccountHistory(ChannelWaAccountDO account) {
        if (!props.ready() || account == null || !account.isSocialApi()
                || ChannelWaAccountDO.PLATFORM_TIKTOK.equals(account.getPlatform())
                || StrUtil.isBlank(account.getPhoneNumberId())) {
            return 0;
        }
        int imported = 0;
        try {
            JsonNode r = SocialApiClient.listConversations(props, account.getPhoneNumberId());
            JsonNode arr = r.isArray() ? r : (r.path("data").isArray() ? r.path("data") : r.path("conversations"));
            if (!arr.isArray()) {
                return 0;
            }
            int count = 0;
            for (JsonNode c : arr) {
                if (++count > 30) {
                    break;
                }
                String remoteConvId = StrUtil.trim(c.path("id").asText(""));
                if (StrUtil.isBlank(remoteConvId)) {
                    continue;
                }
                ChannelWaConversationDO conv = conversationMapper
                        .selectListByAccountIdAndProviderChatId(account.getId(), remoteConvId)
                        .stream().findFirst().orElse(null);
                if (conv == null) {
                    // 会话列表是扁平字段 participant_id / participant_name（兼容嵌套 participant/contact 结构）
                    JsonNode p = c.path("participant").isMissingNode() ? c.path("contact") : c.path("participant");
                    String waId = StrUtil.blankToDefault(c.path("participant_id").asText(""),
                            StrUtil.blankToDefault(p.path("id").asText(""), "sapi_" + remoteConvId));
                    String name = StrUtil.blankToDefault(c.path("participant_name").asText(null),
                            StrUtil.blankToDefault(p.path("name").asText(null), p.path("username").asText(null)));
                    conv = conversationMapper.selectByAccountIdAndWaId(account.getId(), waId);
                    if (conv == null) {
                        ChannelWaConversationDO row = ChannelWaConversationDO.builder()
                                .accountId(account.getId())
                                .platform(StrUtil.blankToDefault(account.getPlatform(), ChannelWaAccountDO.PLATFORM_MESSENGER))
                                .waId(waId)
                                .providerChatId(remoteConvId)
                                .profileName(StrUtil.maxLength(name, 100))
                                .unreadCount(0)
                                .build();
                        try {
                            conversationMapper.insert(row);
                            conv = row;
                        } catch (Exception ignored) {
                            conv = conversationMapper.selectByAccountIdAndWaId(account.getId(), waId);
                        }
                    } else if (StrUtil.isBlank(conv.getProviderChatId())) {
                        conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                                .setProviderChatId(remoteConvId));
                        conv.setProviderChatId(remoteConvId);
                    }
                }
                if (conv != null) {
                    imported += syncConversationMessages(account, conv, false);
                }
            }
        } catch (Exception e) {
            log.warn("[syncAccountHistory][同步 SocialAPI 账号 {} 历史消息失败] {}", account.getId(), e.getMessage());
            throw ServiceExceptionUtil.exception(AI_LLM_FAIL, "同步历史消息失败：" + e.getMessage());
        }
        return imported;
    }

    /** 拉取单个 SocialAPI 会话的最新消息并补录缺失的官方自动回复/历史记录（带完整去重，绝不重复插气泡） */
    private int syncConversationMessages(ChannelWaAccountDO acc, ChannelWaConversationDO conv, boolean notifyRealtime) {
        String remoteConvId = StrUtil.trim(conv.getProviderChatId());
        if (StrUtil.isBlank(remoteConvId)) {
            return 0;
        }
        JsonNode r = SocialApiClient.listMessages(props, acc.getPhoneNumberId(), remoteConvId);
        JsonNode arr = r.isArray() ? r : (r.path("data").isArray() ? r.path("data") : r.path("messages"));
        if (!arr.isArray() || arr.isEmpty()) {
            return 0;
        }
        int added = 0;
        List<ChannelWaMessageDO> recent = new java.util.ArrayList<>(messageMapper.selectRecent(conv.getId(), null, 30));
        List<PendingMedia> pendingMedia = new java.util.ArrayList<>();
        LocalDateTime latestTime = conv.getLastMessageTime();
        String latestPreview = null;
        Long lastNewMsgId = null;
        int lastNewDir = ChannelWaMessageDO.DIRECTION_OUT;

        // SocialAPI 返回 newest-first；而本站消息列表按 id 排序（selectRecent），所以必须按时间正序插入，否则历史消息会倒序显示
        java.util.List<JsonNode> ordered = new java.util.ArrayList<>();
        arr.forEach(ordered::add);
        java.util.Collections.reverse(ordered);
        for (JsonNode m : ordered) {
            String mid = StrUtil.blankToDefault(m.path("platform_id").asText(""), m.path("id").asText(""));
            if (StrUtil.isNotBlank(mid) && messageMapper.selectByWaMessageId(acc.getId(), mid) != null) {
                continue;
            }
            boolean outbound = isOutboundMessage(m, acc, conv);
            // 延迟补拉场景只补录我方发出（官方自动回复/后台人工回复）的消息，不重复触发客户来信 AI 逻辑
            if (notifyRealtime && !outbound) {
                continue;
            }
            String text = extractText(m);
            List<ParsedAttachment> atts = extractAttachments(m);
            if (StrUtil.isBlank(text) && atts.isEmpty()) {
                continue;
            }
            LocalDateTime msgTime = parseTime(StrUtil.blankToDefault(
                    m.path("sent_at").asText(""),
                    StrUtil.blankToDefault(m.path("received_at").asText(""), m.path("created_at").asText(""))));
            if (msgTime == null) {
                msgTime = LocalDateTime.now();
            }
            int dir = outbound ? ChannelWaMessageDO.DIRECTION_OUT : ChannelWaMessageDO.DIRECTION_IN;
            // 同方向 + 同正文 + 3 分钟内去重，避免和本系统刚发出的消息重复
            if (StrUtil.isNotBlank(text) && isDuplicateRecent(recent, dir, text.trim(), msgTime, mid)) {
                continue;
            }
            String type = "text";
            String fileUrl = null;
            String fileName = null;
            String mime = null;
            ParsedAttachment firstAtt = atts.isEmpty() ? null : atts.get(0);
            if (firstAtt != null) {
                type = firstAtt.type();
                fileUrl = StrUtil.emptyToNull(StrUtil.trim(firstAtt.url()));
                fileName = firstAtt.fileName();
                mime = firstAtt.mimeType();
                if (StrUtil.isBlank(text) && StrUtil.isNotBlank(firstAtt.caption())) {
                    text = firstAtt.caption();
                }
            }
            ChannelWaMessageDO row = ChannelWaMessageDO.builder()
                    .accountId(acc.getId())
                    .conversationId(conv.getId())
                    .direction(dir)
                    .waMessageId(StrUtil.blankToDefault(StrUtil.maxLength(mid, 128), null))
                    .type(type)
                    .textBody(StrUtil.isBlank(text) ? null : StrUtil.maxLength(text, 4000))
                    .fileUrl(fileUrl)
                    .fileName(StrUtil.maxLength(fileName, 250))
                    .mimeType(mime)
                    .senderName(outbound ? null : m.path("sender_name").asText(null))
                    .messageTime(msgTime)
                    .status(ChannelWaMessageDO.STATUS_SENT)
                    .build();
            try {
                messageMapper.insert(row);
            } catch (org.springframework.dao.DuplicateKeyException ignored) {
                continue;
            }
            if (firstAtt != null && StrUtil.isNotBlank(firstAtt.url())) {
                pendingMedia.add(new PendingMedia(row.getId(), firstAtt));
            }
            recent.add(row);
            added++;
            lastNewMsgId = row.getId();
            lastNewDir = dir;
            if (latestTime == null || msgTime.isAfter(latestTime)) {
                latestTime = msgTime;
                latestPreview = buildPreview(text, type);
            }
        }
        if (!pendingMedia.isEmpty()) {
            scheduleMediaDownload(acc.getTenantId(), pendingMedia);
        }
        if (added > 0) {
            if (latestPreview != null) {
                conversationMapper.updateById(new ChannelWaConversationDO().setId(conv.getId())
                        .setLastMessageTime(latestTime)
                        .setLastMessagePreview(StrUtil.maxLength(latestPreview, 100)));
            }
            if (notifyRealtime && lastNewMsgId != null) {
                channelRealtimeService.conversationChanged(conv.getId(), lastNewMsgId,
                        lastNewDir == ChannelWaMessageDO.DIRECTION_OUT ? "out" : "in");
            }
        }
        return added;
    }

    private boolean isDuplicateRecent(List<ChannelWaMessageDO> recent, int dir, String trimmedText,
                                      LocalDateTime msgTime, String mid) {
        for (ChannelWaMessageDO existing : recent) {
            if (existing.getDirection() != null && existing.getDirection() == dir
                    && existing.getTextBody() != null && existing.getTextBody().trim().equals(trimmedText)
                    && existing.getMessageTime() != null
                    && Math.abs(java.time.Duration.between(existing.getMessageTime(), msgTime).getSeconds()) <= 180) {
                if (StrUtil.isNotBlank(mid)
                        && (StrUtil.isBlank(existing.getWaMessageId())
                        || existing.getWaMessageId().startsWith("sapi_out_"))) {
                    messageMapper.updateById(new ChannelWaMessageDO()
                            .setId(existing.getId())
                            .setWaMessageId(StrUtil.maxLength(mid, 128)));
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isOutboundMessage(JsonNode m, ChannelWaAccountDO acc, ChannelWaConversationDO conv) {
        // SocialAPI 消息列表的 direction 取值是 incoming / outgoing（兼容 outbound/inbound 等写法）
        String dir = StrUtil.trim(m.path("direction").asText("")).toLowerCase();
        if ("outbound".equals(dir) || "out".equals(dir) || "sent".equals(dir) || "outgoing".equals(dir)) {
            return true;
        }
        if ("inbound".equals(dir) || "in".equals(dir) || "received".equals(dir) || "incoming".equals(dir)) {
            return false;
        }
        if (m.path("is_echo").asBoolean(false) || m.path("from_me").asBoolean(false)) {
            return true;
        }
        String senderType = StrUtil.trim(m.path("sender_type").asText("")).toLowerCase();
        if ("page".equals(senderType) || "account".equals(senderType) || "agent".equals(senderType) || "bot".equals(senderType)) {
            return true;
        }
        String authorId = StrUtil.trim(m.path("author").path("id").asText(""));
        if (StrUtil.isBlank(authorId)) {
            authorId = StrUtil.trim(m.path("sender_id").asText("")); // 消息列表接口的发送者字段
        }
        if (StrUtil.isNotBlank(authorId) && StrUtil.isNotBlank(conv.getWaId())) {
            return !authorId.equals(conv.getWaId());
        }
        return false;
    }

    private record ParsedAttachment(String type, String url, String mimeType, String fileName, String caption) {}
    private record SavedMedia(String url, String fileName, String mimeType, Long fileSize) {}
    private record PendingMedia(Long msgId, ParsedAttachment att) {}

    private static boolean isDownloadable(String url) {
        String u = StrUtil.trim(url);
        return StrUtil.isNotBlank(u) && (u.startsWith("http://") || u.startsWith("https://"));
    }

    /**
     * 事务提交后异步下载媒体并回填本地地址（防止平台直链过期打不开）。
     * 先返回 200 再处理是 SocialAPI 官方要求：超时会重试；失败则保留平台直链（与原先回退逻辑一致）。
     */
    private void scheduleMediaDownload(Long tenantId, List<PendingMedia> pending) {
        if (pending == null || pending.isEmpty()) {
            return;
        }
        Runnable submit = () -> MEDIA_POOL.execute(() -> {
            try {
                TenantUtils.execute(tenantId, () -> {
                    for (PendingMedia pm : pending) {
                        try {
                            SavedMedia saved = persistAttachment(pm.att());
                            if (StrUtil.isNotBlank(saved.url()) && !saved.url().equals(pm.att().url())) {
                                messageMapper.updateById(new ChannelWaMessageDO().setId(pm.msgId())
                                        .setFileUrl(saved.url())
                                        .setFileName(StrUtil.maxLength(saved.fileName(), 250))
                                        .setMimeType(saved.mimeType())
                                        .setFileSize(saved.fileSize()));
                            }
                        } catch (Exception e) {
                            log.debug("[scheduleMediaDownload][消息 {} 下载失败，保留直链] {}", pm.msgId(), e.getMessage());
                        }
                    }
                });
            } catch (Exception e) {
                log.warn("[scheduleMediaDownload][tenant={} 异步转存失败] {}", tenantId, e.getMessage());
            }
        });
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            submit.run();
                        }
                    });
        } else {
            submit.run();
        }
    }

    private static String extractText(JsonNode d) {
        String t = d.path("content").path("text").asText("");
        if (StrUtil.isBlank(t)) t = d.path("text").asText("");
        if (StrUtil.isBlank(t)) t = d.path("content").path("caption").asText("");
        if (StrUtil.isBlank(t)) t = d.path("content").path("body").asText("");
        if (StrUtil.isBlank(t)) t = d.path("raw_payload").path("message").path("text").asText("");
        return StrUtil.nullToEmpty(t);
    }

    private static List<ParsedAttachment> extractAttachments(JsonNode d) {
        List<ParsedAttachment> out = new java.util.ArrayList<>();
        JsonNode[] candidates = new JsonNode[]{
                d.path("attachments"),
                d.path("content").path("attachments"),
                d.path("content").path("media"),
                d.path("metadata").path("attachments"),
                d.path("raw_payload").path("message").path("attachments")
        };
        JsonNode arr = null;
        for (JsonNode c : candidates) {
            if (c != null && c.isArray() && !c.isEmpty()) {
                arr = c;
                break;
            }
        }
        if (arr == null) {
            // 兼容单对象 media_url / url
            String singleUrl = StrUtil.blankToDefault(d.path("content").path("url").asText(""),
                    d.path("content").path("media_url").asText(""));
            if (StrUtil.isNotBlank(singleUrl)) {
                String t = normalizeMediaType(d.path("content").path("type").asText(""), "", singleUrl);
                out.add(new ParsedAttachment(t, singleUrl, "", "", ""));
            }
            return out;
        }
        for (JsonNode item : arr) {
            String rawType = StrUtil.blankToDefault(item.path("type").asText(""), item.path("media_type").asText(""));
            String url = StrUtil.blankToDefault(item.path("url").asText(""),
                    StrUtil.blankToDefault(item.path("media_url").asText(""),
                            StrUtil.blankToDefault(item.path("file_url").asText(""),
                                    item.path("payload").path("url").asText(""))));
            String mime = StrUtil.blankToDefault(item.path("mime_type").asText(""), item.path("content_type").asText(""));
            String name = StrUtil.blankToDefault(item.path("name").asText(""),
                    StrUtil.blankToDefault(item.path("filename").asText(""), item.path("title").asText("")));
            String title = item.path("title").asText("");
            if (StrUtil.isBlank(url) && StrUtil.isBlank(title)) {
                continue;
            }
            String normType = normalizeMediaType(rawType, mime, url);
            String caption = StrUtil.isBlank(url) && StrUtil.isNotBlank(title) ? "[分享] " + title : "";
            out.add(new ParsedAttachment(normType, url, mime, name, caption));
        }
        return out;
    }

    private static String normalizeMediaType(String rawType, String mime, String url) {
        String rt = StrUtil.trim(StrUtil.nullToEmpty(rawType)).toLowerCase();
        if (rt.contains("sticker")) return "sticker";
        if (rt.contains("image") || rt.contains("photo") || rt.contains("picture")) return "image";
        if (rt.contains("video") || rt.contains("reel")) return "video";
        if (rt.contains("audio") || rt.contains("voice")) return "audio";
        if (rt.contains("file") || rt.contains("document") || rt.contains("pdf")) return "document";
        String m = StrUtil.trim(StrUtil.nullToEmpty(mime)).toLowerCase();
        if (m.startsWith("image/")) return "image";
        if (m.startsWith("video/")) return "video";
        if (m.startsWith("audio/")) return "audio";
        String u = StrUtil.trim(StrUtil.nullToEmpty(url)).toLowerCase();
        if (u.contains(".jpg") || u.contains(".jpeg") || u.contains(".png") || u.contains(".webp") || u.contains(".gif")) {
            return "image";
        }
        if (u.contains(".mp4") || u.contains(".mov")) return "video";
        if (u.contains(".mp3") || u.contains(".ogg") || u.contains(".m4a") || u.contains(".wav")) return "audio";
        return StrUtil.isNotBlank(url) ? "document" : "text";
    }

    private static String buildNonTextFallback(JsonNode d) {
        String ct = StrUtil.trim(StrUtil.blankToDefault(d.path("content").path("type").asText(""),
                StrUtil.blankToDefault(d.path("type").asText(""), d.path("metadata").path("type").asText("")))).toLowerCase();
        if (ct.contains("image") || ct.contains("photo")) return "[图片]";
        if (ct.contains("video") || ct.contains("reel")) return "[视频]";
        if (ct.contains("audio") || ct.contains("voice")) return "[语音消息]";
        if (ct.contains("sticker")) return "[贴纸]";
        if (ct.contains("story")) return "[动态/快拍互动]";
        if (ct.contains("share") || ct.contains("post") || ct.contains("ad")) return "[分享/广告卡片]";
        if (ct.contains("like") || ct.contains("reaction")) return "[表情点赞]";
        return "[非文本消息（图片/贴纸/语音或分享），请在 Facebook/Instagram 查看]";
    }

    private static String buildPreview(String text, String type) {
        if (StrUtil.isNotBlank(text)) {
            return text;
        }
        return switch (StrUtil.nullToEmpty(type)) {
            case "image" -> "[图片]";
            case "video" -> "[视频]";
            case "audio" -> "[语音]";
            case "sticker" -> "[贴纸]";
            case "document" -> "[文件]";
            default -> "[新消息]";
        };
    }

    /** 将 SocialAPI 回调中的临时媒体链接下载并持久化到本地存储，防止平台链接过期打不开 */
    private SavedMedia persistAttachment(ParsedAttachment att) {
        String url = StrUtil.trim(att.url());
        if (StrUtil.isBlank(url) || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return new SavedMedia(StrUtil.emptyToNull(url), att.fileName(), att.mimeType(), null);
        }
        try {
            java.net.URI uri = java.net.URI.create(url);
            String host = uri.getHost();
            if (StrUtil.isBlank(host)) {
                return new SavedMedia(url, att.fileName(), att.mimeType(), null);
            }
            for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                if (addr.isLoopbackAddress() || addr.isAnyLocalAddress()
                        || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()) {
                    return new SavedMedia(null, att.fileName(), att.mimeType(), null);
                }
            }
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(uri)
                    .timeout(java.time.Duration.ofSeconds(8))
                    .GET().build();
            java.net.http.HttpResponse<java.io.InputStream> resp = MEDIA_HTTP.send(req,
                    java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            // 流式读取并限制 15MB，避免先把超大响应整个读进内存再判断
            byte[] downloaded = null;
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && resp.body() != null) {
                try (java.io.InputStream in = resp.body()) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    boolean tooBig = false;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 15 * 1024 * 1024) {
                            tooBig = true;
                            break;
                        }
                        bos.write(buf, 0, n);
                    }
                    if (!tooBig && total > 0) {
                        downloaded = bos.toByteArray();
                    }
                }
            }
            if (downloaded != null) {
                String mime = StrUtil.blankToDefault(att.mimeType(),
                        resp.headers().firstValue("Content-Type").orElse("application/octet-stream"));
                int semi = mime.indexOf(';');
                if (semi > 0) mime = mime.substring(0, semi).trim();
                String ext = mime.contains("png") ? ".png"
                        : mime.contains("webp") ? ".webp"
                        : mime.contains("gif") ? ".gif"
                        : mime.contains("jpeg") || mime.contains("jpg") ? ".jpg"
                        : mime.contains("mp4") ? ".mp4"
                        : mime.contains("mpeg") || mime.contains("mp3") ? ".mp3"
                        : mime.contains("ogg") ? ".ogg"
                        : mime.contains("pdf") ? ".pdf" : ".bin";
                String fname = StrUtil.blankToDefault(att.fileName(), att.type() + ext);
                String localUrl = fileHelper.save(downloaded, fname, "socialapi", mime);
                return new SavedMedia(localUrl, fname, mime, (long) downloaded.length);
            }
        } catch (Exception e) {
            log.debug("[persistAttachment][下载 SocialAPI 媒体失败，回退直链] url={} err={}", url, e.getMessage());
        }
        return new SavedMedia(url, att.fileName(), att.mimeType(), null);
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
