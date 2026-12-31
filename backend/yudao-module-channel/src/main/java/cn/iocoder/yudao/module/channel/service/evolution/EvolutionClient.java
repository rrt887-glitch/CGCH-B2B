package cn.iocoder.yudao.module.channel.service.evolution;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.framework.oauth.ChannelOAuthProperties;
import cn.iocoder.yudao.module.channel.service.whatsapp.WaGraphClient.WaApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Evolution API v2 接口（https://github.com/evolution-foundation/evolution-api）：建实例、取二维码 / 配对码、查连接状态、
 * 查号码是否注册 WhatsApp、发文本 / 媒体、下载媒体、退出与删除实例。请求头 apikey 为全局 API Key。
 */
public final class EvolutionClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** 推送里我们自己的校验头 */
    public static final String TOKEN_HEADER = "x-cgch-token";

    private EvolutionClient() {
    }

    private static JsonNode call(ChannelOAuthProperties.Evolution c, String method, String path, Object body, int timeoutSec) {
        String base = StrUtil.removeSuffix(StrUtil.trim(c.getBaseUrl()), "/");
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(timeoutSec))
                    .header("apikey", c.getApiKey()).header("Accept", "application/json");
            if (body == null) {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                b.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            }
            HttpResponse<String> resp = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode json;
            try {
                json = StrUtil.isBlank(resp.body()) ? JSON.createObjectNode() : JSON.readTree(resp.body());
            } catch (Exception e) {
                json = JSON.createObjectNode().put("message", StrUtil.maxLength(resp.body(), 200));
            }
            if (resp.statusCode() >= 300 || (json.isObject() && json.path("error").asBoolean(false) && json.has("message")
                    && !json.has("instance"))) {
                throw new WaApiException("WhatsApp 扫码服务：" + errorText(json, resp.statusCode()));
            }
            return json;
        } catch (WaApiException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WaApiException("请求被中断");
        } catch (Exception e) {
            throw new WaApiException("无法连接 WhatsApp 扫码服务：" + StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    /** 错误信息形如 {"status":400,"error":"Bad Request","response":{"message":["..."]}} 或 {"error":true,"message":"..."} */
    private static String errorText(JsonNode json, int status) {
        JsonNode m = json.path("response").path("message");
        String text = firstMessage(m);
        if (text != null) {
            return text;
        }
        // 顶层 message 也可能是数组（如 [{"message":["..."]}] 或 {"message":["..."]}），取第一项更可读
        text = firstMessage(json.path("message"));
        if (text != null) {
            return text;
        }
        return "HTTP " + status;
    }

    /** 取 message 字段（字符串或数组首项）；不是文本也不是数组时返回 null */
    private static String firstMessage(JsonNode m) {
        if (m == null || m.isMissingNode() || m.isNull()) {
            return null;
        }
        if (m.isArray()) {
            if (m.isEmpty()) {
                return null;
            }
            JsonNode first = m.path(0);
            return first.isTextual() ? first.asText() : first.toString();
        }
        return m.isTextual() ? m.asText() : null;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    // ==================== 实例与连接 ====================

    /** 二维码（data:image/png;base64,...）与配对码；连接成功后都为空 */
    public record QrCode(String base64, String pairingCode) {
        static QrCode of(JsonNode n) {
            JsonNode q = n.has("qrcode") ? n.path("qrcode") : n;
            return new QrCode(StrUtil.emptyToNull(q.path("base64").asText(null)), StrUtil.emptyToNull(q.path("pairingCode").asText(null)));
        }
    }

    public record Created(String token, QrCode qr) {
    }

    /** Webhook 订阅事件：含消息、连接状态，以及联系人/会话改备注事件 */
    private static final java.util.List<String> WEBHOOK_EVENTS = java.util.List.of(
            "CONNECTION_UPDATE", "MESSAGES_UPSERT", "MESSAGES_UPDATE", "MESSAGES_SET",
            "CONTACTS_UPSERT", "CONTACTS_UPDATE", "CHATS_UPSERT", "CHATS_UPDATE");

    /**
     * 建实例并开始连接。传号码时返回 8 位配对码（在手机 WhatsApp「关联设备 → 改用电话号码关联」输入），否则返回二维码。
     *
     * @param webhookUrl  推送地址
     * @param webhookToken 推送时带的校验头
     */
    public static Created createInstance(ChannelOAuthProperties.Evolution c, String name, String number,
                                         String webhookUrl, String webhookToken) {
        ObjectNode body = JSON.createObjectNode();
        body.put("instanceName", name);
        body.put("integration", "WHATSAPP-BAILEYS");
        body.put("qrcode", true);
        if (StrUtil.isNotBlank(number)) {
            body.put("number", number);
        }
        body.put("groupsIgnore", false); // 接收群聊消息（群聊的 AI 回复默认关闭，按群手动开启）
        body.put("rejectCall", false);
        body.put("alwaysOnline", false);
        body.put("readMessages", false);
        body.put("readStatus", false);
        body.put("syncFullHistory", true); // 关联时让手机同步全部聊天记录（不只是最近的），与原网站一致
        ObjectNode w = body.putObject("webhook");
        w.put("enabled", true);
        w.put("url", webhookUrl);
        w.put("byEvents", false);
        w.put("base64", false);
        w.putObject("headers").put(TOKEN_HEADER, webhookToken);
        ArrayNode ev = w.putArray("events");
        WEBHOOK_EVENTS.forEach(ev::add);
        JsonNode r = call(c, "POST", "/instance/create", body, 60);
        return new Created(r.path("hash").asText(null), QrCode.of(r));
    }

    /**
     * 为历史已连接的实例补全 Webhook 订阅事件（例如新增的 CONTACTS_UPDATE / CHATS_UPDATE 改备注推送），无需重新扫码。
     * 返回是否做了更新。
     */
    public static boolean ensureWebhookEvents(ChannelOAuthProperties.Evolution c, String name,
                                              String webhookUrl, String webhookToken) {
        if (StrUtil.hasBlank(name, webhookUrl, webhookToken)) {
            return false;
        }
        JsonNode cur = call(c, "GET", "/webhook/find/" + enc(name), null, 30);
        java.util.Set<String> existing = new java.util.HashSet<>();
        JsonNode evNode = cur.path("events");
        if (evNode.isArray()) {
            evNode.forEach(x -> existing.add(x.asText("")));
        }
        if (existing.containsAll(WEBHOOK_EVENTS) && cur.path("enabled").asBoolean(false)) {
            return false;
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode w = body.putObject("webhook");
        w.put("enabled", true);
        w.put("url", webhookUrl);
        w.put("webhookByEvents", false);
        w.put("webhookBase64", false);
        w.putObject("headers").put(TOKEN_HEADER, webhookToken);
        ArrayNode ev = w.putArray("events");
        WEBHOOK_EVENTS.forEach(ev::add);
        call(c, "POST", "/webhook/set/" + enc(name), body, 30);
        return true;
    }

    /** 连接状态：open、connecting、close；实例不存在返回 null */
    public static String connectionState(ChannelOAuthProperties.Evolution c, String name) {
        try {
            return StrUtil.emptyToNull(call(c, "GET", "/instance/connectionState/" + enc(name), null, 15)
                    .path("instance").path("state").asText(null));
        } catch (WaApiException e) {
            if (StrUtil.containsAnyIgnoreCase(e.getMessage(), "does not exist", "not found", "HTTP 404")) {
                return null;
            }
            throw e;
        }
    }

    /** 连接中时取最新的二维码 / 配对码（二维码约 20 秒刷新一次） */
    public static QrCode currentQr(ChannelOAuthProperties.Evolution c, String name) {
        return QrCode.of(call(c, "GET", "/instance/connect/" + enc(name), null, 30));
    }

    /**
     * 设置这个实例的出口代理（Evolution v2 的 POST /proxy/set/{instanceName}）。
     * 每家客户用自己的代理 IP，一家群发被风控时不会牵连同服务器上的其他客户。
     * 必须在手机扫码确认之前设置好，连接建立后按新代理生效需要重新连接。
     */
    public static void setProxy(ChannelOAuthProperties.Evolution c, String name, ProxyConfig p) {
        // 注意：Evolution 运行时校验的字段是 host / port / protocol / username / password
        // （官方 openapi 里写的 proxyHost/proxyPort/proxyProtocol 是错的，照那样发会被 400 拒绝）
        ObjectNode body = JSON.createObjectNode();
        body.put("enabled", p != null && p.enabled());
        if (p != null && p.enabled()) {
            body.put("host", p.host());
            body.put("port", String.valueOf(p.port())); // Evolution 要字符串
            body.put("protocol", p.protocol());
            if (StrUtil.isNotBlank(p.username())) {
                body.put("username", p.username());
                body.put("password", p.password());
            }
        }
        call(c, "POST", "/proxy/set/" + enc(name), body, 20);
    }

    /** 出口代理配置；enabled 为 false 表示直接用服务器 IP */
    public record ProxyConfig(boolean enabled, String host, Integer port, String protocol, String username, String password) {
    }

    public record Info(String ownerJid, String profileName, String connectionStatus) {
    }

    public static Info fetchInstance(ChannelOAuthProperties.Evolution c, String name) {
        JsonNode r = call(c, "GET", "/instance/fetchInstances?instanceName=" + enc(name), null, 15);
        JsonNode i = r.isArray() ? r.path(0) : r;
        if (i.has("instance")) {
            i = i.path("instance");
        }
        return new Info(StrUtil.emptyToNull(i.path("ownerJid").asText(null)), StrUtil.emptyToNull(i.path("profileName").asText(null)),
                StrUtil.emptyToNull(StrUtil.blankToDefault(i.path("connectionStatus").asText(null), i.path("status").asText(null))));
    }

    /** 删除实例（连接中或已连接时 Evolution 会先退出手机上的关联设备）；实例不存在时忽略 */
    public static void deleteInstance(ChannelOAuthProperties.Evolution c, String name) {
        try {
            call(c, "DELETE", "/instance/delete/" + enc(name), null, 30);
        } catch (WaApiException e) {
            if (!StrUtil.containsAnyIgnoreCase(e.getMessage(), "does not exist", "not found", "HTTP 404")) {
                throw e;
            }
        }
    }

    // ==================== 消息 ====================

    /**
     * 查询号码是否注册了 WhatsApp（Evolution v2：POST /chat/whatsappNumbers/{instance}）。
     * <p>
     * 只有响应里明确匹配到该号码、且 exists 是布尔值时才返回 true / false；缺项、非布尔、畸形响应返回 null，
     * 由调用方按「暂时无法验证」处理（绝不能把 null 当成未注册）。HTTP 错误 / 超时抛 {@link WaApiException}。
     *
     * @param digits     纯数字国际号码（含国家码）
     * @param instance   Evolution 实例名（即渠道账号的 phoneNumberId）
     */
    public static Boolean checkNumber(ChannelOAuthProperties.Evolution c, String instance, String digits) {
        ObjectNode body = JSON.createObjectNode();
        body.putArray("numbers").add(digits);
        JsonNode r = call(c, "POST", "/chat/whatsappNumbers/" + enc(instance), body, 10);
        return parseNumberCheck(r, digits);
    }

    /**
     * 解析号码注册状态查询的响应；兼容顶层数组 [{exists,jid,number,...}] 与 {numbers:[...]} 两种包装。
     * 匹配 number 字段或 jid 中的数字部分；只有 exists 是布尔值才返回，否则 null。
     */
    static Boolean parseNumberCheck(JsonNode root, String phone) {
        String target = phone == null ? "" : phone.replaceAll("\\D", "");
        if (root == null || target.isEmpty()) {
            return null;
        }
        JsonNode list = root.isArray() ? root : root.path("numbers");
        if (!list.isArray()) {
            return null;
        }
        for (JsonNode item : list) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String number = digits(item.path("number").asText(""));
            String jid = digits(item.path("jid").asText(""));
            if (!target.equals(number) && !target.equals(jid)) {
                continue;
            }
            JsonNode exists = item.path("exists");
            if (exists.isBoolean()) {
                return exists.asBoolean();
            }
            return null; // 找到了号码但 exists 不是布尔：按无法验证处理
        }
        return null;
    }

    /** 发文本，返回消息编号 */
    public static String sendText(ChannelOAuthProperties.Evolution c, String name, String number, String text) {
        ObjectNode body = JSON.createObjectNode();
        body.put("number", number);
        body.put("text", text);
        body.put("linkPreview", true);
        return messageId(call(c, "POST", "/message/sendText/" + enc(name), body, 60));
    }

    /** 建群，返回群 JID（形如 1203630xxx@g.us） */
    public static String createGroup(ChannelOAuthProperties.Evolution c, String name, String subject,
                                     java.util.List<String> participants) {
        ObjectNode body = JSON.createObjectNode();
        body.put("subject", subject);
        var arr = body.putArray("participants");
        participants.forEach(arr::add);
        JsonNode r = call(c, "POST", "/group/create/" + enc(name), body, 60);
        return StrUtil.blankToDefault(r.path("groupJid").asText(null), r.path("id").asText(null));
    }

    /**
     * 发媒体（内容以 base64 传递），返回消息编号
     *
     * @param kind image、video、audio、document
     */
    public static String sendMedia(ChannelOAuthProperties.Evolution c, String name, String number, String kind,
                                   byte[] content, String mimeType, String fileName, String caption) {
        ObjectNode body = JSON.createObjectNode();
        body.put("number", number);
        body.put("mediatype", kind);
        body.put("mimetype", mimeType);
        body.put("media", Base64.getEncoder().encodeToString(content));
        if (StrUtil.isNotBlank(fileName)) {
            body.put("fileName", fileName);
        }
        if (StrUtil.isNotBlank(caption) && !"audio".equals(kind)) {
            body.put("caption", caption);
        }
        return messageId(call(c, "POST", "/message/sendMedia/" + enc(name), body, 120));
    }

    public record MessagePage(java.util.List<JsonNode> records, int pages) {
    }

    /** Evolution 数据库里保存的消息（含关联时同步的聊天记录），按时间倒序分页 */
    public static MessagePage findMessages(ChannelOAuthProperties.Evolution c, String name, int page, int size) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("where");
        body.put("page", page);
        body.put("offset", size);
        JsonNode m = call(c, "POST", "/chat/findMessages/" + enc(name), body, 60).path("messages");
        java.util.List<JsonNode> list = new java.util.ArrayList<>();
        m.path("records").forEach(list::add);
        return new MessagePage(list, m.path("pages").asInt(0));
    }

    /** 按指定 remoteJid 从 Evolution 数据库补拉该会话最近 limit 条消息（用于补齐被全局条数上限截断的老会话） */
    public static java.util.List<JsonNode> findMessagesByRemoteJid(ChannelOAuthProperties.Evolution c, String name,
                                                                   String remoteJid, int limit) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("where").putObject("key").put("remoteJid", remoteJid);
        body.put("page", 1);
        body.put("offset", Math.max(1, limit));
        JsonNode m = call(c, "POST", "/chat/findMessages/" + enc(name), body, 30).path("messages");
        java.util.List<JsonNode> list = new java.util.ArrayList<>();
        m.path("records").forEach(list::add);
        return list;
    }

    /** savedName 为手机/网页端通讯录保存的备注名（优先级最高），pushName 为对方自设昵称 */
    public record ContactInfo(String jid, String savedName, String pushName, String profilePicUrl) {}

    public record ChatInfo(String jid, String altJid, String savedName, String pushName) {}

    /**
     * Evolution 数据库里保存的联系人资料（备注名 + 昵称 + 头像地址），只读 Evolution 的数据库，不向 WhatsApp 发请求。
     * 返回 jid（8613800001111@s.whatsapp.net / 123@lid）→ ContactInfo
     */
    public static java.util.Map<String, ContactInfo> contacts(ChannelOAuthProperties.Evolution c, String name) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("where");
        JsonNode r = call(c, "POST", "/chat/findContacts/" + enc(name), body, 60);
        java.util.Map<String, ContactInfo> map = new java.util.HashMap<>();
        (r.isArray() ? r : r.path("contacts")).forEach(x -> {
            String jid = normalizeJid(x.path("remoteJid").asText(x.path("id").asText("")));
            if (jid.isEmpty()) {
                return;
            }
            String savedName = StrUtil.trim(StrUtil.nullToEmpty(x.path("name").asText(null)));
            String pushName = StrUtil.trim(StrUtil.blankToDefault(
                    x.path("pushName").asText(null), x.path("notify").asText("")));
            String url = x.path("profilePicUrl").asText("");
            map.put(jid, new ContactInfo(jid, StrUtil.emptyToNull(savedName), StrUtil.emptyToNull(pushName),
                    url.startsWith("http") ? url : null));
        });
        return map;
    }

    /**
     * Evolution 数据库里保存的会话列表（只读 Evolution 数据库），用于补齐联系人备注/昵称与 @lid ↔ 真实号码映射。
     */
    public static java.util.List<ChatInfo> chats(ChannelOAuthProperties.Evolution c, String name) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("where");
        JsonNode r = call(c, "POST", "/chat/findChats/" + enc(name), body, 60);
        java.util.List<ChatInfo> list = new java.util.ArrayList<>();
        (r.isArray() ? r : r.path("chats")).forEach(x -> {
            String jid = normalizeJid(x.path("remoteJid").asText(x.path("id").asText("")));
            if (jid.isEmpty()) {
                return;
            }
            JsonNode lastKey = x.path("lastMessage").path("key");
            String altJid = normalizeJid(StrUtil.blankToDefault(
                    x.path("remoteJidAlt").asText(null),
                    StrUtil.blankToDefault(lastKey.path("remoteJidAlt").asText(null), lastKey.path("senderPn").asText(""))));
            String savedName = StrUtil.trim(StrUtil.nullToEmpty(x.path("name").asText(null)));
            String pushName = StrUtil.trim(StrUtil.blankToDefault(
                    x.path("pushName").asText(null), x.path("lastMessage").path("pushName").asText("")));
            list.add(new ChatInfo(jid, StrUtil.trimToNull(altJid),
                    StrUtil.emptyToNull(savedName), StrUtil.emptyToNull(pushName)));
        });
        return list;
    }

    /**
     * Evolution 数据库里保存的联系人头像地址（关联后 Evolution 自己更新联系人资料时记下的），
     * 只读 Evolution 的数据库，不向 WhatsApp 发请求。返回 jid（8613800001111@s.whatsapp.net / 123@lid）→ 头像地址
     */
    public static java.util.Map<String, String> contactPictures(ChannelOAuthProperties.Evolution c, String name) {
        java.util.Map<String, String> map = new java.util.HashMap<>();
        contacts(c, name).forEach((jid, info) -> {
            if (info.profilePicUrl() != null) {
                map.put(jid, info.profilePicUrl());
            }
        });
        return map;
    }

    /**
     * 已有实例改为接收群聊消息（早期创建的实例设置了忽略群聊，Evolution 会直接丢弃群消息）。
     * 读出当前设置，只改 groupsIgnore 后整体写回；本来就接收时不改。返回是否做了修改。
     */
    public static boolean allowGroups(ChannelOAuthProperties.Evolution c, String name) {
        JsonNode cur = call(c, "GET", "/settings/find/" + enc(name), null, 30);
        if (!cur.path("groupsIgnore").asBoolean(false)) {
            return false;
        }
        ObjectNode body = JSON.createObjectNode();
        body.put("rejectCall", cur.path("rejectCall").asBoolean(false));
        if (cur.hasNonNull("msgCall")) {
            body.put("msgCall", cur.path("msgCall").asText(""));
        }
        body.put("groupsIgnore", false);
        body.put("alwaysOnline", cur.path("alwaysOnline").asBoolean(false));
        body.put("readMessages", cur.path("readMessages").asBoolean(false));
        body.put("readStatus", cur.path("readStatus").asBoolean(false));
        body.put("syncFullHistory", cur.path("syncFullHistory").asBoolean(true));
        call(c, "POST", "/settings/set/" + enc(name), body, 30);
        return true;
    }

    /** 号码所在的群聊：群编号（xxx@g.us）→ 群名称 */
    public static java.util.Map<String, String> groups(ChannelOAuthProperties.Evolution c, String name) {
        JsonNode r = call(c, "GET", "/group/fetchAllGroups/" + enc(name) + "?getParticipants=false", null, 60);
        java.util.Map<String, String> map = new java.util.HashMap<>();
        (r.isArray() ? r : r.path("groups")).forEach(x -> {
            String jid = x.path("id").asText("");
            String subject = StrUtil.trim(x.path("subject").asText(""));
            if (jid.endsWith("@g.us") && !subject.isEmpty()) {
                map.put(jid, subject);
            }
        });
        return map;
    }

    /** 向 WhatsApp 查询一个联系人的头像地址（对方未设置或隐私不公开时返回 null） */
    public static String profilePicture(ChannelOAuthProperties.Evolution c, String name, String jid) {
        ObjectNode body = JSON.createObjectNode();
        body.put("number", jid);
        String url = call(c, "POST", "/chat/fetchProfilePictureUrl/" + enc(name), body, 30).path("profilePictureUrl").asText("");
        return url.startsWith("http") ? url : null;
    }

    public record Media(byte[] content, String mimeType, String fileName) {
    }

    /** 下载收到的媒体 */
    public static Media downloadMedia(ChannelOAuthProperties.Evolution c, String name, String messageId) {
        return downloadMedia(c, name, messageId, null, null);
    }

    /** 下载媒体（附带 remoteJid 与 fromMe 提升群聊/同步消息命中率；Evolution 不识别 lottieStickerMessage 等封装类型时自动直连 WhatsApp CDN 解密） */
    public static Media downloadMedia(ChannelOAuthProperties.Evolution c, String name, String messageId,
                                      String remoteJid, Boolean fromMe) {
        try {
            return doDownloadMedia(c, name, messageId, remoteJid, fromMe);
        } catch (WaApiException e) {
            if (isUnsupportedMediaType(e)) {
                return downloadMediaDirect(c, name, messageId);
            }
            if (StrUtil.isNotBlank(remoteJid) || fromMe != null) {
                try {
                    return doDownloadMedia(c, name, messageId, null, null);
                } catch (WaApiException e2) {
                    if (isUnsupportedMediaType(e2)) {
                        return downloadMediaDirect(c, name, messageId);
                    }
                    throw e2;
                }
            }
            throw e;
        }
    }

    private static boolean isUnsupportedMediaType(WaApiException e) {
        String msg = StrUtil.nullToEmpty(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return msg.contains("not of the media type") || msg.contains("media type");
    }

    /**
     * 绕过 Evolution getBase64FromMediaMessage 的类型白名单（如 lottieStickerMessage）：
     * 从 Evolution 数据库读取原始消息里的 url + mediaKey，按 WhatsApp 标准 HKDF-SHA256 + AES-256-CBC 直接下载解密。
     */
    private static Media downloadMediaDirect(ChannelOAuthProperties.Evolution c, String name, String messageId) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("where").putObject("key").put("id", messageId);
        body.put("page", 1);
        body.put("offset", 1);
        JsonNode records = call(c, "POST", "/chat/findMessages/" + enc(name), body, 30).path("messages").path("records");
        if (!records.isArray() || records.isEmpty()) {
            throw new WaApiException("未找到该表情/媒体消息");
        }
        JsonNode msg = records.path(0).path("message");
        boolean isLottieWrapper = false;
        // 逐层解包 lottieStickerMessage / ephemeralMessage / viewOnceMessage 等外层封装
        for (int i = 0; i < 4 && msg.isObject(); i++) {
            JsonNode inner = null;
            for (String w : new String[]{"lottieStickerMessage", "ephemeralMessage", "viewOnceMessage",
                    "viewOnceMessageV2", "viewOnceMessageV2Extension", "documentWithCaptionMessage", "editedMessage"}) {
                if (msg.has(w) && msg.path(w).path("message").isObject()) {
                    if ("lottieStickerMessage".equals(w)) {
                        isLottieWrapper = true;
                    }
                    inner = msg.path(w).path("message");
                    break;
                }
            }
            if (inner == null) {
                break;
            }
            msg = inner;
        }
        String mediaKind = null;
        JsonNode mediaNode = null;
        for (String k : new String[]{"stickerMessage", "imageMessage", "videoMessage", "ptvMessage", "audioMessage", "documentMessage"}) {
            if (msg.has(k) && msg.path(k).isObject()) {
                mediaKind = k;
                mediaNode = msg.path(k);
                break;
            }
        }
        if (mediaNode == null) {
            throw new WaApiException("消息中不包含可下载的媒体内容");
        }
        String url = StrUtil.trim(mediaNode.path("url").asText(""));
        if (!url.startsWith("http")) {
            String directPath = StrUtil.trim(mediaNode.path("directPath").asText(""));
            if (directPath.startsWith("/")) {
                url = "https://mmg.whatsapp.net" + directPath;
            }
        }
        if (!url.startsWith("http")) {
            throw new WaApiException("表情/媒体地址已失效");
        }
        byte[] mediaKey = extractBytes(mediaNode.path("mediaKey"));
        if (mediaKey == null || mediaKey.length == 0) {
            throw new WaApiException("缺少媒体解密密钥");
        }
        byte[] encrypted;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build();
            HttpResponse<byte[]> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 300 || resp.body() == null || resp.body().length <= 10) {
                throw new WaApiException("表情/媒体文件已过期或无法下载（HTTP " + resp.statusCode() + "）");
            }
            encrypted = resp.body();
        } catch (WaApiException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WaApiException("下载被中断");
        } catch (Exception e) {
            throw new WaApiException("下载 WhatsApp 媒体失败：" + e.getMessage());
        }
        String hkdfInfo = switch (mediaKind) {
            case "videoMessage", "ptvMessage" -> "WhatsApp Video Keys";
            case "audioMessage" -> "WhatsApp Audio Keys";
            case "documentMessage" -> "WhatsApp Document Keys";
            default -> "WhatsApp Image Keys"; // stickerMessage / imageMessage 均使用 Image Keys
        };
        byte[] decrypted = decryptWaMedia(encrypted, mediaKey, hkdfInfo);
        String mime = StrUtil.emptyToNull(mediaNode.path("mimetype").asText(null));
        if (mime == null && "stickerMessage".equals(mediaKind)) {
            mime = (isLottieWrapper || mediaNode.path("isLottie").asBoolean(false)) ? "application/was" : "image/webp";
        }
        String fileName = StrUtil.emptyToNull(mediaNode.path("fileName").asText(null));
        return new Media(decrypted, mime, fileName);
    }

    /** 兼容 Base64 字符串、Node Buffer JSON（{"type":"Buffer","data":[...]}）及 Baileys 下标映射（{"0":12,"1":34,...}） */
    private static byte[] extractBytes(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return Base64.getDecoder().decode(node.asText().trim());
        }
        if (node.isObject() && node.has("data") && node.path("data").isArray()) {
            JsonNode arr = node.path("data");
            byte[] out = new byte[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                out[i] = (byte) arr.path(i).asInt(0);
            }
            return out;
        }
        if (node.isObject() && node.size() > 0) {
            byte[] out = new byte[node.size()];
            for (int i = 0; i < node.size(); i++) {
                JsonNode v = node.get(String.valueOf(i));
                if (v == null) {
                    return null;
                }
                out[i] = (byte) v.asInt(0);
            }
            return out;
        }
        return null;
    }

    /** 标准 WhatsApp 媒体解密：HKDF-SHA256 派生 112 字节（iv[0..16] + cipherKey[16..48]），去掉末尾 10 字节 MAC 后 AES-256-CBC 解密 */
    private static byte[] decryptWaMedia(byte[] encrypted, byte[] mediaKey, String info) {
        try {
            Mac extract = Mac.getInstance("HmacSHA256");
            extract.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = extract.doFinal(mediaKey);

            byte[] infoBytes = info.getBytes(StandardCharsets.UTF_8);
            byte[] expanded = new byte[112];
            byte[] prev = new byte[0];
            int offset = 0;
            for (int counter = 1; offset < expanded.length; counter++) {
                Mac expand = Mac.getInstance("HmacSHA256");
                expand.init(new SecretKeySpec(prk, "HmacSHA256"));
                expand.update(prev);
                expand.update(infoBytes);
                expand.update((byte) counter);
                prev = expand.doFinal();
                int take = Math.min(prev.length, expanded.length - offset);
                System.arraycopy(prev, 0, expanded, offset, take);
                offset += take;
            }
            byte[] iv = Arrays.copyOfRange(expanded, 0, 16);
            byte[] cipherKey = Arrays.copyOfRange(expanded, 16, 48);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cipherKey, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(encrypted, 0, encrypted.length - 10);
        } catch (Exception e) {
            throw new WaApiException("媒体解密失败：" + e.getMessage());
        }
    }

    private static Media doDownloadMedia(ChannelOAuthProperties.Evolution c, String name, String messageId,
                                         String remoteJid, Boolean fromMe) {
        ObjectNode body = JSON.createObjectNode();
        ObjectNode key = body.putObject("message").putObject("key");
        key.put("id", messageId);
        if (StrUtil.isNotBlank(remoteJid)) {
            key.put("remoteJid", remoteJid);
        }
        if (fromMe != null) {
            key.put("fromMe", fromMe);
        }
        body.put("convertToMp4", false);
        JsonNode r = call(c, "POST", "/chat/getBase64FromMediaMessage/" + enc(name), body, 120);
        String b64 = r.path("base64").asText("");
        if (b64.isEmpty()) {
            throw new WaApiException("媒体文件已过期或无法下载");
        }
        return new Media(Base64.getDecoder().decode(b64), StrUtil.emptyToNull(r.path("mimetype").asText(null)),
                StrUtil.emptyToNull(r.path("fileName").asText(null)));
    }

    private static String messageId(JsonNode r) {
        String id = r.path("key").path("id").asText("");
        if (id.isEmpty()) {
            throw new WaApiException("WhatsApp 扫码服务没有返回消息编号");
        }
        return id;
    }

    // ==================== 工具 ====================

    /** 规范化 JID：去掉设备后缀（如 86138...:12@s.whatsapp.net -> 86138...@s.whatsapp.net），避免查表漏匹配 */
    public static String normalizeJid(String jid) {
        if (StrUtil.isBlank(jid)) {
            return "";
        }
        String s = jid.trim();
        int at = s.indexOf('@');
        if (at <= 0) {
            return s;
        }
        String user = s.substring(0, at);
        int colon = user.indexOf(':');
        if (colon > 0) {
            user = user.substring(0, colon);
        }
        return user + s.substring(at).toLowerCase();
    }

    /** jid（8613800001111@s.whatsapp.net）或号码转纯数字 */
    public static String digits(String jidOrPhone) {
        if (jidOrPhone == null) {
            return "";
        }
        String user = jidOrPhone.contains("@") ? jidOrPhone.substring(0, jidOrPhone.indexOf('@')) : jidOrPhone;
        if (user.contains(":")) {
            user = user.substring(0, user.indexOf(':'));
        }
        return user.replaceAll("\\D", "");
    }

    public static JsonNode parse(byte[] raw) {
        try {
            return JSON.readTree(raw);
        } catch (Exception e) {
            return JSON.createObjectNode();
        }
    }

}
