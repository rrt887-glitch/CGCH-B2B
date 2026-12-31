package cn.iocoder.yudao.module.crm.service.customer;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 客户 remark 中「[商务黑板]」与派生列（archived / archived_reason / remind_cleared_date / deal_amount / deal_currency）
 * 之间的编解码器。解析规则与前端 deal-meta.ts 的 parseDealBoard / analyzeCustomerHealth 对齐：
 * <ul>
 *     <li>只解析以 [商务黑板] 开头的行，按 | 分段、按第一个 : 拆 key/value，value 为空的分段忽略；</li>
 *     <li>预估/金额：^(USD|EUR|GBP|CNY)?\s*([\d.]+)$（忽略大小写），金额解析失败忽略该字段；</li>
 *     <li>币种：仅 CNY/EUR/GBP/USD 生效；</li>
 *     <li>归档：v 为 1 / true / 以「暂缓」开头；暂缓(...) 内为原因，原因字段也可单独给出原因；</li>
 *     <li>免提醒：仅严格 YYYY-MM-DD 生效（与前端按日期字符串比较同日已免提醒的口径一致）。</li>
 * </ul>
 * 任何解析失败都不抛异常，只忽略对应字段。
 */
public final class CrmDealBoardCodec {

    public static final String BOARD_PREFIX = "[商务黑板]";

    private static final Pattern AMOUNT_PATTERN = Pattern.compile("^(USD|EUR|GBP|CNY)?\\s*([\\d.]+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARCHIVED_REASON_PATTERN = Pattern.compile("暂缓\\((.+)\\)");
    private static final Pattern DATE_PATTERN = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$");
    private static final Set<String> CURRENCIES = Set.of("CNY", "EUR", "GBP", "USD");
    /** deal_amount 列为 decimal(18,2)，超出范围的值不写入，避免写库溢出 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private static final int MAX_REASON_LENGTH = 255;
    private static final int MAX_CURRENCY_LENGTH = 8;

    private CrmDealBoardCodec() {
    }

    /**
     * 从 remark 解析出的商务黑板派生信息
     */
    public record Board(boolean archived, String archivedReason, LocalDate remindClearedDate,
                        BigDecimal dealAmount, String dealCurrency) {

        public static Board empty() {
            return new Board(false, null, null, null, null);
        }
    }

    /**
     * 解析 remark（null / 空 / 无商务黑板均返回空 Board，不抛异常）
     */
    public static Board parse(String rawRemark) {
        if (StrUtil.isEmpty(rawRemark)) {
            return Board.empty();
        }
        boolean archived = false;
        String archivedReason = null;
        LocalDate remindClearedDate = null;
        BigDecimal dealAmount = null;
        String dealCurrency = null;
        for (String rawLine : rawRemark.split("\\r?\\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (!line.startsWith(BOARD_PREFIX)) {
                continue;
            }
            String body = line.substring(BOARD_PREFIX.length()).trim();
            if (body.isEmpty()) {
                continue;
            }
            for (String seg : body.split("\\|")) {
                int idx = seg.indexOf(':');
                if (idx <= 0) {
                    continue;
                }
                String key = seg.substring(0, idx).trim();
                String value = seg.substring(idx + 1).trim();
                if (value.isEmpty()) {
                    continue;
                }
                switch (key) {
                    case "预估", "金额" -> {
                        Matcher m = AMOUNT_PATTERN.matcher(value);
                        if (m.matches()) {
                            String cur = m.group(1);
                            if (StrUtil.isNotBlank(cur)) {
                                dealCurrency = cur.toUpperCase(Locale.ROOT);
                            }
                            // 与前端一致：金额写法命中正则但数值非法时，视为「没有金额」（覆盖旧值）
                            dealAmount = parseAmount(m.group(2));
                        }
                    }
                    case "币种" -> {
                        String cur = value.toUpperCase(Locale.ROOT);
                        if (CURRENCIES.contains(cur)) {
                            dealCurrency = cur;
                        }
                    }
                    case "归档" -> {
                        archived = "1".equals(value) || "true".equals(value) || value.startsWith("暂缓");
                        Matcher rm = ARCHIVED_REASON_PATTERN.matcher(value);
                        if (rm.find() && StrUtil.isNotBlank(rm.group(1))) {
                            archivedReason = truncateReason(rm.group(1).trim());
                        }
                    }
                    case "原因" -> archivedReason = truncateReason(value);
                    // 非法/非 YYYY-MM-DD 的免提醒不落库（前端按日期字符串严格比较，等价格式为「未免提醒」）
                    case "免提醒" -> remindClearedDate = parseDate(value);
                    default -> {
                        // 产品 / 报价 / 样品 等不落派生列
                    }
                }
            }
        }
        if (dealCurrency != null && dealCurrency.length() > MAX_CURRENCY_LENGTH) {
            dealCurrency = null;
        }
        return new Board(archived, archivedReason, remindClearedDate, dealAmount, dealCurrency);
    }

    /**
     * 解析 remark 并把 5 个派生列写入实体（包含清空/重置）；返回解析结果
     */
    public static Board applyTo(CrmCustomerDO customer) {
        if (customer == null) {
            return Board.empty();
        }
        Board board = parse(customer.getRemark());
        customer.setArchived(board.archived());
        customer.setArchivedReason(board.archivedReason());
        customer.setRemindClearedDate(board.remindClearedDate());
        customer.setDealAmount(board.dealAmount());
        customer.setDealCurrency(board.dealCurrency());
        return board;
    }

    private static BigDecimal parseAmount(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        try {
            BigDecimal amount = new BigDecimal(raw);
            if (amount.abs().compareTo(MAX_AMOUNT) > 0) {
                return null;
            }
            return amount;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || !DATE_PATTERN.matcher(raw).matches()) {
            return null;
        }
        try {
            return LocalDate.parse(raw, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static String truncateReason(String reason) {
        if (reason == null) {
            return null;
        }
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }

}
