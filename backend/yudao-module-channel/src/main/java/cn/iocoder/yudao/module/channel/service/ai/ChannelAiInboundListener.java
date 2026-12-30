package cn.iocoder.yudao.module.channel.service.ai;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.service.event.ChannelInboundEvent;
import cn.iocoder.yudao.module.channel.service.lead.ChannelLeadService;
import cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService.InboundAction;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 收到新消息后异步处理：先线索自动建档，再交给 AI 回复，不阻塞收信与 Webhook。
 * WhatsApp 延迟几秒再处理：客户连发多条时只回复一次。
 */
@Component
@Slf4j
public class ChannelAiInboundListener {

    private final AtomicInteger seq = new AtomicInteger();
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(4, r -> {
        Thread t = new Thread(r, "channel-ai-" + seq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    @Resource
    private ChannelAiService aiService;
    @Resource
    private ChannelLeadService channelLeadService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.lead.ChannelPlatformLeadService channelPlatformLeadService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService channelSendPolicyService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.notify.ChannelNotifyService channelNotifyService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.outreach.ChannelOutreachService channelOutreachService;

    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper waConversationMapper;

    @Value("${cgch.ai.whatsapp-debounce-ms:3000}")
    private long whatsappDebounceMs;

    @EventListener
    public void onInbound(ChannelInboundEvent e) {
        long delay = "whatsapp".equals(e.channel()) ? whatsappDebounceMs : 0;
        executor.schedule(() -> {
            try {
                TenantUtils.execute(e.tenantId(), () -> {
                    // 0. 退订请求、退信：加入名单，不再建线索或回复
                    try {
                        InboundAction action = channelSendPolicyService.onInbound(e.channel(), e.refId(), e.messageId());
                        if (action != InboundAction.NONE) {
                            if (channelOutreachService != null) {
                                try {
                                    channelOutreachService.onChannelUnsubscribed(e.channel(), e.refId(), e.messageId());
                                } catch (Exception ignore) {
                                }
                            }
                            // R24 跨渠道同步只适用于客户明确退订/拒联；退信不能把 MAILER-DAEMON 或我方地址写进抑制名单
                            if (action == InboundAction.OPT_OUT) {
                                try {
                                    aiService.cancelPendingMarketingForOptOut(e.channel(), e.refId(), e.messageId());
                                } catch (Exception ignore) {
                                }
                            }
                            return;
                        }
                    } catch (Exception ex) {
                        log.warn("[onInbound][{} {}] 退订识别失败: {}", e.channel(), e.refId(), ex.getMessage());
                    }
                    // 0.5 留资邮箱：阿里国际站、中国制造网、官网表单等询盘通知 → 解析建线索，不让 AI 回复通知邮件
                    if ("mail".equals(e.channel())) {
                        try {
                            if (channelPlatformLeadService.handle(e.messageId())) {
                                return;
                            }
                        } catch (Exception ex) {
                            log.warn("[onInbound][mail {}] 平台询盘解析失败: {}", e.refId(), ex.getMessage());
                        }
                    }
                    // 0.8 WhatsApp 群聊：不建线索、不提醒；AI 只在手动开启了的群里回复
                    if (!"mail".equals(e.channel())) {
                        cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO conv =
                                waConversationMapper.selectById(e.refId());
                        if (conv != null && cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO.isGroup(conv.getWaId())) {
                            if (conv.allowsAiReply()) {
                                aiService.handleWhatsAppInbound(e.refId(), e.messageId());
                            }
                            return;
                        }
                    }
                    // 1. 线索自动建档（失败不影响 AI 回复）
                    try {
                        if ("mail".equals(e.channel())) {
                            channelLeadService.handleMail(e.refId());
                        } else {
                            channelLeadService.handleWhatsApp(e.refId());
                        }
                    } catch (Exception ex) {
                        log.warn("[onInbound][{} {}] 线索建档失败: {}", e.channel(), e.refId(), ex.getMessage());
                    }
                    // 2. 客户唤醒的回复提醒
                    try {
                        channelNotifyService.onInbound(e.channel(), e.refId(), e.messageId());
                    } catch (Exception ex) {
                        log.warn("[onInbound][{} {}] 回复提醒失败: {}", e.channel(), e.refId(), ex.getMessage());
                    }
                    // 2.5 智能触达：客户有效回复即停（过滤自动回执）
                    if (channelOutreachService != null) {
                        try {
                            channelOutreachService.onChannelInbound(e.channel(), e.refId(), e.messageId());
                        } catch (Exception ex) {
                            log.warn("[onInbound][{} {}] 智能触达回复停发处理失败: {}", e.channel(), e.refId(), ex.getMessage());
                        }
                    }
                    // 3. AI 回复
                    if ("mail".equals(e.channel())) {
                        aiService.handleMailInbound(e.refId());
                    } else {
                        aiService.handleWhatsAppInbound(e.refId(), e.messageId());
                    }
                });
            } catch (Exception ex) {
                log.warn("[onInbound][{} {}] AI 处理失败: {}", e.channel(), e.refId(), ex.getMessage());
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

}
