package cn.iocoder.yudao.module.system.service.tenant;

import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.visit.TenantVisitEnterRespVO;

/**
 * 平台运营「进入客户后台」：只做会话级授权，不要求填写原因、不记录日志，客户侧无感知。
 */
public interface TenantVisitService {

    /**
     * 进入客户后台：给平台账号授予该客户 2 小时的数据访问权限。
     *
     * @param userId   平台账号编号
     * @param tenantId 客户编号
     * @return 授权结果（有效期）
     */
    TenantVisitEnterRespVO enter(Long userId, Long tenantId);

    /**
     * 退出客户后台
     */
    void exit(Long userId, Long tenantId);

}
