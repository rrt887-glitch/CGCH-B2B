package cn.iocoder.yudao.module.channel.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlRegexpUtilsTest {

    @Test
    void 单词关键词才用边界匹配() {
        assertTrue(SqlRegexpUtils.isAsciiWord("NDA"));
        assertTrue(SqlRegexpUtils.isAsciiWord("nda"));
        assertTrue(SqlRegexpUtils.isAsciiWord("PI2026"));
        assertFalse(SqlRegexpUtils.isAsciiWord("求报价"));
        assertFalse(SqlRegexpUtils.isAsciiWord("a"));
        assertFalse(SqlRegexpUtils.isAsciiWord("acme-trade"));
    }

    @Test
    void 生成单词边界正则并转义元字符() {
        assertEquals("\\bNDA\\b", SqlRegexpUtils.wordRegexp("NDA"));
        assertEquals("\\bPI2026\\b", SqlRegexpUtils.wordRegexp(" PI2026 "));
        assertEquals("\\bA\\.B\\b", SqlRegexpUtils.wordRegexp("A.B"));
    }
}
