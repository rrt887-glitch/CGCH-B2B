package cn.iocoder.yudao.module.channel.service.reactivate;

import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户唤醒的 WhatsApp 模板只应选用启用中的官方 Cloud API 号码：
 * 扫码接入（Evolution）没有模板能力，SocialAPI 托管连接也不走官方模板接口。
 */
class ChannelReactivateTemplateAccountTest {

    private static ChannelWaAccountDO account(String platform, String authType, Boolean enabled) {
        return ChannelWaAccountDO.builder()
                .platform(platform).authType(authType).enabled(enabled).build();
    }

    @Test
    void 启用中的官方Cloud号码才能发模板() {
        assertTrue(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_WHATSAPP, "manual", true)));
        assertTrue(ChannelReactivateService.supportsWhatsAppTemplate(
                account(null, "oauth", true)));
    }

    @Test
    void 扫码接入_SocialAPI_停用_非WhatsApp账号均不能发模板() {
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_WHATSAPP, ChannelWaAccountDO.AUTH_EVOLUTION, true)));
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_WHATSAPP, ChannelWaAccountDO.AUTH_SOCIALAPI, true)));
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_WHATSAPP, "manual", false)));
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_WHATSAPP, "manual", null)));
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(
                account(ChannelWaAccountDO.PLATFORM_MESSENGER, "oauth", true)));
        assertFalse(ChannelReactivateService.supportsWhatsAppTemplate(null));
    }
}
