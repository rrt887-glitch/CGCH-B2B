package cn.iocoder.yudao.module.crm.job.customer;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.framework.common.biz.system.tenant.TenantCommonApi;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import cn.iocoder.yudao.module.crm.service.customer.CrmTagLegacyRepairSupport;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 启动时修复「客户标签 / 客户性质」历史脏数据（同步执行、幂等、无异常时零写入）。
 *
 * <p>修复内容（每个租户内独立执行，写库由多租户插件自动带 tenant_id）：</p>
 * <ol>
 *     <li>组合标签（名称含中英文逗号、顿号、中英文分号、换行）：拆成单个标签；已有同名非组合标签
 *     （trim、忽略大小写、优先一级）复用，找不到则新建一级标签；</li>
 *     <li>同一父级下重名标签（trim、忽略大小写）：保留最小 id，其余映射到保留 id 后软删除；</li>
 *     <li>同一租户下重名性质（trim、忽略大小写）：保留最小 id，客户 nature_id 从重复 id 改到保留 id 后软删除；
 *     名称本身含分隔符的性质只 warn，不拆分、不删除、不参与重名合并；</li>
 *     <li>客户 tag_ids、线索 tag_ids：按「组合/重名 id -> 目标 id 列表」替换，过滤不存在或已软删除的标签 id
 *     （含本次将软删除的），再去重保序；只有结果变化时才 updateById；</li>
 *     <li>先更新客户 / 线索引用，最后才软删除组合标签、重名标签、重名性质：即使中途失败，下次启动仍可幂等续跑，
 *     不会出现「旧标签已删、客户引用还没来得及改」导致片段丢失；</li>
 *     <li>不修改：标签与性质同名的数据（两张表完全独立）、没有分隔符/重名/悬挂引用的数据。</li>
 * </ol>
 *
 * <p>注意：本修复没有原始导入记录可核对，只做可从数据本身证明正确的变换，不删除客户、不重命名任何标签/性质、
 * 不清理「性质引用悬挂」等其他异常；任何租户失败只记 error 日志，不影响应用启动与其他租户。</p>
 */
@Slf4j
@Component
public class CrmTagLegacyRepairRunner implements ApplicationRunner {

    /** 客户 / 线索分页游标大小（按 id 升序），避免一次把全租户数据读进内存 */
    private static final int BATCH_SIZE = 500;

    @Resource
    private TenantCommonApi tenantCommonApi;
    @Resource
    private CrmTagMapper tagMapper;
    @Resource
    private CrmCustomerNatureMapper natureMapper;
    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    private CrmClueMapper clueMapper;

    @Override
    public void run(ApplicationArguments args) {
        long startedAt = System.currentTimeMillis();
        int tenants = 0;
        int changedTenants = 0;
        try {
            List<Long> tenantIds = tenantCommonApi.getTenantIdList();
            if (CollUtil.isNotEmpty(tenantIds)) {
                for (Long tenantId : tenantIds) {
                    if (tenantId == null) {
                        continue;
                    }
                    tenants++;
                    try {
                        TenantRepairStats stats = new TenantRepairStats();
                        TenantUtils.execute(tenantId, () -> repairTenant(tenantId, stats));
                        if (stats.changed()) {
                            changedTenants++;
                        }
                    } catch (Throwable ex) {
                        // 单租户失败不影响其他租户与启动；修复本身幂等，下次启动会继续
                        log.error("[CrmTagLegacyRepair] 租户({}) 修复失败，已跳过（不影响启动；下次启动会继续重试，幂等）",
                                tenantId, ex);
                    }
                }
            }
            log.info("[CrmTagLegacyRepair] 启动修复结束 tenants={} changedTenants={} cost={}ms",
                    tenants, changedTenants, System.currentTimeMillis() - startedAt);
        } catch (Throwable ex) {
            log.error("[CrmTagLegacyRepair] 启动修复失败（不影响启动；下次启动会继续重试，幂等）", ex);
        }
    }

    /**
     * 修复单个租户。调用方已通过 {@link TenantUtils#execute(Long, Runnable)} 设置租户上下文，
     * 且所有 mapper 操作都会自动带 tenant_id 条件 / 写入 tenant_id。
     */
    private void repairTenant(Long tenantId, TenantRepairStats stats) {
        // ========== 1. 标签：读取当前所有启用标签（逻辑删除的已被过滤） ==========
        List<CrmTagDO> tags = tagMapper.selectListOrdered();
        if (tags == null) {
            tags = Collections.emptyList();
        }

        // ========== 2. 重名标签（同一 parentId + trim 忽略大小写）：保留最小 id，其余准备映射/软删除 ==========
        Map<Long, Long> duplicateTagMap = CrmTagLegacyRepairSupport.planDuplicateTagMerges(tags);

        // ========== 3. 组合标签：拆分 / 复用已有单标签 / 新建一级标签，得到最终 id 映射 ==========
        Map<Long, List<Long>> replacements = new LinkedHashMap<>();
        Set<Long> splitTagIds = new LinkedHashSet<>();
        Set<Long> createdTagIds = new LinkedHashSet<>();
        // 片段可复用的候选：未被重名合并掉的、非组合的标签；同名优先一级（parentId=0），其次按当前顺序
        Map<String, Long> fragmentIndex = buildFragmentIndex(tags, duplicateTagMap.keySet());
        for (CrmTagDO tag : tags) {
            if (tag == null || tag.getId() == null) {
                continue;
            }
            if (duplicateTagMap.containsKey(tag.getId())) {
                // 重名标签合并到保留标签，最终映射由保留标签决定（保留标签是组合标签时用其片段）
                continue;
            }
            if (!CrmTagLegacyRepairSupport.isCompoundTagName(tag.getName())) {
                continue;
            }
            List<String> fragments = CrmTagLegacyRepairSupport.splitLegacyTagNames(tag.getName());
            if (fragments.isEmpty()) {
                // 名称只有分隔符/空白等无法安全拆分的情况：保留原标签与客户引用，只提示
                log.warn("[CrmTagLegacyRepair] 租户({}) 组合标签(id={} name=\"{}\") 拆分后无有效片段，跳过（保留原标签，不修改引用）",
                        tenantId, tag.getId(), tag.getName());
                continue;
            }
            LinkedHashSet<Long> fragmentIds = new LinkedHashSet<>();
            for (String fragment : fragments) {
                String key = CrmTagLegacyRepairSupport.normalizeNameKey(fragment);
                Long fragmentId = fragmentIndex.get(key);
                if (fragmentId == null) {
                    CrmTagDO created = CrmTagDO.builder()
                            .name(fragment)
                            .parentId(CrmTagDO.PARENT_ID_ROOT)
                            .sort(0)
                            .color(CrmTagLegacyRepairSupport.colorForName(fragment))
                            .build();
                    tagMapper.insert(created);
                    fragmentId = created.getId();
                    if (fragmentId == null) {
                        // 已插入的标签下次启动会按名称被复用；在改客户引用/删旧标签前中止本租户，避免丢引用
                        throw new IllegalStateException("创建标签「" + fragment + "」后未返回主键");
                    }
                    fragmentIndex.put(key, fragmentId);
                    createdTagIds.add(fragmentId);
                    stats.createdTags++;
                }
                fragmentIds.add(fragmentId);
            }
            replacements.put(tag.getId(), new ArrayList<>(fragmentIds));
            splitTagIds.add(tag.getId());
            stats.splitTags++;
        }
        // 重名标签的最终映射：保留标签若是已成功拆分的组合标签，重复标签直接映射到片段（一层映射，不形成链/环）
        for (Map.Entry<Long, Long> entry : duplicateTagMap.entrySet()) {
            List<Long> keptReplacement = replacements.get(entry.getValue());
            replacements.put(entry.getKey(), keptReplacement != null ? new ArrayList<>(keptReplacement)
                    : new ArrayList<>(List.of(entry.getValue())));
        }
        Set<Long> removedTagIds = new LinkedHashSet<>(duplicateTagMap.keySet());
        removedTagIds.addAll(splitTagIds);
        // 归一化后的合法标签 id：保留的启用标签 + 本次新建的片段标签
        Set<Long> validTagIds = new LinkedHashSet<>();
        for (CrmTagDO tag : tags) {
            if (tag.getId() != null && !removedTagIds.contains(tag.getId())) {
                validTagIds.add(tag.getId());
            }
        }
        validTagIds.addAll(createdTagIds);
        warnRemovedTagChildren(tenantId, tags, removedTagIds);

        // ========== 4. 性质：名称含分隔符的只提示；重名性质保留最小 id ==========
        List<CrmCustomerNatureDO> natures = natureMapper.selectListOrdered();
        if (natures == null) {
            natures = Collections.emptyList();
        }
        List<String> compoundNatureNames = new ArrayList<>();
        for (CrmCustomerNatureDO nature : natures) {
            if (nature != null && CrmTagLegacyRepairSupport.isCompoundTagName(nature.getName())) {
                compoundNatureNames.add(nature.getId() + ":" + nature.getName());
            }
        }
        if (!compoundNatureNames.isEmpty()) {
            log.warn("[CrmTagLegacyRepair] 租户({}) 有 {} 个客户性质名称包含分隔符，按保守策略仅提示，不拆分、不删除、不参与重名合并：{}",
                    tenantId, compoundNatureNames.size(), compoundNatureNames);
        }
        Map<Long, Long> natureReplacements = CrmTagLegacyRepairSupport.planDuplicateNatureMerges(natures);

        // ========== 5. 客户：tag_ids 归一化 + nature_id 去重映射（按 id 分页；只更新确有变化的行） ==========
        int movedCustomers = 0;
        int cleanedCustomers = 0;
        int movedNatureCustomers = 0;
        long cursor = 0L;
        while (true) {
            final long lastId = cursor;
            List<CrmCustomerDO> rows = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                    .select(CrmCustomerDO::getId, CrmCustomerDO::getTagIds, CrmCustomerDO::getNatureId)
                    .gt(CrmCustomerDO::getId, lastId)
                    .orderByAsc(CrmCustomerDO::getId)
                    .last("LIMIT " + BATCH_SIZE));
            if (CollUtil.isEmpty(rows)) {
                break;
            }
            for (CrmCustomerDO row : rows) {
                if (row == null || row.getId() == null) {
                    continue;
                }
                if (row.getId() > cursor) {
                    cursor = row.getId();
                }
                List<Long> currentTags = row.getTagIds();
                boolean tagChanged = false;
                boolean tagMoved = false;
                List<Long> nextTags = null;
                if (CollUtil.isNotEmpty(currentTags)) {
                    nextTags = CrmTagLegacyRepairSupport.normalizeTagIds(currentTags, replacements, validTagIds);
                    tagChanged = !Objects.equals(currentTags, nextTags);
                    if (tagChanged) {
                        tagMoved = currentTags.stream().anyMatch(replacements::containsKey);
                    }
                }
                Long currentNatureId = row.getNatureId();
                Long nextNatureId = currentNatureId == null ? null
                        : natureReplacements.getOrDefault(currentNatureId, currentNatureId);
                boolean natureChanged = currentNatureId != null && !Objects.equals(currentNatureId, nextNatureId);
                if (!tagChanged && !natureChanged) {
                    continue;
                }
                CrmCustomerDO update = new CrmCustomerDO().setId(row.getId());
                if (tagChanged) {
                    // nextTags 可能为空列表：必须写空列表（typeHandler 序列化为空串），不能传 null，否则 updateById 会忽略该字段
                    update.setTagIds(nextTags);
                }
                if (natureChanged) {
                    update.setNatureId(nextNatureId);
                }
                customerMapper.updateById(update);
                if (tagChanged) {
                    cleanedCustomers++;
                    if (tagMoved) {
                        movedCustomers++;
                    }
                }
                if (natureChanged) {
                    movedNatureCustomers++;
                }
            }
            if (rows.size() < BATCH_SIZE) {
                break;
            }
        }

        // ========== 6. 线索：tag_ids 同理（只更新有 tag_ids 且结果变化的行） ==========
        int clueUpdated = 0;
        cursor = 0L;
        while (true) {
            final long lastId = cursor;
            List<CrmClueDO> rows = clueMapper.selectList(new LambdaQueryWrapperX<CrmClueDO>()
                    .select(CrmClueDO::getId, CrmClueDO::getTagIds)
                    .gt(CrmClueDO::getId, lastId)
                    .orderByAsc(CrmClueDO::getId)
                    .last("LIMIT " + BATCH_SIZE));
            if (CollUtil.isEmpty(rows)) {
                break;
            }
            for (CrmClueDO row : rows) {
                if (row == null || row.getId() == null) {
                    continue;
                }
                if (row.getId() > cursor) {
                    cursor = row.getId();
                }
                List<Long> currentTags = row.getTagIds();
                if (CollUtil.isEmpty(currentTags)) {
                    // 没有 tag_ids 的行保持原样，避免把 null 写成空串
                    continue;
                }
                List<Long> nextTags = CrmTagLegacyRepairSupport.normalizeTagIds(currentTags, replacements, validTagIds);
                if (Objects.equals(currentTags, nextTags)) {
                    continue;
                }
                clueMapper.updateById(new CrmClueDO().setId(row.getId()).setTagIds(nextTags));
                clueUpdated++;
            }
            if (rows.size() < BATCH_SIZE) {
                break;
            }
        }

        // ========== 7. 引用更新完后，再软删除组合标签、重名标签、重名性质 ==========
        for (Long tagId : splitTagIds) {
            tagMapper.deleteById(tagId);
        }
        for (Long duplicateTagId : duplicateTagMap.keySet()) {
            tagMapper.deleteById(duplicateTagId);
        }
        for (Long duplicateNatureId : natureReplacements.keySet()) {
            natureMapper.deleteById(duplicateNatureId);
        }

        stats.removedTags = splitTagIds.size() + duplicateTagMap.size();
        stats.mergedDuplicateTags = duplicateTagMap.size();
        stats.movedCustomers = movedCustomers;
        stats.cleanedCustomers = cleanedCustomers;
        stats.clueUpdated = clueUpdated;
        stats.mergedNatures = natureReplacements.size();
        stats.movedNatureCustomers = movedNatureCustomers;

        // 无变化不输出摘要；有变化时输出一行可对账的统计
        if (stats.changed()) {
            log.info("[CrmTagLegacyRepair] 租户({}) 修复完成 splitTags={} createdTags={} removedTags={} mergedDuplicateTags={} "
                            + "movedCustomers={} cleanedCustomers={} clueUpdated={} mergedNatures={} movedNatureCustomers={}",
                    tenantId, stats.splitTags, stats.createdTags, stats.removedTags, stats.mergedDuplicateTags,
                    stats.movedCustomers, stats.cleanedCustomers, stats.clueUpdated, stats.mergedNatures,
                    stats.movedNatureCustomers);
        }
    }

    /**
     * 组合片段可复用的已有标签索引：key = trim + 忽略大小写的名称，value = 标签 id。
     * 仅收录「未被重名合并掉的、非组合的、名称非空的」标签；同名时优先 parentId=0 的一级标签，
     * 其余按 selectListOrdered 的顺序取第一个，保证结果稳定。
     */
    private static Map<String, Long> buildFragmentIndex(List<CrmTagDO> tags, Set<Long> duplicateTagIds) {
        Map<String, Long> rootIndex = new LinkedHashMap<>();
        Map<String, Long> otherIndex = new LinkedHashMap<>();
        for (CrmTagDO tag : tags) {
            if (tag == null || tag.getId() == null) {
                continue;
            }
            if (duplicateTagIds.contains(tag.getId())) {
                continue;
            }
            if (CrmTagLegacyRepairSupport.isCompoundTagName(tag.getName())) {
                continue;
            }
            String key = CrmTagLegacyRepairSupport.normalizeNameKey(tag.getName());
            if (key.isEmpty()) {
                continue;
            }
            boolean root = tag.getParentId() == null || CrmTagDO.PARENT_ID_ROOT.equals(tag.getParentId());
            (root ? rootIndex : otherIndex).putIfAbsent(key, tag.getId());
        }
        Map<String, Long> index = new LinkedHashMap<>(rootIndex);
        otherIndex.forEach(index::putIfAbsent);
        return index;
    }

    /**
     * 仅提示：本次要软删除的标签如果还有未被删除的子标签，子标签的 parentId 会指向已删除标签。
     * 本修复只处理标签/性质引用，不修改正常子标签（线上标签基本为一级；如有子标签需人工确认）。
     */
    private static void warnRemovedTagChildren(Long tenantId, List<CrmTagDO> tags, Set<Long> removedTagIds) {
        if (removedTagIds.isEmpty()) {
            return;
        }
        List<Long> parentsWithChildren = new ArrayList<>();
        for (CrmTagDO tag : tags) {
            if (tag == null || tag.getId() == null || removedTagIds.contains(tag.getId())) {
                continue;
            }
            Long parentId = tag.getParentId();
            if (parentId != null && removedTagIds.contains(parentId) && !parentsWithChildren.contains(parentId)) {
                parentsWithChildren.add(parentId);
            }
        }
        if (!parentsWithChildren.isEmpty()) {
            log.warn("[CrmTagLegacyRepair] 租户({}) 待软删除的标签 {} 仍有子标签，子标签的 parentId 不会被修改，请人工确认",
                    tenantId, parentsWithChildren);
        }
    }

    /**
     * 单租户修复统计。
     * <ul>
     *     <li>splitTags：按组合标签拆分并软删除的标签数；</li>
     *     <li>createdTags：拆分后新建的一级标签数；</li>
     *     <li>removedTags：本租户共软删除的标签数（= splitTags + mergedDuplicateTags）；</li>
     *     <li>mergedDuplicateTags：因同父级重名被合并软删除的标签数；</li>
     *     <li>movedCustomers：有标签 id 被替换映射（组合拆分/重名合并）的客户数；</li>
     *     <li>cleanedCustomers：tag_ids 有任意变化（替换、移除悬挂引用、去重）的客户数，含 movedCustomers；</li>
     *     <li>clueUpdated：tag_ids 有变化的线索数；</li>
     *     <li>mergedNatures：因同租户重名被合并软删除的性质数；</li>
     *     <li>movedNatureCustomers：nature_id 从重复性质改到保留性质的客户数。</li>
     * </ul>
     */
    static final class TenantRepairStats {
        int splitTags;
        int createdTags;
        int removedTags;
        int mergedDuplicateTags;
        int movedCustomers;
        int cleanedCustomers;
        int clueUpdated;
        int mergedNatures;
        int movedNatureCustomers;

        boolean changed() {
            return splitTags > 0 || createdTags > 0 || removedTags > 0 || mergedDuplicateTags > 0
                    || movedCustomers > 0 || cleanedCustomers > 0 || clueUpdated > 0
                    || mergedNatures > 0 || movedNatureCustomers > 0;
        }
    }

}
