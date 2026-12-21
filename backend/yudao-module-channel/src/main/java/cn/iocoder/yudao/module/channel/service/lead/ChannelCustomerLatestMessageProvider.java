package cn.iocoder.yudao.module.channel.service.lead;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.service.mail.HtmlText;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerLatestMessageProvider;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 批量读取客户的最新聊天/邮件内容（WhatsApp / Facebook / Instagram / 官网 IM / 邮件），
 * 供 CRM 客户列表「最新信息」列展示（单次批量查询，无 N+1）。
 */
@Component
public class ChannelCustomerLatestMessageProvider implements CrmCustomerLatestMessageProvider {

    @Resource
    private ChannelWaConversationMapper channelWaConversationMapper;
    @Resource
    private ChannelMailMessageMapper channelMailMessageMapper;

    @Override
    public Map<Long, LatestMessage> getLatestMessages(Collection<Long> customerIds) {
        if (CollUtil.isEmpty(customerIds)) {
            return Map.of();
        }
        List<Long> ids = customerIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }

        Map<Long, LatestMessage> result = new LinkedHashMap<>();

        // 1. WhatsApp / Facebook / Instagram / 官网 IM 会话（每条会话已维护 lastMessagePreview 与 lastMessageTime）
        List<ChannelWaConversationDO> convs = channelWaConversationMapper.selectList(
                new LambdaQueryWrapperX<ChannelWaConversationDO>()
                        .select(ChannelWaConversationDO::getId,
                                ChannelWaConversationDO::getCustomerId,
                                ChannelWaConversationDO::getPlatform,
                                ChannelWaConversationDO::getLastMessagePreview,
                                ChannelWaConversationDO::getLastMessageTime)
                        .in(ChannelWaConversationDO::getCustomerId, ids)
                        .isNotNull(ChannelWaConversationDO::getLastMessagePreview)
                        .orderByDesc(ChannelWaConversationDO::getLastMessageTime)
                        .orderByDesc(ChannelWaConversationDO::getId));
        if (CollUtil.isNotEmpty(convs)) {
            for (ChannelWaConversationDO conv : convs) {
                if (conv.getCustomerId() == null || StrUtil.isBlank(conv.getLastMessagePreview())) {
                    continue;
                }
                String content = StrUtil.maxLength(conv.getLastMessagePreview().trim(), 500);
                result.putIfAbsent(conv.getCustomerId(),
                        new LatestMessage(content, conv.getLastMessageTime(), conv.platformLabel()));
            }
        }

        // 2. 邮件来往（仅拉取必要字段，按发送时间倒序取每个客户最新一封并与 IM 比较时间）
        List<ChannelMailMessageDO> mails = channelMailMessageMapper.selectList(
                new LambdaQueryWrapperX<ChannelMailMessageDO>()
                        .select(ChannelMailMessageDO::getId,
                                ChannelMailMessageDO::getCustomerId,
                                ChannelMailMessageDO::getSubject,
                                ChannelMailMessageDO::getSnippet,
                                ChannelMailMessageDO::getSentTime)
                        .in(ChannelMailMessageDO::getCustomerId, ids)
                        .orderByDesc(ChannelMailMessageDO::getSentTime)
                        .orderByDesc(ChannelMailMessageDO::getId));
        if (CollUtil.isNotEmpty(mails)) {
            Map<Long, ChannelMailMessageDO> latestMailByCustomer = new LinkedHashMap<>();
            for (ChannelMailMessageDO mail : mails) {
                if (mail.getCustomerId() != null) {
                    latestMailByCustomer.putIfAbsent(mail.getCustomerId(), mail);
                }
            }
            for (Map.Entry<Long, ChannelMailMessageDO> entry : latestMailByCustomer.entrySet()) {
                Long cid = entry.getKey();
                ChannelMailMessageDO mail = entry.getValue();
                String snippet = StrUtil.trimToEmpty(HtmlText.decodeEntities(mail.getSnippet()));
                String subject = StrUtil.trimToEmpty(HtmlText.decodeEntities(mail.getSubject()));
                String content = StrUtil.isNotBlank(snippet) ? snippet : subject;
                if (StrUtil.isBlank(content)) {
                    continue;
                }
                LatestMessage existing = result.get(cid);
                LocalDateTime mailTime = mail.getSentTime();
                if (existing == null || isNewer(mailTime, existing.time())) {
                    result.put(cid, new LatestMessage(StrUtil.maxLength(content, 500), mailTime, "邮件"));
                }
            }
        }

        return result;
    }

    private static boolean isNewer(LocalDateTime candidate, LocalDateTime current) {
        if (candidate == null) {
            return false;
        }
        return current == null || candidate.isAfter(current);
    }

}
