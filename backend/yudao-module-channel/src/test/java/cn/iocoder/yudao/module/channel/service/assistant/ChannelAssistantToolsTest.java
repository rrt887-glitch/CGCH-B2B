package cn.iocoder.yudao.module.channel.service.assistant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 客户阶段名称（ZHISHU-03：AI 之前把「成交/未成交」当成全部阶段）。
 */
class ChannelAssistantToolsTest {

    @Test
    void 六个阶段名称与字典默认值一致() {
        assertEquals("新询盘", ChannelAssistantTools.stageLabel(1));
        assertEquals("明确需求", ChannelAssistantTools.stageLabel(7));
        assertEquals("报价", ChannelAssistantTools.stageLabel(2));
        assertEquals("样品", ChannelAssistantTools.stageLabel(3));
        assertEquals("升单跟进", ChannelAssistantTools.stageLabel(4));
        assertEquals("成交", ChannelAssistantTools.stageLabel(5));
        assertEquals("复购", ChannelAssistantTools.stageLabel(6));
        assertEquals("未分阶段", ChannelAssistantTools.stageLabel(null));
    }
}
