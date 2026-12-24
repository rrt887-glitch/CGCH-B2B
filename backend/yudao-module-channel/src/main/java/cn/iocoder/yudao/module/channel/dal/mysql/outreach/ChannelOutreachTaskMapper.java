package cn.iocoder.yudao.module.channel.dal.mysql.outreach;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachTaskDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Mapper
public interface ChannelOutreachTaskMapper extends BaseMapperX<ChannelOutreachTaskDO> {

    default List<ChannelOutreachTaskDO> selectByPlanId(Long planId) {
        return selectList(new LambdaQueryWrapperX<ChannelOutreachTaskDO>()
                .eq(ChannelOutreachTaskDO::getPlanId, planId)
                .orderByAsc(ChannelOutreachTaskDO::getStepNo)
                .orderByAsc(ChannelOutreachTaskDO::getId));
    }

    default List<ChannelOutreachTaskDO> selectByPlanIds(Collection<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapperX<ChannelOutreachTaskDO>()
                .in(ChannelOutreachTaskDO::getPlanId, planIds)
                .orderByAsc(ChannelOutreachTaskDO::getStepNo)
                .orderByAsc(ChannelOutreachTaskDO::getId));
    }

    default List<ChannelOutreachTaskDO> selectDueTasks(LocalDateTime now, Collection<Long> ownerIds) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelOutreachTaskDO> q = new LambdaQueryWrapperX<ChannelOutreachTaskDO>()
                .in(ChannelOutreachTaskDO::getStatus, List.of(
                        ChannelOutreachTaskDO.STATUS_PENDING,
                        ChannelOutreachTaskDO.STATUS_DRAFT_READY,
                        ChannelOutreachTaskDO.STATUS_FAILED))
                .le(ChannelOutreachTaskDO::getDueTime, now)
                .orderByAsc(ChannelOutreachTaskDO::getDueTime);
        if (ownerIds != null) {
            q.in(ChannelOutreachTaskDO::getOwnerUserId, ownerIds);
        }
        return selectList(q);
    }

    default List<ChannelOutreachTaskDO> selectByRange(LocalDateTime start, LocalDateTime end, Collection<Long> ownerIds) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelOutreachTaskDO> q = new LambdaQueryWrapperX<ChannelOutreachTaskDO>()
                .ge(ChannelOutreachTaskDO::getDueTime, start)
                .lt(ChannelOutreachTaskDO::getDueTime, end)
                .orderByDesc(ChannelOutreachTaskDO::getDueTime);
        if (ownerIds != null) {
            q.in(ChannelOutreachTaskDO::getOwnerUserId, ownerIds);
        }
        return selectList(q);
    }

}
