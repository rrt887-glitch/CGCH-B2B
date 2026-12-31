package cn.iocoder.yudao.module.crm.controller.admin.tag;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.crm.controller.admin.tag.vo.CrmTagRespVO;
import cn.iocoder.yudao.module.crm.controller.admin.tag.vo.CrmTagSaveReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.crm.enums.ErrorCodeConstants.*;

@Tag(name = "管理后台 - CRM 标签")
@RestController
@RequestMapping("/crm/tag")
@Validated
public class CrmTagController {

    /** 单个标签名不能包含多值分隔符；客户标签多选在导入/选择器里按逗号或顿号拆成独立标签 */
    private static final Pattern TAG_NAME_SEPARATOR = Pattern.compile("[,，、;；]");

    @Resource
    private CrmTagMapper mapper;
    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    private CrmClueMapper clueMapper;

    @PostMapping("/create")
    @Operation(summary = "创建CRM 标签")
    @PreAuthorize("@ss.hasAnyPermissions('crm:tag:create', 'crm:customer:create', 'crm:customer:update')")
    public CommonResult<Long> create(@Valid @RequestBody CrmTagSaveReqVO reqVO) {
        CrmTagDO obj = BeanUtils.toBean(reqVO, CrmTagDO.class).setId(null);
        normalize(obj);
        validate(obj);
        mapper.insert(obj);
        return success(obj.getId());
    }

    @PutMapping("/update")
    @Operation(summary = "更新CRM 标签")
    @PreAuthorize("@ss.hasPermission('crm:tag:update') or @ss.hasAnyRoles('tenant_admin', 'crm_admin', 'super_admin')")
    public CommonResult<Boolean> update(@Valid @RequestBody CrmTagSaveReqVO reqVO) {
        if (reqVO.getId() == null || mapper.selectById(reqVO.getId()) == null) {
            throw exception(TAG_NOT_EXISTS);
        }
        CrmTagDO obj = BeanUtils.toBean(reqVO, CrmTagDO.class);
        normalize(obj);
        if (Objects.equals(obj.getParentId(), obj.getId())) {
            throw exception(TAG_PARENT_ERROR);
        }
        validate(obj);
        mapper.updateById(obj);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除CRM 标签")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('crm:tag:delete') or @ss.hasAnyRoles('tenant_admin', 'crm_admin', 'super_admin')")
    @Transactional(rollbackFor = Exception.class)
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        if (mapper.selectById(id) == null) {
            throw exception(TAG_NOT_EXISTS);
        }
        if (mapper.selectCountByParentId(id) > 0) {
            throw exception(TAG_HAS_CHILDREN);
        }
        // 删除标签前先把它从客户、线索上摘掉，避免留下指向不存在标签的悬挂引用（页面显示 #id / 空白）
        removeTagReferences(id);
        mapper.deleteById(id);
        return success(true);
    }

    @GetMapping("/list")
    @Operation(summary = "获得CRM 标签列表，前端按 parentId 组装成树")
    @PreAuthorize("@ss.hasAnyPermissions('crm:tag:query', 'crm:customer:query')")
    public CommonResult<List<CrmTagRespVO>> list() {
        return success(BeanUtils.toBean(mapper.selectListOrdered(), CrmTagRespVO.class));
    }

    private void normalize(CrmTagDO obj) {
        if (obj.getName() != null) {
            obj.setName(StrUtil.trim(obj.getName()));
        }
        if (obj.getParentId() == null) {
            obj.setParentId(CrmTagDO.PARENT_ID_ROOT);
        }
        if (obj.getSort() == null) {
            obj.setSort(0);
        }
    }

    private void validate(CrmTagDO obj) {
        if (obj.getName() != null && TAG_NAME_SEPARATOR.matcher(obj.getName()).find()) {
            throw new ServiceException(400, "标签名称不能包含逗号、顿号或分号；多个标签请分别创建");
        }
        if (!CrmTagDO.PARENT_ID_ROOT.equals(obj.getParentId()) && mapper.selectById(obj.getParentId()) == null) {
            throw exception(TAG_PARENT_NOT_EXISTS);
        }
        CrmTagDO same = mapper.selectByParentIdAndName(obj.getParentId(), obj.getName());
        if (same != null && !Objects.equals(same.getId(), obj.getId())) {
            throw exception(TAG_NAME_DUPLICATE);
        }
    }

    /**
     * 删除标签时同步清理客户 / 线索的 tag_ids 引用。
     * 只保留其他仍然存在的标签，并保持原有顺序。
     */
    private void removeTagReferences(Long tagId) {
        List<CrmCustomerDO> customers = customerMapper.selectList(new QueryWrapper<CrmCustomerDO>()
                .select("id", "tag_ids")
                .apply("FIND_IN_SET({0}, tag_ids)", tagId));
        for (CrmCustomerDO customer : customers) {
            List<Long> tagIds = customer.getTagIds() == null ? new ArrayList<>() : new ArrayList<>(customer.getTagIds());
            if (!tagIds.removeIf(item -> Objects.equals(item, tagId))) {
                continue;
            }
            customerMapper.updateById(new CrmCustomerDO().setId(customer.getId()).setTagIds(tagIds));
        }
        List<CrmClueDO> clues = clueMapper.selectList(new QueryWrapper<CrmClueDO>()
                .select("id", "tag_ids")
                .apply("FIND_IN_SET({0}, tag_ids)", tagId));
        for (CrmClueDO clue : clues) {
            List<Long> tagIds = clue.getTagIds() == null ? new ArrayList<>() : new ArrayList<>(clue.getTagIds());
            if (!tagIds.removeIf(item -> Objects.equals(item, tagId))) {
                continue;
            }
            clueMapper.updateById(new CrmClueDO().setId(clue.getId()).setTagIds(tagIds));
        }
    }

}
