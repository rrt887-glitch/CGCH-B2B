package cn.iocoder.yudao.module.channel.service.research;

import cn.iocoder.yudao.module.channel.service.ai.WebSearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 背调报告 JSON 解析与容错修复测试：
 * 覆盖大模型未转义英文双引号、markdown 代码块包裹、输出截断、以及历史入库脏数据二次修复。
 */
class ResearchReportParseTest {

    @Test
    void 含未转义英文双引号与Markdown代码块可正常解析() {
        String raw = "```json { \"companyName\": null, \"countryCode\": \"CN\", "
                + "\"summary\": \"本次背调对象是单个 WhatsApp 联系人\"Vicki Luo\"（电话 +8617817930186），"
                + "往来仅见一次询价（2026-11-18：\"Hi, I need 500 pcs, please quote your best FOB price.\"），"
                + "我方回复\"你好啊\"。\", "
                + "\"businessType\": \"other\", "
                + "\"buyerKind\": { \"kind\": \"unknown\", \"reason\": \"仅有 +86 个人手机号，属于\"境内联系人\"\" }, "
                + "\"quoteAdvice\": \"第一，暂不报价，无法就\"500 pcs\"出具 FOB 报价。\", "
                + "\"talkingPoints\": [\"先补上回复（如\"24 小时内给方案\"），重塑专业感\", \"确认身份\"], "
                + "\"confidence\": \"low\" } ```";

        JsonNode node = ChannelResearchService.parseReport(raw);
        assertEquals("CN", node.path("countryCode").asText());
        assertEquals("other", node.path("businessType").asText());
        assertEquals("unknown", node.path("buyerKind").path("kind").asText());
        assertTrue(node.path("summary").asText().contains("Vicki Luo"));
        assertTrue(node.path("quoteAdvice").asText().contains("500 pcs"));
        assertEquals(2, node.path("talkingPoints").size());
        assertFalse(node.path("summary").asText().startsWith("```"));
    }

    @Test
    void 输出超长被截断时自动补齐闭合括号保留已有字段() {
        String truncated = "```json\n{\n"
                + "  \"companyName\": \"Acme Trading\",\n"
                + "  \"countryCode\": \"US\",\n"
                + "  \"summary\": \"美国贸易商，主营汽配。\",\n"
                + "  \"quoteAdvice\": \"建议先报阶梯价\",\n"
                + "  \"talkingPoints\": [\"先发目录\", \"顺势抛出我方能力亮点：55 人自营外贸团队、60+ 行业";

        JsonNode node = ChannelResearchService.parseReport(truncated);
        assertEquals("Acme Trading", node.path("companyName").asText());
        assertEquals("US", node.path("countryCode").asText());
        assertEquals("美国贸易商，主营汽配。", node.path("summary").asText());
        assertEquals("建议先报阶梯价", node.path("quoteAdvice").asText());
        assertEquals(2, node.path("talkingPoints").size());
        assertTrue(node.path("talkingPoints").get(1).asText().contains("55 人自营外贸团队"));
    }

    @Test
    void 截断在未闭合对象键名时仍能安全闭合() {
        String truncated = "{\"companyName\": \"Beta Co\", \"summary\": \"概况正常\", \"quoteAdv";
        JsonNode node = ChannelResearchService.parseReport(truncated);
        assertEquals("Beta Co", node.path("companyName").asText());
        assertEquals("概况正常", node.path("summary").asText());
    }

    @Test
    void 历史入库把原始JSON塞进summary的脏数据读取时自动修复() {
        String brokenRaw = "```json { \"companyName\": null, \"countryCode\": \"CN\", "
                + "\"summary\": \"联系人\"Vicki Luo\"询价 500 pcs\", "
                + "\"buyerKind\": { \"kind\": \"unknown\", \"reason\": \"信息不足\" }, "
                + "\"quoteAdvice\": \"先澄清品类再报价\", \"confidence\": \"low\" }";
        // 模拟旧代码兜底后落库的结构：{"summary":"```json ...","confidence":"low"}
        String stored = "{\"summary\":" + quoteForJson(brokenRaw) + ",\"confidence\":\"low\"}";

        Map<String, Object> rep = ChannelResearchService.parseStoredReportAsMap(stored);
        assertNotNull(rep);
        assertEquals("CN", rep.get("countryCode"));
        assertEquals("先澄清品类再报价", rep.get("quoteAdvice"));
        assertEquals("联系人\"Vicki Luo\"询价 500 pcs", rep.get("summary"));
        assertInstanceOf(Map.class, rep.get("buyerKind"));
    }

    @Test
    void 联系方式等字符串数组里混入对象元素时自动拍平为可读文本() {
        String stored = "{\"summary\":\"测试\",\"companyContacts\":["
                + "{\"type\":\"Email\",\"value\":\"sales@acme.com\"},"
                + "{\"name\":\"Sales Dept\",\"email\":\"info@acme.com\",\"phone\":\"+1-555-0100\"}"
                + "],\"talkingPoints\":[{\"title\":\"切入\",\"detail\":\"重点谈交期\"}]}";

        Map<String, Object> rep = ChannelResearchService.parseStoredReportAsMap(stored);
        assertNotNull(rep);
        assertEquals(List.of("Email：sales@acme.com", "名称：Sales Dept，邮箱：info@acme.com，电话：+1-555-0100"), rep.get("companyContacts"));
        assertEquals(List.of("切入：重点谈交期"), rep.get("talkingPoints"));
    }

    @Test
    void 联网搜索地址规范化自动剥离重复的search后缀() {
        assertEquals("https://api.tavily.com", WebSearchClient.normalizeBaseUrl(null));
        assertEquals("https://api.tavily.com", WebSearchClient.normalizeBaseUrl(""));
        assertEquals("https://api.tavily.com", WebSearchClient.normalizeBaseUrl("https://api.tavily.com/"));
        assertEquals("https://api.tavily.com", WebSearchClient.normalizeBaseUrl("https://api.tavily.com/search"));
        assertEquals("https://api.tavily.com", WebSearchClient.normalizeBaseUrl("https://api.tavily.com/search/"));
    }

    private static String quoteForJson(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
