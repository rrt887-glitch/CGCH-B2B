package cn.iocoder.yudao.module.channel.dal.mysql.outreach;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachPlanDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ChannelOutreachPlanMapper extends BaseMapperX<ChannelOutreachPlanDO> {

    default ChannelOutreachPlanDO selectLatestByCustomer(Long customerId) {
        return selectOne(new LambdaQueryWrapperX<ChannelOutreachPlanDO>()
                .eq(ChannelOutreachPlanDO::getCustomerId, customerId)
                .orderByDesc(ChannelOutreachPlanDO::getId)
                .last("LIMIT 1"));
    }

    default List<ChannelOutreachPlanDO> selectListByCustomers(Collection<Long> customerIds) {
        if (customerIds == null || customerIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapperX<ChannelOutreachPlanDO>()
                .in(ChannelOutreachPlanDO::getCustomerId, customerIds)
                .orderByDesc(ChannelOutreachPlanDO::getId));
    }

    default List<ChannelOutreachPlanDO> selectActiveByOwners(Collection<Long> ownerIds) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelOutreachPlanDO> q = new LambdaQueryWrapperX<ChannelOutreachPlanDO>()
                .eq(ChannelOutreachPlanDO::getStatus, ChannelOutreachPlanDO.STATUS_ACTIVE)
                .orderByAsc(ChannelOutreachPlanDO::getNextDueTime);
        if (ownerIds != null) {
            q.in(ChannelOutreachPlanDO::getOwnerUserId, ownerIds);
        }
        return selectList(q);
    }

}
