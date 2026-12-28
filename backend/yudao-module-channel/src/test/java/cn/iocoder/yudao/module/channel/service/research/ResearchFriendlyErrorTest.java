package cn.iocoder.yudao.module.channel.service.research;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 失败原因友好化（ZHISHU-05）：技术异常原文不能直接展示给用户。
 */
class ResearchFriendlyErrorTest {

    @Test
    void Java异常原文改成可理解的原因() {
        String text = ChannelResearchService.friendlyError(
                new ArrayIndexOutOfBoundsException("Index 0 out of bounds for length 0"));
        assertTrue(text.contains("技术异常"), text);
        assertTrue(!text.contains("Index 0 out of bounds"), text);
    }

    @Test
    void 业务原因原样保留() {
        assertEquals("未配置联网搜索", ChannelResearchService.friendlyError(new RuntimeException("未配置联网搜索")));
        assertEquals("技术异常（已记录日志），请稍后重试或更换官网/线索",
                ChannelResearchService.friendlyError(new IllegalStateException("boom")));
    }

    @Test
    void 大模型超时与密钥额度限流翻译为可操作提示() {
        assertTrue(ChannelResearchService.friendlyError(
                new RuntimeException("无法连接大模型接口：HttpTimeoutException: request timed out")).contains("超时"));
        assertTrue(ChannelResearchService.friendlyError(
                new RuntimeException("大模型调用失败(HTTP 401)：AuthenticationError: Incorrect API key")).contains("API Key"));
        assertTrue(ChannelResearchService.friendlyError(
                new RuntimeException("大模型调用失败(HTTP 402)：InsufficientQuotaError")).contains("余额"));
        assertTrue(ChannelResearchService.friendlyError(
                new RuntimeException("大模型调用失败(HTTP 429)：RateLimitError")).contains("限流"));
    }

    @Test
    void 超长粘贴询盘不把整段对话存为公司名() {
        String pasted = "Are you purchasing for personal use or commercial wholesale? Commercial wholesale What type of business do you operate? Food wholesaler & distributor";
        String title = ChannelResearchService.sanitizeCandidateName(pasted);
        assertTrue(title.length() <= 52, title);
        assertEquals("Acme Lighting Co., Ltd.", ChannelResearchService.sanitizeCandidateName("Acme Lighting Co., Ltd."));
    }
}
