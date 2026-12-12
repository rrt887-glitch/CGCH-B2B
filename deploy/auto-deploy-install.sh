#!/usr/bin/env bash
# 安装「自动部署」定时器：每天 01:00 检查一次新镜像，有就自动部署
#
# 用法（服务器上以 root 执行一次）：
#   curl -fsSL https://raw.githubusercontent.com/rrt887-glitch/CGCH-B2B/main/deploy/auto-deploy-install.sh | bash
#
# 关闭：systemctl disable --now cgch-autodeploy.timer
# 暂停：touch /opt/cgch/autodeploy.disabled
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "请用 root 执行"; exit 1; }

REPO=${CGCH_SOURCE_REPO:-rrt887-glitch/CGCH-B2B}
DIR=/opt/cgch
# 私有仓库需要只读令牌：放到 /opt/cgch/.github-token（只存服务器，不进仓库）
GH_TOKEN=""
for tf in "$DIR/.github-token" "/opt/cgch/.github-token"; do
  if [ -s "$tf" ]; then GH_TOKEN=$(tr -d '[:space:]' < "$tf"); break; fi
done
gh_get() { # gh_get <仓库内路径> <本地目标>
  if [ -n "$GH_TOKEN" ]; then
    curl -fsSL --max-time 90 -H "Authorization: Bearer $GH_TOKEN" \
      "https://raw.githubusercontent.com/$REPO/main/$1" -o "$2"
  else
    curl -fsSL --max-time 60 "https://raw.githubusercontent.com/$REPO/main/$1" -o "$2"
  fi
}


# 脚本本体
gh_get deploy/auto-deploy.sh /usr/local/bin/cgch-auto-deploy
gh_get deploy/install.sh "$DIR/install.sh" || true
chmod +x /usr/local/bin/cgch-auto-deploy

# 回滚脚本放到 /opt/cgch/rollback.sh，随时可用
mkdir -p /opt/cgch
gh_get deploy/rollback.sh /opt/cgch/rollback.sh
chmod +x /opt/cgch/rollback.sh

# 服务：一次执行
cat >/etc/systemd/system/cgch-autodeploy.service <<'EOF'
[Unit]
Description=CGCH 自动部署（有新的镜像时升级）
After=docker.service network-online.target
Wants=network-online.target

[Service]
Type=oneshot
ExecStart=/usr/local/bin/cgch-auto-deploy
Nice=10
IOSchedulingClass=best-effort
IOSchedulingPriority=7
EOF

# 定时器：每天北京时间 01:00 检查并部署新镜像（收费客户建议夜间发布，避免影响白天使用）
# 服务器时区需为 Asia/Shanghai；若为 UTC，请把 OnCalendar 改成 17:00（= 北京 01:00）
cat >/etc/systemd/system/cgch-autodeploy.timer <<'EOF'
[Unit]
Description=CGCH 每日 01:00 自动部署检查

[Timer]
OnCalendar=*-*-* 01:00:00
Persistent=true
RandomizedDelaySec=300
Unit=cgch-autodeploy.service

[Install]
WantedBy=timers.target
EOF

systemctl daemon-reload
systemctl enable --now cgch-autodeploy.timer

echo
echo "✅ 自动部署已开启：每天 01:00 检查一次，有新镜像会自动升级"
echo
echo "常用命令："
echo "  查看状态：systemctl list-timers cgch-autodeploy.timer"
echo "  立即检查一次：systemctl start cgch-autodeploy.service"
echo "  查看日志：journalctl -u cgch-autodeploy.service -n 50 --no-pager"
echo "  暂停自动部署：touch /opt/cgch/autodeploy.disabled"
echo "  恢复自动部署：rm /opt/cgch/autodeploy.disabled"
echo "  关闭自动部署：systemctl disable --now cgch-autodeploy.timer"
echo
echo "回滚到上一个版本：bash /opt/cgch/rollback.sh"
echo "看部署历史：bash /opt/cgch/rollback.sh --list"
