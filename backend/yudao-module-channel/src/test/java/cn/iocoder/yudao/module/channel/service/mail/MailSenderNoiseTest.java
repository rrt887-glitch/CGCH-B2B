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
    void 真实客户的企业邮箱不能误判() {
        assertFalse(MailSenderNoise.isNoise("info@acme-trading.com"));
        assertFalse(MailSenderNoise.isNoise("sales@acme-trading.com"));
        assertFalse(MailSenderNoise.isNoise("purchasing@buyer.co.uk"));
        assertFalse(MailSenderNoise.isNoise("micki@nda-imports.com"));
        assertFalse(MailSenderNoise.isNoise(null));
        assertFalse(MailSenderNoise.isNoise(""));
    }
}
