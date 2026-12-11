package cn.iocoder.yudao.module.channel.service.lead;

import cn.hutool.core.util.StrUtil;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0 成本确定性噪声/营销/系统通知/伪装垃圾信过滤器（进线第一道防线）：
 * - 在调用大模型之前直接拦截验证码、社交通知、系统账单、广告推广、实体编码混淆垃圾信与乱码；
 * - 避免明显非采购来信污染「待甄别来信」池；
 * - 对带有明确外贸询盘词的正常企业来信保持高召回，不误杀真实买家。
 */
public final class LeadNoiseFilter {

    private LeadNoiseFilter() {
    }

    public record NoiseVerdict(boolean noise, String category, String reason) {
        public static NoiseVerdict pass() {
            return new NoiseVerdict(false, null, null);
        }

        public static NoiseVerdict reject(String category, String reason) {
            return new NoiseVerdict(true, category, reason);
        }
    }

    /** 系统通知 / 营销群发 / 自动发件人前缀 */
    private static final Pattern NOISE_LOCAL_PART = Pattern.compile(
            "(?i)(?:^|[._+-])(no-?reply|do-?not-?reply|donotreply|mailer-daemon|postmaster|bounce|bounces|"
                    + "notification|notifications|notify|autoreply|auto-?reply|security|verify|verification|"
                    + "alert|alerts|account|accounts|account-security|msa|newsletter|newsletters|marketing|"
                    + "promo|promotions?|rewards?|microsoftrewards|billing|invoice-noreply|digest|updates?|"
                    + "edm|campaign|unsubscribe|daemon|robot|mailbot|system|news|offers?|deals?)(?:$|[._+-])"
                    + "|^sender\\d+$");

    /** 典型社媒/平台通知/营销群发域名（含子域名匹配） */
    private static final Set<String> NOISE_DOMAINS = Set.of(
            "mail.instagram.com", "instagram.com",
            "facebookmail.com", "mail.facebook.com", "facebook.com",
            "e.linkedin.com", "notifications.linkedin.com", "messages-noreply.linkedin.com",
            "mail.tiktok.com", "tiktok.com",
            "notifications.google.com", "accounts.google.com",
            "communication.microsoft.com", "accountprotection.microsoft.com", "microsoftrewards.com",
            "mail.twitter.com", "x.com", "twitter.com",
            "youtube.com", "pinterest.com", "snapchat.com", "discord.com",
            "amazonses.com", "sendgrid.net", "mailchimp.com", "mcsv.net", "rsgsv.net",
            "constantcontact.com", "hubspotemail.net", "mailgun.org"
    );

    /** 营销/系统通知子域前缀 */
    private static final Pattern NOISE_SUBDOMAIN = Pattern.compile(
            "(?i)^(customeremail|communication|notifications?|notify|newsletter|marketing|promo|edm|alerts?|security|verify|letter\\d+)\\.");

    /** 平台系统通知的"订单/发货/物流"词 + "状态变更"词（同时出现且文本很短才判为通知，避免误杀真实询价） */
    private static final Pattern NOTICE_TOPIC = Pattern.compile(
            "(?i)(order|orders|shipment|delivery|invoice|receipt|tracking|parcel|courier|payment|"
                    + "订单|发货|物流|快递|运单|付款|收款|支付|账单)");
    private static final Pattern NOTICE_STATUS = Pattern.compile(
            "(?i)(confirmed|cancell?ed|canceled|shipped|delivered|dispatched|placed|paid|refunded|"
                    + "on its way|out for delivery|ready for pickup|"
                    + "已确认|已取消|已发货|已签收|已送达|已支付|支付成功|收款成功|订单完成|订单已创建|取消成功)");

    /**
     * IM 渠道的系统/平台通知（Shopify/独立站订单确认、取消、发货、收款、验证码等）。
     * 这类消息不该触发 AI 接待、也不该进「待你处理」，否则会把真实客询淹没。
     */
    public static boolean isSystemNotificationText(String text) {
        String t = StrUtil.trimToNull(text);
        if (t == null) {
            return false;
        }
        // 长正文只看前 240 字：草稿里的 question 是 maxLength(原文, 250)，
        // 原来直接因 250 > 240 返回 false，导致 Shopify 订单通知仍留在「待你处理」。
        // 通知的"订单号 + 状态变更"一定出现在开头，长正文也只检查开头，避免误杀真实长邮件。
        if (t.length() > 240) {
            t = t.substring(0, 240);
        }
        if (VERIFY_PATTERN.matcher(t).find()) {
            return true;
        }
        return NOTICE_TOPIC.matcher(t).find() && NOTICE_STATUS.matcher(t).find();
    }

    /** 高滥用垃圾域后缀 */
    private static final Set<String> SPAM_TLDS = Set.of("icu", "buzz", "cfd", "sbs", "click", "top", "xyz");

    /** 验证码 / 登录安全提醒 / 账户验证关键词 */
    private static final Pattern VERIFY_PATTERN = Pattern.compile(
            "(?i)(verify your (profile|email|account|identity)|confirm your (identity|email|account)|"
                    + "use the following code|verification code|security code|one-time (password|code)|\\bOTP\\b|"
                    + "someone tried to log in|unusual sign-?in|new sign-?in|reset your password|two-factor|"
                    + "验证码|动态口令|登录提醒|异地登录|安全提醒|账号验证|身份验证|重置密码)");

    /** 明显广告 / 福利推广 / 退订群发关键词 */
    private static final Pattern MARKETING_SUBJECT_PATTERN = Pattern.compile(
            "(?i)(\\[\\s*AD\\s*]|【广告】|\\[广告]|福利源源不断|限时优惠|限时特惠|免费领取|立即领取|优惠券|抽奖|中奖|"
                    + "特价促销|新品促销|会员福利|积分兑换|账单提醒|月度账单|周报摘要|"
                    + "special offer|limited time offer|flash sale|weekly digest|monthly newsletter|claim your reward)");

    private static final Pattern MARKETING_BODY_PATTERN = Pattern.compile(
            "(?i)(unsubscribe|opt[\\s-]?out|manage your email preferences|view (this email )?in (your )?browser|"
                    + "退订|取消订阅|不想再收到|点击退订|福利源源不断|积分兑换|会员专享)");

    /** 伪装品牌 / 连字符混淆垃圾邮件（如 淘-宝-邀-请、=顺丰速运=、邀-请-函） */
    private static final Pattern SPOOFED_SPAM_PATTERN = Pattern.compile(
            "(?i)(淘[\\s\\-_=*]+宝|邀[\\s\\-_=*]+请[\\s\\-_=*]+函|顺[\\s\\-_=*]*丰[\\s\\-_=*]*速[\\s\\-_=*]*运|"
                    + "微[\\s\\-_=*]+信[\\s\\-_=*]+官[\\s\\-_=*]+方|支[\\s\\-_=*]+付[\\s\\-_=*]+宝|"
                    + "京[\\s\\-_=*]+东[\\s\\-_=*]+官[\\s\\-_=*]+方|天[\\s\\-_=*]+猫[\\s\\-_=*]+邀|"
                    + "^=[^=]{2,16}=$)");

    /** HTML 数字实体混淆（正常邮件不会在文本中连续出现 4 个以上 &#x...; 或 &#000...;） */
    private static final Pattern ENTITY_OBFUSCATION = Pattern.compile("&#(?:x[0-9a-fA-F]{2,8}|0*\\d{4,12});");

    /** 键盘乱敲 / 同字符连续重复（如 dddddddddddd） */
    private static final Pattern REPEATED_CHAR_GIBBERISH = Pattern.compile("(.)\\1{9,}");

    /** B2B 强采购询盘信号（命中时可保护正常客户不被宽泛营销规则误杀） */
    private static final Pattern STRONG_BUYER_INTENT = Pattern.compile(
            "(?i)(\\b(rfq|moq|fob|cif|ddp|exw|quotation|quote|price list|catalog|catalogue|wholesale|distributor|"
                    + "oem|odm|sample order|bulk order|purchase order|lead time|inquiry|enquiry)\\b|"
                    + "询价|报价单|采购需求|起订量|拿样|打样|贴牌|定制加工|批发价|产品目录)");

    /**
     * 评估一封来信（或线索快照）是否属于营销 / 系统通知 / 验证码 / 伪装垃圾信。
     *
     * @param fromAddress 发件邮箱
     * @param fromName    发件人名称
     * @param subject     主题
     * @param body        纯文本正文或摘要
     * @param rawText     未解码前的原始文本/HTML（用于检测实体混淆垃圾信，可为 null）
     */
    public static NoiseVerdict evaluateMail(String fromAddress, String fromName,
                                            String subject, String body, String rawText) {
        String email = StrUtil.nullToEmpty(fromAddress).trim().toLowerCase(Locale.ROOT);
        String name = StrUtil.nullToEmpty(fromName).trim();
        String subj = StrUtil.nullToEmpty(subject).trim();
        String text = StrUtil.nullToEmpty(body).trim();
        String raw = StrUtil.blankToDefault(rawText, text);
        String combined = subj + "\n" + text;

        // 1. 强特征：发件人地址命中系统通知/营销群发前缀或平台通知域
        if (!email.isEmpty() && email.contains("@")) {
            int at = email.lastIndexOf('@');
            String local = email.substring(0, at);
            String domain = email.substring(at + 1);

            if (NOISE_LOCAL_PART.matcher(local).find()) {
                return NoiseVerdict.reject("系统通知/自动发件", "发件人地址「" + email + "」属于系统自动通知或营销群发账号");
            }
            if (isNoiseDomain(domain)) {
                return NoiseVerdict.reject("平台通知/营销群发", "发件域名「" + domain + "」属于社交平台通知或营销群发通道");
            }
            if (NOISE_SUBDOMAIN.matcher(domain).find()) {
                return NoiseVerdict.reject("平台通知/营销群发", "发件子域名「" + domain + "」属于系统通知或营销推送域");
            }
        }

        // 2. 强特征：HTML 数字实体混淆垃圾信（如 &#x5C0A; / &#000000000000026469;）
        if (countMatches(ENTITY_OBFUSCATION, raw) >= 4 || countMatches(ENTITY_OBFUSCATION, combined) >= 4) {
            return NoiseVerdict.reject("伪装垃圾信", "正文包含大量 HTML 数字实体编码混淆，属于典型垃圾群发特征");
        }

        // 3. 强特征：伪装品牌 / 连字符规避检测（如 淘-宝-邀-请、=顺丰速运=、邀-请-函）
        if (SPOOFED_SPAM_PATTERN.matcher(name).find() || SPOOFED_SPAM_PATTERN.matcher(subj).find()) {
            return NoiseVerdict.reject("伪装垃圾信", "发件人或主题含伪装品牌/连字符混淆特征（如仿冒通知或邀请函）");
        }

        // 4. 强特征：验证码 / 登录安全提醒 / 账号验证
        if (VERIFY_PATTERN.matcher(combined).find()) {
            return NoiseVerdict.reject("验证码/安全通知", "内容命中登录提醒、身份验证或验证码特征");
        }

        // 5. 高滥用垃圾域 + 异常发件名/无真实询盘意图
        if (!email.isEmpty() && email.contains("@")) {
            String domain = email.substring(email.lastIndexOf('@') + 1);
            String tld = domain.contains(".") ? domain.substring(domain.lastIndexOf('.') + 1) : "";
            if (SPAM_TLDS.contains(tld) && !STRONG_BUYER_INTENT.matcher(combined).find()) {
                return NoiseVerdict.reject("可疑垃圾域", "发件域名后缀「." + tld + "」为高频垃圾邮件域且正文无明确采购意图");
            }
        }

        // 6. 乱码 / 键盘乱敲测试信（如 "ffjck | dddddddddddddddd"）
        if (!STRONG_BUYER_INTENT.matcher(combined).find() && isGibberish(subj, text)) {
            return NoiseVerdict.reject("无意义乱码", "正文为重复字符或无意义测试乱码，无真实采购意图");
        }

        // 7. 广告/福利推广/退订类群发邮件（若同时包含明确外贸采购词则放行给 AI 复核）
        boolean hasBuyerIntent = STRONG_BUYER_INTENT.matcher(combined).find();
        if (!hasBuyerIntent) {
            if (MARKETING_SUBJECT_PATTERN.matcher(subj).find()) {
                return NoiseVerdict.reject("营销广告", "主题命中广告推广/福利通知特征（如 [AD]、促销、福利等）");
            }
            if (MARKETING_BODY_PATTERN.matcher(text).find()) {
                return NoiseVerdict.reject("营销广告", "正文包含退订/群发营销特征且未见真实采购询盘信号");
            }
        }

        return NoiseVerdict.pass();
    }

    /** 评估即时消息（WhatsApp / 社媒）是否为明显乱码或纯验证码通知 */
    public static NoiseVerdict evaluateChat(String content) {
        String text = StrUtil.nullToEmpty(content).trim();
        if (text.isEmpty()) {
            return NoiseVerdict.pass();
        }
        if (STRONG_BUYER_INTENT.matcher(text).find()) {
            return NoiseVerdict.pass();
        }
        if (VERIFY_PATTERN.matcher(text).find()) {
            return NoiseVerdict.reject("验证码/安全通知", "消息内容为验证码或系统安全通知");
        }
        if (isGibberish("", text)) {
            return NoiseVerdict.reject("无意义乱码", "消息为连续重复字符或无意义乱码");
        }
        return NoiseVerdict.pass();
    }

    private static boolean isNoiseDomain(String domain) {
        if (NOISE_DOMAINS.contains(domain)) {
            return true;
        }
        String[] parts = domain.split("\\.");
        for (int i = 1; i < parts.length - 1; i++) {
            String parent = String.join(".", java.util.Arrays.copyOfRange(parts, i, parts.length));
            if (NOISE_DOMAINS.contains(parent)) {
                return true;
            }
        }
        return false;
    }

    private static int countMatches(Pattern p, String text) {
        if (StrUtil.isBlank(text)) {
            return 0;
        }
        Matcher m = p.matcher(text);
        int count = 0;
        while (m.find()) {
            count++;
            if (count >= 4) {
                return count;
            }
        }
        return count;
    }

    private static boolean isGibberish(String subject, String body) {
        String joined = (StrUtil.nullToEmpty(subject) + " " + StrUtil.nullToEmpty(body)).trim();
        if (joined.isEmpty()) {
            return false;
        }
        if (REPEATED_CHAR_GIBBERISH.matcher(joined).find()) {
            return true;
        }
        // 纯拉丁字母短文本且无任何元音/无空格的键盘乱敲（如 "ffjck"）
        String compact = joined.replaceAll("[\\s|:\\-_/.,!?;]+", "");
        if (compact.length() >= 4 && compact.length() <= 32 && compact.matches("^[a-zA-Z]+$")) {
            long vowels = compact.toLowerCase(Locale.ROOT).chars()
                    .filter(c -> c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y')
                    .count();
            if (vowels == 0) {
                return true;
            }
        }
        return false;
    }

}
