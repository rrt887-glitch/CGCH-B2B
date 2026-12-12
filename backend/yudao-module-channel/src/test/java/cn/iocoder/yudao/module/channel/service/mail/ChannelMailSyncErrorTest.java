package cn.iocoder.yudao.module.channel.service.mail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 收信失败原因友好化（OPS-05）：技术错误要翻译成可处理的动作。
 */
class ChannelMailSyncErrorTest {

    @Test
    void 授权类错误提示重新授权() {
        String msg = ChannelMailService.friendlySyncError("AUTHENTICATE failed: LOGIN failed");
        assertTrue(msg.contains("授权"), msg);
    }

    @Test
    void 超时与连接中断提示自动重试() {
        assertTrue(ChannelMailService.friendlySyncError("java.net.SocketTimeoutException: Read timed out").contains("自动重试"));
        assertTrue(ChannelMailService.friendlySyncError("Connection reset by peer").contains("自动重试"));
    }

    @Test
    void 限流提示稍后重试() {
        assertTrue(ChannelMailService.friendlySyncError("Too many simultaneous connections").contains("稍后"));
    }

    @Test
    void 其它错误原样返回() {
        assertEquals("server said no", ChannelMailService.friendlySyncError("server said no"));
    }
}
