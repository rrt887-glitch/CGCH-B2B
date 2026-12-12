# 部署脚本说明

| 脚本 | 用途 |
|---|---|
| `install.sh` | 一键安装 / 升级。拉最新镜像 → 同步最新 SQL → 执行迁移 → 启动 → 健康检查 |
| `auto-deploy.sh` | 自动部署：检查 ghcr 是否有新镜像，有就调用 `install.sh` |
| `auto-deploy-install.sh` | 安装自动部署的 systemd 定时器（每天 01:00检查一次） |
| `diagnose.sh` | 只读诊断：CPU / 内存 / 磁盘 / 容器状态 / 日志错误 |
| `cleanup.sh` | 清理（⚠️ 会删除数据卷，慎用） |
| `Caddyfile` | 反向代理与 HTTPS |
| `docker-compose.prod.yml` | 生产编排（由 `install.sh` 生成到 `/opt/cgch/docker-compose.yml`） |

## 日常升级

仓库已转为私有，`raw.githubusercontent.com` 匿名下载会 404。二选一：

```bash
# 方式 1（推荐）：在已 clone 本仓库、有读权限的机器上执行
cd /path/to/CGCH-B2B && DOMAIN=crm.example.com bash deploy/install.sh

# 方式 2：服务器上放只读 token（/opt/cgch/.github-token，chmod 600），再拉脚本执行
cd /opt/cgch && curl -fsSL -H "Authorization: token $(cat /opt/cgch/.github-token)" \
  https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/install.sh | DOMAIN=crm.example.com bash
```

> 只读 token 用 fine-grained PAT：仓库选 CGCH-B2B，权限只给 **Contents: Read-only**。
> token 只放服务器本地，不要提交进仓库。

## 自动部署

装一次即可（之后不用再手动部署）：

```bash
# 需要服务器上已放只读 token（见上）
curl -fsSL -H "Authorization: token $(cat /opt/cgch/.github-token)" \
  https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/auto-deploy-install.sh | bash
```

原理：

```
每天 01:00检查一次 ghcr 镜像 ID
  → 没变化：什么都不做
  → 有变化：调用 install.sh 自动升级
```

常用命令：

```bash
systemctl list-timers cgch-autodeploy.timer   # 看下次检查时间
systemctl start cgch-autodeploy.service       # 立即检查一次
journalctl -u cgch-autodeploy.service -n 50   # 看自动部署日志
touch /opt/cgch/autodeploy.disabled           # 暂停
rm /opt/cgch/autodeploy.disabled              # 恢复
systemctl disable --now cgch-autodeploy.timer # 关掉
```

> 自动部署只会在**镜像更新后**触发（CI 构建成功才会推镜像），所以不会反复重启服务。

## 平台审核页面（Meta / Google 授权必看）

`/about`、`/privacy`、`/terms`、`/data-deletion` 是 Meta、Google 审核授权应用时要检查的公开页面，
由后端服务端直出 HTML。页面里的运营主体信息来自 `/opt/cgch/.env`：

```bash
CGCH_PRODUCT_NAME=CGCH
CGCH_COMPANY_NAME=草根出海
CGCH_COMPANY_NAME_EN=Hig Global
CGCH_CONTACT_EMAIL=contact@你的域名
CGCH_COMPANY_ADDRESS=营业执照上的地址
```

- 留空时后端会兜底：公司名用产品名、邮箱按对外域名推导、地址整段不显示，
  **不会再出现「（请配置 CGCH_COMPANY_NAME）」这类占位符**；仍建议按营业执照填真实信息
- 改完 `.env` 后执行 `cd /opt/cgch && docker compose up -d backend` 重启后端即可生效（不用重新部署前端）

## 镜像加速（可选，国内建议开）

Docker Hub 的镜像（postgres / redis / mysql 基础镜像）在国内拉取很慢，可以配阿里云镜像加速器：

1. 打开阿里云控制台 → **容器镜像服务 ACR** → 左侧「镜像工具」→「镜像加速器」
2. 复制你的专属地址（形如 `https://xxxx.mirror.aliyuncs.com`）
3. 执行：

```bash
curl -fsSL https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/install.sh -o /tmp/install.sh
CGCH_DOCKER_MIRROR=https://xxxx.mirror.aliyuncs.com DOMAIN=crm.example.com bash /tmp/install.sh
```

> 只影响 docker.io 的镜像；`ghcr.io` 上的后端/前端镜像不走这个加速器。
> 配置会写入 `/etc/docker/daemon.json`（原文件自动备份），并重启 Docker（约 20 秒）。

## 回滚
```bash
bash /opt/cgch/rollback.sh            # 回到上一个版本
bash /opt/cgch/rollback.sh --list     # 看部署历史
bash /opt/cgch/rollback.sh <提交sha>   # 回到指定版本
```

回滚脚本会：

1. **暂停自动部署**（否则 10 分钟内又升回最新）
2. **备份数据库**到 `/opt/cgch/db-before-rollback-*.sql.gz`
3. 用之前的镜像版本重新部署

注意：回滚只换**代码**，数据库已执行的升级不会倒退；如果新版本有破坏性改动，用第 2 步的备份恢复。修复后要恢复自动部署：

```bash
rm /opt/cgch/autodeploy.disabled
systemctl start cgch-autodeploy.service
```

## 仓库改为私有后（可选令牌）

仓库私有后，服务器不能再匿名下载脚本和 SQL 升级文件。两种做法：

1. **放一个只读令牌（推荐）**：在 GitHub 生成 fine-grained token（权限只勾 Contents: Read），
   放到服务器 `/opt/cgch/.github-token`（权限 600）。之后自动部署、SQL 热更新都会自动带上令牌。
2. **不放令牌**：部署仍可进行（用 `/opt/cgch/install.sh` 本地脚本 + 镜像内置 SQL），
   但「SQL 热修复不用重建镜像」这个能力会失效。

令牌只保存在服务器本地，不会进仓库。
