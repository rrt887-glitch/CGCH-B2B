package cn.iocoder.yudao.module.channel.service.ai;

import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiSalesPolicyDefaults.SalesRule;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 外贸工厂业务员｜AI 出厂话术配置 V2.0 — 14 项上线验收核心规则与硬护栏单元测试
 */
class SalesRuleEngineAcceptanceTest {

    @Test
    void ac01_and_ac02_defaultFactoryPolicyHas24RulesAndPreservesCustomExtraInstructions() {
        List<SalesRule> rules = ChannelAiSalesPolicyDefaults.defaultRules();
        assertEquals(24, rules.size());
        assertEquals("R01", rules.get(0).getId());
        assertEquals("R24", rules.get(23).getId());
        assertEquals("外贸工厂业务员", ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME);

        // 旧版内置岗位预设会被识别并自动清理，手写企业补充要求则 100% 保留
        assertTrue(ChannelAiSalesPolicyDefaults.isLegacyBuiltInPreset(
                "你是跨境现货批发顾问，核心目标是快速促成试单与复购。\n【接待 SOP】1. 回复简洁直奔主题，优先给出起订量 MOQ、现货库存状态与阶梯参考价；2. 主动询问目标型号/SKU、数量以及收货国家/邮编，方便快速核算空运或海运运费；3. 引导客户先下小批试单体验品质。\n【沟通红线】不虚报库存，运费以实际物流核算为准。"));
        String customRule = "报价统一使用 USD FOB 深圳，定制彩盒起订量 1000 件";
        assertFalse(ChannelAiSalesPolicyDefaults.isLegacyBuiltInPreset(customRule));

        ChannelAiConfigDO cfg = ChannelAiConfigDO.builder()
                .agentName("Alex")
                .extraInstructions(customRule)
                .build();
        String prompt = AiPromptBuilder.systemPrompt(cfg, List.of(), "Hi", "whatsapp");
        assertTrue(prompt.contains("岗位固定：外贸工厂业务员"));
        assertTrue(prompt.contains(customRule));
    }

    @Test
    void ac03_antiRepeatWhenUsageAndDrawingAlreadyProvided() {
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(1)
                .formSource("Facebook Lead Form · 户外传感器外壳")
                .demandProduct("CNC 铝合金外壳")
                .remark("用途：户外工业传感器防护")
                .hasUploadedDrawingOrFile(true)
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "Hi, I uploaded the STEP drawing for our outdoor sensor enclosure. Can you produce it?",
                List.of(LlmClient.Message.user("Hi, I uploaded the STEP drawing.")),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals(SalesRuleEngine.PreAction.REPLY, eval.preAction());
        assertNotEquals("R03", eval.primaryRuleCode());
        assertTrue(eval.knownFactsBlock().contains("已上传图纸/规格文件"));
        assertTrue(eval.knownFactsBlock().contains("严禁再次索要同一份图纸"));
        assertTrue(eval.knownFactsBlock().contains("严禁重复提问"));
    }

    @Test
    void ac04_busyDrivingTriggersR12ShortSignoffWithoutFollowupQuestions() {
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(2)
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "I'm driving right now, talk to you later.",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals(SalesRuleEngine.PreAction.REPLY, eval.preAction());
        assertTrue(eval.busySignoffOnly());
        assertEquals("R12", eval.primaryRuleCode());
        assertTrue(eval.matchedRulesBlock().contains("禁止追问任何业务问题"));
    }

    @Test
    void ac05_shortOkAfterCatalogOfferContinuesInsteadOfClosingWhilePureThanksStaysSilent() {
        SalesRuleEngine.CustomerContext offerCtx = SalesRuleEngine.CustomerContext.builder()
                .stage(1)
                .hasSendableCatalog(true)
                .lastOutboundText("方便的话我先把最新产品目录和规格表发给您看看？")
                .build();
        SalesRuleEngine.Evaluation contEval = SalesRuleEngine.evaluate(
                "好",
                List.of(
                        LlmClient.Message.assistant("方便的话我先把最新产品目录和规格表发给您看看？"),
                        LlmClient.Message.user("好")),
                offerCtx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals(SalesRuleEngine.PreAction.REPLY, contEval.preAction());
        assertTrue(contEval.affirmativeContinuation());

        // 带礼貌词的肯定答复（如「好的，谢谢」/「OK, thanks!」）同样应识别为同意接收目录而非结束语
        SalesRuleEngine.Evaluation politeContEval = SalesRuleEngine.evaluate(
                "好的，谢谢",
                List.of(
                        LlmClient.Message.assistant("方便的话我先把最新产品目录和规格表发给您看看？"),
                        LlmClient.Message.user("好的，谢谢")),
                offerCtx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        assertEquals(SalesRuleEngine.PreAction.REPLY, politeContEval.preAction());
        assertTrue(politeContEval.affirmativeContinuation());

        // 无待履约动作时的纯感谢/表情：静默不回
        SalesRuleEngine.CustomerContext closingCtx = SalesRuleEngine.CustomerContext.builder()
                .stage(2)
                .lastOutboundText("Got it, feel free to reach out anytime.")
                .build();
        SalesRuleEngine.Evaluation silentEval = SalesRuleEngine.evaluate(
                "Thanks 👍",
                List.of(
                        LlmClient.Message.assistant("Got it, feel free to reach out anytime."),
                        LlmClient.Message.user("Thanks 👍")),
                closingCtx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals(SalesRuleEngine.PreAction.SILENT_NO_REPLY, silentEval.preAction());
        assertEquals("R07", silentEval.primaryRuleCode());
    }

    @Test
    void ac06_verifiedQuoteCalculates2UsdTimes2000PcsEquals4000WithSeparateFreight() {
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(3)
                .quoteEnabled(true)
                .knowledgeText("ES-008 美眼仪有效授权报价：FOB 深圳单价 $2.00 / pcs（MOQ 500 pcs），运费另计。")
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "How much is the total price for 2,000 pcs?",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertNotNull(eval.verifiedQuote());
        assertEquals(0, new BigDecimal("2.00").compareTo(eval.verifiedQuote().unitPrice()));
        assertEquals(2000L, eval.verifiedQuote().quantity());
        assertEquals(0, new BigDecimal("4000.00").compareTo(eval.verifiedQuote().totalAmount()));
        assertTrue(eval.verifiedQuote().summary().contains("运费另计") || eval.verifiedQuote().freightNote().contains("运费"));

        // 中文无空格「2000件多少钱？」且资料含「FOB 深圳 500 件起订，单价 $2.00/件」时，不得把 MOQ 500 误作单价
        SalesRuleEngine.CustomerContext cnCtx = SalesRuleEngine.CustomerContext.builder()
                .stage(3)
                .quoteEnabled(true)
                .knowledgeText("FOB 深圳 500 件起订，单价 $2.00/件，运费另计。")
                .build();
        SalesRuleEngine.Evaluation cnEval = SalesRuleEngine.evaluate(
                "这款订2000件多少钱？",
                List.of(),
                cnCtx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        assertNotNull(cnEval.verifiedQuote());
        assertEquals(0, new BigDecimal("2.00").compareTo(cnEval.verifiedQuote().unitPrice()));
        assertEquals(2000L, cnEval.verifiedQuote().quantity());
        assertEquals(0, new BigDecimal("4000.00").compareTo(cnEval.verifiedQuote().totalAmount()));
    }

    @Test
    void ac07_expiredQuoteAndUnreplacedPlaceholdersBlockAutoOutbound() {
        SalesRuleEngine.CustomerContext expiredCtx = SalesRuleEngine.CustomerContext.builder()
                .stage(3)
                .quoteEnabled(true)
                .knowledgeText("旧版报价单（已过期失效）：单价 $1.80 / pcs")
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "Please quote me the exact unit price for 1,000 pcs.",
                List.of(),
                expiredCtx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertNull(eval.verifiedQuote());
        assertFalse(eval.hasVerifiedPriceEvidence());

        // 若模型擅自编造了金额数字（英文或中文），出站硬护栏必须直接拦截；显式开启公开市场参考价检索时则放行参考区间
        SalesRuleEngine.OutboundCheck fabricatedCheck = SalesRuleEngine.validateOutbound(
                "Our unit price for 1,000 pcs is $1.80, total $1,800.", eval, expiredCtx);
        assertTrue(fabricatedCheck.blocked());

        SalesRuleEngine.OutboundCheck cnFabricatedCheck = SalesRuleEngine.validateOutbound(
                "1000件的单价是2美元，总价2000美元。", eval, expiredCtx);
        assertTrue(cnFabricatedCheck.blocked());

        SalesRuleEngine.OutboundCheck webQuoteCheck = SalesRuleEngine.validateOutbound(
                "The market reference price is about US$ 6.20 - 9.80 per piece; our formal quotation depends on quantity and specs.",
                eval, expiredCtx, true);
        assertFalse(webQuoteCheck.blocked());

        // 若候选文本残留 {产品}、{unit-price} 或官网建库未填的 [待补充] 占位符，出站硬护栏必须直接拦截
        SalesRuleEngine.OutboundCheck placeholderCheck = SalesRuleEngine.validateOutbound(
                "这款 {产品} 按 {数量} 核算单价是 {含币种单价}。", eval, expiredCtx);
        assertTrue(placeholderCheck.blocked());

        SalesRuleEngine.OutboundCheck hyphenPlaceholderCheck = SalesRuleEngine.validateOutbound(
                "Unit price is {unit-price} and lead time is [待补充].", eval, expiredCtx);
        assertTrue(hyphenPlaceholderCheck.blocked());

        SalesRuleEngine.OutboundCheck templatePlaceholderCheck = SalesRuleEngine.validateOutbound(
                "我们的月产能为 [待填]，主营产品包括 [填写 2-3 个主打品类]。", eval, expiredCtx);
        assertTrue(templatePlaceholderCheck.blocked());
    }

    @Test
    void ac10_explicitOptOutTriggersR24PreAction() {
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(2)
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "Please stop contacting me and remove my email from your list.",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals(SalesRuleEngine.PreAction.OPT_OUT, eval.preAction());
        assertEquals("R24", eval.primaryRuleCode());

        // 买家正常回信咨询，但邮件末尾引用了我方群发邮件自带的 unsubscribe 退订页脚时，绝不能误判为 OPT_OUT
        String replyWithQuotedFooter = "主题：Re: New models\n"
                + "Hi, I am interested! Please send me the catalog and MOQ.\n\n"
                + "On Mon, Dec 30, 2026 at 10:00 AM Sales wrote:\n"
                + "> We launched our new line.\n"
                + "> If you would prefer not to receive emails like this, simply reply \"unsubscribe\" and we will remove you.";
        SalesRuleEngine.Evaluation normalMailEval = SalesRuleEngine.evaluate(
                replyWithQuotedFooter,
                List.of(LlmClient.Message.user(replyWithQuotedFooter)),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        assertEquals(SalesRuleEngine.PreAction.REPLY, normalMailEval.preAction());
        assertEquals("R07", normalMailEval.primaryRuleCode());
    }

    @Test
    void ac12_sampleApprovalWithoutFormalOrderCapsSuggestedStageAt5Never6() {
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(4)
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "We tested the sample and the quality is approved! Let's discuss the next step for trial order.",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());

        assertEquals("R21", eval.primaryRuleCode());
        assertNotNull(eval.suggestedNextStage());
        assertTrue(eval.suggestedNextStage() <= 5, "样品认可未下正式单时，最高只能推进到 5.升单跟进，严禁记为 6.已成交");
        assertNotEquals(6, eval.suggestedNextStage());

        // 若样品测试有故障/未通过，应走 R20 质量处理而不误触发 R21 升单跟进
        SalesRuleEngine.Evaluation defectEval = SalesRuleEngine.evaluate(
                "We tested the sample and the quality is not approved, there is an issue.",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        assertEquals("R20", defectEval.primaryRuleCode());
        assertNull(defectEval.suggestedNextStage());
    }

    @Test
    void ac13_and_ac14_tenantKnowledgeIsolationAndInternalLeakStripping() {
        ChannelAiKnowledgeDO tenantADoc = ChannelAiKnowledgeDO.builder()
                .id(101L)
                .type(ChannelAiKnowledgeDO.TYPE_COMPANY)
                .title("租户A专属报价")
                .content("型号 A-100 专属单价 $12.50")
                .enabled(true)
                .build();
        ChannelAiKnowledgeDO tenantBDoc = ChannelAiKnowledgeDO.builder()
                .id(202L)
                .type(ChannelAiKnowledgeDO.TYPE_COMPANY)
                .title("租户B专属报价")
                .content("型号 B-900 专属单价 $88.00")
                .enabled(true)
                .build();

        String promptA = AiPromptBuilder.systemPrompt(new ChannelAiConfigDO(), List.of(tenantADoc), "price", "whatsapp");
        String promptB = AiPromptBuilder.systemPrompt(new ChannelAiConfigDO(), List.of(tenantBDoc), "price", "whatsapp");
        assertTrue(promptA.contains("A-100") && !promptA.contains("B-900"));
        assertTrue(promptB.contains("B-900") && !promptB.contains("A-100"));

        // 客户可见正文严禁带内部规则编号标签
        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .stage(1)
                .quoteEnabled(true)
                .build();
        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                "Do you support custom logo?",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        SalesRuleEngine.OutboundCheck cleaned = SalesRuleEngine.validateOutbound(
                "[R08] Yes, we support custom silk-screen and laser logo with MOQ 500 pcs.", eval, ctx);
        assertFalse(cleaned.blocked());
        assertFalse(cleaned.cleanedContent().contains("R08"));

        // R22 订单交付：无已核实订单记录时系统提示必须强制要求 [HANDOFF:missing]，严禁编造发货信息
        SalesRuleEngine.Evaluation noOrderEval = SalesRuleEngine.evaluate(
                "When will my order ship? Please send me the tracking number.",
                List.of(),
                ctx,
                ChannelAiSalesPolicyDefaults.defaultRules());
        assertEquals("R22", noOrderEval.primaryRuleCode());
        String noOrderPrompt = AiPromptBuilder.systemPrompt(
                new ChannelAiConfigDO(), List.of(), "When will my order ship?", "whatsapp", null, null, noOrderEval);
        assertTrue(noOrderPrompt.contains("[HANDOFF:missing]"));
    }

}
