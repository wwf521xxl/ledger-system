#!/usr/bin/env bash
# 03-backup.sh —— 每日备份：数据库 dump + 上传文件镜像
# 安装：cp 03-backup.sh /opt/ledger/03-backup.sh && chmod +x /opt/ledger/03-backup.sh
# cron：30 3 * * * /opt/ledger/03-backup.sh >> /opt/ledger/logs/backup.log 2>&1
set -euo pipefail

DEST=/opt/ledger/backup
KEEP_DAYS=14
ENVF=/opt/ledger/env

[ -f "$ENVF" ] || { echo "找不到 $ENVF"; exit 1; }
set -a
# shellcheck disable=SC1090
. "$ENVF"
set +a

mkdir -p "$DEST"
STAMP=$(date +%F)
FILE="$DEST/ledger_${STAMP}.dump"

echo "[$(date '+%F %T')] 开始备份 -> $FILE"

PGPASSWORD="${DB_PASSWORD}" pg_dump \
  -h 127.0.0.1 -p 5433 -U ledger \
  -Fc -Z6 -d ledger -f "$FILE"

# 校验 dump 完整性（能被列出目录即基本可用）
pg_restore -l "$FILE" > /dev/null
echo "[$(date '+%F %T')] dump 完成：$(du -h "$FILE" | cut -f1)"

# 上传文件镜像（每周日做一次，平时只做数据库）
if [ "$(date +%u)" = "7" ]; then
  rsync -a --delete /opt/ledger/data/uploads/ "$DEST/uploads/"
  echo "[$(date '+%F %T')] 上传目录镜像完成"
fi

# 只保留最近 N 天
find "$DEST" -maxdepth 1 -name 'ledger_*.dump' -mtime +"$KEEP_DAYS" -delete

echo "[$(date '+%F %T')] 备份结束，当前备份："
ls -lh "$DEST"/ledger_*.dump | tail -n 5
