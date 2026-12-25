package cn.iocoder.yudao.module.channel.service.event;

import java.time.LocalDateTime;

/**
 * 向客户成功发出一条消息后发布的事件（WhatsApp / Messenger / Instagram / 扫码号 / 邮件）。
 * 由 ChannelWhatsAppService、ChannelMailService 在消息成功落库后同步发布；
 * 智能触达用它作为「首轮有效回复」的计时起点（仅对 新询盘/明确需求 且未成交、客户之后没再回复的客户自动建 7 轮计划）。
 */
public record ChannelOutboundSentEvent(Long customerId, String channel, Long conversationId, LocalDateTime sentAt) {
}
