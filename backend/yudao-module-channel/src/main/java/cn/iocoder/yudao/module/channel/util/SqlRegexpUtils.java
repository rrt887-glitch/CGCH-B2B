package cn.iocoder.yudao.module.channel.util;

import cn.hutool.core.util.StrUtil;

/**
 * MySQL 8 REGEXP 工具：把用户输入当成「单词」精确匹配（MAIL-06：搜 NDA 不再命中 Monday）。
 */
public final class SqlRegexpUtils {

    private SqlRegexpUtils() {
    }

    /** 适合按单词边界匹配的关键词：单个 2~32 位的 ASCII 字母/数字 */
    public static boolean isAsciiWord(String keyword) {
        String k = StrUtil.trimToNull(keyword);
        return k != null && k.matches("[A-Za-z0-9]{2,32}");
    }

    /** 转义 REGEXP 元字符，并用 \b 包住，匹配完整单词 */
    public static String wordRegexp(String keyword) {
        String k = StrUtil.trimToNull(keyword);
        if (k == null) {
            return "";
        }
        String escaped = k.replaceAll("([\\\\.^$|?*+()\\[\\]{}])", "\\\\$1");
        return "\\b" + escaped + "\\b";
    }
}
