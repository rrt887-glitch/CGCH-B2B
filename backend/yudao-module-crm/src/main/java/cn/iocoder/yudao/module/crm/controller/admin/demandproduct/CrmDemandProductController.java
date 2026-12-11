package cn.iocoder.yudao.module.crm.controller.admin.demandproduct;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct.CrmDemandProductDO;
import cn.iocoder.yudao.module.crm.service.demandproduct.CrmDemandProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - CRM 需求产品选项")
@RestController
@RequestMapping("/crm/demand-product")
@Validated
public class CrmDemandProductController {

    @Resource
    private CrmDemandProductService demandProductService;

    public record CreateReq(String name) {}

    public record RenameReq(Long id, String name) {}

    public record StatusReq(Long id, Integer status) {}

    @GetMapping("/list")
    @Operation(summary = "需求产品选项列表")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'crm:customer:create', 'crm:customer:update', 'channel:ai:config', 'channel:wa-message:query')")
    public CommonResult<List<CrmDemandProductDO>> list(
            @RequestParam(value = "includeDisabled", defaultValue = "false") Boolean includeDisabled) {
        return success(demandProductService.list(Boolean.TRUE.equals(includeDisabled)));
    }

    @PostMapping("/create")
    @Operation(summary = "新增需求产品选项（同名自动复用）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:create', 'crm:customer:update', 'channel:ai:config')")
    public CommonResult<CrmDemandProductDO> create(@RequestBody CreateReq req) {
        return success(demandProductService.create(req == null ? null : req.name()));
    }

    @PutMapping("/rename")
    @Operation(summary = "重命名需求产品选项（自动联动已关联客户与分流规则）")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin') or @ss.hasPermission('channel:ai:config')")
    public CommonResult<CrmDemandProductDO> rename(@RequestBody RenameReq req) {
        return success(demandProductService.rename(req == null ? null : req.id(), req == null ? null : req.name()));
    }

    @PutMapping("/status")
    @Operation(summary = "启用或停用需求产品选项")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin') or @ss.hasPermission('channel:ai:config')")
    public CommonResult<Boolean> updateStatus(@RequestBody StatusReq req) {
        demandProductService.updateStatus(req == null ? null : req.id(), req == null ? null : req.status());
        return success(true);
    }

}
