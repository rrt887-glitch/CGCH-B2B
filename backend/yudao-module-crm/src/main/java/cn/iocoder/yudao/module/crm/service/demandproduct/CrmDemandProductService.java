package cn.iocoder.yudao.module.crm.service.demandproduct;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct.CrmDemandProductDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.demandproduct.CrmDemandProductMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 需求产品选项 Service：集中维护新增、改名、停用/启用，并保证改名后已关联客户展示名称自动联动。
 */
@Service
@Slf4j
public class CrmDemandProductService {

    @Resource
    private CrmDemandProductMapper demandProductMapper;
    @Resource
    private CrmCustomerMapper customerMapper;

    public List<CrmDemandProductDO> list(boolean includeDisabled) {
        return demandProductMapper.selectOrderedList(includeDisabled);
    }

    /**
     * 新增需求产品选项：
     * - 同名已存在且启用中：直接复用返回（防重复建项）
     * - 同名已存在但已停用：自动重新启用并返回
     */
    @Transactional(rollbackFor = Exception.class)
    public CrmDemandProductDO create(String rawName) {
        String name = normalizeName(rawName);
        List<CrmDemandProductDO> all = demandProductMapper.selectOrderedList(true);
        for (CrmDemandProductDO existing : all) {
            if (name.equalsIgnoreCase(StrUtil.trim(existing.getName()))) {
                if (!Integer.valueOf(CrmDemandProductDO.STATUS_ENABLE).equals(existing.getStatus())) {
                    demandProductMapper.updateById(new CrmDemandProductDO()
                            .setId(existing.getId())
                            .setStatus(CrmDemandProductDO.STATUS_ENABLE));
                    existing.setStatus(CrmDemandProductDO.STATUS_ENABLE);
                }
                return existing;
            }
        }
        int nextSort = all.size();
        CrmDemandProductDO created = CrmDemandProductDO.builder()
                .name(name)
                .status(CrmDemandProductDO.STATUS_ENABLE)
                .sort(nextSort)
                .build();
        demandProductMapper.insert(created);
        return created;
    }

    /**
     * 改名：更新产品名称，并同步刷新所有已关联该产品 ID 的客户 demand_product 冗余展示字段。
     * 消息分流规则按 productIds 动态解析名称，无需额外迁移即可实时生效。
     */
    @Transactional(rollbackFor = Exception.class)
    public CrmDemandProductDO rename(Long id, String rawName) {
        if (id == null) {
            throw new ServiceException(400, "产品编号不能为空");
        }
        String name = normalizeName(rawName);
        CrmDemandProductDO current = demandProductMapper.selectById(id);
        if (current == null) {
            throw new ServiceException(404, "该需求产品选项不存在");
        }
        List<CrmDemandProductDO> all = demandProductMapper.selectOrderedList(true);
        for (CrmDemandProductDO item : all) {
            if (!Objects.equals(item.getId(), id) && name.equalsIgnoreCase(StrUtil.trim(item.getName()))) {
                throw new ServiceException(400, "已存在同名产品「" + item.getName() + "」");
            }
        }
        demandProductMapper.updateById(new CrmDemandProductDO().setId(id).setName(name));
        current.setName(name);
        syncCustomerDemandProductNames(id);
        return current;
    }

    /** 启用（0）或停用（1）：停用后新建/编辑下拉隐藏，历史已关联客户仍正常回显 */
    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long id, Integer status) {
        if (id == null || status == null
                || (status != CrmDemandProductDO.STATUS_ENABLE && status != CrmDemandProductDO.STATUS_DISABLE)) {
            throw new ServiceException(400, "状态参数无效");
        }
        CrmDemandProductDO current = demandProductMapper.selectById(id);
        if (current == null) {
            throw new ServiceException(404, "该需求产品选项不存在");
        }
        demandProductMapper.updateById(new CrmDemandProductDO().setId(id).setStatus(status));
    }

    /** 根据 ID 列表按顺序解析产品名称（含已停用项，保证历史客户与规则正常显示） */
    public List<String> resolveNames(List<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        List<CrmDemandProductDO> rows = demandProductMapper.selectByIds(ids);
        if (CollUtil.isEmpty(rows)) {
            return Collections.emptyList();
        }
        Map<Long, String> map = rows.stream()
                .filter(r -> StrUtil.isNotBlank(r.getName()))
                .collect(Collectors.toMap(CrmDemandProductDO::getId, CrmDemandProductDO::getName, (a, b) -> a));
        List<String> out = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null && seen.add(id)) {
                String n = map.get(id);
                if (StrUtil.isNotBlank(n)) {
                    out.add(n);
                }
            }
        }
        return out;
    }

    /** 将产品 ID 列表格式化为客户展示字符串（顿号分隔，如：生发帽-T1、红光面罩-AM9） */
    public String formatDisplayNames(List<Long> ids) {
        List<String> names = resolveNames(ids);
        return names.isEmpty() ? "" : StrUtil.subPre(String.join("、", names), 255);
    }

    /**
     * 只匹配已存在的需求产品，不自动新建（客户导入用：避免导入表格里的杂文本把产品选项污染）。
     */
    public List<Long> resolveExistingByText(String rawText) {
        if (StrUtil.isBlank(rawText)) {
            return Collections.emptyList();
        }
        List<CrmDemandProductDO> all = demandProductMapper.selectOrderedList(true);
        Map<String, Long> byName = new HashMap<>();
        for (CrmDemandProductDO p : all) {
            if (StrUtil.isNotBlank(p.getName())) {
                byName.putIfAbsent(p.getName().trim().toLowerCase(Locale.ROOT), p.getId());
            }
        }
        List<Long> ids = new ArrayList<>();
        for (String part : rawText.split("[,，、;；\n]+")) {
            String key = StrUtil.trim(part).toLowerCase(Locale.ROOT);
            if (key.isEmpty()) {
                continue;
            }
            Long id = byName.get(key);
            if (id != null && !ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    /**
     * Excel 导入兼容：把逗号/顿号分隔的产品名称字符串解析为对应的产品 ID 列表（不存在则自动建入选项表）。
     */
    public List<Long> resolveOrCreateByText(String rawText) {
        if (StrUtil.isBlank(rawText)) {
            return Collections.emptyList();
        }
        String[] parts = rawText.split("[,，、;；]+");
        List<Long> ids = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (String p : parts) {
            String trimmed = StrUtil.trim(p);
            if (StrUtil.isBlank(trimmed)) {
                continue;
            }
            CrmDemandProductDO item = create(StrUtil.subPre(trimmed, 100));
            if (item != null && item.getId() != null && seen.add(item.getId())) {
                ids.add(item.getId());
            }
        }
        return ids;
    }

    /** 改名后同步更新当前租户下所有关联了该 productId 的客户 demand_product 文本 */
    private void syncCustomerDemandProductNames(Long productId) {
        List<CrmCustomerDO> affected = customerMapper.selectList(
                new LambdaQueryWrapperX<CrmCustomerDO>()
                        .select(CrmCustomerDO::getId, CrmCustomerDO::getDemandProductIds)
                        .apply("FIND_IN_SET({0}, demand_product_ids)", productId));
        if (CollUtil.isEmpty(affected)) {
            return;
        }
        Set<Long> allIds = new HashSet<>();
        for (CrmCustomerDO c : affected) {
            if (CollUtil.isNotEmpty(c.getDemandProductIds())) {
                allIds.addAll(c.getDemandProductIds());
            }
        }
        Map<Long, String> nameMap = demandProductMapper.selectByIds(allIds).stream()
                .filter(r -> StrUtil.isNotBlank(r.getName()))
                .collect(Collectors.toMap(CrmDemandProductDO::getId, CrmDemandProductDO::getName, (a, b) -> a));
        // 分批批量更新（每批 500 条一条 SQL），避免逐条 UPDATE 在事务里持锁过长
        List<Map<String, Object>> items = new ArrayList<>();
        for (CrmCustomerDO c : affected) {
            if (CollUtil.isEmpty(c.getDemandProductIds())) {
                continue;
            }
            String display = c.getDemandProductIds().stream()
                    .map(nameMap::get)
                    .filter(StrUtil::isNotBlank)
                    .distinct()
                    .collect(Collectors.joining("、"));
            Map<String, Object> item = new HashMap<>();
            item.put("id", c.getId());
            item.put("display", StrUtil.subPre(display, 255));
            items.add(item);
        }
        final int batchSize = 500;
        for (int i = 0; i < items.size(); i += batchSize) {
            customerMapper.updateDemandProductDisplay(items.subList(i, Math.min(i + batchSize, items.size())));
        }
        log.info("[syncCustomerDemandProductNames][产品 {} 改名，同步更新 {} 位客户展示名称]", productId, items.size());
    }

    private static String normalizeName(String raw) {
        String name = StrUtil.trim(StrUtil.nullToEmpty(raw));
        if (name.isEmpty()) {
            throw new ServiceException(400, "产品名称不能为空");
        }
        if (name.length() > 100) {
            throw new ServiceException(400, "产品名称不能超过 100 个字符");
        }
        return name;
    }

}
