package cn.iocoder.yudao.module.channel.service.mail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlTextTest {

    @Test
    void 长内联样式的标签也要清干净() {
        String html = "<div style=\"color:transparent;font-size:0;line-height:0;width:900px;height:0;overflow:hidden;"
                + "mso-hide:all;display:none;visibility:hidden;opacity:0\">隐藏内容</div>正常文字";
        String text = HtmlText.toText(html);
        assertFalse(text.contains("<div"), text);
        assertFalse(text.contains("style="), text);
        assertTrue(text.contains("隐藏内容"), text);
        assertTrue(text.contains("正常文字"), text);
    }

    @Test
    void 零宽字符与特殊空格清理() {
        String text = HtmlText.toText("SHEIN&zwj;TikTok a&thinsp;b");
        assertTrue(text.contains("SHEINTikTok"), text);
        assertTrue(text.contains("a b"), text);
        assertFalse(text.contains("\u200D"), text);
    }

    @Test
    void 注释与实体清理() {
        String text = HtmlText.toText("<!-- 隐藏 --><p>Hello&nbsp;NDA &gt; ok</p>");
        assertFalse(text.contains("<!--"), text);
        assertFalse(text.contains("&nbsp;"), text);
        assertTrue(text.contains("NDA"), text);
    }
}
