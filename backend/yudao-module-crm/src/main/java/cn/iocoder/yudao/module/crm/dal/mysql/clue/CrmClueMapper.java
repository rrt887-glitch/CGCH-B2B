package cn.iocoder.yudao.module.crm.dal.mysql.clue;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.module.crm.controller.admin.clue.vo.CrmCluePageReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.enums.common.CrmSceneTypeEnum;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 线索 Mapper
 *
 * @author Wanwan
 */
@Mapper
public interface CrmClueMapper extends BaseMapperX<CrmClueDO> {

    /**
     * 按 tag_ids 快照条件移除标签后的回写（语义同客户表的条件更新）：
     * 仅当库里仍是期望快照时才更新，且不改变 update_time；tagIds 按逗号分隔字符串传入。
     */
    @Update("UPDATE crm_clue SET tag_ids = #{tagIds}, update_time = update_time " +
            "WHERE id = #{id} AND tag_ids = #{expectedTagIds}")
    int updateTagIdsIfUnchanged(@Param("id") Long id, @Param("tagIds") String tagIds,
                                @Param("expectedTagIds") String expectedTagIds);

    default PageResult<CrmClueDO> selectPage(CrmCluePageReqVO pageReqVO, Long userId) {
        MPJLambdaWrapperX<CrmClueDO> query = new MPJLambdaWrapperX<>();
        // 拼接数据权限的查询条件；公海线索是没有负责人的线索
        if (Boolean.TRUE.equals(pageReqVO.getPool())) {
            query.isNull(CrmClueDO::getOwnerUserId);
        } else {
            CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CLUE.getType(),
                    CrmClueDO::getId, userId, pageReqVO.getSceneType());
        }
        // 拼接自身的查询条件
        query.selectAll(CrmClueDO.class)
                .likeIfPresent(CrmClueDO::getName, pageReqVO.getName())
                .eqIfPresent(CrmClueDO::getTransformStatus, pageReqVO.getTransformStatus())
                .likeIfPresent(CrmClueDO::getTelephone, pageReqVO.getTelephone())
                .likeIfPresent(CrmClueDO::getMobile, pageReqVO.getMobile())
                .eqIfPresent(CrmClueDO::getIndustryId, pageReqVO.getIndustryId())
                .eqIfPresent(CrmClueDO::getLevel, pageReqVO.getLevel())
                .eqIfPresent(CrmClueDO::getSource, pageReqVO.getSource())
                .eqIfPresent(CrmClueDO::getFollowUpStatus, pageReqVO.getFollowUpStatus())
                .eqIfPresent(CrmClueDO::getCountryCode, pageReqVO.getCountryCode())
                .eqIfPresent(CrmClueDO::getGroupId, pageReqVO.getGroupId())
                .eqIfPresent(CrmClueDO::getAiHosted, pageReqVO.getAiHosted())
                .betweenIfPresent(CrmClueDO::getCreateTime, pageReqVO.getCreateTime())
                .betweenIfPresent(CrmClueDO::getContactLastTime, pageReqVO.getContactLastTime())
                .orderByDesc(CrmClueDO::getId);
        if (pageReqVO.getTagId() != null) {
            query.apply("FIND_IN_SET({0}, t.tag_ids)", pageReqVO.getTagId());
        }
        return selectJoinPage(pageReqVO, CrmClueDO.class, query);
    }

    default Long selectCountByFollow(Long userId) {
        MPJLambdaWrapperX<CrmClueDO> query = new MPJLambdaWrapperX<>();
        // 我负责的 + 非公海
        CrmPermissionUtils.appendPermissionCondition(query, CrmBizTypeEnum.CRM_CLUE.getType(),
                CrmClueDO::getId, userId, CrmSceneTypeEnum.OWNER.getType());
        // 未跟进 + 未转化
        query.eq(CrmClueDO::getFollowUpStatus, false)
                .eq(CrmClueDO::getTransformStatus, false);
        return selectCount(query);
    }

}
