package cn.iocoder.yudao.module.channel.service.mail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MailSenderNoiseTest {

    @Test
    void 平台通知与营销发件人() {
        assertTrue(MailSenderNoise.isNoise("messages-noreply@linkedin.com"));
        assertTrue(MailSenderNoise.isNoise("no-reply@e.linkedin.com"));
        assertTrue(MailSenderNoise.isNoise("deals@shein.com"));
        assertTrue(MailSenderNoise.isNoise("notification@walmart.com"));
        assertTrue(MailSenderNoise.isNoise("hello@artlist.io"));
        assertTrue(MailSenderNoise.isNoise("updates@render.com"));
        assertTrue(MailSenderNoise.isNoise("no-reply@shopify.com"));
    }

    @Test
    void 平台营销子域也能识别() {
        assertTrue(MailSenderNoise.isNoise("email@news.temuemail.com"));
        assertTrue(MailSenderNoise.isNoise("security@account.meta.com"));
        assertTrue(MailSenderNoise.isNoise("notice@mail.instagrammail.com"));
        assertFalse(MailSenderNoise.isNoise("sales@temu-supplier.com"));
    }

    @Test
    void 营销主题也能识别为营销邮件() {
        assertTrue(MailSenderNoise.isMarketingMail("hello@somecompany.com", "Weekly Newsletter: 20% off everything"));
        assertTrue(MailSenderNoise.isMarketingMail("team@unknown.com", "限时特惠：全场 5 折"));
        assertTrue(MailSenderNoise.isMarketingMail("promotions@shop.com", "Special offer just for you"));
    }

    @Test
    void 真实客户的主题不能误杀() {
        assertFalse(MailSenderNoise.isMarketingMail("micki@nda-imports.com", "Re: NDA and quotation for silicone wristbands"));
        assertFalse(MailSenderNoise.isMarketingMail("buyer@acme-trading.com", "订单进度询问：请问 2000 pcs 什么时候发货？"));
    }

    @Test
    void 真实客户的企业邮箱不能误判() {
        assertFalse(MailSenderNoise.isNoise("info@acme-trading.com"));
        assertFalse(MailSenderNoise.isNoise("sales@acme-trading.com"));
        assertFalse(MailSenderNoise.isNoise("purchasing@buyer.co.uk"));
        assertFalse(MailSenderNoise.isNoise("micki@nda-imports.com"));
        assertFalse(MailSenderNoise.isNoise(null));
        assertFalse(MailSenderNoise.isNoise(""));
    }
}
