package cn.iocoder.yudao.module.crm.dal.mysql.customer;

import cn.hutool.core.date.LocalDateTimeUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPageReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerPoolConfigDO;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.enums.common.CrmSceneTypeEnum;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerQueryBuilder;
import cn.iocoder.yudao.module.crm.service.customer.CrmDealBoardCodec;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.springframework.lang.Nullable;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 客户 Mapper
 *
 * @author Wanwan
 */
@Mapper
public interface CrmCustomerMapper extends BaseMapperX<CrmCustomerDO> {

    /**
     * 批量刷新客户的需求产品展示文本（需求产品改名级联用）。
     * 用一条 CASE WHEN SQL 更新一批，避免在事务里逐条 update 造成长事务/锁等待。
     */
    @Update("<script>UPDATE crm_customer SET demand_product = CASE id " +
            "<foreach collection='items' item='it'>WHEN #{it.id} THEN #{it.display} </foreach>" +
            "END WHERE id IN (<foreach collection='items' item='it' separator=','>#{it.id}</foreach>)</script>")
    int updateDemandProductDisplay(@Param("items") List<java.util.Map<String, Object>> items);

    /**
     * 按 tag_ids 快照条件移除标签后的回写：仅当库里的 tag_ids 仍等于期望快照时才更新，避免覆盖并发修改；
     * 同时显式保持 update_time 不变（维护动作，不应把客户顶到按更新时间排序的最前面）。
     * 用纯字符串参数（按 LongListTypeHandler 的逗号格式传入），绕开 LambdaUpdateWrapper 不识别 List 类型处理器的问题。
     */
    @Update("UPDATE crm_customer SET tag_ids = #{tagIds}, update_time = update_time " +
            "WHERE id = #{id} AND tag_ids = #{expectedTagIds}")
    int updateTagIdsIfUnchanged(@Param("id") Long id, @Param("tagIds") String tagIds,
                                @Param("expectedTagIds") String expectedTagIds);

    default Long selectCountByLockStatusAndOwnerUserId(Boolean lockStatus, Long ownerUserId) {
        return selectCount(new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getLockStatus, lockStatus)
                .eq(CrmCustomerDO::getOwnerUserId, ownerUserId));
    }

    default Long selectCountByDealStatusAndOwnerUserId(@Nullable Boolean dealStatus, Long ownerUserId) {
        return selectCount(new LambdaQueryWrapperX<CrmCustomerDO>()
                .eqIfPresent(CrmCustomerDO::getDealStatus, dealStatus)
                .eq(CrmCustomerDO::getOwnerUserId, ownerUserId));
    }

    default int updateOwnerUserIdById(Long id, Long ownerUserId) {
        return update(new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getId, id)
                .set(CrmCustomerDO::getOwnerUserId, ownerUserId));
    }

    default PageResult<CrmCustomerDO> selectPage(CrmCustomerPageReqVO pageReqVO, Long ownerUserId) {
        // 条件构造统一收口到 CrmCustomerQueryBuilder，供 page / stats / export / duplicate 共用
        return selectJoinPage(pageReqVO, CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildPageQuery(pageReqVO, ownerUserId));
    }

    /**
     * 以 remark 的 [商务黑板] 为准，显式回写 5 个派生列（含 null / false 重置）。
     * 不能依赖 updateById：MyBatis-Plus 默认忽略 null 字段，清空 remark 或字段消失时旧值会残留。
     */
    default void syncDealBoardColumns(Long id, String remark) {
        if (id == null) {
            return;
        }
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(remark);
        update(null, new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getId, id)
                .set(CrmCustomerDO::getArchived, board.archived())
                .set(CrmCustomerDO::getArchivedReason, board.archivedReason())
                .set(CrmCustomerDO::getRemindClearedDate, board.remindClearedDate())
                .set(CrmCustomerDO::getDealAmount, board.dealAmount())
                .set(CrmCustomerDO::getDealCurrency, board.dealCurrency())
                // 生产表 update_time 带 ON UPDATE CURRENT_TIMESTAMP：显式赋回自身，避免启动回填/派生列同步把
                // update_time 改写成当前时间（否则按更新时间排序会被整体打乱）
                .setSql("update_time = update_time"));
    }

    /**
     * 条件版派生列回写（启动回填专用）：仅当库里的 remark 仍等于调用方读取时的快照 expectedRemark 时，
     * 才按该快照重算并回写 5 个派生列，返回受影响行数。
     *
     * <p>用于消除「启动回填读旧 remark 快照 → 用户在线编辑 remark 并已同步新派生列 → 回填用旧值覆盖」的竞态：
     * 返回 0 表示 remark 已被改动（或记录已删除/不属于当前租户/目标值已无需更新），调用方必须跳过，
     * 不得降级为无条件写入。
     *
     * <p>注意：
     * <ul>
     *     <li>沿用 {@link #syncDealBoardColumns(Long, String)} 的 MyBatis-Plus update 写法，不写自定义 SQL，
     *         因此租户插件行为与它完全一致：在 TenantUtils.executeIgnore 下按 id 跨租户更新（回填需要），
     *         普通请求下仍由租户插件自动附加 tenant_id 条件，不破坏租户隔离；</li>
     *     <li>条件使用「= / IS NULL」组合，与 MySQL 的 {@code remark <=> #{expectedRemark}} 等价（NULL 安全），
     *         同时兼容单测用的 H2（MySQL 模式）；</li>
     *     <li>同样显式 {@code update_time = update_time}，不回写更新时间。</li>
     * </ul>
     *
     * @param id             客户编号
     * @param expectedRemark 读取时 remark 的快照（可为 null）
     * @return 受影响行数：1 = 已回写；0 = remark 已变化/记录不存在/目标值已一致，已跳过
     */
    default int syncDealBoardColumnsIfRemark(Long id, String expectedRemark) {
        if (id == null) {
            return 0;
        }
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(expectedRemark);
        LambdaUpdateWrapper<CrmCustomerDO> wrapper = new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getId, id)
                .set(CrmCustomerDO::getArchived, board.archived())
                .set(CrmCustomerDO::getArchivedReason, board.archivedReason())
                .set(CrmCustomerDO::getRemindClearedDate, board.remindClearedDate())
                .set(CrmCustomerDO::getDealAmount, board.dealAmount())
                .set(CrmCustomerDO::getDealCurrency, board.dealCurrency())
                .setSql("update_time = update_time");
        // NULL 安全比较：expectedRemark 为空时用 IS NULL，否则用等值（等价于 MySQL 的 <=>，且 H2 兼容）
        if (expectedRemark == null) {
            wrapper.isNull(CrmCustomerDO::getRemark);
        } else {
            wrapper.eq(CrmCustomerDO::getRemark, expectedRemark);
        }
        return update(null, wrapper);
    }

    default CrmCustomerDO selectByCustomerName(String name) {
        return selectOne(CrmCustomerDO::getName, name);
    }

    default PageResult<CrmCustomerDO> selectPutPoolRemindCustomerPage(CrmCustomerPageReqVO pageReqVO,
                                                                      CrmCustomerPoolConfigDO poolConfig,
                                                                      Long ownerUserId) {
        final MPJLambdaWrapperX<CrmCustomerDO> query = buildPutPoolRemindCustomerQuery(pageReqVO, poolConfig, ownerUserId);
        return selectJoinPage(pageReqVO, CrmCustomerDO.class, query.selectAll(CrmCustomerDO.class));
    }

    default Long selectPutPoolRemindCustomerCount(CrmCustomerPageReqVO pageReqVO,
                                                  CrmCustomerPoolConfigDO poolConfig,
                                                  Long userId) {
        final MPJLambdaWrapperX<CrmCustomerDO> query = buildPutPoolRemindCustomerQuery(pageReqVO, poolConfig, userId);
        return selectCount(query);
    }

    private static MPJLambdaWrapperX<CrmCustomerDO> buildPutPoolRemindCustomerQuery(CrmCustomerPageReqVO pageReqVO,
                                                                                    CrmCustomerPoolConfigDO poolConfig,
                                                                                    Long ownerUserId) {
        MPJLambdaWrapperX<CrmCustomerDO> query = new MPJLambdaWrapperX<>();
        // 拼接数据权限的查询条件
        CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                CrmCustomerDO::getId, ownerUserId, pageReqVO.getSceneType());

        // 未锁定 + 未成交
        query.eq(CrmCustomerDO::getLockStatus, false).eq(CrmCustomerDO::getDealStatus, false);

        // 情况一：未成交提醒日期区间
        Integer dealExpireDays = poolConfig.getDealExpireDays();
        LocalDateTime startDealRemindTime = LocalDateTime.now().minusDays(dealExpireDays);
        LocalDateTime endDealRemindTime = LocalDateTime.now()
                .minusDays(Math.max(dealExpireDays - poolConfig.getNotifyDays(), 0));
        // 情况二：未跟进提醒日期区间
        Integer contactExpireDays = poolConfig.getContactExpireDays();
        LocalDateTime startContactRemindTime = LocalDateTime.now().minusDays(contactExpireDays);
        LocalDateTime endContactRemindTime = LocalDateTime.now()
                .minusDays(Math.max(contactExpireDays - poolConfig.getNotifyDays(), 0));
        query.and(q -> {
            // 情况一：成交超时提醒
            q.between(CrmCustomerDO::getOwnerTime, startDealRemindTime, endDealRemindTime)
            // 情况二：跟进超时提醒
            .or(w -> w.between(CrmCustomerDO::getOwnerTime, startContactRemindTime, endContactRemindTime)
                    .and(p -> p.between(CrmCustomerDO::getContactLastTime, startContactRemindTime, endContactRemindTime)
                            .or().isNull(CrmCustomerDO::getContactLastTime)));
        });
        return query;
    }

    /**
     * 获得需要过期到公海的客户列表
     *
     * @return 客户列表
     */
    default List<CrmCustomerDO> selectListByAutoPool(CrmCustomerPoolConfigDO poolConfig) {
        LambdaQueryWrapper<CrmCustomerDO> query = new LambdaQueryWrapper<>();
        query.gt(CrmCustomerDO::getOwnerUserId, 0);
        // 未锁定 + 未成交
        query.eq(CrmCustomerDO::getLockStatus, false).eq(CrmCustomerDO::getDealStatus, false);
        // 已经超时
        LocalDateTime dealExpireTime = LocalDateTime.now().minusDays(poolConfig.getDealExpireDays());
        LocalDateTime contactExpireTime = LocalDateTime.now().minusDays(poolConfig.getContactExpireDays());
        query.and(q -> {
            // 情况一：成交超时
            q.lt(CrmCustomerDO::getOwnerTime, dealExpireTime)
            // 情况二：跟进超时
            .or(w -> w.lt(CrmCustomerDO::getOwnerTime, contactExpireTime)
                    .and(p -> p.lt(CrmCustomerDO::getContactLastTime, contactExpireTime)
                            .or().isNull(CrmCustomerDO::getContactLastTime)));
        });
        return selectList(query);
    }

    default Long selectCountByTodayContact(Long ownerUserId) {
        MPJLambdaWrapperX<CrmCustomerDO> query = new MPJLambdaWrapperX<>();
        // 我负责的 + 非公海
        CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                CrmCustomerDO::getId, ownerUserId, CrmSceneTypeEnum.OWNER.getType());
        // 今天需联系
        LocalDateTime beginOfToday = LocalDateTimeUtil.beginOfDay(LocalDateTime.now());
        LocalDateTime endOfToday = LocalDateTimeUtil.endOfDay(LocalDateTime.now());
        query.between(CrmCustomerDO::getContactNextTime, beginOfToday, endOfToday);
        return selectCount(query);
    }

    default Long selectCountByFollow(Long ownerUserId) {
        MPJLambdaWrapperX<CrmCustomerDO> query = new MPJLambdaWrapperX<>();
        // 我负责的 + 非公海
        CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CUSTOMER.getType(),
                CrmCustomerDO::getId, ownerUserId, CrmSceneTypeEnum.OWNER.getType());
        // 未跟进
        query.eq(CrmCustomerDO::getFollowUpStatus, false);
        return selectCount(query);
    }

}
