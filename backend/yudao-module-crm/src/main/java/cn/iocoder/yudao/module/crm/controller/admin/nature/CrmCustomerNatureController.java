package cn.iocoder.yudao.module.crm.controller.admin.nature;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.crm.enums.ErrorCodeConstants.*;

@Tag(name = "管理后台 - CRM 客户性质")
@RestController
@RequestMapping("/crm/customer-nature")
@Validated
public class CrmCustomerNatureController {

    /** 客户性质为单选，单个名称不能包含逗号、顿号、分号或换行等多值分隔符 */
    private static final Pattern NATURE_NAME_SEPARATOR = Pattern.compile("[,，、;；\\r\\n]");

    @Resource
    private CrmCustomerNatureMapper mapper;
    @Resource
    private CrmCustomerMapper customerMapper;

    @Data
    public static class SaveReq {
        private Long id;
        private String name;
        private String color;
        private Integer sort;
    }

    @GetMapping("/list")
    @Operation(summary = "获得 CRM 客户性质列表")
    @PreAuthorize("@ss.hasAnyPermissions('crm:tag:query', 'crm:customer:query')")
    public CommonResult<List<CrmCustomerNatureDO>> list() {
        return success(mapper.selectListOrdered());
    }

    @PostMapping("/create")
    @Operation(summary = "创建 CRM 客户性质（一次创建、全员共享）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:tag:create', 'crm:customer:create', 'crm:customer:update')")
    public CommonResult<Long> create(@RequestBody SaveReq req) {
        String name = normalizeName(req == null ? null : req.getName());
        CrmCustomerNatureDO same = mapper.selectByName(name);
        if (same != null) {
            throw exception(CUSTOMER_NATURE_NAME_DUPLICATE);
        }
        CrmCustomerNatureDO obj = CrmCustomerNatureDO.builder()
                .name(name)
                .color(StrUtil.blankToDefault(StrUtil.trim(req.getColor()), "#0071E3"))
                .sort(req.getSort() == null ? 0 : req.getSort())
                .build();
        mapper.insert(obj);
        return success(obj.getId());
    }

    @PutMapping("/update")
    @Operation(summary = "更新 CRM 客户性质")
    @PreAuthorize("@ss.hasPermission('crm:tag:update') or @ss.hasAnyRoles('tenant_admin', 'crm_admin', 'super_admin')")
    public CommonResult<Boolean> update(@RequestBody SaveReq req) {
        if (req == null || req.getId() == null || mapper.selectById(req.getId()) == null) {
            throw exception(CUSTOMER_NATURE_NOT_EXISTS);
        }
        String name = normalizeName(req.getName());
        CrmCustomerNatureDO same = mapper.selectByName(name);
        if (same != null && !Objects.equals(same.getId(), req.getId())) {
            throw exception(CUSTOMER_NATURE_NAME_DUPLICATE);
        }
        CrmCustomerNatureDO upd = new CrmCustomerNatureDO()
                .setId(req.getId())
                .setName(name)
                .setColor(StrUtil.blankToDefault(StrUtil.trim(req.getColor()), "#0071E3"))
                .setSort(req.getSort() == null ? 0 : req.getSort());
        mapper.updateById(upd);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除 CRM 客户性质（已关联客户的性质自动置空）")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('crm:tag:delete') or @ss.hasAnyRoles('tenant_admin', 'crm_admin', 'super_admin')")
    @Transactional(rollbackFor = Exception.class)
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        if (mapper.selectById(id) == null) {
            throw exception(CUSTOMER_NATURE_NOT_EXISTS);
        }
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getNatureId, id)
                .set(CrmCustomerDO::getNatureId, null)
                // 清理引用是维护动作，不改客户更新时间（否则会打乱按更新时间排序）
                .setSql("update_time = update_time"));
        mapper.deleteById(id);
        return success(true);
    }

    private static String normalizeName(String raw) {
        String s = StrUtil.trim(raw);
        if (StrUtil.isBlank(s)) {
            throw exception(cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST);
        }
        if (NATURE_NAME_SEPARATOR.matcher(s).find()) {
            throw new ServiceException(400, "客户性质为单选，不能包含逗号、顿号、分号或换行");
        }
        return StrUtil.subPre(s, 100);
    }

}
