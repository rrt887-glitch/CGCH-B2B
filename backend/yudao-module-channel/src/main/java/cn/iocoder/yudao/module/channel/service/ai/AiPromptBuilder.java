package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 组装发给大模型的系统提示（V2.0 固定「外贸工厂业务员」人设）：
 * 平台统一维护默认基础指令与 24 条结构化销售规则（按阶段与意图动态匹配注入），企业维护可核实的产品事实与补充要求。
 * 硬性安全限制优先级高于企业与个人调教。
 */
public final class AiPromptBuilder {

    /** 模型在需要人工处理时只输出这个标记 */
    public static final String HANDOFF = "[HANDOFF]";

    private static final int MAX_KNOWLEDGE_CHARS = 6000;
    private static final int MAX_COMPANY_CHARS = 2800;
    private static final int MAX_MEMORY_ITEMS = 20;
    private static final int MAX_MEMORY_CHARS = 2000;
    private static final int MAX_PICKED = 6;
    private static final Pattern WORD = Pattern.compile("[a-z0-9]{3,}");
    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]+");
    private static final Set<String> STOP = Set.of("the", "and", "for", "you", "your", "with", "this", "that", "have",
            "are", "can", "please", "what", "how", "thanks", "thank", "hello", "dear", "regards", "would", "could");

    private AiPromptBuilder() {
    }

    public static String systemPrompt(ChannelAiConfigDO cfg, List<ChannelAiKnowledgeDO> knowledge,
                                      String customerText, String channel) {
        return systemPrompt(cfg, knowledge, customerText, channel, null, null, null);
    }

    public static String systemPrompt(ChannelAiConfigDO cfg, List<ChannelAiKnowledgeDO> knowledge,
                                      String customerText, String channel, Map<Long, Double> semantic) {
        return systemPrompt(cfg, knowledge, customerText, channel, semantic, null, null);
    }

    /**
     * V2.0 统一提示词组装：平台默认指令（TXT） + 平台硬性红线 + 本轮动态匹配销售规则 + 客户已确认上下文 + 企业事实资料
     */
    public static String systemPrompt(ChannelAiConfigDO cfg, List<ChannelAiKnowledgeDO> knowledge,
                                      String customerText, String channel, Map<Long, Double> semantic,
                                      ChannelAiSalesPolicyService.ActivePolicy policy,
                                      SalesRuleEngine.Evaluation eval) {
        StringBuilder sb = new StringBuilder();
        String name = StrUtil.blankToDefault(cfg == null ? null : cfg.getAgentName(), "Sales Assistant");
        String baseInstruction = (policy != null && StrUtil.isNotBlank(policy.baseInstruction()))
                ? policy.baseInstruction().trim()
                : ChannelAiSalesPolicyDefaults.DEFAULT_BASE_INSTRUCTION;

        // 1. 平台固定岗位人设与真人化基础指令（TXT）
        sb.append("## 平台默认角色与真人化沟通指令（岗位固定：外贸工厂业务员）\n")
                .append("- 企业设置的对外称呼：").append(name)
                .append("（当前渠道：").append("mail".equals(channel) ? "外贸邮件" : "即时会话").append("）\n")
                .append(baseInstruction).append("\n\n");

        // 2. 渠道篇幅与语种跟随
        sb.append("## 渠道格式与语种\n");
        sb.append("mail".equals(channel)
                ? "- 邮件格式：按事项清晰分段，直接回应核心问题；不要自行编写落款签名或主题行，系统会自动追加企业邮件签名。\n"
                : "- 即时消息格式：口语化、自然克制，通常 1～3 句，不用邮件式称呼和落款，不每轮叫名字、不乱加表情、不强行以提问结尾。\n");
        String fallbackLang = cfg == null ? "" : StrUtil.trim(StrUtil.nullToEmpty(cfg.getDefaultLanguage()));
        if (fallbackLang.isEmpty() || "auto".equalsIgnoreCase(fallbackLang)) {
            fallbackLang = "English";
        }
        sb.append("- 回复语种：优先使用客户最近一条消息所使用的语言；无法判断时回退使用 ").append(fallbackLang).append("。\n");

        // 3. 平台硬性限制与转人工红线（最高优先级，企业补充要求或个人调教冲突时以此为准）
        ChannelAgentSettings.Skills skills = ChannelAgentSettings.skills(cfg);
        sb.append("\n## 平台硬性执行红线（最高优先级，高于企业补充要求与个人记忆）\n")
                .append("1. 价格、有效期、规格、库存、认证、运费、交期和折扣只能使用下方「企业资料」中已授权且有效的内容；资料缺失、已失效或冲突时严禁猜测编造。\n")
                .append("2. 严禁输出任何带大括号的变量占位符（如 {产品}、{含币种单价}），严禁向客户展示内部规则编号（如 R01）、来源页码或系统记录。\n")
                .append("3. 遇到下列任一需人工介入的情况，只输出转人工标记，不要输出其他任何内容。标记格式为 [HANDOFF:类别]（拿不准类别时输出 ")
                .append(HANDOFF).append("）：\n")
                .append(handoffRules(cfg));
        boolean webQuoteActive = skills.isQuote() && skills.isWebQuote()
                && cfg != null && StrUtil.isNotBlank(cfg.getSearchApiKey());
        if (!skills.isQuote()) {
            sb.append("- 企业未开启 AI 报价权限：客户询问具体价格、单价或起订量报价时，严禁自行报价，只输出 [HANDOFF:permission]。\n");
        } else if (!webQuoteActive && eval != null && eval.asksPrice() && !eval.hasVerifiedPriceEvidence() && eval.verifiedQuote() == null) {
            sb.append("- 当前企业资料中未找到该产品的有效授权单价（或价格已失效）：严禁编造任何金额或价格区间，只输出 [HANDOFF:missing]。\n");
        }
        if (eval != null && "R22".equals(eval.primaryRuleCode()) && !eval.knownFactsBlock().contains("已核实订单状态")) {
            sb.append("- 当前系统未查到该客户的已确认订单或发货进度记录（R22）：严禁编造发货时间或物流单号，只输出 [HANDOFF:missing]。\n");
        }

        // 4. 本轮动态匹配的销售话术策略与确定性报价核算结果
        if (eval != null && StrUtil.isNotBlank(eval.matchedRulesBlock())) {
            sb.append(eval.matchedRulesBlock());
        }

        // 5. 当前客户已确认档案与防重复提问上下文
        if (eval != null && StrUtil.isNotBlank(eval.knownFactsBlock())) {
            sb.append(eval.knownFactsBlock());
        }

        // 6. 企业背景信息、企业手写补充要求（自动过滤旧版内置预设）、真人销售风格与长期记忆
        ChannelAgentSettings.Company company = ChannelAgentSettings.company(cfg);
        if (StrUtil.isNotBlank(company.getName()) || StrUtil.isNotBlank(company.getIntro())) {
            sb.append("\n## 本企业基本信息\n");
            if (StrUtil.isNotBlank(company.getName())) {
                sb.append("名称：").append(company.getName()).append("\n");
            }
            if (StrUtil.isNotBlank(company.getIndustry())) {
                sb.append("行业：").append(company.getIndustry()).append("\n");
            }
            if (StrUtil.isNotBlank(company.getWebsite())) {
                sb.append("官网：").append(company.getWebsite()).append("\n");
            }
            if (StrUtil.isNotBlank(company.getIntro())) {
                sb.append(StrUtil.maxLength(company.getIntro(), 2000)).append("\n");
            }
        }
        String customExtra = cfg == null ? null : StrUtil.trim(cfg.getExtraInstructions());
        if (StrUtil.isNotBlank(customExtra) && !ChannelAiSalesPolicyDefaults.isLegacyBuiltInPreset(customExtra)) {
            sb.append("\n## 企业补充要求（在不违反上方平台硬性红线的前提下遵守）\n").append(customExtra).append("\n");
        }
        if (eval != null && !eval.busySignoffOnly() && skills.getAskFields() != null && !skills.getAskFields().isEmpty()) {
            sb.append("\n## 待逐步了解的关键缺口参考\n若客户当前问题已解答且适合推进，可从尚未得知的缺口中挑选最关键的 1 项顺带了解（每次最多追问 1 个问题，已知信息绝不重复问）：")
                    .append(String.join("、", skills.getAskFields())).append("。\n");
        }
        if (cfg != null && StrUtil.isNotBlank(cfg.getSalesStyle())) {
            sb.append("\n## 企业真人销售表达习惯参考\n").append(StrUtil.maxLength(cfg.getSalesStyle().trim(), 3000)).append("\n");
        }
        List<ChannelAiKnowledgeDO> safeKnowledge = knowledge == null ? List.of() : knowledge;
        MemoryPick memPick = pickMemories(safeKnowledge);
        if (StrUtil.isNotBlank(memPick.prompt())) {
            sb.append("\n## 企业长期记忆与业务规范（跨语种生效，不得突破平台硬性安全红线）\n").append(memPick.prompt());
        }

        // 7. 咨询意图分类输出约定 + 企业授权事实资料
        sb.append("\n## 咨询意图标记\n正常回复时，第一行单独输出客户本次咨询的类别标记，从第二行开始直接写给客户看的正文（不要带任何内部标签或解释）：")
                .append("[INTENT:sales] 销售咨询（询价、产品、合作采购）、[INTENT:after_sales] 售后支持、")
                .append("[INTENT:business] 商务合作（代理、供应商推销、媒体等）、[INTENT:invalid] 无效咨询（垃圾信息、打错、求职等）。\n");
        String picked = pickKnowledge(safeKnowledge, customerText, semantic, memPick.injectedIds());
        sb.append("\n## 企业资料（唯一授权事实来源）\n")
                .append(StrUtil.isBlank(picked) ? "（当前暂无匹配的企业授权资料；涉及具体型号、价格、起订量、交期或认证时切勿猜测，按规则转人工核实）" : picked);
        return sb.toString();
    }

    /** 语义相似度低于该值的条目不算命中 */
    static final double SEMANTIC_MIN = 0.35;

    /** 一条知识的检索得分：关键词分 + 语义分（相似度 × 10） */
    public record Hit(ChannelAiKnowledgeDO knowledge, int keywordScore, double semanticScore, double score) {
    }

    /** 对非「企业介绍」且未被常驻红线注入的条目打分并排序（含场景记忆与溢出长尾记忆，支持双语关键词按需召回） */
    public static List<Hit> rank(List<ChannelAiKnowledgeDO> all, String customerText, Map<Long, Double> semantic) {
        return rank(all, customerText, semantic, Set.of());
    }

    public static List<Hit> rank(List<ChannelAiKnowledgeDO> all, String customerText, Map<Long, Double> semantic, Set<Long> skipIds) {
        Set<String> terms = terms(customerText);
        List<Hit> hits = new ArrayList<>();
        for (ChannelAiKnowledgeDO k : all) {
            if (ChannelAiKnowledgeDO.TYPE_COMPANY.equals(k.getType())) {
                continue;
            }
            if (k.getId() != null && skipIds != null && skipIds.contains(k.getId())) {
                continue;
            }
            Set<String> title = terms(k.getTitle());
            Set<String> body = terms(k.getContent());
            int kw = 0;
            for (String t : terms) {
                kw += (title.contains(t) ? 3 : 0) + (body.contains(t) ? 1 : 0);
            }
            double sem = semantic == null ? 0 : semantic.getOrDefault(k.getId(), 0d);
            double score = kw + (sem >= SEMANTIC_MIN ? sem * 10 : 0);
            if (score > 0) {
                hits.add(new Hit(k, kw, sem, score));
            }
        }
        hits.sort((x, y) -> Double.compare(y.score(), x.score()));
        return hits;
    }

    static record MemoryPick(String prompt, Set<Long> injectedIds) {
    }

    /** 是否为场景级按需召回记忆（sort == 0 且标题以【场景 开头） */
    private static boolean isScenarioMemory(ChannelAiKnowledgeDO k) {
        String t = StrUtil.nullToEmpty(k.getTitle());
        return t.startsWith("【场景") && (k.getSort() == null || k.getSort() <= 0);
    }

    /** 全局红线记忆：必带注入（置顶/红线优先，其次最新常规记忆，最多 20 条/2000 字）；场景记忆与超出部分自动进入 rank() 按需召回 */
    static MemoryPick pickMemories(List<ChannelAiKnowledgeDO> all) {
        if (all == null || all.isEmpty()) {
            return new MemoryPick("", Set.of());
        }
        List<ChannelAiKnowledgeDO> globals = new ArrayList<>();
        for (ChannelAiKnowledgeDO k : all) {
            if (k != null && k.isMemory() && !isScenarioMemory(k) && StrUtil.isNotBlank(k.getContent())) {
                globals.add(k);
            }
        }
        if (globals.isEmpty()) {
            return new MemoryPick("", Set.of());
        }
        globals.sort((a, b) -> {
            int sa = a.getSort() == null ? 0 : a.getSort();
            int sb = b.getSort() == null ? 0 : b.getSort();
            if (sa != sb) {
                return Integer.compare(sb, sa);
            }
            return Long.compare(
                    b.getId() == null ? 0L : b.getId(),
                    a.getId() == null ? 0L : a.getId());
        });
        StringBuilder sb = new StringBuilder();
        Set<Long> injected = new HashSet<>();
        int count = 0;
        for (ChannelAiKnowledgeDO k : globals) {
            if (count >= MAX_MEMORY_ITEMS || sb.length() >= MAX_MEMORY_CHARS) {
                break;
            }
            String line = "- " + StrUtil.maxLength(k.getContent().trim().replace('\n', ' '), 300) + "\n";
            if (sb.length() + line.length() > MAX_MEMORY_CHARS && count > 0) {
                break;
            }
            sb.append(line);
            if (k.getId() != null) {
                injected.add(k.getId());
            }
            count++;
        }
        return new MemoryPick(sb.toString(), injected);
    }

    /** 企业介绍总是带上（限制上限防止挤占产品/FAQ）；其余条目（含场景记忆）按关键词重合度与语义相似度综合排序取前几条 */
    static String pickKnowledge(List<ChannelAiKnowledgeDO> all, String customerText) {
        return pickKnowledge(all, customerText, null, Set.of());
    }

    static String pickKnowledge(List<ChannelAiKnowledgeDO> all, String customerText, Map<Long, Double> semantic) {
        return pickKnowledge(all, customerText, semantic, Set.of());
    }

    static String pickKnowledge(List<ChannelAiKnowledgeDO> all, String customerText, Map<Long, Double> semantic, Set<Long> skipIds) {
        StringBuilder companySb = new StringBuilder();
        for (ChannelAiKnowledgeDO k : all) {
            if (ChannelAiKnowledgeDO.TYPE_COMPANY.equals(k.getType())) {
                append(companySb, "企业介绍", k);
            }
        }
        StringBuilder sb = new StringBuilder(StrUtil.maxLength(companySb.toString(), MAX_COMPANY_CHARS));
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
            sb.append("\n\n");
        }
        int n = 0;
        for (Hit h : rank(all, customerText, semantic, skipIds)) {
            if (n++ >= MAX_PICKED || sb.length() >= MAX_KNOWLEDGE_CHARS) {
                break;
            }
            ChannelAiKnowledgeDO k = h.knowledge();
            String label = k.isMemory() ? "场景记忆"
                    : ChannelAiKnowledgeDO.TYPE_FAQ.equals(k.getType()) ? "常见问答" : "产品资料";
            String cat = k.getCategory() == null ? null : ChannelAiKnowledgeDO.CATEGORY_LABELS.get(k.getCategory());
            append(sb, k.isMemory() ? label : (cat == null ? label : label + "（" + cat + "）"), k);
        }
        return StrUtil.maxLength(sb.toString(), MAX_KNOWLEDGE_CHARS);
    }

    private static void append(StringBuilder sb, String label, ChannelAiKnowledgeDO k) {
        sb.append("### ").append(label).append("：").append(StrUtil.nullToEmpty(k.getTitle())).append("\n")
                .append(StrUtil.nullToEmpty(k.getContent()).trim()).append("\n\n");
    }

    public static Set<String> terms(String text) {
        Set<String> set = new HashSet<>();
        if (StrUtil.isBlank(text)) {
            return set;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher w = WORD.matcher(lower);
        while (w.find()) {
            String t = w.group();
            if (!STOP.contains(t)) {
                set.add(t.endsWith("s") && t.length() > 4 ? t.substring(0, t.length() - 1) : t);
            }
        }
        Matcher c = CJK.matcher(lower);
        while (c.find()) {
            String seg = c.group();
            for (int i = 0; i + 1 < seg.length(); i++) {
                set.add(seg.substring(i, i + 2));
            }
        }
        return set;
    }

    private static final Pattern HANDOFF_TAG = Pattern.compile("\\[HANDOFF(?::\\s*([a-z_]+))?\\s*]", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTENT_TAG = Pattern.compile("^\\s*\\[INTENT:\\s*([a-z_]+)\\s*]\\s*\\n?", Pattern.CASE_INSENSITIVE);

    /** 模型是否要求转人工（容忍前后空白、大小写和多余文字） */
    public static boolean isHandoff(String content) {
        return content != null && HANDOFF_TAG.matcher(content).find();
    }

    /** 转人工的类别（看板「需要支持」分类）；未写类别或类别无效时为 handoff */
    public static String handoffType(String content) {
        Matcher m = HANDOFF_TAG.matcher(StrUtil.nullToEmpty(content));
        if (m.find() && m.group(1) != null) {
            String t = m.group(1).toLowerCase(Locale.ROOT);
            return ChannelAgentSettings.SUPPORT_TYPES.contains(t) ? t : "handoff";
        }
        return "handoff";
    }

    /** 回复开头的咨询分类标记；没有或无效时返回 null */
    public static String intent(String content) {
        Matcher m = INTENT_TAG.matcher(StrUtil.nullToEmpty(content));
        if (m.find()) {
            String t = m.group(1).toLowerCase(Locale.ROOT);
            return List.of("sales", "after_sales", "business", "invalid").contains(t) ? t : null;
        }
        return null;
    }

    /** 去掉开头的咨询分类标记 */
    public static String stripIntent(String content) {
        return content == null ? null : INTENT_TAG.matcher(content).replaceFirst("").trim();
    }

    /** 转人工规则：始终生效的几条 + 智能体「转人工」页配置的预置项与自定义项 */
    static String handoffRules(ChannelAiConfigDO cfg) {
        ChannelAgentSettings.Handoff h = ChannelAgentSettings.handoff(cfg);
        StringBuilder sb = new StringBuilder();
        sb.append("- 要求退款或索赔（crisis）\n- 涉及合同条款或法律问题（permission）\n- 付款账户变更、大额账期授信或无法确定如何安全回复（permission）\n");
        if (h.isIntentEnabled()) {
            for (Map.Entry<String, String[]> e : ChannelAgentSettings.HANDOFF_PRESETS.entrySet()) {
                if (h.presetOn(e.getKey())) {
                    sb.append("- ").append(e.getValue()[1]).append("（").append(e.getValue()[2]).append("）\n");
                }
            }
            for (ChannelAgentSettings.Custom c : h.getCustom()) {
                if (c.isEnabled() && StrUtil.isNotBlank(c.getText())) {
                    String t = ChannelAgentSettings.SUPPORT_TYPES.contains(c.getType()) ? c.getType() : "handoff";
                    sb.append("- ").append(StrUtil.maxLength(c.getText().trim(), 200)).append("（").append(t).append("）\n");
                }
            }
        }
        return sb.toString();
    }

    /** 返回回复中命中的第一个违禁词，没有返回 null */
    public static String firstForbidden(String content, Collection<String> words) {
        String lower = StrUtil.nullToEmpty(content).toLowerCase(Locale.ROOT);
        for (String w : words) {
            if (StrUtil.isNotBlank(w) && lower.contains(w.trim().toLowerCase(Locale.ROOT))) {
                return w.trim();
            }
        }
        return null;
    }

}
