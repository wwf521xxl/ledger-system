# P1 收口记录

> 2026-11-30。目标：按上一轮评估的 P1 项落地；不改语义视图、去重键、唯一索引。

## P1.5 消灭 L2 双副本（完成）

- 删除旧副本 `server-deploy/l2-agent`；
- 新增 [server-deploy/build-l2.ps1](../server-deploy/build-l2.ps1)，按需从根 `l2-agent` 生成；
- 新增 [server-deploy/README-L2.md](../server-deploy/README-L2.md)；
- CI 增加“不得存在 `server-deploy/l2-agent`”检查。

验证：

```powershell
powershell -ExecutionPolicy Bypass -File .\server-deploy\build-l2.ps1 `
  -Destination .\tools\tmp\l2_build_test
Test-Path server-deploy\l2-agent   # False
```

结果：

```text
built ...\l2_build_test from ...\l2-agent
env_exists=False
stale_copy_exists=False
```

## P1.6 CI + 一键验收（完成基础版）

- 新增 [ci/verify.ps1](../ci/verify.ps1)：
  - Java 17 tests；
  - periods 回归；
  - Plan 强制；
  - trace 轮转；
  - 可选 PG 契约。
- 更新 [.github/workflows/ci.yml](../.github/workflows/ci.yml)：
  - 新增 period/plan/trace 测试；
  - 检查不存在旧 L2 副本。

验证：

```powershell
$env:PGPASSWORD='...'
powershell -ExecutionPolicy Bypass -File .\ci\verify.ps1
```

实际：

```text
Tests run: 17, Failures: 0, Errors: 0
PASS periods max=2026-10-P3 but latest=2026-11-P2
ALL PASS
PASS rotation ...
latest_month_mismatch=0
mismatch=0
period_vs_month_mismatch=0
PG semantic contract: PASS
ALL VERIFY PASS
```

## P1.7 periods / month summary 收口（完成）

### periods

L2 已不再直接读取 `periods`（`Select-String 'FROM periods' l2-agent/app/*.py` 只剩 SQLite demo 的 `DELETE FROM periods`）：

- `latest_period` / `all_periods` 只读 `v_flow_fact`；
- `_period_days` 只用 `period_range()` 日历；
- attribution 的 coverage/anomaly 已改日历；
- `periods` 表保留为 legacy，不再作为 L2 权威来源。

### 最新月契约

在 [db/contract_pg.sql](../db/contract_pg.sql) 增加：

```text
latest_flow_period=2026-11-P2
latest_summary_month=2026-11
latest_month_mismatch=0
mismatch=0
period_vs_month_mismatch=0
```

`latest_month_mismatch` 专门检查最新月 `month_store_summary` 与 `v_store_month_metric` 是否一致，避免旧契约只检查历史月。

## P1.4 坏情况测试（部分完成）

新增 Java 解析测试：

- 表头在第 50 行仍然能找到（`HEADER_SCAN_LIMIT` 30 → 100）；
- CSV 引号内换行；
- 表头后合计行被跳过并记错误；
- 64KB 后出现 GBK：字符集采样从 64KB 提升到 1MB，测试通过。

Java 测试结果：

```text
Tests run: 17, Failures: 0, Errors: 0
BUILD SUCCESS
```

仍未完成：

- PG 多实例 approve/revoke 并发；
- 1GB 大文件峰值内存测试；
- 间接注入覆盖 `get_daily_trend` / `get_type_breakdown` / 店铺名 / 文件名（目前只覆盖 `explain_change` evidence）。

## P1.3 100 题人工标注（脚手架完成，人工未完成）

- 新增 [bench/label_sheet.py](../bench/label_sheet.py)；
- 生成 [bench/data/real_131.labels.csv](../bench/data/real_131.labels.csv)，100 行；
- 新增 [bench/validate_labels.py](../bench/validate_labels.py)；
- 新增 [docs/eval_labeling.md](eval_labeling.md)。

当前真实状态：

```text
approved=0/100
BLOCKED: human labeling is incomplete; do not call this a human-labeled benchmark
```

**没有把 AI/规则生成的 expected 冒充人工标注。** 需要业务人员填 `independent_expected`、`reviewed_by`、`review_status=approved` 后才能算完成。
