package cn.iocoder.yudao.module.channel.dal.mysql.ai;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiSalesPolicyVersionDO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ChannelAiSalesPolicyVersionMapper extends BaseMapperX<ChannelAiSalesPolicyVersionDO> {

    /** 当前全平台正在生效的已发布版本 */
    default ChannelAiSalesPolicyVersionDO selectActivePublished() {
        List<ChannelAiSalesPolicyVersionDO> list = selectList(new LambdaQueryWrapperX<ChannelAiSalesPolicyVersionDO>()
                .eq(ChannelAiSalesPolicyVersionDO::getIsActive, true)
                .eq(ChannelAiSalesPolicyVersionDO::getStatus, ChannelAiSalesPolicyVersionDO.STATUS_PUBLISHED)
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getVersionNo)
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** 当前待审核发布的草稿（全局最多保留一条工作草稿） */
    default ChannelAiSalesPolicyVersionDO selectWorkingDraft() {
        List<ChannelAiSalesPolicyVersionDO> list = selectList(new LambdaQueryWrapperX<ChannelAiSalesPolicyVersionDO>()
                .eq(ChannelAiSalesPolicyVersionDO::getStatus, ChannelAiSalesPolicyVersionDO.STATUS_DRAFT)
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** 全部历史发布/回滚版本列表（按版本号倒序） */
    default List<ChannelAiSalesPolicyVersionDO> selectVersionHistory() {
        return selectList(new LambdaQueryWrapperX<ChannelAiSalesPolicyVersionDO>()
                .ne(ChannelAiSalesPolicyVersionDO::getStatus, ChannelAiSalesPolicyVersionDO.STATUS_DRAFT)
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getVersionNo)
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getId));
    }

    /** 最大版本序号 */
    default int selectMaxVersionNo() {
        List<ChannelAiSalesPolicyVersionDO> list = selectList(new LambdaQueryWrapperX<ChannelAiSalesPolicyVersionDO>()
                .orderByDesc(ChannelAiSalesPolicyVersionDO::getVersionNo)
                .last("LIMIT 1"));
        if (list.isEmpty() || list.get(0).getVersionNo() == null) {
            return 0;
        }
        return list.get(0).getVersionNo();
    }

    /** 将所有当前生效版本置为非激活 */
    default void deactivateAll(String nextStatusForActive) {
        LambdaUpdateWrapper<ChannelAiSalesPolicyVersionDO> wrapper = new LambdaUpdateWrapper<ChannelAiSalesPolicyVersionDO>()
                .eq(ChannelAiSalesPolicyVersionDO::getIsActive, true)
                .set(ChannelAiSalesPolicyVersionDO::getIsActive, false);
        if (nextStatusForActive != null) {
            wrapper.set(ChannelAiSalesPolicyVersionDO::getStatus, nextStatusForActive);
        }
        update(new ChannelAiSalesPolicyVersionDO(), wrapper);
    }

}
