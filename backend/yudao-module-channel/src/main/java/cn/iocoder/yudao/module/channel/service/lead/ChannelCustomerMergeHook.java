package cn.iocoder.yudao.module.channel.service.lead;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiCaseDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mailbatch.ChannelMailBatchItemDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachPlanDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachTaskDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.research.ChannelResearchDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiCaseMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mailbatch.ChannelMailBatchItemMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.outreach.ChannelOutreachPlanMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.outreach.ChannelOutreachTaskMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.reactivate.ChannelReactivateItemMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.research.ChannelResearchMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerMergeHook;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.Collection;

/**
 * 重复客户合并时，将 channel 模块下所有关联到重复客户的记录迁移到主客户：
 * WhatsApp/社媒会话、邮件、AI 背调、成功案例、群发记录、沉睡客户唤醒记录。
 */
@Component
public class ChannelCustomerMergeHook implements CrmCustomerMergeHook {

    @Resource
    private ChannelWaConversationMapper waConversationMapper;
    @Resource
    private ChannelMailMessageMapper mailMessageMapper;
    @Resource
    private ChannelResearchMapper researchMapper;
    @Resource
    private ChannelAiCaseMapper aiCaseMapper;
    @Resource
    private ChannelMailBatchItemMapper mailBatchItemMapper;
    @Resource
    private ChannelReactivateItemMapper reactivateItemMapper;
    @Resource
    private ChannelOutreachPlanMapper outreachPlanMapper;
    @Resource
    private ChannelOutreachTaskMapper outreachTaskMapper;

    @Override
    public void onCustomersMerged(Long masterCustomerId, Collection<Long> mergedCustomerIds) {
        if (masterCustomerId == null || CollUtil.isEmpty(mergedCustomerIds)) {
            return;
        }
        waConversationMapper.update(null, new LambdaUpdateWrapper<ChannelWaConversationDO>()
                .in(ChannelWaConversationDO::getCustomerId, mergedCustomerIds)
                .set(ChannelWaConversationDO::getCustomerId, masterCustomerId));
        mailMessageMapper.update(null, new LambdaUpdateWrapper<ChannelMailMessageDO>()
                .in(ChannelMailMessageDO::getCustomerId, mergedCustomerIds)
                .set(ChannelMailMessageDO::getCustomerId, masterCustomerId));
        researchMapper.update(null, new LambdaUpdateWrapper<ChannelResearchDO>()
                .in(ChannelResearchDO::getCustomerId, mergedCustomerIds)
                .set(ChannelResearchDO::getCustomerId, masterCustomerId));
        aiCaseMapper.update(null, new LambdaUpdateWrapper<ChannelAiCaseDO>()
                .in(ChannelAiCaseDO::getCustomerId, mergedCustomerIds)
                .set(ChannelAiCaseDO::getCustomerId, masterCustomerId));
        mailBatchItemMapper.update(null, new LambdaUpdateWrapper<ChannelMailBatchItemDO>()
                .in(ChannelMailBatchItemDO::getCustomerId, mergedCustomerIds)
                .set(ChannelMailBatchItemDO::getCustomerId, masterCustomerId));
        reactivateItemMapper.update(null, new LambdaUpdateWrapper<ChannelReactivateItemDO>()
                .in(ChannelReactivateItemDO::getCustomerId, mergedCustomerIds)
                .set(ChannelReactivateItemDO::getCustomerId, masterCustomerId));
        outreachPlanMapper.update(null, new LambdaUpdateWrapper<ChannelOutreachPlanDO>()
                .in(ChannelOutreachPlanDO::getCustomerId, mergedCustomerIds)
                .set(ChannelOutreachPlanDO::getCustomerId, masterCustomerId));
        outreachTaskMapper.update(null, new LambdaUpdateWrapper<ChannelOutreachTaskDO>()
                .in(ChannelOutreachTaskDO::getCustomerId, mergedCustomerIds)
                .set(ChannelOutreachTaskDO::getCustomerId, masterCustomerId));
    }

}
