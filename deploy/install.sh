#!/usr/bin/env bash
# CGCH 一键安装 / 升级脚本（Ubuntu 22.04 / 24.04）
#
# 首次安装（在服务器上以 root 执行）：
#   curl -fsSL https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/install.sh | bash
# 绑定域名并启用 HTTPS（域名已解析到本机后执行）：
#   curl -fsSL https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/install.sh | DOMAIN=crm.example.com bash
# 升级到最新版本：再执行一次同样的命令即可，数据和配置都会保留。
#
# 镜像为私有时，先提供只读令牌：GHCR_USER=用户名 GHCR_TOKEN=令牌 ... | bash
set -euo pipefail

# 整个脚本包在函数里：用 curl | bash 执行时，bash 会先读完全部内容再运行，避免中途的命令读走后面的脚本
main() {

DIR=/opt/cgch
# CGCH_INSTALLER_SELF: 把安装脚本本身保存到 /opt/cgch/install.sh，
# 自动部署（cgch-auto-deploy）在没有 GitHub 访问权限时用它，不再从网络下载。
if [ -n "${BASH_SOURCE[0]:-}" ] && [ -f "${BASH_SOURCE[0]}" ]; then
  mkdir -p "$DIR" 2>/dev/null || true
  cp -f "${BASH_SOURCE[0]}" "$DIR/install.sh" 2>/dev/null || true
fi

# ===== 安装脚本自我更新 =====
# 背景：服务器上的 /opt/cgch/install.sh 是"某次安装时的快照"，不会自己刷新。
# 如果只运行旧副本，后续版本新增的部署步骤（如维护定时器、新的迁移同步逻辑）永远不会生效。
# 所以每次运行先尝试拉最新安装脚本并 re-exec；拉不到（离线/网络不通）就继续用当前脚本。
SRC_REPO="${CGCH_SOURCE_REPO:-rrt887-glitch/CGCH-B2B}"
if [ -z "${CGCH_INSTALLER_SELF:-}" ]; then
  _self_tmp="/tmp/cgch-install-self-$.sh"
  _self_url="https://raw.githubusercontent.com/$SRC_REPO/main/deploy/install.sh"
  if [ -n "${GH_TOKEN:-}" ]; then
    curl -fsSL --max-time 30 -H "Authorization: Bearer $GH_TOKEN" "$_self_url" -o "$_self_tmp" 2>/dev/null || true
  else
    curl -fsSL --max-time 30 "$_self_url" -o "$_self_tmp" 2>/dev/null || true
  fi
  if [ -s "$_self_tmp" ] && bash -n "$_self_tmp" 2>/dev/null; then
    export CGCH_INSTALLER_SELF=1
    exec bash "$_self_tmp" "$@"
  fi
  rm -f "$_self_tmp"
  printf '\033[1;33m!! 无法获取最新安装脚本，继续使用当前版本（离线部署不影响）\033[0m\n'
fi
REGISTRY=ghcr.io/rrt887-glitch
VERSION="${CGCH_VERSION:-latest}"

# 镜像仓库可以换成国内代理（ghcr 在国内拉取经常很慢）：
#   CGCH_IMAGE_REGISTRY=ghcr.nju.edu.cn/rrt887-glitch            （南京大学镜像）
#   CGCH_IMAGE_REGISTRY=docker.m.daocloud.io/ghcr.io/rrt887-glitch （DaoCloud 镜像）
# 传一次就会记到 /opt/cgch/image-registry，之后自动部署也用它。
if [ -f "$DIR/image-registry" ] && [ -z "${CGCH_IMAGE_REGISTRY:-}" ]; then
  REGISTRY=$(cat "$DIR/image-registry")
fi
if [ -n "${CGCH_IMAGE_REGISTRY:-}" ]; then
  REGISTRY=$CGCH_IMAGE_REGISTRY
  mkdir -p "$DIR"
  printf '%s\n' "$REGISTRY" > "$DIR/image-registry"
fi

say() { printf '\033[1;32m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31m错误：%s\033[0m\n' "$*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "请用 root 用户执行（或在命令前加 sudo）"

# 部署互斥锁：自动部署/手动部署/回滚并发执行会互相覆盖 compose 文件、并发跑迁移
exec 9>/run/cgch-deploy.lock
flock -n 9 || die "已有另一个部署/回滚正在进行，请等它结束后重试"

# ---------- 1. Docker ----------
if ! command -v docker >/dev/null 2>&1; then
  say "安装 Docker"
  curl -fsSL https://get.docker.com | sh
fi
docker compose version >/dev/null 2>&1 || die "缺少 docker compose 插件，请执行 apt-get install -y docker-compose-plugin"
systemctl enable --now docker >/dev/null 2>&1 || true

# 可选：Docker Hub 镜像加速器（阿里云「容器镜像服务 → 镜像工具 → 镜像加速器」里给的地址）
# 用法：CGCH_DOCKER_MIRROR=https://xxxx.mirror.aliyuncs.com DOMAIN=... bash install.sh
# 只影响 docker.io 的镜像（postgres/redis/mysql:8.0 等），ghcr 的镜像不走这个。
if [ -n "${CGCH_DOCKER_MIRROR:-}" ] && ! grep -qF "$CGCH_DOCKER_MIRROR" /etc/docker/daemon.json 2>/dev/null; then
  say "配置 Docker 镜像加速：$CGCH_DOCKER_MIRROR"
  mkdir -p /etc/docker
  if [ -f /etc/docker/daemon.json ]; then
    cp /etc/docker/daemon.json "/etc/docker/daemon.json.bak.$(date +%s)"
  fi
  cat > /etc/docker/daemon.json <<EOF
{
  "registry-mirrors": ["$CGCH_DOCKER_MIRROR"]
}
EOF
  systemctl restart docker >/dev/null 2>&1 || true
  sleep 5
fi

# 内存小于 4G 时加 2G 交换空间，避免打包任务或高峰时被系统杀掉
if [ "$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)" -lt 3800 ] && ! swapon --show | grep -q .; then
  say "内存不足 4G，创建 2G 交换空间"
  fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
  grep -q '/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

# 网络加速：开启 BBR 拥塞控制。服务器在海外、访客在国内时线路丢包多，默认算法（cubic）一丢包就大幅降速，
# BBR 能明显提高网页下载速度。只改 TCP 参数，可随时删除 /etc/sysctl.d/90-cgch-bbr.conf 恢复；设 CGCH_TCP_BBR=0 跳过
if [ "${CGCH_TCP_BBR:-1}" != 0 ] && [ "$(sysctl -n net.ipv4.tcp_congestion_control 2>/dev/null)" != bbr ]; then
  if modprobe tcp_bbr 2>/dev/null || grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; then
    say "开启 BBR 网络加速"
    printf 'net.core.default_qdisc=fq\nnet.ipv4.tcp_congestion_control=bbr\nnet.ipv4.tcp_slow_start_after_idle=0\n' > /etc/sysctl.d/90-cgch-bbr.conf
    sysctl -q -p /etc/sysctl.d/90-cgch-bbr.conf || true
  fi
fi
# QUIC（HTTP/3）需要较大的 UDP 缓冲区（系统默认偏小时调大）
if [ "$(sysctl -n net.core.rmem_max 2>/dev/null || echo 0)" -lt 7500000 ] 2>/dev/null; then
  printf 'net.core.rmem_max=7500000\nnet.core.wmem_max=7500000\n' > /etc/sysctl.d/90-cgch-udp.conf
  sysctl -q -p /etc/sysctl.d/90-cgch-udp.conf >/dev/null 2>&1 || true
fi

mkdir -p "$DIR"
cd "$DIR"

# ---------- 2. 配置（只在首次生成；密钥一旦生成不要再改） ----------
rand() { openssl rand -hex "$1"; }
IP=$(curl -fsS --max-time 5 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')
if [ ! -f .env ]; then
  say "生成配置 $DIR/.env（含随机生成的数据库密码与加密密钥）"
  umask 077
  cat > .env <<EOF
# ===== CGCH 生产配置：由 install.sh 生成。请备份本文件，加密密钥丢失后已加密的数据无法恢复 =====
CGCH_FIELD_ENCRYPT_KEY=$(openssl rand -base64 24)
MYSQL_ROOT_PASSWORD=$(rand 16)
DB_USERNAME=cgch
DB_PASSWORD=$(rand 16)
REDIS_PASSWORD=$(rand 16)

# 访问地址：绑定域名后由 install.sh 自动改为 https://域名
CGCH_SITE=:80
PUBLIC_BASE_URL=http://${IP}

# 公开页面（隐私政策等）里的公司信息：Meta / Google 审核会逐字检查，不能留空，
# 否则页面会出现「（请配置 …）」占位符。这里给的是可用的默认值，请按营业执照改成真实信息。
CGCH_PRODUCT_NAME=${CGCH_PRODUCT_NAME:-CGCH}
CGCH_COMPANY_NAME=${CGCH_COMPANY_NAME:-草根出海}
CGCH_COMPANY_NAME_EN=${CGCH_COMPANY_NAME_EN:-Hig Global}
CGCH_CONTACT_EMAIL=${CGCH_CONTACT_EMAIL:-}
CGCH_COMPANY_ADDRESS=${CGCH_COMPANY_ADDRESS:-}

# Meta（Facebook 主页 / Instagram / WhatsApp）
CGCH_META_APP_ID=
CGCH_META_APP_SECRET=
CGCH_META_WEBHOOK_VERIFY_TOKEN=$(rand 12)
CGCH_META_WA_CONFIG_ID=
CGCH_META_LOGIN_CONFIG_ID=

# YouTube / TikTok 视频评论（可选）
CGCH_YOUTUBE_CLIENT_ID=
CGCH_YOUTUBE_CLIENT_SECRET=
CGCH_TIKTOK_APP_ID=
CGCH_TIKTOK_APP_SECRET=
CGCH_TIKTOK_AUTH_URL=

# 微软 Outlook / Microsoft 365
CGCH_OAUTH_MICROSOFT_CLIENT_ID=
CGCH_OAUTH_MICROSOFT_CLIENT_SECRET=

# Google Gmail（暂不使用，Gmail 用应用专用密码绑定）
CGCH_OAUTH_GOOGLE_CLIENT_ID=
CGCH_OAUTH_GOOGLE_CLIENT_SECRET=
EOF
  umask 022
fi
# 后续版本新增的配置：已有 .env 里没有时补上（随机生成，不覆盖已有值）
if ! grep -q '^CGCH_EVOLUTION_API_KEY=' .env; then
  printf '\n# WhatsApp 扫码接入（Evolution API，与系统部署在一起；密钥自动生成，不要修改）\nCGCH_EVOLUTION_API_KEY=%s\nEVOLUTION_DB_PASSWORD=%s\n' "$(rand 24)" "$(rand 16)" >> .env
fi
grep -q '^EVOLUTION_DB_PASSWORD=' .env || echo "EVOLUTION_DB_PASSWORD=$(rand 16)" >> .env
grep -q '^CGCH_META_LOGIN_CONFIG_ID=' .env || printf '\n# Facebook 主页 / Instagram 扫码授权的登录配置编号（Meta 后台 → 企业版 Facebook 登录 → 配置）\nCGCH_META_LOGIN_CONFIG_ID=\n' >> .env
# 老版本 .env 里运营主体信息可能是空的 → 页面会显示占位符，这里只补空值、不覆盖已有配置
ensure_env_default() {
  key="$1"; val="$2"
  cur=$(grep -E "^${key}=" .env 2>/dev/null | head -1 | cut -d= -f2-)
  if [ -z "$cur" ] && [ -n "$val" ]; then
    if grep -qE "^${key}=" .env 2>/dev/null; then
      sed -i "s|^${key}=.*|${key}=${val}|" .env
    else
      printf '%s=%s\n' "$key" "$val" >> .env
    fi
  fi
}

if [ -n "${DOMAIN:-}" ]; then
  say "绑定域名 $DOMAIN（启用 HTTPS）"
  SITE="$DOMAIN"
  # 主域名（如 example.com）同时为 www.example.com 申请证书；设置 WWW=0 可关闭
  if [ "$(echo "$DOMAIN" | tr -cd . | wc -c)" = 1 ] && [ "${WWW:-1}" != 0 ]; then
    SITE="${DOMAIN}, www.${DOMAIN}"
  fi
  sed -i "s|^CGCH_SITE=.*|CGCH_SITE=\"${SITE}\"|; s|^PUBLIC_BASE_URL=.*|PUBLIC_BASE_URL=https://${DOMAIN}|" .env
  ensure_env_default CGCH_CONTACT_EMAIL "contact@${DOMAIN}"
  ensure_env_default CGCH_COMPANY_NAME "草根出海"
  ensure_env_default CGCH_COMPANY_NAME_EN "Hig Global"
fi

# ---------- 3. 编排文件（每次执行都更新到最新） ----------
cat > docker-compose.yml <<EOF
# 由 install.sh 生成，升级时会被覆盖；个性化配置请写在 .env 中
name: cgch
# 容器输出日志每个最多 3 个 × 20MB，避免长期运行占满磁盘
x-logging: &logging
  driver: json-file
  options:
    max-size: "20m"
    max-file: "3"
services:
  mysql:
    image: ${REGISTRY}/cgch-mysql:${VERSION}
    restart: unless-stopped
    logging: *logging
    # 小内存服务器：关掉 performance_schema 能省 200~400MB，缓冲池 256MB 足够几千个会话
    command: ["mysqld", "--performance-schema=OFF", "--innodb-buffer-pool-size=256M"]
    environment:
      MYSQL_ROOT_PASSWORD: \${MYSQL_ROOT_PASSWORD}
      MYSQL_DATABASE: ruoyi-vue-pro
      MYSQL_USER: \${DB_USERNAME}
      MYSQL_PASSWORD: \${DB_PASSWORD}
      TZ: Asia/Shanghai
    volumes:
      - mysql-data:/var/lib/mysql
    healthcheck:
      test: ["CMD-SHELL", 'mysql -h 127.0.0.1 -uroot -p"\$\$MYSQL_ROOT_PASSWORD" -Nse "SELECT 1" ruoyi-vue-pro']
      interval: 10s
      retries: 60

  redis:
    image: redis:7
    restart: unless-stopped
    logging: *logging
    command: ["sh", "-c", "exec redis-server --requirepass \"\$\$REDIS_PASSWORD\" --appendonly yes --maxmemory 256mb --maxmemory-policy allkeys-lru"]
    environment:
      REDIS_PASSWORD: \${REDIS_PASSWORD}
    volumes:
      - redis-data:/data

  backend:
    image: ${REGISTRY}/cgch-backend:${VERSION}
    restart: unless-stopped
    logging: *logging
    depends_on:
      mysql: { condition: service_healthy }
      redis: { condition: service_started }
    env_file: .env
    environment:
      DB_URL: "jdbc:mysql://mysql:3306/ruoyi-vue-pro?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&nullCatalogMeansCurrent=true&rewriteBatchedStatements=true"
      REDIS_HOST: redis
      CGCH_EVOLUTION_BASE_URL: http://evolution:8080
      CGCH_EVOLUTION_WEBHOOK_BASE: http://backend:48080
      # 堆上限固定住，避免后端随机器内存膨胀把 Evolution/MySQL 挤掉（可在 .env 里用 CGCH_JAVA_OPTS 覆盖）
      JAVA_OPTS: "\${CGCH_JAVA_OPTS:--Xms256m -Xmx640m -XX:MaxMetaspaceSize=320m -XX:+UseSerialGC}"
    volumes:
      - backend-logs:/root/logs
      - backend-files:/app/files

  # WhatsApp 扫码接入：开源项目 Evolution API（WhatsApp 网页版协议），只在容器网络内访问
  evolution-db:
    image: postgres:16-alpine
    restart: unless-stopped
    logging: *logging
    environment:
      POSTGRES_DB: evolution
      POSTGRES_USER: evolution
      POSTGRES_PASSWORD: \${EVOLUTION_DB_PASSWORD}
    volumes:
      - evolution-db:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U evolution -d evolution"]
      interval: 10s
      retries: 30

  evolution:
    image: \${EVOLUTION_IMAGE:-evoapicloud/evolution-api:v2.3.7}
    restart: unless-stopped
    logging: *logging
    depends_on:
      evolution-db: { condition: service_healthy }
    environment:
      SERVER_TYPE: http
      SERVER_PORT: "8080"
      SERVER_URL: http://evolution:8080
      SERVER_DISABLE_DOCS: "true"
      SERVER_DISABLE_MANAGER: "true"
      # Node 堆上限：不限制的话会随聊天记录一直涨（可在 .env 里用 CGCH_EVOLUTION_HEAP 覆盖）
      NODE_OPTIONS: "\${CGCH_EVOLUTION_HEAP:---max-old-space-size=512}"
      AUTHENTICATION_API_KEY: \${CGCH_EVOLUTION_API_KEY}
      DATABASE_PROVIDER: postgresql
      DATABASE_CONNECTION_URI: postgresql://evolution:\${EVOLUTION_DB_PASSWORD}@evolution-db:5432/evolution?schema=public
      DATABASE_CONNECTION_CLIENT_NAME: cgch
      DATABASE_SAVE_DATA_INSTANCE: "true"
      DATABASE_SAVE_DATA_NEW_MESSAGE: "true"
      DATABASE_SAVE_MESSAGE_UPDATE: "false"
      DATABASE_SAVE_DATA_CONTACTS: "true" # 保存联系人资料（含头像地址），会话里显示客户头像
      DATABASE_SAVE_DATA_CHATS: "false"
      DATABASE_SAVE_DATA_HISTORIC: "true" # 关联时同步的聊天记录也保存，以便查看其中的图片和文件
      DATABASE_SAVE_DATA_LABELS: "false"
      CACHE_REDIS_ENABLED: "false"
      CACHE_LOCAL_ENABLED: "true"
      LOG_LEVEL: ERROR,WARN,INFO
      DEL_INSTANCE: "false"
      LANGUAGE: en
      CONFIG_SESSION_PHONE_CLIENT: \${CGCH_PRODUCT_NAME:-CGCH}
      CONFIG_SESSION_PHONE_NAME: Desktop # 以桌面版身份关联，WhatsApp 才会同步完整聊天记录
      QRCODE_LIMIT: "15"
      TELEMETRY_ENABLED: "false"
      WEBSOCKET_ENABLED: "false"
      RABBITMQ_ENABLED: "false"
      WEBHOOK_GLOBAL_ENABLED: "false"
      TZ: Asia/Shanghai
    volumes:
      - evolution-instances:/evolution/instances

  web:
    image: ${REGISTRY}/cgch-web:${VERSION}
    restart: unless-stopped
    logging: *logging
    depends_on: [backend]
    environment:
      CGCH_SITE: \${CGCH_SITE}
    ports:
      - "80:80"
      - "443:443"
      - "443:443/udp"
    volumes:
      - caddy-data:/data
      - caddy-config:/config

volumes:
  mysql-data:
  redis-data:
  backend-logs:
  backend-files:
  caddy-data:
  caddy-config:
  evolution-db:
  evolution-instances:
EOF

# ---------- 4. 拉取并启动 ----------
if [ -n "${GHCR_TOKEN:-}" ]; then
  echo "$GHCR_TOKEN" | docker login ghcr.io -u "${GHCR_USER:-rrt887-glitch}" --password-stdin
fi
say "下载最新版本镜像"
if [ "${CGCH_SKIP_PULL:-0}" = "1" ]; then
  say "跳过镜像拉取（使用本地已有镜像）"
elif ! docker compose pull; then
  die "镜像下载失败。如果提示 denied / unauthorized，说明 GitHub 上的镜像是私有的：
  请把 github.com/rrt887-glitch 下 cgch-backend、cgch-web、cgch-mysql 三个 Package 设为 Public，
  或在命令前加 GHCR_USER=你的GitHub用户名 GHCR_TOKEN=只读令牌 后重试"
fi
say "启动数据库（首次启动需要导入数据，约 1～3 分钟）"
docker compose up -d mysql redis
mysql_ready=false
for i in $(seq 1 120); do
  if [ "$(docker inspect -f '{{.State.Health.Status}}' "$(docker compose ps -q mysql)" 2>/dev/null)" = healthy ]; then
    mysql_ready=true
    break
  fi
  sleep 3
done
if [ "$mysql_ready" = false ]; then
  docker compose logs --tail 80 mysql >&2 || true
  die "数据库没有在预期时间内就绪，未执行数据库升级"
fi
# 数据库升级脚本优先用 GitHub 上的最新版：SQL 修好了不用等镜像重新构建（镜像构建要十几分钟）。
# 下载失败（服务器访问不了 GitHub）时什么都不做，继续用镜像里内置的脚本，不影响升级。
SRC_REPO=${CGCH_SOURCE_REPO:-rrt887-glitch/CGCH-B2B}
# 迁移来源默认跟随部署版本：固定版本发布/回滚时用该提交的迁移，避免"旧代码 + main 新结构"
SRC_REF="main"
if [ -n "${CGCH_VERSION:-}" ] && [ "${CGCH_VERSION}" != "latest" ]; then
  SRC_REF="${CGCH_VERSION}"
fi
# 私有仓库需要令牌：把只读 token 放到 /opt/cgch/.github-token（只存服务器本地，不进仓库）
GH_TOKEN=""
for tf in "$DIR/.github-token" "/opt/cgch/.github-token"; do
  if [ -s "$tf" ]; then GH_TOKEN=$(tr -d '[:space:]' < "$tf"); break; fi
done
if [ "${CGCH_SKIP_SQL_SYNC:-0}" = "1" ]; then
  say "回滚模式：跳过从 main 同步升级脚本，使用镜像内置迁移"
else
say "获取最新数据库升级脚本"
MIG_DIR=$DIR/migrations
fetch_src() {
  if [ -n "$GH_TOKEN" ]; then
    curl -fsSL --max-time 90 -H "Authorization: Bearer $GH_TOKEN" \
      -H "Accept: application/vnd.github+json" \
      "https://api.github.com/repos/$SRC_REPO/tarball/$SRC_REF" -o /tmp/cgch-src.tgz
  else
    curl -fsSL --max-time 60 "https://codeload.github.com/$SRC_REPO/tar.gz/$SRC_REF" -o /tmp/cgch-src.tgz
  fi
}
if fetch_src 2>/dev/null; then
  rm -rf /tmp/cgch-src "$MIG_DIR.new"
  mkdir -p /tmp/cgch-src "$MIG_DIR.new"
  tar -xzf /tmp/cgch-src.tgz -C /tmp/cgch-src 2>/dev/null || true
  cp /tmp/cgch-src/*/backend/sql/mysql/cgch/migrations/*.sql "$MIG_DIR.new/" 2>/dev/null || true
  if ls "$MIG_DIR.new"/*.sql >/dev/null 2>&1; then
    rm -rf "$MIG_DIR"
    mv "$MIG_DIR.new" "$MIG_DIR"
    # 同步进正在运行的数据库容器（先清掉镜像里自带的旧脚本，避免残留）
    docker compose exec -T mysql sh -c 'rm -f /cgch-migrations/*.sql' </dev/null || true
    docker cp "$MIG_DIR/." "$(docker compose ps -q mysql):/cgch-migrations/" >/dev/null 2>&1 || true
    say "已同步 $(ls "$MIG_DIR"/*.sql | wc -l) 个升级脚本（无需等待镜像重建）"
  else
    say "下载到的脚本为空，继续使用镜像内置脚本"
  fi
else
  say "暂时访问不了 GitHub（私有仓库需在 /opt/cgch/.github-token 放只读令牌），继续使用镜像内置脚本"
fi
fi
say "更新运维脚本（备份 / 回滚）"
RAW_BASE="https://raw.githubusercontent.com/$SRC_REPO/main"
fetch_ops() {
  if [ -n "$GH_TOKEN" ]; then
    curl -fsSL --max-time 30 -H "Authorization: Bearer $GH_TOKEN" "$RAW_BASE/$1" -o "$2"
  else
    curl -fsSL --max-time 30 "$RAW_BASE/$1" -o "$2"
  fi
}
if fetch_ops deploy/backup.sh /usr/local/bin/cgch-backup.sh 2>/dev/null; then
  chmod +x /usr/local/bin/cgch-backup.sh
  say "已更新备份脚本 /usr/local/bin/cgch-backup.sh"
else
  say "备份脚本下载失败（不影响本次部署，稍后可手动重试）"
fi
if fetch_ops deploy/rollback.sh "$DIR/rollback.sh" 2>/dev/null; then
  chmod +x "$DIR/rollback.sh"
  say "已更新回滚脚本 $DIR/rollback.sh"
fi
if fetch_ops deploy/maintenance.sh /usr/local/bin/cgch-maintenance.sh 2>/dev/null; then
  chmod +x /usr/local/bin/cgch-maintenance.sh
  say "已更新维护脚本 /usr/local/bin/cgch-maintenance.sh（每周日 03:30 自动清理）"
fi
if fetch_ops deploy/oss-lifecycle.sh /usr/local/bin/cgch-oss-lifecycle.sh 2>/dev/null; then
  chmod +x /usr/local/bin/cgch-oss-lifecycle.sh
  say "已更新 OSS 生命周期脚本 /usr/local/bin/cgch-oss-lifecycle.sh（需手动执行一次）"
fi
# 首次安装时顺便装好备份定时器（容器环境/非 systemd 自动跳过）
if [ "$(id -u)" = 0 ] && [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then
  if fetch_ops deploy/systemd/cgch-backup.service /etc/systemd/system/cgch-backup.service 2>/dev/null \
     && fetch_ops deploy/systemd/cgch-backup.timer /etc/systemd/system/cgch-backup.timer 2>/dev/null; then
    systemctl daemon-reload >/dev/null 2>&1 || true
    systemctl enable --now cgch-backup.timer >/dev/null 2>&1 || true
    say "备份定时器已启用（每天 02:30）"
  fi
  # 每周维护定时器：清理旧镜像/旧备份/日志，回收磁盘
  if fetch_ops deploy/systemd/cgch-maintenance.service /etc/systemd/system/cgch-maintenance.service 2>/dev/null \
     && fetch_ops deploy/systemd/cgch-maintenance.timer /etc/systemd/system/cgch-maintenance.timer 2>/dev/null; then
    systemctl daemon-reload >/dev/null 2>&1 || true
    systemctl enable --now cgch-maintenance.timer >/dev/null 2>&1 || true
    say "维护定时器已启用（每周日 03:30 自动清理磁盘）"
  fi
fi
say "检查数据库升级"
# 升级前强制备份：有备份脚本就必须成功，失败即终止升级（避免坏迁移把数据一起带走）
if [ -x /usr/local/bin/cgch-backup.sh ]; then
  say "升级前备份数据库与配置（失败会终止升级）"
  /usr/local/bin/cgch-backup.sh --pre-upgrade || die "升级前备份失败，已停止升级（请先处理磁盘/备份问题）"
else
  say "警告：未安装 /usr/local/bin/cgch-backup.sh，本次升级没有数据库备份（上线后请尽快按 docs/OPS-RUNBOOK.md 配置）"
fi
docker compose exec -T mysql cgch-migrate </dev/null || die "数据库升级失败，请把上面的输出发给技术支持"
# 迁移可能修改 OAuth2 客户端配置或菜单/角色权限；相关配置在 Redis 有缓存，
# 这里主动清掉，避免迁移后仍命中旧缓存（如 token 有效期、新增菜单权限 403）
docker compose exec -T redis sh -c 'for p in "oauth_client*" "permission_menu_ids*" "menu_role_ids*" "auth_permission_snapshot*"; do redis-cli -a "$REDIS_PASSWORD" --no-auth-warning --raw KEYS "$p" | xargs -r redis-cli -a "$REDIS_PASSWORD" --no-auth-warning DEL; done' </dev/null >/dev/null 2>&1 || true
say "启动服务"
docker compose up -d --remove-orphans
# 清理升级后不再使用的旧镜像（只删没有容器在用、也没有标签的镜像），避免每次升级多占 1~2GB 磁盘
docker image prune -f >/dev/null 2>&1 || true

wait_backend() {
  for i in $(seq 1 90); do
    if docker compose exec -T web wget -q -O /dev/null "http://backend:48080/admin-api/public/site/about" </dev/null 2>/dev/null; then
      return 0
    fi
    sleep 4
  done
  docker compose ps; docker compose logs --tail 80 backend
  die "后端没有在预期时间内启动，请把上面的日志发给技术支持"
}
wait_backend

# 附件默认存数据库，访问地址要和对外地址一致（上游默认是 127.0.0.1）
URL=$(grep '^PUBLIC_BASE_URL=' .env | cut -d= -f2-)
sql() { docker compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -s ruoyi-vue-pro' 2>/dev/null <<< "$1"; }
CUR=$(sql "SELECT JSON_UNQUOTE(JSON_EXTRACT(config, '\$.domain')) FROM infra_file_config WHERE id = 4;" || true)
if [ -n "$CUR" ] && [ "$CUR" != "$URL" ]; then
  say "更新附件访问地址为 $URL"
  sql "UPDATE infra_file_config SET config = JSON_SET(config, '\$.domain', '$URL') WHERE id = 4;"
  docker compose restart backend >/dev/null
  wait_backend
fi

# 记录本次部署的版本（镜像里带了 revision 标签），回滚时据此选上一个版本
BACKEND_IMAGE=$(docker compose config --images 2>/dev/null | grep -m1 'cgch-backend' || true)
if [ -n "$BACKEND_IMAGE" ]; then
  DEPLOYED_SHA=$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$BACKEND_IMAGE" 2>/dev/null || true)
  if [ -n "$DEPLOYED_SHA" ] && [ "$DEPLOYED_SHA" != "<no value>" ]; then
    mkdir -p "$DIR"
    printf '%s %s\n' "$(date '+%F %T')" "$DEPLOYED_SHA" >> "$DIR/deploy-history.log"
    tail -n 30 "$DIR/deploy-history.log" > "$DIR/deploy-history.tmp" && mv "$DIR/deploy-history.tmp" "$DIR/deploy-history.log"
    say "当前版本：${DEPLOYED_SHA:0:8}"
  fi
fi

say "安装完成：$URL"
cat <<EOF

  管理后台：$URL   （首次登录账号 admin / admin123，登录后请立即修改密码）
  公开页面：$URL/privacy  $URL/terms  $URL/data-deletion  $URL/about
  配置文件：$DIR/.env   （请备份；修改后执行 cd $DIR && docker compose up -d 生效）
  查看日志：cd $DIR && docker compose logs -f backend

  阿里云轻量服务器请在「防火墙」中放行 80、443（TCP）和 443（UDP，HTTP/3 加速用）端口。
EOF
}

main "$@" </dev/null
