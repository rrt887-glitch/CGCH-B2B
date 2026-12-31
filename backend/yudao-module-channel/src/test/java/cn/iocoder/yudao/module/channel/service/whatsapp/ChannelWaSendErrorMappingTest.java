package cn.iocoder.yudao.module.channel.service.whatsapp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发送失败的统一脱敏映射：窗口关闭 / 号码未注册只按高置信特征识别，其他一律走通用失败文案；
 * 实例 / 会话不存在等配置问题不能被误判成「号码未注册」。
 */
class ChannelWaSendErrorMappingTest {

    @Test
    void 窗口关闭类特征() {
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("re-engagement message (131047)"));
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("客户超过 24 小时未回复"));
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("outside the 24h customer service window"));
    }

    @Test
    void 未注册类高置信特征() {
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("recipient is not a whatsapp user"));
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("message undeliverable (131026)"));
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("recipient is not on whatsapp"));
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("number does not exist"));
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("contact not exist in whatsapp"));
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("chat does not exist"));
    }

    @Test
    void 配置问题与普通错误不能当成未注册() {
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("the \"cgch-1\" instance does not exist"));
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("session does not exist"));
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("internal server error"));
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("timeout"));
        assertTrue(!ChannelWhatsAppService.isWindowClosedSendError("internal server error"));
    }

    @Test
    void 日志号码脱敏() {
        assertEquals("+86******5407", ChannelWhatsAppService.maskPhone("+86 186 7509 5407"));
        assertEquals("+86******5407", ChannelWhatsAppService.maskPhone("8618675095407@s.whatsapp.net"));
        assertEquals("****", ChannelWhatsAppService.maskPhone("123456"));
        assertEquals("****", ChannelWhatsAppService.maskPhone(""));
    }
}
