#!/usr/bin/env bash
# CGCH 备份脚本：数据库 + Evolution 数据 + 部署状态文件
#
# 用法：
#   cgch-backup.sh                 日常备份（保留 7 天）
#   cgch-backup.sh --pre-upgrade   升级前备份（必须成功，否则调用方应终止升级）
#
# 可选环境变量（写在 /opt/cgch/.env.backup 或 systemd EnvironmentFile）：
#   BACKUP_DIR=/var/backups/cgch          本地备份目录
#   BACKUP_RETENTION_DAYS=7               本地保留天数
#   BACKUP_OSS_BUCKET=oss://xxx/cgch      配置后自动上传到阿里云 OSS（需要 ossutil 已安装）
#   BACKUP_NOTIFY_WEBHOOK=https://...     企业微信/飞书 webhook，备份成功/失败都会通知
#   BACKUP_HEARTBEAT_URL=https://...     UptimeRobot Push 监控地址（备份成功心跳，超时未收到即告警）
#   BACKUP_ENCRYPT_PASS=强口令            设置后上传 OSS 的备份是加密单文件（数据库/Evolution/.env 全加密）；
#                                          口令丢失=备份无法恢复，务必存到密码管理器
#   BACKUP_MIN_FREE_GB=10                 升级前磁盘剩余空间下限（GB）
set -uo pipefail

DIR=/opt/cgch
BACKUP_DIR="${BACKUP_DIR:-/var/backups/cgch}"
RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-7}"
MIN_FREE_GB="${BACKUP_MIN_FREE_GB:-10}"
TS="$(date +%F-%H%M%S)"
MODE="${1:-daily}"
PREFIX="cgch-backup"
[ "$MODE" = "--pre-upgrade" ] && PREFIX="pre-upgrade"
if [ "$MODE" = "--pre-upgrade" ]; then
  OUT="$BACKUP_DIR/pre-upgrade-$TS"
else
  OUT="$BACKUP_DIR/$TS"
fi
FAILED=0

say() { printf '\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m!! %s\033[0m\n' "$*"; }
err() { printf '\033[1;31m错误：%s\033[0m\n' "$*" >&2; }

notify() {
  local status="$1" message="$2"
  [ -n "${BACKUP_NOTIFY_WEBHOOK:-}" ] || return 0
  local text="[CGCH 备份] $status\n主机: $(hostname)\n时间: $(date '+%F %T')\n$message"
  local url="${BACKUP_NOTIFY_WEBHOOK}"
  # 飞书自定义机器人格式与企微不同，按 URL 自动识别
  if printf '%s' "$url" | grep -qiE 'feishu|larksuite'; then
    curl -fsS -m 10 -H 'Content-Type: application/json' \
      -d "{\"msg_type\":\"text\",\"content\":{\"text\":\"$text\"}}" \
      "$url" >/dev/null 2>&1 || warn "备份通知发送失败"
  else
    curl -fsS -m 10 -H 'Content-Type: application/json' \
      -d "{\"msgtype\":\"text\",\"text\":{\"content\":\"$text\"}}" \
      "$url" >/dev/null 2>&1 || warn "备份通知发送失败"
  fi
}

die() {
  err "$*"
  notify "失败" "$*"
  exit 1
}

cd "$DIR" || die "目录不存在：$DIR"

# 手动执行时也加载配置文件（systemd 定时器通过 EnvironmentFile 加载，手动执行默认不会）
if [ -f /opt/cgch/.env.backup ]; then
  set -a
  . /opt/cgch/.env.backup
  set +a
fi

# ---------- 0. 前置检查 ----------
[ -x "$(command -v docker)" ] || die "找不到 docker"
docker compose ps -q mysql >/dev/null 2>&1 || die "docker compose 不可用（$DIR）"

FREE_GB=$(df -BG /var/backups 2>/dev/null | awk 'NR==2 {gsub("G","",$4); print $4}')
if [ -n "$FREE_GB" ] && [ "$FREE_GB" -lt "$MIN_FREE_GB" ]; then
  die "磁盘剩余空间不足（${FREE_GB}GB < ${MIN_FREE_GB}GB），请先清理后再备份/升级"
fi

mkdir -p "$OUT" || die "无法创建备份目录 $OUT"
say "备份开始：$OUT"

# ---------- 1. MySQL ----------
say "备份 MySQL..."
docker compose exec -T mysql sh -c 'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
  --single-transaction --quick --routines --triggers --events --default-character-set=utf8mb4 ruoyi-vue-pro' \
  | gzip -1 > "$OUT/mysql.sql.gz" || die "MySQL 备份失败"
[ -s "$OUT/mysql.sql.gz" ] || die "MySQL 备份文件为空"
# 校验备份可解压
gzip -t "$OUT/mysql.sql.gz" || die "MySQL 备份文件损坏"

# ---------- 2. Evolution（WhatsApp 会话数据库 + 实例凭证）----------
if docker compose ps -q evolution-db >/dev/null 2>&1; then
  say "备份 Evolution 数据库..."
  docker compose exec -T evolution-db sh -c 'exec pg_dump -U evolution evolution' \
    | gzip -1 > "$OUT/evolution.sql.gz" || warn "Evolution 数据库备份失败（WhatsApp 历史可能不完整）"
fi

if docker volume inspect cgch_evolution-instances >/dev/null 2>&1; then
  say "备份 Evolution 实例数据..."
  docker run --rm -v cgch_evolution-instances:/v:ro -v "$OUT":/b alpine:3 \
    tar czf /b/evolution-instances.tgz -C /v . >/dev/null 2>&1 || warn "Evolution 实例数据备份失败"
fi

# ---------- 3. 部署状态文件（.env 含字段加密密钥，必须备份）----------
say "备份部署配置与证书..."
for f in .env docker-compose.yml docker-compose.override.yml site-extra.caddy image-registry; do
  if [ -f "$DIR/$f" ]; then
    cp -a "$DIR/$f" "$OUT/" 2>/dev/null || die "备份关键文件 $f 失败"
  fi
done
# .env 含数据库密码与字段加密密钥，未配置加密时给出明确警告（OSS 上为明文）
if [ -f "$OUT/.env" ] && [ -z "${BACKUP_ENCRYPT_PASS:-}" ] && [ -n "${BACKUP_OSS_BUCKET:-}" ]; then
  warn "注意：BACKUP_ENCRYPT_PASS 未设置，.env（含数据库密码/字段加密密钥）将以明文上传 OSS"
fi
[ -d "$DIR/certs" ] && tar czf "$OUT/certs.tgz" -C "$DIR" certs
# ---------- 4. 校验与清单 ----------
( cd "$OUT" && sha256sum ./* > SHA256SUMS 2>/dev/null ) || true
TOTAL=$(du -sh "$OUT" | awk '{print $1}')
say "备份完成：$OUT（$TOTAL）"

# ---------- 5. 上传异地（OSS）----------
if [ -n "${BACKUP_OSS_BUCKET:-}" ]; then
  if command -v ossutil >/dev/null 2>&1; then
    say "上传到 OSS：$BACKUP_OSS_BUCKET"
    if [ -n "${BACKUP_ENCRYPT_PASS:-}" ]; then
      # 配置了口令：整个备份目录打成加密单文件上传（数据库 dump / Evolution / .env 全部加密），
      # 本地仍保留明文（只有 root 能读），便于就地排查与快速恢复。
      ENC="$BACKUP_DIR/$TS.tar.gz.enc"
      tar czf - -C "$OUT" . | openssl enc -aes-256-cbc -salt -pbkdf2 \
        -pass env:BACKUP_ENCRYPT_PASS -out "$ENC" \
        || die "备份加密失败（本地备份已保留：$OUT）"
      ossutil cp "$ENC" "${BACKUP_OSS_BUCKET%/}/$TS/backup.tar.gz.enc" -f >/dev/null 2>&1 \
        || die "OSS 上传失败（本地备份已保留，加密包：$ENC）"
      rm -f "$ENC"
      say "已上传加密备份（解压需 BACKUP_ENCRYPT_PASS）"
    else
      ossutil cp -r "$OUT" "${BACKUP_OSS_BUCKET%/}/$TS/" -f >/dev/null 2>&1 \
        || die "OSS 上传失败（本地备份已保留）"
    fi
  else
    die "已配置 BACKUP_OSS_BUCKET 但未安装 ossutil，异地备份没有完成（请安装 ossutil 或临时移除该配置）"
  fi
fi

# ---------- 6. 清理旧备份 ----------
find "$BACKUP_DIR" -maxdepth 1 -type d -name '20*' -mtime +"$RETENTION_DAYS" -exec rm -rf {} + 2>/dev/null || true
# 升级前备份只保留最近 3 份（每次部署一份，避免占满磁盘）
# 注意：这里不能只在 --pre-upgrade 模式执行，否则手动备份/历史部署的旧目录会一直残留
ls -1dt "$BACKUP_DIR"/pre-upgrade-* 2>/dev/null | tail -n +4 | while read -r old; do rm -rf "$old"; done

notify "成功" "目录：$OUT\n大小：$TOTAL\n模式：$MODE"
# 备份心跳：配置 BACKUP_HEARTBEAT_URL（UptimeRobot Push 监控地址）后，成功后打点；
# 超过设定周期没收到心跳会由 UptimeRobot 发告警（能发现"备份根本没跑"这类静默故障）
if [ -n "${BACKUP_HEARTBEAT_URL:-}" ]; then
  curl -fsS -m 10 "${BACKUP_HEARTBEAT_URL}" >/dev/null 2>&1 && say "已发送备份心跳" || warn "备份心跳发送失败（备份本身已完成）"
fi
say "全部完成"
