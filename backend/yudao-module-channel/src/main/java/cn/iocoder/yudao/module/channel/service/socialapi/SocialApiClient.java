package cn.iocoder.yudao.module.channel.service.socialapi;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.framework.socialapi.ChannelSocialApiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;

/**
 * SocialAPI.ai REST 客户端：只做 HTTP，不碰数据库。
 */
public class SocialApiClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    public static class SocialApiException extends RuntimeException {
        public SocialApiException(String message) {
            super(message);
        }
    }

    private static JsonNode call(ChannelSocialApiProperties cfg, String method, String path, JsonNode body) {
        String base = StrUtil.removeSuffix(StrUtil.blankToDefault(cfg.getBaseUrl(), "https://api.social-api.ai"), "/");
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + cfg.getApiKey())
                    .header("Accept", "application/json");
            if (body != null) {
                b.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            String text = r.body();
            JsonNode node = StrUtil.isBlank(text) ? JSON.createObjectNode() : JSON.readTree(text);
            if (r.statusCode() >= 400) {
                String code = node.path("error").path("code").asText("");
                String msg = node.path("error").path("message").asText("");
                if (StrUtil.isBlank(msg)) {
                    msg = node.path("message").asText("");
                }
                throw new SocialApiException("SocialAPI 请求失败(" + r.statusCode() + ")"
                        + (StrUtil.isBlank(code) ? "" : " " + code)
                        + (StrUtil.isBlank(msg) ? "" : "：" + msg));
            }
            return node;
        } catch (SocialApiException e) {
            throw e;
        } catch (Exception e) {
            throw new SocialApiException("SocialAPI 请求异常：" + e.getMessage());
        }
    }

    /** 新建品牌（一个租户一个） */
    public static String createBrand(ChannelSocialApiProperties cfg, String name) {
        ObjectNode body = JSON.createObjectNode().put("name", StrUtil.maxLength(name, 120));
        JsonNode r = call(cfg, "POST", "/v1/brands", body);
        return r.path("id").asText("");
    }

    /** 更新品牌名称（用于把历史 tenant-xxx 品牌同步为真实租户名；兼容 PATCH / PUT） */
    public static void updateBrand(ChannelSocialApiProperties cfg, String brandId, String name) {
        ObjectNode body = JSON.createObjectNode().put("name", StrUtil.maxLength(name, 120));
        try {
            call(cfg, "PATCH", "/v1/brands/" + brandId, body);
        } catch (SocialApiException e) {
            if (StrUtil.containsAny(e.getMessage(), "(404)", "(405)")) {
                call(cfg, "PUT", "/v1/brands/" + brandId, body);
            } else {
                throw e;
            }
        }
    }

    /** 删除品牌（租户到期超宽限期或删除时释放 SocialAPI 托管品牌，404 视为已删除） */
    public static void deleteBrand(ChannelSocialApiProperties cfg, String brandId) {
        if (StrUtil.isBlank(brandId)) {
            return;
        }
        try {
            call(cfg, "DELETE", "/v1/brands/" + brandId, null);
        } catch (SocialApiException e) {
            if (!StrUtil.contains(e.getMessage(), "(404)")) {
                throw e;
            }
        }
    }

    /** 列出全部品牌（SocialAPI 没有单查接口，只能列表后比对） */
    public static JsonNode listBrands(ChannelSocialApiProperties cfg) {
        return call(cfg, "GET", "/v1/brands", null);
    }

    /** 发起连接，返回授权地址 */
    public static JsonNode connect(ChannelSocialApiProperties cfg, String platform, String brandId,
            String redirectUri, String state) {
        ObjectNode body = JSON.createObjectNode();
        body.put("platform", platform);
        if (StrUtil.isNotBlank(brandId)) {
            body.put("brand_id", brandId);
        }
        body.put("redirect_uri", redirectUri);
        body.put("state", state);
        return call(cfg, "POST", "/v1/accounts/connect", body);
    }

    /** 读取等待选择的连接（Facebook 选 Page） */
    public static JsonNode pending(ChannelSocialApiProperties cfg, String connectionId) {
        return call(cfg, "GET", "/v1/accounts/pending/" + connectionId, null);
    }

    /** 选择 Page 完成连接 */
    public static JsonNode selectPages(ChannelSocialApiProperties cfg, String connectionId, ArrayNode pageIds) {
        ObjectNode body = JSON.createObjectNode();
        body.set("page_ids", pageIds);
        return call(cfg, "POST", "/v1/accounts/pending/" + connectionId + "/select", body);
    }

    /** 读取账号信息 */
    public static JsonNode getAccount(ChannelSocialApiProperties cfg, String accountId) {
        return call(cfg, "GET", "/v1/accounts/" + accountId, null);
    }

    /** 列出账号 */
    public static JsonNode listAccounts(ChannelSocialApiProperties cfg, String brandId) {
        String path = StrUtil.isBlank(brandId) ? "/v1/accounts" : "/v1/accounts?brand_id=" + brandId;
        return call(cfg, "GET", path, null);
    }

    /** 断开账号（404 视为已断开；405 时兼容 POST /disconnect） */
    public static void disconnect(ChannelSocialApiProperties cfg, String accountId) {
        if (StrUtil.isBlank(accountId)) {
            return;
        }
        try {
            call(cfg, "DELETE", "/v1/accounts/" + accountId, null);
        } catch (SocialApiException e) {
            if (StrUtil.contains(e.getMessage(), "(404)")) {
                return;
            }
            if (StrUtil.contains(e.getMessage(), "(405)")) {
                call(cfg, "POST", "/v1/accounts/" + accountId + "/disconnect", JSON.createObjectNode());
                return;
            }
            throw e;
        }
    }

    /** 在会话里发一条文本消息 */
    public static JsonNode sendMessage(ChannelSocialApiProperties cfg, String accountId, String conversationId, String text) {
        ObjectNode body = JSON.createObjectNode();
        if (StrUtil.isNotBlank(accountId)) {
            body.put("account_id", accountId);
        }
        body.put("text", text);
        return call(cfg, "POST", "/v1/inbox/conversations/" + conversationId + "/messages", body);
    }

    /** 回复 TikTok 评论（或给视频发一条评论） */
    public static JsonNode replyComment(ChannelSocialApiProperties cfg, String accountId, String postId,
            String commentId, String text) {
        ObjectNode body = JSON.createObjectNode();
        body.put("account_id", accountId);
        if (StrUtil.isNotBlank(commentId)) {
            body.put("comment_id", commentId);
        }
        body.put("text", text);
        return call(cfg, "POST", "/v1/inbox/comments/" + postId, body);
    }

    /** 读某个账号的会话列表（补偿同步用） */
    public static JsonNode listConversations(ChannelSocialApiProperties cfg, String accountId) {
        return call(cfg, "GET", "/v1/inbox/conversations?account_id=" + accountId + "&limit=50", null);
    }

    /** 读某会话的消息 */
    public static JsonNode listMessages(ChannelSocialApiProperties cfg, String conversationId) {
        return listMessages(cfg, null, conversationId);
    }

    /** 读某会话的消息（带上 account_id，兼容 SocialAPI 校验要求） */
    public static JsonNode listMessages(ChannelSocialApiProperties cfg, String accountId, String conversationId) {
        String query = StrUtil.isNotBlank(accountId) ? "?account_id=" + accountId + "&limit=30" : "?limit=30";
        return call(cfg, "GET", "/v1/inbox/conversations/" + conversationId + "/messages" + query, null);
    }

    /** 校验 webhook 签名（v2：HMAC-SHA256(secret, timestamp + "." + rawBody)） */
    public static boolean verifySignature(String secret, String timestamp, String signature, String rawBody) {
        if (StrUtil.isBlank(secret) || StrUtil.isBlank(timestamp) || StrUtil.isBlank(signature)) {
            return false;
        }
        try {
            long ts = Long.parseLong(timestamp.trim());
            if (Math.abs(System.currentTimeMillis() / 1000 - ts) > 300) {
                return false;
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
            return java.security.MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }
}
