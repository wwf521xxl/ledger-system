# ledger-java

多用户账务系统：员工上传任意店铺，管理员审核，Java 解析 CSV/XLSX/ZIP，入库后统计。

## 当前已实现

- Spring Boot 3.3 + Java 21
- Spring Security 登录/角色
- 员工：上传任意店铺、查看自己的上传记录
- 上传后自动解析入库，不再需要管理员审核
- 同店同月新上传自动覆盖旧批次
- 管理员：批次列表、批次详情、文件下载、错误明细、重复行数、审核历史、同店同月旧批次对比
- 管理员工作台：员工账号新增/重置密码/停用启用、店铺管理、审计日志筛选导出、失败/缺数/最近审计异常面板
- 上传前预检 + 解析预览：行数、日期范围、收入/支出、前 5 行、月份不一致
- 员工上传页以“批量上传”为主：十几个店铺/文件一次选择，自动按店铺分包
- 不再提供单店上传入口
- 追加/合并：同一店铺同一月份默认追加，十天分批上传不会覆盖；只有“覆盖整月”才替换
- 全店 ZIP 自动分包：按文件夹/文件名识别店铺和月份，预览后确认，未知店铺人工映射
- 文件哈希重复提示
- 可选企业微信群机器人通知：app.wecom-webhook
- 老板页只读数据质量：覆盖、处理中、失败、最后上传/完成时间
- 审批异步：`PARSING` → `APPROVED`
- 同一店铺审批行锁 + 数据库唯一约束
- 索引：月份/日期/店铺×月份
- Java 解析：ZIP / CSV（GBK/UTF-8）/ XLSX
- 去重：订单 + 时间 + 类型 + 描述 + 金额
- 审计日志：上传/通过/驳回
- 测试：JUnit 5，6 个解析测试 + 1 个并发导入测试
- PostgreSQL 生产库（5433）
- 现有 356 万条已迁入
- 老板页：
  - 覆盖率、缺失店铺、异常店铺
  - 经营结构/费率：GMV、退款、技术服务费、其他扣费、经营净额、资金划转、净额率、客单价
  - 环比/同比
  - GMV/净额/退款率 Top/Bottom 5
  - 按店铺排名（全部 131 店，可切换指标）
  - 月度趋势
  - 年度汇总 + 店铺年度表
  - 月度店铺汇总 + 店铺详情弹窗
  - 流水月份/店铺/日期/类型/金额排序
  - 日期分布、筛选汇总、导出
  - AI 问数：多轮对话、异常/排名/日趋势/店铺详情/上传审计工具
  - AI 回答导出 Excel / PDF、复制给老板
- Python L2 直读 PostgreSQL，保留 trace/evals/规则回退
- 店铺初始化：从 `D:\店铺数据` 读取 131 个店铺

## 入口切换

老板入口已从 Python 8788 切到 Java 8080：

```
启动融合版.bat  ->  启动Java版.bat  ->  http://127.0.0.1:8080/boss
```

旧 Python 入口保留为：

```
启动Python旧版.bat
```

注意：Python 8788 不会同步 Java 新数据，只作为旧版备份。

## 角色

| 账号 | 角色 | 默认密码 | 能做什么 |
|---|---|---|---|
| employee | EMPLOYEE | employee123 | 上传任意店，看自己的上传 |
| admin | ADMIN | admin123 | 审核、统计、老板页 |
| boss | VIEWER | viewer123 | 只读老板页 |

生产环境必须改密码，见下方环境变量。

## 启动

双击项目根目录：

```
启动Java版.bat
```

这个脚本会：

1. 检查 PostgreSQL 5433；
2. 没起来就启动 `pgdata_ledger`；
3. 启动 Java（`--spring.profiles.active=prod`）；
4. 打开登录页。

或手动：

```powershell
cd "D:\电商订单的助手统计\ledger-java"
$env:DB_PASSWORD="CHANGE_ME_db_password"
java -jar target\ledger-java-0.1.0.jar --spring.profiles.active=prod
```

打开：

```
http://127.0.0.1:8080/login
```

员工：

```
http://127.0.0.1:8080/upload
```

管理员：

```
http://127.0.0.1:8080/admin
```

老板：

```
http://127.0.0.1:8080/boss
```

## 构建

已经带了本地 Maven：

```powershell
cd "D:\电商订单的助手统计\ledger-java"
..\tools\apache-maven-3.9.9\bin\mvn.cmd -o "-Dmaven.repo.local=D:\电商订单的助手统计\tools\m2" -DskipTests package
```

第一次没有本地依赖时去掉 `-o`。

## 数据库

生产 profile 使用 **Flyway + `ddl-auto=validate`**：

```
src/main/resources/db/migration
├── V0__core_schema.sql          # 空库核心表 + month_store_summary
├── V1__semantic_layer.sql       # 视图 + metric_defs
├── V2__stable_flow_hash.sql     # biz_ts + 稳定 hash 回填 + 唯一索引
├── V3__normalize_negative_zero.sql
└── V4__ops_metrics.sql          # API 指标/告警事件落库
```

- 已有库：首次启动自动 `baseline 0`，再执行 V1–V4；V0 在有 baseline 0 的库上会被忽略，用于空库 bootstrap；
- 3.58M 行的 V2 回填是一次性的，实测约 **15 分钟**（会临时删除并重建索引）；
- 之后启动只做 validate，约 10–40 秒；
- 新库：Flyway 假定 `flows/stores/...` 已存在；先在空库临时用 `ddl-auto=update` 建一次表，再改回 `validate` 并启用 Flyway（或补一个 V0 建表脚本）。

### 默认 H2

```
ledger-java/data/ledgerdb_java.mv.db
```

清空测试数据：

```powershell
cd "D:\电商订单的助手统计\ledger-java"
# 先停止 Java
Remove-Item data\ledgerdb_java.mv.db,data\ledgerdb_java.trace.db,data\ledgerdb_java.lock.db -Force
```

重启后会重新建表、建账号、导入 131 个店铺。

### PostgreSQL 生产

当前使用独立实例：

```
端口：5433
数据目录：D:\电商订单的助手统计\pgdata_ledger
数据库：ledger
用户：ledger
密码：CHANGE_ME_db_password
```

现有数据已迁入：

```
flows：3,562,840 条
stores：131 个
```

启动：

```powershell
$env:DB_PASSWORD="CHANGE_ME_db_password"
java -jar target\ledger-java-0.1.0.jar --spring.profiles.active=prod
```

`application-prod.properties`：

```
jdbc:postgresql://127.0.0.1:5433/ledger
```

## 改密码

启动前设置：

```powershell
$env:APP_ADMIN_PASSWORD="..."
$env:APP_EMPLOYEE_PASSWORD="..."
$env:APP_VIEWER_PASSWORD="..."
```

只会影响首次创建账号；已有账号在数据库里。

## 上传流程

1. 员工登录；
2. 选择店铺（任意店）；
3. 选择月份；
4. 上传 ZIP/CSV/XLSX；
5. 批次状态 `PENDING`；
6. 后台异步解析（CSV/ZIP 流式，XLSX 用 POI SAX）；
7. 同店同月默认追加，显式“覆盖整月”才替换；
8. 去重键：`order|timestamp|type|income|expense|meaningful-desc`；
9. 入库时写 `biz_ts`，`(store_id, flow_hash)` 唯一索引兜底；
10. 撤销批次会删流水、刷新汇总，源文件在事务提交后删除。

## 表

```
app_users
stores
upload_batches
upload_files
flows
audit_logs
```

## 已知限制（下一阶段）

- 统计页目前是“最新月 + 分页流水”，还没有完整年度汇总；
- 大文件会流式解析**两遍**（月份校验 + 入库），CPU 约翻倍，但峰值内存可控；
- 首次 V2 迁移要回填 358 万行 hash，实测约 15 分钟（一次性）；
- 还没有 HTTPS、登录限流、修改密码页面；
- H2 只适合本地开发，生产用 PostgreSQL；
- 独立 PostgreSQL 目前是直接 `postgres.exe` 启动，建议后续做成 Windows 服务。

### 现有 SQLite

已通过 PostgreSQL `COPY` 迁移完成，源文件仍是：

```
D:\电商订单的助手统计\账务统计.db
```

不要再跑 H2 的 `--app.migrate-sqlite`；H2 不适合 356 万条。

## API

```
GET /api/flows/months
GET /api/flows?month=2026-10&page=1&page_size=100
    &store_id=&date_from=&date_to=&type=&sort=date_desc
```

老板页 `/boss` 已接入该 API，可切月份、看汇总和分页流水。

### 语义层只读 API（2026-11 新增）

```
GET /api/semantic/metrics                  # metric_defs 指标字典
GET /api/semantic/dq?month=2026-10         # 覆盖率/月份一致性/净额为负/断流
GET /api/semantic/lineage?storeId=1&month=2026-10
GET /admin/ops                             # 健康/接口错误率/LLM 失败率/备份状态
GET /api/ops/summary
```

依赖 `db/semantic_layer.sql` 已执行（视图 + `metric_defs`）。
没有执行时 `/metrics` 返回 `ready=false`，不影响原有页面。

备份失败告警：`server/backup.ps1` 会写 `backup/backup_status.json` 和 `backup/ALERT.txt`；
配置 `LEDGER_ALERT_WEBHOOK` 后会向企业微信/任意 webhook 发送失败消息。

## AI 问数（保留 Python L2）

AI 不重写，继续用：

```
l2-agent/app/server.py :8787
```

Java 只做代理：

```
POST /api/agent/chat
```

L2 数据源改为 PostgreSQL 只读用户：

```
L2_DB_URL=postgresql://ledger_ai:CHANGE_ME_ai_password@127.0.0.1:5433/ledger
```

保留：

- DeepSeek Key（只在 `l2-agent/.env`）
- 规则回退
- trace（写入 `l2-agent/data/traces.jsonl`）
- evals

启动 Java 版时，`启动Java版.bat` 会自动启动 L2。

## 备份

双击项目根目录：

```
备份Java数据库.bat
```

输出：

```
backup\ledger_YYYYMMDD_HHmm.dump
```

已测试：3,562,840 条数据压缩备份约 76 MB。

### 索引和唯一约束

已建：

```
idx_flows_month
idx_flows_date
idx_flows_store_month
uk_flows_store_hash
uk_batch_store_month_approved
```

### 测试

```powershell
cd "D:\电商订单的助手统计\ledger-java"
..\tools\apache-maven-3.9.9\bin\mvn.cmd -o "-Dmaven.repo.local=D:\电商订单的助手统计\tools\m2" test
```

结果：

```
Tests run: 7, Failures: 0, Errors: 0
```

### Windows 服务

管理员运行：

```
安装PostgreSQL服务.bat
```

当前会话没有管理员权限，这一步需要你手动右键“以管理员身份运行”。

### 停旧 8788

管理员运行：

```
停止旧8788.bat
```

旧入口已改为 `启动Python旧版.bat.disabled`，旧 config 端口改到 8789，避免误启动。

恢复示例：

```powershell
$env:PGPASSWORD="CHANGE_ME_db_password"
D:\PostgreSQL\bin\pg_restore.exe -h 127.0.0.1 -p 5433 -U ledger -d ledger --clean --if-exists backup\ledger_xxx.dump
```

## 下一阶段建议

1. 把独立 PostgreSQL 做成 Windows 服务；
2. 增加年度/月度汇总；
3. 增加导出 CSV；
4. 上传改异步队列；
5. HTTPS、登录限流；
6. 逐步停 Python 版。

