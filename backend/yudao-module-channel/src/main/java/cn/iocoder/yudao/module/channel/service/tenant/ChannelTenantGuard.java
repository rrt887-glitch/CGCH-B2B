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
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException ex) {
            // 明确的"租户不存在/已停用/已到期"：按停用处理
            return false;
        } catch (Exception ex) {
            // 缓存/数据库抖动等基础设施异常：不判定为停用（fail-open），
            // 否则外部 Webhook 会被静默丢弃且 Evolution 不会重试，导致客户消息丢失
            return true;
        }
    }

}
