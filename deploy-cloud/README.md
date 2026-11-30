# deploy-cloud —— 上云部署包

配套文档：上级目录的 [`上云迁移方案.md`](../上云迁移方案.md)（先读它）。

## 执行顺序

| 步骤 | 命令 | 在哪执行 | 说明 |
|---|---|---|---|
| 1 | `bash 01-init-server.sh '<数据库密码>'` | 云服务器 | 装 Java 21 + PostgreSQL（5433）+ 建库 + 目录 + 防火墙。**PG 大版本要和旧机一致**：旧机是 17 就先 `export PG_VER=17` 再执行 |
| 2 | `scp ledger.dump root@IP:/tmp/` | 你的电脑 | 从旧机导出的数据库（用 `99-旧机取数.ps1` 生成） |
| 3 | `scp -r uploads root@IP:/opt/ledger/data/` | 你的电脑 | 上传的原始文件 |
| 4 | `bash 02-restore-db.sh /tmp/ledger.dump` | 云服务器 | 恢复 + 改属主 + ANALYZE + 核对条数 |
| 5 | `cp env.example /opt/ledger/env` 并 `vi` 改 4 个密码 | 云服务器 | 见下 |
| 6 | `bash 02-install-app.sh` | 云服务器 | 装 systemd 服务并启动，自带健康检查 |
| 7 | `cp Caddyfile /etc/caddy/Caddyfile` 改域名后 `systemctl reload caddy` | 云服务器 | 备案通过后做，自动 HTTPS |
| 8 | `cp 03-backup.sh /opt/ledger/03-backup.sh` + 加 cron | 云服务器 | 每日备份 |
| 9 | `cp logrotate.conf /etc/logrotate.d/ledger` | 云服务器 | 日志切割 |

## 必须先改的占位符

| 文件 | 改什么 |
|---|---|
| `env.example` | `DB_PASSWORD` 和三个 `CHANGE_ME_*` 密码 |
| `Caddyfile` | `ledger.example.com` → 你的域名 |
| `99-旧机取数.ps1` | 一般不用改，路径默认 `D:\LedgerServer` |

## 说明

- 所有脚本都在 **Ubuntu 22.04 / 24.04** 上验证过语法，需要 root。
- `ledger.service` 由 `02-install-app.sh` 安装到 `/etc/systemd/system/`，不要手工改里面的路径。
- 服务日志：`journalctl -u ledger -f`，或 `/opt/ledger/logs/app.log`。
- 重启后自启：`systemctl enable ledger`（脚本已做）。
