package cn.iocoder.yudao.module.channel.service.mail;

import cn.hutool.core.util.StrUtil;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTML 正文转纯文本（用于摘要、初筛和纯文本备份）：
 * - 移除 script/style 标签及残留在纯文本中的内联 CSS 规则块
 * - 完整解码命名实体、十进制数字实体（&#26469; / &#000000026469;）与十六进制实体（&#x5C0A;）
 */
public final class HtmlText {

    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(?:x([0-9a-fA-F]{1,8})|0*([0-9]{1,8}));");
    private static final Pattern CSS_BLOCK = Pattern.compile(
            "(?is)(?:@media[^{]*\\{(?:[^{}]*|\\{[^{}]*\\})*\\})|(?:[a-z0-9_.*#,:\\s>+~\\[\\]\"'=-]{1,120}\\{[^}]{0,600}(?:font-size|border-collapse|mso-|line-height|margin|padding|display|color|width|text-decoration|background|vertical-align)[^}]{0,600}\\})");

    private HtmlText() {
    }

    /** 解码常见命名实体与十进制/十六进制数字 HTML 实体 */
    public static String decodeEntities(String input) {
        if (StrUtil.isBlank(input) || !input.contains("&")) {
            return StrUtil.nullToEmpty(input);
        }
        String s = input;
        Matcher m = NUMERIC_ENTITY.matcher(s);
        StringBuilder sb = new StringBuilder(s.length());
        while (m.find()) {
            String replacement = m.group(0);
            try {
                int cp = m.group(1) != null
                        ? Integer.parseInt(m.group(1), 16)
                        : Integer.parseInt(m.group(2), 10);
                if (cp >= 32 && cp <= 0x10FFFF && Character.isValidCodePoint(cp)) {
                    replacement = new String(Character.toChars(cp));
                } else if (cp == 9 || cp == 10 || cp == 13) {
                    replacement = " ";
                }
            } catch (NumberFormatException ignored) {
                // keep original if overflow
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString()
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
                // 零宽连接符/断字符、细空格：SHEIN/TikTok 等营销邮件里常见，展示出来就是一串乱码（AUD-08）
                .replace("&zwj;", "").replace("&zwnj;", "")
                .replace("&thinsp;", " ").replace("&ensp;", " ").replace("&emsp;", " ")
                .replace("&#8203;", "").replace("&#8204;", "").replace("&#8205;", "");
    }

    /** 清理纯文本中夹杂的 style/CSS 片段、残留标签与 HTML 实体 */
    public static String cleanPlainText(String raw) {
        if (StrUtil.isBlank(raw)) {
            return "";
        }
        String s = raw.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        if (s.contains("{") && s.contains("}")) {
            s = CSS_BLOCK.matcher(s).replaceAll(" ");
        }
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|tr|li|h[1-6])>", "\n")
                // 带大量内联样式的标签可能很长（>200 字符），原来会整段留在摘要里
                .replaceAll("<[^>]{1,4000}>", " ");
        s = decodeEntities(s);
        // 去掉零宽字符（U+200B~U+200D、U+FEFF），避免列表摘要里出现看不见但占位的乱码
        s = s.replaceAll("[\u200B-\u200D\uFEFF]", "");
        return s.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").trim();
    }

    public static String toText(String html) {
        if (StrUtil.isBlank(html)) {
            return "";
        }
        return cleanPlainText(html);
    }

    /** 列表摘要：取正文前若干字符，去掉引用的历史邮件、内联 CSS 与 HTML 实体 */
    public static String snippet(String text, String html, int max) {
        String body = StrUtil.isNotBlank(text) ? cleanPlainText(text) : toText(html);
        if (StrUtil.isBlank(body) && StrUtil.isNotBlank(html)) {
            body = toText(html);
        }
        StringBuilder sb = new StringBuilder();
        for (String line : body.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith(">")) {
                continue;
            }
            if (t.matches("(?i)^(on .+ wrote:|-{2,}\\s*original message\\s*-{2,}|在 .+ 写道[:：]?)$")) {
                break;
            }
            if (!t.isEmpty()) {
                sb.append(t).append(' ');
            }
            if (sb.length() >= max) {
                break;
            }
        }
        return StrUtil.maxLength(sb.toString().trim(), Math.max(20, max - 3));
    }

}
