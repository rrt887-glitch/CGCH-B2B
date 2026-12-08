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

## 七、源站证书（2026-12-08 已完成）

Cloudflare 代理后 Let's Encrypt 的自动续期会失败（验证请求到不了源站），原计划在 2027-01-20 到期前
更换，实际已于 **2026-12-08 当天完成**。

### 安装结果

| 项目 | 值 |
|---|---|
| 证书类型 | Cloudflare Origin Certificate（RSA 2048） |
| 签发者 | CloudFlare Origin SSL Certificate Authority |
| 证书主体 | CN = CloudFlare Origin Certificate |
| 有效期 | 2026-12-08 → **2041-12-04**（15 年，无需续期） |
| 覆盖域名 | `hig.global`、`*.hig.global` |
| 存放路径 | `/opt/cgch/certs/origin.pem`、`/opt/cgch/certs/origin.key`（key 权限 600） |
| Caddy 配置 | `/opt/cgch/site-extra.caddy` 内容为 `tls /certs/origin.pem /certs/origin.key` |
| 挂载方式 | `/opt/cgch/docker-compose.override.yml` 挂载 `site-extra.caddy` 与 `certs` 目录 |

### 验证结果

- 源站直连证书：issuer = CloudFlare Origin SSL Certificate Authority，valid_to = 2041-12-04
- 通过 Cloudflare 访问：HTTP 200、`cf-ray` 正常，无 525/526
- Caddy 日志：`certificates are already loaded`（自动 ACME 已跳过），
  仅有一条 `no OCSP stapling ... no URL to issuing certificate` warning，对 Origin 证书属正常

### 回滚

```bash
cd /opt/cgch
rm -f site-extra.caddy docker-compose.override.yml
docker compose up -d --force-recreate web
```

回到 Let's Encrypt 证书（有效期至 2027-01-20）。

### 重新生成证书（如需）

Cloudflare → SSL/TLS → Origin Server → Create Certificate：

```
私钥类型：RSA (2048)
主机名：hig.global, *.hig.global
有效期：15 年
```

保存 PEM 证书与私钥后重复上面的上传与挂载步骤；注意 Cloudflare 私钥只在创建时显示一次。
