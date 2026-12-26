package cn.iocoder.yudao.module.channel.service.outreach;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope;
import cn.iocoder.yudao.module.channel.controller.admin.mail.vo.ChannelMailSendReqVO;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaSendReqVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachNodeDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachPlanDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachTaskDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.outreach.ChannelOutreachNodeMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.outreach.ChannelOutreachPlanMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.outreach.ChannelOutreachTaskMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiService;
import cn.iocoder.yudao.module.channel.service.ai.LlmClient;
import cn.iocoder.yudao.module.channel.service.dashboard.ChannelDashboardService;
import cn.iocoder.yudao.module.channel.service.dashboard.DashboardSignalDetector;
import cn.iocoder.yudao.module.channel.service.mail.ChannelMailService;
import cn.iocoder.yudao.module.channel.service.notify.ChannelNotifyService;
import cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService;
import cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantGuard;
import cn.iocoder.yudao.module.channel.service.whatsapp.ChannelWhatsAppService;
import cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.followup.CrmFollowUpRecordDO;
import cn.iocoder.yudao.module.crm.dal.mysql.contract.CrmContractMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.followup.CrmFollowUpRecordMapper;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import cn.iocoder.yudao.module.system.service.tenant.TenantService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * CRM 智能跟进与 7 轮客户触达核心服务（P0 + P1）：
 * - 话术库 7 轮节点统一配置（修改模板不改写历史发送记录）
 * - 新老客户 7 轮计时与状态机（首次有效回复成功起计时，跳过已过期节点不集中补发）
 * - 手动提醒绝对优先（手动日期与系统节点日期独立存储，手动日期前暂缓系统自动触达）
 * - 客户有效回复即停（过滤自动回执）、拒绝加禁联名单、阶段推进停止、30 天未回标记沉睡
 * - AI 个性化起草、批量起草、发前强校验 + Redis 幂等锁防重复发送
 * - 智能触达独立效果分析报表（7 天回复归因、30 天成交归因，与全体询盘指标分母分离）
 */
@Service
@Slf4j
public class ChannelOutreachService {

    @Resource
    private ChannelOutreachNodeMapper nodeMapper;
    @Resource
    private ChannelOutreachPlanMapper planMapper;
    @Resource
    private ChannelOutreachTaskMapper taskMapper;
    @Resource
    private CrmCustomerMapper crmCustomerMapper;
    @Resource
    private CrmContractMapper crmContractMapper;
    @Resource
    private ChannelWaConversationMapper waConversationMapper;
    @Resource
    private ChannelWaAccountMapper channelWaAccountMapper;
    @Resource
    private ChannelWaMessageMapper waMessageMapper;
    @Resource
    private ChannelMailMessageMapper mailMessageMapper;
    @Resource
    private ChannelMailAccountMapper channelMailAccountMapper;
    @Resource
    private ChannelDashboardService channelDashboardService;
    @Resource
    private ChannelAiService channelAiService;
    @Resource
    private ChannelWhatsAppService channelWhatsAppService;
    @Resource
    private ChannelMailService channelMailService;
    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private CrmFollowUpRecordMapper crmFollowUpRecordMapper;
    @Resource
    private ChannelSendPolicyService channelSendPolicyService;
    @Resource
    private ChannelNotifyService channelNotifyService;
    @Resource
    private ChannelTenantGuard channelTenantGuard;
    @Resource
    private TenantService tenantService;

    /** 到期待办通知去重：tenant:user -> yyyy-MM-dd（每天每人一条） */
    private final Map<String, String> outreachNotifiedDay = new java.util.concurrent.ConcurrentHashMap<>();

    // ==================== 1. 话术库 · 7 轮节点配置 ====================

    public List<ChannelOutreachNodeDO> listNodes(String strategyCode) {
        String code = StrUtil.blankToDefault(strategyCode, ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY);
        List<ChannelOutreachNodeDO> list = nodeMapper.selectListByStrategy(code);
        if (list.isEmpty()) {
            seedDefaultNodes(code);
            list = nodeMapper.selectListByStrategy(code);
        }
        return list;
    }

    private void seedDefaultNodes(String strategyCode) {
        List<ChannelOutreachNodeDO> defaults = List.of(
                node(strategyCode, 1, "24 小时", 24, "唤醒询盘记忆",
                        "Hi {customerName}, following up on your inquiry about {product}. Are you mainly sourcing for retail, online store, or wholesale?",
                        "产品图片"),
                node(strategyCode, 2, "第 3 天", 72, "挖掘需求",
                        "Hi {customerName}, do you have a target price, estimated quantity, or customization requirement for {product}? I can prepare a tailored proposal for you.",
                        "产品目录"),
                node(strategyCode, 3, "第 7 天", 168, "展示产品",
                        "Hi {customerName}, sharing a quick overview of our {product} quality and options. Would you like me to send color options and full specifications?",
                        "产品视频"),
                node(strategyCode, 4, "第 14 天", 336, "邀请试样",
                        "Hi {customerName}, would you like to evaluate a sample of {product} first? I can share sample pricing and packaging options right away.",
                        "样品色卡"),
                node(strategyCode, 5, "第 20 天", 480, "建立信任",
                        "Hi {customerName}, happy to share our factory quality inspection reports and compliance certificates for {product} if helpful for your team.",
                        "质检资料"),
                node(strategyCode, 6, "第 25 天", 600, "确认计划",
                        "Hi {customerName}, when do you plan to receive your next shipment? I can check our latest production lead time and shipping options for {country}.",
                        "交付计划"),
                node(strategyCode, 7, "第 30 天", 720, "确认意愿",
                        "Hi {customerName}, checking in one last time on {product}. If there is no plan for now, I will pause follow-ups—feel free to reach out anytime.",
                        "按需配置")
        );
        for (ChannelOutreachNodeDO n : defaults) {
            nodeMapper.insert(n);
        }
    }

    private static ChannelOutreachNodeDO node(String strategyCode, int step, String name, int hours,
                                              String purpose, String content, String assetHint) {
        return ChannelOutreachNodeDO.builder()
                .strategyCode(strategyCode)
                .stepNo(step)
                .name(name)
                .offsetHours(hours)
                .purpose(purpose)
                .templateContent(content)
                .assetHint(assetHint)
                .channelScope("all")
                .execMode(ChannelOutreachNodeDO.EXEC_AI_ASSIST)
                .enabled(true)
                .sort(step)
                .build();
    }

    public Long saveNode(ChannelOutreachNodeDO req) {
        if (StrUtil.isBlank(req.getName()) || req.getOffsetHours() == null || req.getOffsetHours() <= 0) {
            throw new ServiceException(400, "节点名称与触发时间不能为空");
        }
        String strategy = StrUtil.blankToDefault(req.getStrategyCode(), ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY);
        req.setStrategyCode(strategy);
        req.setPurpose(StrUtil.nullToEmpty(req.getPurpose()));
        if (req.getTemplateContent() == null) {
            req.setTemplateContent("");
        }
        if (StrUtil.isBlank(req.getChannelScope())) {
            req.setChannelScope("all");
        }
        if (StrUtil.isBlank(req.getExecMode())) {
            req.setExecMode(ChannelOutreachNodeDO.EXEC_AI_ASSIST);
        }
        // 「全自动发送」已下线（当前没有自动发送调度），历史/非法值统一按「AI 起草 + 人工确认」保存
        if (ChannelOutreachNodeDO.EXEC_AUTO.equals(req.getExecMode())) {
            req.setExecMode(ChannelOutreachNodeDO.EXEC_AI_ASSIST);
        }
        if (req.getEnabled() == null) {
            req.setEnabled(true);
        }
        if (req.getId() == null) {
            List<ChannelOutreachNodeDO> existing = nodeMapper.selectListByStrategy(strategy);
            int nextStep = existing.stream().mapToInt(n -> n.getStepNo() == null ? 0 : n.getStepNo()).max().orElse(0) + 1;
            if (req.getStepNo() == null) {
                req.setStepNo(nextStep);
            }
            if (req.getSort() == null) {
                req.setSort(nextStep);
            }
            nodeMapper.insert(req);
            return req.getId();
        }
        nodeMapper.updateById(req);
        return req.getId();
    }

    public void deleteNode(Long id) {
        nodeMapper.deleteById(id);
    }

    public void toggleNode(Long id, boolean enabled) {
        nodeMapper.updateById(new ChannelOutreachNodeDO().setId(id).setEnabled(enabled));
    }

    // ==================== 2. 计划生命周期（含老客户初始化） ====================

    /** 为当前租户已存在的新询盘老客户补建 7 轮触达计划（跳过已过期节点，不集中补发） */
    public Map<String, Integer> bootstrapExistingCustomers(Long loginUserId) {
        Scope scope = channelDashboardService.resolveScope(loginUserId, null);
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CrmCustomerDO> q = new LambdaQueryWrapperX<CrmCustomerDO>()
                .in(CrmCustomerDO::getStage, List.of(1, 7))
                .ne(CrmCustomerDO::getDealStatus, true)
                .orderByDesc(CrmCustomerDO::getId)
                .last("LIMIT 500");
        if (!scope.isAll()) {
            q.in(CrmCustomerDO::getOwnerUserId, scope.getUserIds().isEmpty() ? List.of(-1L) : scope.getUserIds());
        }
        List<CrmCustomerDO> customers = crmCustomerMapper.selectList(q);
        int created = 0;
        int skipped = 0;
        LocalDateTime now = LocalDateTime.now();
        for (CrmCustomerDO c : customers) {
            if (planMapper.selectLatestByCustomer(c.getId()) != null) {
                skipped++;
                continue;
            }
            FirstReplyAnchor anchor = findFirstOutboundAnchor(c.getId());
            if (anchor == null) {
                skipped++;
                continue;
            }
            // 若首次回复后客户已有后续有效回复，则不需要建未回复计划
            if (anchor.hasLaterCustomerReply()) {
                skipped++;
                continue;
            }
            if (createPlanForCustomer(c, anchor.firstReplyTime(), anchor.channel(), anchor.conversationId(), now, true) != null) {
                created++;
            } else {
                skipped++;
            }
        }
        return Map.of("created", created, "skipped", skipped);
    }

    private record FirstReplyAnchor(LocalDateTime firstReplyTime, String channel, Long conversationId,
                                    boolean hasLaterCustomerReply) {
    }

    private FirstReplyAnchor findFirstOutboundAnchor(Long customerId) {
        // 先查 WhatsApp/社媒会话
        List<ChannelWaConversationDO> convs = waConversationMapper.selectList(
                new LambdaQueryWrapperX<ChannelWaConversationDO>()
                        .eq(ChannelWaConversationDO::getCustomerId, customerId)
                        .orderByDesc(ChannelWaConversationDO::getLastMessageTime)
                        .last("LIMIT 3"));
        for (ChannelWaConversationDO conv : convs) {
            List<ChannelWaMessageDO> msgs = waMessageMapper.selectList(new LambdaQueryWrapperX<ChannelWaMessageDO>()
                    .eq(ChannelWaMessageDO::getConversationId, conv.getId())
                    .orderByAsc(ChannelWaMessageDO::getMessageTime)
                    .last("LIMIT 100"));
            LocalDateTime firstOut = null;
            boolean laterIn = false;
            for (ChannelWaMessageDO m : msgs) {
                if (m.getDirection() != null && m.getDirection() == 2 && firstOut == null) {
                    firstOut = m.getMessageTime();
                } else if (firstOut != null && m.getDirection() != null && m.getDirection() == 1
                        && !OutreachTemplateRenderer.isAutoReply(null, m.getTextBody())) {
                    laterIn = true;
                }
            }
            if (firstOut != null) {
                return new FirstReplyAnchor(firstOut, StrUtil.blankToDefault(conv.getPlatform(), "whatsapp"), conv.getId(), laterIn);
            }
        }
        // 再查企业邮件
        List<ChannelMailMessageDO> mails = mailMessageMapper.selectList(new LambdaQueryWrapperX<ChannelMailMessageDO>()
                .eq(ChannelMailMessageDO::getCustomerId, customerId)
                .ne(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_DRAFT)
                .orderByAsc(ChannelMailMessageDO::getSentTime)
                .last("LIMIT 100"));
        LocalDateTime firstOut = null;
        boolean laterIn = false;
        for (ChannelMailMessageDO m : mails) {
            if (m.getDirection() != null && m.getDirection() == 2 && firstOut == null) {
                firstOut = m.getSentTime();
            } else if (firstOut != null && m.getDirection() != null && m.getDirection() == 1
                    && !OutreachTemplateRenderer.isAutoReply(m.getSubject(), m.getSnippet())) {
                laterIn = true;
            }
        }
        return firstOut == null ? null : new FirstReplyAnchor(firstOut, "mail", null, laterIn);
    }

    /** 首次有效回复成功时创建 7 轮触达计划（幂等） */
    @Transactional(rollbackFor = Exception.class)
    public ChannelOutreachPlanDO createPlanForCustomer(CrmCustomerDO c, LocalDateTime anchorTime,
                                                       String channel, Long conversationId,
                                                       LocalDateTime now, boolean skipExpired) {
        ChannelOutreachPlanDO existing = planMapper.selectLatestByCustomer(c.getId());
        if (existing != null && (ChannelOutreachPlanDO.STATUS_ACTIVE.equals(existing.getStatus())
                || ChannelOutreachPlanDO.STATUS_DO_NOT_CONTACT.equals(existing.getStatus()))) {
            return existing;
        }
        LocalDateTime ref = now == null ? LocalDateTime.now() : now;
        // 方案B：有 24h 会话窗口的渠道（Messenger / Instagram / WhatsApp 官方号）不再排 7 轮，
        // 只在「窗口关闭前」排 1 次提醒；窗口已关/来不及则不建，等客户来信后再触发。
        if (channelWindowEnd(conversationId) != null) {
            LocalDateTime windowDue = windowReminderDue(conversationId, anchorTime, ref);
            if (windowDue == null) {
                return null;
            }
            return createWindowReminderPlan(c, anchorTime, channel, conversationId, windowDue);
        }
        List<ChannelOutreachNodeDO> nodes = listNodes(ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY)
                .stream().filter(n -> Boolean.TRUE.equals(n.getEnabled())).toList();
        if (nodes.isEmpty()) {
            return null;
        }
        ChannelOutreachPlanDO plan = ChannelOutreachPlanDO.builder()
                .customerId(c.getId())
                .ownerUserId(c.getOwnerUserId())
                .strategyCode(ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY)
                .anchorTime(anchorTime)
                .status(ChannelOutreachPlanDO.STATUS_ACTIVE)
                .totalSteps(nodes.size())
                .completedSteps(0)
                .currentStep(1)
                .dormant(false)
                .channel(StrUtil.blankToDefault(channel, "whatsapp"))
                .conversationId(conversationId)
                .build();
        planMapper.insert(plan);

        LocalDateTime firstValidDue = null;
        int firstValidStep = 1;
        for (int i = 0; i < nodes.size(); i++) {
            ChannelOutreachNodeDO n = nodes.get(i);
            int stepNo = i + 1;
            LocalDateTime due = anchorTime.plusHours(n.getOffsetHours() == null ? 24 : n.getOffsetHours());
            boolean expired = skipExpired && due.plusHours(OutreachTemplateRenderer.OVERDUE_GRACE_HOURS).isBefore(ref);
            ChannelOutreachTaskDO task = ChannelOutreachTaskDO.builder()
                    .planId(plan.getId())
                    .customerId(c.getId())
                    .ownerUserId(c.getOwnerUserId())
                    .nodeId(n.getId())
                    .stepNo(stepNo)
                    .stepName(n.getName())
                    .purpose(n.getPurpose())
                    .dueTime(due)
                    .status(expired ? ChannelOutreachTaskDO.STATUS_SKIPPED : ChannelOutreachTaskDO.STATUS_PENDING)
                    .execMode(StrUtil.blankToDefault(n.getExecMode(), ChannelOutreachNodeDO.EXEC_AI_ASSIST))
                    .channel(StrUtil.blankToDefault(channel, "whatsapp"))
                    .conversationId(conversationId)
                    .attachments(n.getAttachments())
                    .repliedAfter(false)
                    .build();
            taskMapper.insert(task);
            if (!expired && firstValidDue == null) {
                firstValidDue = due;
                firstValidStep = stepNo;
            }
        }
        if (firstValidDue == null) {
            plan.setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT)
                    .setDormant(true)
                    .setStopReason("历史超过 30 天未回复，已自动归入沉睡客户");
        } else {
            plan.setNextDueTime(firstValidDue).setCurrentStep(firstValidStep);
        }
        planMapper.updateById(plan);
        return plan;
    }

    // ==================== 2.5 渠道 24h 窗口感知（方案B：受限渠道只在窗口内提醒 1 次） ====================

    /** 渠道 24h 会话窗口小时数（Messenger / Instagram / WhatsApp 官方号等；Evolution 扫码号 / 官网 IM / 邮件不受限） */
    private static final int CHANNEL_WINDOW_HOURS = 24;
    /** 受限渠道的窗口内提醒提前量：在窗口关闭前 2 小时提醒 */
    private static final int WINDOW_REMIND_BEFORE_HOURS = 2;

    /**
     * 渠道 24h 会话窗口的关闭时间。
     * 返回 null：不受窗口限制（官网 IM / 视频评论 / Evolution 扫码号 / 邮件等）。
     * 返回 LocalDateTime.MIN：是受限渠道，但会话没有客户来信时间（窗口已关，无法发送）。
     */
    private LocalDateTime channelWindowEnd(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        ChannelWaConversationDO conv = waConversationMapper.selectById(conversationId);
        if (conv == null) {
            return null;
        }
        if (conv.isWeb() || cn.iocoder.yudao.module.channel.service.social.ChannelSocialService.isSocial(conv.getPlatform())) {
            return null; // 官网 IM、视频评论没有 24h 窗口
        }
        ChannelWaAccountDO acc = channelWaAccountMapper.selectById(conv.getAccountId());
        if (acc == null || acc.isEvolution()) {
            return null; // Evolution 扫码接入的 WhatsApp 没有客服窗口限制
        }
        LocalDateTime lastIn = conv.getLastInboundTime();
        return lastIn == null ? LocalDateTime.MIN : lastIn.plusHours(CHANNEL_WINDOW_HOURS);
    }

    /**
     * 受限渠道的「窗口内提醒」到期时间：窗口关闭前 2 小时；若我们首轮发得太晚，则改为首轮后 30 分钟（仍须在窗口内）。
     * 窗口已关闭 / 来不及 → 返回 null（不建计划，等客户来信后再触发）。
     */
    private LocalDateTime windowReminderDue(Long conversationId, LocalDateTime anchorTime, LocalDateTime ref) {
        LocalDateTime winEnd = channelWindowEnd(conversationId);
        if (winEnd == null || LocalDateTime.MIN.equals(winEnd) || !winEnd.isAfter(ref) || anchorTime == null) {
            return null;
        }
        LocalDateTime due = winEnd.minusHours(WINDOW_REMIND_BEFORE_HOURS);
        if (due.isBefore(anchorTime)) {
            due = anchorTime.plusMinutes(30);
        }
        if (!due.isBefore(winEnd) || !due.isAfter(ref)) {
            return null;
        }
        return due;
    }

    /** 方案B：受限渠道只建 1 个「窗口内提醒」任务（窗口关闭前提醒去会话内跟进/原生回复），不再排 7 轮 */
    private ChannelOutreachPlanDO createWindowReminderPlan(CrmCustomerDO c, LocalDateTime anchorTime, String channel,
                                                           Long conversationId, LocalDateTime due) {
        List<ChannelOutreachNodeDO> nodes = listNodes(ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY)
                .stream().filter(n -> Boolean.TRUE.equals(n.getEnabled())).toList();
        ChannelOutreachNodeDO firstNode = nodes.isEmpty() ? null : nodes.get(0);
        String plat = StrUtil.blankToDefault(channel, "messenger");
        ChannelOutreachPlanDO plan = ChannelOutreachPlanDO.builder()
                .customerId(c.getId())
                .ownerUserId(c.getOwnerUserId())
                .strategyCode(ChannelOutreachNodeDO.STRATEGY_NEW_INQUIRY_NO_REPLY)
                .anchorTime(anchorTime)
                .status(ChannelOutreachPlanDO.STATUS_ACTIVE)
                .totalSteps(1)
                .completedSteps(0)
                .currentStep(1)
                .dormant(false)
                .channel(plat)
                .conversationId(conversationId)
                .build();
        planMapper.insert(plan);
        ChannelOutreachTaskDO task = ChannelOutreachTaskDO.builder()
                .planId(plan.getId())
                .customerId(c.getId())
                .ownerUserId(c.getOwnerUserId())
                .nodeId(firstNode == null ? null : firstNode.getId())
                .stepNo(1)
                .stepName("窗口内提醒")
                .purpose("24h 会话窗口关闭前提醒：在会话内跟进一条，或去原生回复")
                .dueTime(due)
                .status(ChannelOutreachTaskDO.STATUS_PENDING)
                .execMode(ChannelOutreachNodeDO.EXEC_AI_ASSIST)
                .channel(plat)
                .conversationId(conversationId)
                .attachments(firstNode == null ? null : firstNode.getAttachments())
                .repliedAfter(false)
                .build();
        taskMapper.insert(task);
        plan.setNextDueTime(due).setCurrentStep(1);
        planMapper.updateById(plan);
        return plan;
    }

    /**
     * 若该计划是受限渠道且 24h 窗口已关闭：把未处理的任务标记为跳过，计划结束（等客户来信后再重新触发）。
     * 返回 true 表示已按「窗口关闭」处理（调用方应跳过该任务/不提醒）。
     */
    private boolean expireClosedWindowPlan(ChannelOutreachPlanDO plan, LocalDateTime now) {
        if (plan == null || plan.getConversationId() == null) {
            return false;
        }
        String ch = StrUtil.nullToEmpty(plan.getChannel()).toLowerCase();
        if (!("messenger".equals(ch) || "instagram".equals(ch) || "whatsapp".equals(ch))) {
            return false;
        }
        LocalDateTime winEnd = channelWindowEnd(plan.getConversationId());
        if (winEnd == null) {
            return false;
        }
        if (!LocalDateTime.MIN.equals(winEnd) && winEnd.isAfter(now)) {
            return false;
        }
        List<ChannelOutreachTaskDO> tasks = taskMapper.selectByPlanId(plan.getId());
        for (ChannelOutreachTaskDO t : tasks) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus())) {
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_SKIPPED)
                        .setFailReason("24h 会话窗口已关闭，未发送（等客户来信后再跟进）"));
            }
        }
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT)
                .setDormant(true).setNextDueTime(null)
                .setStopReason("渠道 24h 会话窗口已关闭，窗口内提醒未处理，已结束（等客户来信）"));
        return true;
    }

    /** 定时兜底：把所有租户里「窗口已关闭」的受限渠道计划/提醒收尾（不再挂在待办里，也不再通知） */
    public int expireClosedWindowRemindersForAllTenants() {
        List<TenantDO> tenants = TenantUtils.executeIgnore(() -> tenantService.getTenantListByStatus(
                cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.ENABLE.getStatus()));
        if (CollUtil.isEmpty(tenants)) {
            return 0;
        }
        int closed = 0;
        for (TenantDO tenant : tenants) {
            Long tenantId = tenant.getId();
            if (tenantId == null || !channelTenantGuard.isActive(tenantId)) {
                continue;
            }
            try {
                Integer n = TenantUtils.execute(tenantId, () -> {
                    List<ChannelOutreachPlanDO> plans = planMapper.selectActiveByOwners(null);
                    if (CollUtil.isEmpty(plans)) {
                        return 0;
                    }
                    LocalDateTime now = LocalDateTime.now();
                    int c = 0;
                    for (ChannelOutreachPlanDO plan : plans) {
                        if (expireClosedWindowPlan(plan, now)) {
                            c++;
                        }
                    }
                    return c;
                });
                closed += n == null ? 0 : n;
            } catch (Exception ex) {
                log.warn("[expireClosedWindowReminders][租户 {} 收尾失败] {}", tenantId, ex.getMessage());
            }
        }
        return closed;
    }

    /**
     * 旧数据迁移：部署前按 7 轮逻辑建的「受限渠道」计划（totalSteps>1）→ 关掉旧计划并作废剩余任务；
     * 若 24h 窗口还开着且还排得下，则按方案 B 重建为 1 条「窗口内提醒」（窗口已关则交给 expire 收尾）。
     */
    private boolean migrateLegacyWindowPlan(ChannelOutreachPlanDO plan, LocalDateTime now) {
        if (plan == null || plan.getConversationId() == null) {
            return false;
        }
        Integer total = plan.getTotalSteps();
        if (total == null || total <= 1) {
            return false; // 已经是新的窗口内提醒计划
        }
        String ch = StrUtil.nullToEmpty(plan.getChannel()).toLowerCase();
        if (!("messenger".equals(ch) || "instagram".equals(ch) || "whatsapp".equals(ch))) {
            return false;
        }
        LocalDateTime winEnd = channelWindowEnd(plan.getConversationId());
        if (winEnd == null || LocalDateTime.MIN.equals(winEnd) || !winEnd.isAfter(now)) {
            return false; // 不是受限渠道 / 窗口已关（交给 expireClosedWindowPlan）
        }
        CrmCustomerDO c = crmCustomerMapper.selectById(plan.getCustomerId());
        if (c == null) {
            return false;
        }
        List<ChannelOutreachTaskDO> tasks = taskMapper.selectByPlanId(plan.getId());
        for (ChannelOutreachTaskDO t : tasks) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus())) {
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_SKIPPED)
                        .setFailReason("已按新策略改为窗口内提醒（旧 7 轮计划作废）"));
            }
        }
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT)
                .setDormant(true)
                .setStopReason("受限渠道已切换为窗口内提醒策略，旧 7 轮计划作废"));
        createPlanForCustomer(c, plan.getAnchorTime(), plan.getChannel(), plan.getConversationId(), now, true);
        return true;
    }

    private int migrateLegacyWindowPlansForTenant(LocalDateTime now) {
        List<ChannelOutreachPlanDO> plans = planMapper.selectActiveByOwners(null);
        if (CollUtil.isEmpty(plans)) {
            return 0;
        }
        int n = 0;
        for (ChannelOutreachPlanDO plan : plans) {
            try {
                if (migrateLegacyWindowPlan(plan, now)) {
                    n++;
                }
            } catch (Exception ex) {
                log.warn("[migrateLegacyWindowPlan][计划 {} 迁移失败] {}", plan.getId(), ex.getMessage());
            }
        }
        return n;
    }

    /** 定时兜底：把旧 7 轮受限渠道计划迁移为窗口内提醒（部署前的历史数据） */
    public int migrateLegacyWindowPlansForAllTenants() {
        List<TenantDO> tenants = TenantUtils.executeIgnore(() -> tenantService.getTenantListByStatus(
                cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.ENABLE.getStatus()));
        if (CollUtil.isEmpty(tenants)) {
            return 0;
        }
        int migrated = 0;
        for (TenantDO tenant : tenants) {
            Long tenantId = tenant.getId();
            if (tenantId == null || !channelTenantGuard.isActive(tenantId)) {
                continue;
            }
            try {
                Integer n = TenantUtils.execute(tenantId, () -> migrateLegacyWindowPlansForTenant(LocalDateTime.now()));
                migrated += n == null ? 0 : n;
            } catch (Exception ex) {
                log.warn("[migrateLegacyWindowPlans][租户 {} 迁移失败] {}", tenantId, ex.getMessage());
            }
        }
        return migrated;
    }

    /** 收到客户有效回复时立即停止当前触达计划并完成 7 天回复归因 */
    @Transactional(rollbackFor = Exception.class)
    public void onCustomerInboundReply(Long customerId, String subject, String body, LocalDateTime replyTime) {
        if (customerId == null || OutreachTemplateRenderer.isAutoReply(subject, body)) {
            return;
        }
        ChannelOutreachPlanDO plan = planMapper.selectLatestByCustomer(customerId);
        if (plan == null || !ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) {
            return;
        }
        LocalDateTime ts = replyTime == null ? LocalDateTime.now() : replyTime;
        List<ChannelOutreachTaskDO> tasks = taskMapper.selectByPlanId(plan.getId());
        // 取消所有待发送任务
        for (ChannelOutreachTaskDO t : tasks) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())) {
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_CANCELLED)
                        .setFailReason("客户已有效回复，自动取消后续触达"));
            }
        }
        // 归因到最近一次 7 天内成功触达的轮次
        ChannelOutreachTaskDO lastSent = tasks.stream()
                .filter(t -> ChannelOutreachTaskDO.STATUS_SENT.equals(t.getStatus()) && t.getExecutedTime() != null)
                .max(Comparator.comparing(ChannelOutreachTaskDO::getExecutedTime))
                .orElse(null);
        Integer repliedStep = null;
        if (lastSent != null && !lastSent.getExecutedTime().plusDays(OutreachTemplateRenderer.REPLY_ATTRIBUTION_DAYS).isBefore(ts)) {
            repliedStep = lastSent.getStepNo();
            taskMapper.updateById(new ChannelOutreachTaskDO().setId(lastSent.getId())
                    .setRepliedAfter(true).setRepliedTime(ts));
        }
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_REPLIED)
                .setLastInboundTime(ts)
                .setRepliedTime(ts)
                .setRepliedStep(repliedStep)
                .setNextDueTime(null)
                .setStopReason("客户已有效回复"));
    }

    /** 数据权限：当前登录人是否有权访问该客户（管理员/全公司，或客户负责人属于其数据范围；与看板 resolveScope 同口径） */
    private void assertCustomerAccessible(Long userId, Long customerId) {
        if (userId == null || customerId == null) {
            return;
        }
        Scope scope = channelDashboardService.resolveScope(userId, null);
        if (scope.isAll()) {
            return;
        }
        CrmCustomerDO c = crmCustomerMapper.selectById(customerId);
        if (c == null || c.getOwnerUserId() == null || !scope.getUserIds().contains(c.getOwnerUserId())) {
            throw new ServiceException(403, "无权访问该客户的智能触达计划");
        }
    }

    private void assertTaskAccessible(Long userId, ChannelOutreachTaskDO task) {
        if (task != null) {
            assertCustomerAccessible(userId, task.getCustomerId());
        }
    }

    /** 暂停 / 恢复 / 禁止触达 */
    public void pausePlan(Long userId, Long customerId, String reason) {
        assertCustomerAccessible(userId, customerId);
        ChannelOutreachPlanDO plan = planMapper.selectLatestByCustomer(customerId);
        if (plan == null) return;
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_PAUSED)
                .setStopReason(StrUtil.blankToDefault(reason, "业务员手动暂停")));
    }

    public void resumePlan(Long userId, Long customerId) {
        assertCustomerAccessible(userId, customerId);
        ChannelOutreachPlanDO plan = planMapper.selectLatestByCustomer(customerId);
        if (plan == null || ChannelOutreachPlanDO.STATUS_DO_NOT_CONTACT.equals(plan.getStatus())) {
            throw new ServiceException(400, "禁止触达的客户无法自动重启，请先解除禁联标记");
        }
        LocalDateTime now = LocalDateTime.now();
        List<ChannelOutreachTaskDO> tasks = taskMapper.selectByPlanId(plan.getId());
        LocalDateTime nextDue = null;
        int nextStep = plan.getCurrentStep() == null ? 1 : plan.getCurrentStep();
        for (ChannelOutreachTaskDO t : tasks) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus())) {
                // 恢复时跳过已过期任务，不集中补发
                if (t.getDueTime() != null && t.getDueTime().plusHours(OutreachTemplateRenderer.OVERDUE_GRACE_HOURS).isBefore(now)) {
                    taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                            .setStatus(ChannelOutreachTaskDO.STATUS_SKIPPED)
                            .setFailReason("暂停期间已过触发时间，自动跳过不集中补发"));
                } else if (nextDue == null) {
                    nextDue = t.getDueTime();
                    nextStep = t.getStepNo();
                }
            }
        }
        if (nextDue == null) {
            planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                    .setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT)
                    .setDormant(true).setNextDueTime(null));
        } else {
            planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                    .setStatus(ChannelOutreachPlanDO.STATUS_ACTIVE)
                    .setCurrentStep(nextStep).setNextDueTime(nextDue).setStopReason(""));
        }
    }

    public void markDoNotContact(Long userId, Long customerId, String reason) {
        assertCustomerAccessible(userId, customerId);
        ChannelOutreachPlanDO plan = planMapper.selectLatestByCustomer(customerId);
        if (plan == null) return;
        for (ChannelOutreachTaskDO t : taskMapper.selectByPlanId(plan.getId())) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())) {
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_CANCELLED)
                        .setFailReason("客户明确拒绝联系"));
            }
        }
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_DO_NOT_CONTACT)
                .setNextDueTime(null)
                .setStopReason(StrUtil.blankToDefault(reason, "客户明确拒绝，已加入禁止触达名单")));
    }

    /**
     * 供 ChannelAiInboundListener 调用：解析渠道入站消息对应的客户，执行有效回复即停。
     */
    public void onChannelInbound(String channel, Long refId, Long messageId) {
        if ("mail".equals(channel)) {
            ChannelMailMessageDO msg = messageId != null ? mailMessageMapper.selectById(messageId)
                    : (refId != null ? mailMessageMapper.selectById(refId) : null);
            if (msg == null || msg.getCustomerId() == null) return;
            String body = StrUtil.blankToDefault(msg.getTextBody(), StrUtil.blankToDefault(msg.getSnippet(), ""));
            onCustomerInboundReply(msg.getCustomerId(), msg.getSubject(), body, msg.getSentTime());
        } else {
            ChannelWaConversationDO conv = refId != null ? waConversationMapper.selectById(refId) : null;
            if (conv == null || conv.getCustomerId() == null) return;
            ChannelWaMessageDO msg = messageId != null ? waMessageMapper.selectById(messageId) : null;
            String body = msg != null ? StrUtil.blankToDefault(msg.getTextBody(), "[media]") : "";
            LocalDateTime replyTime = msg != null && msg.getMessageTime() != null ? msg.getMessageTime() : LocalDateTime.now();
            onCustomerInboundReply(conv.getCustomerId(), null, body, replyTime);
        }
    }

    /** 发送成功事件监听（ChannelWhatsAppService / ChannelMailService 在消息落库后同步发布） */
    @EventListener
    public void onOutboundSentEvent(cn.iocoder.yudao.module.channel.service.event.ChannelOutboundSentEvent e) {
        try {
            onChannelOutboundSent(e.customerId(), e.channel(), e.conversationId(), e.sentAt());
        } catch (Exception ex) {
            log.warn("[onOutboundSentEvent][初始化智能触达计划失败] customerId={} err={}", e.customerId(), ex.getMessage(), ex);
        }
    }

    /**
     * 供 WhatsApp / 邮件发送成功时调用：若客户处于新询盘且尚未建立触达计划，自动以首次有效回复为起点建 7 轮计划。
     */
    public void onChannelOutboundSent(Long customerId, String channel, Long conversationId, LocalDateTime sentTime) {
        if (customerId == null) return;
        ChannelOutreachPlanDO latest = planMapper.selectLatestByCustomer(customerId);
        if (latest != null) {
            boolean restricted = channelWindowEnd(conversationId) != null;
            // 受限渠道（24h 窗口）：每轮「我方回复→客户没回」都可在窗口内提醒一次；已结束的计划允许重新建，
            // 进行中/暂停/禁联的仍跳过。不受限渠道保持「一个客户一份 7 轮计划」的规则。
            boolean blocking = !restricted
                    || ChannelOutreachPlanDO.STATUS_ACTIVE.equals(latest.getStatus())
                    || ChannelOutreachPlanDO.STATUS_PAUSED.equals(latest.getStatus())
                    || ChannelOutreachPlanDO.STATUS_DO_NOT_CONTACT.equals(latest.getStatus());
            if (blocking) {
                return;
            }
        }
        CrmCustomerDO c = crmCustomerMapper.selectById(customerId);
        if (c == null || Boolean.TRUE.equals(c.getDealStatus())) {
            return;
        }
        if (c.getStage() != null && c.getStage() != 1 && c.getStage() != 7) {
            return;
        }
        LocalDateTime anchor = sentTime != null ? sentTime : LocalDateTime.now();
        ChannelOutreachPlanDO created = createPlanForCustomer(c, anchor, channel, conversationId, anchor, false);
        if (created != null) {
            log.info("[onChannelOutboundSent][自动建触达计划 planId={} customerId={} channel={}]", created.getId(), customerId, channel);
        }
    }

    /**
     * 供 ChannelAiInboundListener 调用：客户明确退订/拒收时标记禁止触达。
     */
    public void onChannelUnsubscribed(String channel, Long refId, Long messageId) {
        Long customerId = null;
        if ("mail".equals(channel)) {
            ChannelMailMessageDO msg = messageId != null ? mailMessageMapper.selectById(messageId)
                    : (refId != null ? mailMessageMapper.selectById(refId) : null);
            if (msg != null) customerId = msg.getCustomerId();
        } else {
            ChannelWaConversationDO conv = refId != null ? waConversationMapper.selectById(refId) : null;
            if (conv != null) customerId = conv.getCustomerId();
        }
        if (customerId != null) {
            markDoNotContact(null, customerId, "客户在" + channel + "渠道退订或拒绝联系");
        }
    }

    private boolean isStageProgressed(CrmCustomerDO c) {
        if (c == null) return false;
        return Boolean.TRUE.equals(c.getDealStatus())
                || (c.getStage() != null && c.getStage() >= 2 && c.getStage() <= 6);
    }

    private void stopPlanForStageChange(ChannelOutreachPlanDO plan, List<ChannelOutreachTaskDO> tasks) {
        if (plan == null || !ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) return;
        List<ChannelOutreachTaskDO> list = tasks != null ? tasks : taskMapper.selectByPlanId(plan.getId());
        for (ChannelOutreachTaskDO t : list) {
            if (ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus())) {
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(t.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_CANCELLED)
                        .setFailReason("客户阶段已推进，自动停止旧的未回复触达计划"));
                t.setStatus(ChannelOutreachTaskDO.STATUS_CANCELLED);
            }
        }
        planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                .setStatus(ChannelOutreachPlanDO.STATUS_STOPPED_STAGE)
                .setNextDueTime(null)
                .setStopReason("客户已进入报价或后续销售阶段，自动停止未回复触达"));
        plan.setStatus(ChannelOutreachPlanDO.STATUS_STOPPED_STAGE)
                .setNextDueTime(null)
                .setStopReason("客户已进入报价或后续销售阶段，自动停止未回复触达");
    }

    // ==================== 3. 三处统一进度查询（管理客户 / 会话右侧 / 全景档案） ====================

    public Map<Long, Map<String, Object>> batchProgressByCustomers(Long loginUserId, Collection<Long> customerIds) {
        if (CollUtil.isEmpty(customerIds)) {
            return Map.of();
        }
        List<Long> ids = customerIds.stream().filter(Objects::nonNull).distinct().limit(200).toList();
        // 数据权限：非全公司范围时，只返回负责人属于本人/下属/本部门的客户
        if (loginUserId != null) {
            Scope scope = channelDashboardService.resolveScope(loginUserId, null);
            if (!scope.isAll()) {
                Set<Long> visibleOwners = new HashSet<>(scope.getUserIds());
                ids = crmCustomerMapper.selectByIds(ids).stream()
                        .filter(c -> c.getOwnerUserId() != null && visibleOwners.contains(c.getOwnerUserId()))
                        .map(CrmCustomerDO::getId).toList();
                if (ids.isEmpty()) {
                    return Map.of();
                }
            }
        }
        List<ChannelOutreachPlanDO> plans = planMapper.selectListByCustomers(ids);
        Map<Long, ChannelOutreachPlanDO> latestPlan = new LinkedHashMap<>();
        for (ChannelOutreachPlanDO p : plans) {
            latestPlan.putIfAbsent(p.getCustomerId(), p);
        }
        if (latestPlan.isEmpty()) {
            return Map.of();
        }
        List<Long> planIds = latestPlan.values().stream().map(ChannelOutreachPlanDO::getId).toList();
        Map<Long, List<ChannelOutreachTaskDO>> tasksByPlan = taskMapper.selectByPlanIds(planIds)
                .stream().collect(Collectors.groupingBy(ChannelOutreachTaskDO::getPlanId));
        Map<Long, CrmCustomerDO> customerMap = crmCustomerMapper.selectByIds(ids)
                .stream().collect(Collectors.toMap(CrmCustomerDO::getId, c -> c, (a, b) -> a));

        LocalDateTime now = LocalDateTime.now();
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map.Entry<Long, ChannelOutreachPlanDO> e : latestPlan.entrySet()) {
            Long cid = e.getKey();
            ChannelOutreachPlanDO p = e.getValue();
            CrmCustomerDO c = customerMap.get(cid);
            List<ChannelOutreachTaskDO> tasks = tasksByPlan.getOrDefault(p.getId(), List.of());
            if (ChannelOutreachPlanDO.STATUS_ACTIVE.equals(p.getStatus()) && isStageProgressed(c)) {
                stopPlanForStageChange(p, tasks);
            }
            OutreachTemplateRenderer.ProgressView pv = OutreachTemplateRenderer.buildProgress(p, tasks, now);
            OutreachTemplateRenderer.ReminderView rv = OutreachTemplateRenderer.resolveEffectiveReminder(
                    c == null ? null : c.getContactNextTime(),
                    ChannelOutreachPlanDO.STATUS_ACTIVE.equals(p.getStatus()) ? p.getNextDueTime() : null,
                    now);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("progress", pv);
            item.put("reminder", rv);
            result.put(cid, item);
        }
        return result;
    }

    public Map<String, Object> getCustomerOutreachDetail(Long loginUserId, Long customerId) {
        assertCustomerAccessible(loginUserId, customerId);
        CrmCustomerDO c = crmCustomerMapper.selectById(customerId);
        if (c == null) {
            throw new ServiceException(404, "客户不存在");
        }
        ChannelOutreachPlanDO plan = planMapper.selectLatestByCustomer(customerId);
        // 若老客户尚未建计划，尝试即时检测其历史首次回复并自动补建（不集中补发过期节点）
        if (plan == null && (c.getStage() == null || c.getStage() == 1 || c.getStage() == 7)
                && !Boolean.TRUE.equals(c.getDealStatus())) {
            FirstReplyAnchor anchor = findFirstOutboundAnchor(customerId);
            if (anchor != null && !anchor.hasLaterCustomerReply()) {
                plan = createPlanForCustomer(c, anchor.firstReplyTime(), anchor.channel(), anchor.conversationId(),
                        LocalDateTime.now(), true);
            }
        }
        LocalDateTime now = LocalDateTime.now();
        List<ChannelOutreachTaskDO> tasks = plan == null ? List.of() : taskMapper.selectByPlanId(plan.getId());
        if (plan != null && ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus()) && isStageProgressed(c)) {
            stopPlanForStageChange(plan, tasks);
        }
        OutreachTemplateRenderer.ProgressView pv = OutreachTemplateRenderer.buildProgress(plan, tasks, now);
        OutreachTemplateRenderer.ReminderView rv = OutreachTemplateRenderer.resolveEffectiveReminder(
                c.getContactNextTime(),
                plan != null && ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus()) ? plan.getNextDueTime() : null,
                now);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("plan", plan);
        resp.put("progress", pv);
        resp.put("reminder", rv);
        resp.put("tasks", tasks);
        return resp;
    }

    // ==================== 3.5 兜底补建 / 到期通知 / 单客户补建（2026-12-25 联动增强） ====================

    /** 手动为单个客户补建 7 轮触达计划（客户抽屉「暂无计划」时的按钮） */
    public Map<String, Object> ensurePlanForCustomer(Long loginUserId, Long customerId) {
        assertCustomerAccessible(loginUserId, customerId);
        CrmCustomerDO c = crmCustomerMapper.selectById(customerId);
        if (c == null) {
            throw new ServiceException(404, "客户不存在");
        }
        if (planMapper.selectLatestByCustomer(customerId) != null) {
            return Map.<String, Object>of("created", false, "reason", "该客户已有触达计划");
        }
        if (Boolean.TRUE.equals(c.getDealStatus()) || (c.getStage() != null && c.getStage() != 1 && c.getStage() != 7)) {
            throw new ServiceException(400, "仅「新询盘 / 明确需求」且未成交的客户可建立 7 轮触达计划");
        }
        FirstReplyAnchor anchor = findFirstOutboundAnchor(customerId);
        if (anchor == null) {
            throw new ServiceException(400, "该客户还没有我方发出的首条消息，无法确定计时起点；先在会话里回复对方一条即可自动建立");
        }
        if (anchor.hasLaterCustomerReply()) {
            throw new ServiceException(400, "客户已回复过，无需未回复触达计划");
        }
        LocalDateTime now = LocalDateTime.now();
        ChannelOutreachPlanDO plan = createPlanForCustomer(c, anchor.firstReplyTime(), anchor.channel(),
                anchor.conversationId(), now, true);
        if (plan == null) {
            if (channelWindowEnd(anchor.conversationId()) != null) {
                throw new ServiceException(400, "该渠道有 24 小时会话窗口：当前窗口已关闭或剩余时间不足，无法安排窗口内提醒（等客户来信后再试）");
            }
            throw new ServiceException(400, "触达节点未配置或已全部停用，请先在「话术库 → 智能触达话术（7 轮）」里开启节点");
        }
        return Map.<String, Object>of("created", true, "planId", plan.getId());
    }

    /** 定时兜底：给所有租户「首轮已回复、客户之后一直没回、还没有计划」的新询盘/明确需求客户补建 7 轮计划（过期节点跳过） */
    public int ensurePlansForAllTenants() {
        List<TenantDO> tenants = TenantUtils.executeIgnore(() -> tenantService.getTenantListByStatus(
                cn.iocoder.yudao.framework.common.enums.CommonStatusEnum.ENABLE.getStatus()));
        if (CollUtil.isEmpty(tenants)) {
            return 0;
        }
        int created = 0;
        for (TenantDO tenant : tenants) {
            Long tenantId = tenant.getId();
            if (tenantId == null || !channelTenantGuard.isActive(tenantId)) {
                continue;
            }
            try {
                Integer n = TenantUtils.execute(tenantId, () -> {
                    List<CrmCustomerDO> customers = crmCustomerMapper.selectList(
                            new LambdaQueryWrapperX<CrmCustomerDO>()
                                    .in(CrmCustomerDO::getStage, List.of(1, 7))
                                    .ne(CrmCustomerDO::getDealStatus, true)
                                    .orderByDesc(CrmCustomerDO::getId)
                                    .last("LIMIT 200"));
                    return ensurePlansForCustomers(customers);
                });
                created += n == null ? 0 : n;
            } catch (Exception ex) {
                log.warn("[ensurePlansForAllTenants][租户 {} 补建触达计划失败] {}", tenantId, ex.getMessage());
            }
        }
        return created;
    }

    private int ensurePlansForCustomers(List<CrmCustomerDO> customers) {
        int created = 0;
        LocalDateTime now = LocalDateTime.now();
        for (CrmCustomerDO c : customers) {
            if (planMapper.selectLatestByCustomer(c.getId()) != null) {
                continue;
            }
            FirstReplyAnchor anchor = findFirstOutboundAnchor(c.getId());
            if (anchor == null || anchor.hasLaterCustomerReply()) {
                continue;
            }
            if (createPlanForCustomer(c, anchor.firstReplyTime(), anchor.channel(), anchor.conversationId(), now, true) != null) {
                created++;
            }
        }
        return created;
    }

    /** 定时：给有到期/逾期触达待办的负责人发站内通知（每天每人最多一条，避免刷屏） */
    public void notifyDueTasks() {
        LocalDateTime now = LocalDateTime.now();
        List<ChannelOutreachTaskDO> due = TenantUtils.executeIgnore(() -> taskMapper.selectDueTasks(now, null));
        if (CollUtil.isEmpty(due)) {
            return;
        }
        Map<Long, List<ChannelOutreachTaskDO>> byTenant = due.stream()
                .filter(t -> t.getTenantId() != null)
                .collect(Collectors.groupingBy(ChannelOutreachTaskDO::getTenantId));
        for (Map.Entry<Long, List<ChannelOutreachTaskDO>> e : byTenant.entrySet()) {
            if (!channelTenantGuard.isActive(e.getKey())) {
                continue;
            }
            try {
                TenantUtils.execute(e.getKey(), () -> {
                    notifyDueForTenant(e.getKey(), e.getValue(), now);
                    return null;
                });
            } catch (Exception ex) {
                log.warn("[notifyDueTasks][租户 {} 触达到期通知失败] {}", e.getKey(), ex.getMessage());
            }
        }
    }

    private void notifyDueForTenant(Long tenantId, List<ChannelOutreachTaskDO> tasks, LocalDateTime now) {
        Set<Long> planIds = tasks.stream().map(ChannelOutreachTaskDO::getPlanId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (planIds.isEmpty()) {
            return;
        }
        Map<Long, ChannelOutreachPlanDO> planMap = planMapper.selectByIds(planIds).stream()
                .collect(Collectors.toMap(ChannelOutreachPlanDO::getId, p -> p, (a, b) -> a));
        Set<Long> customerIds = tasks.stream().map(ChannelOutreachTaskDO::getCustomerId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, CrmCustomerDO> customerMap = customerIds.isEmpty() ? Map.of()
                : crmCustomerMapper.selectByIds(customerIds).stream()
                .collect(Collectors.toMap(CrmCustomerDO::getId, c -> c, (a, b) -> a));
        Map<Long, int[]> counts = new LinkedHashMap<>();
        for (ChannelOutreachTaskDO t : tasks) {
            ChannelOutreachPlanDO plan = planMap.get(t.getPlanId());
            if (plan == null || !ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) {
                continue;
            }
            // 窗口已关闭的受限渠道提醒：先收尾，不计入到期通知
            if (expireClosedWindowPlan(plan, now)) {
                continue;
            }
            CrmCustomerDO c = customerMap.get(t.getCustomerId());
            if (c == null || isStageProgressed(c)) {
                continue;
            }
            if (c.getContactNextTime() != null && c.getContactNextTime().isAfter(now)) {
                continue; // 手动约定日期前暂缓，不打扰
            }
            Long owner = t.getOwnerUserId() != null ? t.getOwnerUserId() : c.getOwnerUserId();
            if (owner == null) {
                continue;
            }
            int[] cnt = counts.computeIfAbsent(owner, k -> new int[2]);
            cnt[0]++;
            if (t.getDueTime() != null && t.getDueTime().plusHours(OutreachTemplateRenderer.OVERDUE_GRACE_HOURS).isBefore(now)) {
                cnt[1]++;
            }
        }
        if (counts.isEmpty()) {
            return;
        }
        String day = LocalDate.now().toString();
        counts.forEach((owner, cnt) -> {
            String key = tenantId + ":" + owner;
            if (day.equals(outreachNotifiedDay.get(key))) {
                return;
            }
            outreachNotifiedDay.put(key, day);
            if (outreachNotifiedDay.size() > 5000) {
                outreachNotifiedDay.entrySet().removeIf(en -> !day.equals(en.getValue()));
            }
            channelNotifyService.onOutreachDue(owner, cnt[0], cnt[1], "/v3/dashboard");
        });
    }

    /** 触达发送成功后写入一条客户跟进记录（客户详情「跟进与聊天」里可见） */
    private void recordOutreachFollowUp(Long customerId, Integer stepNo, String channel, String content) {
        try {
            Integer type = "mail".equalsIgnoreCase(channel) ? 6 : ("whatsapp".equalsIgnoreCase(channel) ? 5 : null);
            String label = "mail".equalsIgnoreCase(channel) ? "邮件" : channel;
            crmFollowUpRecordMapper.insert(new CrmFollowUpRecordDO()
                    .setBizType(CrmBizTypeEnum.CRM_CUSTOMER.getType())
                    .setBizId(customerId)
                    .setType(type)
                    .setContent(StrUtil.maxLength("【智能触达 · 第 " + (stepNo == null ? 1 : stepNo) + " 轮 · " + label + "】" + content, 1200))
                    .setPicUrls(new ArrayList<>()).setFileUrls(new ArrayList<>())
                    .setBusinessIds(new ArrayList<>()).setContactIds(new ArrayList<>()));
        } catch (Exception ex) {
            log.warn("[recordOutreachFollowUp][写跟进记录失败 customerId={} err={}]", customerId, ex.getMessage());
        }
    }

    // ==================== 4. AI 个性化起草与安全发送（含幂等防重发） ====================

    public Map<String, Object> generateTaskDraft(Long userId, Long taskId) {
        ChannelOutreachTaskDO task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new ServiceException(404, "触达任务不存在");
        }
        assertTaskAccessible(userId, task);
        if (ChannelOutreachTaskDO.STATUS_SENT.equals(task.getStatus())
                || ChannelOutreachTaskDO.STATUS_CANCELLED.equals(task.getStatus())
                || ChannelOutreachTaskDO.STATUS_SKIPPED.equals(task.getStatus())) {
            throw new ServiceException(400, "该轮触达已完成、跳过或已取消，无需起草");
        }
        CrmCustomerDO c = crmCustomerMapper.selectById(task.getCustomerId());
        if (c == null) {
            throw new ServiceException(404, "客户不存在");
        }
        ChannelOutreachNodeDO node = task.getNodeId() == null ? null : nodeMapper.selectById(task.getNodeId());
        String baseTpl = node != null && StrUtil.isNotBlank(node.getTemplateContent())
                ? node.getTemplateContent()
                : "Hi {customerName}, following up on your inquiry about {product}.";

        Map<String, String> vars = new HashMap<>();
        String cName = StrUtil.blankToDefault(c.getName(), "there");
        String compName = StrUtil.nullToEmpty(c.getCompanyName());
        String prod = StrUtil.blankToDefault(c.getDemandProduct(), "our products");
        String country = StrUtil.nullToEmpty(c.getCountryCode());
        vars.put("customerName", cName);
        vars.put("customer_name", cName);
        vars.put("name", cName);
        vars.put("companyName", compName);
        vars.put("company_name", compName);
        vars.put("product", prod);
        vars.put("product_name", prod);
        vars.put("country", country);
        String rendered = OutreachTemplateRenderer.render(baseTpl, vars);

        // 若已配置大模型，结合客户历史对话做个性化润色（不编造价格/交期/认证，不重复问已知采购量）
        String draft = rendered;
        ChannelAiConfigDO cfg = channelAiService.getConfig();
        if (cfg != null && !StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())) {
            try {
                String sys = "你是专业外贸业务员。根据参考模板与客户背景，起草一条自然、简短、可直接发送的跟进消息。\n"
                        + "硬性规则：\n"
                        + "1. 严禁虚构价格、起订量、库存、优惠、资质证书、交期或付款条件；\n"
                        + "2. 如果客户已明确给过采购数量，不要重复询问数量，改问定制要求或交期；\n"
                        + "3. 严禁输出任何未替换的变量占位符（如 {product}）；\n"
                        + "4. 使用与客户沟通一致的语言（默认英文），只输出可直接发送的正文。";
                String userMsg = "跟进轮次：第 " + task.getStepNo() + " 轮（目的：" + StrUtil.nullToEmpty(task.getPurpose()) + "）\n"
                        + "参考模板：" + rendered + "\n"
                        + "客户：" + StrUtil.nullToEmpty(c.getName()) + " / " + StrUtil.nullToEmpty(c.getCompanyName())
                        + " / 国家：" + StrUtil.nullToEmpty(c.getCountryCode())
                        + " / 需求产品：" + StrUtil.nullToEmpty(c.getDemandProduct())
                        + " / 备注：" + StrUtil.maxLength(StrUtil.nullToEmpty(c.getRemark()), 300);
                LlmClient.Result res = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                        List.of(LlmClient.Message.system(sys), LlmClient.Message.user(userMsg)), 0.35);
                if (StrUtil.isNotBlank(res.content()) && !OutreachTemplateRenderer.hasUnresolvedPlaceholder(res.content())) {
                    draft = res.content().trim();
                }
            } catch (Exception e) {
                log.warn("[generateTaskDraft][AI 润色失败，降级使用模板渲染] taskId={} err={}", taskId, e.getMessage());
            }
        }
        taskMapper.updateById(new ChannelOutreachTaskDO().setId(task.getId())
                .setDraftContent(draft).setStatus(ChannelOutreachTaskDO.STATUS_DRAFT_READY));
        return Map.of("taskId", task.getId(), "draft", draft, "attachments", StrUtil.nullToEmpty(task.getAttachments()));
    }

    public List<Map<String, Object>> batchGenerateDrafts(Long userId, List<Long> taskIds) {
        if (CollUtil.isEmpty(taskIds)) return List.of();
        List<Map<String, Object>> res = new ArrayList<>();
        for (Long tid : taskIds.stream().distinct().limit(30).toList()) {
            try {
                res.add(generateTaskDraft(userId, tid));
            } catch (Exception e) {
                res.add(Map.of("taskId", tid, "error", e.getMessage()));
            }
        }
        return res;
    }

    /** 发送前完整校验 + Redis 幂等锁执行单轮发送（不在事务内持锁调外部渠道接口，失败状态可落库） */
    public Map<String, Object> executeTaskSend(Long userId, Long taskId, String content, String channelOverride, String sendMode) {
        if (StrUtil.isBlank(content)) {
            throw new ServiceException(400, "发送内容不能为空");
        }
        if (OutreachTemplateRenderer.hasUnresolvedPlaceholder(content)) {
            throw new ServiceException(400, "发送内容中存在未替换的变量占位符，请先补全后再发");
        }
        String lockKey = "cgch:outreach:send:" + taskId;
        if (stringRedisTemplate != null) {
            Boolean ok = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, "1", Duration.ofMinutes(2));
            if (!Boolean.TRUE.equals(ok)) {
                throw new ServiceException(400, "该轮触达正在发送中，请勿重复点击");
            }
        }
        try {
            ChannelOutreachTaskDO task = taskMapper.selectById(taskId);
            if (task == null) {
                throw new ServiceException(404, "触达任务不存在");
            }
            assertTaskAccessible(userId, task);
            if (ChannelOutreachTaskDO.STATUS_SENT.equals(task.getStatus())) {
                throw new ServiceException(400, "该轮任务已发送成功，不可重复发送");
            }
            ChannelOutreachPlanDO plan = planMapper.selectById(task.getPlanId());
            if (plan == null || !ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) {
                throw new ServiceException(400, "当前触达计划已停止或暂停，无法发送");
            }
            CrmCustomerDO c = crmCustomerMapper.selectById(task.getCustomerId());
            if (c == null) {
                throw new ServiceException(404, "客户不存在");
            }
            // 发前二次核对：客户阶段已推进到报价/成交则停止旧计划并取消剩余待办
            if (isStageProgressed(c)) {
                stopPlanForStageChange(plan, null);
                throw new ServiceException(400, "客户已进入报价或后续阶段，已自动终止旧的未回复触达计划");
            }
            // 手动约定日期前暂缓自动触达
            if ("auto".equals(sendMode) && c.getContactNextTime() != null && c.getContactNextTime().isAfter(LocalDateTime.now())) {
                throw new ServiceException(400, "客户存在未到期的手动跟进提醒，已暂缓自动触达");
            }

            String targetChannel = StrUtil.blankToDefault(channelOverride, StrUtil.blankToDefault(task.getChannel(), "whatsapp"));
            try {
                if ("mail".equalsIgnoreCase(targetChannel)) {
                    if (StrUtil.isBlank(c.getEmail())) {
                        throw new ServiceException(400, "该客户未填写邮箱，请切换其他渠道发送");
                    }
                    ChannelMailAccountDO acc = channelMailAccountMapper.selectOne(new LambdaQueryWrapperX<ChannelMailAccountDO>()
                            .eq(ChannelMailAccountDO::getUserId, userId).last("LIMIT 1"));
                    if (acc == null) {
                        acc = channelMailAccountMapper.selectOne(new LambdaQueryWrapperX<ChannelMailAccountDO>().last("LIMIT 1"));
                    }
                    if (acc == null) {
                        throw new ServiceException(400, "尚未配置企业发件邮箱，请先在渠道接入邮箱");
                    }
                    ChannelMailSendReqVO req = new ChannelMailSendReqVO()
                            .setAccountId(acc.getId())
                            .setTo(List.of(c.getEmail().trim()))
                            .setSubject("Following up on your inquiry" + (StrUtil.isNotBlank(c.getDemandProduct()) ? " - " + c.getDemandProduct() : ""))
                            .setText(channelSendPolicyService.withFooter(content.trim()));
                    channelMailService.send(userId, req, "auto".equals(sendMode));
                } else {
                    Long convId = task.getConversationId();
                    if (convId == null) {
                        ChannelWaConversationDO conv = waConversationMapper.selectOne(
                                new LambdaQueryWrapperX<ChannelWaConversationDO>()
                                        .eq(ChannelWaConversationDO::getCustomerId, c.getId())
                                        .orderByDesc(ChannelWaConversationDO::getLastMessageTime).last("LIMIT 1"));
                        convId = conv == null ? null : conv.getId();
                    }
                    if (convId == null) {
                        throw new ServiceException(400, "未找到关联的即时消息会话，请改用邮件渠道或前往会话发起联系");
                    }
                    ChannelWaSendReqVO req = new ChannelWaSendReqVO()
                            .setConversationId(convId)
                            .setText(content.trim());
                    channelWhatsAppService.send(userId, req, "auto".equals(sendMode));
                }
            } catch (Exception ex) {
                String errMsg = StrUtil.blankToDefault(ex.getMessage(), "发送失败");
                boolean isWindowClosed = errMsg.contains("24") || errMsg.contains("窗口")
                        || errMsg.contains("模板") || errMsg.contains("131047");
                if (isWindowClosed) {
                    boolean metaIm = "messenger".equalsIgnoreCase(targetChannel) || "instagram".equalsIgnoreCase(targetChannel);
                    String tip = metaIm
                            ? "已超过 24 小时会话窗口（Meta 限制）：Messenger / Instagram 需客户先发来消息后才能回复，请改用邮件发送或等客户来信"
                            : "已超过 WhatsApp 24 小时会话窗口，请进入会话选择已审核模板或改用邮件发送";
                    taskMapper.updateById(new ChannelOutreachTaskDO().setId(task.getId())
                            .setStatus(ChannelOutreachTaskDO.STATUS_DRAFT_READY)
                            .setDraftContent(content.trim())
                            .setFailReason(tip));
                    return Map.of("taskId", task.getId(), "needTemplate", !("messenger".equalsIgnoreCase(targetChannel) || "instagram".equalsIgnoreCase(targetChannel)), "reason", tip);
                }
                taskMapper.updateById(new ChannelOutreachTaskDO().setId(task.getId())
                        .setStatus(ChannelOutreachTaskDO.STATUS_FAILED)
                        .setFailReason(StrUtil.maxLength(errMsg, 450)));
                throw new ServiceException(400, "发送未成功（不计入完成）：" + errMsg);
            }

            LocalDateTime now = LocalDateTime.now();
            taskMapper.updateById(new ChannelOutreachTaskDO().setId(task.getId())
                    .setStatus(ChannelOutreachTaskDO.STATUS_SENT)
                    .setSentContent(content.trim())
                    .setChannel(targetChannel)
                    .setExecutedBy(userId)
                    .setExecutedTime(now)
                    .setSendMode(StrUtil.blankToDefault(sendMode, ChannelOutreachNodeDO.EXEC_AI_ASSIST))
                    .setFailReason(""));

            // 推进计划进度与下次系统到期时间
            List<ChannelOutreachTaskDO> allTasks = taskMapper.selectByPlanId(plan.getId());
            int completed = (int) allTasks.stream().filter(t -> ChannelOutreachTaskDO.STATUS_SENT.equals(t.getStatus())).count();
            ChannelOutreachTaskDO nextTask = allTasks.stream()
                    .filter(t -> ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                            || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus()))
                    .findFirst().orElse(null);
            ChannelOutreachPlanDO updPlan = new ChannelOutreachPlanDO().setId(plan.getId())
                    .setCompletedSteps(completed)
                    .setLastTouchTime(now);
            if (nextTask == null) {
                updPlan.setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT)
                        .setDormant(true)
                        .setNextDueTime(null)
                        .setStopReason("7 轮触达已全部执行完毕，标记沉睡可转入客户唤醒");
            } else {
                updPlan.setCurrentStep(nextTask.getStepNo()).setNextDueTime(nextTask.getDueTime());
            }
            planMapper.updateById(updPlan);
            recordOutreachFollowUp(c.getId(), task.getStepNo(), targetChannel, content.trim());
            return Map.of("taskId", task.getId(), "completedSteps", completed, "nextDueTime",
                    nextTask == null || nextTask.getDueTime() == null ? "" : nextTask.getDueTime().toString());
        } finally {
            if (stringRedisTemplate != null) {
                try {
                    stringRedisTemplate.delete(lockKey);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void skipTask(Long userId, Long taskId, String reason) {
        ChannelOutreachTaskDO task = taskMapper.selectById(taskId);
        assertTaskAccessible(userId, task);
        if (task == null || ChannelOutreachTaskDO.STATUS_SENT.equals(task.getStatus())
                || ChannelOutreachTaskDO.STATUS_CANCELLED.equals(task.getStatus())) {
            return;
        }
        taskMapper.updateById(new ChannelOutreachTaskDO().setId(taskId)
                .setStatus(ChannelOutreachTaskDO.STATUS_SKIPPED)
                .setFailReason(StrUtil.blankToDefault(reason, "业务员手动跳过")));
        // 同步计划下一个待办节点
        ChannelOutreachPlanDO plan = planMapper.selectById(task.getPlanId());
        if (plan != null && ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) {
            ChannelOutreachTaskDO next = taskMapper.selectByPlanId(plan.getId()).stream()
                    .filter(t -> ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                            || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                            || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus()))
                    .findFirst().orElse(null);
            if (next == null) {
                planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                        .setStatus(ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT).setDormant(true).setNextDueTime(null));
            } else {
                planMapper.updateById(new ChannelOutreachPlanDO().setId(plan.getId())
                        .setCurrentStep(next.getStepNo()).setNextDueTime(next.getDueTime()));
            }
        }
    }

    public void deferTask(Long userId, Long taskId, int deferDays) {
        ChannelOutreachTaskDO task = taskMapper.selectById(taskId);
        assertTaskAccessible(userId, task);
        if (task == null || ChannelOutreachTaskDO.STATUS_SENT.equals(task.getStatus())
                || ChannelOutreachTaskDO.STATUS_CANCELLED.equals(task.getStatus())
                || ChannelOutreachTaskDO.STATUS_SKIPPED.equals(task.getStatus())) {
            return;
        }
        LocalDateTime nextTime = LocalDateTime.now().plusDays(Math.max(1, Math.min(deferDays, 30)));
        taskMapper.updateById(new ChannelOutreachTaskDO().setId(taskId).setDueTime(nextTime));
        planMapper.updateById(new ChannelOutreachPlanDO().setId(task.getPlanId()).setNextDueTime(nextTime));
    }

    // ==================== 5. 今天工作台待办汇总 ====================

    public Map<String, Object> getTodayWorkbench(Long loginUserId) {
        Scope scope = channelDashboardService.resolveScope(loginUserId, null);
        Collection<Long> ownerIds = scope.isAll() ? null : (scope.getUserIds().isEmpty() ? List.of(-1L) : scope.getUserIds());
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime endOfToday = now.toLocalDate().plusDays(1).atStartOfDay();

        // 旧数据迁移：部署前按 7 轮逻辑建的受限渠道计划 → 转为窗口内提醒（幂等，无则跳过）
        try {
            migrateLegacyWindowPlansForTenant(now);
        } catch (Exception ex) {
            log.warn("[getTodayWorkbench][迁移旧受限渠道计划失败] {}", ex.getMessage());
        }

        // 1. 手动跟进提醒（绝对优先展示）
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CrmCustomerDO> mq = new LambdaQueryWrapperX<CrmCustomerDO>()
                .isNotNull(CrmCustomerDO::getContactNextTime)
                .le(CrmCustomerDO::getContactNextTime, endOfToday)
                .orderByAsc(CrmCustomerDO::getContactNextTime)
                .last("LIMIT 100");
        if (ownerIds != null) {
            mq.in(CrmCustomerDO::getOwnerUserId, ownerIds);
        }
        List<CrmCustomerDO> manualCustomers = crmCustomerMapper.selectList(mq);
        Set<Long> manualCustomerIds = manualCustomers.stream().map(CrmCustomerDO::getId).collect(Collectors.toSet());
        List<Map<String, Object>> manualItems = manualCustomers.stream().map(c -> {
            boolean overdue = c.getContactNextTime() != null && c.getContactNextTime().isBefore(now);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("customerId", c.getId());
            m.put("customerName", c.getName());
            m.put("companyName", c.getCompanyName());
            m.put("countryCode", c.getCountryCode());
            m.put("demandProduct", c.getDemandProduct());
            m.put("dueTime", c.getContactNextTime());
            m.put("overdue", overdue);
            m.put("source", "manual");
            return m;
        }).toList();

        // 2. 智能触达待办任务（仅限 active 计划；若客户阶段已推进则自动停发；手动约定日期前暂缓系统触达）
        // 列出「到期日当天及已逾期」的任务：当天 0 点起就能看到今天要发的（未到点标 notDueYet，方便趁窗口内提前起草发送）
        List<ChannelOutreachTaskDO> dueTasks = taskMapper.selectDueTasks(endOfToday, ownerIds);
        Set<Long> taskPlanIds = dueTasks.stream().map(ChannelOutreachTaskDO::getPlanId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, ChannelOutreachPlanDO> planMap = taskPlanIds.isEmpty() ? Map.of()
                : planMapper.selectByIds(taskPlanIds).stream()
                .collect(Collectors.toMap(ChannelOutreachPlanDO::getId, p -> p, (a, b) -> a));
        Set<Long> taskCustomerIds = dueTasks.stream().map(ChannelOutreachTaskDO::getCustomerId).collect(Collectors.toSet());
        Map<Long, CrmCustomerDO> custMap = taskCustomerIds.isEmpty() ? Map.of()
                : crmCustomerMapper.selectByIds(taskCustomerIds).stream()
                .collect(Collectors.toMap(CrmCustomerDO::getId, c -> c, (a, b) -> a));

        List<Map<String, Object>> systemItems = new ArrayList<>();
        Map<Integer, Long> stepCounts = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) stepCounts.put(i, 0L);
        long overdueCount = 0;

        for (ChannelOutreachTaskDO t : dueTasks) {
            ChannelOutreachPlanDO plan = planMap.get(t.getPlanId());
            if (plan == null || !ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus())) {
                continue;
            }
            CrmCustomerDO c = custMap.get(t.getCustomerId());
            if (c == null) continue;
            // 受限渠道（24h 窗口）的提醒：窗口已关闭 → 自动收尾，不再当待触达
            if (expireClosedWindowPlan(plan, now)) {
                continue;
            }
            if (isStageProgressed(c)) {
                stopPlanForStageChange(plan, null);
                continue;
            }
            // 手动约定日期前暂缓系统自动触达
            if (c.getContactNextTime() != null && c.getContactNextTime().isAfter(now)) {
                continue;
            }
            boolean overdue = t.getDueTime() != null
                    && t.getDueTime().plusHours(OutreachTemplateRenderer.OVERDUE_GRACE_HOURS).isBefore(now);
            boolean notDueYet = t.getDueTime() != null && t.getDueTime().isAfter(now);
            if (overdue) overdueCount++;
            stepCounts.merge(t.getStepNo() == null ? 1 : t.getStepNo(), 1L, Long::sum);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskId", t.getId());
            item.put("planId", t.getPlanId());
            item.put("customerId", c.getId());
            item.put("customerName", c.getName());
            item.put("companyName", c.getCompanyName());
            item.put("countryCode", c.getCountryCode());
            item.put("demandProduct", c.getDemandProduct());
            item.put("stepNo", t.getStepNo());
            item.put("stepName", t.getStepName());
            item.put("purpose", t.getPurpose());
            item.put("dueTime", t.getDueTime());
            item.put("status", t.getStatus());
            item.put("channel", t.getChannel());
            item.put("conversationId", t.getConversationId());
            item.put("draftContent", t.getDraftContent());
            item.put("failReason", t.getFailReason());
            item.put("overdue", overdue);
            item.put("notDueYet", notDueYet);
            item.put("hasManualReminder", manualCustomerIds.contains(c.getId()));
            systemItems.add(item);
        }

        // 本周已完成与已激活数
        LocalDateTime weekStart = now.minusDays(7);
        List<ChannelOutreachTaskDO> recent = taskMapper.selectByRange(weekStart, endOfToday, ownerIds);
        long doneCount = recent.stream().filter(t -> ChannelOutreachTaskDO.STATUS_SENT.equals(t.getStatus())).count();
        long activatedCount = recent.stream().filter(t -> Boolean.TRUE.equals(t.getRepliedAfter()))
                .map(ChannelOutreachTaskDO::getCustomerId).distinct().count();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("manualReminders", manualItems);
        resp.put("dueTasks", systemItems);
        resp.put("stepCounts", stepCounts);
        resp.put("summary", Map.of(
                "manualCount", manualItems.size(),
                "dueCount", systemItems.size(),
                "overdueCount", overdueCount,
                "doneCount", doneCount,
                "activatedCount", activatedCount
        ));
        return resp;
    }

    // ==================== 6. 经营分析 · 智能触达效果分析 ====================

    public Map<String, Object> getAnalytics(Long loginUserId, int days, Long userId, String channel, Integer stepNo) {
        days = Math.max(1, Math.min(days, 366));
        Scope scope = channelDashboardService.resolveScope(loginUserId, userId);
        Collection<Long> ownerIds = scope.getUserId() != null ? List.of(scope.getUserId())
                : scope.isAll() ? null : (scope.getUserIds().isEmpty() ? List.of(-1L) : scope.getUserIds());

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime start = now.toLocalDate().minusDays(days - 1L).atStartOfDay();
        LocalDateTime end = now.toLocalDate().plusDays(1).atStartOfDay();

        List<ChannelOutreachTaskDO> tasks = taskMapper.selectByRange(start, end, ownerIds).stream()
                .filter(t -> StrUtil.isBlank(channel) || channel.equalsIgnoreCase(t.getChannel()))
                .filter(t -> stepNo == null || stepNo.equals(t.getStepNo()))
                .toList();

        Set<Long> dueCustomerIds = new HashSet<>();
        Set<Long> sentCustomerIds = new HashSet<>();
        Set<Long> activatedCustomerIds = new HashSet<>();
        Set<Long> demandCustomerIds = new HashSet<>();
        Set<Long> quoteCustomerIds = new HashSet<>();
        Set<Long> wonCustomerIds = new HashSet<>();
        BigDecimal dealAmount = BigDecimal.ZERO;
        long expectedTasks = 0;
        long sentTasks = 0;
        long overdueTasks = 0;

        // 批量查涉及客户与 30 天内订单做归因
        Set<Long> allCids = tasks.stream().map(ChannelOutreachTaskDO::getCustomerId).collect(Collectors.toSet());
        Map<Long, CrmCustomerDO> cMap = allCids.isEmpty() ? Map.of()
                : crmCustomerMapper.selectByIds(allCids).stream().collect(Collectors.toMap(CrmCustomerDO::getId, c -> c, (a, b) -> a));
        Map<Long, List<CrmContractDO>> ordersByCustomer = allCids.isEmpty() ? Map.of()
                : crmContractMapper.selectList(new LambdaQueryWrapperX<CrmContractDO>()
                        .in(CrmContractDO::getCustomerId, allCids)
                        .ge(CrmContractDO::getOrderDate, start))
                .stream().collect(Collectors.groupingBy(CrmContractDO::getCustomerId));
        Set<Long> countedOrders = new HashSet<>();

        Map<Integer, Map<String, Object>> stepStats = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("stepNo", i);
            row.put("due", 0L);
            row.put("sent", 0L);
            row.put("overdue", 0L);
            row.put("activated", 0L);
            stepStats.put(i, row);
        }

        for (ChannelOutreachTaskDO t : tasks) {
            boolean isExcluded = ChannelOutreachTaskDO.STATUS_SKIPPED.equals(t.getStatus())
                    || ChannelOutreachTaskDO.STATUS_CANCELLED.equals(t.getStatus());
            int s = t.getStepNo() == null ? 1 : Math.min(7, Math.max(1, t.getStepNo()));
            Map<String, Object> sr = stepStats.get(s);

            if (!isExcluded) {
                dueCustomerIds.add(t.getCustomerId());
                expectedTasks++;
                sr.put("due", (Long) sr.get("due") + 1);
            }
            if (ChannelOutreachTaskDO.STATUS_SENT.equals(t.getStatus())) {
                sentCustomerIds.add(t.getCustomerId());
                sentTasks++;
                sr.put("sent", (Long) sr.get("sent") + 1);
                if (Boolean.TRUE.equals(t.getRepliedAfter())) {
                    activatedCustomerIds.add(t.getCustomerId());
                    sr.put("activated", (Long) sr.get("activated") + 1);
                }
                CrmCustomerDO c = cMap.get(t.getCustomerId());
                if (c != null) {
                    if (StrUtil.isNotBlank(c.getDemandProduct())
                            || DashboardSignalDetector.detectDemandQuantity(c.getRemark()) != null) {
                        demandCustomerIds.add(c.getId());
                    }
                    if (c.getStage() != null && (c.getStage() == 2 || c.getStage() == 3 || c.getStage() == 4 || c.getStage() == 5 || c.getStage() == 6)) {
                        quoteCustomerIds.add(c.getId());
                    }
                    if (Boolean.TRUE.equals(c.getDealStatus()) || (c.getStage() != null && (c.getStage() == 5 || c.getStage() == 6))) {
                        wonCustomerIds.add(c.getId());
                    }
                    // 30 天成交金额归因（每笔订单只计一次）
                    for (CrmContractDO ord : ordersByCustomer.getOrDefault(c.getId(), List.of())) {
                        if (t.getExecutedTime() != null && ord.getOrderDate() != null
                                && !ord.getOrderDate().isBefore(t.getExecutedTime())
                                && !ord.getOrderDate().isAfter(t.getExecutedTime().plusDays(OutreachTemplateRenderer.DEAL_ATTRIBUTION_DAYS))
                                && countedOrders.add(ord.getId())) {
                            wonCustomerIds.add(c.getId());
                            if (ord.getTotalPrice() != null) {
                                dealAmount = dealAmount.add(ord.getTotalPrice());
                            }
                        }
                    }
                }
            } else if (!isExcluded && t.getDueTime() != null
                    && t.getDueTime().plusHours(OutreachTemplateRenderer.OVERDUE_GRACE_HOURS).isBefore(now)) {
                overdueTasks++;
                sr.put("overdue", (Long) sr.get("overdue") + 1);
            }
        }

        long sentCustCount = sentCustomerIds.size();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("days", days);
        resp.put("dueCustomers", dueCustomerIds.size());
        resp.put("sentCustomers", sentCustCount);
        resp.put("expectedTasks", expectedTasks);
        resp.put("sentTasks", sentTasks);
        resp.put("overdueTasks", overdueTasks);
        resp.put("execRate", ratio(sentTasks, expectedTasks));
        resp.put("activatedCustomers", activatedCustomerIds.size());
        resp.put("activationRate", ratio(activatedCustomerIds.size(), sentCustCount));
        resp.put("demandCustomers", demandCustomerIds.size());
        resp.put("demandRate", ratio(demandCustomerIds.size(), sentCustCount));
        resp.put("quoteCustomers", quoteCustomerIds.size());
        resp.put("quoteRate", ratio(quoteCustomerIds.size(), sentCustCount));
        resp.put("wonCustomers", wonCustomerIds.size());
        resp.put("winRate", ratio(wonCustomerIds.size(), sentCustCount));
        resp.put("dealAmount", dealAmount);
        resp.put("steps", new ArrayList<>(stepStats.values()));
        return resp;
    }

    private static double ratio(long a, long b) {
        return b == 0 ? 0 : Math.round(a * 1000.0 / b) / 1000.0;
    }

}
