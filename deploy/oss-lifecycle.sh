#!/usr/bin/env bash
# 为 OSS 备份桶配置生命周期：备份文件保留 N 天后自动删除（默认 30 天）
#
# 背景：备份脚本每次上传到 oss://<bucket>/<prefix>/<时间戳>/backup.tar.gz.enc，
#       如果不配生命周期，OSS 上的备份会无限累积（每天约 450MB，一年上百 GB）。
#
# 用法（服务器上 root 执行，需已配置好 ossutil）：
#   bash oss-lifecycle.sh            # 配置 30 天生命周期（幂等，可重复执行）
#   OSS_LIFECYCLE_DAYS=60 bash oss-lifecycle.sh
#   bash oss-lifecycle.sh --get      # 只看当前规则
#
# 配置来源：/opt/cgch/.env.backup 里的 BACKUP_OSS_BUCKET（如 oss://cgch-backup/cgch）
set -uo pipefail

DAYS="${OSS_LIFECYCLE_DAYS:-30}"
ENV_FILE=/opt/cgch/.env.backup

say() { printf '\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m!! %s\033[0m\n' "$*"; }
die() { printf '\033[1;31m错误：%s\033[0m\n' "$*" >&2; exit 1; }

command -v ossutil >/dev/null 2>&1 || die "未安装 ossutil（先按运维手册安装并配置 AK）"

# 读取 OSS 配置
BUCKET_URL="${BACKUP_OSS_BUCKET:-}"
if [ -z "$BUCKET_URL" ] && [ -f "$ENV_FILE" ]; then
  # shellcheck disable=SC1090
  . "$ENV_FILE" 2>/dev/null || true
  BUCKET_URL="${BACKUP_OSS_BUCKET:-}"
fi
[ -n "$BUCKET_URL" ] || die "未配置 BACKUP_OSS_BUCKET（请在 /opt/cgch/.env.backup 里配置）"

# 解析 bucket 与 prefix：oss://cgch-backup/cgch → bucket=oss://cgch-backup, prefix=cgch/
REST="${BUCKET_URL#oss://}"
REST="${REST%/}"
BUCKET="oss://${REST%%/*}"
PREFIX=""
case "$REST" in
  */*) PREFIX="${REST#*/}/" ;;
esac
# 去掉可能重复的结尾斜杠
PREFIX="$(printf '%s' "$PREFIX" | sed 's#//*#/#g; s#^/##')"

say "OSS 桶：$BUCKET，清理范围：${PREFIX:-（整个桶）}，保留天数：${DAYS}"

if [ "${1:-}" = "--get" ]; then
  ossutil lifecycle --method get "$BUCKET" 2>&1 || die "读取生命周期失败"
  exit 0
fi

XML=/tmp/oss-lifecycle-cgch.xml
cat >"$XML" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<LifecycleConfiguration>
  <Rule>
    <ID>cgch-backup-expire</ID>
    <Prefix>${PREFIX}</Prefix>
    <Status>Enabled</Status>
    <Expiration>
      <Days>${DAYS}</Days>
    </Expiration>
  </Rule>
  <Rule>
    <ID>cgch-backup-abort-upload</ID>
    <Prefix>${PREFIX}</Prefix>
    <Status>Enabled</Status>
    <AbortIncompleteMultipartUpload>
      <DaysAfterInitiation>1</DaysAfterInitiation>
    </AbortIncompleteMultipartUpload>
  </Rule>
</LifecycleConfiguration>
EOF

say "写入生命周期规则"
ossutil lifecycle --method put "$BUCKET" "$XML" || die "写入生命周期失败（检查 ossutil AK 权限：需要 oss:PutBucketLifecycle）"
rm -f "$XML"

say "当前规则："
ossutil lifecycle --method get "$BUCKET" || warn "读取规则失败（不影响已生效的规则）"

say "完成：${PREFIX:-整个桶} 下的备份将在 ${DAYS} 天后自动删除"
