package cn.iocoder.yudao.module.channel.service.lead;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiConfigMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAgentSettings;
import cn.iocoder.yudao.module.channel.service.ai.LlmClient;
import cn.iocoder.yudao.module.channel.service.credit.ChannelAiUsageService;
import cn.iocoder.yudao.module.channel.service.mail.ChannelMailService;
import cn.iocoder.yudao.module.channel.service.mail.HtmlText;
import cn.iocoder.yudao.module.channel.service.whatsapp.ChannelWhatsAppService;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.enums.common.CrmBizTypeEnum;
import cn.iocoder.yudao.module.crm.enums.permission.CrmPermissionLevelEnum;
import cn.iocoder.yudao.module.crm.service.clue.CrmClueService;
import cn.iocoder.yudao.module.crm.service.permission.CrmPermissionService;
import cn.iocoder.yudao.module.crm.service.permission.bo.CrmPermissionCreateReqBO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;
/**
 * 全渠道进线智能初筛与自动建档服务：
 * 1. 先查重已有正式客户（按邮箱 / WhatsApp 号码），老客户来信直接挂载客户档案并刷新最近联系时间；
 * 2. 企业邮箱按域名检测同企业撞单（同一家海外公司的不同采购人来信自动标记提醒）；
 * 3. 复用系统 AI 设置中的大模型，单次调用同时完成「意图初筛（inquiry / uncertain / spam）+ 客户画像提取 + 评级」；
 *    未配置大模型或超时自动降级至外贸词库与区号/域名规则兜底；
 * 4. 明确询盘（inquiry）自动晋升为正式客户（阶段 1：新询盘）并触发深度背调；模糊问候或疑似推销保留在「待甄别来信」池供人工确认。
 */
@Service
@Slf4j
public class ChannelLeadService {

    @Resource
    private cn.iocoder.yudao.module.channel.service.routing.ChannelRoutingService channelRoutingService;

    /** crm_customer_source 字典：邮件咨询 10，WhatsApp 11 */
    public static final int SOURCE_MAIL = 10;
    public static final int SOURCE_WHATSAPP = 11;
    /** Facebook 主页私信、Instagram 私信 */
    public static final int SOURCE_FACEBOOK = 15;
    public static final int SOURCE_INSTAGRAM = 16;
    /** 官网 IM 在线聊天 */
    public static final int SOURCE_WEB = 17;
    /** YouTube、TikTok 视频评论 */
    public static final int SOURCE_YOUTUBE = 18;
    public static final int SOURCE_TIKTOK = 19;

    public static final String INTENT_INQUIRY = "inquiry";
    public static final String INTENT_UNCERTAIN = "uncertain";
    public static final String INTENT_SPAM = "spam";

    private static int sourceOf(ChannelWaConversationDO c) {
        if (c.isWhatsApp()) {
            return SOURCE_WHATSAPP;
        }
        if (c.isWeb()) {
            return SOURCE_WEB;
        }
        if ("youtube".equals(c.getPlatform())) {
            return SOURCE_YOUTUBE;
        }
        if ("tiktok".equals(c.getPlatform())) {
            return SOURCE_TIKTOK;
        }
        return ChannelWaAccountDO.PLATFORM_INSTAGRAM.equals(c.getPlatform()) ? SOURCE_INSTAGRAM : SOURCE_FACEBOOK;
    }

    private static String sourceLabel(Integer source) {
        if (source == null) {
            return "邮件";
        }
        return switch (source) {
            case SOURCE_WHATSAPP -> "WhatsApp";
            case SOURCE_FACEBOOK -> "Facebook";
            case SOURCE_INSTAGRAM -> "Instagram";
            case SOURCE_WEB -> "官网IM";
            case SOURCE_YOUTUBE -> "YouTube";
            case SOURCE_TIKTOK -> "TikTok";
            default -> "邮件";
        };
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern JSON_BLOCK = Pattern.compile("\\{[\\s\\S]*}");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Za-z]{2}$");

    @Resource
    private cn.iocoder.yudao.module.channel.service.notify.ChannelNotifyService channelNotifyService;
    @Resource
    private ChannelAiConfigMapper channelAiConfigMapper;
    @Resource
    private ChannelMailMessageMapper channelMailMessageMapper;
    @Resource
    private ChannelWaConversationMapper channelWaConversationMapper;
    @Resource
    private ChannelMailService mailService;
    @Resource
    private ChannelWhatsAppService whatsAppService;
    @Resource
    private ChannelAiUsageService channelAiUsageService;
    @Resource
    private CrmClueMapper crmClueMapper;
    @Resource
    private CrmCustomerMapper crmCustomerMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.service.customer.CrmCustomerService crmCustomerService;
    @Resource
    private CrmClueService crmClueService;
    @Resource
    private CrmPermissionService crmPermissionService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.dashboard.ChannelDashboardService channelDashboardService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.realtime.ChannelRealtimeService channelRealtimeService;

    /**
     * 单次 AI 提取与初筛结果：
     * intent: inquiry（明确采购询盘） / uncertain（模糊问候待甄别） / spam（推销广告或无关通知）
     * category / reason / suggestion: 结构化初筛报告与具体跟进建议
     */
    record Extracted(
            String intent,
            String company,
            String countryCode,
            String contactName,
            String email,
            String phone,
            String product,
            String quantity,
            Integer level,
            String category,
            String reason,
            String suggestion
    ) {
        static Extracted fallback(String intent) {
            return new Extracted(intent, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    // ==================== 邮件进线 ====================

    @Transactional(rollbackFor = Exception.class)
    public void handleMail(Long messageId) {
        ChannelMailMessageDO m = mailService.getMessageInternal(messageId);
        if (m == null || m.getDirection() != ChannelMailMessageDO.DIRECTION_IN || m.getCustomerId() != null
                || m.getClueId() != null || StrUtil.isBlank(m.getFromAddress())) {
            return;
        }
        String email = m.getFromAddress().toLowerCase(Locale.ROOT).trim();
        ChannelMailAccountDO account = mailService.getAccountInternal(m.getAccountId());
        if (account == null || email.equalsIgnoreCase(account.getEmail())) {
            return;
        }

        String cleanSnippet = HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), 500);
        String summaryLine = StrUtil.maxLength(
                StrUtil.nullToEmpty(HtmlText.decodeEntities(m.getSubject()))
                        + (StrUtil.isNotBlank(cleanSnippet) ? " | " + cleanSnippet : ""), 500);

        // 优先查重正式客户表：如果是老客户/已导入客户来信，直接关联客户并更新最近联系动态
        CrmCustomerDO existingCustomer = crmCustomerService.findDuplicateCustomerByContact(email);
        if (existingCustomer != null) {
            touchCustomerLastContact(existingCustomer, m.getSentTime(), summaryLine);
            channelMailMessageMapper.updateById(new ChannelMailMessageDO()
                    .setId(m.getId()).setCustomerId(existingCustomer.getId()));
            return;
        }

        // 第一层：0 成本规则硬过滤（退信、系统通知、验证码、营销广告、实体编码混淆/乱码垃圾信直接拦截，不进待甄别池）
        String body = HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), 2000);
        String rawForNoise = StrUtil.nullToEmpty(m.getTextBody()) + "\n" + StrUtil.nullToEmpty(m.getSnippet());
        LeadNoiseFilter.NoiseVerdict noise = LeadNoiseFilter.evaluateMail(
                email, m.getFromName(), m.getSubject(), body, rawForNoise);
        if (noise.noise()) {
            log.info("[handleMail][规则过滤({})] msgId={} from={} subject={} reason={}",
                    noise.category(), m.getId(), email, StrUtil.maxLength(m.getSubject(), 80), noise.reason());
            return;
        }

        CrmClueDO clue = findClueByEmail(email);
        Long customerId = clue == null ? null : clue.getCustomerId();
        if (clue == null) {
            ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
            boolean autoCreate = cfg != null && Boolean.TRUE.equals(cfg.getLeadAutoCreate());
            boolean keywordInquiry = looksLikeInquiry(m);
            if (!autoCreate && !keywordInquiry) {
                return;
            }
            String fallbackIntent = keywordInquiry ? INTENT_INQUIRY : INTENT_UNCERTAIN;
            Extracted ex = autoCreate && cfg != null
                    ? extract(cfg, "mail", m.getId(), account.getUserId(),
                        "发件人：" + StrUtil.nullToEmpty(m.getFromName()) + " <" + email + ">\n主题："
                                + StrUtil.nullToEmpty(HtmlText.decodeEntities(m.getSubject())) + "\n正文：\n" + body,
                        fallbackIntent)
                    : Extracted.fallback(fallbackIntent);

            // 第二层：AI 初筛判定为营销/推销/系统通知/无关内容，直接过滤，不污染「待甄别来信」池
            if (INTENT_SPAM.equals(ex.intent())) {
                log.info("[handleMail][AI初筛过滤] msgId={} from={} category={} reason={}",
                        m.getId(), email, ex.category(), ex.reason());
                return;
            }

            ex = ensureScreeningReport(ex, "邮件", email, m.getSubject(), body);

            String domain = LeadInference.domainOf(email);
            CrmCustomerDO domainColleague = findSameDomainCustomer(domain, email);
            clue = CrmClueDO.builder()
                    .name(firstNonBlank(ex.contactName(), HtmlText.decodeEntities(m.getFromName()), StrUtil.subBefore(email, "@", false)))
                    .email(email)
                    .companyName(firstNonBlank(ex.company(),
                            domainColleague != null ? domainColleague.getCompanyName() : null,
                            LeadInference.companyFromDomain(domain)))
                    .website(LeadInference.websiteFromEmail(email))
                    .countryCode(firstNonBlank(ex.countryCode(),
                            domainColleague != null ? domainColleague.getCountryCode() : null,
                            LeadInference.countryFromEmail(email)))
                    .source(SOURCE_MAIL)
                    .ownerUserId(account.getUserId())
                    .contactLastTime(m.getSentTime())
                    .contactLastContent(summaryLine)
                    .level(ex.level())
                    .remark(remark("邮件", HtmlText.decodeEntities(m.getSubject()), ex, domainColleague, domain))
                    .build();
            customerId = createClueAndMaybePromote(clue, INTENT_INQUIRY.equals(ex.intent()));
        }
        channelMailMessageMapper.updateById(new ChannelMailMessageDO()
                .setId(m.getId()).setClueId(clue.getId()).setCustomerId(customerId));
    }

    // ==================== WhatsApp / 社媒 / 官网 IM 进线 ====================

    @Transactional(rollbackFor = Exception.class)
    public void handleWhatsApp(Long conversationId) {
        doHandleWhatsApp(conversationId, false);
    }

    /** 手动一键从会话聊天内容提取买家信息并收录为正式客户 */
    @Transactional(rollbackFor = Exception.class)
    public Long captureConversationNow(Long conversationId) {
        return doHandleWhatsApp(conversationId, true);
    }

    private static boolean hasStructuredLeadInfo(ChannelPlatformLeadService.Lead l) {
        if (l == null) {
            return false;
        }
        int count = 0;
        if (StrUtil.isNotBlank(l.email())) count++;
        if (StrUtil.isNotBlank(l.phone())) count++;
        if (StrUtil.isNotBlank(l.product())) count++;
        if (StrUtil.isNotBlank(l.quantity())) count++;
        if (StrUtil.isNotBlank(l.countryCode())) count++;
        return count >= 2 || (StrUtil.isNotBlank(l.product()) && StrUtil.isNotBlank(l.quantity()));
    }

    private static String normalizePhoneWithPlus(String raw) {
        String d = digits(raw);
        return d.length() >= 7 ? "+" + d : null;
    }

    /**
     * 清理内部号码对话误建的待甄别线索：只删「还没转客户」的线索，已转化的不动。
     */
    private void cleanupInternalClue(ChannelWaConversationDO c) {
        List<CrmClueDO> candidates = new ArrayList<>();
        if (c.getClueId() != null) {
            CrmClueDO bound = crmClueMapper.selectById(c.getClueId());
            if (bound != null) {
                candidates.add(bound);
            }
        }
        CrmClueDO byPhone = findClueByWhatsapp(c.getWaId());
        if (byPhone != null && candidates.stream().noneMatch(x -> x.getId().equals(byPhone.getId()))) {
            candidates.add(byPhone);
        }
        for (CrmClueDO clue : candidates) {
            if (Boolean.TRUE.equals(clue.getTransformStatus()) || clue.getCustomerId() != null) {
                continue;
            }
            crmClueMapper.deleteById(clue.getId());
            log.info("[handleWhatsApp][内部号码] 清理误建线索 clueId={} convId={}", clue.getId(), c.getId());
        }
        if (c.getClueId() != null) {
            channelWaConversationMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChannelWaConversationDO>()
                            .eq(ChannelWaConversationDO::getId, c.getId())
                            .set(ChannelWaConversationDO::getClueId, null));
        }
    }

    private Long doHandleWhatsApp(Long conversationId, boolean force) {
        ChannelWaConversationDO c = whatsAppService.getConversationInternal(conversationId);
        if (c == null || ChannelWaConversationDO.isGroup(c.getWaId())) {
            return null;
        }
        ChannelWaAccountDO account = whatsAppService.getAccountInternal(c.getAccountId());
        if (account == null) {
            return null;
        }
        boolean wa = c.isWhatsApp() && !c.isHiddenNumber();

        // 内部对话：对方号码是本公司已接入的 WhatsApp 账号（同事之间互发消息）。
        // 这种会话不能当买家来信进「待甄别」，顺手清掉之前误建的线索（LEAD-01）。
        if (wa && whatsAppService.isOwnAccountNumber(c.getWaId())) {
            cleanupInternalClue(c);
            if (force) {
                throw exception(AI_LLM_FAIL, "这是本公司已接入的 WhatsApp 号码（同事之间的对话），不能作为客户建档");
            }
            log.info("[handleWhatsApp][内部号码] 跳过会话 convId={} waId={}", conversationId, c.getWaId());
            return null;
        }

        List<ChannelWaMessageDO> recent = whatsAppService.getRecentMessagesInternal(conversationId, 15);
        String first = recent.stream().filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                .map(ChannelWaMessageDO::getTextBody).filter(StrUtil::isNotBlank).findFirst().orElse("");
        String latest = recent.stream().filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                .map(ChannelWaMessageDO::getTextBody).filter(StrUtil::isNotBlank)
                .reduce((a, b) -> b).orElse(first);

        // 0. 会话已关联正式客户：刷新最近沟通动态并返回
        if (c.getCustomerId() != null) {
            CrmCustomerDO bound = crmCustomerMapper.selectById(c.getCustomerId());
            if (bound != null) {
                touchCustomerLastContact(bound, c.getLastMessageTime(), StrUtil.maxLength(latest, 500));
                return bound.getId();
            }
        }

        StringBuilder text = new StringBuilder(c.platformLabel()).append(" 昵称：").append(StrUtil.nullToEmpty(c.getProfileName()))
                .append(wa ? "\n号码：+" + c.getWaId() : "").append("\n客户消息：\n");
        StringBuilder inboundRaw = new StringBuilder();
        recent.stream().filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                .forEach(x -> {
                    String body = StrUtil.nullToEmpty(x.getTextBody());
                    text.append(body).append('\n');
                    inboundRaw.append(body).append('\n');
                });

        ChannelPlatformLeadService.Lead labeled = ChannelPlatformLeadService.parseLabels(inboundRaw.toString(), null);
        String msgEmail = labeled.email();
        String msgPhoneDigits = digits(labeled.phone());
        String effectivePhoneDigits = wa ? c.getWaId() : msgPhoneDigits;

        // 1. 优先查重正式客户表（按 WhatsApp/电话号码 或 聊天内留下的邮箱，复用与导入一致的标准化口径）
        CrmCustomerDO existingCustomer = crmCustomerService.findDuplicateCustomerByContact(
                msgEmail, effectivePhoneDigits, labeled.phone());
        if (existingCustomer != null) {
            bindConversationToExistingCustomer(c, existingCustomer, latest, msgEmail, wa ? "+" + c.getWaId() : labeled.phone());
            return existingCustomer.getId();
        }

        // 2. 查找是否已有待甄别线索（兼容多轮对话：客户第 1 句只发 Hi 进了待甄别，第 2 句补全了姓名/邮箱/产品/数量后自动补全资料并晋升为正式客户）
        CrmClueDO clue = c.getClueId() != null ? crmClueMapper.selectById(c.getClueId()) : null;
        if (clue == null && StrUtil.isNotBlank(effectivePhoneDigits)) {
            clue = findClueByWhatsapp(effectivePhoneDigits);
        }
        if (clue == null && StrUtil.isNotBlank(msgEmail)) {
            clue = findClueByEmail(msgEmail);
        }

        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        boolean structured = hasStructuredLeadInfo(labeled);
        boolean keywordInquiry = looksLikeInquiryText(inboundRaw.toString()) || structured;

        if (clue != null) {
            Long customerId = clue.getCustomerId();
            boolean notPromotedYet = !Boolean.TRUE.equals(clue.getTransformStatus()) && customerId == null;
            boolean latestHasInquiry = force || structured || looksLikeInquiryText(latest);
            if (notPromotedYet && latestHasInquiry) {
                String fallbackIntent = (force || keywordInquiry) ? INTENT_INQUIRY : INTENT_UNCERTAIN;
                Extracted ex = cfg != null
                        ? extract(cfg, "whatsapp", conversationId, account.getUserId(), text.toString(), fallbackIntent)
                        : Extracted.fallback(fallbackIntent);
                Extracted merged = mergeWithLabels(ex, labeled);
                String finalEmail = firstNonBlank(clue.getEmail(), merged.email());
                String finalPhone = firstNonBlank(clue.getWhatsapp(),
                        wa ? "+" + c.getWaId() : normalizePhoneWithPlus(merged.phone()));
                // AI 提取出邮箱或电话后再次查重正式客户：避免已有客户（如 Facebook 导入）通过聊天重复建档
                CrmCustomerDO matchedAfterExtract = crmCustomerService.findDuplicateCustomerByContact(
                        finalEmail, finalPhone, merged.phone(), labeled.phone());
                if (matchedAfterExtract != null) {
                    bindConversationToExistingCustomer(c, matchedAfterExtract, latest, finalEmail, finalPhone);
                    crmClueMapper.updateById(new CrmClueDO().setId(clue.getId())
                            .setTransformStatus(Boolean.TRUE).setCustomerId(matchedAfterExtract.getId()));
                    return matchedAfterExtract.getId();
                }
                String domain = LeadInference.domainOf(finalEmail);
                CrmClueDO upd = new CrmClueDO().setId(clue.getId())
                        .setContactLastTime(c.getLastMessageTime())
                        .setContactLastContent(StrUtil.maxLength(latest, 500));
                if (StrUtil.isNotBlank(labeled.name())) {
                    upd.setName(labeled.name());
                }
                if (StrUtil.isNotBlank(finalEmail)) {
                    upd.setEmail(finalEmail);
                }
                String cleanedPhone = cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(finalPhone);
                if (StrUtil.isNotBlank(cleanedPhone)) {
                    upd.setWhatsapp(cleanedPhone);
                    if (StrUtil.isBlank(clue.getMobile())) {
                        upd.setMobile(cleanedPhone);
                    }
                }
                String resolvedCompany = firstNonBlank(clue.getCompanyName(), merged.company(), LeadInference.companyFromDomain(domain));
                if (StrUtil.isNotBlank(resolvedCompany)) {
                    upd.setCompanyName(resolvedCompany);
                }
                String resolvedWebsite = firstNonBlank(clue.getWebsite(), LeadInference.websiteFromEmail(finalEmail));
                if (StrUtil.isNotBlank(resolvedWebsite)) {
                    upd.setWebsite(resolvedWebsite);
                }
                String resolvedCountry = firstNonBlank(clue.getCountryCode(), merged.countryCode(),
                        LeadInference.countryFromPhone(digits(finalPhone)), LeadInference.countryFromEmail(finalEmail));
                if (StrUtil.isNotBlank(resolvedCountry)) {
                    upd.setCountryCode(resolvedCountry);
                }
                if (merged.level() != null && clue.getLevel() == null) {
                    upd.setLevel(merged.level());
                }
                if (merged.product() != null || merged.quantity() != null || StrUtil.isNotBlank(labeled.message())) {
                    String subj = StrUtil.isNotBlank(labeled.message())
                            ? StrUtil.maxLength(labeled.message(), 120)
                            : StrUtil.maxLength(latest, 80);
                    upd.setRemark(remark(c.platformLabel(), subj, merged, null, null));
                }
                crmClueMapper.updateById(upd);
                clue = crmClueMapper.selectById(clue.getId());
                if (force || structured || INTENT_INQUIRY.equals(merged.intent())) {
                    customerId = convertToCustomer(clue);
                }
            }
            channelWaConversationMapper.updateById(new ChannelWaConversationDO()
                    .setId(c.getId()).setClueId(clue.getId()).setCustomerId(customerId));
            return customerId;
        }

        // 3. 新会话建档（显式关闭自动建档时仅放行结构化留资表单或手动点击收录；未显式关闭时明确询盘与自动建档均生效）
        boolean explicitlyDisabled = cfg != null && Boolean.FALSE.equals(cfg.getLeadAutoCreate());
        boolean autoCreate = cfg != null && Boolean.TRUE.equals(cfg.getLeadAutoCreate());
        if (!force && !autoCreate && !(structured || (!explicitlyDisabled && keywordInquiry))) {
            return null;
        }
        if (!force && !structured) {
            LeadNoiseFilter.NoiseVerdict chatNoise = LeadNoiseFilter.evaluateChat(latest);
            if (chatNoise.noise()) {
                log.info("[handleWhatsApp][规则过滤({})] convId={} reason={}",
                        chatNoise.category(), conversationId, chatNoise.reason());
                return null;
            }
        }

        String fallbackIntent = (force || keywordInquiry) ? INTENT_INQUIRY : INTENT_UNCERTAIN;
        Extracted rawEx = (cfg != null && (force || autoCreate || !explicitlyDisabled))
                ? extract(cfg, "whatsapp", conversationId, account.getUserId(), text.toString(), fallbackIntent)
                : Extracted.fallback(fallbackIntent);
        Extracted ex = mergeWithLabels(rawEx, labeled);
        if (!force && !structured && INTENT_SPAM.equals(ex.intent())) {
            log.info("[handleWhatsApp][AI初筛过滤] convId={} category={} reason={}",
                    conversationId, ex.category(), ex.reason());
            return null;
        }
        ex = ensureScreeningReport(ex, c.platformLabel(), ex.email(), latest, text.toString());

        String finalEmail = ex.email();
        String finalPhone = wa ? "+" + c.getWaId() : normalizePhoneWithPlus(ex.phone());
        // AI 提取出邮箱/电话后再次查重正式客户：避免已有客户（如 Excel/Facebook 导入）因聊天未带标准标签而被重复建档
        CrmCustomerDO matchedAfterExtract = crmCustomerService.findDuplicateCustomerByContact(
                finalEmail, finalPhone, ex.phone(), labeled.phone());
        if (matchedAfterExtract != null) {
            bindConversationToExistingCustomer(c, matchedAfterExtract, latest, finalEmail, finalPhone);
            return matchedAfterExtract.getId();
        }
        String domain = LeadInference.domainOf(finalEmail);
        CrmCustomerDO domainColleague = findSameDomainCustomer(domain, finalEmail);
        String subj = StrUtil.isNotBlank(labeled.message())
                ? StrUtil.maxLength(labeled.message(), 120)
                : StrUtil.maxLength(latest, 80);

        clue = CrmClueDO.builder()
                .name(firstNonBlank(labeled.name(), ex.contactName(), c.getProfileName(), c.contactLabel()))
                .email(finalEmail)
                .whatsapp(finalPhone)
                .mobile(finalPhone)
                .companyName(firstNonBlank(ex.company(),
                        domainColleague != null ? domainColleague.getCompanyName() : null,
                        LeadInference.companyFromDomain(domain)))
                .website(LeadInference.websiteFromEmail(finalEmail))
                .countryCode(firstNonBlank(ex.countryCode(),
                        domainColleague != null ? domainColleague.getCountryCode() : null,
                        LeadInference.countryFromPhone(digits(finalPhone)),
                        LeadInference.countryFromEmail(finalEmail)))
                .source(sourceOf(c))
                .ownerUserId(c.handlerUserId(account))
                .contactLastTime(c.getLastMessageTime())
                .contactLastContent(StrUtil.maxLength(latest, 500))
                .level(ex.level())
                .remark(remark(c.platformLabel(), subj, ex, domainColleague, domain))
                .build();
        Long beforeOwner = clue.getOwnerUserId();
        Long customerId = createClueAndMaybePromote(clue, force || structured || INTENT_INQUIRY.equals(ex.intent()));
        ChannelWaConversationDO convUpd = new ChannelWaConversationDO()
                .setId(c.getId()).setClueId(clue.getId()).setCustomerId(customerId);
        // 若消息分流规则改派了负责人，同步更新 IM 会话归属人，避免业务员有客户却看不到对应会话
        if (clue.getOwnerUserId() != null && !Objects.equals(beforeOwner, clue.getOwnerUserId())) {
            convUpd.setOwnerUserId(clue.getOwnerUserId());
        }
        channelWaConversationMapper.updateById(convUpd);
        if (convUpd.getOwnerUserId() != null) {
            channelRealtimeService.conversationChanged(c.getId(), null, "route");
        }
        return customerId;
    }

    private static Extracted mergeWithLabels(Extracted ex, ChannelPlatformLeadService.Lead l) {
        if (l == null) {
            return ex;
        }
        String intent = ex.intent();
        if (hasStructuredLeadInfo(l) && !INTENT_SPAM.equals(intent)) {
            intent = INTENT_INQUIRY;
        }
        return new Extracted(
                intent,
                firstNonBlank(ex.company(), l.company()),
                firstNonBlank(ex.countryCode(), l.countryCode()),
                firstNonBlank(l.name(), ex.contactName()),
                firstNonBlank(ex.email(), l.email()),
                firstNonBlank(ex.phone(), l.phone()),
                firstNonBlank(ex.product(), l.product()),
                firstNonBlank(ex.quantity(), l.quantity()),
                ex.level(),
                ex.category(),
                ex.reason(),
                ex.suggestion()
        );
    }

    // ==================== 内部建档、自动立项与背调 ====================

    private Long createClueAndMaybePromote(CrmClueDO clue, boolean promoteToCustomer) {
        String key = clue.getSource() == null ? "mail" : switch (clue.getSource()) {
            case SOURCE_WHATSAPP -> "whatsapp";
            case SOURCE_FACEBOOK -> "messenger";
            case SOURCE_INSTAGRAM -> "instagram";
            case SOURCE_WEB -> "web";
            case SOURCE_YOUTUBE -> "youtube";
            case SOURCE_TIKTOK -> "tiktok";
            default -> "mail";
        };
        String productText = StrUtil.nullToEmpty(clue.getRemark()) + " " + StrUtil.nullToEmpty(clue.getContactLastContent());
        Long routed = channelRoutingService.pickOwner(key, clue.getCountryCode(), productText);
        if (routed != null) {
            clue.setOwnerUserId(routed);
        }
        if (StrUtil.isNotBlank(clue.getMobile())) {
            clue.setMobile(cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(clue.getMobile()));
        }
        if (StrUtil.isNotBlank(clue.getTelephone())) {
            clue.setTelephone(cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(clue.getTelephone()));
        }
        if (StrUtil.isNotBlank(clue.getWhatsapp())) {
            clue.setWhatsapp(cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(clue.getWhatsapp()));
        }
        clue.setFollowUpStatus(false);
        clue.setTransformStatus(false);
        clue.setAiHosted(true);
        crmClueMapper.insert(clue);
        crmPermissionService.createPermission(new CrmPermissionCreateReqBO()
                .setBizType(CrmBizTypeEnum.CRM_CLUE.getType()).setBizId(clue.getId())
                .setUserId(clue.getOwnerUserId()).setLevel(CrmPermissionLevelEnum.OWNER.getLevel()));

        Long customerId = null;
        if (promoteToCustomer) {
            customerId = convertToCustomer(clue);
        }
        log.info("[createClue] 进线建档 clueId={} customerId={} promoted={} name={}",
                clue.getId(), customerId, promoteToCustomer, clue.getName());
        channelNotifyService.onNewLead(clue.getId(), clue.getName(), clue.getOwnerUserId(),
                sourceLabel(clue.getSource()));
        autoResearch(clue, customerId);
        return customerId;
    }

    /** 将明确询盘直接晋升为正式客户（阶段 1：新询盘）；异常时降级保留在线索池，绝不丢单 */
    private Long convertToCustomer(CrmClueDO clue) {
        try {
            crmClueService.transformClue(clue.getId(), clue.getOwnerUserId());
            CrmClueDO latest = crmClueMapper.selectById(clue.getId());
            Long customerId = latest == null ? null : latest.getCustomerId();
            if (customerId != null) {
                crmCustomerMapper.updateById(new CrmCustomerDO().setId(customerId).setStage(1));
            }
            return customerId;
        } catch (Exception e) {
            log.warn("[convertToCustomer][线索 {} 自动晋升新询盘客户失败，保留在待甄别池：{}]", clue.getId(), e.getMessage());
            return null;
        }
    }

    private static final Pattern TRADE_QUOTE_HINT = Pattern.compile(
            "(?i)\\b(FOB|CIF|CFR|EXW|DDP|DDU)\\b[^\\n;|]{0,45}|(?:US\\$|USD|EUR|€|\\$)\\s?\\d[\\d,.]*(?:\\s*/\\s*(?:pc|pcs|unit|set))?");
    private static final Pattern SAMPLE_COURIER_HINT = Pattern.compile(
            "(?i)\\b(DHL|FedEx|UPS|SF|EMS)\\s*[:#]?\\s*[A-Z0-9-]{8,22}\\b");
    private static final Pattern QTY_HINT = Pattern.compile(
            "(?i)\\b(?:MOQ\\s*[:=]?\\s*)?(\\d[\\d,]*)\\s*(pcs|pieces|units|sets|cartons|boxes|件|台|套|个)\\b");

    /** 将会话直接绑定到已存在的正式客户，同步回填缺失的邮箱/WhatsApp 并刷新最近沟通动态 */
    private void bindConversationToExistingCustomer(ChannelWaConversationDO c, CrmCustomerDO existingCustomer,
                                                    String latest, String email, String phone) {
        CrmCustomerDO patch = new CrmCustomerDO().setId(existingCustomer.getId());
        boolean patchChanged = false;
        if (StrUtil.isBlank(existingCustomer.getEmail()) && StrUtil.isNotBlank(email)) {
            patch.setEmail(email.trim());
            patchChanged = true;
        }
        String cleanedPhone = cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(phone);
        if (StrUtil.isBlank(existingCustomer.getWhatsapp()) && StrUtil.isNotBlank(cleanedPhone)) {
            patch.setWhatsapp(cleanedPhone);
            patchChanged = true;
        }
        if (StrUtil.isBlank(existingCustomer.getMobile()) && StrUtil.isNotBlank(cleanedPhone)) {
            patch.setMobile(cleanedPhone);
            patchChanged = true;
        }
        if (patchChanged) {
            crmCustomerMapper.updateById(patch);
        }
        touchCustomerLastContact(existingCustomer, c.getLastMessageTime(), StrUtil.maxLength(latest, 500));
        channelWaConversationMapper.updateById(new ChannelWaConversationDO()
                .setId(c.getId()).setCustomerId(existingCustomer.getId()));
    }

    private void touchCustomerLastContact(CrmCustomerDO customer, LocalDateTime msgTime, String content) {
        LocalDateTime ts = msgTime != null ? msgTime : LocalDateTime.now();
        CrmCustomerDO upd = new CrmCustomerDO().setId(customer.getId());
        boolean changed = false;
        if (customer.getContactLastTime() == null || !ts.isBefore(customer.getContactLastTime())) {
            upd.setContactLastTime(ts).setContactLastContent(content);
            changed = true;
        }
        String enrichedRemark = enrichRemarkDealBoard(customer.getRemark(), content);
        boolean remarkChanged = false;
        if (enrichedRemark != null && !Objects.equals(enrichedRemark, customer.getRemark())) {
            upd.setRemark(enrichedRemark);
            changed = true;
            remarkChanged = true;
        }
        if (changed) {
            crmCustomerMapper.updateById(upd);
            if (remarkChanged) {
                // 商务黑板被重建/截断后，显式同步归档/免提醒/预估派生列（含 null / false 重置）
                crmCustomerMapper.syncDealBoardColumns(customer.getId(), enrichedRemark);
            }
        }
    }

    /** 2.0 零点击无感回填：当已建档客户在沟通中提及明确数量、FOB/CIF 报价条款或寄样快递单号时，自动补入 [商务黑板] 空槽位 */
    static String enrichRemarkDealBoard(String rawRemark, String msgText) {
        if (StrUtil.isBlank(msgText)) {
            return rawRemark;
        }
        ChannelPlatformLeadService.Lead labeled = ChannelPlatformLeadService.parseLabels(msgText, null);
        String qty = StrUtil.trimToNull(labeled.quantity());
        if (qty == null) {
            java.util.regex.Matcher qm = QTY_HINT.matcher(msgText);
            if (qm.find()) {
                qty = qm.group().trim();
            }
        }
        String prod = StrUtil.trimToNull(labeled.product());
        String prodQty = prod != null && qty != null ? prod + " · " + qty : (prod != null ? prod : qty);

        java.util.regex.Matcher tm = TRADE_QUOTE_HINT.matcher(msgText);
        String quote = tm.find() ? tm.group().replaceAll("\\s+", " ").trim() : null;

        java.util.regex.Matcher sm = SAMPLE_COURIER_HINT.matcher(msgText);
        String sample = sm.find() ? sm.group().replaceAll("\\s+", " ").trim() : null;

        if (prodQty == null && quote == null && sample == null) {
            return rawRemark;
        }

        String existing = StrUtil.nullToEmpty(rawRemark);
        String[] lines = existing.isEmpty() ? new String[0] : existing.split("\\r?\\n");
        int boardIdx = -1;
        Map<String, String> kv = new LinkedHashMap<>();
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith("[商务黑板]")) {
                boardIdx = i;
                for (String seg : t.substring("[商务黑板]".length()).trim().split("\\|")) {
                    int colon = seg.indexOf(':');
                    if (colon > 0) {
                        kv.put(seg.substring(0, colon).trim(), seg.substring(colon + 1).trim());
                    }
                }
                break;
            }
        }

        boolean added = false;
        if (prodQty != null && StrUtil.isBlank(kv.get("产品")) && !existing.contains("需求：")) {
            kv.put("产品", cleanBoardVal(prodQty, 60));
            added = true;
        }
        if (quote != null && StrUtil.isBlank(kv.get("报价"))) {
            kv.put("报价", cleanBoardVal(quote, 60));
            added = true;
        }
        if (sample != null && StrUtil.isBlank(kv.get("样品"))) {
            kv.put("样品", cleanBoardVal(sample, 50));
            added = true;
        }
        if (!added) {
            return rawRemark;
        }

        StringBuilder boardLine = new StringBuilder("[商务黑板] ");
        List<String> parts = new ArrayList<>();
        kv.forEach((k, v) -> {
            if (StrUtil.isNotBlank(v)) {
                parts.add(k + ":" + v);
            }
        });
        boardLine.append(String.join(" | ", parts));

        if (boardIdx >= 0) {
            lines[boardIdx] = boardLine.toString();
            return StrUtil.maxLength(String.join("\n", lines), 1000);
        }
        return StrUtil.maxLength(existing.isEmpty() ? boardLine.toString() : boardLine + "\n" + existing, 1000);
    }

    private static String cleanBoardVal(String s, int maxLen) {
        return StrUtil.maxLength(s.replace('|', '/').replaceAll("\\r?\\n", " ").trim(), maxLen);
    }

    @Resource
    @org.springframework.context.annotation.Lazy
    private cn.iocoder.yudao.module.channel.service.research.ChannelResearchService channelResearchService;

    /** 配技能「自动背调」：建档后自动拉取官网与公开商业情报，若已晋升为客户则直接挂载至客户档案 */
    private void autoResearch(CrmClueDO clue, Long customerId) {
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (cfg == null || !ChannelAgentSettings.skills(cfg).isAutoResearch()) {
            return;
        }
        String site = StrUtil.blankToDefault(StrUtil.trimToNull(clue.getWebsite()), LeadInference.websiteFromEmail(clue.getEmail()));
        if (StrUtil.isBlank(site) || !channelAiUsageService.hasBalance()) {
            return;
        }
        Runnable start = () -> {
            try {
                channelResearchService.create(clue.getOwnerUserId(), null, null, null, null, customerId, clue.getId());
            } catch (Exception e) {
                log.warn("[autoResearch][线索 {} / 客户 {} 自动背调未发起] {}", clue.getId(), customerId, e.getMessage());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            start.run();
                        }
                    });
        } else {
            start.run();
        }
    }

    // ==================== 规则词库兜底与查重 ====================

    private static final String[] INQUIRY_WORDS_EN = {
            "inquiry", "enquiry", "quotation", "quote", "rfq", "price list", "best price", "unit price",
            "moq", "minimum order", "sample order", "catalog", "catalogue", "oem", "odm", "fob", "cif", "exw",
            "product of interest", "purchase quantity", "order quantity", "purchase requirements",
            "custom logo", "private label", "bulk order", "wholesale", "target price", "send catalog",
    };
    private static final String[] INQUIRY_WORDS_ZH = {
            "询价", "报价", "采购", "起订量", "打样", "感兴趣的产品", "采购数量", "采购要求", "定制logo", "贴牌", "批发",
    };

    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);

    private static boolean looksLikeInquiry(ChannelMailMessageDO m) {
        String raw = StrUtil.nullToEmpty(m.getSubject()) + "\n" + StrUtil.nullToEmpty(m.getSnippet())
                + "\n" + StrUtil.nullToEmpty(m.getTextBody());
        return looksLikeInquiryText(raw);
    }

    private static boolean looksLikeInquiryText(String raw) {
        String text = URL_PATTERN.matcher(StrUtil.nullToEmpty(raw)).replaceAll(" ").toLowerCase(Locale.ROOT);
        if (StrUtil.isBlank(text)) {
            return false;
        }
        for (String word : INQUIRY_WORDS_EN) {
            if (Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(text).find()) {
                return true;
            }
        }
        for (String word : INQUIRY_WORDS_ZH) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private CrmCustomerDO findCustomerByEmail(String email) {
        List<CrmCustomerDO> list = crmCustomerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .eq(CrmCustomerDO::getEmail, email).orderByDesc(CrmCustomerDO::getId).last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** 同企业域名防撞单检测（忽略公共免费邮箱） */
    private CrmCustomerDO findSameDomainCustomer(String domain, String excludeEmail) {
        if (domain == null || LeadInference.isFreeMail(domain)) {
            return null;
        }
        List<CrmCustomerDO> list = crmCustomerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                .and(w -> w.likeLeft(CrmCustomerDO::getEmail, "@" + domain)
                        .or().like(CrmCustomerDO::getWebsite, domain))
                .orderByDesc(CrmCustomerDO::getId).last("LIMIT 5"));
        return list.stream()
                .filter(c -> c.getEmail() == null || !c.getEmail().equalsIgnoreCase(excludeEmail))
                .findFirst().orElse(null);
    }

    private CrmCustomerDO findCustomerByWhatsapp(String waId) {
        if (StrUtil.length(waId) < 8) {
            return null;
        }
        String tail = waId.substring(waId.length() - 4);
        return crmCustomerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                        .and(w -> w.likeLeft(CrmCustomerDO::getWhatsapp, tail).or().likeLeft(CrmCustomerDO::getMobile, tail))
                        .orderByDesc(CrmCustomerDO::getId).last("LIMIT 200"))
                .stream().filter(x -> waId.equals(digits(x.getWhatsapp())) || waId.equals(digits(x.getMobile())))
                .findFirst().orElse(null);
    }

    private CrmClueDO findClueByEmail(String email) {
        List<CrmClueDO> list = crmClueMapper.selectList(new LambdaQueryWrapperX<CrmClueDO>()
                .eq(CrmClueDO::getEmail, email).orderByDesc(CrmClueDO::getId).last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private CrmClueDO findClueByWhatsapp(String waId) {
        if (StrUtil.length(waId) < 8) {
            return null;
        }
        String tail = waId.substring(waId.length() - 4);
        return crmClueMapper.selectList(new LambdaQueryWrapperX<CrmClueDO>()
                        .and(w -> w.likeLeft(CrmClueDO::getWhatsapp, tail).or().likeLeft(CrmClueDO::getMobile, tail))
                        .orderByDesc(CrmClueDO::getId).last("LIMIT 200"))
                .stream().filter(x -> waId.equals(digits(x.getWhatsapp())) || waId.equals(digits(x.getMobile())))
                .findFirst().orElse(null);
    }

    /**
     * 第二层：复用系统 AI 设置中的大模型，单次调用合并完成「初筛分类 + 客户字段提取 + 评级」；
     * 第三层：未开启、未配置密钥或调用异常时自动回退至本地规则意图（fallbackIntent）。
     */
    private Extracted extract(ChannelAiConfigDO cfg, String channel, Long refId, Long userId, String inquiry, String fallbackIntent) {
        if (Boolean.FALSE.equals(cfg.getLeadAiExtract()) || StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())
                || !channelAiUsageService.hasBalance()) {
            return Extracted.fallback(fallbackIntent);
        }
        ChannelAgentSettings.Skills skills = ChannelAgentSettings.skills(cfg);
        StringBuilder grade = new StringBuilder();
        if (skills.isAutoGrade() && skills.getGrades() != null && !skills.getGrades().isEmpty()) {
            grade.append("、grade（客户类别，只能是下列编号之一，依据不足时填 null）：");
            for (ChannelAgentSettings.Grade g : skills.getGrades()) {
                grade.append(g.getLevel()).append("=").append(g.getName()).append("（").append(StrUtil.nullToEmpty(g.getDesc())).append("）；");
            }
        }
        String system = "你负责对外贸 B2B 进线消息做严格的意图初筛、客户信息提取，并给出简明初筛报告与跟进建议。只输出一个 JSON 对象，不要输出其他文字。字段："
                + "intent（只能填 \"inquiry\"、\"uncertain\" 或 \"spam\"："
                + "明确询问产品/价格/MOQ/目录/打样/定制/交期/代理经销/采购合作或提交采购表单填 inquiry；"
                + "真人发来的简短问候或潜在商务沟通但尚未明确具体采购需求填 uncertain；"
                + "广告促销、营销群发、福利优惠、系统通知、验证码/登录提醒、账单/物流通知、向我方推销货代/SEO/建站/代运营、伪装邀请函、乱码测试信一律填 spam）、"
                + "category（中文简短分类，如：明确采购询盘 / 潜在合作意向 / 简单问候 / 营销广告 / 系统通知 / 推销服务 / 伪装垃圾信）、"
                + "reason（中文 1-2 句初筛判断依据，说明为什么归为此类以及提取到了什么关键线索，最多 80 字）、"
                + "suggestion（中文 1 句给外贸业务员的具体下一步跟进建议，例如建议回复确认型号数量并附目录，spam 可填“建议直接忽略过滤”，最多 70 字）、"
                + "company（客户公司名）、country_code（客户所在国家的 ISO 3166-1 二字码）、contact_name（联系人姓名）、"
                + "email（客户在正文中留下的邮箱）、phone（客户在正文中留下的电话或 WhatsApp 号码，含区号）、"
                + "product（感兴趣的产品）、quantity（数量及单位）" + grade + "。无法确定的字段填 null，不要猜测。Return JSON only.";
        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(system), LlmClient.Message.user(StrUtil.maxLength(inquiry, 4000))), 0);
            channelAiUsageService.consume(channel, refId, userId, r.promptTokens() + r.completionTokens(), "进线AI初筛与提取");
            Matcher mt = JSON_BLOCK.matcher(r.content());
            if (!mt.find()) {
                return Extracted.fallback(fallbackIntent);
            }
            JsonNode j = JSON.readTree(mt.group());
            String rawIntent = text(j, "intent");
            String intent = INTENT_SPAM.equalsIgnoreCase(rawIntent) ? INTENT_SPAM
                    : INTENT_UNCERTAIN.equalsIgnoreCase(rawIntent) ? INTENT_UNCERTAIN
                    : INTENT_INQUIRY.equalsIgnoreCase(rawIntent) ? INTENT_INQUIRY
                    : fallbackIntent;
            String cc = text(j, "country_code");
            String normalizedCc = cc != null && COUNTRY.matcher(cc).matches()
                    ? cc.toUpperCase(Locale.ROOT)
                    : ChannelPlatformLeadService.country(cc);
            Integer level = null;
            String gv = text(j, "grade");
            if (gv != null && grade.length() > 0) {
                String d = gv.replaceAll("\\D", "");
                int lv = d.isEmpty() ? "ABCD".indexOf(Character.toUpperCase(gv.charAt(0))) + 1 : Integer.parseInt(d.substring(0, 1));
                level = lv >= 1 && lv <= 4 ? lv : null;
            }
            return new Extracted(
                    intent,
                    text(j, "company"),
                    normalizedCc,
                    text(j, "contact_name"),
                    text(j, "email"),
                    text(j, "phone"),
                    text(j, "product"),
                    text(j, "quantity"),
                    level,
                    text(j, "category"),
                    text(j, "reason"),
                    text(j, "suggestion")
            );
        } catch (Exception e) {
            log.warn("[extract][{} {}] AI 初筛与提取失败，使用规则兜底：{}", channel, refId, e.getMessage());
            return Extracted.fallback(fallbackIntent);
        }
    }

    /** 若 AI 未返回完整初筛报告或未配置大模型，则基于渠道/邮箱域名/关键词自动补全可执行的初筛报告与跟进建议 */
    private static Extracted ensureScreeningReport(Extracted ex, String channel, String email, String subject, String body) {
        if (StrUtil.isNotBlank(ex.reason()) && StrUtil.isNotBlank(ex.suggestion()) && StrUtil.isNotBlank(ex.category())) {
            return ex;
        }
        String domain = LeadInference.domainOf(email);
        boolean corpMail = domain != null && !LeadInference.isFreeMail(domain);
        String prodHint = StrUtil.isNotBlank(ex.product())
                ? "，提及产品「" + ex.product() + "」" + (StrUtil.isNotBlank(ex.quantity()) ? "（数量 " + ex.quantity() + "）" : "")
                : "";
        String cat = ex.category();
        String reason = ex.reason();
        String suggestion = ex.suggestion();

        if (INTENT_INQUIRY.equals(ex.intent())) {
            if (StrUtil.isBlank(cat)) cat = "明确采购询盘";
            if (StrUtil.isBlank(reason)) {
                reason = (corpMail ? "来自企业邮箱（" + domain + "），" : "通过" + channel + "来信，")
                        + "内容包含明确采购/询价意向信号" + prodHint + "。";
            }
            if (StrUtil.isBlank(suggestion)) {
                suggestion = StrUtil.isNotBlank(ex.product())
                        ? "建议尽快立项跟进，发送「" + ex.product() + "」报价区间、MOQ 与产品目录，并确认目标市场。"
                        : "建议尽快立项并首轮回复，发送产品目录与主力型号报价，确认采购数量与交期。";
            }
        } else if (INTENT_SPAM.equals(ex.intent())) {
            if (StrUtil.isBlank(cat)) cat = "营销/通知";
            if (StrUtil.isBlank(reason)) reason = "内容偏向推广营销或系统通知，未见真实外贸采购诉求。";
            if (StrUtil.isBlank(suggestion)) suggestion = "建议直接忽略清理，无需投入人工跟进。";
        } else {
            if (StrUtil.isBlank(cat)) cat = corpMail ? "潜在企业咨询" : "待确认意向";
            if (StrUtil.isBlank(reason)) {
                if (corpMail) {
                    reason = "发件人为企业域邮箱（" + domain + "），未命中垃圾/通知规则，但正文尚未明确产品型号或采购量" + prodHint + "。";
                } else {
                    reason = "通过" + channel + "发来非系统通知消息，但暂未提取到明确的询价/数量信息，需人工核实意图。";
                }
            }
            if (StrUtil.isBlank(suggestion)) {
                suggestion = corpMail
                        ? "建议先点开原文核实来意，或简短礼貌回复询问所需产品型号、采购数量与目的国。"
                        : "建议查看原文确认是否为真实买家；若有意向可立项并回复引导对方说明目标产品与采购量。";
            }
        }
        return new Extracted(ex.intent(), ex.company(), ex.countryCode(), ex.contactName(),
                ex.email(), ex.phone(), ex.product(), ex.quantity(), ex.level(), cat, reason, suggestion);
    }

    private static String formatScreeningReportLine(Extracted ex) {
        String verdict = INTENT_INQUIRY.equals(ex.intent()) ? "明确采购询盘"
                : INTENT_SPAM.equals(ex.intent()) ? "疑似推销"
                : "待确认意向";
        StringBuilder sb = new StringBuilder("[AI初筛报告] 结论:").append(verdict);
        if (StrUtil.isNotBlank(ex.category())) {
            sb.append(" | 分类:").append(cleanBoardVal(ex.category(), 24));
        }
        if (StrUtil.isNotBlank(ex.reason())) {
            sb.append(" | 依据:").append(cleanBoardVal(ex.reason(), 110));
        }
        if (StrUtil.isNotBlank(ex.suggestion())) {
            sb.append(" | 建议:").append(cleanBoardVal(ex.suggestion(), 100));
        }
        return sb.toString();
    }

    /**
     * 一键复筛并清洗「待甄别来信」池中存量未转化线索：
     * 1. 先用 0 成本规则过滤营销广告、验证码、社交通知、伪装垃圾信与乱码并自动清理；
     * 2. 对通过规则的存量线索调用租户 AI（最多 25 条/次，未配 AI 则用规则兜底）重新判别意图：
     *    - AI 判为 spam 的同步自动清理；
     *    - 保留的真实/潜在意向线索统一补全结构化「[AI初筛报告]」（结论 + 依据 + 跟进建议）与缺失公司/国家信息。
     */
    public Map<String, Object> rescreenUntransformedClues(Long operatorUserId, boolean useAi) {
        cn.iocoder.yudao.module.channel.controller.admin.dashboard.vo.ChannelDashboardRespVO.Scope scope =
                channelDashboardService.resolveScope(operatorUserId, null);
        LambdaQueryWrapperX<CrmClueDO> clueQuery = new LambdaQueryWrapperX<CrmClueDO>()
                .eq(CrmClueDO::getTransformStatus, false)
                .orderByDesc(CrmClueDO::getId)
                .last("LIMIT 200");
        if (!scope.isAll()) {
            List<Long> allowedUsers = scope.getUserIds();
            if (allowedUsers == null || allowedUsers.isEmpty()) {
                clueQuery.eq(CrmClueDO::getOwnerUserId, operatorUserId);
            } else {
                clueQuery.in(CrmClueDO::getOwnerUserId, allowedUsers);
            }
        }
        List<CrmClueDO> clues = crmClueMapper.selectList(clueQuery);
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        boolean canUseAi = useAi && cfg != null
                && !Boolean.FALSE.equals(cfg.getLeadAiExtract())
                && !StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())
                && channelAiUsageService.hasBalance();

        int filteredCount = 0;
        int updatedCount = 0;
        int inquiryCount = 0;
        int uncertainCount = 0;
        int aiCalls = 0;
        final int maxAiCallsPerBatch = 25;
        List<Map<String, String>> filteredSamples = new ArrayList<>();

        for (CrmClueDO clue : clues) {
            String rawContent = StrUtil.nullToEmpty(clue.getContactLastContent());
            String cleanContent = HtmlText.cleanPlainText(rawContent);
            String subject = rawContent.contains(" | ") ? StrUtil.subBefore(rawContent, " | ", false) : "";
            String body = rawContent.contains(" | ") ? StrUtil.subAfter(rawContent, " | ", false) : cleanContent;
            boolean isMail = clue.getSource() == null || Objects.equals(clue.getSource(), SOURCE_MAIL);

            // 1. 0 成本规则过滤
            LeadNoiseFilter.NoiseVerdict noise = isMail
                    ? LeadNoiseFilter.evaluateMail(clue.getEmail(), clue.getName(), subject, body, rawContent)
                    : LeadNoiseFilter.evaluateChat(cleanContent);
            if (noise.noise()) {
                crmClueMapper.deleteById(clue.getId());
                filteredCount++;
                if (filteredSamples.size() < 10) {
                    Map<String, String> sample = new LinkedHashMap<>();
                    sample.put("name", StrUtil.blankToDefault(clue.getName(), clue.getEmail()));
                    sample.put("category", noise.category());
                    sample.put("reason", noise.reason());
                    filteredSamples.add(sample);
                }
                continue;
            }

            // 2. AI 复筛或规则兜底补全报告
            boolean kwInquiry = looksLikeInquiryText(cleanContent + "\n" + StrUtil.nullToEmpty(clue.getRemark()));
            String fallbackIntent = kwInquiry ? INTENT_INQUIRY : INTENT_UNCERTAIN;
            Extracted ex;
            if (canUseAi && aiCalls < maxAiCallsPerBatch && channelAiUsageService.hasBalance()) {
                aiCalls++;
                String promptInput = "来源渠道：" + sourceLabel(clue.getSource())
                        + "\n发件人：" + StrUtil.nullToEmpty(clue.getName())
                        + (StrUtil.isNotBlank(clue.getEmail()) ? " <" + clue.getEmail() + ">" : "")
                        + (StrUtil.isNotBlank(clue.getCompanyName()) ? "\n公司：" + clue.getCompanyName() : "")
                        + "\n来信内容：\n" + StrUtil.blankToDefault(cleanContent, StrUtil.nullToEmpty(clue.getRemark()));
                ex = extract(cfg, "rescreen", clue.getId(), operatorUserId, promptInput, fallbackIntent);
            } else {
                ex = Extracted.fallback(fallbackIntent);
            }

            if (INTENT_SPAM.equals(ex.intent())) {
                crmClueMapper.deleteById(clue.getId());
                filteredCount++;
                if (filteredSamples.size() < 10) {
                    Map<String, String> sample = new LinkedHashMap<>();
                    sample.put("name", StrUtil.blankToDefault(clue.getName(), clue.getEmail()));
                    sample.put("category", StrUtil.blankToDefault(ex.category(), "AI判定营销/通知"));
                    sample.put("reason", StrUtil.blankToDefault(ex.reason(), "AI 初筛判定无真实采购意向"));
                    filteredSamples.add(sample);
                }
                continue;
            }

            ex = ensureScreeningReport(ex, sourceLabel(clue.getSource()), clue.getEmail(), subject, cleanContent);
            if (INTENT_INQUIRY.equals(ex.intent())) {
                inquiryCount++;
            } else {
                uncertainCount++;
            }

            String updatedRemark = upsertScreeningReportInRemark(clue.getRemark(), ex);
            CrmClueDO patch = new CrmClueDO()
                    .setId(clue.getId())
                    .setRemark(updatedRemark);
            if (!Objects.equals(rawContent, cleanContent) && StrUtil.isNotBlank(cleanContent)) {
                patch.setContactLastContent(StrUtil.maxLength(cleanContent, 500));
            }
            if (StrUtil.isBlank(clue.getCompanyName()) && StrUtil.isNotBlank(ex.company())) {
                patch.setCompanyName(ex.company());
            }
            if (StrUtil.isBlank(clue.getCountryCode()) && StrUtil.isNotBlank(ex.countryCode())) {
                patch.setCountryCode(ex.countryCode());
            }
            crmClueMapper.updateById(patch);
            updatedCount++;
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("totalScanned", clues.size());
        res.put("filteredCount", filteredCount);
        res.put("updatedCount", updatedCount);
        res.put("inquiryCount", inquiryCount);
        res.put("uncertainCount", uncertainCount);
        res.put("aiCalls", aiCalls);
        res.put("aiConfigured", canUseAi);
        res.put("remainingCount", Math.max(0, clues.size() - filteredCount));
        res.put("filteredSamples", filteredSamples);
        return res;
    }

    /** 将最新 [AI初筛报告] 写入 remark，替换旧的 [AI初筛:...] / [AI初筛报告] 行并保留商务黑板与防撞单标记 */
    private static String upsertScreeningReportInRemark(String rawRemark, Extracted ex) {
        List<String> kept = new ArrayList<>();
        String boardLine = null;
        if (StrUtil.isNotBlank(rawRemark)) {
            for (String rawLine : rawRemark.split("\\r?\\n")) {
                String trimmed = rawLine.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (trimmed.startsWith("[商务黑板]")) {
                    boardLine = trimmed;
                    continue;
                }
                if (trimmed.startsWith("[AI初筛报告]")) {
                    continue;
                }
                String cleaned = rawLine.replaceAll("\\[AI初筛:[^\\]]*]\\s*", "").trim();
                if (!cleaned.isEmpty()) {
                    kept.add(cleaned);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        if (boardLine != null) {
            sb.append(boardLine).append('\n');
        } else if (ex.product() != null || ex.quantity() != null) {
            String pq = StrUtil.nullToEmpty(ex.product())
                    + (ex.quantity() != null ? (ex.product() != null ? " · " : "") + ex.quantity() : "");
            sb.append("[商务黑板] 产品:").append(cleanBoardVal(pq, 80)).append('\n');
        }
        sb.append(formatScreeningReportLine(ex));
        if (!kept.isEmpty()) {
            sb.append('\n').append(String.join("\n", kept));
        }
        return StrUtil.maxLength(sb.toString(), 1000);
    }

    private static String text(JsonNode j, String field) {
        JsonNode v = j.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String s = v.asText().trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : StrUtil.maxLength(s, 200);
    }

    private static String remark(String channel, String subject, Extracted ex, CrmCustomerDO domainColleague, String domain) {
        StringBuilder sb = new StringBuilder();
        // 写入结构化商务黑板头，前端 360° 抽屉与 AI 助手均可直接读取意向产品与数量
        if (ex.product() != null || ex.quantity() != null) {
            String pq = StrUtil.nullToEmpty(ex.product())
                    + (ex.quantity() != null ? (ex.product() != null ? " · " : "") + ex.quantity() : "");
            sb.append("[商务黑板] 产品:").append(pq.replace("|", "/").replace("\n", " ")).append('\n');
        }
        sb.append(formatScreeningReportLine(ex)).append('\n');
        if (domainColleague != null && domain != null) {
            sb.append("[同企防撞单] 域名 ").append(domain).append(" 已存在客户「")
                    .append(domainColleague.getName()).append("」，请协同跟进避免重复报价。\n");
        }
        sb.append("由").append(channel).append("自动建档");
        if (StrUtil.isNotBlank(subject)) {
            sb.append("：").append(subject);
        }
        if (ex.product() != null || ex.quantity() != null) {
            sb.append("\n需求：").append(StrUtil.nullToEmpty(ex.product()));
            if (ex.quantity() != null) {
                sb.append("，数量 ").append(ex.quantity());
            }
        }
        return StrUtil.maxLength(sb.toString(), 1000);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (StrUtil.isNotBlank(v)) {
                return StrUtil.maxLength(v.trim(), 200);
            }
        }
        return null;
    }

    private static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

}
