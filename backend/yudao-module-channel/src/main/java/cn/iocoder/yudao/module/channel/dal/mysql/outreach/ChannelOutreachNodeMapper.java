package cn.iocoder.yudao.module.channel.dal.mysql.outreach;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachNodeDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ChannelOutreachNodeMapper extends BaseMapperX<ChannelOutreachNodeDO> {

    default List<ChannelOutreachNodeDO> selectListByStrategy(String strategyCode) {
        return selectList(new LambdaQueryWrapperX<ChannelOutreachNodeDO>()
                .eq(ChannelOutreachNodeDO::getStrategyCode, strategyCode)
                .orderByAsc(ChannelOutreachNodeDO::getSort)
                .orderByAsc(ChannelOutreachNodeDO::getStepNo)
                .orderByAsc(ChannelOutreachNodeDO::getId));
    }

    default List<ChannelOutreachNodeDO> selectEnabledByStrategy(String strategyCode) {
        return selectList(new LambdaQueryWrapperX<ChannelOutreachNodeDO>()
                .eq(ChannelOutreachNodeDO::getStrategyCode, strategyCode)
                .eq(ChannelOutreachNodeDO::getEnabled, true)
                .orderByAsc(ChannelOutreachNodeDO::getSort)
                .orderByAsc(ChannelOutreachNodeDO::getStepNo)
                .orderByAsc(ChannelOutreachNodeDO::getId));
    }

}
