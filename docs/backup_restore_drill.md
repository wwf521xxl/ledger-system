# 备份 / 恢复演练记录

> 演练时间：2026-11-27 09:19–09:28（Asia/Shanghai）
> 生产库：`ledger` @ 127.0.0.1:5433
> 备份文件：`backup/ledger_20261127_091902.dump`（88,075,159 bytes）
> 恢复库：`ledger_restore_drill`（演练后已删除）

---

## 1. 备份

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\server\backup.ps1
```

结果：

```json
{
  "status": "ok",
  "timestamp": "2026-11-27T09:19:42.7840401+08:00",
  "dump": "D:\\电商订单的助手统计\\backup\\ledger_20261127_091902.dump",
  "size": 88075159,
  "message": "backup completed",
  "durationSec": 39.8
}
```

同时会生成 `backup/backup_status.json`，供 `/admin/ops` 监控面板读取。

---

## 2. 失败告警演练

用 `-SimulateFailure` 触发失败，并启动本地 webhook 监听 `127.0.0.1:18099`：

```powershell
$env:LEDGER_ALERT_WEBHOOK='http://127.0.0.1:18099/alert'
powershell -NoProfile -ExecutionPolicy Bypass -File .\server\backup.ps1 -SimulateFailure
```

结果：

| 检查项 | 结果 |
|---|---|
| 进程退出码 | `1` |
| `backup_status.json` | `status=failed`，message=`Simulated backup failure for drill` |
| `backup/ALERT.txt` | 追加一条失败告警 |
| webhook | 本地监听收到 POST，`msgtype=text` |
| 正常备份 | 再次执行无参数脚本，退出码 `0`，status 回到 `ok` |

> 说明：没有配置 `LEDGER_ALERT_WEBHOOK` 时，失败仍会写 `ALERT.txt` 和 failed 状态，不会静默失败。

---

## 3. 恢复

### 3.1 创建恢复库

`ledger` 角色没有 `CREATEDB` 权限，因此用超级用户 `ledger_admin` 建库：

```powershell
$env:PGPASSWORD='...'
psql -h 127.0.0.1 -p 5433 -U ledger_admin -d postgres `
  -c "DROP DATABASE IF EXISTS ledger_restore_drill WITH (FORCE);" `
  -c "CREATE DATABASE ledger_restore_drill OWNER ledger;"
```

### 3.2 执行恢复

```powershell
pg_restore -h 127.0.0.1 -p 5433 -U ledger -d ledger_restore_drill `
  --no-owner --clean --if-exists `
  "D:\电商订单的助手统计\backup\ledger_20261127_091902.dump"
```

> **踩坑记录**：第一次直接 `pg_restore` 报错 `must be able to SET ROLE "ledger_admin"`。
> 原因是 dump 中部分对象 owner 是 `ledger_admin`，而 `ledger` 不是超级用户。
> 解决：恢复时加 `--no-owner`，恢复后的对象归执行恢复的 `ledger` 所有。

### 3.3 校验 SQL

```sql
select 'stores|' || count(*) from stores
union all select 'flows|' || count(*) from flows
union all select 'summary|' || count(*) from month_store_summary
union all select 'batches|' || count(*) from upload_batches
union all select 'users|' || count(*) from app_users
union all select 'income|' || round(sum(income)::numeric, 2) from flows
union all select 'expense|' || round(sum(expense)::numeric, 2) from flows
union all select 'net|' || round(sum(net)::numeric, 2) from flows
union all select 'distinct_hash|' || count(distinct flow_hash) from flows
union all select 'flyway_rank|' || max(installed_rank)
  from flyway_schema_history where success
order by 1;
```

---

## 4. 校验结果

| 指标 | 生产库 | 恢复库 | 一致 |
|---|---:|---:|---|
| stores | 131 | 131 | ✅ |
| flows | 3,585,068 | 3,585,068 | ✅ |
| month_store_summary | 1,190 | 1,190 | ✅ |
| upload_batches | 34 | 34 | ✅ |
| app_users | 19 | 19 | ✅ |
| income 合计 | 11,764,633.39 | 11,764,633.39 | ✅ |
| expense 合计 | -11,924,043.10 | -11,924,043.10 | ✅ |
| net 合计 | -159,409.71 | -159,409.71 | ✅ |
| distinct flow_hash | 3,584,778 | 3,584,778 | ✅ |
| Flyway 最高 installed_rank | 4 | 4 | ✅ |

`Compare-Object` 输出为空，说明逐项完全一致。

---

## 5. 结论

- 备份脚本可独立运行，成功/失败状态都会落到 `backup_status.json`；
- 失败会写 `ALERT.txt`，配置 webhook 时会真实发送；
- 恢复流程可复现，**表数量、行数、金额合计、hash 去重数、Flyway 版本全部一致**；
- 恢复时必须加 `--no-owner`（或使用超级用户 + `--role`），否则会因对象 owner 报错；
- 演练库已删除，生产库未被修改。
