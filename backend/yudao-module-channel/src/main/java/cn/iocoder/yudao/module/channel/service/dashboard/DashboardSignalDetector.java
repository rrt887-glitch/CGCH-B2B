package cn.iocoder.yudao.module.channel.service.dashboard;

import cn.hutool.core.util.StrUtil;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 经营分析指标高精度规则识别器（零 Token 成本、毫秒级全量计算）：
 * 1. 挖需求（客户明确表达采购数量）：识别带数量单位或采购量语境的数字，排除价格、日期、型号、电话等无关数字；
 * 2. 报价（业务员实际发送报价内容或报价单）：识别含价格/币种/贸易术语的报价正文或报价单附件。
 */
public final class DashboardSignalDetector {

    public record Match(String tag, String excerpt) {
    }

    /** 英文显式采购数量：如 500 pcs / 2,000 units / 10k sets / 2 containers / 300 kg */
    private static final Pattern EN_QTY_UNIT = Pattern.compile(
            "(?i)(?<![\\$€¥£\\w-])(\\d{1,3}(?:,\\d{3})+|\\d+(?:\\.\\d+)?\\s*[kK]?)\\s*"
                    + "(pcs|pieces?|units?|sets?|boxes?|cartons?|ctns?|pairs?|packs?|bags?|bottles?|rolls?|tons?|mt|kgs?|meters?|sqm|containers?|20ft|40ft|40hq|fcl)\\b");

    /** 英文采购语境 + 数量：如 qty: 500 / quantity 1000 / need 300 / order 200 */
    private static final Pattern EN_QTY_CTX = Pattern.compile(
            "(?i)\\b(?:qty|quantity|order\\s*qty|trial\\s*order|first\\s*order|initial\\s*order|need|want\\s*to\\s*buy|looking\\s*for)\\s*[:=]?\\s*"
                    + "(?:about|around|approx\\.?\\s*)?(\\d{1,3}(?:,\\d{3})+|\\d{2,6})(?!\\s*(?:usd|eur|rmb|cny|gbp|dollars?|\\$|€|¥|%|days?|weeks?|months?|years?|-\\d))\\b");

    /** 中文采购数量：如 500件 / 200套 / 3000个 / 10箱 / 2柜 */
    private static final Pattern ZH_QTY_UNIT = Pattern.compile(
            "(?<![¥￥\\d.-])(\\d{1,3}(?:,\\d{3})+|\\d+(?:\\.\\d+)?\\s*[万千百]?)\\s*"
                    + "(件|台|套|个|箱|批|吨|公斤|千克|米|卷|支|瓶|盒|条|双|只|组|柜)");

    /** 价格模式（用于在命中前排除把 "$500/pc"、"USD 500" 当数量） */
    private static final Pattern PRICE_PREFIX = Pattern.compile(
            "(?i)(?:\\$|€|¥|£|usd|eur|rmb|cny|gbp|price|cost|budget|pay)\\s*$");

    /** 报价关键词 */
    private static final Pattern QUOTE_KEYWORD = Pattern.compile(
            "(?i)(quotation|proforma\\s*invoice|\\bquote\\b|\\bPI\\b|price\\s*list|unit\\s*price|\\bFOB\\b|\\bCIF\\b|\\bEXW\\b|\\bDDP\\b|\\bDAP\\b|报价单|报价|单价|阶梯价|形式发票|含税价|出厂价)");

    /** 币种/价格数值信号 */
    private static final Pattern PRICE_VALUE = Pattern.compile(
            "(?i)(?:(?:\\$|€|¥|£|USD|EUR|RMB|CNY|GBP)\\s*\\d+(?:[.,]\\d+)?|\\d+(?:[.,]\\d+)?\\s*(?:USD|EUR|RMB|CNY|GBP|美元|美金|欧元|人民币|元)\\b|\\d+(?:\\.\\d+)?\\s*/\\s*(?:pc|pcs|unit|set|kg|件|台|套|个))");

    /** 报价单文件名关键词 */
    private static final Pattern QUOTE_FILE = Pattern.compile(
            "(?i)(quotation|quote|price\\s*list|proforma|\\bPI\\b|报价|价格表)");

    private DashboardSignalDetector() {
    }

    /** 识别客户来信中明确表达的采购数量，未命中返回 null */
    public static Match detectDemandQuantity(String rawText) {
        if (StrUtil.isBlank(rawText)) {
            return null;
        }
        String text = rawText.replaceAll("\\s+", " ").trim();
        // 先剔除日期与常见型号编码干扰（如 2026-12-24、ES-008、Model A100）
        String sanitized = text
                .replaceAll("\\b20\\d{2}[-/.]\\d{1,2}[-/.]\\d{1,2}\\b", " ")
                .replaceAll("\\b[A-Za-z]{1,4}-\\d{2,5}\\b", " ");

        Matcher m = EN_QTY_UNIT.matcher(sanitized);
        while (m.find()) {
            if (!isPriceContext(sanitized, m.start())) {
                String tag = m.group(1).trim() + " " + m.group(2).trim();
                return new Match(tag, snippetAround(text, m.group(0)));
            }
        }
        Matcher zh = ZH_QTY_UNIT.matcher(sanitized);
        while (zh.find()) {
            if (!isPriceContext(sanitized, zh.start())) {
                String tag = zh.group(1).trim() + zh.group(2).trim();
                return new Match(tag, snippetAround(text, zh.group(0)));
            }
        }
        Matcher ctx = EN_QTY_CTX.matcher(sanitized);
        while (ctx.find()) {
            if (!isPriceContext(sanitized, ctx.start())) {
                String tag = ctx.group(1).trim();
                return new Match(tag + " pcs", snippetAround(text, ctx.group(0)));
            }
        }
        return null;
    }

    /** 识别业务员/AI 发出的实际报价内容或报价单，未命中返回 null */
    public static Match detectQuoteSent(String rawText, String attachmentName) {
        if (StrUtil.isNotBlank(attachmentName) && QUOTE_FILE.matcher(attachmentName).find()) {
            return new Match("报价单附件", StrUtil.maxLength(attachmentName.trim(), 120));
        }
        if (StrUtil.isBlank(rawText)) {
            return null;
        }
        String text = rawText.replaceAll("\\s+", " ").trim();
        Matcher kw = QUOTE_KEYWORD.matcher(text);
        Matcher pv = PRICE_VALUE.matcher(text);
        boolean hasKw = kw.find();
        boolean hasPrice = pv.find();
        if (hasKw && hasPrice) {
            return new Match(kw.group(0).trim() + " · " + pv.group(0).trim(), snippetAround(text, pv.group(0)));
        }
        if (hasPrice && text.matches("(?i).*(?:/\\s*(?:pc|pcs|unit|set|kg|件|台|套|个)|per\\s+(?:pc|piece|unit|set)).*")) {
            return new Match("单价报价 · " + pv.group(0).trim(), snippetAround(text, pv.group(0)));
        }
        return null;
    }

    private static boolean isPriceContext(String s, int matchStart) {
        int from = Math.max(0, matchStart - 12);
        String before = s.substring(from, matchStart);
        return PRICE_PREFIX.matcher(before).find();
    }

    private static String snippetAround(String text, String needle) {
        int idx = text.toLowerCase().indexOf(needle.toLowerCase());
        if (idx < 0) {
            return StrUtil.maxLength(text, 120);
        }
        int start = Math.max(0, idx - 36);
        int end = Math.min(text.length(), idx + needle.length() + 54);
        String prefix = start > 0 ? "…" : "";
        String suffix = end < text.length() ? "…" : "";
        return prefix + text.substring(start, end).trim() + suffix;
    }

}
