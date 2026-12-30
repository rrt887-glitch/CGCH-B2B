package cn.iocoder.yudao.module.channel.dal.mysql.ai;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiDraftDO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ChannelAiDraftMapper extends BaseMapperX<ChannelAiDraftDO> {

    /** 关闭某渠道 AI 接待时，立即清理该渠道历史待发送的自动草稿（保留人工主动触发的草稿） */
    default int discardPendingAutoDrafts(String channel) {
        return update(new ChannelAiDraftDO().setStatus(ChannelAiDraftDO.STATUS_DISCARDED),
                new LambdaUpdateWrapper<ChannelAiDraftDO>()
                        .eq(ChannelAiDraftDO::getChannel, channel)
                        .eq(ChannelAiDraftDO::getStatus, ChannelAiDraftDO.STATUS_PENDING)
                        .and(w -> w.isNull(ChannelAiDraftDO::getReason)
                                .or().ne(ChannelAiDraftDO::getReason, ChannelAiDraftDO.REASON_MANUAL)));
    }

    /** 清理指定会话/邮件下全部待发送的自动草稿（兜底清理版本升级前残留的多条旧草稿） */
    default int discardPendingAutoDraftsForRef(String channel, Long refId) {
        return update(new ChannelAiDraftDO().setStatus(ChannelAiDraftDO.STATUS_DISCARDED),
                new LambdaUpdateWrapper<ChannelAiDraftDO>()
                        .eq(ChannelAiDraftDO::getChannel, channel)
                        .eq(ChannelAiDraftDO::getRefId, refId)
                        .eq(ChannelAiDraftDO::getStatus, ChannelAiDraftDO.STATUS_PENDING)
                        .and(w -> w.isNull(ChannelAiDraftDO::getReason)
                                .or().ne(ChannelAiDraftDO::getReason, ChannelAiDraftDO.REASON_MANUAL)));
    }

    /** 清理指定会话/邮件下全部待处理草稿（新草稿落库前作废同会话旧待审稿，保证同一会话始终最多 1 条待审草稿） */
    default int discardAllPendingForRef(String channel, Long refId) {
        return update(new ChannelAiDraftDO().setStatus(ChannelAiDraftDO.STATUS_DISCARDED),
                new LambdaUpdateWrapper<ChannelAiDraftDO>()
                        .eq(ChannelAiDraftDO::getChannel, channel)
                        .eq(ChannelAiDraftDO::getRefId, refId)
                        .eq(ChannelAiDraftDO::getStatus, ChannelAiDraftDO.STATUS_PENDING));
    }

    /** 某封邮件 / 某个会话最新的待处理草稿 */
    default ChannelAiDraftDO selectLatestPending(String channel, Long refId) {
        List<ChannelAiDraftDO> list = selectList(new LambdaQueryWrapperX<ChannelAiDraftDO>()
                .eq(ChannelAiDraftDO::getChannel, channel).eq(ChannelAiDraftDO::getRefId, refId)
                .eq(ChannelAiDraftDO::getStatus, ChannelAiDraftDO.STATUS_PENDING)
                .orderByDesc(ChannelAiDraftDO::getId).last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    default PageResult<ChannelAiDraftDO> selectPage(PageParam page, String channel, String status) {
        return selectPage(page, new LambdaQueryWrapperX<ChannelAiDraftDO>()
                .eqIfPresent(ChannelAiDraftDO::getChannel, channel)
                .eqIfPresent(ChannelAiDraftDO::getStatus, status)
                .orderByDesc(ChannelAiDraftDO::getId));
    }

    /** 期间内 AI 判断需要转人工的记录 */
    default List<ChannelAiDraftDO> selectHandoffs(java.time.LocalDateTime start, java.time.LocalDateTime end, int limit) {
        return selectList(new LambdaQueryWrapperX<ChannelAiDraftDO>()
                .eq(ChannelAiDraftDO::getReason, ChannelAiDraftDO.REASON_HANDOFF)
                .ge(ChannelAiDraftDO::getCreateTime, start).lt(ChannelAiDraftDO::getCreateTime, end)
                .orderByDesc(ChannelAiDraftDO::getId).last("LIMIT " + limit));
    }

    /** 同一对象在该记录之后是否有命中了知识库的回复（说明缺口已补上） */
    default boolean existsHitAfter(String channel, Long refId, Long afterId) {
        return selectCount(new LambdaQueryWrapperX<ChannelAiDraftDO>()
                .eq(ChannelAiDraftDO::getChannel, channel).eq(ChannelAiDraftDO::getRefId, refId)
                .gt(ChannelAiDraftDO::getId, afterId).gt(ChannelAiDraftDO::getKnowledgeHits, 0)) > 0;
    }

    /** 期间内知识库没有命中任何资料的问题（排除已转人工及明确拒联退订记录） */
    default List<ChannelAiDraftDO> selectKnowledgeGaps(java.time.LocalDateTime start, java.time.LocalDateTime end, int limit) {
        return selectList(new LambdaQueryWrapperX<ChannelAiDraftDO>()
                .eq(ChannelAiDraftDO::getKnowledgeHits, 0).isNotNull(ChannelAiDraftDO::getQuestion)
                .ne(ChannelAiDraftDO::getQuestion, "")
                .ne(ChannelAiDraftDO::getReason, ChannelAiDraftDO.REASON_HANDOFF)
                .ne(ChannelAiDraftDO::getReason, "opt_out")
                .ge(ChannelAiDraftDO::getCreateTime, start).lt(ChannelAiDraftDO::getCreateTime, end)
                .orderByDesc(ChannelAiDraftDO::getId).last("LIMIT " + limit));
    }

}
