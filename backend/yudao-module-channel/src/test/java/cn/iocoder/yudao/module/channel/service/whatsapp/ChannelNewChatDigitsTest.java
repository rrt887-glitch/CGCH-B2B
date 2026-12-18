package cn.iocoder.yudao.module.channel.service.whatsapp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 发起新对话号码规范化（会话管理优化）：
 * 统一成纯数字国际号码，+ 号/空格/括号/连接符/00 前缀都能与已有会话匹配上，避免重复建会话。
 */
class ChannelNewChatDigitsTest {

    @Test
    void 国际号码与各种分隔符规范化后一致() {
        assertEquals("8618675095407", ChannelWhatsAppService.normalizeNewChatDigits("+86 186-7509-5407"));
        assertEquals("8618675095407", ChannelWhatsAppService.normalizeNewChatDigits("0086 18675095407"));
        assertEquals("8618675095407", ChannelWhatsAppService.normalizeNewChatDigits("(86) 186 7509 5407"));
        assertEquals("8618675095407", ChannelWhatsAppService.normalizeNewChatDigits("8618675095407"));
        assertEquals("14155550100", ChannelWhatsAppService.normalizeNewChatDigits("+1 (415) 555-0100"));
    }

    @Test
    void 空值与纯符号返回空串() {
        assertEquals("", ChannelWhatsAppService.normalizeNewChatDigits(null));
        assertEquals("", ChannelWhatsAppService.normalizeNewChatDigits(" + - ( ) "));
    }
}
