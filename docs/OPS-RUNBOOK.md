# CGCH 运维手册（收费上线版）

> 面向：负责服务器运维的人。所有命令默认在服务器 `/opt/cgch` 目录执行。
> 目标：**RPO ≤ 24 小时、RTO ≤ 2 小时**（重要客户建议做到 RPO ≤ 1 小时）。

---

## 一、备份（最优先，必须先做）

### 1. 安装备份脚本与定时器

```bash
cd /opt/cgch

# 1) 安装脚本
sudo cp deploy/backup.sh /usr/local/bin/cgch-backup.sh
sudo chmod +x /usr/local/bin/cgch-backup.sh

# 2) 配置（可选：OTS/OSS 异地、通知 webhook）
sudo tee /opt/cgch/.env.backup >/dev/null <<'EOF'
# 本地保留天数
BACKUP_RETENTION_DAYS=7
# 企业微信/飞书机器人 webhook（备份成功/失败都通知）
# BACKUP_NOTIFY_WEBHOOK=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=xxx
# 阿里云 OSS（强烈建议；需先安装 ossutil）
# BACKUP_OSS_BUCKET=oss://your-bucket/cgch
EOF
sudo chmod 600 /opt/cgch/.env.backup

# 3) 安装 systemd 定时器（每天 02:30）
sudo cp deploy/systemd/cgch-backup.service deploy/systemd/cgch-backup.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now cgch-backup.timer

# 4) 立即跑一次，确认成功
sudo /usr/local/bin/cgch-backup.sh
ls -lh /var/backups/cgch/
```

**备份内容**：MySQL 全量（含附件，因为附件存数据库）、Evolution Postgres、Evolution 实例数据、`.env`/compose/证书。

> ⚠️ **同机备份 ≠ 备份**：必须上传 OSS（`BACKUP_OSS_BUCKET`），否则磁盘/机器没了备份也没了。

### 2. 恢复演练（上线前必须做一次）

```bash
# 在一台干净测试机（或临时目录）上：
# a) 拷贝一份备份到测试机
scp -r root@生产:/var/backups/cgch/<时间戳> ./

# b) 起一个临时 MySQL 容器
docker run -d --name restore-mysql -e MYSQL_ROOT_PASSWORD=test -p 3307:3306 mysql:8.0
sleep 30

# c) 建库并导入（备份是单库 dump，不含 CREATE DATABASE/USE，必须先建同名库）
docker exec -i restore-mysql mysql -uroot -ptest -e "CREATE DATABASE IF NOT EXISTS \`ruoyi-vue-pro\` DEFAULT CHARACTER SET utf8mb4"
gunzip -c mysql.sql.gz | docker exec -i restore-mysql mysql -uroot -ptest ruoyi-vue-pro

# 也可以直接用仓库里的自动演练脚本（建临时库、导入、核对数据量、自动清理）：
#   sudo curl -fsSL -o /tmp/restore-drill.sh https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/restore-drill.sh
#   sudo bash /tmp/restore-drill.sh

# d) 校验关键数据量（示例）
docker exec -i restore-mysql mysql -uroot -ptest ruoyi-vue-pro -e "
  SELECT (SELECT COUNT(*) FROM system_tenant) AS tenants,
         (SELECT COUNT(*) FROM crm_customer) AS customers,
         (SELECT COUNT(*) FROM channel_wa_conversation) AS conversations,
         (SELECT COUNT(*) FROM channel_wa_message) AS messages;"
```

对比线上数量级一致即恢复成功；记录实测耗时（RTO）。把结果写进本文件末尾的「演练记录」。

### 2.5 OSS 异地备份（2026-12-11 已配置）

> **加密说明**：在 `/opt/cgch/.env.backup` 设置 `BACKUP_ENCRYPT_PASS` 后，
> 上传到 OSS 的是 Aes-256-CBC 加密的单文件 `<时间戳>/backup.tar.gz.enc`（数据库、Evolution、.env 全加密）。
> 本地 `/var/backups/cgch/` 仍是明文（只有 root 可读），日常恢复用本地备份即可。
>
> **从 OSS 恢复加密备份**：
> ```bash
> # 1) 下载（把时间戳换成实际目录）
> ossutil cp oss://cgch-backup/cgch/2026-12-13-023000/backup.tar.gz.enc /tmp/backup.tar.gz.enc
> # 2) 解密并解压（会提示输入口令，或把口令放进环境变量 BACKUP_ENCRYPT_PASS）
> mkdir -p /tmp/restore && openssl enc -d -aes-256-cbc -pbkdf2 -pass env:BACKUP_ENCRYPT_PASS \
>   -in /tmp/backup.tar.gz.enc | tar xz -C /tmp/restore
> # 3) 之后按下面的本地恢复步骤使用 /tmp/restore 里的 mysql.sql.gz / .env 等文件
> ```
> 口令丢失则加密备份无法恢复（这是加密的代价），所以口令必须同时保存在密码管理器和至少一处离线副本。

- OSS 桶：`cgch-backup`（新加坡 oss-ap-southeast-1，私有，本地冗余）
- RAM 用户：`cgch-backup`（权限 AliyunOSSFullAccess）
- ossutil 配置文件：`/root/.ossutilconfig`，**endpoint 用内网 `oss-ap-southeast-1-internal.aliyuncs.com`**（服务器与桶同地域，免费且快）
- 备份脚本配置：`/opt/cgch/.env.backup` 中 `BACKUP_OSS_BUCKET=oss://cgch-backup/cgch`
- 实测：394MB / 10 个文件，内网 1.15 秒上传完成
- 成本：约 1.5-2 元/月。**生命周期已于 2026-12-14 配置完成**（前缀 `cgch/` 超过 30 天自动删除，规则本身免费）。
  以后换桶/新环境可用下面的脚本或控制台重新配置：
  ```bash
  sudo curl -fsSL -o /tmp/oss-lifecycle.sh https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/oss-lifecycle.sh
  sudo bash /tmp/oss-lifecycle.sh          # 配置 30 天清理（幂等，可重复执行）
  sudo bash /tmp/oss-lifecycle.sh --get    # 查看当前规则
  ```
  **控制台方式（更稳）**：阿里云 OSS 控制台 → 桶 `cgch-backup` → 数据管理 → 生命周期 → 创建规则：
  前缀 `cgch/`、对象过期 30 天（控制台配置免费）。
  **注意**：不要勾"清理未完成分片上传"——部分 OSS 会返回 MalformedXML，实测只保留"对象过期"一条规则即可。

### 3. 备份失败的处理

- 系统会通过 `BACKUP_NOTIFY_WEBHOOK` 通知（未配置则只能靠 `journalctl -u cgch-backup` 查）
- 常见失败原因：磁盘满、MySQL 未启动、备份目录权限
- **连续 2 天失败必须当天处理**

---

## 二、监控告警（上线前配置）

### 1. 外部可用性监控（UptimeRobot，免费）

注册 https://uptimerobot.com → Add New Monitor：

| 类型 | 地址 | 间隔 | 期望 |
|---|---|---|---|
| HTTP(s) | `https://hig.global/admin-api/public/site/about` | 1 分钟 | 200，关键词 `Privacy` |
| HTTP(s) | `https://hig.global/` | 5 分钟 | 200，关键词 `id="app"` |
| Keyword | `https://hig.global/admin-api/public/site/privacy` | 5 分钟 | 包含关键词 |

告警接收：邮箱 + 企业微信（UptimeRobot 支持 Webhook 到企业微信）。

### 2. 主机监控（阿里云云监控，免费）

控制台 → 云监控 → 主机监控 → 为 ECS 配置报警规则：

- CPU 使用率 > 80%（持续 5 分钟）
- 内存使用率 > 85%
- 磁盘使用率 > 80%
- 公网带宽持续打满

通知方式：短信 + 邮件 + 钉钉/企业微信。

### 3. 已配置的监控（2026-12-11 上线前配置）

| 监控 | 地址 | 间隔 | 平台 |
|---|---|---|---|
| CGCH 核心接口 | `https://hig.global/admin-api/public/site/about` | 5 分钟 | UptimeRobot（免费版最短 5 分钟） |
| CGCH 首页 | `https://hig.global/` | 5 分钟 | UptimeRobot |

**备份心跳（强烈建议加）**：备份脚本在 /var/backups/cgch/heartbeat 写入时间戳（备份成功才更新）。
在 UptimeRobot 加一个监控，URL 用服务器上的文件不行（外部访问不到），推荐做法：
用阿里云云监控的「自定义事件/日志」或简单在备份脚本里加 curl 推送 UptimeRobot Push API：
```bash
# /opt/cgch/.env.backup 里加：
# BACKUP_HEARTBEAT_URL=https://heartbeat.uptimerobot.com/xxxxx  （Push 监控给的地址）
# 备份脚本会自动 curl 这个地址；24 小时没收到即告警
```

告警邮箱：rtt887@gmail.com。UptimeRobot 控制台：https://dashboard.uptimerobot.com

4. Cloudflare 真实 IP：Caddyfile 顶部已配置 `trusted_proxies static <Cloudflare 网段>` + `client_ip_headers CF-Connecting-IP`。
   接入 Cloudflare 后，登录日志/审计里看到的就是客户真实 IP（不再全是 CF 节点 IP）。
   如果以后不用 Cloudflare，直接走源站：删掉 Caddyfile 顶部那段即可（不影响其他功能）。

5. 消息去重唯一索引：迁移 064 之后，`channel_wa_message` 的 `idx_account_wamid` 是唯一索引，
   webhook 重试/并发写入产生的重复消息会被数据库直接拦掉。

6. 容器健康检查（可选）

```bash
# 每天巡检一次（可加到 crontab）
docker compose ps
docker compose logs --tail 200 backend | grep -iE 'error|exception' | tail -20
df -h /
docker system df
```

---

## 二点五、磁盘与每周维护

**自动维护**：`cgch-maintenance.timer` 每周日 03:30 执行（备份 02:30 之后，不冲突），日志在
`/var/log/cgch-maintenance.log`。自动做这些事：

| 动作 | 保留策略 |
|---|---|
| 清理未使用 Docker 镜像 | 保留最近 7 天（回滚用） |
| 清理构建缓存 / 已退出容器 | 全清 |
| 升级前备份 | 只留最近 3 份 |
| 每日备份 | 只留最近 7 份 |
| systemd journal | 限制 300MB |
| /tmp 部署与演练残留 | 只清 7 天前 |
| MySQL binlog | 清理 7 天前 |

**手动立即清理一次**（不等到周日）：

```bash
sudo /usr/local/bin/cgch-maintenance.sh && sudo tail -20 /var/log/cgch-maintenance.log
```

**磁盘告警线**：`df -h /` 使用率 **>60%** 时：先跑一次维护脚本；仍不够则扩数据盘，或按
"附件转 OSS"方案迁移历史附件。

---

## 三、发布流程（收费客户）

> **当前策略（2026-12-11 起）：每天北京时间 01:00 自动部署一次**（夜间窗口，避免影响白天使用）。
> 只有 CI 推送了新镜像才会真正升级；没有新版本时什么都不做。

### 1. 自动部署计划

| 时间（北京时间） | 任务 |
|---|---|
| 每天 01:00（±5 分钟随机） | 检查新镜像并自动部署（含升级前备份） |
| 每天 02:30 | 每日全量备份 + 上传 OSS |

### 2. 查看/管理自动部署

```bash
# 查看下次触发时间
systemctl list-timers --all | grep cgch

# 临时暂停（例如客户反馈问题时）
sudo systemctl stop cgch-autodeploy.timer
touch /opt/cgch/autodeploy.disabled

# 恢复
rm -f /opt/cgch/autodeploy.disabled
sudo systemctl start cgch-autodeploy.timer
```

### 3. 手动立即发布（紧急修复）

```bash
sudo CGCH_VERSION=latest bash /opt/cgch/install.sh
```

发布脚本会自动：升级前备份（失败即中止）→ 拉镜像 → 执行迁移 → 启动新版本 → 健康检查。

### 2. 标准发布步骤

```bash
# 1) 确认 CI 绿（GitHub Actions 最新 run success）
# 2) 记录当前版本
tail -1 /opt/cgch/deploy-history.log

# 3) 发布前手动备份（install.sh 里也会强制备份，双保险）
sudo /usr/local/bin/cgch-backup.sh --pre-upgrade

# 4) 固定版本发布（不要用 latest）
CGCH_VERSION=<commit-sha> sudo -E bash /opt/cgch/install.sh

# 5) 发布后冒烟（3 分钟内）
curl -fsS https://hig.global/admin-api/public/site/about | head -1
curl -fsS https://hig.global/ | grep -c 'id="app"'
# 人工：登录 → 打开会话 → 发一条消息 → 收发一封邮件
```

### 3. 出问题回滚

```bash
# 回滚到上一个版本（install.sh 会先备份）
bash /opt/cgch/rollback.sh
# 若数据库迁移已破坏数据：用 pre-upgrade 备份恢复（见第一节恢复演练）
```

---

## 三点五、单机加固（已配置/建议配置）

已完成：
- 所有容器 `restart: unless-stopped`（进程崩溃自动拉起）
- MySQL / Evolution 数据库 healthcheck
- Docker 日志轮转（20MB × 3）
- Redis 限制 `maxmemory 256mb`（防止缓存吃满内存）

建议在阿里云控制台完成（5 分钟）：
1. **ECS 自动快照**：ECS 控制台 → 实例 → 自动快照策略 → 新建（每天 03:00，保留 7 天）→ 应用到本实例
2. **云监控告警**：云监控 → 报警规则 → 主机监控 → CPU>80%、内存>85%、磁盘>80% 通知到手机
3. **swap（内存不足兜底）**：如 `free -h` 显示 Swap 为 0，执行下面的加 2G swap 命令

```bash
# 加 2G swap（可选，内存不足时防 OOM）
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
free -h
```

## 四、故障处置卡

| 故障 | 表现 | 处置 |
|---|---|---|
| **磁盘满** | 写入报错、MySQL 崩溃 | `df -h /`；`docker system prune -af`（⚠️ 不删卷）；清理 `/var/backups/cgch` 旧备份；`docker compose restart mysql`；给磁盘扩容 |
| **MySQL 挂了** | 全站 500 | `docker compose ps mysql`；`docker compose logs --tail 200 mysql`；起不来且数据可疑 → 从最新备份恢复（见第一节） |
| **后端 502/500** | 站点打不开 | `docker compose logs --tail 200 backend`；`docker compose restart backend`；仍不行 → 回滚 |
| **证书问题（525/526）** | Cloudflare 报错 | 见 `docs/CLOUDFLARE.md`；源站证书 15 年有效，若 `site-extra.caddy` 丢失按文档恢复 |
| **Cloudflare 故障** | 全球访问异常 | DNS 两条 A 记录点灰云（DNS only）回源；⚠️ 源站当前是 Cloudflare Origin 证书，浏览器直连会证书告警，需同时保留 Let's Encrypt 或临时接受告警 |
| **WhatsApp 掉线** | 会话不更新 | 渠道页重新扫码；`docker compose logs evolution`；恢复备份后需逐个重扫码 |
| **邮件不进来** | 收信停止 | 邮箱账号 → 重新同步；检查 IMAP 密码/OAuth 是否失效 |
| **备份失败** | 通知告警 | 按第一节「备份失败的处理」 |

---

## 五、租户到期与收费运营（当前系统没有自动提醒）

系统行为：**租户到期当天，所有账号立即无法登录/操作**（登录校验 + 每请求校验），没有宽限期、没有自动提醒。

### 收费方式（当前：线下收费，系统不记账）

系统没有订阅/账单/收费模块，收费全部在线下完成（合同 + 转账）。平台只负责：
1. 收款后手工在「客户管理」延长 `expire_time`
2. 到期前 30/7/1 天由销售/客服主动联系客户（系统不自动提醒）

### 上线周必须手工执行

1. 建立《客户收款台账》：客户名 / 租户ID / 套餐 / 金额 / 服务期起止 / 实收日期 / 发票号 / 到期日 / 通知记录
2. 每天或每周一次巡检：平台 → 客户管理，按到期时间排序，找出 **30 / 7 / 1 天内到期**的客户
3. 到期前 30 天、7 天、1 天分别发提醒（邮件/微信）
4. 收款后在后台延长到期时间，**同时在台账登记**
5. 到期未续费：先沟通；确认停止服务后按客户要求保留或导出数据

> 后续迭代建议：客户管理增加「即将到期」筛选、到期提醒自动通知、7 天只读宽限期。

---

## 六、合规与数据删除

- 隐私政策 / 服务条款 / 数据删除页：`https://hig.global/privacy`、`/terms`、`/data-deletion`（线上可访问，CI 会验证）
- 客户要求注销时：
  1. 先导出该租户业务数据（目前需人工 SQL 导出，后续补功能）
  2. 30 天内执行彻底删除（逻辑删除不够，需要按 tenant_id 清理各业务表 + 附件 + Evolution 实例）
- AGPL-3.0：服务通过网络提供，按协议需向网络用户提供对应源码。建议在「关于/条款」页恢复源码入口，或在服务条款写明「书面 offer 获取方式」。

---

## 七、演练与巡检记录

| 日期 | 项目 | 结果 | 耗时 | 执行人 |
|---|---|---|---|---|
| 2026-12-11 | 备份恢复演练（备份 2026-12-11-155127，377MB） | ✅ 通过：48000+ 消息/2057 会话/158 客户全部恢复 | 导入 45 秒 | 运维 |
| | 回滚演练 | 待做 | | |
| | Cloudflare 灰云回源演练 | 待做 | | |

> 实测 RTO 参考：全量导入 45 秒；加上启动容器与验证，预计 10 分钟内可恢复到可用状态（不含 DNS/证书切换）。RPO = 每日备份一次（02:30），重要客户建议加密到每天 2 次。
