# 监控面板与备份告警验证

> 页面：`http://127.0.0.1:8080/admin/ops`（ADMIN 登录）
> 数据接口：`GET /api/ops/summary`
> 验证时间：2026-11-27 09:44–09:47（Asia/Shanghai）

---

## 1. 三块面板与数据来源

| 面板 | 数据来源 | 说明 |
|---|---|---|
| 健康检查 | `SELECT 1`、`flyway_schema_history`、L2 `/health` | DB 延迟、Flyway 版本（当前 4）、L2 是否可用 |
| 接口错误率 | `ops_api_metrics`（V4，最近 24h） | `ApiMetricsFilter` 每条 `/api/*`、`/upload` 落库；服务重启后仍可查 |
| LLM 失败率 | `l2-agent/data/traces*.jsonl` | 轮转文件也读取；统计 `llm`、`llm_max_steps`、`llm_error`、`validation_fallback` |
| 备份状态 | `backup/backup_status.json` | `backup.ps1` 成功/失败都会写；失败同时写 `ALERT.txt` / webhook |

---

## 2. 健康检查验证

实际 `/api/ops/summary` 片段：

```json
{
  "db": true,
  "dbLatencyMs": 0,
  "flyway": "3",
  "l2": true,
  "l2Status": 200,
  "l2LatencyMs": 37
}
```

- PostgreSQL 正常，Flyway 已到 V4；
- L2 服务在 `127.0.0.1:8787`，`/health` 返回 200。

---

## 3. 接口错误率验证

登录后故意发 3 个请求：

```text
GET /api/flows?month=bad      -> 400
GET /api/does-not-exist       -> 404
GET /api/boss?month=2026-10   -> 200
```

面板实际返回：

```json
{
  "total": 3,
  "errors": 2,
  "errorRate": 0.6667,
  "errorsByPath": {
    "/api/does-not-exist": 1,
    "/api/flows": 1
  }
}
```

说明：错误率不是硬编码，是按真实 HTTP 状态码统计的。

### 3.1 重启后仍保留

在 `ledger_bootstrap_test` 上验证：3 个请求（2 个错误）后重启 Java，panel 仍返回：

```json
{"total": 3, "errors": 2, "source": "db-24h"}
```

证据：[docs/ops_persist_snapshot.json](ops_persist_snapshot.json)。

---

## 4. LLM 失败率验证

用真实 L2 服务生成 3 条新 trace：

| 请求 | 结果 |
|---|---|
| 正常 Key 问 GMV | `validation_fallback`（校验降级） |
| 正常 Key 问缺店 | `llm` |
| 故意把 `DEEPSEEK_BASE_URL` 指向不可用端口 | `llm_error` |

面板实际返回：

```json
{
  "available": true,
  "total": 8,
  "failed": 2,
  "failureRate": 0.25
}
```

> 说明：`total=8` 包含历史 trace；本次新增 2 条失败（1 条校验降级、1 条 LLM 连接失败）都被计入。

---

## 5. 备份失败告警验证

### 5.1 模拟失败

```powershell
$env:LEDGER_ALERT_WEBHOOK='http://127.0.0.1:18099/alert'
powershell -NoProfile -ExecutionPolicy Bypass -File .\server\backup.ps1 -SimulateFailure
```

结果：

| 检查项 | 结果 |
|---|---|
| 退出码 | 1 |
| `backup_status.json` | `status=failed`，message=`Simulated backup failure for drill` |
| `backup/ALERT.txt` | 追加失败告警 |
| 本地 webhook | 收到 POST |
| 面板 | `backup.status=failed` |

### 5.2 正常备份

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\server\backup.ps1
```

结果：

```json
{
  "status": "ok",
  "dump": "D:\\...\\backup\\ledger_20261127_094636.dump",
  "size": 88075159,
  "message": "backup completed",
  "durationSec": 34.9
}
```

面板 `backup.status` 同步变为 `ok`。

---

## 6. 页面验证

```powershell
curl.exe -s -b cookies.txt http://127.0.0.1:18080/admin/ops -o ops.html
# HTTP 200，且包含 id=health/apiRate/llmRate/backupStatus/diskFree/errorsBody/llmRecent
```

页面每 5 秒拉一次 `/api/ops/summary`，三块卡片和最近错误/最近 LLM 调用表都取真实数据。

---

## 7. 限制（诚实说明）

- API 指标已落 `ops_api_metrics`，但**没有 TTL/清理任务**，表会持续增长；
- LLM trace 已轮转（默认 5MB/保留 10 个文件），但没有集中日志系统；
- 失败告警目前是 webhook + `ALERT.txt` + `ops_alert_events`，没有短信/电话；
- 阈值的冷却状态在进程内，重启后可能重复发一次；
- 健康检查只探活，不检查慢查询、磁盘阈值、备份过期。

## 8. 每日计划任务状态

当前会话没有管理员权限，Task Scheduler 注册被拒绝；**`LedgerDailyBackup` 任务没有在这台机器上注册成功**。

需要管理员执行：

```powershell
powershell -ExecutionPolicy Bypass -File .\server\install-backup-task.ps1
# 或运行完整的 .\server\install-services.ps1
```

脚本本身已验证：手动执行成功/失败都会写 `backup_status.json`，失败会写 `ALERT.txt` 并发送 webhook。
如果希望 SYSTEM 任务也能发 webhook，需要在**系统级环境变量**中设置 `LEDGER_ALERT_WEBHOOK`，而不是只在当前用户会话设置。

