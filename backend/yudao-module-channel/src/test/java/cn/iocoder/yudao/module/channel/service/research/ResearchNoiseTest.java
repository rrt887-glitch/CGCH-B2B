package cn.iocoder.yudao.module.channel.service.research;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 背调历史噪声过滤（ZHISHU-04）：营销/系统域名要命中，真实企业域名不能误杀。
 */
class ResearchNoiseTest {

    private static final Pattern WEBSITE = Pattern.compile(ResearchNoise.sqlWebsitePattern());
    private static final Pattern COMPANY = Pattern.compile(ResearchNoise.sqlCompanyPattern());

    private static boolean isNoise(String website, String company) {
        return (website != null && WEBSITE.matcher(website).find())
                || (company != null && COMPANY.matcher(company).find());
    }

    @Test
    void 营销与系统域名算噪声() {
        assertTrue(isNoise("https://customeremail.microsoftrewards.com/", null));
        assertTrue(isNoise("https://users.temu.com/", null));
        assertTrue(isNoise("https://email2.office.com/", null));
        assertTrue(isNoise("https://intl.paypal.com/", null));
        assertTrue(isNoise("https://www.aliexpress.com/", null));
        assertTrue(isNoise("https://workos.com/", null));
        // SQL 里用 LOWER() 比较，这里模拟小写输入
        assertTrue(isNoise(null, "aliexpress"));
        assertTrue(isNoise(null, "workos"));
    }

    @Test
    void 真实客户域名不能误杀() {
        assertFalse(isNoise("https://orenmedical.com/", null));
        assertFalse(isNoise("https://acme-trading.com/", "Acme Trading LLC"));
        assertFalse(isNoise("https://www.nda-imports.co.uk/", "NDA Imports"));
        assertFalse(isNoise(null, "Lori Hart"));
    }
}
