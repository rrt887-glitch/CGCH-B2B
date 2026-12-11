package cn.iocoder.yudao.module.channel.service.lead;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 系统通知过滤：草稿 question 是 maxLength(原文, 250)，长文本也要能识别（FIX-01）。
 */
class LeadNoiseFilterTest {

    @Test
    void shopify订单通知_250字也要识别() {
        StringBuilder sb = new StringBuilder("Order #1001 confirmed. Thank you for shopping with us. ");
        while (sb.length() < 250) {
            sb.append("Item sku abc size M. ");
        }
        String question = sb.substring(0, 250);
        assertTrue(LeadNoiseFilter.isSystemNotificationText(question), "250 字的订单确认必须识别为系统通知");
    }

    @Test
    void 长正文_关键特征在后面时不误判() {
        // 前 240 字没有订单/状态词，只在末尾出现 → 不应判成系统通知
        StringBuilder sb = new StringBuilder("Hello, we are a distributor and want to know your catalog.");
        while (sb.length() < 300) {
            sb.append(" Please share your product list. ");
        }
        sb.append(" order confirmed");
        assertFalse(LeadNoiseFilter.isSystemNotificationText(sb.toString()));
    }

    @Test
    void 中文订单通知() {
        assertTrue(LeadNoiseFilter.isSystemNotificationText("您的订单已确认，订单号 1001，我们会尽快安排发货。"));
        assertTrue(LeadNoiseFilter.isSystemNotificationText("订单已取消：Order #1001"));
    }

    @Test
    void 验证码类短文本() {
        assertTrue(LeadNoiseFilter.isSystemNotificationText("Your verification code is 8848"));
        assertTrue(LeadNoiseFilter.isSystemNotificationText("登录验证码：6621，10 分钟内有效"));
    }

    @Test
    void 真实询价不能被误判() {
        assertFalse(LeadNoiseFilter.isSystemNotificationText("Hi, please send your best price for 2000 pcs silicone wristbands."));
        assertFalse(LeadNoiseFilter.isSystemNotificationText("请问这个订单的最小起订量是多少？我想下 500 个试单。"));
        assertFalse(LeadNoiseFilter.isSystemNotificationText(null));
    }
}
