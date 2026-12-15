package cn.iocoder.yudao.module.channel.service.tenant;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.service.evolution.ChannelEvolutionService;
import cn.iocoder.yudao.module.channel.service.socialapi.ChannelSocialApiService;
import cn.iocoder.yudao.module.system.api.tenant.TenantDeletedEvent;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import cn.iocoder.yudao.module.system.dal.mysql.tenant.TenantMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 废弃租户外部托管渠道资源回收服务：
 * 1. 每天凌晨 04:15 定时扫描已到期超过宽限期（默认 15 天）的非平台租户，自动断开并删除其 SocialAPI 账号/品牌 及 Evolution WhatsApp 实例；
 * 2. 平台运营删除租户时，通过 TenantDeletedEvent 立即异步释放其外部托管资源；
 * 3. 支持平台运营在「客户管理」手动一键立即释放，不等宽限期。
 */
@Service
@Slf4j
public class ChannelTenantCleanupService {

    @Resource
    private TenantMapper tenantMapper;
    @Resource
    private ChannelSocialApiService channelSocialApiService;
    @Resource
    private ChannelEvolutionService channelEvolutionService;

    /** 到期宽限期（天）：到期后保留渠道绑定供客户延迟续费无缝恢复，超期后自动释放 */
    @Value("${cgch.tenant.cleanup-grace-days:15}")
    private int graceDays;

    public record CleanupResult(int socialAccounts, boolean socialBrandDeleted, int evolutionInstances) {}

    /** 手动或定时释放指定租户的全部外部托管渠道资源（SocialAPI 账号/品牌 + Evolution WhatsApp 实例） */
    public CleanupResult releaseTenantChannels(Long tenantId) {
        if (tenantId == null) {
            return new CleanupResult(0, false, 0);
        }
        TenantDO tenant = TenantUtils.executeIgnore(() -> tenantMapper.selectById(tenantId));
        if (tenant != null && TenantDO.PACKAGE_ID_SYSTEM.equals(tenant.getPackageId())) {
            log.warn("[releaseTenantChannels][拒绝释放平台内置租户 {} 的渠道资源]", tenantId);
            return new CleanupResult(0, false, 0);
        }
        ChannelSocialApiService.ReleaseResult social = channelSocialApiService.releaseTenantResources(tenantId);
        int evo = channelEvolutionService.releaseTenantInstances(tenantId);
        if (social.accounts() > 0 || social.brandDeleted() || evo > 0) {
            log.info("[releaseTenantChannels][租户 {} 回收完成：SocialAPI 账号 {} 个、品牌删除={}、Evolution 实例 {} 个]",
                    tenantId, social.accounts(), social.brandDeleted(), evo);
        }
        return new CleanupResult(social.accounts(), social.brandDeleted(), evo);
    }

    /** 平台删除租户后立即异步释放其 SocialAPI 与 Evolution 托管资源 */
    @EventListener
    public void onTenantDeleted(TenantDeletedEvent event) {
        if (event == null || event.getTenantId() == null) {
            return;
        }
        Long tenantId = event.getTenantId();
        CompletableFuture.runAsync(() -> {
            try {
                releaseTenantChannels(tenantId);
            } catch (Exception e) {
                log.warn("[onTenantDeleted][租户 {} 异步释放渠道资源失败] {}", tenantId, e.getMessage());
            }
        });
    }

    /** 每天凌晨 04:15 扫描到期超过宽限期（默认 15 天）的租户，自动释放外部渠道槽位与内存 */
    @Scheduled(cron = "${cgch.tenant.cleanup-cron:0 15 4 * * ?}")
    public void cleanupExpiredTenants() {
        int days = Math.max(1, graceDays);
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        List<TenantDO> tenants = TenantUtils.executeIgnore(() -> tenantMapper.selectList());
        if (tenants == null || tenants.isEmpty()) {
            return;
        }
        int cleanedTenants = 0;
        for (TenantDO t : tenants) {
            if (t == null || TenantDO.PACKAGE_ID_SYSTEM.equals(t.getPackageId())) {
                continue;
            }
            if (t.getExpireTime() == null || !t.getExpireTime().isBefore(cutoff)) {
                continue;
            }
            try {
                CleanupResult r = releaseTenantChannels(t.getId());
                if (r.socialAccounts() > 0 || r.socialBrandDeleted() || r.evolutionInstances() > 0) {
                    cleanedTenants++;
                }
            } catch (Exception e) {
                log.warn("[cleanupExpiredTenants][租户 {} ({}) 回收失败] {}", t.getId(), t.getName(), e.getMessage());
            }
        }
        if (cleanedTenants > 0) {
            log.info("[cleanupExpiredTenants][到期超 {} 天宽限期，本轮共回收 {} 家租户的外部托管渠道资源]", days, cleanedTenants);
        }
    }

}
