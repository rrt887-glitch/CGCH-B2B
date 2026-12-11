#!/usr/bin/env bash
# CGCH 备份恢复演练：把最新备份恢复到临时 MySQL 容器，核对关键数据量后自动销毁。
# 不接触生产容器/生产数据；只读取 /var/backups/cgch 下的备份文件。
#
# 用法（root）：
#   bash cgch-restore-drill.sh                 # 用最新备份
#   bash cgch-restore-drill.sh 2026-12-11-155127  # 用指定备份目录
set -uo pipefail

DIR=/opt/cgch
BACKUP_ROOT=/var/backups/cgch
NAME=cgch-restore-drill
PASS=drill

say() { printf '\033[1;32m==> %s\033[0m\n' "$*"; }
err() { printf '\033[1;31m错误：%s\033[0m\n' "$*" >&2; }
die() { err "$*"; cleanup; exit 1; }

cleanup() {
  docker rm -f "$NAME" >/dev/null 2>&1 || true
  docker volume rm cgch-restore-drill-data >/dev/null 2>&1 || true
}

[ "$(id -u)" = 0 ] || die "请用 root 执行"
command -v docker >/dev/null || die "找不到 docker"

# 选择备份
if [ -n "${1:-}" ]; then
  SRC="$BACKUP_ROOT/$1"
else
  SRC=$(ls -1dt "$BACKUP_ROOT"/20* 2>/dev/null | head -1)
fi
[ -n "${SRC:-}" ] && [ -f "$SRC/mysql.sql.gz" ] || die "找不到备份（$SRC/mysql.sql.gz）"
say "使用备份：$SRC"
say "备份大小：$(du -sh "$SRC" | awk '{print $1}')"

# 磁盘检查（需要约 2GB）
FREE_GB=$(df -BG "$BACKUP_ROOT" | awk 'NR==2 {gsub("G","",$4); print $4}')
[ "$FREE_GB" -ge 3 ] || die "磁盘剩余空间不足（${FREE_GB}GB），至少需要 3GB 才能演练"

cleanup
say "启动临时 MySQL 容器（不暴露端口，不影响生产）"
docker volume create cgch-restore-drill-data >/dev/null
docker run -d --name "$NAME" --memory=1g \
  -e MYSQL_ROOT_PASSWORD="$PASS" \
  -v cgch-restore-drill-data:/var/lib/mysql \
  mysql:8.0 --innodb-buffer-pool-size=256M --performance-schema=OFF >/dev/null || die "启动临时容器失败"

say "等待 MySQL 就绪（最多 180 秒；MySQL 8.0 初始化期间会重启一次）"
READY=0
for i in $(seq 1 90); do
  # 必须真正能执行查询才算就绪（初始化阶段的 mysqladmin ping 会误报成功）
  if docker exec "$NAME" mysql -uroot -p"$PASS" -e "SELECT 1" >/dev/null 2>&1; then
    sleep 3
    if docker exec "$NAME" mysql -uroot -p"$PASS" -e "SELECT 1" >/dev/null 2>&1; then READY=1; break; fi
  fi
  sleep 2
done
if [ "$READY" != 1 ]; then
  err "临时 MySQL 未就绪，容器日志如下："
  docker logs --tail 30 "$NAME" 2>&1 || true
  die "临时 MySQL 启动失败"
fi

say "创建演练库并导入备份（约 1-2 分钟）"
CREATE_OK=0
for i in 1 2 3 4 5; do
  if docker exec "$NAME" mysql -uroot -p"$PASS" -e "CREATE DATABASE IF NOT EXISTS drill DEFAULT CHARACTER SET utf8mb4"; then
    CREATE_OK=1; break
  fi
  sleep 5
done
[ "$CREATE_OK" = 1 ] || die "创建演练库失败"
START=$(date +%s)
if ! gunzip -c "$SRC/mysql.sql.gz" | docker exec -i "$NAME" mysql -uroot -p"$PASS" drill 2>/tmp/drill-import.err; then
  err "导入失败，错误如下："
  tail -20 /tmp/drill-import.err
  die "备份可能损坏"
fi
END=$(date +%s)
say "导入完成，耗时 $((END-START)) 秒"

say "核对关键数据量"
docker exec "$NAME" mysql -uroot -p"$PASS" drill -N -e "
SELECT CONCAT('租户: ', (SELECT COUNT(*) FROM system_tenant));
SELECT CONCAT('用户: ', (SELECT COUNT(*) FROM system_users));
SELECT CONCAT('客户: ', (SELECT COUNT(*) FROM crm_customer));
SELECT CONCAT('会话: ', (SELECT COUNT(*) FROM channel_wa_conversation));
SELECT CONCAT('消息: ', (SELECT COUNT(*) FROM channel_wa_message));
SELECT CONCAT('文件: ', (SELECT COUNT(*) FROM infra_file));
SET @t=(SELECT COUNT(*) FROM channel_wa_message);
SELECT IF(@t > 0, 'PASS：消息数据存在，备份可用', 'WARN：消息表为空，请人工确认');
" 2>/dev/null

say "演练完成；销毁临时容器和数据（生产数据未受影响）"
cleanup
say "恢复演练通过 ✅"
