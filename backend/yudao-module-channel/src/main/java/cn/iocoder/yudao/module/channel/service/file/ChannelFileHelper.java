package cn.iocoder.yudao.module.channel.service.file;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.infra.api.file.FileApi;
import cn.iocoder.yudao.module.infra.service.file.FileService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 渠道附件、媒体文件的存取：统一走 infra 模块的文件存储（默认数据库存储，可在「基础设施 → 文件配置」切换）。
 */
@Slf4j
@Component
public class ChannelFileHelper {

    /** 单个附件 / 媒体上限 */
    public static final int MAX_BYTES = 25 * 1024 * 1024;

    /** 数据库、本地、FTP/SFTP 存储返回的地址形如 {domain}/admin-api/infra/file/{configId}/get/{path} */
    private static final Pattern LOCAL_URL = Pattern.compile("/admin-api/infra/file/(\\d+)/get/(.+)$");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    @Resource
    private FileApi fileApi;
    @Resource
    private FileService fileService;

    /** 保存文件，返回访问地址 */
    public String save(byte[] content, String fileName, String directory, String mimeType) {
        return fileApi.createFile(content, randomize(fileName), directory, mimeType);
    }

    /**
     * 文件名加随机串。
     *
     * 渠道附件是「公网 URL 直接访问」的（访客 H5、WhatsApp 图片都要能看），
     * 如果文件名可猜（例如 image-8744.jpg），别人就能顺着编号遍历下载别人的聊天图片。
     * 这里统一加 16 位随机串，URL 不可猜；原有调用方传的文件名/扩展名保留，方便下载时识别。
     */
    static String randomize(String fileName) {
        String safe = StrUtil.blankToDefault(fileName, "file");
        int dot = safe.lastIndexOf('.');
        String base = dot > 0 ? safe.substring(0, dot) : safe;
        String ext = dot > 0 ? safe.substring(dot) : "";
        return StrUtil.maxLength(base, 80) + "-" + cn.hutool.core.util.RandomUtil.randomString(16) + StrUtil.maxLength(ext, 10);
    }

    /**
     * 按访问地址删除文件（数据库存储时 /get/{文件编号}）。
     * 对象存储 / 外链地址不是本系统文件，不动，避免误删外部资源。
     */
    public void deleteByUrl(String url) {
        if (StrUtil.isBlank(url)) {
            return;
        }
        Matcher m = LOCAL_URL.matcher(StrUtil.subBefore(url, "?", false));
        if (!m.find()) {
            return;
        }
        String path = URLDecoder.decode(m.group(2), StandardCharsets.UTF_8);
        if (!path.matches("\\d{1,18}")) {
            // 本地/对象存储的路径不是文件编号，无法按 id 删除
            return;
        }
        try {
            fileService.deleteFile(Long.valueOf(path));
        } catch (Exception e) {
            log.warn("[deleteByUrl] 删除文件失败 {}：{}", url, e.getMessage());
        }
    }

    /** 读取之前保存的文件内容 */
    /** 172.16.0.0/12 私网段判断 */
    private static boolean isPrivate172(String host) {
        if (!host.startsWith("172.")) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length < 2) {
            return false;
        }
        try {
            int second = Integer.parseInt(parts[1]);
            return second >= 16 && second <= 31;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public byte[] load(String url) throws Exception {
        Matcher m = LOCAL_URL.matcher(StrUtil.subBefore(url, "?", false));
        if (m.find()) {
            String path = URLDecoder.decode(m.group(2), StandardCharsets.UTF_8);
            return fileService.getFileContent(Long.valueOf(m.group(1)), path);
        }
        // 对象存储等公网地址，直接下载
        // 只允许 http/https，且拒绝内网/回环/链路本地/云元数据地址，避免服务端被诱导请求内网（SSRF）
        java.net.URI uri = URI.create(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("附件地址只支持 http/https");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (host.isEmpty() || host.equals("localhost") || host.endsWith(".localhost")
                || host.equals("metadata.google.internal") || host.equals("169.254.169.254")
                || host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.")
                || host.startsWith("169.254.") || isPrivate172(host) || host.startsWith("[")) {
            throw new IllegalArgumentException("附件地址不允许指向内网或本机");
        }
        HttpResponse<byte[]> resp = HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() >= 300) {
            throw new IllegalStateException("读取文件失败：HTTP " + resp.statusCode());
        }
        return resp.body();
    }

}
