package cn.iocoder.yudao.module.channel.dal.mysql.quickreply;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.quickreply.ChannelQuickReplyCategoryDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ChannelQuickReplyCategoryMapper extends BaseMapperX<ChannelQuickReplyCategoryDO> {

    default List<ChannelQuickReplyCategoryDO> selectOrdered() {
        return selectList(new LambdaQueryWrapperX<ChannelQuickReplyCategoryDO>()
                .orderByAsc(ChannelQuickReplyCategoryDO::getSort)
                .orderByAsc(ChannelQuickReplyCategoryDO::getId));
    }

    default ChannelQuickReplyCategoryDO selectByName(String name) {
        return selectOne(ChannelQuickReplyCategoryDO::getName, name);
    }

}
