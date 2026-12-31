package cn.iocoder.yudao.module.crm.controller.admin.customer;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.map.MapUtil;
import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.common.util.collection.MapUtils;
import cn.iocoder.yudao.framework.common.util.date.LocalDateTimeUtils;
import cn.iocoder.yudao.framework.common.util.number.NumberUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.excel.core.util.ExcelUtils;
import cn.iocoder.yudao.framework.ip.core.utils.AreaUtils;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.*;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerPoolConfigDO;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerPoolConfigService;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerService;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.dept.dto.DeptRespDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static cn.iocoder.yudao.framework.apilog.core.enums.OperateTypeEnum.EXPORT;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.common.pojo.PageParam.PAGE_SIZE_NONE;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.*;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static java.util.Collections.singletonList;

@Tag(name = "管理后台 - CRM 客户")
@RestController
@RequestMapping("/crm/customer")
@Validated
public class CrmCustomerController {

    @Resource
    private CrmCustomerService customerService;
    @Resource
    private CrmCustomerPoolConfigService customerPoolConfigService;

    @Resource
    private DeptApi deptApi;
    @Resource
    private AdminUserApi adminUserApi;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.followup.CrmFollowUpRecordMapper followUpRecordMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper crmTagMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper crmCustomerNatureMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cn.iocoder.yudao.module.crm.service.customer.CrmCustomerLatestMessageProvider latestMessageProvider;

    @PostMapping("/create")
    @Operation(summary = "创建客户")
    @PreAuthorize("@ss.hasPermission('crm:customer:create')")
    public CommonResult<Long> createCustomer(@Valid @RequestBody CrmCustomerSaveReqVO createReqVO) {
        return success(customerService.createCustomer(createReqVO, getLoginUserId()));
    }

    @PutMapping("/update")
    @Operation(summary = "更新客户")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> updateCustomer(@Valid @RequestBody CrmCustomerSaveReqVO updateReqVO) {
        customerService.updateCustomer(updateReqVO);
        return success(true);
    }

    @PutMapping("/update-starred")
    @Operation(summary = "设置 / 取消特别关注")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<Boolean> updateCustomerStarred(@RequestParam("id") Long id,
                                                       @RequestParam("starred") Boolean starred) {
        customerService.updateCustomerStarred(id, starred);
        return success(true);
    }

    @PutMapping("/update-stage")
    @Operation(summary = "修改客户阶段，并记一条跟进记录")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> updateCustomerStage(@RequestParam("id") Long id, @RequestParam("stage") Integer stage) {
        customerService.updateCustomerStage(id, stage);
        return success(true);
    }

    public record TagsReq(Long id, List<Long> tagIds, Long groupId) {
    }

    @PutMapping("/update-tags")
    @Operation(summary = "修改客户的标签和分组（会话页右侧直接改）")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> updateCustomerTags(@RequestBody TagsReq req) {
        customerService.updateCustomerTags(req.id(), req.tagIds(), req.groupId());
        return success(true);
    }

    @GetMapping("/stage-stats")
    @Operation(summary = "各阶段的客户数（我能看到的客户）")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<java.util.Map<Integer, Long>> stageStats(
            @RequestParam(value = "keyword", required = false) String keyword) {
        return success(customerService.getStageStats(getLoginUserId(), keyword));
    }

    @PutMapping("/update-deal-status")
    @Operation(summary = "更新客户的成交状态")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    @Parameters({
            @Parameter(name = "id", description = "客户编号", required = true),
            @Parameter(name = "dealStatus", description = "成交状态", required = true)
    })
    public CommonResult<Boolean> updateCustomerDealStatus(@RequestParam("id") Long id,
                                                          @RequestParam("dealStatus") Boolean dealStatus) {
        customerService.updateCustomerDealStatus(id, dealStatus);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除客户")
    @Parameter(name = "id", description = "客户编号", required = true)
    @PreAuthorize("@ss.hasPermission('crm:customer:delete')")
    public CommonResult<Boolean> deleteCustomer(@RequestParam("id") Long id) {
        customerService.deleteCustomer(id);
        return success(true);
    }

    @GetMapping("/get")
    @Operation(summary = "获得客户")
    @Parameter(name = "id", description = "编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<CrmCustomerRespVO> getCustomer(@RequestParam("id") Long id) {
        // 1. 获取客户
        CrmCustomerDO customer = customerService.getCustomer(id);
        // 2. 拼接数据
        return success(buildCustomerDetail(customer));
    }

    public CrmCustomerRespVO buildCustomerDetail(CrmCustomerDO customer) {
        if (customer == null) {
            return null;
        }
        return buildCustomerDetailList(singletonList(customer)).get(0);
    }

    @GetMapping("/page")
    @Operation(summary = "获得客户分页")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<PageResult<CrmCustomerRespVO>> getCustomerPage(@Valid CrmCustomerPageReqVO pageVO) {
        // 1. 查询客户分页
        PageResult<CrmCustomerDO> pageResult = customerService.getCustomerPage(pageVO, getLoginUserId());
        if (CollUtil.isEmpty(pageResult.getList())) {
            return success(PageResult.empty(pageResult.getTotal()));
        }
        // 2. 拼接数据
        return success(new PageResult<>(buildCustomerDetailList(pageResult.getList()), pageResult.getTotal()));
    }

    @GetMapping("/pipeline-stats")
    @Operation(summary = "获得客户管道统计（工作台）")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<CrmCustomerPipelineStatsRespVO> getPipelineStats(CrmCustomerPageReqVO reqVO) {
        // 注意：不校验 pageNo/pageSize（统计忽略分页参数，传任意值都不影响结果）
        return success(customerService.getPipelineStats(reqVO, getLoginUserId()));
    }

    @PostMapping("/check-duplicate")
    @Operation(summary = "客户查重提示（不阻断保存）")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<List<CrmCustomerDuplicateCheckRespVO>> checkDuplicate(@Valid @RequestBody CrmCustomerDuplicateCheckReqVO reqVO) {
        Long loginUserId = getLoginUserId();
        // 1. 查重口径与保存一致（租户全库，含公海/其他同事）。命中结果可能包含当前登录人无权查看的客户
        List<CrmCustomerDO> list = customerService.checkDuplicateCustomers(reqVO, loginUserId);
        if (CollUtil.isEmpty(list)) {
            return success(java.util.Collections.emptyList());
        }
        // 2. 隐私控制：管理员 / 本人负责 / 公海（无负责人）可返回真实字段；其他同事负责的客户必须脱敏，
        //    不返回客户编号、公司、联系方式、负责人等字段，只提示「已有客户（其他同事负责）」。
        boolean admin = CrmPermissionUtils.isCrmAdmin();
        Set<Long> ownerIds = list.stream()
                .filter(hit -> canRevealDuplicate(admin, hit, loginUserId))
                .map(CrmCustomerDO::getOwnerUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        // 只为可展示真实字段的命中解析负责人昵称（避免为无权查看的客户额外查询/泄露负责人信息）
        Map<Long, AdminUserRespDTO> userMap = ownerIds.isEmpty() ? Map.of() : adminUserApi.getUserMap(ownerIds);
        List<CrmCustomerDuplicateCheckRespVO> result = new ArrayList<>(list.size());
        for (CrmCustomerDO hit : list) {
            if (!canRevealDuplicate(admin, hit, loginUserId)) {
                result.add(new CrmCustomerDuplicateCheckRespVO()
                        .setName("已有客户（其他同事负责）")
                        .setMasked(true));
                continue;
            }
            CrmCustomerDuplicateCheckRespVO vo = BeanUtils.toBean(hit, CrmCustomerDuplicateCheckRespVO.class);
            AdminUserRespDTO owner = vo.getOwnerUserId() == null ? null : userMap.get(vo.getOwnerUserId());
            if (owner != null) {
                vo.setOwnerUserName(owner.getNickname());
            }
            vo.setMasked(false);
            result.add(vo);
        }
        return success(result);
    }

    /** 查重命中是否可向当前登录人展示真实字段：管理员 / 本人负责 / 公海客户（无负责人） */
    private static boolean canRevealDuplicate(boolean admin, CrmCustomerDO hit, Long loginUserId) {
        return admin || hit.getOwnerUserId() == null || Objects.equals(hit.getOwnerUserId(), loginUserId);
    }

    public List<CrmCustomerRespVO> buildCustomerDetailList(List<CrmCustomerDO> list) {
        if (CollUtil.isEmpty(list)) {
            return java.util.Collections.emptyList();
        }
        // 1.1 获取创建人、负责人列表
        Map<Long, AdminUserRespDTO> userMap = adminUserApi.getUserMap(convertSetByFlatMap(list,
                contact -> Stream.of(NumberUtils.parseLong(contact.getCreator()), contact.getOwnerUserId())));
        Map<Long, DeptRespDTO> deptMap = deptApi.getDeptMap(convertSet(userMap.values(), AdminUserRespDTO::getDeptId));
        // 1.2 获取距离进入公海的时间
        Map<Long, Long> poolDayMap = getPoolDayMap(list);
        // 2. 转换成 VO
        List<CrmCustomerRespVO> result = BeanUtils.toBean(list, CrmCustomerRespVO.class, customerVO -> {
            customerVO.setAreaName(AreaUtils.format(customerVO.getAreaId()));
            // 2.1 设置创建人、负责人名称
            MapUtils.findAndThen(userMap, NumberUtils.parseLong(customerVO.getCreator()),
                    user -> customerVO.setCreatorName(user.getNickname()));
            MapUtils.findAndThen(userMap, customerVO.getOwnerUserId(), user -> {
                customerVO.setOwnerUserName(user.getNickname());
                MapUtils.findAndThen(deptMap, user.getDeptId(), dept -> customerVO.setOwnerUserDeptName(dept.getName()));
            });
            // 2.2 设置距离进入公海的时间
            if (customerVO.getOwnerUserId() != null) {
                customerVO.setPoolDay(poolDayMap.get(customerVO.getId()));
            }
        });
        // 2.3 批量补「最新一条跟进小记」（列表展示用，一次查询取每个客户最新一条）
        fillLatestFollowUps(result);
        // 2.4 批量补「最新信息」（最新一条聊天/来信内容，独立于需求产品和跟进小记）
        fillLatestMessages(result);
        return result;
    }

    /** 客户列表「跟进小记」列：批量取每个客户最新一条跟进记录（含跟进时间与跟进人） */
    private void fillLatestFollowUps(List<CrmCustomerRespVO> customers) {
        if (CollUtil.isEmpty(customers)) {
            return;
        }
        List<Long> ids = customers.stream().map(CrmCustomerRespVO::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        List<cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO> records =
                followUpRecordMapper.selectList(new cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX<
                        cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO>()
                        .eq(cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO::getBizType,
                                cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum.CRM_CUSTOMER.getType())
                        .in(cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO::getBizId, ids)
                        .orderByDesc(cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO::getId));
        Map<Long, cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO> latest = new LinkedHashMap<>();
        if (CollUtil.isNotEmpty(records)) {
            for (cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO r : records) {
                latest.putIfAbsent(r.getBizId(), r);
            }
        }
        if (latest.isEmpty()) {
            return;
        }
        // 跟进人昵称（creator 为用户编号字符串；系统自动记录可能为空）
        java.util.Set<Long> creatorIds = latest.values().stream()
                .map(r -> NumberUtils.parseLong(r.getCreator()))
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, AdminUserRespDTO> followUsers = creatorIds.isEmpty() ? Map.of() : adminUserApi.getUserMap(creatorIds);
        for (CrmCustomerRespVO vo : customers) {
            cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO r = latest.get(vo.getId());
            if (r == null) {
                continue;
            }
            vo.setLatestFollowUpContent(r.getContent());
            vo.setLatestFollowUpTime(r.getCreateTime());
            Long uid = NumberUtils.parseLong(r.getCreator());
            vo.setLatestFollowUpCreator(uid == null ? "系统" : followUsers.getOrDefault(uid, null) == null
                    ? "系统" : followUsers.get(uid).getNickname());
        }
    }

    /** 客户列表「最新信息」列：批量取每个客户最新一条聊天/来信内容（不与需求产品、跟进小记混淆） */
    private void fillLatestMessages(List<CrmCustomerRespVO> customers) {
        if (CollUtil.isEmpty(customers)) {
            return;
        }
        List<Long> ids = customers.stream().map(CrmCustomerRespVO::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, cn.iocoder.yudao.module.crm.service.customer.CrmCustomerLatestMessageProvider.LatestMessage> latestMap =
                latestMessageProvider == null ? Map.of() : latestMessageProvider.getLatestMessages(ids);
        for (CrmCustomerRespVO vo : customers) {
            cn.iocoder.yudao.module.crm.service.customer.CrmCustomerLatestMessageProvider.LatestMessage msg =
                    latestMap.get(vo.getId());
            if (msg != null && cn.hutool.core.util.StrUtil.isNotBlank(msg.content())) {
                vo.setLatestMessageContent(msg.content());
                vo.setLatestMessageTime(msg.time());
                vo.setLatestMessageChannel(msg.channel());
                continue;
            }
            // 兜底：若历史聊天进线客户尚未在会话表回填 customer_id，且 contactLastContent 不是人工跟进小记，则兜底展示
            if (cn.hutool.core.util.StrUtil.isNotBlank(vo.getContactLastContent())
                    && isChatOrMailSource(vo.getSource())
                    && !java.util.Objects.equals(vo.getContactLastContent().trim(),
                            cn.hutool.core.util.StrUtil.trim(vo.getLatestFollowUpContent()))) {
                vo.setLatestMessageContent(vo.getContactLastContent().trim());
                vo.setLatestMessageTime(vo.getContactLastTime());
            }
        }
    }

    private static boolean isChatOrMailSource(Integer source) {
        if (source == null) {
            return false;
        }
        return source == 10 || source == 11 || source == 15 || source == 16
                || source == 17 || source == 18 || source == 19;
    }

    @PostMapping("/import-failure-excel")
    @Operation(summary = "导出客户导入失败明细 Excel")
    @PreAuthorize("@ss.hasPermission('crm:customer:import')")
    @ApiAccessLog(operateType = EXPORT)
    public void exportImportFailureExcel(@RequestBody List<CrmCustomerImportFailureVO> rows,
                                         HttpServletResponse response) throws IOException {
        List<CrmCustomerImportFailureVO> list = rows == null ? List.of() : rows;
        ExcelUtils.write(response, "客户导入失败明细.xlsx", "失败明细", CrmCustomerImportFailureVO.class, list);
    }

    @GetMapping("/put-pool-remind-page")
    @Operation(summary = "获得待进入公海客户分页")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<PageResult<CrmCustomerRespVO>> getPutPoolRemindCustomerPage(@Valid CrmCustomerPageReqVO pageVO) {
        // 1. 查询客户分页
        PageResult<CrmCustomerDO> pageResult = customerService.getPutPoolRemindCustomerPage(pageVO, getLoginUserId());
        // 2. 拼接数据
        return success(new PageResult<>(buildCustomerDetailList(pageResult.getList()), pageResult.getTotal()));
    }

    @GetMapping("/put-pool-remind-count")
    @Operation(summary = "获得待进入公海客户数量")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<Long> getPutPoolRemindCustomerCount() {
        return success(customerService.getPutPoolRemindCustomerCount(getLoginUserId()));
    }

    @GetMapping("/today-contact-count")
    @Operation(summary = "获得今日需联系客户数量")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<Long> getTodayContactCustomerCount() {
        return success(customerService.getTodayContactCustomerCount(getLoginUserId()));
    }

    @GetMapping("/follow-count")
    @Operation(summary = "获得分配给我、待跟进的线索数量的客户数量")
    @PreAuthorize("@ss.hasPermission('crm:customer:query')")
    public CommonResult<Long> getFollowCustomerCount() {
        return success(customerService.getFollowCustomerCount(getLoginUserId()));
    }

    /**
     * 获取距离进入公海的时间 Map
     *
     * @param list 客户列表
     * @return key 客户编号, value 距离进入公海的时间
     */
    private Map<Long, Long> getPoolDayMap(List<CrmCustomerDO> list) {
        CrmCustomerPoolConfigDO poolConfig = customerPoolConfigService.getCustomerPoolConfig();
        if (poolConfig == null || !poolConfig.getEnabled()) {
            return MapUtil.empty();
        }
        list = CollectionUtils.filterList(list, customer -> {
            // 特殊：如果没负责人，则说明已经在公海，不用计算
            if (customer.getOwnerUserId() == null) {
                return false;
            }
            // 已成交 or 已锁定，不进入公海
            return !customer.getDealStatus() && !customer.getLockStatus();
        });
        return convertMap(list, CrmCustomerDO::getId, customer -> {
            // 1.1 未成交放入公海天数
            long dealExpireDay = poolConfig.getDealExpireDays() - LocalDateTimeUtils.between(customer.getOwnerTime());
            // 1.2 未跟进放入公海天数
            LocalDateTime lastTime = customer.getOwnerTime();
            if (customer.getContactLastTime() != null && customer.getContactLastTime().isAfter(lastTime)) {
                lastTime = customer.getContactLastTime();
            }
            long contactExpireDay = poolConfig.getContactExpireDays() - LocalDateTimeUtils.between(lastTime);
            // 2. 返回最小的天数
            long poolDay = Math.min(dealExpireDay, contactExpireDay);
            return poolDay > 0 ? poolDay : 0;
        });
    }

    @GetMapping(value = "/simple-list")
    @Operation(summary = "获取客户精简信息列表", description = "只包含有读权限的客户，主要用于前端的下拉选项")
    public CommonResult<List<CrmCustomerRespVO>> getCustomerSimpleList() {
        CrmCustomerPageReqVO reqVO = new CrmCustomerPageReqVO();
        reqVO.setPageSize(PAGE_SIZE_NONE); // 不分页
        List<CrmCustomerDO> list = customerService.getCustomerPage(reqVO, getLoginUserId()).getList();
        return success(convertList(list, customer -> // 只返回 id、name 精简字段
                new CrmCustomerRespVO().setId(customer.getId()).setName(customer.getName())));
    }

    @GetMapping("/export-excel")
    @Operation(summary = "导出客户 Excel")
    @PreAuthorize("@ss.hasPermission('crm:customer:export')")
    @ApiAccessLog(operateType = EXPORT)
    public void exportCustomerExcel(@Valid CrmCustomerPageReqVO pageVO,
                                    HttpServletResponse response) throws IOException {
        pageVO.setPageSize(PAGE_SIZE_NONE); // 不分页
        List<CrmCustomerDO> list = customerService.getCustomerPage(pageVO, getLoginUserId()).getList();
        List<CrmCustomerImportExcelVO> exportRows = buildCustomerExportRows(list);
        // 导出与导入模板严格对齐的标准 Excel（含客户标签、客户性质与字典下拉）
        ExcelUtils.write(response, "客户列表.xlsx", "客户列表", CrmCustomerImportExcelVO.class, exportRows);
    }

    /**
     * 导出轻量装配：只补齐导出列真正需要的字段（负责人昵称、标签名、客户性质名），
     * 不再做全量最新跟进/最新消息/部门/公海天数等页面展示用的重查询，支撑 1 万行同步导出。
     * 导出列/表头/顺序完全沿用 {@link CrmCustomerImportExcelVO}，未做任何增删。
     */
    private List<CrmCustomerImportExcelVO> buildCustomerExportRows(List<CrmCustomerDO> list) {
        if (CollUtil.isEmpty(list)) {
            return new java.util.ArrayList<>();
        }
        java.util.Set<Long> ownerIds = list.stream().map(CrmCustomerDO::getOwnerUserId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        Map<Long, AdminUserRespDTO> userMap = ownerIds.isEmpty() ? Map.of() : adminUserApi.getUserMap(ownerIds);
        Map<Long, String> tagNameMap = crmTagMapper.selectListOrdered().stream()
                .collect(java.util.stream.Collectors.toMap(
                        cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO::getId,
                        cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO::getName, (a, b) -> a));
        Map<Long, String> natureNameMap = crmCustomerNatureMapper.selectListOrdered().stream()
                .collect(java.util.stream.Collectors.toMap(
                        cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO::getId,
                        cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO::getName, (a, b) -> a));
        List<CrmCustomerImportExcelVO> exportRows = new java.util.ArrayList<>(list.size());
        for (CrmCustomerDO customer : list) {
            CrmCustomerImportExcelVO row = BeanUtils.toBean(customer, CrmCustomerImportExcelVO.class);
            AdminUserRespDTO owner = customer.getOwnerUserId() == null ? null : userMap.get(customer.getOwnerUserId());
            row.setOwnerUserName(owner == null ? null : owner.getNickname());
            if (CollUtil.isNotEmpty(customer.getTagIds())) {
                row.setTagNames(customer.getTagIds().stream()
                        .map(tagNameMap::get)
                        .filter(cn.hutool.core.util.StrUtil::isNotBlank)
                        .collect(java.util.stream.Collectors.joining(",")));
            }
            if (customer.getNatureId() != null) {
                row.setNatureName(natureNameMap.get(customer.getNatureId()));
            }
            exportRows.add(row);
        }
        return exportRows;
    }

    @GetMapping("/get-import-template")
    @Operation(summary = "获得导入客户模板")
    public void importTemplate(HttpServletResponse response) throws IOException {
        // 手动创建外贸示例行（与标准模板完全一致，可直接删除示例后填入真实客户）
        List<CrmCustomerImportExcelVO> list = singletonList(
                CrmCustomerImportExcelVO.builder()
                        .name("John Smith（示例，导入前可删除）")
                        .mobile("+14155550100")
                        .telephone("")
                        .qq("")
                        .wechat("")
                        .email("john@acme-trading.example")
                        .areaId(null)
                        .detailAddress("120 Market St, San Francisco")
                        .industryId(1)
                        .level(1)
                        .source(1)
                        .demandProduct("生发帽-T1、红光面罩-AM9")
                        .ownerUserName("")
                        .remark("首次询盘，关注 CE/FDA 认证与交期")
                        .contactLastContent("已发产品目录和 FOB 报价单")
                        .formSource("独立站询盘表单")
                        .companyName("Acme Trading LLC")
                        .countryCode("US")
                        .website("https://acme-trading.example")
                        .whatsapp("+14155550100")
                        .tagNames("重点跟进,欧美大客")
                        .natureName("批发商")
                        .build()
        );
        // 输出
        ExcelUtils.write(response, "客户导入模板.xlsx", "客户列表", CrmCustomerImportExcelVO.class, list);
    }

    @PostMapping("/import")
    @Operation(summary = "导入客户")
    @PreAuthorize("@ss.hasPermission('crm:customer:import')")
    public CommonResult<CrmCustomerImportRespVO> importExcel(@Valid CrmCustomerImportReqVO importReqVO)
            throws Exception {
        List<CrmCustomerImportExcelVO> list = ExcelUtils.read(importReqVO.getFile(), CrmCustomerImportExcelVO.class);
        return success(customerService.importCustomerList(list, importReqVO));
    }

    @PutMapping("/transfer")
    @Operation(summary = "转移客户")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> transferCustomer(@Valid @RequestBody CrmCustomerTransferReqVO reqVO) {
        customerService.transferCustomer(reqVO, getLoginUserId());
        return success(true);
    }

    @PutMapping("/lock")
    @Operation(summary = "锁定/解锁客户")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> lockCustomer(@Valid @RequestBody CrmCustomerLockReqVO lockReqVO) {
        customerService.lockCustomer(lockReqVO, getLoginUserId());
        return success(true);
    }

    // ==================== 公海相关操作 ====================

    @PutMapping("/put-pool")
    @Operation(summary = "数据放入公海")
    @Parameter(name = "id", description = "客户编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('crm:customer:update')")
    public CommonResult<Boolean> putCustomerPool(@RequestParam("id") Long id) {
        customerService.putCustomerPool(id);
        return success(true);
    }

    @PutMapping("/receive")
    @Operation(summary = "领取公海客户")
    @Parameter(name = "ids", description = "编号数组", required = true, example = "1,2,3")
    @PreAuthorize("@ss.hasPermission('crm:customer:receive')")
    public CommonResult<Boolean> receiveCustomer(@RequestParam(value = "ids") List<Long> ids) {
        customerService.receiveCustomer(ids, getLoginUserId(), Boolean.TRUE);
        return success(true);
    }

    @PutMapping("/distribute")
    @Operation(summary = "分配公海给对应负责人")
    @PreAuthorize("@ss.hasPermission('crm:customer:distribute')")
    public CommonResult<Boolean> distributeCustomer(@Valid @RequestBody CrmCustomerDistributeReqVO distributeReqVO) {
        customerService.receiveCustomer(distributeReqVO.getIds(), distributeReqVO.getOwnerUserId(), Boolean.FALSE);
        return success(true);
    }

}
