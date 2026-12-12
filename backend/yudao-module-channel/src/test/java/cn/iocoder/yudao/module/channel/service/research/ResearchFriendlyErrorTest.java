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
}
