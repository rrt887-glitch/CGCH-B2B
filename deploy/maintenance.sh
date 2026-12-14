#!/usr/bin/env bash
# CGCH 每周维护脚本：清理旧镜像 / 旧备份 / 日志 / 临时文件，回收磁盘
#
# 设计原则：
#   1) 只删除「确定没用」的东西：未使用的旧镜像（保留 7 天内用于回滚）、旧备份、日志、临时文件
#   2) 不动正在运行的容器、不动 7 天内镜像、不动最近备份、不动数据库数据
#   3) 所有操作记录到 /var/log/cgch-maintenance.log，便于事后核对
#
# 用法：cgch-maintenance.sh          （systemd timer 每周日 03:30 自动执行）
set -uo pipefail

DIR=/opt/cgch
BACKUP_DIR="${BACKUP_DIR:-/var/backups/cgch}"
LOG=/var/log/cgch-maintenance.log
KEEP_PREUPGRADE=3
KEEP_DAILY=7
IMAGE_KEEP_HOURS=168
JOURNAL_MAX=300M

mkdir -p "$(dirname "$LOG")"
exec >>"$LOG" 2>&1

say() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }
say "===== 维护开始 ====="

before_kb=$(df -k --output=used / | tail -1 | tr -d ' ')

# ---------- 1. Docker：旧镜像 / 构建缓存 / 已退出容器 ----------
# 只删「没有容器在用且创建超过 7 天」的镜像；当前 latest 在用，近 7 天镜像保留用于回滚
say "清理未使用的旧镜像（保留最近 7 天）"
docker image prune -a -f --filter "until=${IMAGE_KEEP_HOURS}h" >/dev/null 2>&1 || say "镜像清理跳过（docker 不可用）"
say "清理构建缓存"
docker builder prune -f --filter "until=${IMAGE_KEEP_HOURS}h" >/dev/null 2>&1 || true
say "清理已退出容器"
docker container prune -f >/dev/null 2>&1 || true

# ---------- 2. 备份目录：升级前备份只留 3 份，每日备份只留 7 份 ----------
if [ -d "$BACKUP_DIR" ]; then
  say "清理旧升级前备份（保留最近 ${KEEP_PREUPGRADE} 份）"
  ls -1dt "$BACKUP_DIR"/pre-upgrade-* 2>/dev/null | tail -n +$((KEEP_PREUPGRADE + 1)) | while read -r old; do
    [ -n "$old" ] && rm -rf "$old"
  done

  say "清理旧每日备份（保留最近 ${KEEP_DAILY} 份）"
  ls -1dt "$BACKUP_DIR"/20* 2>/dev/null | tail -n +$((KEEP_DAILY + 1)) | while read -r old; do
    [ -n "$old" ] && rm -rf "$old"
  done

  # 加密包上传失败的残留（正常上传成功后脚本会自己删除）
  find "$BACKUP_DIR" -maxdepth 1 -name '*.tar.gz.enc' -mtime +2 -exec rm -f {} + 2>/dev/null || true
fi

# ---------- 3. 系统日志 ----------
# journal 限制到 300M（容器日志已由 docker 的 20m×3 轮转限制，这里兜底）
say "限制 systemd journal 到 ${JOURNAL_MAX}"
journalctl --vacuum-size="${JOURNAL_MAX}" >/dev/null 2>&1 || true

# ---------- 4. /tmp 临时文件 ----------
# 安装日志、restore 演练残留、加密包临时文件等，只清 7 天前的
say "清理 /tmp 下 7 天前的部署/演练临时文件"
find /tmp -maxdepth 1 \( -name 'cgch-*' -o -name 'install*.log' -o -name 'restore-*' -o -name 'b.enc' \) \
  -mtime +7 -exec rm -rf {} + 2>/dev/null || true

# ---------- 5. MySQL binlog ----------
# MySQL 8 默认保留 30 天 binlog；本项目单机无主从复制，7 天足够（备份已包含全量数据）
if [ -d "$DIR" ] && docker compose -f "$DIR/docker-compose.yml" ps -q mysql >/dev/null 2>&1; then
  say "清理 MySQL 7 天前的 binlog"
  docker compose -f "$DIR/docker-compose.yml" exec -T mysql sh -c \
    'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "PURGE BINARY LOGS BEFORE DATE_SUB(NOW(), INTERVAL 7 DAY);"' \
    </dev/null >/dev/null 2>&1 || say "binlog 清理跳过（可能没有 binlog 或权限不足）"
fi

# ---------- 6. 汇总 ----------
after_kb=$(df -k --output=used / | tail -1 | tr -d ' ')
freed_mb=$(( (before_kb - after_kb) / 1024 ))
[ "$freed_mb" -lt 0 ] && freed_mb=0
say "维护完成：释放约 ${freed_mb}MB，当前磁盘：$(df -h / | tail -1)"
say "===== 维护结束 ====="
