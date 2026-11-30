#!/usr/bin/env bash
# 02-restore-db.sh —— 把旧机的 dump 恢复进新库
# 用法：bash 02-restore-db.sh /tmp/ledger.dump
set -euo pipefail

DUMP="${1:-/tmp/ledger.dump}"
[ "$(id -u)" -eq 0 ] || { echo "请用 root 执行"; exit 1; }
[ -f "$DUMP" ] || { echo "找不到 dump 文件：$DUMP"; exit 1; }

echo "==> 1/5 检查目标库状态"
EXIST=$(su - postgres -c "psql -p 5433 -tAc \"SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind='r'\"")
echo "public schema 现有表数量：$EXIST"
if [ "$EXIST" != "0" ]; then
  echo "!! 目标库不是空的。若是重跑，先清空："
  echo "   su - postgres -c 'dropdb -p 5433 ledger' && su - postgres -c 'createdb -p 5433 -O ledger ledger'"
  read -r -p "仍然继续恢复？(yes/no) " ANS
  [ "$ANS" = "yes" ] || exit 1
fi

echo "==> 2/5 pg_restore（并行 4）"
su - postgres -c "pg_restore -p 5433 -d ledger --no-owner --no-privileges -j 4 '$DUMP'"

echo "==> 3/5 表/序列属主改为 ledger"
cat > /tmp/owner.sql <<'SQL'
DO $$
DECLARE r record;
BEGIN
  FOR r IN SELECT tablename FROM pg_tables WHERE schemaname = 'public' LOOP
    EXECUTE format('ALTER TABLE public.%I OWNER TO ledger', r.tablename);
  END LOOP;
  FOR r IN SELECT sequencename FROM pg_sequences WHERE schemaname = 'public' LOOP
    EXECUTE format('ALTER SEQUENCE public.%I OWNER TO ledger', r.sequencename);
  END LOOP;
END
$$;
SQL
chown postgres:postgres /tmp/owner.sql && chmod 600 /tmp/owner.sql
su - postgres -c "psql -p 5433 -d ledger -v ON_ERROR_STOP=1 -f /tmp/owner.sql"
rm -f /tmp/owner.sql

echo "==> 4/5 ANALYZE（重建统计信息，避免首查很慢）"
su - postgres -c "psql -p 5433 -d ledger -c 'ANALYZE;'"

echo "==> 5/5 上传目录属主"
chown -R ledgerapp:ledgerapp /opt/ledger/data 2>/dev/null || true

echo
echo "================ 数据核对 ================"
cat > /tmp/count.sql <<'SQL'
SELECT (SELECT count(*) FROM flows)          AS flows,
       (SELECT count(*) FROM stores)         AS stores,
       (SELECT count(*) FROM upload_batches) AS batches,
       (SELECT count(*) FROM upload_files)   AS files;
SQL
chown postgres:postgres /tmp/count.sql && chmod 600 /tmp/count.sql
su - postgres -c "psql -p 5433 -d ledger -f /tmp/count.sql"
rm -f /tmp/count.sql
echo "请把上面 4 个数字和旧机上的同一条 SQL 对比，必须一致。"
echo "=========================================="
