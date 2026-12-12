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
import java.util.*;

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
    private cn.iocoder.yudao.module.crm.service.demandproduct.CrmDemandProductService demandProductService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    @LogRecord(type = CRM_CUSTOMER_TYPE, subType = CRM_CUSTOMER_CREATE_SUB_TYPE, bizNo = "{{#customer.id}}",
            success = CRM_CUSTOMER_CREATE_SUCCESS)
    public Long createCustomer(CrmCustomerSaveReqVO createReqVO, Long userId) {
        createReqVO.setId(null);
        // 1. 校验拥有客户是否到达上限（实际负责人为当前创建人 userId）
        validateCustomerExceedOwnerLimit(userId, 1);

        // 2. 插入客户（若传了需求产品 ID 列表，则自动按选项表生成标准化展示文案）
        CrmCustomerDO customer = initCustomer(createReqVO, userId);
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
        return BeanUtils.toBean(customer, CrmCustomerDO.class).setOwnerUserId(ownerUserId)
                .setOwnerTime(LocalDateTime.now());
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

        // 2. 更新客户
        CrmCustomerDO updateObj = BeanUtils.toBean(updateReqVO, CrmCustomerDO.class);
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
        java.util.List<Long> tags = tagIds == null ? new java.util.ArrayList<>()
                : new java.util.ArrayList<>(new java.util.LinkedHashSet<>(tagIds.stream().filter(java.util.Objects::nonNull).toList()));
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
            return doImportCustomerList(importCustomers, importReqVO);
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

        // 预加载当前租户已有客户，建立多维度去重索引（电话/WhatsApp > 邮箱 > 客户名称），同时防止同一份 Excel 内重复行
        Map<String, CrmCustomerDO> existingByPhone = new HashMap<>();
        Map<String, CrmCustomerDO> existingByEmail = new HashMap<>();
        Map<String, CrmCustomerDO> existingByName = new HashMap<>();
        // 只查判重/合并需要的列（避免把整个客户表所有字段载入内存；10 万客户时内存占用降到约 1/10）
        List<CrmCustomerDO> tenantCustomers = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                        CrmCustomerDO::getWhatsapp, CrmCustomerDO::getMobile, CrmCustomerDO::getTelephone,
                        CrmCustomerDO::getEmail, CrmCustomerDO::getOwnerUserId,
                        CrmCustomerDO::getDemandProduct, CrmCustomerDO::getDemandProductIds));
        if (CollUtil.isNotEmpty(tenantCustomers)) {
            for (CrmCustomerDO existing : tenantCustomers) {
                indexCustomerForDedup(existing, existingByPhone, existingByEmail, existingByName);
            }
        }

        // 逐条处理（带原始 Excel 行号，避免空行或同名跳过导致计数偏移）
        CrmCustomerImportRespVO respVO = CrmCustomerImportRespVO.builder().createCustomerNames(new ArrayList<>())
                .updateCustomerNames(new ArrayList<>()).failureCustomerNames(new LinkedHashMap<>()).build();
        for (Map.Entry<Integer, CrmCustomerImportExcelVO> entry : indexedRows) {
            final int rowNo = entry.getKey();
            CrmCustomerImportExcelVO importCustomer = entry.getValue();
            // 清洗首尾空白并规范国家二字码为大写，避免匹配与展示异常
            importCustomer.setName(StrUtil.trim(importCustomer.getName()));
            if (importCustomer.getMobile() != null) {
                importCustomer.setMobile(cleanPhoneText(importCustomer.getMobile()));
            }
            if (importCustomer.getTelephone() != null) {
                importCustomer.setTelephone(cleanPhoneText(importCustomer.getTelephone()));
            }
            if (importCustomer.getEmail() != null) {
                importCustomer.setEmail(StrUtil.trim(importCustomer.getEmail()));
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
                importCustomer.setCompanyName(StrUtil.trim(importCustomer.getCompanyName()));
            }
            if (importCustomer.getWebsite() != null) {
                importCustomer.setWebsite(StrUtil.trim(importCustomer.getWebsite()));
            }
            // 统一按数据库列宽截断（Excel 单元格可达 32767 字符；避免写库报 Data truncation，
            // 更不能出现「权限已转移、客户却没写成」的半更新）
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
            // 校验，判断是否有不符合的原因
            try {
                validateCustomerForCreate(importCustomer);
            } catch (ServiceException ex) {
                putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo, ex.getMessage());
                continue;
            }
            // 解析每行负责人：优先按 Excel「负责人」姓名匹配，留空则回退导入表单选择的默认负责人
            Long rowOwnerUserId = importReqVO.getOwnerUserId();
            String excelOwner = StrUtil.trim(importCustomer.getOwnerUserName());
            if (StrUtil.isNotBlank(excelOwner)) {
                Long matchedId = userByNickname.get(excelOwner.toLowerCase(Locale.ROOT));
                if (matchedId == null) {
                    putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo,
                            "未找到负责人「" + excelOwner + "」，请核对公司成员姓名");
                    continue;
                }
                rowOwnerUserId = matchedId;
            }
            // 没有分配权限的普通成员：只能把客户挂在自己名下，避免通过导入把客户塞给/抢到同事名下
            if (!isImportAdmin && rowOwnerUserId != null && !Objects.equals(rowOwnerUserId, operatorUserId)) {
                putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo,
                        "没有分配客户的权限，只能把负责人填为自己或留空");
                continue;
            }

            try {
                // 多维度判重：电话/WhatsApp > 邮箱 > 客户名称
                CrmCustomerDO existCustomer = null;
                String matchedBy = null;
                for (String phoneKey : extractPhoneKeys(importCustomer.getWhatsapp(),
                        importCustomer.getMobile(), importCustomer.getTelephone())) {
                    CrmCustomerDO hit = existingByPhone.get(phoneKey);
                    if (hit != null) {
                        existCustomer = hit;
                        matchedBy = "电话/WhatsApp";
                        break;
                    }
                }
                if (existCustomer == null) {
                    String emailKey = normalizeEmailKey(importCustomer.getEmail());
                    if (emailKey != null) {
                        CrmCustomerDO hit = existingByEmail.get(emailKey);
                        if (hit != null) {
                            existCustomer = hit;
                            matchedBy = "邮箱";
                        }
                    }
                }
                if (existCustomer == null) {
                    String nameKey = normalizeNameKey(importCustomer.getName());
                    // 名称是弱唯一键：太短的名字（如「李」「Li」）不参与判重，避免大面积误合并
                    if (nameKey != null && nameKey.length() >= 3) {
                        CrmCustomerDO hit = existingByName.get(nameKey);
                        // 同名但公司名不同，视为不同客户（不合并，按新客户创建，避免把两家公司合成一个）
                        boolean companyConflict = hit != null
                                && StrUtil.isNotBlank(importCustomer.getCompanyName())
                                && StrUtil.isNotBlank(hit.getCompanyName())
                                && !importCustomer.getCompanyName().trim().equalsIgnoreCase(hit.getCompanyName().trim());
                        if (hit != null && !companyConflict) {
                            existCustomer = hit;
                            matchedBy = "客户名称";
                        }
                    }
                }

                if (existCustomer == null) {
                    // 1.1 插入客户信息
                    CrmCustomerDO customer = initCustomer(importCustomer, rowOwnerUserId);
                    if (StrUtil.isNotBlank(importCustomer.getDemandProduct())) {
                        List<Long> prodIds = demandProductService.resolveExistingByText(importCustomer.getDemandProduct());
                        if (CollUtil.isNotEmpty(prodIds)) {
                            customer.setDemandProductIds(prodIds);
                            customer.setDemandProduct(demandProductService.formatDisplayNames(prodIds));
                        }
                    }
                    if (StrUtil.isNotBlank(importCustomer.getContactLastContent())) {
                        customer.setContactLastContent(importCustomer.getContactLastContent().trim())
                                .setFollowUpStatus(true)
                                .setContactLastTime(LocalDateTime.now());
                    }
                    customerMapper.insert(customer);
                    indexCustomerForDedup(customer, existingByPhone, existingByEmail, existingByName);
                    respVO.getCreateCustomerNames().add(importCustomer.getName());
                    // 1.2 创建数据权限
                    if (rowOwnerUserId != null) {
                        permissionService.createPermission(new CrmPermissionCreateReqBO().setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                                .setBizId(customer.getId()).setUserId(rowOwnerUserId).setLevel(CrmPermissionLevelEnum.OWNER.getLevel()));
                    }
                    // 1.3 记录操作日志
                    getSelf().importCustomerLog(customer, false);
                    continue;
                }

                // 情况二：命中重复客户，判断是否允许合并补全
                if (!Boolean.TRUE.equals(importReqVO.getUpdateSupport())) {
                    putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo,
                            StrUtil.format("与已有客户「{}」的{}重复，已跳过", existCustomer.getName(), matchedBy));
                    continue;
                }
                // 非管理员禁止通过 Excel 覆盖或抢占其他同事名下的客户
                if (!isImportAdmin && existCustomer.getOwnerUserId() != null
                        && !Objects.equals(existCustomer.getOwnerUserId(), operatorUserId)) {
                    putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo,
                            StrUtil.format("与同事名下已有客户「{}」的{}重复，无权覆盖修改", existCustomer.getName(), matchedBy));
                    continue;
                }
                // 2.1 无损合并更新：仅用 Excel 非空字段补全/更新，绝不把老客户已有资料覆盖成空
                CrmCustomerDO updateCustomer = new CrmCustomerDO().setId(existCustomer.getId());
                // 若原客户名称为空、或仅为号码/「未命名客户」等占位名，且导入行提供了真实姓名，则自动补全真实姓名
                if (isPlaceholderCustomerName(existCustomer.getName())
                        && StrUtil.isNotBlank(importCustomer.getName())
                        && !isPlaceholderCustomerName(importCustomer.getName())) {
                    updateCustomer.setName(importCustomer.getName());
                    existCustomer.setName(importCustomer.getName());
                }
                // 弱匹配保护：仅按「客户名称」命中的，可能是同名不同人，
                // 绝不能覆盖老客户已有的手机号/WhatsApp/邮箱（否则客户原联系方式永久丢失），只能补空字段
                boolean weakNameMatch = "客户名称".equals(matchedBy);
                if (StrUtil.isNotBlank(importCustomer.getMobile())
                        && (!weakNameMatch || StrUtil.isBlank(existCustomer.getMobile()))) {
                    updateCustomer.setMobile(importCustomer.getMobile());
                    existCustomer.setMobile(importCustomer.getMobile());
                }
                if (StrUtil.isNotBlank(importCustomer.getTelephone())
                        && (!weakNameMatch || StrUtil.isBlank(existCustomer.getTelephone()))) {
                    updateCustomer.setTelephone(importCustomer.getTelephone());
                    existCustomer.setTelephone(importCustomer.getTelephone());
                }
                if (StrUtil.isNotBlank(importCustomer.getWhatsapp())
                        && (!weakNameMatch || StrUtil.isBlank(existCustomer.getWhatsapp()))) {
                    updateCustomer.setWhatsapp(importCustomer.getWhatsapp());
                    existCustomer.setWhatsapp(importCustomer.getWhatsapp());
                }
                if (StrUtil.isNotBlank(importCustomer.getEmail())
                        && (!weakNameMatch || StrUtil.isBlank(existCustomer.getEmail()))) {
                    updateCustomer.setEmail(importCustomer.getEmail());
                    existCustomer.setEmail(importCustomer.getEmail());
                }
                if (StrUtil.isNotBlank(importCustomer.getQq())) {
                    updateCustomer.setQq(importCustomer.getQq());
                }
                if (StrUtil.isNotBlank(importCustomer.getWechat())) {
                    updateCustomer.setWechat(importCustomer.getWechat());
                }
                if (importCustomer.getAreaId() != null) {
                    updateCustomer.setAreaId(importCustomer.getAreaId());
                }
                if (StrUtil.isNotBlank(importCustomer.getDetailAddress())) {
                    updateCustomer.setDetailAddress(importCustomer.getDetailAddress());
                }
                if (importCustomer.getIndustryId() != null) {
                    updateCustomer.setIndustryId(importCustomer.getIndustryId());
                }
                if (importCustomer.getLevel() != null) {
                    updateCustomer.setLevel(importCustomer.getLevel());
                }
                if (importCustomer.getSource() != null) {
                    updateCustomer.setSource(importCustomer.getSource());
                }
                if (StrUtil.isNotBlank(importCustomer.getFormSource())) {
                    updateCustomer.setFormSource(importCustomer.getFormSource());
                }
                if (StrUtil.isNotBlank(importCustomer.getCompanyName())) {
                    updateCustomer.setCompanyName(importCustomer.getCompanyName());
                }
                if (StrUtil.isNotBlank(importCustomer.getCountryCode())) {
                    updateCustomer.setCountryCode(importCustomer.getCountryCode());
                }
                if (StrUtil.isNotBlank(importCustomer.getWebsite())) {
                    updateCustomer.setWebsite(importCustomer.getWebsite());
                }
                if (StrUtil.isNotBlank(importCustomer.getRemark())) {
                    String newNote = importCustomer.getRemark().trim();
                    String oldRemark = StrUtil.nullToEmpty(existCustomer.getRemark());
                    if (StrUtil.isBlank(oldRemark)) {
                        updateCustomer.setRemark(newNote);
                        existCustomer.setRemark(newNote);
                    } else if (!oldRemark.contains(newNote)) {
                        String mergedRemark = StrUtil.subPre(oldRemark + "\n" + newNote, 500);
                        updateCustomer.setRemark(mergedRemark);
                        existCustomer.setRemark(mergedRemark);
                    }
                }
                // 需求产品取并集合并（保留老客户已选产品 + 追加本次导入的新产品）
                if (StrUtil.isNotBlank(importCustomer.getDemandProduct())) {
                    List<Long> incomingIds = demandProductService.resolveExistingByText(importCustomer.getDemandProduct());
                    if (CollUtil.isNotEmpty(incomingIds)) {
                        Set<Long> mergedSet = new LinkedHashSet<>();
                        if (CollUtil.isNotEmpty(existCustomer.getDemandProductIds())) {
                            mergedSet.addAll(existCustomer.getDemandProductIds());
                        } else if (StrUtil.isNotBlank(existCustomer.getDemandProduct())) {
                            mergedSet.addAll(demandProductService.resolveExistingByText(existCustomer.getDemandProduct()));
                        }
                        mergedSet.addAll(incomingIds);
                        List<Long> mergedIds = new ArrayList<>(mergedSet);
                        String mergedNames = demandProductService.formatDisplayNames(mergedIds);
                        updateCustomer.setDemandProductIds(mergedIds);
                        updateCustomer.setDemandProduct(mergedNames);
                        existCustomer.setDemandProductIds(mergedIds);
                        existCustomer.setDemandProduct(mergedNames);
                    }
                }
                if (StrUtil.isNotBlank(importCustomer.getContactLastContent())) {
                    updateCustomer.setContactLastContent(StrUtil.subPre(importCustomer.getContactLastContent().trim(), 1024))
                            .setFollowUpStatus(true)
                            .setContactLastTime(LocalDateTime.now());
                }
                if (StrUtil.isNotBlank(excelOwner) && rowOwnerUserId != null
                        && !Objects.equals(rowOwnerUserId, existCustomer.getOwnerUserId())) {
                    updateCustomer.setOwnerUserId(rowOwnerUserId).setOwnerTime(LocalDateTime.now());
                    if (existCustomer.getOwnerUserId() == null) {
                        permissionService.createPermission(new CrmPermissionCreateReqBO()
                                .setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                                .setBizId(existCustomer.getId())
                                .setUserId(rowOwnerUserId)
                                .setLevel(CrmPermissionLevelEnum.OWNER.getLevel()));
                    } else {
                        permissionService.transferPermission(new CrmPermissionTransferReqBO(
                                existCustomer.getOwnerUserId(),
                                CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                                existCustomer.getId(),
                                rowOwnerUserId,
                                null));
                    }
                    existCustomer.setOwnerUserId(rowOwnerUserId);
                }
                customerMapper.updateById(updateCustomer);
                indexCustomerForDedup(existCustomer, existingByPhone, existingByEmail, existingByName);
                respVO.getUpdateCustomerNames().add(existCustomer.getName());
                // 2.2 记录操作日志
                getSelf().importCustomerLog(existCustomer, true);
            } catch (ServiceException ex) {
                putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo, ex.getMessage());
            } catch (Exception ex) {
                log.warn("[importCustomerList][导入客户({})失败]", importCustomer.getName(), ex);
                putImportFailure(respVO.getFailureCustomerNames(), importCustomer.getName(), rowNo, "数据格式有误，请核对字段长度与格式");
            }
        }
        return respVO;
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

    private static String cleanPhoneText(String raw) {
        String s = StrUtil.trim(raw);
        if (s == null) {
            return null;
        }
        // Excel 数字单元格有时会带 .0 后缀（如 13800138000.0），先去掉避免误变成多一位 0
        if (s.matches("^[+]?\\d+\\.0+$")) {
            s = s.replaceFirst("\\.0+$", "");
        }
        return s;
    }

    private static List<String> extractPhoneKeys(String... rawPhones) {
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

    private static String normalizeEmailKey(String rawEmail) {
        String e = StrUtil.trim(StrUtil.nullToEmpty(rawEmail)).toLowerCase(Locale.ROOT);
        return e.contains("@") ? e : null;
    }

    private static String normalizeNameKey(String rawName) {
        String n = StrUtil.trim(StrUtil.nullToEmpty(rawName)).toLowerCase(Locale.ROOT);
        return n.isEmpty() ? null : n;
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

    /**
     * 获得自身的代理对象，解决 AOP 生效问题
     *
     * @return 自己
     */
    private CrmCustomerServiceImpl getSelf() {
        return SpringUtil.getBean(getClass());
    }

}
