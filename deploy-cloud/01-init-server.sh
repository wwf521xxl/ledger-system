#!/usr/bin/env bash
# 01-init-server.sh —— 云服务器初始化（Ubuntu 22.04 / 24.04）
# 用法：bash 01-init-server.sh '<数据库密码>'
# 作用：时区、基础包、Java 21、PostgreSQL（端口 5433）、建库建角色、目录、swap、防火墙
set -euo pipefail

# 和旧机保持同一大版本！旧机是 17 就改成 17（先看 C:\Program Files\PostgreSQL 下的目录名）
PG_VER="${PG_VER:-18}"

DB_PASS="${1:-}"
if [ -z "$DB_PASS" ]; then
  echo "用法: bash $0 '<给数据库用户 ledger 设置的密码>'"
  echo "密码里不要包含单引号 ' 和双引号 \""
  exit 1
fi
case "$DB_PASS" in
  *"'"*|*'"'*|*'$'*|*'`'*|*'\'*)
    echo "密码里不要用 ' \" \$ \` \\ 这些字符，会破坏 SQL 引号"
    exit 1 ;;
esac

if [ "$(id -u)" -ne 0 ]; then
  echo "请用 root 执行：sudo -i 后重跑"
  exit 1
fi

echo "==> 1/8 时区 + 基础软件"
timedatectl set-timezone Asia/Shanghai || true
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y curl wget unzip rsync ufw ca-certificates gnupg lsb-release logrotate

echo "==> 2/8 Java 21"
apt-get install -y openjdk-21-jre-headless
java -version

echo "==> 3/8 PostgreSQL ${PG_VER}（必须与旧机同大版本）"
install -d /usr/share/postgresql-common/pgdg
curl -fsSL -o /usr/share/postgresql-common/pgdg/apt.postgresql.org.asc \
  https://www.postgresql.org/media/keys/ACCC4CF8.asc
echo "deb [signed-by=/usr/share/postgresql-common/pgdg/apt.postgresql.org.asc] https://apt.postgresql.org/pub/repos/apt $(lsb_release -cs)-pgdg main" \
  > /etc/apt/sources.list.d/pgdg.list
apt-get update -y
apt-get install -y "postgresql-${PG_VER}"

echo "==> 4/8 端口改为 5433（应用配置里写死的是 5433）"
sed -i -E 's/^#?port[[:space:]]*=.*/port = 5433/' "/etc/postgresql/${PG_VER}/main/postgresql.conf"
systemctl enable postgresql
systemctl restart postgresql

echo "==> 5/8 建角色 + 建库"
cat > /tmp/init-db.sql <<SQL
DO \$\$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger') THEN
    CREATE ROLE ledger LOGIN PASSWORD '${DB_PASS}';
  END IF;
END
\$\$;
SELECT 'CREATE DATABASE ledger OWNER ledger'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ledger')\gexec
SQL
chown postgres:postgres /tmp/init-db.sql
chmod 600 /tmp/init-db.sql
su - postgres -c "psql -p 5433 -v ON_ERROR_STOP=1 -f /tmp/init-db.sql"
rm -f /tmp/init-db.sql

echo "==> 6/8 目录 + 运行用户"
id -u ledgerapp >/dev/null 2>&1 || useradd -r -m -s /usr/sbin/nologin ledgerapp
mkdir -p /opt/ledger/app /opt/ledger/data/uploads /opt/ledger/data/stores /opt/ledger/backup /opt/ledger/logs
chown -R ledgerapp:ledgerapp /opt/ledger
chmod 750 /opt/ledger

echo "==> 7/8 swap 兜底（没有 swap 时加 2G）"
if ! swapon --show | grep -q .; then
  fallocate -l 2G /swapfile || dd if=/dev/zero of=/swapfile bs=1M count=2048
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
  echo "已添加 2G swap"
fi

echo "==> 8/8 防火墙（只开 22 / 80 / 443）"
ufw allow 22/tcp
ufw allow 80,443/tcp
ufw --force enable
ufw status verbose

echo
echo "================ 自检 ================"
ss -lntp | grep 5433 || echo "!! 没有监听 5433，请检查"
su - postgres -c "psql -p 5433 -l" || true
java -version 2>&1 | head -n 1 || true
echo "======================================"
echo "初始化完成。下一步：把 ledger.dump 传到 /tmp，然后跑 02-restore-db.sh"
