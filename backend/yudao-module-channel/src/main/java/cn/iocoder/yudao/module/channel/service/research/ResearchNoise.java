package cn.iocoder.yudao.module.channel.service.research;

import java.util.List;

/**
 * 背调历史里的"非客户"记录识别（ZHISHU-04）。
 *
 * 智枢的万能线索条会把营销/系统邮件域名当成官网去背调，形成
 * customeremail.microsoftrewards.com、users.temu.com、intl.paypal.com 之类的噪声记录。
 * 这里按域名/品牌名做保守过滤，供「只看客户」筛选使用；真实企业域名不会被匹配。
 */
public final class ResearchNoise {

    private ResearchNoise() {
    }

    /** 营销 / 平台 / SaaS 通知域名与品牌（按域名后缀或品牌单词匹配） */
    static final List<String> NOISE_DOMAINS = List.of(
            "microsoftrewards.com", "temu.com", "office.com", "paypal.com", "aliexpress.com",
            "aliexpress.us", "workos.com", "linkedin.com", "facebook.com", "instagram.com",
            "shopify.com", "canva.com", "render.com", "artlist.io", "stripe.com", "godaddy.com",
            "namecheap.com", "semrush.com", "ahrefs.com", "grammarly.com", "slack.com",
            "notion.so", "upwork.com", "fiverr.com", "hubspot.com", "mailchimp.com",
            "sendgrid.net", "mailgun.org", "constantcontact.com", "google.com", "microsoft.com",
            "tiktok.com", "walmart.com", "amazon.com", "shein.com", "ebay.com", "x.com",
            "twitter.com", "youtube.com", "pinterest.com", "snapchat.com", "discord.com");

    /** 品牌名（公司名字段里出现整个单词时也视为噪声） */
    private static final List<String> NOISE_BRANDS = List.of(
            "aliexpress", "temu", "paypal", "workos", "linkedin", "facebook", "instagram",
            "shopify", "canva", "stripe", "grammarly", "upwork", "fiverr", "hubspot",
            "mailchimp", "youtube", "tiktok", "walmart", "amazon", "shein");

    /** 供 SQL 用：官网域名正则 */
    public static String sqlWebsitePattern() {
        // SQL 里用 LOWER(website) 比较，因此模式统一小写
        return "(" + NOISE_DOMAINS.stream()
                .map(d -> d.replace(".", "\\."))
                .reduce((a, b) -> a + "|" + b)
                .orElse("$^") + ")";
    }

    /** 供 SQL 用：公司名品牌单词正则 */
    public static String sqlCompanyPattern() {
        return "\\b(" + String.join("|", NOISE_BRANDS) + ")\\b";
    }
}
