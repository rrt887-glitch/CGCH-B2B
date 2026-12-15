package cn.iocoder.yudao.module.crm.controller.admin.customer;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerListPrefRespVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerListPrefSaveReqVO;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerListPrefService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 客户列表「列设置」个人配置：字段顺序 / 显示隐藏 / 列宽，保存在服务端并绑定登录用户。
 */
@Tag(name = "管理后台 - CRM 客户列表列设置")
@RestController
@RequestMapping("/crm/customer-list-pref")
@Validated
public class CrmCustomerListPrefController {

    @Resource
    private CrmCustomerListPrefService customerListPrefService;

    @GetMapping("/get")
    @Operation(summary = "获取当前用户的客户列表列设置")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<CrmCustomerListPrefRespVO> getConfig() {
        return success(CrmCustomerListPrefRespVO.builder()
                .config(customerListPrefService.getConfig(getLoginUserId())).build());
    }

    @PutMapping("/save")
    @Operation(summary = "保存当前用户的客户列表列设置")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<Boolean> saveConfig(@Valid @RequestBody CrmCustomerListPrefSaveReqVO reqVO) {
        customerListPrefService.saveConfig(getLoginUserId(), reqVO.getConfig());
        return success(true);
    }

}
