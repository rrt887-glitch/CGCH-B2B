package cn.iocoder.yudao.module.channel.service.mail;

import cn.hutool.core.util.StrUtil;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 营销 / 平台通知类发件人识别（MAIL-01：收件箱被 LinkedIn / SHEIN / Walmart 等通知淹没）。
 *
 * 只按「发件人域名」和「明确的系统发件人前缀（no-reply / notification 等）」判断，
 * 不按 info@ / sales@ 这类可能是真实客户的企业邮箱判断，避免误伤询盘。
 */
public final class MailSenderNoise {

    private MailSenderNoise() {
    }

    /** 典型营销 / 平台通知域名（按后缀包含匹配） */
    private static final Set<String> NOISE_DOMAINS = Set.of(
            "linkedin.com", "instagram.com", "facebookmail.com", "facebook.com", "tiktok.com",
            "youtube.com", "x.com", "twitter.com", "pinterest.com", "snapchat.com",
            "shein.com", "temu.com", "aliexpress.com", "walmart.com", "amazon.com", "ebay.com",
            "alibaba.com", "aliexpress.us", "shopify.com", "shopifyemail.com", "klaviyo.com",
            "render.com", "artlist.io", "canva.com", "figma.com", "upwork.com", "fiverr.com",
            "hubspot.com", "mailchimp.com", "sendgrid.net", "mailgun.org", "constantcontact.com",
            "rsgsv.net", "mcsv.net", "notifyvisitors.com", "customer.io", "intercom-mail.com",
            "stripe.com", "paypal.com", "wise.com", "namecheap.com", "godaddy.com",
            "semrush.com", "ahrefs.com", "grammarly.com", "notion.so", "slack.com",
            // 平台自建的营销/通知子域（AUD-01：email@news.temuemail.com、security@account.meta.com 等）
            "temuemail.com", "meta.com", "instagrammail.com", "tiktokmail.com",
            "sheinemail.com", "walmartmail.com", "aliexpressmail.com", "paypalemail.com",
            "linkedinmail.com", "googlemailer.com");

    /** 明确的系统发件人前缀（本地部分） */
    private static final Pattern NOISE_LOCAL = Pattern.compile(
            "(?i)^(no-?reply|do-?not-?reply|donotreply|notification|notifications|notify|"
                    + "newsletter|newsletters|marketing|promo|promotions?|updates?|digest|system|"
                    + "mailer-daemon|postmaster|bounce|bounces|billing|invoice|receipts?|alerts?)(?:[._+-].*)?$");

    /** 营销/促销类主题词（发件人域名不认识时的兜底） */
    private static final Pattern MARKETING_SUBJECT = Pattern.compile(
            "(?i)(newsletter|promotional|promotion|unsubscribe|webinar|digest|special offer|limited time|"
                    + "flash sale|% off|折扣|特惠|促销|优惠券|限时|新品上市|退订|营销)");

    /** 是否为营销/通知邮件：域名/系统发件人命中，或主题明显是营销推广 */
    public static boolean isMarketingMail(String fromAddress, String subject) {
        if (isNoise(fromAddress)) {
            return true;
        }
        String sub = StrUtil.trimToNull(subject);
        return sub != null && MARKETING_SUBJECT.matcher(sub).find();
    }
    /** 发件人是否营销 / 平台通知 */
    public static boolean isNoise(String fromAddress) {
        String email = StrUtil.trimToNull(fromAddress);
        if (email == null) {
            return false;
        }
        String lower = email.toLowerCase(java.util.Locale.ROOT);
        int at = lower.lastIndexOf('@');
        if (at < 0) {
            return false;
        }
        String local = lower.substring(0, at);
        String domain = lower.substring(at + 1);
        for (String d : NOISE_DOMAINS) {
            if (domain.equals(d) || domain.endsWith("." + d)) {
                return true;
            }
        }
        return NOISE_LOCAL.matcher(local).matches();
    }

    /** SQL 用：发件人域名正则（LOWER(from_address) REGEXP） */
    public static String sqlDomainPattern() {
        return String.join("|", NOISE_DOMAINS.stream().sorted().toList());
    }

    /** SQL 用：本地部分前缀正则（LOWER(SUBSTRING_INDEX(from_address,'@',1)) REGEXP） */
    public static String sqlLocalPattern() {
        return "^(no-?reply|do-?not-?reply|donotreply|notification|notifications|notify|newsletter|newsletters|"
                + "marketing|promo|promotions?|updates?|digest|system|mailer-daemon|postmaster|bounce|bounces|"
                + "billing|invoice|receipts?|alerts?)([._+-].*)?$";
    }
}
