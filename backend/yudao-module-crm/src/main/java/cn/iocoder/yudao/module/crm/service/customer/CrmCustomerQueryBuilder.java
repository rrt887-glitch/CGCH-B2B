package cn.iocoder.yudao.module.crm.service.customer;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.date.LocalDateTimeUtil;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.extra.spring.SpringUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerDuplicateCheckReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPageReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.enums.common.CrmSceneTypeEnum;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.Assert;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * CRM 客户列表查询条件构造器：供 /page、/pipeline-stats、/export-excel、/check-duplicate 共用，
 * 避免各接口的权限、关键词、筛选、到期（followDue）口径漂移。
 * <p>
 * 关键词规则（keyword）：跨字段模糊 name/company_name/email/whatsapp/mobile/telephone/demand_product/form_source/remark，
 * 并尽量把负责人昵称解析为 owner_user_id 列表后 OR 进条件；旧 name 字段行为保持不变。
 */
@Slf4j
public final class CrmCustomerQueryBuilder {

    public static final String SORT_UPDATE_TIME_DESC = "updateTimeDesc";
    public static final String SORT_PRIORITY = "priority";
    public static final String SORT_CREATE_TIME_DESC = "createTimeDesc";

    /**
     * 与旧前端排序等价（见 workbench/index.vue + deal-meta.ts analyzeCustomerHealth）：
     * 未暂缓且逾期 100、今日到期 50、星标 20（星标对已暂缓客户同样计 20，与旧前端一致），再 update_time DESC, id DESC。
     * 免提醒口径：remind_cleared_date 等于 contact_next_time 的日期时，视为同日已免提醒，不计到期。
     */
    private static final String DUE_CONDITION =
            "(t.archived = 0 AND t.contact_next_time IS NOT NULL"
                    + " AND (t.remind_cleared_date IS NULL OR t.remind_cleared_date <> DATE(t.contact_next_time)))";
    private static final String PRIORITY_ORDER_BY =
            "ORDER BY (CASE WHEN " + DUE_CONDITION + " AND DATE(t.contact_next_time) < CURDATE() THEN 100"
                    + " WHEN " + DUE_CONDITION + " AND DATE(t.contact_next_time) = CURDATE() THEN 50 ELSE 0 END"
                    + " + CASE WHEN t.starred = 1 THEN 20 ELSE 0 END) DESC, t.update_time DESC, t.id DESC";

    private CrmCustomerQueryBuilder() {
    }

    /**
     * 分页 / 导出共用的完整查询：范围（pool 逻辑 + 权限 + sceneType）+ keyword + 全部筛选 + 排序 + selectAll。
     */
    public static MPJLambdaWrapperX<CrmCustomerDO> buildPageQuery(CrmCustomerPageReqVO reqVO, Long userId) {
        MPJLambdaWrapperX<CrmCustomerDO> query = buildScopeQuery(reqVO, userId);
        applyKeyword(query, reqVO.getKeyword());
        applyFilters(query, reqVO, true, true);
        applySort(query, reqVO.getSort());
        query.selectAll(CrmCustomerDO.class);
        return query;
    }

    /**
     * 范围条件：复用旧的 pool 逻辑（pool=true 只看公海；否则非公海 + 权限 + sceneType）。
     */
    public static MPJLambdaWrapperX<CrmCustomerDO> buildScopeQuery(CrmCustomerPageReqVO reqVO, Long userId) {
        if (reqVO != null && Boolean.TRUE.equals(reqVO.getPool())) {
            MPJLambdaWrapperX<CrmCustomerDO> query = new MPJLambdaWrapperX<>();
            query.isNull(CrmCustomerDO::getOwnerUserId);
            return query;
        }
        return buildNonPoolScopeQuery(userId, reqVO == null ? null : reqVO.getSceneType());
    }

    /**
     * 非公海范围（权限 + sceneType，与 /page 相同）。/pipeline-stats 与 /check-duplicate 使用。
     */
    public static MPJLambdaWrapperX<CrmCustomerDO> buildNonPoolScopeQuery(Long userId, Integer sceneType) {
        MPJLambdaWrapperX<CrmCustomerDO> query = new MPJLambdaWrapperX<>();
        // 防御非法 sceneType：/pipeline-stats 不校验分页参数（没有 @Valid），若把未知场景类型直接透传给
        // appendPermissionCondition，会因三个分支都不命中而变成「不过滤」。这里按未传处理，普通成员仍只看自己。
        if (sceneType != null && !CrmSceneTypeEnum.isOwner(sceneType)
                && !CrmSceneTypeEnum.isInvolved(sceneType) && !CrmSceneTypeEnum.isSubordinate(sceneType)) {
            sceneType = null;
        }
        CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                CrmCustomerDO::getId, userId, sceneType);
        // 公海客户（无负责人）不属于客户工作台：默认排除
        query.isNotNull(CrmCustomerDO::getOwnerUserId);
        return query;
    }

    /**
     * 通用 keyword：跨字段模糊 + 负责人昵称（解析失败/查不到不报错，只是不匹配负责人）。
     */
    public static void applyKeyword(MPJLambdaWrapperX<CrmCustomerDO> query, String keyword) {
        if (StrUtil.isBlank(keyword)) {
            return;
        }
        String kw = keyword.trim();
        List<Long> ownerIds = resolveOwnerIdsByNickname(kw);
        query.and(w -> {
            w.like(CrmCustomerDO::getName, kw)
                    .or().like(CrmCustomerDO::getCompanyName, kw)
                    .or().like(CrmCustomerDO::getEmail, kw)
                    .or().like(CrmCustomerDO::getWhatsapp, kw)
                    .or().like(CrmCustomerDO::getMobile, kw)
                    .or().like(CrmCustomerDO::getTelephone, kw)
                    .or().like(CrmCustomerDO::getDemandProduct, kw)
                    .or().like(CrmCustomerDO::getFormSource, kw)
                    .or().like(CrmCustomerDO::getRemark, kw);
            if (CollUtil.isNotEmpty(ownerIds)) {
                w.or().in(CrmCustomerDO::getOwnerUserId, ownerIds);
            }
        });
    }

    /**
     * 全部筛选条件（旧 page 的参数全部保留，外加 archived / followDue）。
     *
     * @param includeArchived 是否应用 archived 过滤（stats 的 filtered 块忽略 archived）
     * @param includeStage    是否应用 stage 过滤（stats 的 filtered 块忽略 stage）
     */
    public static void applyFilters(MPJLambdaWrapperX<CrmCustomerDO> query, CrmCustomerPageReqVO reqVO,
                                    boolean includeArchived, boolean includeStage) {
        if (reqVO == null) {
            return;
        }
        // 旧 name 字段：仍只模糊匹配客户名称 + 公司名称，行为不变
        if (StrUtil.isNotBlank(reqVO.getName())) {
            String kw = reqVO.getName().trim();
            query.and(w -> w.like(CrmCustomerDO::getName, kw).or().like(CrmCustomerDO::getCompanyName, kw));
        }
        query.eqIfPresent(CrmCustomerDO::getMobile, reqVO.getMobile())
                .eqIfPresent(CrmCustomerDO::getIndustryId, reqVO.getIndustryId())
                .eqIfPresent(CrmCustomerDO::getLevel, reqVO.getLevel())
                .eqIfPresent(CrmCustomerDO::getSource, reqVO.getSource())
                .eqIfPresent(CrmCustomerDO::getFollowUpStatus, reqVO.getFollowUpStatus())
                .eqIfPresent(CrmCustomerDO::getCountryCode, reqVO.getCountryCode())
                .inIfPresent(CrmCustomerDO::getCountryCode, reqVO.getCountryCodes())
                .eqIfPresent(CrmCustomerDO::getOwnerUserId, reqVO.getOwnerUserId())
                .likeIfPresent(CrmCustomerDO::getDemandProduct, reqVO.getDemandProduct())
                .likeIfPresent(CrmCustomerDO::getFormSource, reqVO.getFormSource())
                .betweenIfPresent(CrmCustomerDO::getCreateTime, reqVO.getCreateTime())
                .eqIfPresent(CrmCustomerDO::getGroupId, reqVO.getGroupId())
                .eqIfPresent(CrmCustomerDO::getNatureId, reqVO.getNatureId())
                .eqIfPresent(CrmCustomerDO::getAiHosted, reqVO.getAiHosted())
                .eqIfPresent(CrmCustomerDO::getStarred, reqVO.getStarred())
                .betweenIfPresent(CrmCustomerDO::getContactLastTime, reqVO.getContactLastTime());
        if (reqVO.getTagId() != null) {
            query.apply("FIND_IN_SET({0}, t.tag_ids)", reqVO.getTagId());
        }
        if (includeStage) {
            if (reqVO.getStage() != null) {
                // 与旧前端 getStageMeta 的兜底一致：stage 为空的历史客户按「1 新询盘」展示，
                // 因此 stage=1 过滤必须同时命中 stage IS NULL，否则出现「阶段 1 有计数但列表查不到」。
                if (reqVO.getStage() == 1) {
                    query.and(w -> w.eq(CrmCustomerDO::getStage, 1).or().isNull(CrmCustomerDO::getStage));
                } else {
                    query.eq(CrmCustomerDO::getStage, reqVO.getStage());
                }
            }
        }
        if (includeArchived && reqVO.getArchived() != null) {
            query.eq(CrmCustomerDO::getArchived, reqVO.getArchived());
        }
        // 今日需跟进：未暂缓 + contact_next_time 非空 + date(contact_next_time) <= 今天 + 非同日已免提醒
        if (Boolean.TRUE.equals(reqVO.getFollowDue())) {
            query.eq(CrmCustomerDO::getArchived, false);
            query.isNotNull(CrmCustomerDO::getContactNextTime);
            query.apply("DATE(contact_next_time) <= {0}", java.sql.Date.valueOf(LocalDate.now()));
            query.apply("(remind_cleared_date IS NULL OR remind_cleared_date <> DATE(contact_next_time))");
        }
        // backlog 查询（旧参数）保持原口径
        if (ObjUtil.isNotNull(reqVO.getContactStatus())) {
            Assert.isNull(reqVO.getPool(), "pool 必须是 null");
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime beginOfToday = LocalDateTimeUtil.beginOfDay(now);
            LocalDateTime endOfToday = LocalDateTimeUtil.endOfDay(now);
            if (reqVO.getContactStatus().equals(CrmCustomerPageReqVO.CONTACT_TODAY)) { // 今天需联系
                query.between(CrmCustomerDO::getContactNextTime, beginOfToday, endOfToday);
            } else if (reqVO.getContactStatus().equals(CrmCustomerPageReqVO.CONTACT_EXPIRED)) { // 已逾期
                query.lt(CrmCustomerDO::getContactNextTime, beginOfToday);
            } else if (reqVO.getContactStatus().equals(CrmCustomerPageReqVO.CONTACT_ALREADY)) { // 已联系
                query.between(CrmCustomerDO::getContactLastTime, beginOfToday, endOfToday);
            } else {
                throw new IllegalArgumentException("未知联系状态：" + reqVO.getContactStatus());
            }
        }
    }

    /**
     * 排序：任何排序都以 id DESC 兜底，保证翻页稳定、不重复不漏行。
     */
    public static void applySort(MPJLambdaWrapperX<CrmCustomerDO> query, String sort) {
        String s = StrUtil.trim(sort);
        if (SORT_PRIORITY.equalsIgnoreCase(s)) {
            // CASE 表达式 + 复合排序走 last()；MPJ 的 count SQL 优化会解析并去掉 ORDER BY
            query.last(PRIORITY_ORDER_BY);
            return;
        }
        if (SORT_CREATE_TIME_DESC.equalsIgnoreCase(s)) {
            query.orderByDesc(CrmCustomerDO::getCreateTime).orderByDesc(CrmCustomerDO::getId);
            return;
        }
        // updateTimeDesc / 空 / 未知值：默认按更新时间倒序（旧行为无排序，这里给稳定默认序）
        query.orderByDesc(CrmCustomerDO::getUpdateTime).orderByDesc(CrmCustomerDO::getId);
    }

    /**
     * 按负责人昵称模糊解析用户编号；查不到或调用异常时返回空列表，不影响查询。
     */
    public static List<Long> resolveOwnerIdsByNickname(String keyword) {
        if (StrUtil.isBlank(keyword)) {
            return Collections.emptyList();
        }
        try {
            AdminUserApi adminUserApi = SpringUtil.getBean(AdminUserApi.class);
            List<AdminUserRespDTO> users = adminUserApi.getUserListByNickname(keyword.trim());
            if (CollUtil.isEmpty(users)) {
                return Collections.emptyList();
            }
            return users.stream().map(AdminUserRespDTO::getId).filter(Objects::nonNull).distinct().toList();
        } catch (Exception ex) {
            log.warn("[resolveOwnerIdsByNickname][keyword({}) 解析负责人失败，仅按客户字段匹配]", keyword, ex);
            return Collections.emptyList();
        }
    }

    /**
     * 客户查重提示查询：当前登录用户可见范围（非公海，sceneType 不传）内，
     * email 忽略大小写精确、whatsapp 去非数字后与 wa_digits / mobile_digits / 电话数字匹配、
     * name 精确、companyName 精确，任一命中即返回；最多 3 条、排除 excludeId。
     * 所有查询条件都为空时返回空结果（不会退化成查全部）。
     */
    public static MPJLambdaWrapperX<CrmCustomerDO> buildDuplicateQuery(CrmCustomerDuplicateCheckReqVO reqVO, Long userId) {
        MPJLambdaWrapperX<CrmCustomerDO> query = buildNonPoolScopeQuery(userId, null);
        query.select(CrmCustomerDO::getId, CrmCustomerDO::getName, CrmCustomerDO::getCompanyName,
                CrmCustomerDO::getEmail, CrmCustomerDO::getWhatsapp, CrmCustomerDO::getMobile,
                CrmCustomerDO::getTelephone, CrmCustomerDO::getOwnerUserId, CrmCustomerDO::getCountryCode,
                CrmCustomerDO::getStage, CrmCustomerDO::getCreateTime);
        String name = reqVO == null ? null : StrUtil.trimToNull(reqVO.getName());
        String companyName = reqVO == null ? null : StrUtil.trimToNull(reqVO.getCompanyName());
        String email = reqVO == null ? null : StrUtil.trimToNull(reqVO.getEmail());
        String whatsapp = reqVO == null ? null : StrUtil.trimToNull(reqVO.getWhatsapp());
        String emailKey = email == null ? null : email.toLowerCase(Locale.ROOT);
        String waDigits = whatsapp == null ? null : whatsapp.replaceAll("\\D", "");
        if (StrUtil.isEmpty(waDigits)) {
            waDigits = null;
        }
        if (name == null && companyName == null && emailKey == null && waDigits == null) {
            // 没有任何查重条件：返回空结果，避免误查全部客户
            query.eq(CrmCustomerDO::getId, -1L);
            return query;
        }
        final String fName = name;
        final String fCompanyName = companyName;
        final String fEmailKey = emailKey;
        final String fWaDigits = waDigits;
        query.and(w -> {
            boolean hasCondition = false;
            if (fName != null) {
                w.eq(CrmCustomerDO::getName, fName);
                hasCondition = true;
            }
            if (fCompanyName != null) {
                if (hasCondition) {
                    w.or();
                }
                w.eq(CrmCustomerDO::getCompanyName, fCompanyName);
                hasCondition = true;
            }
            if (fEmailKey != null) {
                if (hasCondition) {
                    w.or();
                }
                w.apply("LOWER(email) = {0}", fEmailKey);
                hasCondition = true;
            }
            if (fWaDigits != null) {
                if (hasCondition) {
                    w.or();
                }
                // wa_digits / mobile_digits 为 065 迁移加的纯数字生成列；电话字段实时去非数字后比较
                w.apply("(wa_digits = {0} OR mobile_digits = {0}"
                        + " OR REGEXP_REPLACE(IFNULL(telephone, ''), '[^0-9]', '') = {0})", fWaDigits);
            }
        });
        if (reqVO != null && reqVO.getExcludeId() != null) {
            query.ne(CrmCustomerDO::getId, reqVO.getExcludeId());
        }
        query.orderByDesc(CrmCustomerDO::getUpdateTime).orderByDesc(CrmCustomerDO::getId);
        query.last("LIMIT 3");
        return query;
    }

}
