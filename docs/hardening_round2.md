# 第二轮加固记录（periods / V0 bootstrap / 监控持久化）

> 执行日期：2026-11-27
> 约束遵守：未改动语义视图定义、去重键、`uk_flows_store_hash`；V0 未改写 V1–V3。

---

## 1. periods 与最新月

### 选择

采用**从周期编码/视图推导**，不采用“导入时刷新 periods 表”。

理由：

- 不写库、不新增 Flyway 迁移，不会影响现有语义视图和去重链路；
- `periods` 是历史 SQLite 遗留元数据表，导入链路没有维护它；
- `latest_period()` 和 `_period_days()` 都从 `v_flow_fact` 推导，任何新月份自动可见；
- `_period_days()` 用 `period_range()` 的日历天数，不再依赖静态 `days`。

### 改动文件

| 文件 | 改动 |
|---|---|
| [l2-agent/app/periods.py](../l2-agent/app/periods.py#L44-L62) | `latest_period`/`all_periods` 优先读 `v_flow_fact`，旧 `periods` 仅兜底 |
| [l2-agent/app/tools.py](../l2-agent/app/tools.py#L23-L48) | `_period_days` 用 `period_range()` 日历天数；有 flow 数据即返回 |
| [l2-agent/app/attribution.py](../l2-agent/app/attribution.py#L58-L58) | coverage/anomaly 的 period_days 同步改用日历，不再读 periods |
| [l2-agent/app/server.py](../l2-agent/app/server.py#L13-L16) | 默认问题使用 `latest_period()` |
| [bench/test_period_derivation.py](../bench/test_period_derivation.py) | 新增 2026-11 回归测试 |

### 验证

```powershell
# 生产库真实状态（只读）
psql -h 127.0.0.1 -p 5433 -U ledger -d ledger -A -t -c "select max(biz_period) from flows; select max(code) from periods;"
# 2026-11-P2
# 2026-10-P3

# L2 实际调用
$env:L2_DB_URL='postgresql://ledger_ai:...@127.0.0.1:5433/ledger'
python -c "from app.periods import latest_period; ...; from app.tools import run_tool ..."
```

实际输出：

```text
l2_latest_period 2026-11-P2
flows_latest_period 2026-11-P2
periods_max 2026-10-P3
get_period_summary('2026-11-P1') -> OK, gmv=63228.18
get_period_summary('2026-11-P2') -> OK, gmv=2280.11
build_questions() -> 2026-11 中旬 ...
```

回归测试：

```powershell
python bench\test_period_derivation.py
```

```text
PASS periods max=2026-10-P3 but latest=2026-11-P2
PASS _period_days('2026-11-P2')=10 (calendar, not stale periods)
```

**结论：periods 与最新月已一致，2026-11 可查。**

---

## 2. 空库 bootstrap（V0）

### 改动文件

- 新增 [V0__core_schema.sql](../ledger-java/src/main/resources/db/migration/V0__core_schema.sql)
- 内容：`stores`、`app_users`、`upload_batches`、`upload_files`、`flows`、`audit_logs`、`month_store_summary`，以及 PK/唯一/外键/必要索引
- `flows.period_full` 生成列、`biz_ts` 与生产结构一致
- V1–V3 未修改；V3 之后新增 [V4__ops_metrics.sql](../ledger-java/src/main/resources/db/migration/V4__ops_metrics.sql)

### 空库验证

创建空库：

```powershell
psql -h 127.0.0.1 -p 5433 -U ledger_admin -d postgres `
  -c "DROP DATABASE IF EXISTS ledger_bootstrap_v4 WITH (FORCE);" `
  -c "CREATE DATABASE ledger_bootstrap_v4 OWNER ledger;"
```

启动：

```powershell
java -jar ledger-java\target\ledger-java-0.1.0.jar `
  --server.port=18083 --spring.profiles.active=prod `
  --spring.datasource.url='jdbc:postgresql://127.0.0.1:5433/ledger_bootstrap_v4?prepareThreshold=0' `
  --app.store-root='...\tools\tmp\empty_stores'
```

关键日志：

```text
Successfully validated 5 migrations
Current version of schema "public": << Empty Schema >>
Migrating schema "public" to version "0 - core schema"
Migrating schema to version "1 - semantic layer"
... "2 - stable flow hash" ... "3 - normalize negative zero" ... "4 - ops metrics"
Successfully applied 5 migrations, now at version v4
Initialized JPA EntityManagerFactory
Started LedgerApplication in 6.5 seconds
```

实际库：

```text
flyway_schema_history:
0 core schema t
1 semantic layer t
2 stable flow hash t
3 normalize negative zero t
4 ops metrics t

tables:
app_users, audit_logs, flows, metric_defs, month_store_summary,
ops_alert_events, ops_api_metrics, stores, upload_batches, upload_files,
v_flow_fact, v_store_month_metric, v_store_period_metric
```

**结论：空库不需要 JPA 建表或手工建表，V0→V4 + `ddl-auto=validate` 可从零启动。**

### 已有库兼容性

用一个“已有表 + 真实 Flyway baseline/历史、但无 V0 行”的测试库验证：

```text
Successfully validated 6 migrations
Current version of schema "public": 3
Schema "public" is up to date. No migration necessary.
Started LedgerApplication
```

说明 V0 在已有 baseline 0 的库上被忽略，不会回放、不会改写 V1–V3；生产库随后应用 V4，Flyway 历史为 baseline 0 + V1–V4。

---

## 3. 监控持久化 / 轮转 / 阈值告警

### 改动文件

| 文件 | 改动 |
|---|---|
| [V4__ops_metrics.sql](../ledger-java/src/main/resources/db/migration/V4__ops_metrics.sql) | `ops_api_metrics`、`ops_alert_events` 表 + 索引 |
| [ApiMetricsFilter.java](../ledger-java/src/main/java/com/ledger/config/ApiMetricsFilter.java) | 每请求写 `ops_api_metrics`；表缺失时静默降级 |
| [OpsService.java](../ledger-java/src/main/java/com/ledger/service/OpsService.java) | API 最近 24h 落库查询；读取所有 `traces*.jsonl`；纳入告警 |
| [OpsAlertService.java](../ledger-java/src/main/java/com/ledger/service/OpsAlertService.java) | API 错误率、LLM 失败率、备份失败阈值；webhook + `backup/ops_alerts.log` + `ops_alert_events` |
| [trace_log.py](../l2-agent/app/trace_log.py) | trace 5MB 轮转、保留 10 个文件 |
| [server.py](../l2-agent/app/server.py) | 写入前轮转 |
| [admin_ops.html](../ledger-java/src/main/resources/templates/admin_ops.html) | API 数据源/告警卡片；历史数据展示 |

### 持久化验证

在 `ledger_bootstrap_test` 上：

1. 登录后请求：
   - `GET /api/flows?month=bad` → 400
   - `GET /api/does-not-exist` → 404
   - `GET /api/boss?month=2026-10` → 200
2. 第一次 `/api/ops/summary`：

```json
{
  "api": {"total": 3, "errors": 2, "errorRate": 0.6667, "source": "db-24h"},
  "llm": {"total": 8, "failed": 2, "failureRate": 0.25},
  "backup": {"status": "failed"},
  "alerts": {
    "fired": [
      {"kind": "api_error_rate", "delivered": true},
      {"kind": "llm_failure_rate", "delivered": true},
      {"kind": "backup_failed", "delivered": true}
    ]
  }
}
```

3. 停止 Java，重启，登录后再次请求 summary：

```json
{"api": {"total": 3, "errors": 2, "source": "db-24h"}}
```

证据：[docs/ops_persist_snapshot.json](ops_persist_snapshot.json)、`backup/ops_alerts.log`、[docs/webhook_received.jsonl](webhook_received.jsonl)、`ops_alert_events` 表。

### trace 轮转

```powershell
python bench\test_trace_rotation.py
```

```text
PASS rotation archives active file and keeps newest 2
archives: ['traces-20261127-103125-1.jsonl', 'traces-20261127-103125.jsonl']
```

把 active + rotated 两份 trace 指向面板：

```json
{"total": 2, "failed": 1, "failureRate": 0.5, "traceFiles": 2}
```

### 阈值默认值

| 配置 | 默认 |
|---|---:|
| `app.ops.min-requests` | 3 |
| `app.ops.api-error-threshold` | 0.5 |
| `app.ops.llm-failure-threshold` | 0.2 |
| `app.ops.alert-cooldown-seconds` | 300 |
| `app.ops.alert-webhook` | `LEDGER_ALERT_WEBHOOK` 或空 |

**结论：三块面板中 API/LLM/备份状态都来自真实数据；API 指标重启后仍可查；三类阈值告警均真实触发并 delivered=true。**

---

## 4. 生产库状态

- Flyway：baseline 0 + V1/V2/V3/V4 全部 success；
- `ops_api_metrics`/`ops_alert_events` 已创建；
- `flows=3,585,068`、`biz_ts_null=0`、`dup_store_hash=0`；
- PG 语义契约：`mismatch=0`、`period_vs_month_mismatch=0`。

---

## 5. 未完成 / 限制

- 每日 03:00 计划任务仍未注册（当前会话无管理员权限）；脚本 [server/install-backup-task.ps1](../server/install-backup-task.ps1) 已提供；
- V0 的“已有库兼容”是在 schema-only 测试库验证，不是直接重启生产；生产已成功应用 V4；
- API 指标表没有 TTL/清理，需后续加保留策略；
- LLM 轮转只保留 10 个文件，未接集中日志；
- 告警冷却状态在内存，重启可能重复发一次；
- 安全基线（默认密码/HTTPS/CSRF/限流）仍未补。
