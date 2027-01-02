package cn.iocoder.yudao.module.channel.service.whatsapp;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import org.junit.jupiter.api.Test;

import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.MESSAGE_SEND_FAILED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.MESSAGE_WINDOW_CLOSED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_PHONE_NOT_REGISTERED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_SEND_FAILED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_WINDOW_CLOSED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发送失败的统一脱敏映射：窗口关闭 / 号码未注册只按高置信特征识别，其他一律走通用失败文案；
 * 实例 / 会话不存在等配置问题不能被误判成「号码未注册」；131026 不能直接当成未注册；
 * WhatsApp 才返回 WhatsApp 措辞（WA_WINDOW_CLOSED / WA_SEND_FAILED），其他渠道走 MESSAGE_SEND_FAILED。
 */
class ChannelWaSendErrorMappingTest {

    private final ChannelWhatsAppService service = new ChannelWhatsAppService();

    private static ChannelWaAccountDO account(String platform) {
        return ChannelWaAccountDO.builder().id(1L).platform(platform).enabled(true).build();
    }

    private ServiceException failure(String platform, String raw) {
        // friendlySendFailure 只负责映射并返回异常，实际由调用方 throw
        RuntimeException mapped = service.friendlySendFailure(account(platform), null, new RuntimeException(raw));
        return assertInstanceOf(ServiceException.class, mapped);
    }

    @Test
    void 窗口关闭类特征() {
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("re-engagement message (131047)"));
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("客户超过 24 小时未回复"));
        assertTrue(ChannelWhatsAppService.isWindowClosedSendError("outside the 24h customer service window"));
    }

    @Test
    void 未注册类高置信特征() {
        assertTrue(ChannelWhatsAppService.isUnregisteredSendError("recipient is not a whatsapp user"));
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
    void 错误131026不能当成未注册_WhatsApp走通用失败() {
        // Meta 131026 Message Undeliverable 也可能是未接受条款 / 客户端版本过低等，不能提示「号码未注册」
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("message undeliverable (131026)"));
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("(#131026) message undeliverable"));
        assertFalse(ChannelWhatsAppService.isUnregisteredSendError("131026"));
        assertEquals(WA_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_WHATSAPP, "(#131026) Message undeliverable").getCode());
    }

    @Test
    void 窗口关闭类错误仅WhatsApp返回WA_WINDOW_CLOSED_其他渠道走通用失败() {
        assertEquals(WA_WINDOW_CLOSED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_WHATSAPP, "re-engagement message (131047)").getCode());
        assertEquals(MESSAGE_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_MESSENGER, "re-engagement message (131047)").getCode());
        assertEquals(MESSAGE_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_INSTAGRAM, "outside the 24h customer service window").getCode());
    }

    @Test
    void 发送前的本地窗口拦截按渠道选择文案_非WhatsApp不出现模板措辞() {
        assertEquals(WA_WINDOW_CLOSED,
                ChannelWhatsAppService.sendWindowClosedError(account(ChannelWaAccountDO.PLATFORM_WHATSAPP)));
        assertEquals(MESSAGE_WINDOW_CLOSED,
                ChannelWhatsAppService.sendWindowClosedError(account(ChannelWaAccountDO.PLATFORM_MESSENGER)));
        assertEquals(MESSAGE_WINDOW_CLOSED,
                ChannelWhatsAppService.sendWindowClosedError(account(ChannelWaAccountDO.PLATFORM_INSTAGRAM)));
        String metaMsg = MESSAGE_WINDOW_CLOSED.getMsg();
        assertTrue(metaMsg.contains("24 小时"), "保留 24 小时窗口语义，触达服务据此识别窗口关闭");
        assertFalse(metaMsg.contains("模板"), "Messenger / Instagram 不支持模板，不能出现模板措辞");
    }

    @Test
    void 明确未注册文案仍走WA_PHONE_NOT_REGISTERED_非WhatsApp走通用失败() {
        assertEquals(WA_PHONE_NOT_REGISTERED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_WHATSAPP, "recipient is not a whatsapp user").getCode());
        assertEquals(MESSAGE_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_MESSENGER, "recipient is not a whatsapp user").getCode());
    }

    @Test
    void 普通发送失败按渠道返回不同文案() {
        assertEquals(WA_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_WHATSAPP, "internal server error").getCode());
        assertEquals(MESSAGE_SEND_FAILED.getCode(),
                failure(ChannelWaAccountDO.PLATFORM_INSTAGRAM, "internal server error").getCode());
    }

    @Test
    void 日志号码脱敏() {
        assertEquals("+86******5407", ChannelWhatsAppService.maskPhone("+86 186 7509 5407"));
        assertEquals("+86******5407", ChannelWhatsAppService.maskPhone("8618675095407@s.whatsapp.net"));
        assertEquals("****", ChannelWhatsAppService.maskPhone("123456"));
        assertEquals("****", ChannelWhatsAppService.maskPhone(""));
    }
}
