# Cloudflare 接入记录（2026-12-08 完成）

> 目标：降低客户访问系统的网络延迟（排查结论：瓶颈是中国大陆到服务器的 RTT，不是服务器性能）。
> 选型：**Cloudflare 免费版**（域名未备案，阿里云 GA 的大陆加速区域不可用）。

## 一、变更清单

| 项目 | 变更前 | 变更后 |
|---|---|---|
| DNS 托管 | 阿里云（`dns19/dns20.hichina.com`） | Cloudflare（`fattouche.ns.cloudflare.com` / `ines.ns.cloudflare.com`） |
| `hig.global` | A → `47.82.154.204`（直连） | A → `47.82.154.204`，橙云代理（Proxied） |
| `www.hig.global` | A → `47.82.154.204`（直连） | A → `47.82.154.204`，橙云代理（Proxied） |
| SSL 模式 | 源站 Let's Encrypt | Cloudflare 边缘证书 + 源站 LE，**Full (strict)** |
| 边缘证书 | — | Cloudflare Universal SSL（Let's Encrypt 签发，自动续期） |
| HTTP 访问 | 源站 301 | Cloudflare 308 → HTTPS |

## 二、操作步骤（已完成）

1. Cloudflare 注册 → Add a site → `hig.global` → Free 套餐
2. 确认两条 A 记录（`@` 和 `www` → `47.82.154.204`，橙云）
3. 阿里云域名控制台 → DNS 修改 → 自定义 DNS 填两个 Cloudflare NS
4. 等待 NS 生效（约 30 分钟）→ Cloudflare 面板显示「您的域现在受 Cloudflare 保护」
5. SSL/TLS → 加密模式 → **完全（严格）/ Full (strict)** → 保存

## 三、仓库侧配套改动

Cloudflare 代理后，Let's Encrypt 的自动续期会失败（验证请求到不了源站），因此源站证书需要换成
**Cloudflare Origin Certificate**。为避免每次自动部署覆盖 Caddy 配置，仓库已支持挂载自定义片段：

| 文件 | 改动 |
|---|---|
| `deploy/Caddyfile` | 站点块内新增 `import /etc/caddy/site-extra.caddy` |
| `deploy/docker/web.Dockerfile` | 镜像内创建空文件 `/etc/caddy/site-extra.caddy`（保证未挂载时 import 不报错） |
| `docs/PERFORMANCE-NETWORK.md` | 补充 Cloudflare 落地步骤与注意事项 |

对应提交：`420b93a6 feat(deploy): Caddy 支持挂载自定义片段（Cloudflare 源站证书接入用）`

## 四、验证结果（2026-12-08 实测）

| 检查项 | 结果 |
|---|---|
| 响应头 | `server: cloudflare`、`cf-ray` 正常 |
| HTTP → HTTPS | 308 跳转 |
| 首页 | 200，SPA 正常 |
| 后端 API | 200，JSON 正常（未登录 401 属于预期） |
| `/about` 等公开页 | 200 |
| 静态资源缓存 | 第二次请求 `cf-cache-status: HIT` |
| 证书错误 | 无 525/526 |

### 速度对比

| 指标 | 接入前（直连） | 接入后（Cloudflare 免费） |
|---|---|---|
| TLS 建连（大陆） | ≈1094ms | ≈790ms（第 3 次抖动到 1322ms） |
| 首字节 TTFB | ≈1435ms | ≈1500ms |
| 服务器 → CF | — | tls 88ms / ttfb 186ms |

结论：**建连时间改善约 27%，首字节持平**；静态资源命中边缘缓存，第二次打开页面体感更快。
动态请求仍受物理距离限制，如需进一步降低延迟可评估 Argo Smart Routing（$5/月）。

## 五、注意事项

1. **不要开启 Bot Fight Mode**（Security → Bots）：会拦截 Meta / SocialAPI 的 webhook 与部分 API 请求
2. **缓存规则**：未额外配置。Cloudflare 默认只缓存静态文件、不缓存 HTML/接口，实测行为正确；
   若以后有人开启 "Cache Everything"，需为 `/admin-api/*` 和 `/infra/ws*` 加 Bypass 规则
3. **日志真实 IP**：源站看到的是 Cloudflare IP。需要真实 IP 时在 Caddy 侧信任 `CF-Connecting-IP`
   （目前仅影响排查，不影响业务）
4. **长请求**：Cloudflare 对源站响应有 100 秒上限；当前 AI 草稿/背调最长约 60s，安全
5. **上传大小**：免费版单请求 100MB，当前附件上限远小于此

## 六、回滚方式

Cloudflare → DNS → 把 `@` 与 `www` 两条 A 记录的**橙色云点成灰色云（DNS only）**，1 分钟内回到直连。
若需完全回滚，再把阿里云的 NS 改回 `dns19/dns20.hichina.com`。

## 七、待办：源站证书（2027-01-20 前完成）

现有源站 Let's Encrypt 证书到期日 **2027-01-20**；Cloudflare 代理后自动续期会失败，
必须在到期前换成 Cloudflare Origin Certificate（15 年有效）。

### 1. 生成证书（浏览器）

Cloudflare → SSL/TLS → Origin Server → Create Certificate：

```
私钥类型：RSA (2048)
主机名：hig.global, *.hig.global
有效期：15 年
```

把「证书」存为 `origin.pem`、「私钥」存为 `origin.key`。

### 2. 上传并启用（服务器执行）

```bash
scp origin.pem origin.key root@47.82.154.204:/opt/cgch/certs/

cd /opt/cgch
cat > site-extra.caddy <<'EOF'
tls /certs/origin.pem /certs/origin.key
EOF

cat > docker-compose.override.yml <<'EOF'
services:
  web:
    volumes:
      - ./site-extra.caddy:/etc/caddy/site-extra.caddy:ro
      - ./certs:/certs:ro
EOF

docker compose up -d web

# 验证（应显示 Cloudflare Origin）
echo | openssl s_client -connect 47.82.154.204:443 -servername hig.global 2>/dev/null \
  | openssl x509 -noout -issuer -subject
```

### 3. 注意

- 切换前确认 NS 已完全生效（旧 DNS 缓存可能仍直连源站，这些用户会看到不受信任证书）
- 切换后 Cloudflare 继续使用 Full (strict)，无需改面板设置
