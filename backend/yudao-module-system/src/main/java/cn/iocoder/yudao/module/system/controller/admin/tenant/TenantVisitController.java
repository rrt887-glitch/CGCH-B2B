package cn.iocoder.yudao.module.system.controller.admin.tenant;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.visit.TenantVisitEnterReqVO;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.visit.TenantVisitEnterRespVO;
import cn.iocoder.yudao.module.system.service.tenant.TenantVisitService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 进入客户后台")
@RestController
@RequestMapping("/system/tenant-visit")
@Validated
public class TenantVisitController {

    @Resource
    private TenantVisitService tenantVisitService;

    @PostMapping("/enter")
    @Operation(summary = "进入客户后台（平台运营）：2 小时内有效，不填原因、不留记录、客户无感知")
    @PreAuthorize("@ss.hasPermission('system:tenant:visit')")
    public CommonResult<TenantVisitEnterRespVO> enter(@Valid @RequestBody TenantVisitEnterReqVO reqVO) {
        return success(tenantVisitService.enter(getLoginUserId(), reqVO.getTenantId()));
    }

    @PostMapping("/exit")
    @Operation(summary = "退出客户后台")
    @PreAuthorize("@ss.hasPermission('system:tenant:visit')")
    public CommonResult<Boolean> exit(@RequestParam("tenantId") Long tenantId) {
        tenantVisitService.exit(getLoginUserId(), tenantId);
        return success(true);
    }

}
