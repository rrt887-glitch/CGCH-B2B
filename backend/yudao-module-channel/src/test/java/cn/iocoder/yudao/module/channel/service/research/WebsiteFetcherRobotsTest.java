package cn.iocoder.yudao.module.channel.service.research;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * robots.txt 解析健壮性（ZHISHU-02：Shopify 站点 robots 里有纯 "#" 注释行，
 * 原来 split("#")[0] 会抛 Index 0 out of bounds for length 0）。
 */
class WebsiteFetcherRobotsTest {

    @Test
    void 纯注释行不能让解析崩溃() {
        WebsiteFetcher.Robots robots = WebsiteFetcher.Robots.parse("#\n# comment\nUser-agent: *\nDisallow: /private");
        assertFalse(robots.allowed("/private/x"));
        assertTrue(robots.allowed("/public"));
    }

    @Test
    void allow优先于同长度disallow() {
        WebsiteFetcher.Robots robots = WebsiteFetcher.Robots.parse(
                "User-agent: *\nDisallow: /private\nAllow: /private/ok");
        assertTrue(robots.allowed("/private/ok/x"));
        assertFalse(robots.allowed("/private/no"));
    }
}
