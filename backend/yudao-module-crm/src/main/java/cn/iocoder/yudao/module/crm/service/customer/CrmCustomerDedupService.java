package cn.iocoder.yudao.module.crm.service.customer;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.crm.controller.admin.dedup.vo.CrmDuplicateGroupRespVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.business.CrmBusinessDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.contact.CrmContactDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.permission.CrmOwnerRecordDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.receivable.CrmReceivableDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.receivable.CrmReceivablePlanDO;
import cn.iocoder.yudao.module.crm.dal.mysql.business.CrmBusinessMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.contact.CrmContactMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.contract.CrmContractMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.followup.CrmFollowUpRecordMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.permission.CrmOwnerRecordMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.receivable.CrmReceivableMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.receivable.CrmReceivablePlanMapper;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.service.demandproduct.CrmDemandProductService;
import cn.iocoder.yudao.module.crm.service.permission.CrmPermissionService;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 历史重复客户扫描与安全合并服务：
 * 1. 按与导入/新建一致的规则（邮箱、联系电话、名称且非不同公司）用并查集聚类历史重复客户；
 * 2. 合并时保留主客户，自动补全空白字段与备注，并将所有 CRM/聊天/邮件/背调关联外键迁移至主客户后再逻辑删除重复行。
 */
@Service
@Slf4j
public class CrmCustomerDedupService {

    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    private CrmClueMapper clueMapper;
    @Resource
    private CrmContactMapper contactMapper;
    @Resource
    private CrmBusinessMapper businessMapper;
    @Resource
    private CrmContractMapper contractMapper;
    @Resource
    private CrmReceivableMapper receivableMapper;
    @Resource
    private CrmReceivablePlanMapper receivablePlanMapper;
    @Resource
    private CrmFollowUpRecordMapper followUpRecordMapper;
    @Resource
    private CrmPermissionService permissionService;
    @Resource
    private CrmOwnerRecordMapper ownerRecordMapper;
    @Resource
    private CrmDemandProductService demandProductService;
    @Resource
    private AdminUserApi adminUserApi;
    @Resource
    private PermissionCommonApi permissionApi;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Autowired(required = false)
    private List<CrmCustomerMergeHook> mergeHooks;

    /** 扫描历史重复客户分组：默认仅扫描自己名下客户；管理员或全公司数据权限可传 scope=all */
    public List<CrmDuplicateGroupRespVO> scanDuplicateGroups(String scope) {
        Long ownerFilterId = resolveEffectiveOwnerId(scope);
        List<CrmCustomerDO> all = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                        CrmCustomerDO::getEmail, CrmCustomerDO::getWhatsapp, CrmCustomerDO::getMobile,
                        CrmCustomerDO::getTelephone, CrmCustomerDO::getDemandProduct, CrmCustomerDO::getSource,
                        CrmCustomerDO::getStage, CrmCustomerDO::getDealStatus, CrmCustomerDO::getOwnerUserId,
                        CrmCustomerDO::getRemark, CrmCustomerDO::getCountryCode, CrmCustomerDO::getCreateTime)
                // 注意：.select(...) 后返回的是 base LambdaQueryWrapper，不能链式调用 X 扩展的 eqIfPresent；用 MP 自带的 eq(condition,...)
                .eq(ownerFilterId != null, CrmCustomerDO::getOwnerUserId, ownerFilterId)
                .orderByAsc(CrmCustomerDO::getId));
        if (all.size() < 2) {
            return List.of();
        }
        List<DuplicateCluster> clusters = clusterDuplicates(all);
        if (clusters.isEmpty()) {
            return List.of();
        }

        // 批量查负责人昵称
        Set<Long> ownerIds = new HashSet<>();
        for (DuplicateCluster cluster : clusters) {
            for (CrmCustomerDO c : cluster.customers()) {
                if (c.getOwnerUserId() != null) {
                    ownerIds.add(c.getOwnerUserId());
                }
            }
        }
        Map<Long, AdminUserRespDTO> userMap = ownerIds.isEmpty() ? Map.of() : adminUserApi.getUserMap(ownerIds);

        List<CrmDuplicateGroupRespVO> result = new ArrayList<>(clusters.size());
        for (DuplicateCluster cluster : clusters) {
            Long recommended = pickRecommendedMaster(cluster.customers()).getId();
            List<CrmDuplicateGroupRespVO.Item> items = cluster.customers().stream()
                    .map(c -> {
                        AdminUserRespDTO owner = c.getOwnerUserId() == null ? null : userMap.get(c.getOwnerUserId());
                        return CrmDuplicateGroupRespVO.Item.builder()
                                .id(c.getId())
                                .name(c.getName())
                                .companyName(c.getCompanyName())
                                .email(c.getEmail())
                                .whatsapp(c.getWhatsapp())
                                .mobile(c.getMobile())
                                .telephone(c.getTelephone())
                                .demandProduct(c.getDemandProduct())
                                .source(c.getSource())
                                .stage(c.getStage())
                                .dealStatus(c.getDealStatus())
                                .ownerUserId(c.getOwnerUserId())
                                .ownerUserName(owner == null ? null : owner.getNickname())
                                .remark(c.getRemark())
                                .createTime(c.getCreateTime())
                                .build();
                    })
                    .toList();
            result.add(CrmDuplicateGroupRespVO.builder()
                    .reasons(cluster.reasons())
                    .recommendedMasterId(recommended)
                    .customers(items)
                    .build());
        }
        return result;
    }

    /** 将指定重复客户安全合并到主客户：scope=mine（默认）时主客户与重复客户都必须归当前登录人；scope=all 需管理员/全公司数据权限 */
    @Transactional(rollbackFor = Exception.class)
    public int mergeCustomers(Long masterId, List<Long> duplicateIds, String scope) {
        Long requiredOwnerId = resolveEffectiveOwnerId(scope);
        if (masterId == null || CollUtil.isEmpty(duplicateIds)) {
            throw new ServiceException(400, "请选择要保留的主客户和待合并的重复客户");
        }
        List<Long> cleanDupIds = duplicateIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(masterId))
                .distinct()
                .toList();
        if (cleanDupIds.isEmpty()) {
            throw new ServiceException(400, "待合并的重复客户列表不能为空");
        }

        return withMergeLock(() -> doMergeCustomers(masterId, cleanDupIds, requiredOwnerId));
    }

    /** 一键按推荐主记录安全合并全部重复客户分组（默认仅自己名下，管理员/全公司范围可传 scope=all） */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Integer> mergeAllDuplicates(String scope) {
        Long ownerFilterId = resolveEffectiveOwnerId(scope);
        return withMergeLock(() -> {
            List<CrmCustomerDO> all = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                    .select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                            CrmCustomerDO::getEmail, CrmCustomerDO::getWhatsapp, CrmCustomerDO::getMobile,
                            CrmCustomerDO::getTelephone, CrmCustomerDO::getDemandProduct, CrmCustomerDO::getSource,
                            CrmCustomerDO::getStage, CrmCustomerDO::getDealStatus, CrmCustomerDO::getOwnerUserId,
                            CrmCustomerDO::getRemark, CrmCustomerDO::getCountryCode, CrmCustomerDO::getCreateTime)
                    // 注意：.select(...) 后返回的是 base LambdaQueryWrapper，不能链式调用 X 扩展的 eqIfPresent；用 MP 自带的 eq(condition,...)
                .eq(ownerFilterId != null, CrmCustomerDO::getOwnerUserId, ownerFilterId)
                    .orderByAsc(CrmCustomerDO::getId));
            List<DuplicateCluster> clusters = clusterDuplicates(all);
            int groupCount = 0;
            int mergedCount = 0;
            int skippedNameOnlyGroups = 0;
            for (DuplicateCluster cluster : clusters) {
                // 一键合并只处理有电话/邮箱证据的组；仅同名的组（英文昵称重名、公司为空）误合并风险高，留给人工逐组确认
                if (!hasContactEvidence(cluster.reasons())) {
                    skippedNameOnlyGroups++;
                    continue;
                }
                CrmCustomerDO master = pickRecommendedMaster(cluster.customers());
                List<Long> dupIds = cluster.customers().stream()
                        .map(CrmCustomerDO::getId)
                        .filter(id -> !id.equals(master.getId()))
                        .toList();
                if (!dupIds.isEmpty()) {
                    mergedCount += doMergeCustomers(master.getId(), dupIds, ownerFilterId);
                    groupCount++;
                }
            }
            Map<String, Integer> res = new LinkedHashMap<>();
            res.put("groupCount", groupCount);
            res.put("mergedCount", mergedCount);
            res.put("skippedNameOnlyGroups", skippedNameOnlyGroups);
            return res;
        });
    }

    private int doMergeCustomers(Long masterId, List<Long> dupIds, Long requiredOwnerId) {
        CrmCustomerDO master = customerMapper.selectById(masterId);
        if (master == null) {
            throw new ServiceException(404, "主客户不存在或已被删除");
        }
        List<CrmCustomerDO> duplicates = customerMapper.selectByIds(dupIds);
        if (CollUtil.isEmpty(duplicates)) {
            return 0;
        }
        if (requiredOwnerId != null) {
            if (!Objects.equals(master.getOwnerUserId(), requiredOwnerId)) {
                throw new ServiceException(403, "仅可合并自己名下的重复客户");
            }
            for (CrmCustomerDO dup : duplicates) {
                if (!Objects.equals(dup.getOwnerUserId(), requiredOwnerId)) {
                    throw new ServiceException(403, "仅可合并自己名下的重复客户");
                }
            }
        }
        List<Long> actualDupIds = duplicates.stream()
                .map(CrmCustomerDO::getId)
                .filter(id -> !id.equals(masterId))
                .toList();
        if (actualDupIds.isEmpty()) {
            return 0;
        }

        // 1. 合并空白字段、需求产品、标签、备注与阶段到主客户（绝不丢失任何有效资料）
        CrmCustomerDO patch = buildMergedMasterPatch(master, duplicates);
        if (patch != null) {
            customerMapper.updateById(patch);
            // 合并后的 remark 可能新增/丢失黑板字段：以最终 remark 为准同步派生列（含 null / false 重置）
            customerMapper.syncDealBoardColumns(masterId,
                    patch.getRemark() != null ? patch.getRemark() : master.getRemark());
        }

        // 2. 迁移 CRM 模块全部关联外键到主客户
        clueMapper.update(null, new LambdaUpdateWrapper<CrmClueDO>()
                .in(CrmClueDO::getCustomerId, actualDupIds)
                .set(CrmClueDO::getCustomerId, masterId));
        contactMapper.update(null, new LambdaUpdateWrapper<CrmContactDO>()
                .in(CrmContactDO::getCustomerId, actualDupIds)
                .set(CrmContactDO::getCustomerId, masterId));
        businessMapper.update(null, new LambdaUpdateWrapper<CrmBusinessDO>()
                .in(CrmBusinessDO::getCustomerId, actualDupIds)
                .set(CrmBusinessDO::getCustomerId, masterId));
        contractMapper.update(null, new LambdaUpdateWrapper<CrmContractDO>()
                .in(CrmContractDO::getCustomerId, actualDupIds)
                .set(CrmContractDO::getCustomerId, masterId));
        receivableMapper.update(null, new LambdaUpdateWrapper<CrmReceivableDO>()
                .in(CrmReceivableDO::getCustomerId, actualDupIds)
                .set(CrmReceivableDO::getCustomerId, masterId));
        receivablePlanMapper.update(null, new LambdaUpdateWrapper<CrmReceivablePlanDO>()
                .in(CrmReceivablePlanDO::getCustomerId, actualDupIds)
                .set(CrmReceivablePlanDO::getCustomerId, masterId));
        followUpRecordMapper.update(null, new LambdaUpdateWrapper<CrmFollowUpRecordDO>()
                .eq(CrmFollowUpRecordDO::getBizType, CrmBizTypeEnum.CRM_CUSTOMER.getType())
                .in(CrmFollowUpRecordDO::getBizId, actualDupIds)
                .set(CrmFollowUpRecordDO::getBizId, masterId));
        // 负责人变更记录（含公海进出记录）也迁到主客户，保留历史
        ownerRecordMapper.update(null, new LambdaUpdateWrapper<CrmOwnerRecordDO>()
                .eq(CrmOwnerRecordDO::getBizType, CrmBizTypeEnum.CRM_CUSTOMER.getType())
                .in(CrmOwnerRecordDO::getBizId, actualDupIds)
                .set(CrmOwnerRecordDO::getBizId, masterId));

        // 3. 迁移外部模块（channel 会话、邮件、背调、案例等）外键到主客户
        if (CollUtil.isNotEmpty(mergeHooks)) {
            for (CrmCustomerMergeHook hook : mergeHooks) {
                hook.onCustomersMerged(masterId, actualDupIds);
            }
        }

        // 4. 逻辑删除被合并的重复客户并清理其数据权限
        customerMapper.deleteByIds(actualDupIds);
        for (Long dupId : actualDupIds) {
            permissionService.deletePermission(CrmBizTypeEnum.CRM_CUSTOMER.getType(), dupId);
        }

        log.info("[mergeCustomers] 合并重复客户完成 masterId={} mergedIds={}", masterId, actualDupIds);
        return actualDupIds.size();
    }

    private CrmCustomerDO buildMergedMasterPatch(CrmCustomerDO master, List<CrmCustomerDO> duplicates) {
        CrmCustomerDO patch = new CrmCustomerDO().setId(master.getId());
        boolean changed = false;

        String companyName = master.getCompanyName();
        String email = master.getEmail();
        String whatsapp = master.getWhatsapp();
        String mobile = master.getMobile();
        String telephone = master.getTelephone();
        String qq = master.getQq();
        String wechat = master.getWechat();
        String website = master.getWebsite();
        String countryCode = master.getCountryCode();
        String detailAddress = master.getDetailAddress();
        String formSource = master.getFormSource();
        String demandProduct = master.getDemandProduct();
        Set<Long> mergedProductIds = new LinkedHashSet<>(
                master.getDemandProductIds() == null ? List.of() : master.getDemandProductIds());
        Set<Long> mergedTagIds = new LinkedHashSet<>(
                master.getTagIds() == null ? List.of() : master.getTagIds());
        Long natureId = master.getNatureId();
        Integer stage = master.getStage();
        Boolean dealStatus = master.getDealStatus();
        Boolean starred = master.getStarred();
        LocalDateTime contactLastTime = master.getContactLastTime();
        String contactLastContent = master.getContactLastContent();
        StringBuilder remarkBuilder = new StringBuilder(StrUtil.nullToEmpty(master.getRemark()).trim());

        for (CrmCustomerDO dup : duplicates) {
            if (StrUtil.isBlank(companyName) && StrUtil.isNotBlank(dup.getCompanyName())) {
                companyName = dup.getCompanyName().trim();
                patch.setCompanyName(companyName);
                changed = true;
            }
            if (StrUtil.isBlank(email) && StrUtil.isNotBlank(dup.getEmail())) {
                email = dup.getEmail().trim();
                patch.setEmail(email);
                changed = true;
            }
            if (StrUtil.isBlank(whatsapp) && StrUtil.isNotBlank(dup.getWhatsapp())) {
                whatsapp = CrmCustomerServiceImpl.cleanPhoneText(dup.getWhatsapp());
                patch.setWhatsapp(whatsapp);
                changed = true;
            }
            if (StrUtil.isBlank(mobile) && StrUtil.isNotBlank(dup.getMobile())) {
                mobile = CrmCustomerServiceImpl.cleanPhoneText(dup.getMobile());
                patch.setMobile(mobile);
                changed = true;
            }
            if (StrUtil.isBlank(telephone) && StrUtil.isNotBlank(dup.getTelephone())) {
                telephone = CrmCustomerServiceImpl.cleanPhoneText(dup.getTelephone());
                patch.setTelephone(telephone);
                changed = true;
            }
            if (StrUtil.isBlank(qq) && StrUtil.isNotBlank(dup.getQq())) {
                qq = dup.getQq().trim();
                patch.setQq(qq);
                changed = true;
            }
            if (StrUtil.isBlank(wechat) && StrUtil.isNotBlank(dup.getWechat())) {
                wechat = dup.getWechat().trim();
                patch.setWechat(wechat);
                changed = true;
            }
            if (StrUtil.isBlank(website) && StrUtil.isNotBlank(dup.getWebsite())) {
                website = dup.getWebsite().trim();
                patch.setWebsite(website);
                changed = true;
            }
            if (StrUtil.isBlank(countryCode) && StrUtil.isNotBlank(dup.getCountryCode())) {
                countryCode = dup.getCountryCode().trim();
                patch.setCountryCode(countryCode);
                changed = true;
            }
            if (StrUtil.isBlank(detailAddress) && StrUtil.isNotBlank(dup.getDetailAddress())) {
                detailAddress = dup.getDetailAddress().trim();
                patch.setDetailAddress(detailAddress);
                changed = true;
            }
            if (StrUtil.isBlank(formSource) && StrUtil.isNotBlank(dup.getFormSource())) {
                formSource = dup.getFormSource().trim();
                patch.setFormSource(formSource);
                changed = true;
            }
            if (CollUtil.isNotEmpty(dup.getDemandProductIds())) {
                if (mergedProductIds.addAll(dup.getDemandProductIds())) {
                    List<Long> ids = new ArrayList<>(mergedProductIds);
                    patch.setDemandProductIds(ids);
                    String formatted = demandProductService.formatDisplayNames(ids);
                    if (StrUtil.isNotBlank(formatted)) {
                        demandProduct = formatted;
                        patch.setDemandProduct(demandProduct);
                    }
                    changed = true;
                }
            }
            if (StrUtil.isBlank(demandProduct) && StrUtil.isNotBlank(dup.getDemandProduct())) {
                demandProduct = dup.getDemandProduct().trim();
                patch.setDemandProduct(demandProduct);
                changed = true;
            }
            if (CollUtil.isNotEmpty(dup.getTagIds()) && mergedTagIds.addAll(dup.getTagIds())) {
                patch.setTagIds(new ArrayList<>(mergedTagIds));
                changed = true;
            }
            // 客户性质为单选：主客户为空时补全；主客户已有性质时不覆盖（与其它空白字段一致，不丢有效资料）
            if (natureId == null && dup.getNatureId() != null) {
                natureId = dup.getNatureId();
                patch.setNatureId(natureId);
                changed = true;
            }
            if (dup.getStage() != null && (stage == null || stageRank(dup.getStage()) > stageRank(stage))) {
                stage = dup.getStage();
                patch.setStage(stage);
                changed = true;
            }
            if (Boolean.TRUE.equals(dup.getDealStatus()) && !Boolean.TRUE.equals(dealStatus)) {
                dealStatus = Boolean.TRUE;
                patch.setDealStatus(Boolean.TRUE);
                changed = true;
            }
            if (Boolean.TRUE.equals(dup.getStarred()) && !Boolean.TRUE.equals(starred)) {
                starred = Boolean.TRUE;
                patch.setStarred(Boolean.TRUE);
                changed = true;
            }
            if (dup.getContactLastTime() != null
                    && (contactLastTime == null || dup.getContactLastTime().isAfter(contactLastTime))
                    && StrUtil.isNotBlank(dup.getContactLastContent())) {
                contactLastTime = dup.getContactLastTime();
                contactLastContent = dup.getContactLastContent();
                patch.setContactLastTime(contactLastTime).setContactLastContent(contactLastContent);
                changed = true;
            }
            String dupRemark = StrUtil.trim(dup.getRemark());
            if (StrUtil.isNotBlank(dupRemark) && !remarkBuilder.toString().contains(dupRemark)) {
                if (!remarkBuilder.isEmpty()) {
                    remarkBuilder.append('\n');
                }
                remarkBuilder.append(dupRemark);
                patch.setRemark(StrUtil.maxLength(remarkBuilder.toString(), 1000));
                changed = true;
            }
        }
        return changed ? patch : null;
    }

    /** 纯函数聚类：并查集找出所有重复客户分组（便于单测覆盖） */
    record DuplicateCluster(List<CrmCustomerDO> customers, List<String> reasons) {
    }

    /** 分组是否有电话/邮箱等强证据（仅同名不算；用于一键合并的安全门槛） */
    static boolean hasContactEvidence(List<String> reasons) {
        return reasons != null && (reasons.contains("联系电话") || reasons.contains("客户邮箱"));
    }

    static List<DuplicateCluster> clusterDuplicates(List<CrmCustomerDO> customers) {
        int n = customers.size();
        if (n < 2) {
            return List.of();
        }
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        // 记录每组命中的重复字段原因
        Map<Integer, Set<String>> edgeReasons = new HashMap<>();

        Map<String, Integer> byEmail = new HashMap<>();
        Map<String, Integer> byPhone = new HashMap<>();
        Map<String, List<Integer>> byName = new HashMap<>();

        for (int i = 0; i < n; i++) {
            CrmCustomerDO c = customers.get(i);
            String emailKey = CrmCustomerServiceImpl.normalizeEmailKey(c.getEmail());
            if (emailKey != null) {
                Integer prev = byEmail.putIfAbsent(emailKey, i);
                if (prev != null) {
                    union(parent, prev, i, "客户邮箱", edgeReasons);
                }
            }
            for (String phoneKey : CrmCustomerServiceImpl.extractPhoneKeys(c.getWhatsapp(), c.getMobile(), c.getTelephone())) {
                Integer prev = byPhone.putIfAbsent(phoneKey, i);
                if (prev != null) {
                    union(parent, prev, i, "联系电话", edgeReasons);
                }
            }
            String nameKey = CrmCustomerServiceImpl.normalizeNameKey(c.getName());
            if (nameKey != null) {
                List<Integer> sameNames = byName.computeIfAbsent(nameKey, k -> new ArrayList<>());
                for (Integer prev : sameNames) {
                    if (!CrmCustomerServiceImpl.isDifferentCompany(customers.get(prev).getCompanyName(), c.getCompanyName())) {
                        union(parent, prev, i, "客户名称", edgeReasons);
                        break;
                    }
                }
                sameNames.add(i);
            }
        }

        Map<Integer, List<CrmCustomerDO>> groups = new LinkedHashMap<>();
        Map<Integer, Set<String>> groupReasons = new HashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            groups.computeIfAbsent(root, k -> new ArrayList<>()).add(customers.get(i));
            Set<String> rs = edgeReasons.get(i);
            if (rs != null) {
                groupReasons.computeIfAbsent(root, k -> new LinkedHashSet<>()).addAll(rs);
            }
        }

        List<DuplicateCluster> clusters = new ArrayList<>();
        for (Map.Entry<Integer, List<CrmCustomerDO>> e : groups.entrySet()) {
            if (e.getValue().size() >= 2) {
                List<String> orderedReasons = new ArrayList<>();
                Set<String> rs = groupReasons.getOrDefault(e.getKey(), Set.of());
                for (String label : List.of("客户名称", "联系电话", "客户邮箱")) {
                    if (rs.contains(label)) {
                        orderedReasons.add(label);
                    }
                }
                clusters.add(new DuplicateCluster(e.getValue(), orderedReasons));
            }
        }
        // 按组内人数倒序、最新创建时间倒序排列
        clusters.sort((a, b) -> {
            int cmp = Integer.compare(b.customers().size(), a.customers().size());
            if (cmp != 0) {
                return cmp;
            }
            long maxIdA = a.customers().stream().mapToLong(c -> c.getId() == null ? 0L : c.getId()).max().orElse(0L);
            long maxIdB = b.customers().stream().mapToLong(c -> c.getId() == null ? 0L : c.getId()).max().orElse(0L);
            return Long.compare(maxIdB, maxIdA);
        });
        return clusters;
    }

    /** 推荐保留的主客户：已成交 > 有负责人 > 有需求产品 > 资料更完整 > 最早创建 */
    static CrmCustomerDO pickRecommendedMaster(List<CrmCustomerDO> group) {
        return group.stream().max(Comparator
                .comparingInt(CrmCustomerDedupService::masterScore)
                .thenComparing(c -> c.getId() == null ? Long.MAX_VALUE : -c.getId()))
                .orElse(group.get(0));
    }

    private static int masterScore(CrmCustomerDO c) {
        int score = 0;
        if (Boolean.TRUE.equals(c.getDealStatus())) score += 100;
        if (c.getOwnerUserId() != null) score += 30;
        if (StrUtil.isNotBlank(c.getDemandProduct())) score += 20;
        if (StrUtil.isNotBlank(c.getEmail())) score += 10;
        if (StrUtil.isNotBlank(c.getWhatsapp())) score += 10;
        if (StrUtil.isNotBlank(c.getMobile())) score += 10;
        if (StrUtil.isNotBlank(c.getCompanyName())) score += 10;
        if (StrUtil.isNotBlank(c.getCountryCode())) score += 5;
        if (StrUtil.isNotBlank(c.getRemark())) score += 10;
        if (c.getStage() != null && stageRank(c.getStage()) > 1) score += 5;
        return score;
    }

    /** 阶段先后顺序：1 新询盘 -> 7 明确需求 -> 2 已报价 -> 3 寄样测款 -> 4 升单跟进 -> 5 已成交 -> 6 复购维护 */
    private static int stageRank(Integer stage) {
        if (stage == null) {
            return 0;
        }
        return switch (stage) {
            case 1 -> 1;
            case 7 -> 2;
            case 2 -> 3;
            case 3 -> 4;
            case 4 -> 5;
            case 5 -> 6;
            case 6 -> 7;
            default -> stage;
        };
    }

    private static int find(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static void union(int[] parent, int a, int b, String reason, Map<Integer, Set<String>> edgeReasons) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
        edgeReasons.computeIfAbsent(a, k -> new LinkedHashSet<>()).add(reason);
        edgeReasons.computeIfAbsent(b, k -> new LinkedHashSet<>()).add(reason);
    }

    /** 是否允许「全公司」范围：CRM 管理员 / 租户管理员 / 超管，或部门数据权限为全部 */
    public boolean canDedupAllCompany() {
        if (CrmPermissionUtils.isCrmAdmin()) {
            return true;
        }
        Long loginUserId = SecurityFrameworkUtils.getLoginUserId();
        if (loginUserId == null || permissionApi == null) {
            return false;
        }
        DeptDataPermissionRespDTO perm = permissionApi.getDeptDataPermission(loginUserId);
        return perm != null && Boolean.TRUE.equals(perm.getAll());
    }

    private Long requireLoginUserId() {
        Long loginUserId = SecurityFrameworkUtils.getLoginUserId();
        if (loginUserId == null) {
            throw new ServiceException(401, "未获取到当前登录用户");
        }
        return loginUserId;
    }

    /** 解析生效的负责人过滤条件：null 表示全公司，非空表示仅限该负责人名下客户 */
    private Long resolveEffectiveOwnerId(String scope) {
        if ("all".equalsIgnoreCase(StrUtil.trim(scope))) {
            if (!canDedupAllCompany()) {
                throw new ServiceException(403, "当前账号仅支持扫描与清理自己名下的重复客户");
            }
            return null;
        }
        return requireLoginUserId();
    }

    private <T> T withMergeLock(java.util.function.Supplier<T> action) {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        String lockKey = "cgch:crm:merge:" + tenantId;
        Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, "1", Duration.ofMinutes(5));
        if (!Boolean.TRUE.equals(locked)) {
            throw new ServiceException(400, "重复客户合并正在进行中，请稍候再试");
        }
        try {
            return action.get();
        } finally {
            try {
                stringRedisTemplate.delete(lockKey);
            } catch (Exception ignore) {
            }
        }
    }

}
