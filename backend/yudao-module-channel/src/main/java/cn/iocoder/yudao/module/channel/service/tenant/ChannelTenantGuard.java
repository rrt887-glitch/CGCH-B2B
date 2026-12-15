package cn.iocoder.yudao.module.channel.service.tenant;

import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 渠道侧多租户状态守卫：
 * 定时任务、外部 Webhook 与访客公开入口均绕过了 HTTP 租户过滤器，统一经本守卫复用 TenantFrameworkService 缓存校验租户是否启用且未到期，
 * 避免已停用或已到期的租户继续收信、跑 AI 自动回复或消耗平台托管资源。
 */
@Component
public class ChannelTenantGuard {

    @Resource
    private TenantFrameworkService tenantFrameworkService;

    public boolean isActive(Long tenantId) {
        if (tenantId == null) {
            return false;
        }
        try {
            tenantFrameworkService.validTenant(tenantId);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

}
