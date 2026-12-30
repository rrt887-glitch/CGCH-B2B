package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiSalesPolicyDefaults.SalesRule;
import lombok.Builder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外贸工厂业务员 V2.0 销售策略与 CRM 硬护栏引擎（纯函数确定性引擎，可直接针对 14 项上线验收做单测）：
 * 1. 回复前判定（拒联 R24 熔断 / 客户正忙 R12 简短收尾 / 纯致谢不打扰 vs “好/OK”上下文承接发资料）
 * 2. 按销售阶段 + 客户意图 + 已知/未知画像动态召回最相关的 1~2 条已启用规则（不整包灌入）
 * 3. 授权单价 × 数量确定性核算（区分货值与运费）及失效/无授权价格拦截
 * 4. 生成后出站安全校验（拦截未替换 {占位符}、擦除内部规则编号/页码泄露、拦截无依据虚构报价、认可样品阶段封顶升单跟进）
 */
public final class SalesRuleEngine {

    private SalesRuleEngine() {
    }

    public enum PreAction {
        /** 正常生成回复 */
        REPLY,
        /** 单纯致谢 / 表情 / 结束语且无待履约事项，静默不打扰 */
        SILENT_NO_REPLY,
        /** 明确拒绝联系 / 退订（R24）：停止营销回复，交由系统拉黑并撤销触达与唤醒任务 */
        OPT_OUT
    }

    @Builder
    public record CustomerContext(
            String customerName,
            String companyName,
            String countryCode,
            Integer stage,
            String sourceLabel,
            String formSource,
            String demandProduct,
            String natureName,
            List<String> tagNames,
            String remark,
            String latestOrderStatus,
            boolean hasUploadedDrawingOrFile,
            String lastOutboundText,
            boolean quoteEnabled,
            boolean hasSendableCatalog,
            String knowledgeText
    ) {
    }

    public record VerifiedQuote(
            BigDecimal unitPrice,
            String currency,
            long quantity,
            String unit,
            BigDecimal totalAmount,
            String freightNote,
            String summary
    ) {
    }

    public record Evaluation(
            PreAction preAction,
            List<SalesRule> matchedRules,
            String primaryRuleCode,
            VerifiedQuote verifiedQuote,
            boolean asksPrice,
            boolean hasVerifiedPriceEvidence,
            boolean busySignoffOnly,
            boolean affirmativeContinuation,
            Integer suggestedNextStage,
            String knownFactsBlock,
            String matchedRulesBlock,
            String evidenceSummary
    ) {
    }

    public record OutboundCheck(
            boolean blocked,
            String handoffType,
            String blockReason,
            String cleanedContent,
            Integer safeSuggestedStage
    ) {
    }

    // ==================== 意图与信号正则 ====================

    private static final Pattern OPT_OUT_PATTERN = Pattern.compile(
            "(?i)(\\bunsubscribe\\b|\\bopt[- ]?out\\b|stop\\s+(?:contacting|messaging|emailing|sending)|"
                    + "do\\s*n[o']?t\\s+(?:contact|message|email|text)\\s+me|remove\\s+me\\s+from|"
                    + "leave\\s+me\\s+alone|never\\s+contact\\s+me|"
                    + "不要再(?:联系|发|给我发|推销|打扰)|别再(?:联系|发|打扰)|停止联系|请勿再联系|退订|取消订阅)");

    private static final Pattern BUSY_PATTERN = Pattern.compile(
            "(?i)(\\bi['’]?m\\s+driving\\b|\\bdriving\\s+(?:now|right\\s+now)\\b|\\bin\\s+a\\s+meeting\\b|"
                    + "\\bbusy\\s+(?:now|right\\s+now)\\b|talk\\s+to\\s+you\\s+later|call\\s+me\\s+later|"
                    + "正在开车|我在开车|开车中|在开会|正在开会|现在有点忙|正忙|忙完再聊|不方便接|稍后联系)");

    private static final Pattern SHORT_AFFIRMATIVE = Pattern.compile(
            "(?i)^\\s*(?:ok|okay|sure|yes|yep|yeah|yes\\s+please|go\\s+ahead|send\\s+it|please\\s+send|"
                    + "好|好的|好呀|行|可以|发吧|发来看看|发我看看|麻烦发一下)"
                    + "(?:[,，.\\s]+(?:thanks|thank\\s+you|thx|please|谢谢|多谢|麻烦了))?[.!。！~～\\s]*$");

    private static final String CLOSING_EMOJI_SEQ = "(?:👍|🙏|🤝|👌|❤️|❤|😊)";
    private static final Pattern PURE_CLOSING_THANKS = Pattern.compile(
            "(?i)^\\s*(?:(?:thanks|thank\\s+you|thx|ty|many\\s+thanks|got\\s+it(?:[,，\\s]+thanks)?|noted(?:[,，\\s]+thanks)?|"
                    + "谢谢|多谢|感谢|收到[,，\\s]*谢谢)(?:[\\s.!。！~～,，]|" + CLOSING_EMOJI_SEQ + ")*|"
                    + CLOSING_EMOJI_SEQ + "(?:[\\s.!。！~～]|" + CLOSING_EMOJI_SEQ + ")*)\\s*$");

    private static final Pattern OUTBOUND_OFFER_HINT = Pattern.compile(
            "(?i)(catalog|catalogue|brochure|pdf|spec|datasheet|price\\s*list|send\\s+you|share\\s+with\\s+you|"
                    + "can\\s+i\\s+send|shall\\s+i\\s+send|would\\s+you\\s+like\\s+me\\s+to|"
                    + "目录|画册|资料|规格书|参数表|报价单|发给您|发您|需要我发|可以发您)");

    private static final Pattern ASKS_CATALOG = Pattern.compile(
            "(?i)(\\bcatalog(?:ue)?\\b|\\bbrochure\\b|\\bpdf\\b|\\bdatasheet\\b|\\bspec\\s*sheet\\b|"
                    + "产品目录|产品画册|电子目录|发份资料|规格书|选型手册)");

    private static final Pattern ASKS_PRICE = Pattern.compile(
            "(?i)(\\bprice\\b|\\bquote\\b|\\bquotation\\b|how\\s+much|\\bunit\\s+cost\\b|\\bfob\\b|\\bcif\\b|\\bexw\\b|"
                    + "报价|多少钱|单价|什么价|价格多少|核价|总价)");

    private static final Pattern PRICE_TOO_HIGH = Pattern.compile(
            "(?i)(too\\s+expensive|price\\s+is\\s+(?:too\\s+)?high|cheaper\\s+quote|lower\\s+price|other\\s+supplier.*cheaper|"
                    + "太贵|价格偏高|价格有点高|比别家贵|别人的报价更低|能便宜点)");

    private static final Pattern BELOW_MOQ = Pattern.compile(
            "(?i)(below\\s+moq|lower\\s+moq|less\\s+than\\s+moq|small\\s+trial|smaller\\s+quantity|"
                    + "低于起订量|少于起订量|起订量太高|先拿小批量|少量试单|能不能少订)");

    private static final Pattern FIRST_IMPORT = Pattern.compile(
            "(?i)(first\\s+time\\s+import|never\\s+imported|how\\s+does\\s+customs|import\\s+process|"
                    + "首次进口|第一次进口|没进口过|不太懂清关|怎么付外汇)");

    private static final Pattern FREIGHT_FOLLOW = Pattern.compile(
            "(?i)(shipping\\s+cost|freight\\s+is\\s+high|cheaper\\s+shipping|sea\\s+freight|"
                    + "运费偏高|运费太贵|换种运输|海运费用)");

    private static final Pattern SAMPLE_ISSUE_HINT = Pattern.compile(
            "(?i)(\\bnot\\s+(?:good|ok|okay|approved|satisfied|working|acceptable)\\b|"
                    + "\\bdid\\s*n[o']?t\\s+pass\\b|\\bfailed\\b|\\bdefect(?:ive)?\\b|\\bbroken\\b|\\bdamaged\\b|\\bproblem\\b|\\bissue\\b|"
                    + "不(?:满意|合格|合适|行|通过)|没通过|有问题|故障|损坏|不良|瑕疵)");

    private static final Pattern SAMPLE_APPROVED = Pattern.compile(
            "(?i)(samples?\\b[^.\\n!?]{0,48}\\b(?:is\\s+good|are\\s+good|works?\\s+(?:well|great)|passed|approved|looks?\\s+(?:good|great)|meets?\\s+our)|"
                    + "(?:satisfied|happy|pleased)\\s+with\\s+(?:the\\s+)?samples?|"
                    + "样品[^，。！？\\n]{0,18}(?:没问题|通过|满意|认可|合格|确认了|确认通过|很棒)|试装合适)");

    private static boolean isSampleApproved(String msg) {
        return StrUtil.isNotBlank(msg)
                && !SAMPLE_ISSUE_HINT.matcher(msg).find()
                && SAMPLE_APPROVED.matcher(msg).find();
    }

    private static final Pattern SAMPLE_FEEDBACK = Pattern.compile(
            "(?i)(received\\s+the\\s+sample|tested\\s+the\\s+sample|sample\\s+arrived|"
                    + "样品收到了|试装了|样品已签收)");

    private static final Pattern ASKS_SAMPLE = Pattern.compile(
            "(?i)(\\bsample\\b|trial\\s+unit|test\\s+piece|寄样|拿样|样品|先试用)");

    private static final Pattern ASKS_ORDER_STATUS = Pattern.compile(
            "(?i)(order\\s+status|when\\s+will.*ship|tracking\\s+number|production\\s+progress|delivery\\s+status|"
                    + "订单进度|发货了吗|什么时候出货|生产进度|物流单号)");

    private static final Pattern REORDER_PATTERN = Pattern.compile(
            "(?i)(\\breorder\\b|repeat\\s+order|restock|same\\s+as\\s+last\\s+order|"
                    + "补货|返单|复购|再订一批|按上次的规格)");

    private static final Pattern MOLD_PATTERN = Pattern.compile(
            "(?i)(mold\\s+(?:fee|cost|charge)|mould\\s+cost|tooling\\s+cost|open\\s+a\\s+new\\s+mold|"
                    + "模具费|开模费|不想开模|现有模具)");

    private static final Pattern FACTORY_VISIT = Pattern.compile(
            "(?i)(visit\\s+(?:your\\s+)?factory|factory\\s+tour|factory\\s+audit|see\\s+your\\s+production|"
                    + "看厂|参观工厂|验厂|看看车间|生产能力)");

    private static final Pattern INSTALL_RISK = Pattern.compile(
            "(?i)(install(?:ation)?\\s+space|will\\s+it\\s+fit|mounting\\s+risk|"
                    + "安装空间|装不下|安装风险|预留空间|怎么安装)");

    private static final Pattern DRAWING_PATTERN = Pattern.compile(
            "(?i)(\\bdrawing\\b|\\bcad\\b|\\bblueprint\\b|\\bstep\\s+file\\b|图纸|工程图|设计图)");

    private static final Pattern DEADLINE_PATTERN = Pattern.compile(
            "(?i)(deadline|project\\s+starts|need\\s+(?:it|them)\\s+by|arrive\\s+before|"
                    + "项目工期|最晚到货|几号前到|交货期赶)");

    private static final Pattern MODEL_NARROWING = Pattern.compile(
            "(?i)(too\\s+many\\s+models|which\\s+(?:one|model).*recommend|difference\\s+between|"
                    + "型号太多|推荐哪款|选哪一款|哪几款合适)");

    private static final Pattern KNOWN_USAGE_HINT = Pattern.compile(
            "(?i)(自用|项目用|工程项目|转售|批发|分销|门店|电商|线上卖|亚马逊|shopify|"
                    + "own\\s+project|resell|resale|wholesale|distributor|retail\\s+store|e-?commerce|online\\s+store)");

    private static final Pattern DISTRIBUTOR_HINT = Pattern.compile(
            "(?i)(经销商|批发商|分销商|代理商|贸易商|distributor|wholesaler|dealer|reseller)");

    private static final Pattern KNOWN_CHANNEL_HINT = Pattern.compile(
            "(?i)(线上|电商|亚马逊|独立站|门店|线下|商超|工程渠道|online|amazon|shopify|retail\\s+store|offline)");

    // 报价金额提取与校验正则（注意：Java 默认 \b 仅对 ASCII 单词生效，中文量词与币种不得依赖末尾 \b；且避免将「FOB 深圳 500 件起订」中的起订量误识别为单价）
    private static final Pattern EXPIRED_PRICE_HINT = Pattern.compile(
            "(?i)(已失效|已过期|作废|待更新|expired|invalid|out\\s+of\\s+date|\\[待补充\\])");

    private static final Pattern UNIT_PRICE_PREFIX_CUR = Pattern.compile(
            "(?:USD|US\\$|EUR|RMB|CNY|\\$|€|¥)\\s*(\\d+(?:\\.\\d+)?)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_PRICE_SUFFIX_CUR = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(?:(?:美元|美金|人民币|欧元|元\\s*/)|(?:USD|EUR|RMB|CNY)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_PRICE_LABEL = Pattern.compile(
            "(?:授权单价|单价|unit\\s+price)[:：\\s]*(?:USD|US\\$|EUR|RMB|CNY|\\$|€|¥)?\\s*(\\d+(?:\\.\\d+)?)"
                    + "(?!\\s*(?:件|套|台|个|只|条|箱|pcs|pieces|pc|units|unit|sets|set)(?!\\s*/))",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern QTY_PATTERN = Pattern.compile(
            "(\\d{1,3}(?:,\\d{3})+|\\d{1,7})\\s*(?:(件|套|台|个|只|条|箱)|(pcs|pieces|pc|units|unit|sets|set)\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern FREIGHT_SEPARATE_HINT = Pattern.compile(
            "(?i)(运费另计|不含运费|运费单算|freight\\s+(?:extra|not\\s+included|excluded)|shipping\\s+(?:extra|excluded)|\\bEXW\\b|\\bFOB\\b)");

    private static final Pattern PLACEHOLDER_LEAK = Pattern.compile(
            "\\{[\\u4e00-\\u9fa5A-Za-z0-9_\\s/-]{1,30}\\}|｛[\\u4e00-\\u9fa5A-Za-z0-9_\\s/-]{1,30}｝|\\[(?:待补充|待填|填写[^\\]]{1,24})]");

    private static final Pattern INTERNAL_LEAK = Pattern.compile(
            "(?i)(\\[RULE:\\s*R\\d+\\s*]|\\[R\\d{2}\\s*]|\\b(?:11\\.20|12\\.25)\\s*P\\d+(?:[–-]\\d+)?\\b)");

    /** 剥离邮件回复末尾引用的历史邮件正文与退订页脚，避免我方邮件自带的 unsubscribe 页脚把正常回信误判为退订 */
    private static final Pattern EMAIL_QUOTE_START = Pattern.compile(
            "(?im)^(>|On .{3,160} wrote:|-{2,}\\s*Original Message|From:\\s|发件人[:：]|在 .{3,100} 写道[:：]|--\\s*$)");
    private static final Pattern OWN_UNSUB_FOOTER = Pattern.compile(
            "(?i)if\\s+you\\s+would\\s+prefer\\s+not\\s+to\\s+receive[^\\n]{0,160}unsubscribe[^\\n]{0,80}");

    public static String stripQuotedReply(String text) {
        String s = StrUtil.nullToEmpty(text);
        Matcher m = EMAIL_QUOTE_START.matcher(s);
        String own = m.find() ? s.substring(0, m.start()) : s;
        return OWN_UNSUB_FOOTER.matcher(own).replaceAll("").trim();
    }

    private static final Pattern MONEY_CLAIM_IN_REPLY = Pattern.compile(
            "(?i)(?:US\\$|\\$|USD\\s*|EUR\\s*|RMB\\s*|CNY\\s*|€|¥)\\s*\\d+(?:[,.]\\d+)?"
                    + "|\\d+(?:[,.]\\d+)?\\s*(?:(?:美元|美金|人民币|欧元)|(?:USD|EUR|RMB|CNY|dollars?)\\b)");

    // ==================== 核心评估入口 ====================

    public static Evaluation evaluate(String customerText, List<LlmClient.Message> history,
                                      CustomerContext rawCtx, List<SalesRule> allRules) {
        CustomerContext ctx = rawCtx != null ? rawCtx : CustomerContext.builder().build();
        String msg = stripQuotedReply(customerText);
        // 若邮件去掉主题前缀后还有正文，用纯本次正文做短句匹配（如“好 / Thanks”），同时保留完整 own 文本做意图与报价识别
        String bodyOnlyMsg = msg.replaceFirst("(?s)^主题：[^\\n]*\\n+", "").trim();
        String shortMatchMsg = StrUtil.isNotBlank(bodyOnlyMsg) ? bodyOnlyMsg : msg;
        List<SalesRule> enabledRules = (allRules == null ? ChannelAiSalesPolicyDefaults.defaultRules() : allRules)
                .stream().filter(r -> r != null && r.isRuleEnabled()).toList();
        Map<String, SalesRule> byId = new LinkedHashMap<>();
        for (SalesRule r : enabledRules) {
            if (StrUtil.isNotBlank(r.getId())) {
                byId.put(r.getId().trim().toUpperCase(Locale.ROOT), r);
            }
        }

        // 1. 明确拒联 / 退订（R24，属于平台硬性合规红线，始终拦截）：只检查买家本轮自写内容，不误判历史引用页脚
        if (OPT_OUT_PATTERN.matcher(shortMatchMsg).find()) {
            SalesRule r24 = byId.get("R24");
            List<SalesRule> picked = r24 == null ? List.of() : List.of(r24);
            return new Evaluation(PreAction.OPT_OUT, picked, "R24", null,
                    false, false, false, false, null,
                    "", "", "客户明确要求停止联系（命中 R24），已停止生成营销消息并撤销后续营销/触达/唤醒任务");
        }

        // 2. 客户忙 / 开车（R12）
        boolean busy = BUSY_PATTERN.matcher(shortMatchMsg).find();
        if (busy) {
            SalesRule r12 = byId.get("R12");
            List<SalesRule> picked = r12 == null ? List.of() : List.of(r12);
            String block = buildMatchedRulesBlock(picked, true, false, null);
            return new Evaluation(PreAction.REPLY, picked, r12 == null ? null : "R12", null,
                    false, false, true, false, null,
                    buildKnownFactsBlock(ctx, history, false), block,
                    "客户表示当前正忙/不便（命中 R12），简短收尾不追问不推销");
        }

        // 3. 上下文“好 / OK”承接 vs 单纯致谢静默
        String lastOut = StrUtil.blankToDefault(ctx.lastOutboundText(), findLastAssistantText(history));
        boolean prevOfferedMaterial = StrUtil.isNotBlank(lastOut) && OUTBOUND_OFFER_HINT.matcher(lastOut).find();
        boolean shortAff = SHORT_AFFIRMATIVE.matcher(shortMatchMsg).matches();
        boolean affirmativeContinuation = shortAff && prevOfferedMaterial;
        if (!affirmativeContinuation && PURE_CLOSING_THANKS.matcher(shortMatchMsg).matches() && !prevOfferedMaterial) {
            return new Evaluation(PreAction.SILENT_NO_REPLY, List.of(), "R07", null,
                    false, false, false, false, null,
                    "", "", "客户发送单纯致谢/表情且无待办资料请求，静默不打扰");
        }

        // 4. 报价依据与确定性金额核算
        boolean asksPrice = ASKS_PRICE.matcher(msg).find();
        VerifiedQuote verifiedQuote = computeVerifiedQuote(msg, ctx.knowledgeText(), ctx.quoteEnabled());
        boolean hasPriceEvidence = hasAuthorizedValidPrice(ctx.knowledgeText());

        // 5. 动态匹配最相关的 1~2 条规则
        List<String> matchedIds = pickBestRuleIds(msg, history, ctx, affirmativeContinuation, asksPrice, verifiedQuote, hasPriceEvidence);
        List<SalesRule> matchedRules = new ArrayList<>();
        for (String id : matchedIds) {
            SalesRule r = byId.get(id);
            if (r != null && !matchedRules.contains(r)) {
                matchedRules.add(r);
            }
            if (matchedRules.size() >= 2) {
                break;
            }
        }
        String primaryCode = matchedRules.isEmpty() ? null : matchedRules.get(0).getId();

        // 6. 阶段推进建议（R21 认可样品封顶在阶段 5 升单跟进，严禁直接记为阶段 6 已成交）
        Integer suggestedStage = computeSafeStageSuggestion(msg, ctx.stage(), primaryCode);

        String knownFacts = buildKnownFactsBlock(ctx, history, affirmativeContinuation);
        String rulesBlock = buildMatchedRulesBlock(matchedRules, false, affirmativeContinuation, verifiedQuote);
        String evidence = buildEvidenceSummary(primaryCode, verifiedQuote, asksPrice, hasPriceEvidence, ctx, suggestedStage);

        return new Evaluation(PreAction.REPLY, matchedRules, primaryCode, verifiedQuote,
                asksPrice, hasPriceEvidence, false, affirmativeContinuation, suggestedStage,
                knownFacts, rulesBlock, evidence);
    }

    private static List<String> pickBestRuleIds(String msg, List<LlmClient.Message> history, CustomerContext ctx,
                                                boolean affirmativeContinuation, boolean asksPrice,
                                                VerifiedQuote verifiedQuote, boolean hasPriceEvidence) {
        List<String> ids = new ArrayList<>();
        int stage = ctx.stage() == null ? 1 : ctx.stage();
        String profileCorpus = String.join(" ",
                StrUtil.nullToEmpty(ctx.remark()),
                StrUtil.nullToEmpty(ctx.formSource()),
                StrUtil.nullToEmpty(ctx.natureName()),
                ctx.tagNames() == null ? "" : String.join(" ", ctx.tagNames()),
                flattenHistoryText(history));

        if (affirmativeContinuation || ASKS_CATALOG.matcher(msg).find()) {
            ids.add("R07");
        }
        if (REORDER_PATTERN.matcher(msg).find() || stage == 7) {
            ids.add("R23");
        }
        if (ASKS_ORDER_STATUS.matcher(msg).find() || (stage == 6 && StrUtil.isNotBlank(ctx.latestOrderStatus()))) {
            ids.add("R22");
        }
        if (isSampleApproved(msg)) {
            ids.add("R21");
        } else if (SAMPLE_FEEDBACK.matcher(msg).find() || stage == 4) {
            ids.add("R20");
        } else if (ASKS_SAMPLE.matcher(msg).find()) {
            ids.add("R19");
        }

        if (PRICE_TOO_HIGH.matcher(msg).find()) {
            ids.add("R15");
        }
        if (BELOW_MOQ.matcher(msg).find()) {
            ids.add("R16");
        }
        if (FIRST_IMPORT.matcher(msg).find()) {
            ids.add("R17");
        }
        if (FREIGHT_FOLLOW.matcher(msg).find() && stage >= 3) {
            ids.add("R18");
        }
        if (asksPrice) {
            if (ctx.quoteEnabled() && (verifiedQuote != null || hasPriceEvidence)) {
                ids.add("R13");
            } else {
                ids.add("R14");
            }
        }

        if (MOLD_PATTERN.matcher(msg).find()) {
            ids.add("R10");
        }
        if (FACTORY_VISIT.matcher(msg).find()) {
            ids.add("R11");
        }
        if (INSTALL_RISK.matcher(msg).find()) {
            ids.add("R09");
        }
        if (MODEL_NARROWING.matcher(msg).find()) {
            ids.add("R08");
        }
        if ((DRAWING_PATTERN.matcher(msg).find() || DRAWING_PATTERN.matcher(StrUtil.nullToEmpty(ctx.remark())).find())
                && !ctx.hasUploadedDrawingOrFile()) {
            ids.add("R03");
        }
        if (DEADLINE_PATTERN.matcher(msg).find()) {
            ids.add("R06");
        }

        if (ids.isEmpty()) {
            boolean usageKnown = KNOWN_USAGE_HINT.matcher(profileCorpus + " " + msg).find();
            boolean isDistributor = DISTRIBUTOR_HINT.matcher(profileCorpus + " " + msg).find();
            boolean channelKnown = KNOWN_CHANNEL_HINT.matcher(profileCorpus + " " + msg).find();
            boolean hasQuestion = msg.contains("?") || msg.contains("？") || msg.length() > 24;
            int turnCount = history == null ? 1 : (int) history.stream().filter(m -> "assistant".equals(m.role())).count();

            if (isDistributor && !channelKnown) {
                ids.add("R04");
            } else if (usageKnown) {
                ids.add("R05");
            } else if (turnCount == 0 && (StrUtil.isNotBlank(ctx.sourceLabel()) || StrUtil.isNotBlank(ctx.formSource()))
                    && StrUtil.isNotBlank(ctx.demandProduct()) && !hasQuestion) {
                ids.add("R01");
            } else {
                ids.add("R02");
            }
        }
        return ids;
    }

    // ==================== 确定性报价核算（R13 / 验收 #06 & #07） ====================

    public static boolean hasAuthorizedValidPrice(String knowledgeText) {
        if (StrUtil.isBlank(knowledgeText)) {
            return false;
        }
        for (String line : knowledgeText.split("\\r?\\n")) {
            if (EXPIRED_PRICE_HINT.matcher(line).find()) {
                continue;
            }
            if (extractUnitPriceFromLine(line) != null) {
                return true;
            }
        }
        return false;
    }

    public static VerifiedQuote computeVerifiedQuote(String customerMsg, String knowledgeText, boolean quoteEnabled) {
        if (!quoteEnabled || StrUtil.isBlank(customerMsg) || StrUtil.isBlank(knowledgeText)) {
            return null;
        }
        Matcher qm = QTY_PATTERN.matcher(customerMsg);
        if (!qm.find()) {
            return null;
        }
        long qty;
        try {
            qty = Long.parseLong(qm.group(1).replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
        if (qty <= 0) {
            return null;
        }
        String unit = StrUtil.firstNonBlank(qm.group(2), qm.group(3), "pcs");

        BigDecimal unitPrice = null;
        String currency = "USD";
        boolean freightSeparate = FREIGHT_SEPARATE_HINT.matcher(customerMsg).find()
                || FREIGHT_SEPARATE_HINT.matcher(knowledgeText).find();

        for (String line : knowledgeText.split("\\r?\\n")) {
            if (EXPIRED_PRICE_HINT.matcher(line).find()) {
                continue;
            }
            BigDecimal found = extractUnitPriceFromLine(line);
            if (found != null && found.compareTo(BigDecimal.ZERO) > 0) {
                unitPrice = found;
                if (line.contains("¥") || line.contains("RMB") || line.contains("人民币")) {
                    currency = "RMB";
                } else if (line.contains("EUR") || line.contains("€")) {
                    currency = "EUR";
                }
                break;
            }
        }
        if (unitPrice == null) {
            return null;
        }

        BigDecimal total = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
        String fmtUnit = formatMoney(unitPrice);
        String fmtTotal = formatMoney(total);
        String curLabel = "USD".equals(currency) ? "美元 (USD)" : currency;
        String freightNote = freightSeparate ? "运费另计（货值与到门运费分开核算，切勿混同）" : "请按资料写明贸易条款与费用范围";
        String summary = String.format("已核实报价核算：数量 %s %s × 授权单价 %s %s = 货值合计 %s %s；%s",
                formatInt(qty), unit, fmtUnit, curLabel, fmtTotal, curLabel, freightNote);
        return new VerifiedQuote(unitPrice, currency, qty, unit, total, freightNote, summary);
    }

    private static BigDecimal extractUnitPriceFromLine(String line) {
        if (StrUtil.isBlank(line)) {
            return null;
        }
        for (Pattern p : List.of(UNIT_PRICE_LABEL, UNIT_PRICE_PREFIX_CUR, UNIT_PRICE_SUFFIX_CUR)) {
            Matcher m = p.matcher(line);
            if (m.find()) {
                try {
                    return new BigDecimal(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    private static String formatMoney(BigDecimal val) {
        BigDecimal stripped = val.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            return new DecimalFormat("#,##0").format(val);
        }
        return new DecimalFormat("#,##0.00").format(val);
    }

    private static String formatInt(long val) {
        return new DecimalFormat("#,##0").format(val);
    }

    // ==================== 生成后出站安全硬护栏（验收 #06, #07, #12, #14） ====================

    public static OutboundCheck validateOutbound(String rawReply, Evaluation eval, CustomerContext rawCtx) {
        return validateOutbound(rawReply, eval, rawCtx, false);
    }

    public static OutboundCheck validateOutbound(String rawReply, Evaluation eval, CustomerContext rawCtx, boolean webQuoteProvided) {
        CustomerContext ctx = rawCtx != null ? rawCtx : CustomerContext.builder().build();
        String cleaned = StrUtil.trimToEmpty(rawReply);
        // 擦除可能意外带出的内部规则编号或复盘页码标记（客户只见干净正文）
        cleaned = INTERNAL_LEAK.matcher(cleaned).replaceAll("").replaceAll("[ \\t]{2,}", " ").trim();

        Integer safeStage = eval == null ? null : eval.suggestedNextStage();
        if (safeStage != null && safeStage >= 6) {
            // 严禁仅凭对话积极措辞或认可样品自动记为已成交（6）
            safeStage = 5;
        }

        // 1. 检查是否残留未替换的 {变量占位符}
        Matcher ph = PLACEHOLDER_LEAK.matcher(cleaned);
        if (ph.find()) {
            return new OutboundCheck(true, "missing",
                    "回复包含未核实变量占位符 " + ph.group() + "，已自动拦截转人工确认", cleaned, safeStage);
        }

        // 2. 无价格授权或报价资料缺失/已失效（且未启用公开市场参考价检索）时，拦截任何带金额的虚构报价
        if (eval != null && eval.asksPrice() && (!ctx.quoteEnabled() || (!eval.hasVerifiedPriceEvidence() && !webQuoteProvided))) {
            if (MONEY_CLAIM_IN_REPLY.matcher(cleaned).find()) {
                return new OutboundCheck(true, !ctx.quoteEnabled() ? "permission" : "missing",
                        !ctx.quoteEnabled() ? "企业未开启 AI 报价权限，已拦截报价并转人工" : "缺少有效授权报价资料（或报价已失效），已拦截虚构价格并转人工核实",
                        cleaned, safeStage);
            }
        }

        return new OutboundCheck(false, null, null, cleaned, safeStage);
    }

    private static Integer computeSafeStageSuggestion(String msg, Integer currentStage, String primaryCode) {
        int cur = currentStage == null ? 1 : currentStage;
        if ("R21".equals(primaryCode) || isSampleApproved(msg)) {
            // 客户认可样品但未实际下单：仅建议推进到 5（升单跟进），绝不记为 6（已成交）
            return cur < 5 ? 5 : cur;
        }
        return null;
    }

    // ==================== 提示词拼装块 ====================

    private static String buildKnownFactsBlock(CustomerContext ctx, List<LlmClient.Message> history, boolean affirmativeContinuation) {
        StringBuilder sb = new StringBuilder();
        if (StrUtil.isNotBlank(ctx.customerName())) {
            sb.append("- 客户称呼：").append(ctx.customerName().trim()).append("（不要每轮都叫名字）\n");
        }
        if (StrUtil.isNotBlank(ctx.companyName())) {
            sb.append("- 客户公司：").append(ctx.companyName().trim()).append("\n");
        }
        if (StrUtil.isNotBlank(ctx.countryCode())) {
            sb.append("- 国家/地区：").append(ctx.countryCode().trim()).append("\n");
        }
        if (ctx.stage() != null) {
            sb.append("- 当前销售阶段：").append(stageName(ctx.stage())).append("\n");
        }
        if (StrUtil.isNotBlank(ctx.natureName())) {
            sb.append("- 客户性质（已确认，勿重复追问身份）：").append(ctx.natureName().trim()).append("\n");
        }
        if (ctx.tagNames() != null && !ctx.tagNames().isEmpty()) {
            sb.append("- 客户标签：").append(String.join("、", ctx.tagNames())).append("\n");
        }
        String src = StrUtil.firstNonBlank(ctx.formSource(), ctx.sourceLabel());
        if (StrUtil.isNotBlank(src)) {
            sb.append("- 真实询盘来源：").append(src.trim()).append("\n");
        }
        if (StrUtil.isNotBlank(ctx.demandProduct())) {
            sb.append("- 已记录意向产品：").append(ctx.demandProduct().trim()).append("\n");
        }
        if (ctx.hasUploadedDrawingOrFile()) {
            sb.append("- 已上传图纸/规格文件：客户在本会话已上传过图纸、规格文件或图片，严禁再次索要同一份图纸或文件！\n");
        }
        if (StrUtil.isNotBlank(ctx.latestOrderStatus())) {
            sb.append("- 已核实订单状态：").append(ctx.latestOrderStatus().trim()).append("\n");
        }
        if (StrUtil.isNotBlank(ctx.remark())) {
            sb.append("- 表单与历史备忘（凡此处已写明的用途、规格、约定，严禁重复提问）：")
                    .append(StrUtil.maxLength(ctx.remark().trim(), 450)).append("\n");
        }
        if (affirmativeContinuation) {
            String prev = StrUtil.blankToDefault(ctx.lastOutboundText(), findLastAssistantText(history));
            sb.append("- 【本轮上下文承接】客户刚才回复的肯定词是在同意接收我方上一轮提议的资料/事项（上一轮我方消息：「")
                    .append(StrUtil.maxLength(prev, 140))
                    .append("」），请立即处理并发出对应资料或说明重点，绝不能把客户的肯定答复当成结束语！\n");
        }
        if (sb.isEmpty()) {
            return "";
        }
        return "\n\n## 当前客户已确认档案与上下文（已知信息严禁重复追问；未确认推测不得当作事实）\n" + sb;
    }

    private static String buildMatchedRulesBlock(List<SalesRule> rules, boolean busyOnly,
                                                 boolean affirmativeContinuation, VerifiedQuote verifiedQuote) {
        StringBuilder sb = new StringBuilder();
        if (!rules.isEmpty()) {
            sb.append("\n\n## 本轮匹配的平台销售话术策略（仅借用其目标与思路，按客户语言自然组织，严禁照搬参考句或输出规则编号）\n");
            for (SalesRule r : rules) {
                sb.append("- 场景【").append(StrUtil.nullToEmpty(r.getScene())).append("】")
                        .append("｜本轮目标：").append(StrUtil.nullToEmpty(r.getGoal()));
                if (StrUtil.isNotBlank(r.getReference())) {
                    sb.append("｜表达思路参考（勿照抄，禁止残留大括号占位符）：").append(r.getReference());
                }
                if (StrUtil.isNotBlank(r.getGuard())) {
                    sb.append("｜硬性限制：").append(r.getGuard());
                }
                sb.append("\n");
            }
        }
        if (busyOnly) {
            sb.append("- 【强制执行】客户当前正忙（如开车/开会），本轮只用 1 句简短礼貌的话收尾（例如“好，您先忙。”或对应外语），禁止追问任何业务问题，严禁附加任何产品推销！\n");
        }
        if (verifiedQuote != null) {
            sb.append("- 【报价模块已核实金额（必须严格按此数字作答，不得自行改算或混同货值与到门价）】")
                    .append(verifiedQuote.summary()).append("\n");
        }
        return sb.toString();
    }

    private static String buildEvidenceSummary(String primaryCode, VerifiedQuote quote, boolean asksPrice,
                                               boolean hasPriceEvidence, CustomerContext ctx, Integer suggestedStage) {
        List<String> parts = new ArrayList<>();
        if (primaryCode != null) {
            parts.add("命中规则 " + primaryCode);
        }
        if (quote != null) {
            parts.add(quote.summary());
        } else if (asksPrice && (!ctx.quoteEnabled() || !hasPriceEvidence)) {
            parts.add(!ctx.quoteEnabled() ? "报价权限未开启" : "无有效授权价格依据");
        }
        if (suggestedStage != null) {
            parts.add("阶段建议：" + stageName(suggestedStage) + "（不直接记为成交）");
        }
        return StrUtil.maxLength(String.join("；", parts), 480);
    }

    public static String stageName(Integer stage) {
        if (stage == null) return "1.新询盘";
        return switch (stage) {
            case 1 -> "1.新询盘";
            case 2 -> "2.明确需求";
            case 3 -> "3.已报价";
            case 4 -> "4.寄样测试";
            case 5 -> "5.升单跟进";
            case 6 -> "6.已成交";
            case 7 -> "7.复购维护";
            default -> "阶段" + stage;
        };
    }

    private static String findLastAssistantText(List<LlmClient.Message> history) {
        if (history == null) return "";
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("assistant".equals(history.get(i).role())) {
                return StrUtil.nullToEmpty(history.get(i).content());
            }
        }
        return "";
    }

    private static String flattenHistoryText(List<LlmClient.Message> history) {
        if (history == null || history.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (LlmClient.Message m : history) {
            sb.append(StrUtil.nullToEmpty(m.content())).append(' ');
        }
        return sb.toString();
    }

}
