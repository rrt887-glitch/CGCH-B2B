package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.cloud.ChannelCloudFileDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.research.ChannelResearchDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiKnowledgeMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.service.cases.ChannelAiCaseService;
import cn.iocoder.yudao.module.channel.service.cloud.ChannelCloudFileService;
import cn.iocoder.yudao.module.channel.service.credit.ChannelAiUsageService;
import cn.iocoder.yudao.module.channel.service.mail.HtmlText;
import cn.iocoder.yudao.module.channel.service.research.ChannelResearchService;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;

/**
 * 租户自配 AI（BYOK）2.0 协同工作台能力：
 * 1) 会话/邮件输入框一键商务改写与场景帮写（中译地道商务外语、委婉护价、催样品反馈、报价破冰追单）
 * 2) 长会话前情 3 行交接总结 & 客户「核心交易备忘」结构化提炼
 * 3) CRM 阶段感知跟进/追单破冰话术（调用深度推理模型 + 结合企业赢单案例与背调）
 * 4) 改稿即教学：从人工修改后的定稿自动提炼可复用的企业/个人 FAQ 规则
 */
@Service
@Slf4j
public class ChannelAiAssistService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    public record PolishReq(
            String text,
            String scene,
            String channel,
            Long conversationId,
            Long mailId,
            Long customerId,
            String targetLang
    ) {
    }

    public record SummarizeReq(
            String channel,
            Long refId,
            Long customerId
    ) {
    }

    public record FollowupReq(
            Long customerId,
            String stage,
            String angle
    ) {
    }

    public record LearnFaqReq(
            String originalDraft,
            String editedSent,
            String customerQuestion,
            Boolean saveToEnterprise
    ) {
    }

    public record TemplateGenReq(
            String kind,
            String prompt,
            String category,
            String mode,
            String subject,
            String content,
            String targetLang
    ) {
    }

    public record CloudSummaryReq(
            Long fileId,
            String fileName
    ) {
    }

    private static final Set<String> TEXT_DOC_EXTS = Set.of(
            "pdf", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "txt", "md", "html", "htm", "rtf");

    @Resource
    private ChannelAiService channelAiService;
    @Resource
    private ChannelCloudFileService channelCloudFileService;
    @Resource
    private ChannelAiKnowledgeMapper channelAiKnowledgeMapper;
    @Resource
    private ChannelWaConversationMapper channelWaConversationMapper;
    @Resource
    private ChannelWaMessageMapper channelWaMessageMapper;
    @Resource
    private ChannelMailMessageMapper channelMailMessageMapper;
    @Resource
    private CrmCustomerMapper crmCustomerMapper;
    @Resource
    private ChannelAiCaseService channelAiCaseService;
    @Resource
    private ChannelResearchService channelResearchService;
    @Resource
    private ChannelAiUsageService channelAiUsageService;
    @Resource
    private cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService securityFrameworkService;

    /** 获取当前租户大模型连接状态与实时健康哨兵信息（工作台全员可读，不含敏感密钥） */
    public Map<String, Object> getHealthStatus() {
        ChannelAiConfigDO cfg = channelAiService.getConfig();
        boolean configured = StrUtil.isAllNotBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel());
        String deepModel = ChannelAgentSettings.skills(cfg).getDeepModel();
        return ChannelAiHealthTracker.buildStatusMap(configured, cfg.getLlmModel(), deepModel);
    }

    /** 1. 会话 / 邮件输入框商务改写与外贸场景帮写 */
    public Map<String, Object> polish(Long userId, PolishReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        String scene = StrUtil.blankToDefault(req == null ? null : req.scene(), "polish");
        String channel = "mail".equalsIgnoreCase(req == null ? null : req.channel()) ? "mail" : "whatsapp";
        String draft = StrUtil.trimToEmpty(req == null ? null : req.text());

        List<String> contextLines = loadContext(
                req == null ? null : req.conversationId(),
                req == null ? null : req.mailId(),
                req == null ? null : req.customerId(),
                10);
        String combinedContext = String.join("\n", contextLines) + "\n" + draft;

        boolean needDeep = "hold_price".equals(scene) || "follow_quote".equals(scene);
        String model = needDeep ? ChannelAgentSettings.resolveDeepModel(cfg) : cfg.getLlmModel();

        String sceneInstruction = switch (scene) {
            case "hold_price" -> "场景：委婉护价与阶梯方案。礼貌坚定地守住价格底线，强调我方品质/工艺/交期保障，并主动给出阶梯数量优惠或试单（Trial Order）折中方案，切忌生硬拒绝。";
            case "chase_sample" -> "场景：寄样后跟进催反馈。自然询问客户是否顺利收到样品及初步测试感受，主动询问是否有定制参数/包装需要微调，推动进入正式报价阶段。";
            case "follow_quote" -> "场景：报价后破冰追单。不催促施压，礼貌确认客户对报价单规格/MOQ/贸易条款是否有疑问，可补充近期生产排期或热销市场反馈作为切入点。";
            default -> "场景：地道外贸商务改写。将业务员输入的中文大白话或草稿改写为地道、得体、自然的海外商务买手沟通表达；若未输入草稿，则结合上下文直接拟定得体回复。";
        };

        String rawDefaultLang = StrUtil.trim(StrUtil.nullToEmpty(cfg.getDefaultLanguage()));
        if (rawDefaultLang.isEmpty() || "auto".equalsIgnoreCase(rawDefaultLang)) {
            rawDefaultLang = "客户来信所使用的外语（无法判断时用 English）";
        }
        String rawTargetLang = req == null ? "" : StrUtil.trim(StrUtil.nullToEmpty(req.targetLang()));
        String targetLang = (rawTargetLang.isEmpty() || "auto".equalsIgnoreCase(rawTargetLang))
                ? rawDefaultLang
                : rawTargetLang;

        StringBuilder sys = new StringBuilder();
        sys.append("你是资深外贸金牌业务代表，正在协助同事撰写发送给海外 B2B 买家的")
                .append("mail".equals(channel) ? "商务邮件正文" : "即时沟通（WhatsApp/社媒）消息").append("。\n")
                .append(sceneInstruction).append("\n")
                .append("输出要求：\n")
                .append("1. 目标语言：如果上下文中有客户来信，严格使用与客户相同的语言；否则使用 ").append(targetLang).append("。\n")
                .append("2. 格式：").append("mail".equals(channel)
                        ? "包含得体称呼与简短结尾问候，分段清晰，不要输出 Subject 标题行。"
                        : "短句自然、商务亲切，控制在 2~4 句以内，方便手机阅读，不加冗长邮件落款。").append("\n")
                .append("3. 严禁编造企业资料中不存在的具体价格、折扣比例、认证或交期数字；保留业务员草稿里明确写出的数字与型号。\n")
                .append("4. 直接输出最终可发送的正文，不要加任何解释、引号或前后缀。\n");

        appendTenantKnowledge(sys, cfg, userId, combinedContext);

        StringBuilder usr = new StringBuilder();
        if (!contextLines.isEmpty()) {
            usr.append("## 最近往来上下文\n").append(String.join("\n", contextLines)).append("\n\n");
        }
        if (StrUtil.isNotBlank(draft)) {
            usr.append("## 业务员草稿 / 核心意图\n").append(draft);
        } else {
            usr.append("## 任务\n请结合上方往来记录，按指定外贸场景直接拟定一条高回复率的跟进/回复消息。");
        }

        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), model,
                    List.of(LlmClient.Message.system(sys.toString()), LlmClient.Message.user(usr.toString())), 0.35);
            channelAiUsageService.consume(channel, 0L, userId, r.promptTokens() + r.completionTokens(), "AI商务帮写");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("content", r.content().trim());
            out.put("model", model);
            out.put("deep", needDeep && !Objects.equals(model, cfg.getLlmModel()));
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 2. 会话前情 3 行交接总结 & 核心交易备忘结构化提炼 */
    public Map<String, Object> summarize(Long userId, SummarizeReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        Long convId = req != null && "whatsapp".equalsIgnoreCase(req.channel()) ? req.refId() : null;
        Long mailId = req != null && "mail".equalsIgnoreCase(req.channel()) ? req.refId() : null;
        Long customerId = req == null ? null : req.customerId();
        if (customerId == null && convId != null) {
            ChannelWaConversationDO conv = channelWaConversationMapper.selectById(convId);
            if (conv != null) {
                customerId = conv.getCustomerId();
            }
        }
        List<String> lines = loadContext(convId, mailId, customerId, 24);
        if (lines.isEmpty()) {
            throw exception(AI_LLM_FAIL, "暂无可提炼的沟通记录");
        }

        String sys = "你是外贸商务跟单助理。请阅读我方与海外买家的沟通记录，提炼成结构化交接与交易备忘。\n"
                + "只依据对话事实，未提及的字段填 \"\"（空字符串），严禁编造。\n"
                + "严格只输出如下 JSON 对象（简体中文，产品型号与贸易术语保留原文）：\n"
                + "{\"buyerLine\":\"一句话买家身份/国家/渠道背景\","
                + "\"dealLine\":\"一句话意向产品、采购数量、已报价格或寄样情况\","
                + "\"blockerLine\":\"一句话当前卡点或待办下一步\","
                + "\"productQty\":\"产品名 + 数量/MOQ（如 Hair growth cap · 500 pcs）\","
                + "\"quoteTerms\":\"报价金额与贸易/付款条款（如 FOB Shenzhen $12.5, 30% T/T）\","
                + "\"sampleInfo\":\"寄样要求或物流单号\","
                + "\"suggestedStage\":\"new 或 quoted 或 sampling 或 negotiating\"}";

        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys), LlmClient.Message.user(String.join("\n", lines))), 0.15);
            channelAiUsageService.consume("whatsapp", 0L, userId, r.promptTokens() + r.completionTokens(), "AI交接与备忘提炼");
            JsonNode j = parseJsonObject(r.content());
            String buyerLine = jText(j, "buyerLine");
            String dealLine = jText(j, "dealLine");
            String blockerLine = jText(j, "blockerLine");
            List<String> bullets = new ArrayList<>();
            if (StrUtil.isNotBlank(buyerLine)) bullets.add("① 买家背景：" + buyerLine);
            if (StrUtil.isNotBlank(dealLine)) bullets.add("② 交易进展：" + dealLine);
            if (StrUtil.isNotBlank(blockerLine)) bullets.add("③ 当前卡点：" + blockerLine);
            String handoffNote = bullets.isEmpty() ? StrUtil.maxLength(r.content().trim(), 400) : String.join("\n", bullets);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("handoffNote", handoffNote);
            out.put("buyerLine", buyerLine);
            out.put("dealLine", dealLine);
            out.put("blockerLine", blockerLine);
            out.put("productQty", jText(j, "productQty"));
            out.put("quoteTerms", jText(j, "quoteTerms"));
            out.put("sampleInfo", jText(j, "sampleInfo"));
            out.put("suggestedStage", jText(j, "suggestedStage"));
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 3. CRM 客户定向追单破冰话术（调用深度推理模型 + 客户背调 + 赢单案例库） */
    public Map<String, Object> followupPitch(Long userId, FollowupReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        if (req == null || req.customerId() == null) {
            throw exception(AI_LLM_FAIL, "请先选择客户");
        }
        CrmCustomerDO c = crmCustomerMapper.selectById(req.customerId());
        if (c == null) {
            throw exception(AI_LLM_FAIL, "客户不存在");
        }
        String model = ChannelAgentSettings.resolveDeepModel(cfg);
        List<String> history = loadContext(null, null, c.getId(), 16);
        ChannelResearchDO research = channelResearchService.latestDone(c.getId(), 90);

        StringBuilder usr = new StringBuilder();
        usr.append("客户姓名：").append(StrUtil.nullToEmpty(c.getName())).append("\n");
        if (StrUtil.isNotBlank(c.getCompanyName())) {
            usr.append("客户公司：").append(c.getCompanyName()).append("\n");
        }
        if (StrUtil.isNotBlank(c.getCountryCode())) {
            usr.append("国家/地区：").append(c.getCountryCode()).append("\n");
        }
        if (StrUtil.isNotBlank(req.stage())) {
            usr.append("当前销售阶段：").append(req.stage()).append("\n");
        }
        if (StrUtil.isNotBlank(req.angle())) {
            usr.append("跟进切入点要求：").append(req.angle()).append("\n");
        }
        if (StrUtil.isNotBlank(c.getRemark())) {
            usr.append("客户交易备忘：\n").append(StrUtil.maxLength(c.getRemark(), 800)).append("\n");
        }
        if (research != null && StrUtil.isNotBlank(research.getReport())) {
            usr.append("客户背调摘要：\n").append(StrUtil.maxLength(research.getReport(), 1000)).append("\n");
        }
        if (!history.isEmpty()) {
            usr.append("\n## 历史沟通记录\n").append(String.join("\n", history));
        }

        StringBuilder sys = new StringBuilder();
        sys.append("你是资深 B2B 外贸大客户销售顾问。请结合客户的国家、阶段、交易备忘、背调信息与历史对话，生成一条高回复率、不生硬催促的针对性跟进话术。\n")
                .append("规则：\n")
                .append("1. message 字段使用客户沟通语种（若无历史记录则根据国家使用 English 或当地商务语种），控制在 3~5 句，给出具体价值切入点（如试单方案、包装定制建议、同市场出货动态或样品测试关怀）。\n")
                .append("2. subject 字段给出简短得体的邮件标题（供发邮件时备用）。\n")
                .append("3. strategyNote 字段用简体中文一句话说明本条话术的切入策略。\n")
                .append("4. 严禁编造企业资料中没有的具体价格与认证；严格只输出 JSON：{\"subject\":\"...\",\"message\":\"...\",\"strategyNote\":\"...\"}。\n");
        appendTenantKnowledge(sys, cfg, userId, usr.toString());

        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), model,
                    List.of(LlmClient.Message.system(sys.toString()), LlmClient.Message.user(usr.toString())), 0.4);
            channelAiUsageService.consume("whatsapp", c.getId(), userId, r.promptTokens() + r.completionTokens(), "CRM定向追单话术");
            JsonNode j = parseJsonObject(r.content());
            String msg = jText(j, "message");
            if (StrUtil.isBlank(msg)) {
                msg = r.content().trim();
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("subject", jText(j, "subject"));
            out.put("message", msg);
            out.put("strategyNote", jText(j, "strategyNote"));
            out.put("model", model);
            out.put("deep", !Objects.equals(model, cfg.getLlmModel()));
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 4. 改稿即教学：对比 AI 原草稿与人工定稿，提炼可复用问答规则并沉淀入库 */
    public Map<String, Object> learnFaqFromEdit(Long userId, LearnFaqReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        if (req == null || StrUtil.hasBlank(req.originalDraft(), req.editedSent())) {
            throw exception(AI_LLM_FAIL, "缺少原草稿或修改后内容");
        }
        String sys = "你是外贸知识库提炼专家。对比「AI 原草稿」与「业务员修改后实际发出的定稿」，找出业务员修正的核心业务事实或话术原则（如 MOQ 门槛、交期、定制条件、报价口径等），提炼成一条脱敏通用的常见问答（FAQ）。\n"
                + "要求：\n"
                + "1. 去掉具体客户姓名、公司名、邮箱电话。\n"
                + "2. 用简体中文总结，title 为客户典型问题（不超过 40 字），content 为标准答复口径与注意事项（不超过 200 字），category 从 product/price/logistics/certificate/aftersale/other 中选一。\n"
                + "3. 严格只输出 JSON：{\"title\":\"...\",\"content\":\"...\",\"category\":\"...\"}";
        String usr = "客户提问：" + StrUtil.nullToEmpty(req.customerQuestion())
                + "\n\nAI 原草稿：\n" + StrUtil.maxLength(req.originalDraft(), 1500)
                + "\n\n业务员修改后发出的定稿：\n" + StrUtil.maxLength(req.editedSent(), 1500);
        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys), LlmClient.Message.user(usr)), 0.2);
            channelAiUsageService.consume("knowledge", 0L, userId, r.promptTokens() + r.completionTokens(), "改稿沉淀FAQ");
            JsonNode j = parseJsonObject(r.content());
            String title = StrUtil.blankToDefault(jText(j, "title"), "业务员修订话术规则");
            String content = StrUtil.blankToDefault(jText(j, "content"), StrUtil.maxLength(req.editedSent().trim(), 300));
            String category = StrUtil.blankToDefault(jText(j, "category"), "other");

            ChannelAiKnowledgeDO k = new ChannelAiKnowledgeDO()
                    .setType(ChannelAiKnowledgeDO.TYPE_FAQ)
                    .setTitle(StrUtil.maxLength(title, 120))
                    .setContent(StrUtil.maxLength(content, 1000))
                    .setCategory(category)
                    .setEnabled(true);
            Long savedId;
            String savedScope;
            boolean canSaveEnterprise = Boolean.TRUE.equals(req.saveToEnterprise())
                    && securityFrameworkService.hasAnyPermissions("channel:ai:knowledge", "channel:ai:config");
            if (canSaveEnterprise) {
                savedId = channelAiService.saveKnowledge(k);
                savedScope = "enterprise";
            } else {
                savedId = channelAiService.savePersonal(userId, k);
                savedScope = "personal";
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", savedId);
            out.put("scope", savedScope);
            out.put("title", k.getTitle());
            out.put("content", k.getContent());
            out.put("category", k.getCategory());
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 5. 签单即沉淀：客户登记成交订单后，若尚未沉淀案例且有足够沟通记录，自动脱敏生成一条待审核本厂赢单案例 */
    public Map<String, Object> autoWinCase(Long userId, Long customerId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (customerId == null) {
            out.put("generated", false);
            return out;
        }
        ChannelAiConfigDO cfg = channelAiService.getConfig();
        if (StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())) {
            out.put("generated", false);
            out.put("reason", "not_configured");
            return out;
        }
        boolean exists = channelAiCaseService.list().stream()
                .anyMatch(c -> Objects.equals(c.getCustomerId(), customerId));
        if (exists) {
            out.put("generated", false);
            out.put("reason", "already_exists");
            return out;
        }
        try {
            Long caseId = channelAiCaseService.generate(userId, customerId);
            out.put("generated", true);
            out.put("caseId", caseId);
        } catch (Exception e) {
            log.debug("[autoWinCase][客户({}) 自动提炼赢单案例跳过] {}", customerId, e.getMessage());
            out.put("generated", false);
            out.put("reason", e.getMessage());
        }
        return out;
    }

    /** 6. P2 周边效率套件：快捷回复生成、邮件模板生成、邮件群发开发信撰写/防进垃圾箱改写 */
    public Map<String, Object> generateTemplate(Long userId, TemplateGenReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        String kind = StrUtil.blankToDefault(req == null ? null : req.kind(), "quick_reply");
        String lang = StrUtil.blankToDefault(req == null ? null : req.targetLang(),
                StrUtil.blankToDefault(cfg.getDefaultLanguage(), "English"));
        String prompt = StrUtil.trimToEmpty(req == null ? null : req.prompt());
        String curSubj = StrUtil.trimToEmpty(req == null ? null : req.subject());
        String curBody = StrUtil.trimToEmpty(req == null ? null : req.content());
        String mode = StrUtil.blankToDefault(req == null ? null : req.mode(), "generate");

        StringBuilder sys = new StringBuilder();
        String usr;

        if ("quick_reply".equalsIgnoreCase(kind)) {
            if (StrUtil.isBlank(prompt)) {
                throw exception(AI_LLM_FAIL, "请先输入快捷回复的用途或标题关键词");
            }
            sys.append("你是资深外贸 B2B 业务专家。根据业务员提供的场景描述，生成一条可在 WhatsApp / 社媒聊天中一键插入的高频「快捷回复」。\n")
                    .append("要求：\n")
                    .append("1. title 用简体中文写简短清晰的快捷回复标题（不超过 18 字）。\n")
                    .append("2. content 用地道自然的 ").append(lang).append(" 撰写，开头自然使用 {name} 作为客户称呼占位符，控制在 2~4 句，适合手机阅读。\n")
                    .append("3. 严禁编造企业资料中没有的具体价格和认证；严格只输出 JSON：{\"title\":\"...\",\"content\":\"...\"}。\n");
            appendTenantKnowledge(sys, cfg, userId, prompt);
            usr = "场景 / 标题提示：" + prompt;
        } else if ("mail_template".equalsIgnoreCase(kind)) {
            if (StrUtil.isBlank(prompt)) {
                throw exception(AI_LLM_FAIL, "请先输入邮件模板的场景或名称");
            }
            sys.append("你是资深外贸 B2B 邮件营销顾问。根据提供的场景，生成一份专业得体的外贸邮件模板。\n")
                    .append("要求：\n")
                    .append("1. name 用简体中文写简短模板名称（不超过 20 字）。\n")
                    .append("2. subject 用地道 ").append(lang).append(" 撰写高打开率的邮件标题（可按需带 {company} 变量，避免全大写或垃圾邮件敏感词）。\n")
                    .append("3. html 用干净简洁的 HTML 段落（仅用 <p>、<ul>、<li>、<strong> 标签，不写 <html>/<body> 外壳），正文使用 ").append(lang)
                    .append("，自然融入 {name}（客户称呼）与 {company}（客户公司）占位变量。\n")
                    .append("4. 严禁编造未提供的具体价格；严格只输出 JSON：{\"name\":\"...\",\"subject\":\"...\",\"html\":\"...\"}。\n");
            appendTenantKnowledge(sys, cfg, userId, prompt);
            usr = "分类：" + StrUtil.nullToEmpty(req.category()) + "\n场景要求：" + prompt;
        } else {
            // mail_batch：开发信生成 或 防垃圾箱降重优化
            boolean antispam = "antispam".equalsIgnoreCase(mode) && StrUtil.isNotBlank(curBody);
            if (!antispam && StrUtil.isAllBlank(prompt, curSubj, curBody)) {
                throw exception(AI_LLM_FAIL, "请输入开发信主题/正文草稿，或填写一句群发场景说明");
            }
            if (antispam) {
                sys.append("你是外贸海外邮件投递与防垃圾箱（Anti-Spam）专家。请对用户当前的群发邮件标题与正文进行「防进垃圾箱同义改写优化」。\n")
                        .append("要求：\n")
                        .append("1. 剔除容易触发 Gmail/Outlook 垃圾邮件过滤的高危营销词（如 FREE, 100% Guarantee, Act Now, Lowest Price, $$$, Click Here、连续感叹号或全大写词）。\n")
                        .append("2. 改为自然一对一商务沟通口吻，完整保留原有的 {name}、{company} 等变量占位符与核心业务事实。\n")
                        .append("3. 保持原语种（默认 ").append(lang).append("），严格只输出 JSON：{\"subject\":\"...\",\"content\":\"...\"}。\n");
                usr = "原主题：" + curSubj + "\n\n原正文：\n" + StrUtil.maxLength(curBody, 3000)
                        + (StrUtil.isNotBlank(prompt) ? "\n\n补充要求：" + prompt : "");
            } else {
                sys.append("你是资深外贸 B2B 开发信专家。请根据场景要求撰写一封高打开率、低垃圾箱率的海外客户群发开发信（纯文本格式）。\n")
                        .append("要求：\n")
                        .append("1. 使用地道 ").append(lang).append("，自然带入 {name}（客户称呼）和 {company}（客户公司）变量。\n")
                        .append("2. 篇幅精炼（120 词以内），痛点切入 + 我方核心优势 + 轻量低门槛行动号召（如索取样品/目录），避免生硬推销词和感叹号堆砌。\n")
                        .append("3. 严格只输出 JSON：{\"subject\":\"...\",\"content\":\"...\"}。\n");
                appendTenantKnowledge(sys, cfg, userId, prompt + " " + curSubj + " " + curBody);
                usr = "开发信场景要求：" + StrUtil.blankToDefault(prompt, curSubj)
                        + (StrUtil.isNotBlank(curBody) ? "\n参考草稿：\n" + StrUtil.maxLength(curBody, 2000) : "");
            }
        }

        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys.toString()), LlmClient.Message.user(usr)), 0.4);
            channelAiUsageService.consume("mail", 0L, userId, r.promptTokens() + r.completionTokens(), "AI模板与群发生成");
            JsonNode j = parseJsonObject(r.content());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("title", jText(j, "title"));
            out.put("name", jText(j, "name"));
            out.put("subject", jText(j, "subject"));
            out.put("content", jText(j, "content"));
            out.put("html", jText(j, "html"));
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 7. P2 企业/个人云盘资料适用摘要生成：自动提取文档前段内容或结合文件名生成「内容摘要 + 发送时机」 */
    public Map<String, Object> summarizeCloudFile(Long userId, CloudSummaryReq req) {
        ChannelAiConfigDO cfg = requireConfigured();
        String fileName = req == null ? "" : StrUtil.trimToEmpty(req.fileName());
        String snippet = "";
        if (req != null && req.fileId() != null) {
            ChannelCloudFileDO f = channelCloudFileService.get(userId, req.fileId());
            if (StrUtil.isBlank(fileName)) {
                fileName = StrUtil.nullToEmpty(f.getName());
            }
            String ext = StrUtil.blankToDefault(FileUtil.extName(fileName), "").toLowerCase(Locale.ROOT);
            if (!Boolean.TRUE.equals(f.getFolder()) && TEXT_DOC_EXTS.contains(ext)) {
                try {
                    byte[] bytes = channelCloudFileService.content(f);
                    if (bytes != null && bytes.length > 0 && bytes.length <= 15 * 1024 * 1024) {
                        Tika tika = new Tika();
                        tika.setMaxStringLength(3000);
                        snippet = StrUtil.maxLength(
                                StrUtil.nullToEmpty(tika.parseToString(new ByteArrayInputStream(bytes))).replaceAll("\\s+", " ").trim(),
                                1800);
                    }
                } catch (Exception e) {
                    log.debug("[summarizeCloudFile][提取文件({})正文预览跳过，按文件名推断] {}", f.getId(), e.getMessage());
                }
            }
        }
        if (StrUtil.isBlank(fileName)) {
            throw exception(AI_LLM_FAIL, "缺少文件名称");
        }

        StringBuilder sys = new StringBuilder();
        sys.append("你是外贸企业资料管理员。请根据云盘文件的文件名和提取到的正文片段，用简体中文写一句「资料内容与适用发送场景」描述（40~110 字以内）。\n")
                .append("这段描述将直接用于指导 AI 数字员工和业务员判断：**客户问什么问题时应该把这个文件发给客户**。\n")
                .append("示例：2026 高速吹风机英文产品目录与规格参数表，客户询问产品款式、目录画册或型号参数对比时发送。\n")
                .append("直接输出这一句纯文本描述，不要加引号、序号或任何多余解释。\n");
        appendTenantKnowledge(sys, cfg, userId, fileName + " " + snippet);

        String usr = "文件名：" + fileName + (StrUtil.isNotBlank(snippet) ? "\n\n文件正文前段摘录：\n" + snippet : "");
        try {
            LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys.toString()), LlmClient.Message.user(usr)), 0.25);
            channelAiUsageService.consume("knowledge", 0L, userId, r.promptTokens() + r.completionTokens(), "AI云盘资料摘要");
            String desc = StrUtil.maxLength(r.content().replaceAll("[\\r\\n\"“”]+", " ").trim(), 240);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("description", desc);
            return out;
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    // ==================== 内部辅助 ====================

    private ChannelAiConfigDO requireConfigured() {
        ChannelAiConfigDO cfg = channelAiService.getConfig();
        if (StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())) {
            throw exception(AI_LLM_FAIL, "公司 AI 引擎尚未配置，请联系管理员在「AI 助手」中完成接入");
        }
        return cfg;
    }

    private void appendTenantKnowledge(StringBuilder sys, ChannelAiConfigDO cfg, Long userId, String queryText) {
        ChannelAgentSettings.Company company = ChannelAgentSettings.company(cfg);
        if (StrUtil.isNotBlank(company.getName()) || StrUtil.isNotBlank(company.getIntro())) {
            sys.append("\n## 我方企业背景\n");
            if (StrUtil.isNotBlank(company.getName())) {
                sys.append("企业名称：").append(company.getName()).append("\n");
            }
            if (StrUtil.isNotBlank(company.getIndustry())) {
                sys.append("主营行业：").append(company.getIndustry()).append("\n");
            }
            if (StrUtil.isNotBlank(company.getIntro())) {
                sys.append(StrUtil.maxLength(company.getIntro(), 800)).append("\n");
            }
        }
        if (StrUtil.isNotBlank(cfg.getSalesStyle())) {
            sys.append("\n## 本厂销冠话术风格\n").append(StrUtil.maxLength(cfg.getSalesStyle(), 1200)).append("\n");
        }
        List<ChannelAiKnowledgeDO> all = userId != null
                ? new ArrayList<>(channelAiKnowledgeMapper.selectEnabledFor(userId))
                : new ArrayList<>(channelAiKnowledgeMapper.selectEnabled().stream()
                        .filter(k -> !ChannelAiKnowledgeDO.SCOPE_PERSONAL.equals(k.getScope()))
                        .toList());
        AiPromptBuilder.MemoryPick memPick = AiPromptBuilder.pickMemories(all);
        if (StrUtil.isNotBlank(memPick.prompt())) {
            sys.append("\n## 全局红线与长期记忆（必须严格遵守）\n").append(memPick.prompt()).append("\n");
        }
        String picked = AiPromptBuilder.pickKnowledge(all, queryText, null, memPick.injectedIds());
        if (StrUtil.isNotBlank(picked)) {
            sys.append("\n## 相关企业与产品知识库\n").append(picked).append("\n");
        }
        String cases = channelAiCaseService.promptBlock(queryText, null);
        if (StrUtil.isNotBlank(cases)) {
            sys.append(cases);
        }
    }

    private List<String> loadContext(Long conversationId, Long mailId, Long customerId, int limit) {
        List<String> out = new ArrayList<>();
        if (conversationId != null) {
            List<ChannelWaMessageDO> msgs = channelWaMessageMapper.selectList(new LambdaQueryWrapperX<ChannelWaMessageDO>()
                    .eq(ChannelWaMessageDO::getConversationId, conversationId)
                    .orderByDesc(ChannelWaMessageDO::getId)
                    .last("LIMIT " + Math.max(4, limit)));
            Collections.reverse(msgs);
            for (ChannelWaMessageDO m : msgs) {
                if (StrUtil.isNotBlank(m.getTextBody())) {
                    String ts = m.getMessageTime() == null ? "" : m.getMessageTime().format(DAY_TIME) + " ";
                    out.add("[" + ts + (m.getDirection() == ChannelWaMessageDO.DIRECTION_IN ? "买家" : "我方") + "] "
                            + StrUtil.maxLength(m.getTextBody().trim(), 360));
                }
            }
            return out;
        }
        if (mailId != null) {
            ChannelMailMessageDO cur = channelMailMessageMapper.selectById(mailId);
            if (cur != null) {
                List<ChannelMailMessageDO> list = StrUtil.isNotBlank(cur.getThreadKey())
                        ? channelMailMessageMapper.selectList(new LambdaQueryWrapperX<ChannelMailMessageDO>()
                        .eq(ChannelMailMessageDO::getThreadKey, cur.getThreadKey())
                        .orderByDesc(ChannelMailMessageDO::getId).last("LIMIT 6"))
                        : new ArrayList<>(List.of(cur));
                Collections.reverse(list);
                for (ChannelMailMessageDO m : list) {
                    String ts = m.getSentTime() == null ? "" : m.getSentTime().format(DAY_TIME) + " ";
                    out.add("[" + ts + (m.getDirection() == ChannelMailMessageDO.DIRECTION_IN ? "买家邮件" : "我方邮件") + "] "
                            + StrUtil.nullToEmpty(m.getSubject()) + " — "
                            + HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), 420));
                }
                return out;
            }
        }
        if (customerId != null) {
            for (ChannelWaConversationDO conv : channelWaConversationMapper.selectList(new LambdaQueryWrapperX<ChannelWaConversationDO>()
                    .eq(ChannelWaConversationDO::getCustomerId, customerId).last("LIMIT 2"))) {
                List<ChannelWaMessageDO> msgs = channelWaMessageMapper.selectList(new LambdaQueryWrapperX<ChannelWaMessageDO>()
                        .eq(ChannelWaMessageDO::getConversationId, conv.getId())
                        .orderByDesc(ChannelWaMessageDO::getId).last("LIMIT " + Math.max(4, limit / 2)));
                Collections.reverse(msgs);
                for (ChannelWaMessageDO m : msgs) {
                    if (StrUtil.isNotBlank(m.getTextBody())) {
                        String ts = m.getMessageTime() == null ? "" : m.getMessageTime().format(DAY_TIME) + " ";
                        out.add("[" + ts + "IM " + (m.getDirection() == ChannelWaMessageDO.DIRECTION_IN ? "买家" : "我方") + "] "
                                + StrUtil.maxLength(m.getTextBody().trim(), 320));
                    }
                }
            }
            List<ChannelMailMessageDO> mails = channelMailMessageMapper.selectList(new LambdaQueryWrapperX<ChannelMailMessageDO>()
                    .eq(ChannelMailMessageDO::getCustomerId, customerId)
                    .ne(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_DRAFT)
                    .orderByDesc(ChannelMailMessageDO::getId).last("LIMIT " + Math.max(4, limit / 2)));
            Collections.reverse(mails);
            for (ChannelMailMessageDO m : mails) {
                String ts = m.getSentTime() == null ? "" : m.getSentTime().format(DAY_TIME) + " ";
                out.add("[" + ts + "邮件 " + (m.getDirection() == ChannelMailMessageDO.DIRECTION_IN ? "买家" : "我方") + "] "
                        + StrUtil.nullToEmpty(m.getSubject()) + " — "
                        + HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), 320));
            }
        }
        return out;
    }

    private static JsonNode parseJsonObject(String raw) {
        String s = StrUtil.nullToEmpty(raw);
        int i = s.indexOf('{');
        int j = s.lastIndexOf('}');
        if (i >= 0 && j > i) {
            try {
                return JSON.readTree(s.substring(i, j + 1));
            } catch (Exception ignored) {
                // fallback empty object
            }
        }
        return JSON.createObjectNode();
    }

    private static String jText(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? "" : v.asText("").trim();
    }

}
