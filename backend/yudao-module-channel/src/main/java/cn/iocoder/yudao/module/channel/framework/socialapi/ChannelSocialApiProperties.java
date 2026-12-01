package cn.iocoder.yudao.module.channel.framework.socialapi;

import cn.hutool.core.util.StrUtil;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * SocialAPI.ai 接入配置（application.yaml 里 cgch.socialapi.*）。
 *
 * SocialAPI 是「官方 Meta Graph API 的托管连接器」：客户走 Facebook 官方授权页（零安装），
 * 它替我们持有 token，消息通过 webhook 推给我们、回复通过它的 API 发出。
 */
@Configuration
@ConfigurationProperties(prefix = "cgch.socialapi")
@Data
public class ChannelSocialApiProperties {

    /** 是否启用 */
    private boolean enabled = false;

    /** 平台 API Key（Bearer） */
    private String apiKey = "";

    /** Webhook 签名密钥（注册 endpoint 时返回的那 64 位字符串） */
    private String webhookSecret = "";

    /** API 根地址 */
    private String baseUrl = "https://api.social-api.ai";

    /** 授权回调路径 */
    private String callbackPath = "/admin-api/channel/socialapi/callback";

    /** 对外地址（拼回调地址用） */
    private String publicBase = "";

    public boolean ready() {
        return enabled && StrUtil.isNotBlank(apiKey);
    }
}
