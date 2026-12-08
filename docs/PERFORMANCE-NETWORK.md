# 性能优化方案：网络加速

> 本文是「客户反馈访问系统慢」的排查结论与可选方案。2026-12-07 实测，供决策使用。

## 一、当时实测的问题

| 观测项 | 实测值 | 说明 |
|---|---|---|
| `hig.global` TLS 握手（中国大陆家宽） | **1094ms** | 单次建连就 1 秒 |
| 同机对比 `www.aliyun.com` | 26ms | 说明不是本机网络全慢 |
| 同机对比新加坡站点（NUS） | 746ms | 到新加坡整体偏慢 |
| 首页首字节 | 1435ms | 含 TLS + Caddy 返回 |
| 登录权限接口 | 124KB / 634ms | 已从 196KB 优化过 |
| 字典接口 | 177KB / 477ms | 全量 1744 条（已加缓存，见代码侧优化） |
| 普通小接口（1KB） | 371ms | **空响应也 370ms → 主要是网络 RTT 成本** |

**结论：当前最大瓶颈不是服务器算力，也不是响应体积，而是中国大陆到服务器的网络 RTT。**
每个请求多付 300ms 左右；一个首屏 6-8 个请求就是 2 秒以上。

> 注意：海外客户（美国/欧洲/东南亚）访问是另一条链路，通常比大陆直连快；
> 若慢的主要是海外客户，优先做静态资源 CDN，而不是 GA。

## 二、三个方案对比

| 方案 | 加速范围 | 大陆效果 | 成本 | 配置难度 | 需要你做什么 |
|---|---|---|---|---|---|
| **A. Cloudflare（免费版）** | 全部请求（含 API），静态可缓存 | 通常 50–150ms（视出口 IP） | 免费 / Pro $20/月 | 中 | 把域名 NS 改到 Cloudflare |
| **B. 阿里云全球加速 GA** | 动态 + 静态，走阿里云骨干网 | 稳定 30–80ms | 约 300–800 元/月（按带宽） | 中高 | 控制台开通 + 配 CNAME |
| **C. 换/加线路（香港 CN2/优化线路机房）** | 全部 | 稳定 30–60ms | 迁移成本 + 服务器费用 | 高（要迁移） | 决定迁不迁 |

补充：

- **D. 仅静态资源 CDN**（Cloudflare R2 / 阿里云 CDN）：只加速 JS/CSS/图片，API 仍直连。成本最低，首屏能改善 30–40%，但接口 RTT 不变。
- 域名 `hig.global` 未备案，不能用国内 CDN（阿里云国内 CDN 需备案）；香港/海外线路不受影响。

## 三、推荐顺序

1. **先上 A（Cloudflare 免费）**：零成本、改 NS 即可，静态资源直接缓存到离用户最近的节点，API 也能受益于 Cloudflare 的 TCP 复用。
2. 观察 1 周：如果大陆访问还是慢（免费版分配到的 IP 质量不稳定），升级 Pro 或换 B。
3. 若对延迟要求极高（如销售团队在国内天天用），直接上 B（阿里云 GA），配合 A 的缓存。

## 四、方案 A 配置步骤（Cloudflare）

### 1. 域名 NS 迁入

1. Cloudflare 注册账号 → Add site → 输入 `hig.global` → 选 Free
2. 按提示到域名注册商把 NS 改成 Cloudflare 给的两个 NS
3. 等待生效（通常几分钟到 24 小时）

### 2. DNS 记录

| 类型 | 名称 | 内容 | 代理状态 |
|---|---|---|---|
| A | `@` | `47.82.154.204` | 🟠 Proxied |
| A | `www` | `47.82.154.204` | 🟠 Proxied |

### 3. SSL/TLS（必须用 Cloudflare 源站证书）

代理开启后 Let's Encrypt 的自动续期会失败（验证请求到不了源站），所以改用 **Cloudflare Origin Certificate**（15 年有效，不用续期）。

**浏览器操作**：Cloudflare 面板 → SSL/TLS → Origin Server → Create Certificate：

```
私钥类型：RSA (2048)
主机名：hig.global, *.hig.global
有效期：15 年
→ 复制「证书」和「私钥」，分别保存为 origin.pem / origin.key
```

**上传到服务器**：

```bash
scp origin.pem origin.key root@47.82.154.204:/opt/cgch/certs/
```

**服务器上启用（一次性，自动部署不会覆盖）**：

```bash
cd /opt/cgch

# 1) 自定义 Caddy 片段：用源站证书替代 Let's Encrypt
cat > site-extra.caddy <<'EOF'
tls /certs/origin.pem /certs/origin.key
EOF

# 2) 挂载片段和证书目录（docker compose 会自动加载 override）
cat > docker-compose.override.yml <<'EOF'
services:
  web:
    volumes:
      - ./site-extra.caddy:/etc/caddy/site-extra.caddy:ro
      - ./certs:/certs:ro
EOF

# 3) 重建 web 容器
docker compose up -d web

# 4) 验证源站证书（应显示 Cloudflare Origin）
echo | openssl s_client -connect 47.82.154.204:443 -servername hig.global 2>/dev/null \
  | openssl x509 -noout -issuer -subject
```

> 仓库里 `deploy/Caddyfile` 已内置 `import /etc/caddy/site-extra.caddy`，镜像里默认放空文件，
> 所以没挂载时行为和原来一致；挂载后只有我们这段 tls 生效，Caddyfile 的其它路由更新仍随镜像自动生效。

**Cloudflare 面板**：SSL/TLS → Overview → **Full (strict)**。

### 4. 缓存规则（重要）

| 路径 | 缓存策略 |
|---|---|
| `/jse/*`、`/_app-config*`、`/assets/*`、`*.js`、`*.css`、`*.woff2` | Cache Everything，Edge TTL 1 年（文件名带 hash，可长缓存） |
| `/`、`/index.html` | Bypass（不缓存，避免版本回滚不及时） |
| `/admin-api/*` | Bypass 或 Standard（动态请求不缓存） |
| `/infra/ws*` | Bypass（WebSocket） |

### 5. 注意点

- **WebSocket**：Cloudflare 免费版支持 WS，会话页实时推送不受影响
- **长请求**：Cloudflare 对源站响应有 **100 秒**上限；当前 AI 草稿/背调最长 60s，安全；若以后有更长的同步接口需要拆分
- **上传大小**：免费版 100MB/请求，当前附件上限远小于此
- **不要开 Bot Fight Mode**：会拦 Meta / SocialAPI 的 webhook 和部分 API 请求；如已开，加 Skip 规则放行 `/admin-api/*`
- **真实 IP**：Caddy 日志里会看到 Cloudflare IP，需要信任 `CF-Connecting-IP`（可选，排查问题时再配）
- **回滚**：DNS 里把 A 记录点成灰色云（DNS only）即回源站直连，1 分钟生效

## 五、方案 B 配置步骤（阿里云 GA，摘要）

> 注意：GA 的「中国大陆加速区域」要求域名已完成 ICP 备案。`hig.global` 未备案，因此 GA 只能选
> 「海外加速区域（香港）」，对大陆用户的改善有限；若要大陆加速必须先备案。

1. 控制台 → 全球加速 GA → 创建标准型实例（加速区域：香港；终端节点：香港 ECS）
2. 添加监听：HTTPS 443（或 TCP 443），绑定加速 IP / CNAME
3. 把 `hig.global` 解析到 GA 的加速域名
4. 源站 Caddy 保持现状（回源 Host 需设为 `hig.global`）

成本参考：按 2Mbps 带宽 + 流量计费，通常 **300–800 元/月**（视流量）。

## 六、预期收益

| 指标 | 现在 | Cloudflare 后（预期） | GA 后（预期） |
|---|---|---|---|
| TLS 握手 | 1094ms | 80–200ms | 30–80ms |
| 首屏接口总耗时 | 2–3s | 0.6–1.2s | 0.4–0.8s |
| 静态资源 | 每次回源 | 就近命中缓存 | 就近命中 + 回源快 |

## 七、代码侧已同步做的优化

- 字典接口支持 `dictType` 过滤（首屏可按需拉取，不再强制 177KB 全量）
- 字典缓存改为持久化 + 24 小时 TTL（不再每次刷新都拉全量）
- 补了两个二级索引：背调卡死清理、公海自动回收扫描
- 邮件板块：未回复计数改分组查询 + 索引、首屏骨架屏 + 超时重试 + 并行加载

## 八、当前状态（2026-12-08）

已选择并完成 **方案 A（Cloudflare 免费版）** 接入：域名未备案，GA 大陆加速不可用。

完整操作记录、验证数据、回滚方式与源站证书待办见 [CLOUDFLARE.md](CLOUDFLARE.md)。

后续优化选项（可选）：

1. Cloudflare Argo Smart Routing（$5/月起）进一步降低动态请求延迟
2. 源站证书（Cloudflare Origin Certificate）须在 2027-01-20 前完成
3. 若大陆访问反而变慢，DNS 记录点灰云即可回滚
