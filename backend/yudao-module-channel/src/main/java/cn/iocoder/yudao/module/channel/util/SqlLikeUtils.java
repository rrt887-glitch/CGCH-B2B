package cn.iocoder.yudao.module.channel.util;

/**
 * LIKE 关键词转义。
 *
 * 用户输入里的 % 和 _ 在 SQL LIKE 里是通配符：会话里搜「%」会匹配全部（看起来像搜索失效），
 * 搜「100%」/「a_b」反而一条都搜不到。搜索前统一转义成字面量。
 */
public final class SqlLikeUtils {

    private SqlLikeUtils() {
    }

    /**
     * 转义 LIKE 通配符（MySQL 默认转义符为反斜杠）：
     * \ → \\，% → \%，_ → \_。
     */
    public static String escape(String keyword) {
        if (keyword == null || keyword.isEmpty()) {
            return keyword;
        }
        StringBuilder sb = new StringBuilder(keyword.length() + 8);
        for (int i = 0; i < keyword.length(); i++) {
            char c = keyword.charAt(i);
            if (c == '\\' || c == '%' || c == '_') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
