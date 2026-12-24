package cn.iocoder.yudao.module.channel.service.dashboard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 经营分析「挖需求占比」「报价率」规则识别单测。
 */
class DashboardSignalDetectorTest {

    @Test
    void 识别明确采购数量并排除价格日期型号() {
        var m1 = DashboardSignalDetector.detectDemandQuantity("Hi, I need 500 pcs, please quote your best FOB price.");
        assertNotNull(m1);
        assertEquals("500 pcs", m1.tag());

        var m2 = DashboardSignalDetector.detectDemandQuantity("我们首单打算采购 200套，发到洛杉矶。");
        assertNotNull(m2);
        assertEquals("200套", m2.tag());

        // 价格、日期、型号、电话不应误识别为需求数量
        assertNull(DashboardSignalDetector.detectDemandQuantity("My budget is $500, model ES-008, delivery 2026-12-24."));
        assertNull(DashboardSignalDetector.detectDemandQuantity("Call me at +526561865788 please."));
    }

    @Test
    void 识别实际发送的报价内容与报价单附件() {
        var q1 = DashboardSignalDetector.detectQuoteSent("Here is our quotation: FOB $18.5/pc for 500 pcs.", null);
        assertNotNull(q1);

        var q2 = DashboardSignalDetector.detectQuoteSent("请查收附件", "ES-008_Quotation_2026.pdf");
        assertNotNull(q2);
        assertEquals("报价单附件", q2.tag());

        // 仅寒暄或仅提到报价词但无价格/附件不计为已报价
        assertNull(DashboardSignalDetector.detectQuoteSent("Thanks for your inquiry, we will send you a quote soon.", null));
    }
}
