package cn.iocoder.yudao.module.channel.service.routing;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.dal.dataobject.routing.ChannelRoutingRuleDO;
import cn.iocoder.yudao.module.channel.dal.mysql.routing.ChannelRoutingRuleMapper;
import cn.iocoder.yudao.module.crm.service.demandproduct.CrmDemandProductService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.ROUTING_RULE_INVALID;

/**
 * 消息分流：新询盘建档时，按顺序找到第一条命中的启用规则，把线索分配给规则里的业务员（多人轮流）。
 */
@Service
@Slf4j
public class ChannelRoutingService {

    @Resource
    private ChannelRoutingRuleMapper channelRoutingRuleMapper;
    @Resource
    private CrmDemandProductService demandProductService;
    @Resource
    private cn.iocoder.yudao.module.system.api.user.AdminUserApi adminUserApi;

    /** 按租户分段加锁：避免原先全局 synchronized 让所有租户的进线分配串行排队 */
    private final java.util.concurrent.ConcurrentHashMap<Long, Object> tenantLocks = new java.util.concurrent.ConcurrentHashMap<>();

    public List<ChannelRoutingRuleDO> list() {
        List<ChannelRoutingRuleDO> rules = channelRoutingRuleMapper.selectOrdered();
        // 按 productIds 动态同步最新产品名称，确保产品改名后分流规则列表即时显示新名
        for (ChannelRoutingRuleDO r : rules) {
            if (r.getProductIds() != null && !r.getProductIds().isEmpty()) {
                List<String> resolved = demandProductService.resolveNames(r.getProductIds());
                if (!resolved.isEmpty()) {
                    r.setProductCategories(String.join(",", resolved));
                }
            }
        }
        return rules;
    }

    public Long save(ChannelRoutingRuleDO req) {
        List<String> sources = StrUtil.split(StrUtil.nullToEmpty(req.getSources()), ',', true, true).stream()
                .filter(ChannelRoutingRuleDO.SOURCES::contains).distinct().toList();
        String op = "in".equals(req.getCountryOp()) || "not_in".equals(req.getCountryOp()) ? req.getCountryOp() : null;
        List<String> countries = StrUtil.split(StrUtil.nullToEmpty(req.getCountries()), ',', true, true).stream()
                .map(c -> c.toUpperCase(Locale.ROOT)).filter(c -> c.matches("[A-Z]{2}")).distinct().toList();
        if (op != null && countries.isEmpty()) {
            throw exception(ROUTING_RULE_INVALID, "请选择客户国家");
        }
        String prodOp = "in".equals(req.getProductOp()) || "not_in".equals(req.getProductOp()) ? req.getProductOp() : null;
        List<Long> productIds = req.getProductIds() == null ? List.of()
                : req.getProductIds().stream().filter(Objects::nonNull).distinct().toList();
        // 归属校验：需求产品必须是本租户的选项、且不超过 30 个（避免 ID 越权/超长列）
        if (productIds.size() > 30) {
            throw exception(ROUTING_RULE_INVALID, "需求产品最多选择 30 个");
        }
        if (!productIds.isEmpty()) {
            java.util.Set<Long> tenantProductIds = demandProductService.list(true).stream()
                    .map(cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct.CrmDemandProductDO::getId)
                    .collect(java.util.stream.Collectors.toSet());
            for (Long pid : productIds) {
                if (!tenantProductIds.contains(pid)) {
                    throw exception(ROUTING_RULE_INVALID, "需求产品不存在或不属于当前公司");
                }
            }
        }
        List<String> productCategories = !productIds.isEmpty()
                ? demandProductService.resolveNames(productIds)
                : StrUtil.split(StrUtil.nullToEmpty(req.getProductCategories()), ',', true, true).stream()
                        .map(StrUtil::trim).filter(StrUtil::isNotBlank).distinct().toList();
        if (prodOp != null && productIds.isEmpty() && productCategories.isEmpty()) {
            throw exception(ROUTING_RULE_INVALID, "请选择需求产品");
        }
        List<Long> assignees = req.getAssigneeIds() == null ? List.of() : req.getAssigneeIds().stream().filter(Objects::nonNull).distinct().toList();
        if (assignees.isEmpty()) {
            throw exception(ROUTING_RULE_INVALID, "请选择负责人");
        }
        if (assignees.size() > 50) {
            throw exception(ROUTING_RULE_INVALID, "负责人最多选择 50 位");
        }
        // 负责人必须是本租户的启用成员，避免把线索分配给不存在/外部用户
        java.util.Set<Long> tenantUserIds = adminUserApi.getUserListByStatus(
                        cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.ENABLE.getStatus())
                .stream().map(cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO::getId)
                .collect(java.util.stream.Collectors.toSet());
        for (Long uid : assignees) {
            if (!tenantUserIds.contains(uid)) {
                throw exception(ROUTING_RULE_INVALID, "负责人不存在或不属于当前公司");
            }
        }
        ChannelRoutingRuleDO r = ChannelRoutingRuleDO.builder()
                .name(StrUtil.maxLength(StrUtil.blankToDefault(StrUtil.trim(req.getName()), "未命名分配规则"), 100))
                .enabled(req.getEnabled() == null || req.getEnabled())
                .sort(req.getSort() == null ? 0 : req.getSort())
                .sources(String.join(",", sources))
                .countryOp(op == null ? "" : op)
                .countries(op == null ? "" : String.join(",", countries))
                .productOp(prodOp == null ? "" : prodOp)
                .productIds(prodOp == null ? List.of() : productIds)
                .productCategories(prodOp == null ? "" : StrUtil.subPre(String.join(",", productCategories), 500))
                .assigneeIds(assignees).build();
        if (req.getId() == null) {
            r.setNextIndex(0);
            channelRoutingRuleMapper.insert(r);
        } else {
            r.setId(req.getId());
            channelRoutingRuleMapper.updateById(r);
        }
        return r.getId();
    }

    public void delete(Long id) {
        channelRoutingRuleMapper.deleteById(id);
    }

    public void setEnabled(Long id, boolean enabled) {
        channelRoutingRuleMapper.updateById(new ChannelRoutingRuleDO().setId(id).setEnabled(enabled));
    }

    /**
     * 新询盘的负责人：第一条命中的启用规则里轮到的业务员；没有命中返回 null（沿用渠道账号所属业务员）。
     *
     * @param source      whatsapp / messenger / instagram / mail / platform
     * @param countryCode 客户国家二字码，可能为空
     */
    public Long pickOwner(String source, String countryCode) {
        return pickOwner(source, countryCode, null);
    }

    /**
     * 新询盘的负责人：第一条命中的启用规则里轮到的业务员；没有命中返回 null（沿用渠道账号所属业务员）。
     *
     * @param source      whatsapp / messenger / instagram / mail / platform
     * @param countryCode 客户国家二字码，可能为空
     * @param productText 询盘涉及的产品名、邮件主题或留言全文，用于匹配产品分类条件，可能为空
     */
    public Long pickOwner(String source, String countryCode, String productText) {
        Long tenantId = cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getTenantId();
        Object lock = tenantLocks.computeIfAbsent(tenantId == null ? 0L : tenantId, k -> new Object());
        synchronized (lock) {
            return doPickOwner(source, countryCode, productText);
        }
    }

    /** 实际分配逻辑（调用方已按租户加锁） */
    private Long doPickOwner(String source, String countryCode, String productText) {
        String cc = StrUtil.nullToEmpty(countryCode).toUpperCase(Locale.ROOT);
        String textLower = StrUtil.nullToEmpty(productText).toLowerCase(Locale.ROOT);
        for (ChannelRoutingRuleDO r : channelRoutingRuleMapper.selectOrdered()) {
            if (!Boolean.TRUE.equals(r.getEnabled()) || r.getAssigneeIds() == null || r.getAssigneeIds().isEmpty()) {
                continue;
            }
            List<String> sources = StrUtil.split(StrUtil.nullToEmpty(r.getSources()), ',', true, true);
            if (!sources.isEmpty() && !sources.contains(source)) {
                continue;
            }
            if (r.getCountryOp() != null && !r.getCountryOp().isEmpty()) {
                List<String> countries = StrUtil.split(StrUtil.nullToEmpty(r.getCountries()), ',', true, true);
                boolean in = !cc.isEmpty() && countries.contains(cc);
                if ("in".equals(r.getCountryOp()) != in) {
                    continue; // 属于：国家必须在列表里；不属于：国家不在列表里（国家未知时不算属于）
                }
            }
            if (r.getProductOp() != null && !r.getProductOp().isEmpty()) {
                // 优先按 productIds 动态取最新产品名称（改名后实时生效），兼容历史文本 productCategories
                List<String> cats = (r.getProductIds() != null && !r.getProductIds().isEmpty())
                        ? demandProductService.resolveNames(r.getProductIds())
                        : StrUtil.split(StrUtil.nullToEmpty(r.getProductCategories()), ',', true, true);
                boolean matched = !textLower.isEmpty() && cats.stream()
                        .anyMatch(c -> StrUtil.isNotBlank(c) && textLower.contains(c.trim().toLowerCase(Locale.ROOT)));
                if ("in".equals(r.getProductOp()) != matched) {
                    continue; // 包含：询盘文本须命中任一需求产品；不包含：均未命中（文本为空不算包含）
                }
            }
            int idx = Math.floorMod(r.getNextIndex() == null ? 0 : r.getNextIndex(), r.getAssigneeIds().size());
            channelRoutingRuleMapper.updateById(new ChannelRoutingRuleDO().setId(r.getId()).setNextIndex(idx + 1));
            Long owner = r.getAssigneeIds().get(idx);
            log.info("[pickOwner][{} {} 命中分流规则「{}」，分配给用户 {}]", source, cc, r.getName(), owner);
            return owner;
        }
        return null;
    }

}
