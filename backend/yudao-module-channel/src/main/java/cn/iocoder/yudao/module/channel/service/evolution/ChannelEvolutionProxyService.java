package cn.iocoder.yudao.module.channel.service.evolution;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.controller.admin.evolution.vo.ChannelEvolutionProxyRespVO;
import cn.iocoder.yudao.module.channel.controller.admin.evolution.vo.ChannelEvolutionProxySaveReqVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.evolution.ChannelEvolutionProxyDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.mysql.evolution.ChannelEvolutionProxyMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.framework.oauth.ChannelOAuthProperties;
import cn.iocoder.yudao.module.channel.service.whatsapp.WaGraphClient;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;

/**
 * WhatsApp 扫码接入的出口代理：每家客户一个出口 IP，一家群发被风控时不牵连同服务器的其他客户。
 *
 * 代理是「平台级」配置（代理池由平台维护），所以读写都按租户编号定位、由平台运营在「客户管理」里操作；
 * 客户公司的账号没有这个权限。
 */
@Service
@Slf4j
public class ChannelEvolutionProxyService {

    @Resource
    private ChannelEvolutionProxyMapper proxyMapper;
    @Resource
    private ChannelWaAccountMapper accountMapper;
    @Resource
    private ChannelOAuthProperties channelOAuthProperties;
    @Resource
    private cn.iocoder.yudao.module.system.service.tenant.TenantService tenantService;

    private ChannelOAuthProperties.Evolution cfg() {
        return channelOAuthProperties.getEvolution();
    }

    /** 当前公司（租户上下文）的代理配置，没有配置或未启用时返回 null */
    public ChannelEvolutionProxyDO currentEnabled() {
        ChannelEvolutionProxyDO p = proxyMapper.selectCurrent();
        return p != null && Boolean.TRUE.equals(p.getEnabled()) ? p : null;
    }

    /** 取指定客户的代理配置（平台用） */
    public ChannelEvolutionProxyRespVO getProxy(Long tenantId) {
        cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils.assertInVisitScope(tenantId);
        if (tenantService.getTenant(tenantId) == null) {
            throw exception(AI_LLM_FAIL, "客户不存在");
        }
        return TenantUtils.execute(tenantId, () -> {
            ChannelEvolutionProxyDO p = proxyMapper.selectCurrent();
            ChannelEvolutionProxyRespVO vo = p == null ? new ChannelEvolutionProxyRespVO()
                    : BeanUtils.toBean(p, ChannelEvolutionProxyRespVO.class);
            vo.setTenantId(tenantId);
            // 没有配置过时也返回 false，避免前端拿到 null
            vo.setEnabled(p != null && Boolean.TRUE.equals(p.getEnabled()));
            vo.setHasPassword(p != null && StrUtil.isNotBlank(p.getPassword()));
            return vo;
        });
    }

    /**
     * 保存代理配置；applyNow 为 true 时立即设置到这家客户已有的号码上。
     * 返回设置失败的号码说明（成功时为空列表）。
     */
    public List<String> saveProxy(ChannelEvolutionProxySaveReqVO req) {
        Long tenantId = req.getTenantId() != null ? req.getTenantId() : TenantContextHolder.getRequiredTenantId();
        cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils.assertInVisitScope(tenantId);
        if (tenantService.getTenant(tenantId) == null) {
            throw exception(AI_LLM_FAIL, "客户不存在");
        }
        boolean enabled = Boolean.TRUE.equals(req.getEnabled());
        if (enabled) {
            if (StrUtil.isBlank(req.getHost())) {
                throw exception(AI_LLM_FAIL, "请填写代理主机");
            }
            if (req.getPort() == null) {
                throw exception(AI_LLM_FAIL, "请填写代理端口");
            }
            if (StrUtil.isBlank(req.getProtocol())) {
                throw exception(AI_LLM_FAIL, "请选择代理协议");
            }
        }
        return TenantUtils.execute(tenantId, () -> {
            ChannelEvolutionProxyDO old = proxyMapper.selectCurrent();
            // 关闭代理时保留原来填的主机/端口/协议，下次重新打开不用再填一遍
            boolean keep = !enabled && old != null;
            ChannelEvolutionProxyDO save = ChannelEvolutionProxyDO.builder()
                    .enabled(enabled)
                    .host(keep ? old.getHost() : StrUtil.trim(req.getHost()))
                    .port(keep ? old.getPort() : req.getPort())
                    .protocol(keep ? old.getProtocol() : StrUtil.trim(req.getProtocol()))
                    // 账号是明文可见的：传空就是清空（不清空的话换到不需要账号的代理会一直带着上一套的账号）
                    .username(keep ? old.getUsername() : StrUtil.blankToDefault(StrUtil.trim(req.getUsername()), ""))
                    .build();
            // 密码：留空表示沿用原密码；clearPassword 表示换成不需要密码的代理
            if (Boolean.TRUE.equals(req.getClearPassword())) {
                save.setPassword("");
            } else if (StrUtil.isNotBlank(req.getPassword())) {
                save.setPassword(req.getPassword());
            } else if (old != null) {
                save.setPassword(old.getPassword());
            }
            if (old == null) {
                proxyMapper.insert(save);
            } else {
                save.setId(old.getId());
                proxyMapper.updateById(save);
            }
            if (!Boolean.TRUE.equals(req.getApplyNow())) {
                return new ArrayList<String>();
            }
            return applyToTenant(tenantId);
        });
    }

    /** 把这套代理设置到该客户全部扫码接入的号码上，返回失败的号码说明 */
    public List<String> applyToTenant(Long tenantId) {
        cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils.assertInVisitScope(tenantId);
        List<String> errors = TenantUtils.execute(tenantId, () -> {
            ChannelEvolutionProxyDO p = proxyMapper.selectCurrent();
            EvolutionClient.ProxyConfig config = toConfig(p);
            List<String> failed = new ArrayList<>();
            for (ChannelWaAccountDO a : evolutionAccounts()) {
                try {
                    EvolutionClient.setProxy(cfg(), a.getPhoneNumberId(), config);
                } catch (WaGraphClient.WaApiException e) {
                    failed.add(StrUtil.blankToDefault(a.getDisplayPhone(), a.getName()) + "：" + e.getMessage());
                    log.warn("[applyToTenant][号码 {} 设置代理失败] {}", a.getDisplayPhone(), e.getMessage());
                }
            }
            return failed;
        });
        markApplied(tenantId, errors);
        return errors;
    }

    /** 客户自己看到的代理状态：只告诉有没有配、从哪个主机出去，不暴露账号密码 */
    public Map<String, Object> myProxySummary() {
        ChannelEvolutionProxyDO p = proxyMapper.selectCurrent();
        if (p == null || !Boolean.TRUE.equals(p.getEnabled())) {
            return Map.<String, Object>of("enabled", false);
        }
        return Map.<String, Object>of("enabled", true, "host", StrUtil.blankToDefault(p.getHost(), ""),
                "protocol", StrUtil.blankToDefault(p.getProtocol(), ""));
    }

    /**
     * 测试出口代理连通性：执行真实 SOCKS5 / SOCKS4 / HTTP 协议握手与账号密码认证，并返回耗时与真实出口 IP。
     * 密码留空时自动沿用该客户已保存的密码，方便直接测试既有配置。
     */
    public Map<String, Object> testProxy(ChannelEvolutionProxySaveReqVO req) {
        Long tenantId = req.getTenantId() != null ? req.getTenantId() : TenantContextHolder.getRequiredTenantId();
        cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils.assertInVisitScope(tenantId);
        String host = StrUtil.trim(req.getHost());
        Integer port = req.getPort();
        String protocol = StrUtil.blankToDefault(StrUtil.trim(req.getProtocol()), "socks5").toLowerCase(java.util.Locale.ROOT);
        if (StrUtil.isBlank(host)) {
            throw exception(AI_LLM_FAIL, "请先填写代理主机");
        }
        if (port == null || port < 1 || port > 65535) {
            throw exception(AI_LLM_FAIL, "请填写有效端口（1-65535）");
        }
        String username = StrUtil.nullToEmpty(StrUtil.trim(req.getUsername()));
        String password = req.getPassword();
        if (!Boolean.TRUE.equals(req.getClearPassword()) && StrUtil.isBlank(password) && tenantId != null) {
            ChannelEvolutionProxyDO old = TenantUtils.execute(tenantId, () -> proxyMapper.selectCurrent());
            if (old != null && StrUtil.isNotBlank(old.getPassword())) {
                password = old.getPassword();
            }
        }
        password = StrUtil.nullToEmpty(password);

        long startMs = System.currentTimeMillis();
        Map<String, Object> res = new java.util.LinkedHashMap<>();
        try {
            String exitIp = switch (protocol) {
                case "socks5" -> probeViaSocks5(host, port, username, password);
                case "socks4" -> probeViaSocks4(host, port, username);
                case "http", "https" -> probeViaHttpProxy(host, port, username, password);
                default -> throw new IllegalArgumentException("不支持的代理协议：" + protocol);
            };
            long latencyMs = System.currentTimeMillis() - startMs;
            res.put("ok", true);
            res.put("latencyMs", latencyMs);
            res.put("exitIp", StrUtil.nullToEmpty(exitIp));
            res.put("message", StrUtil.isNotBlank(exitIp)
                    ? "连接成功 · 真实出口 IP：" + exitIp + "（耗时 " + latencyMs + "ms）"
                    : "代理握手与认证成功（耗时 " + latencyMs + "ms）");
        } catch (Exception e) {
            long latencyMs = System.currentTimeMillis() - startMs;
            log.warn("[testProxy][{}://{}:{} 测试失败] {}", protocol, host, port, e.getMessage());
            res.put("ok", false);
            res.put("latencyMs", latencyMs);
            res.put("message", StrUtil.blankToDefault(e.getMessage(), "无法连接代理服务器，请检查主机、端口、协议或账密"));
        }
        return res;
    }

    private static final int PROXY_TIMEOUT_MS = 8000;
    private static final String PROBE_HOST = "api.ipify.org";
    private static final int PROBE_PORT = 80;

    private static String probeViaSocks5(String host, int port, String user, String pass) throws Exception {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), PROXY_TIMEOUT_MS);
            socket.setSoTimeout(PROXY_TIMEOUT_MS);
            java.io.OutputStream out = socket.getOutputStream();
            java.io.InputStream in = socket.getInputStream();

            boolean hasAuth = StrUtil.isNotBlank(user) || StrUtil.isNotBlank(pass);
            if (hasAuth) {
                out.write(new byte[]{0x05, 0x02, 0x00, 0x02});
            } else {
                out.write(new byte[]{0x05, 0x01, 0x00});
            }
            out.flush();

            byte[] greeting = readExact(in, 2);
            if (greeting[0] != 0x05) {
                throw new IllegalStateException("协议不匹配：目标不是 SOCKS5 代理");
            }
            int method = greeting[1] & 0xFF;
            if (method == 0xFF) {
                throw new IllegalStateException("代理拒绝了认证方式（可能需要填写代理账号和密码）");
            }
            if (method == 0x02) {
                byte[] uBytes = user.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] pBytes = pass.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (uBytes.length > 255 || pBytes.length > 255) {
                    throw new IllegalArgumentException("代理账号或密码过长");
                }
                byte[] authPacket = new byte[3 + uBytes.length + pBytes.length];
                authPacket[0] = 0x01;
                authPacket[1] = (byte) uBytes.length;
                System.arraycopy(uBytes, 0, authPacket, 2, uBytes.length);
                authPacket[2 + uBytes.length] = (byte) pBytes.length;
                System.arraycopy(pBytes, 0, authPacket, 3 + uBytes.length, pBytes.length);
                out.write(authPacket);
                out.flush();
                byte[] authResp = readExact(in, 2);
                if (authResp[1] != 0x00) {
                    throw new IllegalStateException("代理账号或密码认证失败，请核对后重试");
                }
            }

            // RFC 1928 CONNECT api.ipify.org:80 (ATYP=0x03 域名)
            byte[] domain = PROBE_HOST.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            byte[] connectReq = new byte[4 + 1 + domain.length + 2];
            connectReq[0] = 0x05;
            connectReq[1] = 0x01; // CONNECT
            connectReq[2] = 0x00;
            connectReq[3] = 0x03; // DOMAINNAME
            connectReq[4] = (byte) domain.length;
            System.arraycopy(domain, 0, connectReq, 5, domain.length);
            connectReq[5 + domain.length] = (byte) ((PROBE_PORT >> 8) & 0xFF);
            connectReq[6 + domain.length] = (byte) (PROBE_PORT & 0xFF);
            out.write(connectReq);
            out.flush();

            byte[] head = readExact(in, 4);
            if (head[1] != 0x00) {
                throw new IllegalStateException("代理无法转发外网请求（SOCKS5 错误码 0x" + Integer.toHexString(head[1] & 0xFF) + "）");
            }
            int atyp = head[3] & 0xFF;
            if (atyp == 0x01) {
                readExact(in, 4 + 2);
            } else if (atyp == 0x03) {
                int len = in.read();
                readExact(in, Math.max(0, len) + 2);
            } else if (atyp == 0x04) {
                readExact(in, 16 + 2);
            }
            return fetchExitIpOverConnectedSocket(out, in);
        }
    }

    private static String probeViaSocks4(String host, int port, String user) throws Exception {
        byte[] targetIp = java.net.InetAddress.getByName(PROBE_HOST).getAddress();
        if (targetIp.length != 4) {
            throw new IllegalStateException("无法解析测试目标 IPv4 地址");
        }
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), PROXY_TIMEOUT_MS);
            socket.setSoTimeout(PROXY_TIMEOUT_MS);
            java.io.OutputStream out = socket.getOutputStream();
            java.io.InputStream in = socket.getInputStream();

            byte[] uBytes = user.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            byte[] req = new byte[8 + uBytes.length + 1];
            req[0] = 0x04;
            req[1] = 0x01; // CONNECT
            req[2] = (byte) ((PROBE_PORT >> 8) & 0xFF);
            req[3] = (byte) (PROBE_PORT & 0xFF);
            System.arraycopy(targetIp, 0, req, 4, 4);
            System.arraycopy(uBytes, 0, req, 8, uBytes.length);
            req[8 + uBytes.length] = 0x00;
            out.write(req);
            out.flush();

            byte[] resp = readExact(in, 8);
            if ((resp[1] & 0xFF) != 0x5A) {
                throw new IllegalStateException("SOCKS4 代理拒绝转发请求");
            }
            return fetchExitIpOverConnectedSocket(out, in);
        }
    }

    private static String probeViaHttpProxy(String host, int port, String user, String pass) throws Exception {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), PROXY_TIMEOUT_MS);
            socket.setSoTimeout(PROXY_TIMEOUT_MS);
            java.io.OutputStream out = socket.getOutputStream();
            java.io.InputStream in = socket.getInputStream();

            StringBuilder req = new StringBuilder();
            req.append("GET http://").append(PROBE_HOST).append("/ HTTP/1.1\r\n");
            req.append("Host: ").append(PROBE_HOST).append("\r\n");
            if (StrUtil.isNotBlank(user) || StrUtil.isNotBlank(pass)) {
                String token = java.util.Base64.getEncoder()
                        .encodeToString((user + ":" + pass).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                req.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            out.write(req.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.flush();

            String raw = readHttpText(in);
            String firstLine = raw.split("\\r?\\n", 2)[0];
            if (firstLine.contains(" 407 ")) {
                throw new IllegalStateException("代理账号或密码认证失败（HTTP 407），请核对后重试");
            }
            if (!firstLine.contains(" 200 ")) {
                throw new IllegalStateException("HTTP 代理响应异常：" + StrUtil.maxLength(firstLine, 80));
            }
            return extractIpFromHttpBody(raw);
        }
    }

    private static String fetchExitIpOverConnectedSocket(java.io.OutputStream out, java.io.InputStream in) throws Exception {
        String httpReq = "GET / HTTP/1.1\r\nHost: " + PROBE_HOST + "\r\nConnection: close\r\n\r\n";
        out.write(httpReq.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.flush();
        String raw = readHttpText(in);
        return extractIpFromHttpBody(raw);
    }

    private static String readHttpText(java.io.InputStream in) throws Exception {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int n;
        while (buf.size() < 4096 && (n = in.read(chunk)) != -1) {
            buf.write(chunk, 0, n);
        }
        return buf.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String extractIpFromHttpBody(String raw) {
        int split = raw.indexOf("\r\n\r\n");
        String body = split >= 0 ? raw.substring(split + 4).trim() : raw.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3})").matcher(body);
        return m.find() ? m.group(1) : "";
    }

    private static byte[] readExact(java.io.InputStream in, int len) throws Exception {
        byte[] b = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(b, off, len - off);
            if (n < 0) {
                throw new IllegalStateException("代理服务器提前断开了连接，请检查协议或端口是否正确");
            }
            off += n;
        }
        return b;
    }

    /** 扫码建实例、还没扫码确认时设置代理；没有配置代理时什么都不做 */
    public void applyToNewInstance(String instanceName) {
        ChannelEvolutionProxyDO p = currentEnabled();
        if (p == null) {
            return;
        }
        try {
            EvolutionClient.setProxy(cfg(), instanceName, toConfig(p));
        } catch (WaGraphClient.WaApiException e) {
            throw new WaGraphClient.WaApiException("设置出口代理失败（" + p.getHost() + "）：" + e.getMessage());
        }
    }

    private List<ChannelWaAccountDO> evolutionAccounts() {
        return accountMapper.selectList().stream().filter(a -> a.isEvolution() && StrUtil.isNotBlank(a.getPhoneNumberId())).toList();
    }

    private static EvolutionClient.ProxyConfig toConfig(ChannelEvolutionProxyDO p) {
        if (p == null || !Boolean.TRUE.equals(p.getEnabled())) {
            return new EvolutionClient.ProxyConfig(false, null, null, null, null, null);
        }
        return new EvolutionClient.ProxyConfig(true, p.getHost(), p.getPort(), p.getProtocol(), p.getUsername(), p.getPassword());
    }

    private void markApplied(Long tenantId, List<String> errors) {
        TenantUtils.execute(tenantId, () -> {
            ChannelEvolutionProxyDO p = proxyMapper.selectCurrent();
            if (p == null) {
                return;
            }
            ChannelEvolutionProxyDO update = new ChannelEvolutionProxyDO().setId(p.getId()).setLastAppliedTime(LocalDateTime.now());
            update.setLastError(errors.isEmpty() ? "" : StrUtil.maxLength(String.join("；", errors), 500));
            proxyMapper.updateById(update);
        });
    }

}
