package cn.iocoder.yudao.module.system.service.tenant;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils;
import cn.iocoder.yudao.framework.tenant.core.web.TenantVisitGuard;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.visit.TenantVisitEnterRespVO;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.TENANT_NOT_EXISTS;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.TENANT_VISIT_SELF;

/**
 * 平台运营进入客户后台：
 * 只给平台账号授予该客户一段时间的数据访问权限，不落任何记录，客户侧完全无感知。
 */
@Service
@Slf4j
public class TenantVisitServiceImpl implements TenantVisitService, TenantVisitGuard {

    /** 授权标记：cgch:tenant-visit:{平台账号}:{客户编号}，过期即需重新进入 */
    private static final String KEY = "cgch:tenant-visit:";
    static final Duration TTL = Duration.ofHours(2);

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    @Lazy
    private TenantService tenantService;

    private static String key(Long userId, Long tenantId) {
        return KEY + userId + ":" + tenantId;
    }

    @Override
    public TenantVisitEnterRespVO enter(Long userId, Long tenantId) {
        // 已经在访问某家客户时，不能直接叠着进另一家
        TenantVisitUtils.assertInVisitScope(tenantId);
        TenantDO tenant = tenantService.getTenant(tenantId);
        if (tenant == null) {
            throw exception(TENANT_NOT_EXISTS);
        }
        if (Objects.equals(tenantId, TenantContextHolder.getTenantId())) {
            throw exception(TENANT_VISIT_SELF);
        }
        LocalDateTime expireTime = LocalDateTime.now().plus(TTL);
        stringRedisTemplate.opsForValue().set(key(userId, tenantId), "1", TTL);
        log.info("[enter][平台账号 {} 进入客户 {}({})]", userId, tenantId, tenant.getName());
        return new TenantVisitEnterRespVO(tenantId, tenant.getName(), expireTime);
    }

    @Override
    public void exit(Long userId, Long tenantId) {
        stringRedisTemplate.delete(key(userId, tenantId));
    }

    @Override
    public boolean isVisitAllowed(Long userId, Long visitTenantId) {
        if (userId == null || visitTenantId == null) {
            return false;
        }
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(key(userId, visitTenantId)));
    }

}
