package cn.iocoder.yudao.module.crm.service.customer;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.extra.spring.SpringUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.module.crm.controller.admin.business.vo.business.CrmBusinessTransferReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.contact.vo.CrmContactTransferReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.contract.vo.contract.CrmContractTransferReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.*;
import cn.iocoder.yudao.module.crm.dal.dataobject.business.CrmBusinessDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.contact.CrmContactDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerLimitConfigDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerPoolConfigDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.enums.common.CrmSceneTypeEnum;
import cn.iocoder.yudao.module.crm.enums.permission.CrmPermissionLevelEnum;
import cn.iocoder.yudao.module.crm.framework.permission.core.annotations.CrmPermission;
import cn.iocoder.yudao.module.crm.service.business.CrmBusinessService;
import cn.iocoder.yudao.module.crm.service.contact.CrmContactService;
import cn.iocoder.yudao.module.crm.service.contract.CrmContractService;
import cn.iocoder.yudao.module.crm.service.customer.bo.CrmCustomerCreateReqBO;
import cn.iocoder.yudao.module.crm.service.permission.CrmOwnerRecordService;
import cn.iocoder.yudao.module.crm.service.permission.CrmPermissionService;
import cn.iocoder.yudao.module.crm.service.permission.bo.CrmOwnerRecordCreateReqBO;
import cn.iocoder.yudao.module.crm.service.permission.bo.CrmPermissionCreateReqBO;
import cn.iocoder.yudao.module.crm.service.permission.bo.CrmPermissionTransferReqBO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.mzt.logapi.context.LogRecordContext;
import com.mzt.logapi.service.impl.DiffParseFunction;
import com.mzt.logapi.starter.annotation.LogRecord;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.filterList;
import static cn.iocoder.yudao.module.crm.enums.ErrorCodeConstants.*;
import static cn.iocoder.yudao.module.crm.enums.LogRecordConstants.*;
import static cn.iocoder.yudao.module.crm.enums.customer.CrmCustomerLimitConfigTypeEnum.CUSTOMER_LOCK_LIMIT;
import static cn.iocoder.yudao.module.crm.enums.customer.CrmCustomerLimitConfigTypeEnum.CUSTOMER_OWNER_LIMIT;
import static java.util.Collections.singletonList;

/**
 * 客户 Service 实现类
 *
 * @author Wanwan
 */
@Service
@Slf4j
@Validated
public class CrmCustomerServiceImpl implements CrmCustomerService {

    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
    @Resource
    private CrmOwnerRecordService ownerRecordService;

    @Resource
    private CrmPermissionService permissionService;
    @Resource
    private CrmCustomerLimitConfigService customerLimitConfigService;
    @Resource
    @Lazy
    private CrmCustomerPoolConfigService customerPoolConfigService;
    @Resource
    @Lazy
    private CrmContactService contactService;
    @Resource
    @Lazy
    private CrmBusinessService businessService;
    @Resource
    @Lazy
    private CrmContractService contractService;

    @Resource
    private AdminUserApi adminUserApi;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.followup.CrmFollowUpRecordMapper followUpRecordMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper crmTagMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper crmCustomerNatureMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.service.demandproduct.CrmDemandProductService demandProductService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_CREATE_SUB_TYPE, bizNo = "{{#customer.id}}",
            success = CRM_CUSTOMER_CREATE_SUCCESS)
    public Long createCustomer(CrmCustomerSaveReqVO createReqVO, Long userId) {
        createReqVO.setId(null);
        // 1. 校验拥有客户是否到达上限（实际负责人为当前创建人 userId）
        validateCustomerExceedOwnerLimit(userId, 1);

        // 2. 插入客户（先规范化并按租户全库查重，防止手动新建或重复点击产生重复客户）
        CrmCustomerDO customer = initCustomer(createReqVO, userId);
        // 只接受当前仍存在的标签 / 性质，避免旧表单把已删除编号写成悬挂引用
        if (createReqVO.getTagIds() != null) {
            customer.setTagIds(sanitizeTagIdsForSave(createReqVO.getTagIds()));
        }
        customer.setNatureId(sanitizeNatureIdForSave(customer.getNatureId()));
        normalizeCustomerContacts(customer);
        validateNoDuplicateCustomer(customer);
        if (createReqVO.getDemandProductIds() != null) {
            List<Long> cleanIds = createReqVO.getDemandProductIds().stream().filter(Objects::nonNull).distinct().toList();
            validateDemandProductIds(cleanIds);
            customer.setDemandProductIds(cleanIds);
            customer.setDemandProduct(demandProductService.formatDisplayNames(cleanIds));
        }
        customerMapper.insert(customer);

        // 3. 创建数据权限
        permissionService.createPermission(new CrmPermissionCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                .setBizId(customer.getId()).setUserId(userId).setLevel(CrmPermissionLevelEnum.OWNER.getLevel())); // 设置当前操作的人为负责人

        // 4. 记录操作日志上下文
        LogRecordContext.putVariable("customer", customer);
        return customer.getId();
    }

    /**
     * 初始化客户的通用字段
     *
     * @param customer    客户信息
     * @param ownerUserId 负责人编号
     * @return 客户信息 DO
     */
    /** 需求产品编号必须真实存在（防止前端传任意 ID 关联到不存在/别的租户的产品） */
    private void validateDemandProductIds(List<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return;
        }
        if (demandProductService.resolveNames(ids).size() != ids.size()) {
            throw new ServiceException(400, "需求产品不存在或已删除，请重新选择");
        }
    }

    private static CrmCustomerDO initCustomer(Object customer, Long ownerUserId) {
        CrmCustomerDO customerDO = BeanUtils.toBean(customer, CrmCustomerDO.class).setOwnerUserId(ownerUserId)
                .setOwnerTime(LocalDateTime.now());
        // 新建（手动新建 / 线索转客户 / 导入 / 进线自动建档）统一从 remark 的 [商务黑板] 同步派生列
        CrmDealBoardCodec.applyTo(customerDO);
        return customerDO;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_UPDATE_SUB_TYPE, bizNo = "{{#updateReqVO.id}}",
            success = CRM_CUSTOMER_UPDATE_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#updateReqVO.id", level = CrmPermissionLevelEnum.WRITE)
    public void updateCustomer(CrmCustomerSaveReqVO updateReqVO) {
        Assert.notNull(updateReqVO.getId(), "客户编号不能为空");
        updateReqVO.setOwnerUserId(null);  // 更新的时候，要把 updateReqVO 负责人设置为空，避免修改
        updateReqVO.setCreateTime(null);   // 更新不修改创建时间
        // 1. 校验存在
        CrmCustomerDO oldCustomer = validateCustomerExists(updateReqVO.getId());
        // 1.1 编辑保存同样校验重复：仅当姓名/公司、电话、邮箱确实发生变化时才按对应字段查重（并排除自己），
        //     避免只改备注/标签等被历史重复数据误伤；新建时的重复校验逻辑保持不变。
        validateNoDuplicateOnUpdate(updateReqVO, oldCustomer);

        // 2. 更新客户
        // 2.1 标签 / 性质兜底清洗：旧页面或并发场景可能带着已删除的编号保存，
        //     这里只认可当前有效的标签/性质，防止写回悬挂引用；tagIds=null 表示本次不更新，仍由 MyBatis-Plus 保持原值。
        Long requestedNatureId = updateReqVO.getNatureId();
        boolean clearNature = false;
        if (requestedNatureId != null) {
            if (requestedNatureId <= 0) {
                clearNature = true;
            } else {
                Long validNatureId = sanitizeNatureIdForSave(requestedNatureId);
                if (validNatureId == null) {
                    log.warn("[updateCustomer][客户({}) 提交的性质({})不存在或已删除，按清空处理]",
                            updateReqVO.getId(), requestedNatureId);
                    clearNature = true;
                }
            }
        }
        CrmCustomerDO updateObj = BeanUtils.toBean(updateReqVO, CrmCustomerDO.class);
        if (clearNature) {
            updateObj.setNatureId(null);
        }
        if (updateReqVO.getTagIds() != null) {
            updateObj.setTagIds(sanitizeTagIdsForSave(updateReqVO.getTagIds()));
        }
        if (updateReqVO.getDemandProductIds() != null) {
            List<Long> cleanIds = updateReqVO.getDemandProductIds().stream().filter(Objects::nonNull).distinct().toList();
            if (!cleanIds.isEmpty()) {
                validateDemandProductIds(cleanIds);
                updateObj.setDemandProductIds(cleanIds);
                updateObj.setDemandProduct(demandProductService.formatDisplayNames(cleanIds));
            } else if (CollUtil.isNotEmpty(oldCustomer.getDemandProductIds())) {
                // 客户此前已有结构化产品 ID，用户全部移除时同步清空
                updateObj.setDemandProductIds(cleanIds);
                updateObj.setDemandProduct("");
            } else {
                // 历史纯文本需求产品客户在未选新 ID 时，保留原 demandProduct 文本不被误清空
                updateObj.setDemandProductIds(null);
            }
        }
        customerMapper.updateById(updateObj);
        // 同步 remark 派生列：即使本次没传 remark，也按最终生效的 remark 校准；
        // 清空 remark 或黑板字段消失时显式把旧列重置为 false / null（updateById 会忽略 null）
        String effectiveRemark = updateReqVO.getRemark() != null ? updateReqVO.getRemark() : oldCustomer.getRemark();
        customerMapper.syncDealBoardColumns(updateReqVO.getId(), effectiveRemark);
        if (oldCustomer.getContactNextTime() != null && updateReqVO.getContactNextTime() == null) {
            customerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CrmCustomerDO>()
                    .eq(CrmCustomerDO::getId, updateReqVO.getId())
                    .set(CrmCustomerDO::getContactNextTime, null));
        }
        if (oldCustomer.getLevel() != null && updateReqVO.getLevel() == null) {
            customerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CrmCustomerDO>()
                    .eq(CrmCustomerDO::getId, updateReqVO.getId())
                    .set(CrmCustomerDO::getLevel, null));
        }
        if (clearNature && oldCustomer.getNatureId() != null) {
            customerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CrmCustomerDO>()
                    .eq(CrmCustomerDO::getId, updateReqVO.getId())
                    .set(CrmCustomerDO::getNatureId, null));
        }

        // 3. 记录操作日志上下文
        updateReqVO.setOwnerUserId(oldCustomer.getOwnerUserId()); // 避免操作日志出现“删除负责人”的情况
        LogRecordContext.putVariable(DiffParseFunction.OLD_OBJECT, BeanUtils.toBean(oldCustomer, CrmCustomerSaveReqVO.class));
        LogRecordContext.putVariable("customerName", oldCustomer.getName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.WRITE)
    public void updateCustomerStage(Long id, Integer stage) {
        CrmCustomerDO old = validateCustomerExists(id);
        if (stage == null || cn.hutool.core.util.StrUtil.isBlank(stageLabel(stage))) {
            throw exception(cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST);
        }
        if (java.util.Objects.equals(old.getStage(), stage)) {
            return;
        }
        customerMapper.updateById(new CrmCustomerDO().setId(id).setStage(stage));
        String from = old.getStage() == null ? "未设置" : cn.hutool.core.util.StrUtil.blankToDefault(stageLabel(old.getStage()), "未设置");
        followUpRecordMapper.insert(new cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO()
                .setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType()).setBizId(id)
                .setContent("客户阶段：" + from + " → " + stageLabel(stage))
                .setPicUrls(new java.util.ArrayList<>()).setFileUrls(new java.util.ArrayList<>())
                .setBusinessIds(new java.util.ArrayList<>()).setContactIds(new java.util.ArrayList<>()));
    }

    @Override
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.READ)
    public CrmCustomerDO validateCustomerReadable(Long id) {
        return validateCustomerExists(id);
    }

    @Override
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.WRITE)
    public void updateCustomerTags(Long id, java.util.List<Long> tagIds, Long groupId) {
        validateCustomerExists(id);
        java.util.List<Long> tags = sanitizeTagIdsForSave(tagIds);
        if (tags == null) {
            tags = new java.util.ArrayList<>();
        }
        customerMapper.updateById(new CrmCustomerDO().setId(id).setTagIds(tags));
        customerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CrmCustomerDO>()
                .set(CrmCustomerDO::getGroupId, groupId).eq(CrmCustomerDO::getId, id));
    }

    private static String stageLabel(Integer stage) {
        return cn.iocoder.yudao.framework.dict.core.DictFrameworkUtils.parseDictDataLabel("crm_customer_stage", stage);
    }

    @Override
    public java.util.Map<Integer, Long> getStageStats(Long userId, String keyword) {
        // 与「客户列表」的范围一致（列表不按负责人过滤），按阶段分组计数；
        // 列表按 name 模糊匹配名称 + 公司名，这里跟随同样的关键词，保证「全部 / 各阶段」数字口径一致
        com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CrmCustomerDO> wrapper =
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CrmCustomerDO>()
                        .select("stage", "COUNT(*) AS cnt")
                        .isNotNull("owner_user_id")
                        .groupBy("stage");
        if (!cn.iocoder.yudao.module.crm.util.CrmPermissionUtils.isCrmAdmin() && userId != null) {
            wrapper.eq("owner_user_id", userId);
        }
        if (cn.hutool.core.util.StrUtil.isNotBlank(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like("name", kw).or().like("company_name", kw));
        }
        java.util.Map<Integer, Long> out = new java.util.LinkedHashMap<>();
        for (java.util.Map<String, Object> row : customerMapper.selectMaps(wrapper)) {
            Object st = row.get("stage");
            Object cnt = row.get("cnt");
            out.put(st == null ? 0 : ((Number) st).intValue(), cnt == null ? 0L : ((Number) cnt).longValue());
        }
        return out;
    }

    // ==================== 客户工作台：管道统计 / 查重提示 ====================

    @Override
    public CrmCustomerPipelineStatsRespVO getPipelineStats(CrmCustomerPageReqVO reqVO, Long userId) {
        CrmCustomerPageReqVO req = reqVO == null ? new CrmCustomerPageReqVO() : reqVO;
        LocalDate today = LocalDate.now();

        // 1. scope：仅权限 + sceneType（非公海），忽略 keyword 与所有筛选
        List<CrmCustomerDO> scopeRows = customerMapper.selectJoinList(CrmCustomerDO.class,
                selectPipelineColumns(CrmCustomerQueryBuilder.buildNonPoolScopeQuery(userId, req.getSceneType())));
        // 2. filtered：在 scope 上叠加 keyword 与所有筛选，但始终忽略 stage / archived（活跃与暂缓都统计）
        MPJLambdaWrapperX<CrmCustomerDO> filteredQuery =
                CrmCustomerQueryBuilder.buildNonPoolScopeQuery(userId, req.getSceneType());
        CrmCustomerQueryBuilder.applyKeyword(filteredQuery, req.getKeyword());
        CrmCustomerQueryBuilder.applyFilters(filteredQuery, req, false, false);
        List<CrmCustomerDO> filteredRows = customerMapper.selectJoinList(CrmCustomerDO.class,
                selectPipelineColumns(filteredQuery));

        CrmCustomerPipelineStatsRespVO respVO = new CrmCustomerPipelineStatsRespVO();
        respVO.setScope(aggregatePipelineStats(scopeRows, today));
        respVO.setFiltered(aggregatePipelineStats(filteredRows, today));
        respVO.setFacets(buildPipelineFacets(scopeRows));
        respVO.setScopeOptions(buildScopeOptions(userId));
        return respVO;
    }

    /** 统计只取需要的列，避免把整行大字段（remark / contact_last_content 等）拉回来 */
    private static MPJLambdaWrapperX<CrmCustomerDO> selectPipelineColumns(MPJLambdaWrapperX<CrmCustomerDO> query) {
        query.select(CrmCustomerDO::getStage, CrmCustomerDO::getArchived, CrmCustomerDO::getStarred,
                CrmCustomerDO::getContactNextTime, CrmCustomerDO::getRemindClearedDate,
                CrmCustomerDO::getDealAmount, CrmCustomerDO::getDealCurrency, CrmCustomerDO::getFormSource);
        return query;
    }

    /** 按前端 analyzeCustomerHealth 的 due 口径：未暂缓 + 有下次联系时间 + 非同日已免提醒 + 日期 <= 今天 */
    private static boolean isCustomerDue(CrmCustomerDO row, LocalDate today) {
        if (Boolean.TRUE.equals(row.getArchived()) || row.getContactNextTime() == null) {
            return false;
        }
        LocalDate nextDate = row.getContactNextTime().toLocalDate();
        LocalDate clearedDate = row.getRemindClearedDate();
        if (clearedDate != null && clearedDate.equals(nextDate)) {
            return false;
        }
        return !nextDate.isAfter(today);
    }

    /** 包级可见，便于单测覆盖统计口径（纯内存聚合，不访问 DB） */
    static CrmCustomerPipelineStatsRespVO.Stats aggregatePipelineStats(List<CrmCustomerDO> rows, LocalDate today) {
        CrmCustomerPipelineStatsRespVO.Stats stats = new CrmCustomerPipelineStatsRespVO.Stats();
        if (CollUtil.isEmpty(rows)) {
            return stats;
        }
        long activeTotal = 0;
        long archivedTotal = 0;
        long starredCount = 0;
        long dueCount = 0;
        Map<Integer, Long> stageCounts = new TreeMap<>();
        Map<Integer, Map<String, BigDecimal>> stageAmounts = new TreeMap<>();
        Map<String, BigDecimal> totalAmounts = new TreeMap<>();
        for (CrmCustomerDO row : rows) {
            if (Boolean.TRUE.equals(row.getArchived())) {
                archivedTotal++;
                continue;
            }
            activeTotal++;
            // 前端 getStageMeta 把空阶段按「1 新询盘」兜底；这里同样归到 1，保证 stages 合计 = activeTotal
            int stage = row.getStage() == null ? 1 : row.getStage();
            stageCounts.merge(stage, 1L, Long::sum);
            if (Boolean.TRUE.equals(row.getStarred())) {
                starredCount++;
            }
            if (isCustomerDue(row, today)) {
                dueCount++;
            }
            BigDecimal amount = row.getDealAmount();
            if (amount != null) {
                // 币种为空按 USD（与迁移注释、前端默认币种一致）
                String currency = StrUtil.isBlank(row.getDealCurrency())
                        ? "USD" : row.getDealCurrency().trim().toUpperCase(Locale.ROOT);
                stageAmounts.computeIfAbsent(stage, key -> new TreeMap<>()).merge(currency, amount, BigDecimal::add);
                totalAmounts.merge(currency, amount, BigDecimal::add);
            }
        }
        stats.setActiveTotal(activeTotal);
        stats.setArchivedTotal(archivedTotal);
        stats.setTotal(activeTotal + archivedTotal);
        stageCounts.forEach((stage, count) -> stats.getStages().put(String.valueOf(stage), count));
        stats.getChips().setStarred(starredCount);
        stats.getChips().setDue(dueCount);
        stageAmounts.forEach((stage, byCurrency) -> {
            Map<String, BigDecimal> amounts = new LinkedHashMap<>();
            byCurrency.forEach((currency, amount) -> amounts.put(currency, normalizeAmount(amount)));
            stats.getAmountsByStage().put(String.valueOf(stage), amounts);
        });
        totalAmounts.forEach((currency, amount) -> stats.getAmountsTotal().put(currency, normalizeAmount(amount)));
        return stats;
    }

    /** 金额最多保留 2 位小数；去掉无意义的尾零（避免 123.00 / 科学计数法），空值返回 null */
    private static BigDecimal normalizeAmount(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal scaled = value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return scaled.scale() < 0 ? scaled.setScale(0) : scaled;
    }

    static CrmCustomerPipelineStatsRespVO.Facets buildPipelineFacets(List<CrmCustomerDO> rows) {
        CrmCustomerPipelineStatsRespVO.Facets facets = new CrmCustomerPipelineStatsRespVO.Facets();
        if (CollUtil.isEmpty(rows)) {
            return facets;
        }
        Set<String> sources = new TreeSet<>();
        for (CrmCustomerDO row : rows) {
            if (StrUtil.isNotBlank(row.getFormSource())) {
                sources.add(row.getFormSource().trim());
            }
        }
        List<String> formSources = new ArrayList<>(sources);
        if (formSources.size() > 80) {
            formSources = new ArrayList<>(formSources.subList(0, 80));
        }
        facets.setFormSources(formSources);
        return facets;
    }

    /** 范围按钮可用性：按当前登录用户计算一次，与租户其他用户无关 */
    private CrmCustomerPipelineStatsRespVO.ScopeOptions buildScopeOptions(Long userId) {
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = new CrmCustomerPipelineStatsRespVO.ScopeOptions();
        boolean admin = cn.iocoder.yudao.module.crm.util.CrmPermissionUtils.isCrmAdmin();
        options.setAll(admin);
        // 「下属团队」按钮是否展示取决于实际是否有下属：管理员也可能没有下属（或下属为空），
        // 不能因为管理员身份就直接置为 true，否则点击 sceneType=3 只会得到空列表。
        // 因此包括管理员在内的所有用户都实际查询一次下属列表；异常按无下属处理。
        boolean sub = false;
        List<Long> subordinateUserIds = new ArrayList<>();
        if (userId != null) {
            try {
                List<AdminUserRespDTO> subordinates = adminUserApi.getUserListBySubordinate(userId);
                sub = CollUtil.isNotEmpty(subordinates);
                if (sub) {
                    subordinateUserIds = subordinates.stream().map(AdminUserRespDTO::getId)
                            .filter(Objects::nonNull).distinct().toList();
                }
            } catch (Exception ex) {
                log.warn("[getPipelineStats][查询下属失败，按无下属处理] userId={}", userId, ex);
            }
        }
        options.setSub(sub);
        // 供前端把「负责人筛选」收敛到当前范围可选的人，避免选到范围外的人后列表恒为空
        options.setSubordinateUserIds(subordinateUserIds);
        return options;
    }

    @Override
    public List<CrmCustomerDO> checkDuplicateCustomers(CrmCustomerDuplicateCheckReqVO reqVO, Long userId) {
        if (reqVO == null) {
            return Collections.emptyList();
        }
        // 与保存时 validateNoDuplicateCustomer 完全复用同一套查重判定（租户全库，含公海与其他同事负责的客户）：
        // 1) 名称：findDuplicateCustomerByName（同名且双方公司都填写但不同时不算重复，公司名不单独判重）；
        // 2) 联系电话：findDuplicateCustomerByContact（去 00 前缀、兼容国码/本地号、手机/座机/WhatsApp 交叉）；
        // 3) 邮箱：findDuplicateCustomerByContact（忽略大小写与首尾/零宽空白）。
        // 请求 VO 目前只有 whatsapp，没有 mobile/telephone，因此预检的电话口径只按 whatsapp。
        // userId 仅用于接口兼容：预检结果可能包含其他同事/公海客户，由 Controller 统一脱敏后再返回前端。
        Long excludeId = reqVO.getExcludeId();
        // 隐私：excludeId 会让命中结果“消失”，若允许普通成员排除其他同事负责的客户，
        // 就可借「传入某编号后命中是否消失」探测对方客户编号。只允许管理员 / 本人 / 公海客户使用排除。
        if (excludeId != null) {
            CrmCustomerDO excluded = customerMapper.selectById(excludeId);
            boolean revealable = excluded != null
                    && (cn.iocoder.yudao.module.crm.util.CrmPermissionUtils.isCrmAdmin()
                    || excluded.getOwnerUserId() == null
                    || Objects.equals(excluded.getOwnerUserId(), userId));
            if (!revealable) {
                excludeId = null;
            }
        }
        // 按 name -> whatsapp -> email 顺序合并（与保存时校验顺序一致），按客户编号去重，最多 3 条
        // 传入 excludeId 让 finder 在命中编辑中的客户自己时继续找下一个命中，避免「排除自己后漏报其他重复客户」
        Map<Long, CrmCustomerDO> hits = new LinkedHashMap<>();
        addDuplicateHit(hits, findDuplicateCustomerByNameExcluding(excludeId, reqVO.getName(), reqVO.getCompanyName()), excludeId);
        addDuplicateHit(hits, findDuplicateCustomerByContactExcluding(excludeId, null, reqVO.getWhatsapp()), excludeId);
        addDuplicateHit(hits, findDuplicateCustomerByContactExcluding(excludeId, reqVO.getEmail()), excludeId);
        return hits.values().stream().limit(3).toList();
    }

    /**
     * 合并保存口径的查重命中：空结果忽略、排除当前编辑客户自身、按客户编号去重（保持首次命中顺序）。
     */
    private static void addDuplicateHit(Map<Long, CrmCustomerDO> hits, CrmCustomerDO hit, Long excludeId) {
        if (hit == null || hit.getId() == null || Objects.equals(hit.getId(), excludeId)) {
            return;
        }
        hits.putIfAbsent(hit.getId(), hit);
    }

    @Override
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.READ)
    public void updateCustomerStarred(Long id, Boolean starred) {
        validateCustomerExists(id);
        customerMapper.updateById(new CrmCustomerDO().setId(id).setStarred(starred));
    }

    @Override
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_UPDATE_DEAL_STATUS_SUB_TYPE, bizNo = "{{#id}}",
            success = CRM_CUSTOMER_UPDATE_DEAL_STATUS_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.WRITE)
    public void updateCustomerDealStatus(Long id, Boolean dealStatus) {
        // 1.1 校验存在
        CrmCustomerDO customer = validateCustomerExists(id);
        // 1.2 校验是否重复操作
        if (Objects.equals(customer.getDealStatus(), dealStatus)) {
            throw exception(CUSTOMER_UPDATE_DEAL_STATUS_FAIL);
        }

        // 2. 更新客户的成交状态
        CrmCustomerDO upd = new CrmCustomerDO().setId(id).setDealStatus(dealStatus);
        // 标记成交时，阶段还在成交之前的客户直接推进到「成交」
        if (Boolean.TRUE.equals(dealStatus) && (customer.getStage() == null || customer.getStage() < 5)) {
            upd.setStage(5);
        }
        customerMapper.updateById(upd);

        // 3. 记录操作日志上下文
        LogRecordContext.putVariable("customerName", customer.getName());
        LogRecordContext.putVariable("dealStatus", dealStatus);
    }

    @Override
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_FOLLOW_UP_SUB_TYPE, bizNo = "{{#id}}",
            success = CRM_CUSTOMER_FOLLOW_UP_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.WRITE)
    public void updateCustomerFollowUp(Long id, LocalDateTime contactNextTime, String contactLastContent) {
        // 1.1 校验存在
        CrmCustomerDO customer = validateCustomerExists(id);

        // 2. 更新客户的跟进信息
        customerMapper.updateById(new CrmCustomerDO().setId(id).setFollowUpStatus(true).setContactNextTime(contactNextTime)
                .setContactLastTime(LocalDateTime.now()).setContactLastContent(contactLastContent));

        // 3. 记录操作日志上下文
        LogRecordContext.putVariable("customerName", customer.getName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_DELETE_SUB_TYPE, bizNo = "{{#id}}",
            success = CRM_CUSTOMER_DELETE_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.OWNER)
    public void deleteCustomer(Long id) {
        // 1.1 校验存在
        CrmCustomerDO customer = validateCustomerExists(id);
        // 1.2 检查引用
        validateCustomerReference(id);

        // 2. 删除客户
        customerMapper.deleteById(id);
        // 3. 删除数据权限
        permissionService.deletePermission(CrmBizTypeEnum.CRM_CUSTOMER.getType(), id);

        // 4. 记录操作日志上下文
        LogRecordContext.putVariable("customerName", customer.getName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_TRANSFER_SUB_TYPE, bizNo = "{{#reqVO.id}}",
            success = CRM_CUSTOMER_TRANSFER_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#reqVO.id", level = CrmPermissionLevelEnum.OWNER)
    public void transferCustomer(CrmCustomerTransferReqVO reqVO, Long userId) {
        // 1.1 校验客户是否存在
        CrmCustomerDO customer = validateCustomerExists(reqVO.getId());
        // 1.2 校验拥有客户是否到达上限
        validateCustomerExceedOwnerLimit(reqVO.getNewOwnerUserId(), 1);
        // 2.1 数据权限转移
        permissionService.transferPermission(new CrmPermissionTransferReqBO(userId, CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                reqVO.getId(), reqVO.getNewOwnerUserId(), reqVO.getOldOwnerPermissionLevel()));
        // 2.2 转移后重新设置负责人
        customerMapper.updateById(new CrmCustomerDO().setId(reqVO.getId())
                .setOwnerUserId(reqVO.getNewOwnerUserId()).setOwnerTime(LocalDateTime.now()));

        // 2.3 同时转移（使用客户原负责人查询关联资源，避免管理员代转时查错人）
        if (CollUtil.isNotEmpty(reqVO.getToBizTypes())) {
            Long originalOwnerId = customer.getOwnerUserId() != null ? customer.getOwnerUserId() : userId;
            transfer(reqVO, originalOwnerId);
        }

        // 3. 记录转移日志
        LogRecordContext.putVariable("customer", customer);
    }

    /**
     * 转移客户时，需要额外有【联系人】【商机】【合同】
     *
     * @param reqVO  请求
     * @param userId 用户编号
     */
    private void transfer(CrmCustomerTransferReqVO reqVO, Long userId) {
        if (reqVO.getToBizTypes().contains(CrmBizTypeEnum.CRM_CONTACT.getType())) {
            List<CrmContactDO> contactList = contactService.getContactListByCustomerIdOwnerUserId(reqVO.getId(), userId);
            contactList.forEach(item -> contactService.transferContact(new CrmContactTransferReqVO(item.getId(), reqVO.getNewOwnerUserId(),
                    reqVO.getOldOwnerPermissionLevel()), userId));
        }
        if (reqVO.getToBizTypes().contains(CrmBizTypeEnum.CRM_BUSINESS.getType())) {
            List<CrmBusinessDO> businessList = businessService.getBusinessListByCustomerIdOwnerUserId(reqVO.getId(), userId);
            businessList.forEach(item -> businessService.transferBusiness(new CrmBusinessTransferReqVO(item.getId(), reqVO.getNewOwnerUserId(),
                    reqVO.getOldOwnerPermissionLevel()), userId));
        }
        if (reqVO.getToBizTypes().contains(CrmBizTypeEnum.CRM_CONTRACT.getType())) {
            List<CrmContractDO> contractList = contractService.getContractListByCustomerIdOwnerUserId(reqVO.getId(), userId);
            contractList.forEach(item -> contractService.transferContract(new CrmContractTransferReqVO(item.getId(), reqVO.getNewOwnerUserId(),
                    reqVO.getOldOwnerPermissionLevel()), userId));
        }
    }

    @Override
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_LOCK_SUB_TYPE, bizNo = "{{#lockReqVO.id}}",
            success = CRM_CUSTOMER_LOCK_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#lockReqVO.id", level = CrmPermissionLevelEnum.OWNER)
    public void lockCustomer(CrmCustomerLockReqVO lockReqVO, Long userId) {
        // 1.1 校验当前客户是否存在
        CrmCustomerDO customer = validateCustomerExists(lockReqVO.getId());
        // 1.2 校验当前是否重复操作锁定/解锁状态
        if (customer.getLockStatus().equals(lockReqVO.getLockStatus())) {
            throw exception(customer.getLockStatus() ? CUSTOMER_LOCK_FAIL_IS_LOCK : CUSTOMER_UNLOCK_FAIL_IS_UNLOCK);
        }
        // 1.3 校验锁定上限
        if (lockReqVO.getLockStatus()) {
            validateCustomerExceedLockLimit(userId);
        }

        // 2. 更新锁定状态
        customerMapper.updateById(BeanUtils.toBean(lockReqVO, CrmCustomerDO.class));

        // 3. 记录操作日志上下文
        // tips: 因为这里使用的是老的状态所以记录时反着记录，也就是 lockStatus 为 true 那么就是解锁反之为锁定
        LogRecordContext.putVariable("customer", customer);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_CREATE_SUB_TYPE, bizNo = "{{#customer.id}}",
            success = CRM_CUSTOMER_CREATE_SUCCESS)
    public Long createCustomer(CrmCustomerCreateReqBO createReqBO, Long userId) {
        // 1. 插入客户
        CrmCustomerDO customer = initCustomer(createReqBO, userId);
        customerMapper.insert(customer);

        // 2. 创建数据权限
        permissionService.createPermission(new CrmPermissionCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                .setBizId(customer.getId()).setUserId(userId).setLevel(CrmPermissionLevelEnum.OWNER.getLevel())); // 设置当前操作的人为负责人

        // 3. 记录操作日志上下文
        LogRecordContext.putVariable("customer", customer);
        return customer.getId();
    }

    @Override
    public CrmCustomerImportRespVO importCustomerList(List<CrmCustomerImportExcelVO> importCustomers,
                                                      CrmCustomerImportReqVO importReqVO) {
        // 同一租户同一时间只允许一个导入：并发导入会各自基于旧快照判重，产生重复客户
        Long tenantId = cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId();
        String lockKey = "cgch:crm:import:" + tenantId;
        Boolean locked = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, "1", java.time.Duration.ofMinutes(10));
        if (!Boolean.TRUE.equals(locked)) {
            throw new ServiceException(400, "另一个客户导入正在进行，请等它结束后再试");
        }
        try {
            CrmCustomerImportRespVO result = doImportCustomerList(importCustomers, importReqVO);
            // 留一条导入汇总日志，便于后续核对（系统未保存原始 Excel 与逐行成败明细）
            log.info("[importCustomerList][租户({}) 导入完成 total={} success={} duplicate={} formatError={}]",
                    tenantId, result.getTotalCount(), result.getSuccessCount(),
                    result.getDuplicateCount(), result.getFormatErrorCount());
            return result;
        } finally {
            try {
                stringRedisTemplate.delete(lockKey);
            } catch (Exception ignore) {
                // 删除失败最多等 10 分钟自动过期
            }
        }
    }

    /** 导入的实际逻辑（外层已加租户级互斥锁） */
    private CrmCustomerImportRespVO doImportCustomerList(List<CrmCustomerImportExcelVO> importCustomers,
                                                         CrmCustomerImportReqVO importReqVO) {
        // 保留原始 Excel 行号后再过滤空行，保证报错/跳过行号与表格真实行号完全一致
        List<Map.Entry<Integer, CrmCustomerImportExcelVO>> indexedRows = new ArrayList<>();
        if (CollUtil.isNotEmpty(importCustomers)) {
            for (int i = 0; i < importCustomers.size(); i++) {
                CrmCustomerImportExcelVO item = importCustomers.get(i);
                if (item != null && (StrUtil.isNotBlank(item.getName())
                        || StrUtil.isNotBlank(item.getCompanyName())
                        || StrUtil.isNotBlank(item.getWhatsapp())
                        || StrUtil.isNotBlank(item.getMobile())
                        || StrUtil.isNotBlank(item.getTelephone())
                        || StrUtil.isNotBlank(item.getEmail()))) {
                    indexedRows.add(Map.entry(i + 2, item));
                }
            }
        }
        if (CollUtil.isEmpty(indexedRows)) {
            throw exception(CUSTOMER_IMPORT_LIST_IS_EMPTY);
        }
        // 行数上限：25MB 的 Excel 可能十几万行，一次性建索引/逐行写库会拖垮实例
        if (indexedRows.size() > 2000) {
            throw new ServiceException(400, "单次最多导入 2000 行，请拆分文件后分次导入（本次 " + indexedRows.size() + " 行）");
        }
        boolean isImportAdmin = cn.iocoder.yudao.module.crm.util.CrmPermissionUtils.isCrmAdmin();
        Long operatorUserId = cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId();

        // 预加载本公司全部启用成员（姓名 -> 用户编号），用于解析 Excel「负责人」列
        Map<String, Long> userByNickname = new HashMap<>();
        List<AdminUserRespDTO> activeUsers = adminUserApi.getUserListByStatus(
                cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.ENABLE.getStatus());
        if (CollUtil.isNotEmpty(activeUsers)) {
            for (AdminUserRespDTO u : activeUsers) {
                if (StrUtil.isNotBlank(u.getNickname())) {
                    userByNickname.putIfAbsent(u.getNickname().trim().toLowerCase(), u.getId());
                }
            }
        }

        // 预加载当前租户全部客户（含其他业务员名下与客户公海），建立查重索引
        Map<String, CrmCustomerDO> existingByPhone = new HashMap<>();
        Map<String, CrmCustomerDO> existingByEmail = new HashMap<>();
        Map<String, CrmCustomerDO> existingByName = new HashMap<>();
        // 只查判重需要的列；查重范围为当前企业全部客户（含公海）
        List<CrmCustomerDO> tenantCustomers = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                        CrmCustomerDO::getWhatsapp, CrmCustomerDO::getMobile, CrmCustomerDO::getTelephone,
                        CrmCustomerDO::getEmail, CrmCustomerDO::getOwnerUserId));
        if (CollUtil.isNotEmpty(tenantCustomers)) {
            for (CrmCustomerDO existing : tenantCustomers) {
                indexCustomerForDedup(existing, existingByPhone, existingByEmail, existingByName);
            }
        }
        // 负责人昵称（重复时在失败明细里展示「已有客户负责人」，仅对有查看权限的行返回）
        Map<Long, String> nicknameByUserId = new HashMap<>();
        if (CollUtil.isNotEmpty(activeUsers)) {
            for (AdminUserRespDTO u : activeUsers) {
                if (u.getId() != null) {
                    nicknameByUserId.putIfAbsent(u.getId(), u.getNickname());
                }
            }
        }
        // 同一份 Excel 内部查重：key -> 首次出现的 Excel 行号
        Map<String, Integer> fileByPhone = new HashMap<>();
        Map<String, Integer> fileByEmail = new HashMap<>();
        Map<String, Integer> fileByName = new HashMap<>();

        // 预加载当前租户已有客户标签与客户性质，导入过程中复用内存索引避免逐行查库
        Map<String, Long> importTagByName = new HashMap<>();
        for (cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO t : crmTagMapper.selectListOrdered()) {
            if (StrUtil.isNotBlank(t.getName())) {
                importTagByName.putIfAbsent(t.getName().trim().toLowerCase(Locale.ROOT), t.getId());
            }
        }
        Map<String, Long> importNatureByName = new HashMap<>();
        for (cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO n : crmCustomerNatureMapper.selectListOrdered()) {
            if (StrUtil.isNotBlank(n.getName())) {
                importNatureByName.putIfAbsent(n.getName().trim().toLowerCase(Locale.ROOT), n.getId());
            }
        }

        CrmCustomerImportRespVO respVO = CrmCustomerImportRespVO.builder().createCustomerNames(new ArrayList<>())
                .updateCustomerNames(new ArrayList<>()).failureCustomerNames(new LinkedHashMap<>())
                .failures(new ArrayList<>()).build();
        int duplicateCount = 0;
        int formatErrorCount = 0;
        for (Map.Entry<Integer, CrmCustomerImportExcelVO> entry : indexedRows) {
            final int rowNo = entry.getKey();
            CrmCustomerImportExcelVO importCustomer = entry.getValue();
            // 清洗首尾空白并规范国家二字码为大写，避免匹配与展示异常
            importCustomer.setName(stripInvisible(importCustomer.getName()));
            if (importCustomer.getMobile() != null) {
                importCustomer.setMobile(cleanPhoneText(importCustomer.getMobile()));
            }
            if (importCustomer.getTelephone() != null) {
                importCustomer.setTelephone(cleanPhoneText(importCustomer.getTelephone()));
            }
            if (importCustomer.getEmail() != null) {
                importCustomer.setEmail(stripInvisible(importCustomer.getEmail()));
            }
            if (importCustomer.getQq() != null) {
                importCustomer.setQq(StrUtil.trim(importCustomer.getQq()));
            }
            if (importCustomer.getWechat() != null) {
                importCustomer.setWechat(StrUtil.trim(importCustomer.getWechat()));
            }
            if (StrUtil.isNotBlank(importCustomer.getCountryCode())) {
                importCustomer.setCountryCode(importCustomer.getCountryCode().trim().toUpperCase(Locale.ROOT));
            }
            if (importCustomer.getDemandProduct() != null) {
                importCustomer.setDemandProduct(StrUtil.trim(importCustomer.getDemandProduct()));
            }
            if (importCustomer.getFormSource() != null) {
                importCustomer.setFormSource(StrUtil.trim(importCustomer.getFormSource()));
            }
            if (importCustomer.getCompanyName() != null) {
                importCustomer.setCompanyName(stripInvisible(importCustomer.getCompanyName()));
            }
            if (importCustomer.getWebsite() != null) {
                importCustomer.setWebsite(StrUtil.trim(importCustomer.getWebsite()));
            }
            // 客户标签 / 客户性质是独立字段：这里只做各自的值清洗，绝不互相回填或串用
            if (importCustomer.getTagNames() != null) {
                importCustomer.setTagNames(stripInvisible(importCustomer.getTagNames()));
            }
            if (importCustomer.getNatureName() != null) {
                importCustomer.setNatureName(stripInvisible(importCustomer.getNatureName()));
            }
            // 统一按数据库列宽截断（Excel 单元格可达 32767 字符；避免写库报 Data truncation）
            importCustomer.setName(StrUtil.subPre(StrUtil.nullToEmpty(importCustomer.getName()), 255));
            if (importCustomer.getCompanyName() != null) {
                importCustomer.setCompanyName(StrUtil.subPre(importCustomer.getCompanyName(), 255));
            }
            if (importCustomer.getWebsite() != null) {
                importCustomer.setWebsite(StrUtil.subPre(importCustomer.getWebsite(), 255));
            }
            if (importCustomer.getDetailAddress() != null) {
                importCustomer.setDetailAddress(StrUtil.subPre(StrUtil.trim(importCustomer.getDetailAddress()), 1024));
            }
            if (importCustomer.getContactLastContent() != null) {
                importCustomer.setContactLastContent(StrUtil.subPre(StrUtil.trim(importCustomer.getContactLastContent()), 1024));
            }
            if (importCustomer.getRemark() != null) {
                importCustomer.setRemark(StrUtil.subPre(StrUtil.trim(importCustomer.getRemark()), 1024));
            }
            if (importCustomer.getFormSource() != null) {
                importCustomer.setFormSource(StrUtil.subPre(StrUtil.trim(importCustomer.getFormSource()), 128));
            }
            if (importCustomer.getWhatsapp() != null) {
                importCustomer.setWhatsapp(cleanPhoneText(importCustomer.getWhatsapp()));
            }
            if (StrUtil.isBlank(importCustomer.getName())) {
                String fallbackName = firstNonBlank(
                        importCustomer.getCompanyName(),
                        importCustomer.getWhatsapp(),
                        importCustomer.getMobile(),
                        importCustomer.getTelephone(),
                        importCustomer.getEmail());
                importCustomer.setName(StrUtil.trim(fallbackName));
            }
            // 1) 格式校验（标签/性质先各自解析成规范值：标签多选按逗号/顿号拆分，性质单选且不静默丢值）
            List<String> importTagNames = new ArrayList<>();
            String importNatureName = null;
            try {
                validateCustomerForCreate(importCustomer);
                importTagNames = parseImportTagNames(importCustomer.getTagNames());
                importNatureName = parseImportNatureName(importCustomer.getNatureName());
            } catch (ServiceException ex) {
                formatErrorCount++;
                recordImportFailure(respVO, importCustomer, rowNo, false, ex.getMessage(), null, null, null);
                continue;
            }
            // 2) 解析每行负责人：优先按 Excel「负责人」姓名匹配，留空则回退导入表单选择的默认负责人
            Long rowOwnerUserId = importReqVO.getOwnerUserId();
            String excelOwner = StrUtil.trim(importCustomer.getOwnerUserName());
            if (StrUtil.isNotBlank(excelOwner)) {
                Long matchedId = userByNickname.get(excelOwner.toLowerCase(Locale.ROOT));
                if (matchedId == null) {
                    formatErrorCount++;
                    recordImportFailure(respVO, importCustomer, rowNo, false,
                            "未找到负责人「" + excelOwner + "」，请核对公司成员姓名", null, null, null);
                    continue;
                }
                rowOwnerUserId = matchedId;
            }
            // 没有分配权限的普通成员：只能把客户挂在自己名下，避免通过导入把客户塞给/抢到同事名下
            if (!isImportAdmin && rowOwnerUserId != null && !Objects.equals(rowOwnerUserId, operatorUserId)) {
                formatErrorCount++;
                recordImportFailure(respVO, importCustomer, rowNo, false,
                        "没有分配客户的权限，只能把负责人填为自己或留空", null, null, null);
                continue;
            }

            // 3) 查重：客户名称 / 联系电话 / 客户邮箱 任一命中即重复（空白字段不参与）
            String nameKey = normalizeNameKey(importCustomer.getName());
            String emailKey = normalizeEmailKey(importCustomer.getEmail());
            List<String> phoneKeys = extractPhoneKeys(importCustomer.getWhatsapp(),
                    importCustomer.getMobile(), importCustomer.getTelephone());

            // 3.1 与本次导入文件内部比对（先判文件内重复：后出现的行标记为与第 N 行重复）
            Map<Integer, List<String>> fileHits = new java.util.TreeMap<>();
            if (nameKey != null && fileByName.containsKey(nameKey)) {
                fileHits.computeIfAbsent(fileByName.get(nameKey), k -> new ArrayList<>()).add("客户名称");
            }
            for (String key : phoneKeys) {
                if (fileByPhone.containsKey(key)) {
                    fileHits.computeIfAbsent(fileByPhone.get(key), k -> new ArrayList<>()).add("联系电话");
                    break;
                }
            }
            if (emailKey != null && fileByEmail.containsKey(emailKey)) {
                fileHits.computeIfAbsent(fileByEmail.get(emailKey), k -> new ArrayList<>()).add("客户邮箱");
            }
            if (!fileHits.isEmpty()) {
                duplicateCount++;
                recordImportFailure(respVO, importCustomer, rowNo, true, fileDuplicateReason(fileHits),
                        null, null, null);
                continue;
            }

            // 3.2 与公司已有客户比对（含其他业务员名下与公海）
            List<String> existingFields = new ArrayList<>();
            CrmCustomerDO existCustomer = null;
            CrmCustomerDO hitName = nameKey == null ? null : existingByName.get(nameKey);
            // 同名但公司名都填写且不同：视为两家不同公司（国外常见同名联系人），不按名称判重；
            // 电话/邮箱仍然照常判重，避免把真正的重复客户漏掉
            if (hitName != null && isDifferentCompany(hitName.getCompanyName(), importCustomer.getCompanyName())) {
                hitName = null;
            }
            if (hitName != null) {
                existingFields.add("客户名称");
                existCustomer = hitName;
            }
            CrmCustomerDO hitPhone = null;
            for (String key : phoneKeys) {
                CrmCustomerDO hit = existingByPhone.get(key);
                if (hit != null) {
                    hitPhone = hit;
                    break;
                }
            }
            if (hitPhone != null) {
                existingFields.add("联系电话");
                if (existCustomer == null) {
                    existCustomer = hitPhone;
                }
            }
            CrmCustomerDO hitEmail = emailKey == null ? null : existingByEmail.get(emailKey);
            if (hitEmail != null) {
                existingFields.add("客户邮箱");
                if (existCustomer == null) {
                    existCustomer = hitEmail;
                }
            }
            if (existCustomer != null) {
                duplicateCount++;
                // 有查看权限才展示已有客户负责人/详情入口：管理员、负责人本人、公海客户（无负责人）
                boolean visible = isImportAdmin || existCustomer.getOwnerUserId() == null
                        || Objects.equals(existCustomer.getOwnerUserId(), operatorUserId);
                Long existingId = visible ? existCustomer.getId() : null;
                String existingName = visible ? existCustomer.getName() : null;
                String ownerName = visible && existCustomer.getOwnerUserId() != null
                        ? nicknameByUserId.get(existCustomer.getOwnerUserId()) : null;
                recordImportFailure(respVO, importCustomer, rowNo, true, existingDuplicateReason(existingFields),
                        existingId, existingName, ownerName);
                continue;
            }

            // 4) 非重复：写入客户资料（不覆盖任何已有客户）
            try {
                CrmCustomerDO customer = initCustomer(importCustomer, rowOwnerUserId);
                if (StrUtil.isNotBlank(importCustomer.getDemandProduct())) {
                    List<Long> prodIds = demandProductService.resolveExistingByText(importCustomer.getDemandProduct());
                    if (CollUtil.isNotEmpty(prodIds)) {
                        customer.setDemandProductIds(prodIds);
                        customer.setDemandProduct(demandProductService.formatDisplayNames(prodIds));
                    }
                }
                // 显式从空开始：标签、性质分别独立解析，任何一侧为空都不会被另一侧补填
                customer.setTagIds(null);
                customer.setNatureId(null);
                // Excel 导入「客户标签」：逗号/顿号分隔多选，已有自动匹配，未创建自动新增（全员共享）
                if (CollUtil.isNotEmpty(importTagNames)) {
                    List<Long> resolvedTagIds = resolveOrCreateTagIds(importTagNames, importTagByName);
                    if (CollUtil.isNotEmpty(resolvedTagIds)) {
                        customer.setTagIds(resolvedTagIds);
                    }
                }
                // Excel 导入「客户性质」：单选，已有自动匹配，未创建自动新增（全员共享）
                if (StrUtil.isNotBlank(importNatureName)) {
                    Long resolvedNatureId = resolveOrCreateNatureId(importNatureName, importNatureByName);
                    if (resolvedNatureId != null) {
                        customer.setNatureId(resolvedNatureId);
                    }
                }
                if (StrUtil.isNotBlank(importCustomer.getContactLastContent())) {
                    customer.setContactLastContent(importCustomer.getContactLastContent().trim())
                            .setFollowUpStatus(true)
                            .setContactLastTime(LocalDateTime.now());
                }
                customerMapper.insert(customer);
                // 导入模板填写了「跟进情况」时同步写入跟进记录表，确保客户抽屉「跟进与聊天 / 跟进小记」直接可见
                if (StrUtil.isNotBlank(customer.getContactLastContent())) {
                    followUpRecordMapper.insert(new cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO()
                            .setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                            .setBizId(customer.getId())
                            .setContent(customer.getContactLastContent())
                            .setPicUrls(new ArrayList<>())
                            .setFileUrls(new ArrayList<>())
                            .setBusinessIds(new ArrayList<>())
                            .setContactIds(new ArrayList<>()));
                }
                indexCustomerForDedup(customer, existingByPhone, existingByEmail, existingByName);
                indexCustomerInFile(fileByPhone, fileByEmail, fileByName, customer, rowNo);
                respVO.getCreateCustomerNames().add(importCustomer.getName());
                // 4.1 创建数据权限
                if (rowOwnerUserId != null) {
                    permissionService.createPermission(new CrmPermissionCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                            .setBizId(customer.getId()).setUserId(rowOwnerUserId).setLevel(CrmPermissionLevelEnum.OWNER.getLevel()));
                }
                // 4.2 记录操作日志
                getSelf().importCustomerLog(customer, false);
            } catch (ServiceException ex) {
                formatErrorCount++;
                recordImportFailure(respVO, importCustomer, rowNo, false, ex.getMessage(), null, null, null);
            } catch (Exception ex) {
                log.warn("[importCustomerList][导入客户({})失败]", importCustomer.getName(), ex);
                formatErrorCount++;
                recordImportFailure(respVO, importCustomer, rowNo, false,
                        "数据格式有误，请核对字段长度与格式", null, null, null);
            }
        }
        respVO.setTotalCount(indexedRows.size());
        respVO.setSuccessCount(respVO.getCreateCustomerNames().size());
        respVO.setDuplicateCount(duplicateCount);
        respVO.setFormatErrorCount(formatErrorCount);
        return respVO;
    }

    /** 记录一条导入失败明细（同时写入兼容用的 failureCustomerNames） */
    private static void recordImportFailure(CrmCustomerImportRespVO respVO, CrmCustomerImportExcelVO item, int rowNo,
                                            boolean duplicate, String reason, Long existingCustomerId,
                                            String existingCustomerName, String existingOwnerName) {
        putImportFailure(respVO.getFailureCustomerNames(), item.getName(), rowNo, reason);
        respVO.getFailures().add(CrmCustomerImportFailureVO.builder()
                .rowNo(rowNo)
                .name(item.getName())
                .companyName(item.getCompanyName())
                .mobile(item.getMobile())
                .telephone(item.getTelephone())
                .whatsapp(item.getWhatsapp())
                .email(item.getEmail())
                .status("导入失败")
                .reason(reason)
                .duplicate(duplicate)
                .existingCustomerId(existingCustomerId)
                .existingCustomerName(existingCustomerName)
                .existingOwnerName(existingOwnerName)
                .build());
    }

    /**
     * 与已有客户重复时的原因：单字段「客户邮箱已存在」，多字段「联系电话、邮箱均已存在」。
     * 字段顺序固定为 客户名称 -> 联系电话 -> 客户邮箱。
     */
    /** 两家客户的公司名是否都填写且不同（同名不同公司不按名称判重） */
    static boolean isDifferentCompany(String companyA, String companyB) {
        return StrUtil.isNotBlank(companyA) && StrUtil.isNotBlank(companyB)
                && !StrUtil.trim(companyA).equalsIgnoreCase(StrUtil.trim(companyB));
    }

    static String existingDuplicateReason(List<String> fields) {
        if (fields.size() == 1) {
            String f = fields.get(0);
            if ("客户名称".equals(f)) {
                return "客户名称已存在";
            }
            if ("联系电话".equals(f)) {
                return "联系电话已存在";
            }
            return "客户邮箱已存在";
        }
        List<String> shortNames = fields.stream()
                .map(f -> "客户邮箱".equals(f) ? "邮箱" : f)
                .toList();
        return String.join("、", shortNames) + "均已存在";
    }

    /** 同一份 Excel 内部重复：如「与本次导入文件第5行邮箱重复」；多字段/多行时按行号列出 */
    static String fileDuplicateReason(Map<Integer, List<String>> hitsByRow) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Integer, List<String>> e : hitsByRow.entrySet()) {
            List<String> names = e.getValue().stream()
                    .map(f -> "客户邮箱".equals(f) ? "邮箱" : f)
                    .toList();
            parts.add("第" + e.getKey() + "行" + String.join("、", names));
        }
        return "与本次导入文件" + String.join("、", parts) + "重复";
    }

    /** 把本次成功创建的行加入「文件内查重」索引（key -> 首次出现的行号） */
    private static void indexCustomerInFile(Map<String, Integer> byPhone, Map<String, Integer> byEmail,
                                            Map<String, Integer> byName, CrmCustomerDO c, int rowNo) {
        for (String phoneKey : extractPhoneKeys(c.getWhatsapp(), c.getMobile(), c.getTelephone())) {
            byPhone.putIfAbsent(phoneKey, rowNo);
        }
        String emailKey = normalizeEmailKey(c.getEmail());
        if (emailKey != null) {
            byEmail.putIfAbsent(emailKey, rowNo);
        }
        String nameKey = normalizeNameKey(c.getName());
        if (nameKey != null) {
            byName.putIfAbsent(nameKey, rowNo);
        }
    }

    private static void putImportFailure(Map<String, String> failures, String name, int rowNo, String reason) {
        String key = StrUtil.blankToDefault(StrUtil.trim(name), "第" + rowNo + "行");
        if (failures.containsKey(key)) {
            key = key + "（第" + rowNo + "行）";
        }
        failures.put(key, reason);
    }

    private static void indexCustomerForDedup(CrmCustomerDO c,
                                              Map<String, CrmCustomerDO> byPhone,
                                              Map<String, CrmCustomerDO> byEmail,
                                              Map<String, CrmCustomerDO> byName) {
        if (c == null) {
            return;
        }
        for (String phoneKey : extractPhoneKeys(c.getWhatsapp(), c.getMobile(), c.getTelephone())) {
            byPhone.putIfAbsent(phoneKey, c);
        }
        String emailKey = normalizeEmailKey(c.getEmail());
        if (emailKey != null) {
            byEmail.putIfAbsent(emailKey, c);
        }
        String nameKey = normalizeNameKey(c.getName());
        if (nameKey != null) {
            byName.putIfAbsent(nameKey, c);
        }
    }

    /** 清洗电话/WhatsApp：去不可见字符、去 Facebook Lead Ads/表格常见的 p:/tel:/phone: 前缀、去 Excel 数字单元格 .0 后缀 */
    public static String cleanPhoneText(String raw) {
        String s = stripInvisible(raw);
        if (s == null) {
            return null;
        }
        // Facebook Lead Ads 导出常见 p:+526561865788，其他系统常见 tel:/phone:/wa:/whatsapp: 前缀
        s = s.replaceFirst("(?i)^(?:p|tel|phone|mobile|wa|whatsapp)\\s*[:：]\\s*", "").trim();
        // Excel 数字单元格有时会带 .0 后缀（如 13800138000.0），先去掉避免误变成多一位 0
        if (s.matches("^[+]?\\d+\\.0+$")) {
            s = s.replaceFirst("\\.0+$", "");
        }
        return s;
    }

    static List<String> extractPhoneKeys(String... rawPhones) {
        List<String> keys = new ArrayList<>();
        if (rawPhones == null) {
            return keys;
        }
        for (String raw : rawPhones) {
            String cleaned = cleanPhoneText(raw);
            if (StrUtil.isBlank(cleaned)) {
                continue;
            }
            String digits = cleaned.replaceAll("\\D+", "");
            // 去除国际拨号前缀 00（如 0086... -> 86...）
            if (digits.startsWith("00") && digits.length() > 9) {
                digits = digits.substring(2);
            }
            if (digits.length() >= 7 && !keys.contains(digits)) {
                keys.add(digits);
            }
            // 兼容带/不带国码：中国大陆 861xxxxxxxxxx <-> 1xxxxxxxxxx；北美显式带 +1/1-/1 /001 前缀时兼容 10 位本地号
            if (digits.length() == 13 && digits.startsWith("861")) {
                String local = digits.substring(2);
                if (!keys.contains(local)) {
                    keys.add(local);
                }
            } else if (digits.length() == 11 && digits.startsWith("1")
                    && (cleaned.startsWith("+1") || cleaned.startsWith("1 ")
                    || cleaned.startsWith("1-") || cleaned.startsWith("001"))) {
                String local = digits.substring(1);
                if (local.length() == 10 && !keys.contains(local)) {
                    keys.add(local);
                }
            }
        }
        return keys;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (StrUtil.isNotBlank(v)) {
                return v;
            }
        }
        return null;
    }

    private static String stripInvisible(String raw) {
        if (raw == null) {
            return null;
        }
        // 清理零宽字符、BOM、软连字符以及不间断空格（Facebook/Excel 导出数据中常见）
        return raw.replaceAll("[\\u200B-\\u200D\\uFEFF\\u00AD]", "")
                .replace('\u00A0', ' ')
                .trim();
    }

    static String normalizeEmailKey(String rawEmail) {
        String e = stripInvisible(StrUtil.nullToEmpty(rawEmail)).toLowerCase(Locale.ROOT);
        return e.contains("@") ? e : null;
    }

    static String normalizeNameKey(String rawName) {
        String n = stripInvisible(StrUtil.nullToEmpty(rawName))
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
        return n.isEmpty() ? null : n;
    }

    private static void normalizeCustomerContacts(CrmCustomerDO c) {
        if (c == null) {
            return;
        }
        if (c.getName() != null) {
            c.setName(stripInvisible(c.getName()));
        }
        if (c.getCompanyName() != null) {
            c.setCompanyName(stripInvisible(c.getCompanyName()));
        }
        if (c.getEmail() != null) {
            c.setEmail(stripInvisible(c.getEmail()));
        }
        if (c.getMobile() != null) {
            c.setMobile(cleanPhoneText(c.getMobile()));
        }
        if (c.getTelephone() != null) {
            c.setTelephone(cleanPhoneText(c.getTelephone()));
        }
        if (c.getWhatsapp() != null) {
            c.setWhatsapp(cleanPhoneText(c.getWhatsapp()));
        }
    }

    @Override
    public CrmCustomerDO findDuplicateCustomerByContact(String email, String... phones) {
        return findDuplicateCustomerByContactExcluding(null, email, phones);
    }

    /**
     * 查重预检复用保存同一套判定：在 {@link #findDuplicateCustomerByContact(String, String...)} 基础上
     * 额外排除 excludeId（编辑当前客户时排除自己），若最新命中正是自己则继续找下一个命中。
     * excludeId 为空时行为与公开方法完全一致。
     */
    private CrmCustomerDO findDuplicateCustomerByContactExcluding(Long excludeId, String email, String... phones) {
        String emailKey = normalizeEmailKey(email);
        List<String> phoneKeys = extractPhoneKeys(phones);
        if (emailKey == null && phoneKeys.isEmpty()) {
            return null;
        }
        // 1. 先按邮箱精确命中（MySQL 默认大小写不敏感，再做二次标准化校验，过滤首尾/零宽空白差异）
        if (emailKey != null) {
            LambdaQueryWrapperX<CrmCustomerDO> emailQuery = new LambdaQueryWrapperX<>();
            emailQuery.like(CrmCustomerDO::getEmail, emailKey);
            emailQuery.neIfPresent(CrmCustomerDO::getId, excludeId);
            List<CrmCustomerDO> emailCandidates = customerMapper.selectList(emailQuery
                    .orderByDesc(CrmCustomerDO::getId)
                    .last("LIMIT 50"));
            for (CrmCustomerDO c : emailCandidates) {
                if (emailKey.equals(normalizeEmailKey(c.getEmail()))) {
                    return c;
                }
            }
        }
        // 2. 再按电话尾号拉取候选，用统一 extractPhoneKeys 做精确比对（兼容 +86/0086/本地号、手机/座机/WhatsApp 交叉）
        if (!phoneKeys.isEmpty()) {
            Set<String> tails = new LinkedHashSet<>();
            for (String key : phoneKeys) {
                if (key.length() >= 4) {
                    tails.add(key.substring(key.length() - 4));
                }
            }
            if (!tails.isEmpty()) {
                LambdaQueryWrapperX<CrmCustomerDO> q = new LambdaQueryWrapperX<>();
                q.and(w -> {
                    boolean first = true;
                    for (String tail : tails) {
                        if (!first) {
                            w.or();
                        }
                        w.likeLeft(CrmCustomerDO::getWhatsapp, tail)
                                .or().likeLeft(CrmCustomerDO::getMobile, tail)
                                .or().likeLeft(CrmCustomerDO::getTelephone, tail);
                        first = false;
                    }
                });
                q.neIfPresent(CrmCustomerDO::getId, excludeId);
                List<CrmCustomerDO> phoneCandidates = customerMapper.selectList(q
                        .orderByDesc(CrmCustomerDO::getId).last("LIMIT 200"));
                Set<String> targetKeys = new HashSet<>(phoneKeys);
                for (CrmCustomerDO c : phoneCandidates) {
                    for (String k : extractPhoneKeys(c.getWhatsapp(), c.getMobile(), c.getTelephone())) {
                        if (targetKeys.contains(k)) {
                            return c;
                        }
                    }
                }
            }
        }
        return null;
    }

    @Override
    public CrmCustomerDO findDuplicateCustomerByName(String name, String companyName) {
        return findDuplicateCustomerByNameExcluding(null, name, companyName);
    }

    /**
     * 查重预检复用保存同一套判定：在 {@link #findDuplicateCustomerByName(String, String)} 基础上
     * 额外排除 excludeId（编辑当前客户时排除自己），若最新命中正是自己则继续找下一个命中。
     * excludeId 为空时行为与公开方法完全一致。
     */
    private CrmCustomerDO findDuplicateCustomerByNameExcluding(Long excludeId, String name, String companyName) {
        String nameKey = normalizeNameKey(name);
        if (nameKey == null) {
            return null;
        }
        LambdaQueryWrapperX<CrmCustomerDO> nameQuery = new LambdaQueryWrapperX<>();
        // 必须带 ownerUserId：查重预检据此判断是否可向当前登录人展示真实字段（否则同名命中会被误当公海客户而泄露姓名）
        nameQuery.select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                CrmCustomerDO::getOwnerUserId);
        nameQuery.like(CrmCustomerDO::getName, StrUtil.trim(name));
        nameQuery.neIfPresent(CrmCustomerDO::getId, excludeId);
        List<CrmCustomerDO> nameCandidates = customerMapper.selectList(nameQuery
                .orderByDesc(CrmCustomerDO::getId)
                .last("LIMIT 50"));
        for (CrmCustomerDO exist : nameCandidates) {
            if (nameKey.equals(normalizeNameKey(exist.getName()))
                    && !isDifferentCompany(exist.getCompanyName(), companyName)) {
                return exist;
            }
        }
        return null;
    }

    /** 手动新建客户前的租户全库查重（与批量导入保持一致口径：名称/联系电话/邮箱任一命中即阻止） */
    private void validateNoDuplicateCustomer(CrmCustomerDO customer) {
        String nameKey = normalizeNameKey(customer.getName());
        String emailKey = normalizeEmailKey(customer.getEmail());
        List<String> phoneKeys = extractPhoneKeys(customer.getWhatsapp(), customer.getMobile(), customer.getTelephone());
        List<String> hitFields = new ArrayList<>();

        if (nameKey != null && findDuplicateCustomerByName(customer.getName(), customer.getCompanyName()) != null) {
            hitFields.add("客户名称");
        }
        if (!phoneKeys.isEmpty()
                && findDuplicateCustomerByContact(null, customer.getWhatsapp(), customer.getMobile(), customer.getTelephone()) != null) {
            hitFields.add("联系电话");
        }
        if (emailKey != null && findDuplicateCustomerByContact(customer.getEmail()) != null) {
            hitFields.add("客户邮箱");
        }
        if (!hitFields.isEmpty()) {
            throw new ServiceException(400, "该客户已存在（" + existingDuplicateReason(hitFields) + "），请勿重复创建");
        }
    }

    /**
     * 编辑客户时的重复校验（P2）：只检查本次实际发生变化的字段，并排除当前客户自己。
     * <ul>
     *     <li>姓名/公司变化：复用 {@link #findDuplicateCustomerByNameExcluding}（同名不同公司不算）；</li>
     *     <li>任一电话字段变化：复用 {@link #findDuplicateCustomerByContactExcluding}（统一号码归一/交叉匹配）；</li>
     *     <li>邮箱变化：复用 {@link #findDuplicateCustomerByContactExcluding}（忽略大小写与空白）。</li>
     * </ul>
     * 只改备注/标签/阶段等非查重字段时直接跳过，不会因历史残留重复数据阻断正常编辑。
     */
    private void validateNoDuplicateOnUpdate(CrmCustomerSaveReqVO updateReqVO, CrmCustomerDO oldCustomer) {
        String newName = updateReqVO.getName() != null ? updateReqVO.getName() : oldCustomer.getName();
        String newCompany = updateReqVO.getCompanyName() != null ? updateReqVO.getCompanyName() : oldCustomer.getCompanyName();
        String newEmail = updateReqVO.getEmail() != null ? updateReqVO.getEmail() : oldCustomer.getEmail();
        String newWhatsapp = updateReqVO.getWhatsapp() != null ? updateReqVO.getWhatsapp() : oldCustomer.getWhatsapp();
        String newMobile = updateReqVO.getMobile() != null ? updateReqVO.getMobile() : oldCustomer.getMobile();
        String newTelephone = updateReqVO.getTelephone() != null ? updateReqVO.getTelephone() : oldCustomer.getTelephone();

        boolean nameChanged = !Objects.equals(normalizeNameKey(newName), normalizeNameKey(oldCustomer.getName()))
                || !Objects.equals(normalizeCompanyKey(newCompany), normalizeCompanyKey(oldCustomer.getCompanyName()));
        boolean phoneChanged = !Objects.equals(
                new HashSet<>(extractPhoneKeys(newWhatsapp, newMobile, newTelephone)),
                new HashSet<>(extractPhoneKeys(oldCustomer.getWhatsapp(), oldCustomer.getMobile(), oldCustomer.getTelephone())));
        boolean emailChanged = !Objects.equals(normalizeEmailKey(newEmail), normalizeEmailKey(oldCustomer.getEmail()));
        if (!nameChanged && !phoneChanged && !emailChanged) {
            return;
        }

        List<String> hitFields = new ArrayList<>();
        if (nameChanged && normalizeNameKey(newName) != null
                && findDuplicateCustomerByNameExcluding(oldCustomer.getId(), newName, newCompany) != null) {
            hitFields.add("客户名称");
        }
        if (phoneChanged && !extractPhoneKeys(newWhatsapp, newMobile, newTelephone).isEmpty()
                && findDuplicateCustomerByContactExcluding(oldCustomer.getId(), null,
                        newWhatsapp, newMobile, newTelephone) != null) {
            hitFields.add("联系电话");
        }
        if (emailChanged && normalizeEmailKey(newEmail) != null
                && findDuplicateCustomerByContactExcluding(oldCustomer.getId(), newEmail) != null) {
            hitFields.add("客户邮箱");
        }
        if (!hitFields.isEmpty()) {
            throw new ServiceException(400, "该客户已存在（" + existingDuplicateReason(hitFields) + "），请勿重复保存");
        }
    }

    /** 公司名比较用的归一化 key：去不可见字符、trim、忽略大小写与连续空白；空白视为 null */
    private static String normalizeCompanyKey(String raw) {
        String s = stripInvisible(StrUtil.nullToEmpty(raw)).replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s.toLowerCase(Locale.ROOT);
    }

    /**
     * 保存客户时过滤已删除 / 不存在的标签编号，防止旧页面把已删除标签写回形成悬挂引用。
     * 入参为 null 表示本次不更新标签（保持数据库现值）；空列表表示明确清空。
     */
    private List<Long> sanitizeTagIdsForSave(List<Long> tagIds) {
        if (tagIds == null) {
            return null;
        }
        List<Long> cleaned = tagIds.stream().filter(Objects::nonNull).distinct()
                .collect(Collectors.toCollection(ArrayList::new));
        if (cleaned.isEmpty()) {
            return new ArrayList<>();
        }
        Set<Long> validIds = crmTagMapper.selectListOrdered().stream()
                .map(CrmTagDO::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<Long> safe = cleaned.stream().filter(validIds::contains)
                .collect(Collectors.toCollection(ArrayList::new));
        if (safe.size() != cleaned.size()) {
            List<Long> invalid = cleaned.stream().filter(id -> !validIds.contains(id)).toList();
            log.warn("[sanitizeTagIdsForSave][标签编号({})不存在或已删除，已过滤]", invalid);
        }
        return safe;
    }

    /**
     * 保存客户时校验单选性质编号：null / <=0 视为清空；不存在或已删除的编号也按清空处理。
     */
    private Long sanitizeNatureIdForSave(Long natureId) {
        if (natureId == null || natureId <= 0) {
            return null;
        }
        return crmCustomerNatureMapper.selectById(natureId) != null ? natureId : null;
    }

    /** 判断原客户名称是否仅为占位名（空、未命名客户、或纯号码/@lid），这类情况导入有真实姓名时应自动补全 */
    private static boolean isPlaceholderCustomerName(String rawName) {
        String n = StrUtil.trim(StrUtil.nullToEmpty(rawName));
        if (n.isEmpty() || "未命名客户".equals(n) || "未知客户".equals(n)) {
            return true;
        }
        String stripped = n.replace("@lid", "").replaceAll("[\\s+\\-().]+", "");
        return !stripped.isEmpty() && stripped.chars().allMatch(Character::isDigit);
    }

    /**
     * 记录导入客户时的操作日志
     *
     * @param customer 客户信息
     * @param isUpdate 是否更新；true - 更新，false - 新增
     */
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_IMPORT_SUB_TYPE, bizNo = "{{#customer.id}}",
            success = CRM_CUSTOMER_IMPORT_SUCCESS)
    public void importCustomerLog(CrmCustomerDO customer, boolean isUpdate) {
        LogRecordContext.putVariable("customer", customer);
        LogRecordContext.putVariable("isUpdate", isUpdate);
    }

    // ==================== 公海相关操作 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_POOL_SUB_TYPE, bizNo = "{{#id}}",
            success = CRM_CUSTOMER_POOL_SUCCESS)
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.OWNER)
    public void putCustomerPool(Long id) {
        // 1. 校验存在
        CrmCustomerDO customer = customerMapper.selectById(id);
        if (customer == null) {
            throw exception(CUSTOMER_NOT_EXISTS);
        }
        // 1.2. 校验是否为公海数据
        validateCustomerOwnerExists(customer, true);
        // 1.3. 校验客户是否锁定
        validateCustomerIsLocked(customer, true);

        // 2. 客户放入公海
        putCustomerPool(customer);

        // 记录操作日志上下文
        LogRecordContext.putVariable("customerName", customer.getName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void receiveCustomer(List<Long> ids, Long ownerUserId, Boolean isReceive) {
        // 1.1 校验存在
        List<CrmCustomerDO> customers = customerMapper.selectByIds(ids);
        if (customers.size() != ids.size()) {
            throw exception(CUSTOMER_NOT_EXISTS);
        }
        // 1.2 校验负责人是否存在
        adminUserApi.validateUserList(singletonList(ownerUserId));
        // 1.3 校验状态
        customers.forEach(customer -> {
            // 校验是否已有负责人
            validateCustomerOwnerExists(customer, false);
            // 校验是否锁定
            validateCustomerIsLocked(customer, false);
            // 校验成交状态
            validateCustomerDeal(customer);
        });
        // 1.4  校验负责人是否到达上限
        validateCustomerExceedOwnerLimit(ownerUserId, customers.size());

        // 2. 领取公海数据
        List<CrmCustomerDO> updateCustomers = new ArrayList<>();
        List<CrmPermissionCreateReqBO> createPermissions = new ArrayList<>();
        List<CrmOwnerRecordCreateReqBO> ownerRecords = new ArrayList<>();
        customers.forEach(customer -> {
            // 2.1. 设置负责人
            updateCustomers.add(new CrmCustomerDO().setId(customer.getId())
                    .setOwnerUserId(ownerUserId).setOwnerTime(LocalDateTime.now()));
            // 2.2. 创建负责人数据权限
            createPermissions.add(new CrmPermissionCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                    .setBizId(customer.getId()).setUserId(ownerUserId).setLevel(CrmPermissionLevelEnum.OWNER.getLevel()));
            // 2.3. 记录负责人从公海变更为指定人员
            ownerRecords.add(new CrmOwnerRecordCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                    .setBizId(customer.getId()).setPreOwnerUserId(customer.getOwnerUserId()).setPostOwnerUserId(ownerUserId));
        });
        // 2.2 更新客户负责人
        customerMapper.updateBatch(updateCustomers);
        // 2.3 创建负责人数据权限
        permissionService.createPermissionBatch(createPermissions);
        // 2.4 记录负责人变更历史
        ownerRecordService.createOwnerRecordList(ownerRecords);
        // TODO @芋艿：要不要处理关联的联系人？？？

        // 3. 记录操作日志
        AdminUserRespDTO user = null;
        if (!isReceive) {
            user = adminUserApi.getUser(ownerUserId);
        }
        for (CrmCustomerDO customer : customers) {
            getSelf().receiveCustomerLog(customer, user == null ? null : user.getNickname());
        }
    }

    @Override
    public int autoPutCustomerPool() {
        CrmCustomerPoolConfigDO poolConfig = customerPoolConfigService.getCustomerPoolConfig();
        if (poolConfig == null || !poolConfig.getEnabled()) {
            return 0;
        }
        // 1. 获得需要放到的客户列表
        List<CrmCustomerDO> customerList = customerMapper.selectListByAutoPool(poolConfig);
        // 2. 逐个放入公海
        int count = 0;
        for (CrmCustomerDO customer : customerList) {
            try {
                getSelf().putCustomerPool(customer);
                count++;
            } catch (Throwable e) {
                log.error("[autoPutCustomerPool][客户({}) 放入公海异常]", customer.getId(), e);
            }
        }
        return count;
    }

    @Transactional(rollbackFor = Exception.class) // 需要 protected 修饰，因为需要在事务中调用
    protected void putCustomerPool(CrmCustomerDO customer) {
        // 1. 设置负责人为 NULL
        int updateOwnerUserIncr = customerMapper.updateOwnerUserIdById(customer.getId(), null);
        if (updateOwnerUserIncr == 0) {
            throw exception(CUSTOMER_UPDATE_OWNER_USER_FAIL);
        }
        ownerRecordService.createOwnerRecord(new CrmOwnerRecordCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                .setBizId(customer.getId()).setPreOwnerUserId(customer.getOwnerUserId()).setPostOwnerUserId(null));

        // 2. 联系人的负责人，也要设置为 null。因为：因为领取后，负责人也要关联过来，这块和 receiveCustomer 是对应的
        contactService.updateOwnerUserIdByCustomerId(customer.getId(), null);

        // 3. 删除负责人数据权限
        // 注意：需要放在 contactService 后面，不然【客户】数据权限已经被删除，无法操作！
        permissionService.deletePermission(CrmBizTypeEnum.CRM_CUSTOMER.getType(), customer.getId(),
                CrmPermissionLevelEnum.OWNER.getLevel());
    }

    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_RECEIVE_SUB_TYPE, bizNo = "{{#customer.id}}",
            success = CRM_CUSTOMER_RECEIVE_SUCCESS)
    public void receiveCustomerLog(CrmCustomerDO customer, String ownerUserName) {
        // 记录操作日志上下文
        LogRecordContext.putVariable("customer", customer);
        LogRecordContext.putVariable("ownerUserName", ownerUserName);
    }

    //======================= 查询相关 =======================

    @Override
    @CrmPermission(bizType = CrmBizTypeEnum.CRM_CUSTOMER, bizId = "#id", level = CrmPermissionLevelEnum.READ)
    public CrmCustomerDO getCustomer(Long id) {
        return customerMapper.selectById(id);
    }

    @Override
    public List<CrmCustomerDO> getCustomerList(Collection<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return customerMapper.selectByIds(ids);
    }

    @Override
    public PageResult<CrmCustomerDO> getCustomerPage(CrmCustomerPageReqVO pageReqVO, Long userId) {
        return customerMapper.selectPage(pageReqVO, userId);
    }

    @Override
    public PageResult<CrmCustomerDO> getPutPoolRemindCustomerPage(CrmCustomerPageReqVO pageVO, Long userId) {
        CrmCustomerPoolConfigDO poolConfig = customerPoolConfigService.getCustomerPoolConfig();
        if (ObjUtil.isNull(poolConfig)
                || Boolean.FALSE.equals(poolConfig.getEnabled())
                || Boolean.FALSE.equals(poolConfig.getNotifyEnabled())) {
            return PageResult.empty();
        }
        return customerMapper.selectPutPoolRemindCustomerPage(pageVO, poolConfig, userId);
    }

    @Override
    public Long getPutPoolRemindCustomerCount(Long userId) {
        CrmCustomerPoolConfigDO poolConfig = customerPoolConfigService.getCustomerPoolConfig();
        if (ObjUtil.isNull(poolConfig)
                || Boolean.FALSE.equals(poolConfig.getEnabled())
                || Boolean.FALSE.equals(poolConfig.getNotifyEnabled())) {
            return 0L;
        }
        CrmCustomerPageReqVO pageVO = new CrmCustomerPageReqVO()
                .setPool(null)
                .setContactStatus(CrmCustomerPageReqVO.CONTACT_TODAY)
                .setSceneType(CrmSceneTypeEnum.OWNER.getType());
        return customerMapper.selectPutPoolRemindCustomerCount(pageVO, poolConfig, userId);
    }

    @Override
    public Long getTodayContactCustomerCount(Long userId) {
        return customerMapper.selectCountByTodayContact(userId);
    }

    @Override
    public Long getFollowCustomerCount(Long userId) {
        return customerMapper.selectCountByFollow(userId);
    }

    // ======================= 校验相关 =======================

    private void validateCustomerForCreate(CrmCustomerImportExcelVO importCustomer) {
        // 校验客户名称不能为空
        if (StrUtil.isEmptyIfStr(importCustomer.getName())) {
            throw exception(CUSTOMER_CREATE_NAME_NOT_NULL);
        }
        if (StrUtil.isNotBlank(importCustomer.getCountryCode()) && importCustomer.getCountryCode().length() > 8) {
            throw new ServiceException(400, "国家/地区请填写二字码（如 US、DE）");
        }
        if (StrUtil.isNotBlank(importCustomer.getDemandProduct()) && importCustomer.getDemandProduct().length() > 255) {
            throw new ServiceException(400, "需求产品不能超过 255 个字符");
        }
        if (StrUtil.isNotBlank(importCustomer.getFormSource()) && importCustomer.getFormSource().length() > 128) {
            throw new ServiceException(400, "表单来源不能超过 128 个字符");
        }
    }

    /**
     * 校验客户是否被引用
     *
     * @param id 客户编号
     */
    private void validateCustomerReference(Long id) {
        if (contactService.getContactCountByCustomerId(id) > 0) {
            throw exception(CUSTOMER_DELETE_FAIL_HAVE_REFERENCE, CrmBizTypeEnum.CRM_CONTACT.getName());
        }
        if (businessService.getBusinessCountByCustomerId(id) > 0) {
            throw exception(CUSTOMER_DELETE_FAIL_HAVE_REFERENCE, CrmBizTypeEnum.CRM_BUSINESS.getName());
        }
        if (contractService.getContractCountByCustomerId(id) > 0) {
            throw exception(CUSTOMER_DELETE_FAIL_HAVE_REFERENCE, CrmBizTypeEnum.CRM_CONTRACT.getName());
        }
    }

    /**
     * 校验客户是否存在
     *
     * @param id 客户 id
     */
    @Override
    public void validateCustomer(Long id) {
        validateCustomerExists(id);
    }

    private void validateCustomerOwnerExists(CrmCustomerDO customer, Boolean pool) {
        if (customer == null) { // 防御一下
            throw exception(CUSTOMER_NOT_EXISTS);
        }
        // 校验是否为公海数据
        if (pool && customer.getOwnerUserId() == null) {
            throw exception(CUSTOMER_IN_POOL, customer.getName());
        }
        // 负责人已存在
        if (!pool && customer.getOwnerUserId() != null) {
            throw exception(CUSTOMER_OWNER_EXISTS, customer.getName());
        }
    }

    private CrmCustomerDO validateCustomerExists(Long id) {
        CrmCustomerDO customerDO = customerMapper.selectById(id);
        if (customerDO == null) {
            throw exception(CUSTOMER_NOT_EXISTS);
        }
        return customerDO;
    }

    private void validateCustomerIsLocked(CrmCustomerDO customer, Boolean pool) {
        if (customer.getLockStatus()) {
            throw exception(pool ? CUSTOMER_LOCKED_PUT_POOL_FAIL : CUSTOMER_LOCKED, customer.getName());
        }
    }

    private void validateCustomerDeal(CrmCustomerDO customer) {
        if (customer.getDealStatus()) {
            throw exception(CUSTOMER_ALREADY_DEAL);
        }
    }

    /**
     * 校验用户拥有的客户数量，是否到达上限
     *
     * @param userId   用户编号
     * @param newCount 附加数量
     */
    private void validateCustomerExceedOwnerLimit(Long userId, int newCount) {
        List<CrmCustomerLimitConfigDO> limitConfigs = customerLimitConfigService.getCustomerLimitConfigListByUserId(
                CUSTOMER_OWNER_LIMIT.getType(), userId);
        if (CollUtil.isEmpty(limitConfigs)) {
            return;
        }
        Long ownerCount = customerMapper.selectCountByDealStatusAndOwnerUserId(null, userId);
        Long dealOwnerCount = customerMapper.selectCountByDealStatusAndOwnerUserId(true, userId);
        limitConfigs.forEach(limitConfig -> {
            long nowCount = limitConfig.getDealCountEnabled() ? ownerCount : ownerCount - dealOwnerCount;
            if (nowCount + newCount > limitConfig.getMaxCount()) {
                throw exception(CUSTOMER_OWNER_EXCEED_LIMIT);
            }
        });
    }

    /**
     * 校验用户锁定的客户数量，是否到达上限
     *
     * @param userId 用户编号
     */
    private void validateCustomerExceedLockLimit(Long userId) {
        List<CrmCustomerLimitConfigDO> limitConfigs = customerLimitConfigService.getCustomerLimitConfigListByUserId(
                CUSTOMER_LOCK_LIMIT.getType(), userId);
        if (CollUtil.isEmpty(limitConfigs)) {
            return;
        }
        Long lockCount = customerMapper.selectCountByLockStatusAndOwnerUserId(true, userId);
        Integer maxCount = CollectionUtils.getMaxValue(limitConfigs, CrmCustomerLimitConfigDO::getMaxCount);
        assert maxCount != null;
        if (lockCount >= maxCount) {
            throw exception(CUSTOMER_LOCK_EXCEED_LIMIT);
        }
    }

    private static final String[] DEFAULT_PALETTE = {
            "#0071E3", "#34C759", "#FF9500", "#AF52DE", "#5856D6", "#0D9488", "#FF2D55", "#FF3B30"
    };

    /** 导入兜底保护：单行客户最多 50 个标签，避免 tag_ids varchar(2000) 被超长拼接 */
    static final int IMPORT_MAX_TAGS_PER_CUSTOMER = 50;
    static final int IMPORT_TAG_NAME_MAX_LENGTH = 100;
    static final int IMPORT_NATURE_NAME_MAX_LENGTH = 100;
    /** 客户标签多值分隔符：英文/中文逗号、顿号、英文/中文分号、换行（Excel 单元格内换行） */
    private static final java.util.regex.Pattern IMPORT_VALUE_SEPARATOR =
            java.util.regex.Pattern.compile("[,，、;；\\r\\n]+");

    /**
     * 解析 Excel「客户标签」：多选，支持英文逗号 / 中文逗号 / 顿号 / 分号分隔。
     * 忽略空段与大小写重复，保留首次出现顺序；单个名称截断到 100 字符；超过 50 个直接报格式错误（不静默截断）。
     */
    static List<String> parseImportTagNames(String raw) {
        if (StrUtil.isBlank(raw)) {
            return new ArrayList<>();
        }
        String cleaned = stripInvisible(raw);
        if (StrUtil.isBlank(cleaned)) {
            return new ArrayList<>();
        }
        LinkedHashMap<String, String> uniqueNames = new LinkedHashMap<>();
        for (String part : IMPORT_VALUE_SEPARATOR.split(cleaned)) {
            String name = StrUtil.subPre(StrUtil.trim(stripInvisible(part)), IMPORT_TAG_NAME_MAX_LENGTH);
            if (StrUtil.isBlank(name)) {
                continue;
            }
            uniqueNames.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
        }
        if (uniqueNames.size() > IMPORT_MAX_TAGS_PER_CUSTOMER) {
            throw new ServiceException(400, "客户标签每行最多 " + IMPORT_MAX_TAGS_PER_CUSTOMER
                    + " 个，请精简后重新导入");
        }
        return new ArrayList<>(uniqueNames.values());
    }

    /**
     * 解析 Excel「客户性质」：单选。若填写了多个值（逗号/顿号/分号分隔出多个非空值）则拒绝该行，
     * 不静默丢掉后面的值、不把组合串当成一个性质；名称中的斜杠（如「分销商/批发商」）视为名称本身。
     */
    static String parseImportNatureName(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String cleaned = stripInvisible(raw);
        if (StrUtil.isBlank(cleaned)) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (String part : IMPORT_VALUE_SEPARATOR.split(cleaned)) {
            String name = StrUtil.trim(stripInvisible(part));
            if (StrUtil.isNotBlank(name)) {
                names.add(name);
            }
        }
        if (names.isEmpty()) {
            return null;
        }
        if (names.size() > 1) {
            throw new ServiceException(400, "客户性质为单选，只能填写一个客户性质");
        }
        return StrUtil.subPre(names.get(0), IMPORT_NATURE_NAME_MAX_LENGTH);
    }

    /**
     * 将已解析的标签名称匹配到已有标签，未创建的自动新增（同一企业、同一字段同名只建一次）。
     * 与客户性质使用完全独立的表与内存索引，允许同名但互不影响。
     */
    List<Long> resolveOrCreateTagIds(List<String> names, Map<String, Long> byName) {
        if (CollUtil.isEmpty(names)) {
            return new ArrayList<>();
        }
        List<Long> ids = new ArrayList<>();
        for (String rawName : names) {
            String name = StrUtil.subPre(StrUtil.trim(stripInvisible(StrUtil.nullToEmpty(rawName))),
                    IMPORT_TAG_NAME_MAX_LENGTH);
            if (StrUtil.isBlank(name)) {
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            Long id = byName.get(key);
            if (id == null) {
                cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO created =
                        cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO.builder()
                                .name(name)
                                .parentId(cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO.PARENT_ID_ROOT)
                                .color(DEFAULT_PALETTE[Math.floorMod(name.hashCode(), DEFAULT_PALETTE.length)])
                                .sort(0)
                                .build();
                crmTagMapper.insert(created);
                id = created.getId();
                if (id == null) {
                    continue;
                }
                byName.put(key, id);
            }
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** Excel 导入「客户性质」匹配/新增：单选，与标签完全独立 */
    Long resolveOrCreateNatureId(String rawName, Map<String, Long> byName) {
        String name = StrUtil.subPre(StrUtil.trim(stripInvisible(StrUtil.nullToEmpty(rawName))),
                IMPORT_NATURE_NAME_MAX_LENGTH);
        if (StrUtil.isBlank(name)) {
            return null;
        }
        String key = name.toLowerCase(Locale.ROOT);
        Long existingId = byName.get(key);
        if (existingId != null) {
            return existingId;
        }
        cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO created =
                cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO.builder()
                        .name(name)
                        .color(DEFAULT_PALETTE[Math.floorMod(name.hashCode(), DEFAULT_PALETTE.length)])
                        .sort(0)
                        .build();
        crmCustomerNatureMapper.insert(created);
        if (created.getId() != null) {
            byName.put(key, created.getId());
        }
        return created.getId();
    }

    /**
     * 获得自身的代理对象，解决 AOP 生效问题
     *
     * @return 自己
     */
    private CrmCustomerServiceImpl getSelf() {
        return SpringUtil.getBean(getClass());
    }

}
