#!/usr/bin/env bash
# 02-install-app.sh —— 安装并启动 systemd 服务
# 前提：ledger-java.jar 已放到 /opt/ledger/app/，/opt/ledger/env 已按 env.example 填好
set -euo pipefail

JAR=/opt/ledger/app/ledger-java.jar
ENVF=/opt/ledger/env
UNIT=/etc/systemd/system/ledger.service
SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

[ "$(id -u)" -eq 0 ] || { echo "请用 root 执行"; exit 1; }
[ -f "$JAR" ] || { echo "找不到 $JAR，请先 scp 上传"; exit 1; }

if [ ! -f "$ENVF" ]; then
  cp "$SRC_DIR/env.example" "$ENVF"
  chmod 600 "$ENVF"
  echo "!! 已生成 $ENVF，请先 vi $ENVF 改掉 4 个密码后再重跑本脚本"
  exit 1
fi

if grep -q 'CHANGE_ME' "$ENVF"; then
  echo "!! $ENVF 里还有 CHANGE_ME 占位符，先改掉再启动"
  exit 1
fi

echo "==> 1/4 目录与权限"
mkdir -p /opt/ledger/data/uploads /opt/ledger/data/stores /opt/ledger/logs /opt/ledger/backup
chown -R ledgerapp:ledgerapp /opt/ledger
chown ledgerapp:ledgerapp "$ENVF"
chmod 600 "$ENVF"

echo "==> 2/4 安装 systemd 单元"
cp "$SRC_DIR/ledger.service" "$UNIT"
systemctl daemon-reload
systemctl enable ledger

echo "==> 3/4 启动"
systemctl restart ledger
sleep 8

echo "==> 4/4 自检"
systemctl status ledger --no-pager || true
echo "---- 最近日志 ----"
journalctl -u ledger -n 30 --no-pager || true
echo "---- 健康检查 ----"
if curl -fsS -o /dev/null -w 'HTTP %{http_code}\n' http://127.0.0.1:8080/login; then
  echo "服务已启动：http://127.0.0.1:8080/login"
else
  echo "!! 8080 没有响应，请看上面的日志"
  exit 1
fi
