# 多店账务统计平台 · Multi-store Ledger

> 一个面向多店铺电商公司的账务数据平台：**批量导入 → 批次可追溯 → 看板下钻 → AI 问数**。
> 服务 131 家店铺、16 个员工工号（设计容量 20 名员工），约 **356 万条**账务流水。

![老板看板-流水下钻](docs/images/drilldown-ui.png)

---

## 一、为什么做这个

公司有 131 家店铺。每个月，员工从各店铺后台导出账务明细（CSV/XLSX/ZIP），再由管理员人工按店铺、按月份汇总。这件事有三个绕不开的痛点：

| 痛点 | 具体表现 |
|---|---|
| **数据分散** | 一个月的流水散在几十个 ZIP 里，文件名不统一，有的 ZIP 里还有多个子文件 |
| **错了难回退** | 店铺认错、月份选错、同一批数据传两次——发现时已经汇总进报表了 |
| **只能看结果** | 老板看到的是汇总数字，追不到"这个数由哪些订单、哪些扣款构成" |

所以这个项目真正要解决的不是"把 Excel 传到服务器"，而是：

1. 导进来的数据**能证明是对的**（月份一致、去重、可核对）；
2. 导错了**能撤回**（删流水、删源文件、留审计）；
3. 每个数字**能下钻到明细**，AI 回答的每句话**能追到工具结果**。

---

## 二、系统现在长什么样

```
员工浏览器                     管理员浏览器                  老板浏览器 / Electron
    │                              │                              │
    └──────────────┬───────────────┴──────────────┬───────────────┘
                   ▼                              ▼
        ┌──────────────────────┐          ┌──────────────────────┐
        │  Spring Boot 3.3      │          │  Thymeleaf 模板       │
        │  Spring Security RBAC │◄────────►│  看板 / 上传 / 管理台  │
        ├──────────────────────┤          └──────────────────────┘
        │ 导入链路              │
        │ ├ ZIP/CSV/XLSX 解析   │          ┌──────────────────────┐
        │ ├ 文件 SHA256 去重    │          │  L2 AI Agent (Python) │
        │ ├ 流水稳定哈希去重    │◄────────►│  13 个只读工具         │
        │ ├ 批次状态机 + 行锁   │  只读账号 │  Query Plan + 数字校验 │
        │ └ 撤销/覆盖 同事务    │          └──────────────────────┘
        ├──────────────────────┤
        │ Flyway V0–V5 迁移     │          ┌──────────────────────┐
        └──────────┬───────────┘          │  bench/ 评测基准      │
                   ▼                      │  131 店 × 100 题      │
        ┌──────────────────────┐          │  红队 51 例           │
        │ PostgreSQL 18 (:5433) │          └──────────────────────┘
        │ 明细 + 月度汇总 + 语义层│
        └──────────────────────┘
```

**技术栈**

| 层 | 选型 | 为什么 |
|---|---|---|
| 后端 | Java 21 / Spring Boot 3.3 / Security / JPA | 导入链路要事务、批次状态、并发控制，生态成熟 |
| 数据库 | PostgreSQL 18 + Flyway | 明细 + 月度预聚合 + 语义层视图，迁移可版本化 |
| 文件解析 | Apache POI (SAX) / commons-csv | XLSX 走 SAX 流式，CSV 逐行，不整本进内存 |
| AI 层 | Python + 只读 SQL 工具 | prompt / 工具 / 评测改一行就生效，与写链路用账号隔离 |
| 前端 | Thymeleaf + 少量原生 JS | 内网工具，不需要构建链 |
| 工程化 | Maven / JUnit 5 / GitHub Actions | 测试与评测都能被 CI 回归 |

---

## 三、规模与口径（每个数字都能自己查）

| 指标 | 数值 | 怎么验证 |
|---|---|---|
| 店铺数 | **131** | `SELECT count(*) FROM stores;` |
| 流水条数 | **3,562,840**（2026-11-30 本机实测） | `SELECT count(*) FROM flows;` |
| 覆盖月份 | **10**（2026-01 ~ 2026-10） | `SELECT count(DISTINCT biz_month) FROM flows;` |
| 员工工号 | **16**（工号 1–16） | `DataInitializer.EMPLOYEE_IDS` |
| 测试 | **17 个**（解析 6 / 并发 1 / 越权 2 / 授权 5 + 其他） | `cd ledger-java && mvn test` |
| 评测基准 | 131 店 × 100 题 + 51 条红队 | `python bench/run_bench.py --help` |

> **口径提醒**：仓库里其他文档出现过 3,585,068（2026-11-26 快照）和“6.2GB”这类数字，
> 对外统一说 **“131 店 / 约 356 万条流水”**；数据库体积说“约 7GB 数据目录”。

---

## 四、关键设计

### 1. 一个 ZIP 对应一个店铺，月份以数据行为准

员工导出的结构经常是 `店铺名/明细1.csv`，但文件名里不一定有店铺；而文件名里的 `2026-11` 可能是下载时间，不是账务月份。

- 外层 ZIP 名参与店铺匹配，内层 CSV/XLSX/XLS 逐文件解析；
- 月份从**数据行的发生时间**推导，不看文件名；
- 入库前做**月份一致性校验**：文件里的月份 ≠ 批次月份就整批拒绝，避免"入错月"这种最难发现的错误。

### 2. 三层去重 + 唯一约束兜底

| 层级 | 机制 |
|---|---|
| 文件级 | 保存 SHA-256，重复文件在上传时就提示 |
| 流水级 | `order|timestamp|type|income|expense|meaningful-desc` 生成稳定哈希（描述只在无序号的费用行参与，避免描述可变成"假重复"） |
| 数据库级 | `UNIQUE (store_id, flow_hash)` 兜底，并发也插不进第二条 |

业务上是"默认追加"：同店同月已有数据会提示，员工确认后才入库——而不是简单拒绝。

### 3. 批次是有状态的，撤销是同一事务里的清理

```
PENDING → PARSING → APPROVED
                  ↘ REJECTED / CONFLICT
APPROVED → REVOKED / REPLACED
```

撤销不是改个状态：删该批次流水 → 删源文件 → 刷新月度汇总 → 清看板缓存 → 写审计日志。
员工只能撤回**自己当天**的已通过批次，管理员可撤销任意批次。源文件删除放在 `afterCommit`，避免"事务回滚了文件却没了"。

“我的上传”支持 **全部 / 已入库 / 已撤销 / 失败** 四种状态筛选：撤销后的批次仍保留审计记录，但默认可以和当前有效数据分开查看。

### 4. 覆盖整月只允许覆盖自己的批次（安全修复）

`overwriteConfirmed` 来自请求参数。历史实现删旧批次时不校验上传人，等于任何员工都能构造请求删掉别人已入库的整月数据。

现在的约束：**覆盖只作用于同一上传人的旧批次**，他人批次不动、退回追加语义，并在批次错误详情里写明原因。
覆盖是破坏性操作，不能只靠前端按钮隐藏。

### 5. 看板不扫明细

- 老板看板读 `month_store_summary` 预聚合表，不 `SUM` 356 万行明细；
- 先按 `store_id` 聚合，再在 Java 里补店铺名，避免 131 店 LEFT JOIN 整月流水；
- 30s / 60s 内存缓存 + 导入/撤销后主动失效；
- 索引覆盖 `(biz_month)`、`(biz_date)`、`(store_id, biz_month)`、`(store_id, flow_hash)`、`(batch_id)`。

---

## 五、快速开始

```bash
# 1. Java 主系统（默认 H2 文件库，零外部依赖，适合本地跑通）
cd ledger-java
mvn spring-boot:run
# → http://127.0.0.1:8080/login   默认本地演示账号（首次启动请修改）

# 2. 生产模式（PostgreSQL 18，Flyway 自动建表）
DB_PASSWORD=你的密码 mvn spring-boot:run -Dspring-boot.run.profiles=prod

# 3. AI 问数服务（可选）
cd l2-agent
cp .env.example .env      # 填入自己的 DeepSeek Key
python app/server.py --no-browser
# → http://127.0.0.1:8787

# 4. 测试
cd ledger-java && mvn test
```

需要 Java 21 / Maven 3.9+ / PostgreSQL 18（可选）/ Python 3.12（可选）。

---

## 六、测试

```bash
cd ledger-java && mvn test
# Tests run: 17, Failures: 0, Errors: 0
```

| 测试类 | 覆盖 |
|---|---|
| `LedgerParserTest` | UTF-8/GBK、XLSX、ZIP、缺表头、空金额、稳定哈希 |
| `ImportConcurrencyTest` | 同一批次并发通过，不重复入库 |
| `OverwriteOwnershipTest` | 覆盖不越权：A 不能删 B 的整月流水；本人覆盖生效 |
| `SecurityRulesTest` | 未登录重定向、员工进不了 `/admin`、老板不能调用上传接口 |

CI 见 [.github/workflows/ci.yml](.github/workflows/ci.yml)：Python 评测（smoke 基准 + 语义契约 + Plan/DSL 测试 + 红队）+ Java 单元测试。

---

## 七、AI 问数：让模型的每个数字都能被追到

模型**不写 SQL**，只能调用受控的只读工具。链路是：`问题 → Query Plan（拆 intent/period/store/metric）→ 选工具 → 工具查语义层 → 数字校验 → 回答 + trace`。

评测分三层，**三层的数字不能混着说**：

| 数据集 | 规则链路 | LLM | 能证明什么 |
|---|---|---|---|
| 12 店 demo × 30 题 | 56/60 | 60/60（2 次） | 早期基线，样本小 |
| 合成 131 店 × 100 题 | 100/100 | 20 题抽样 19/20 | 工具与口径自洽，**不代表模型能力** |
| 真实脱敏 131 店 × 100 题 | 100/100 | 原生 83/100、80/100；安全交付 200/200 | 真实场景下的模型能力（含校验降级） |

细节：[bench/README.md](bench/README.md) ｜ [docs/real_eval.md](docs/real_eval.md) ｜ [最终报告](l2-agent/evals/final_report.md)

---

## 八、已知边界

这个项目不是"什么都能做"，说明边界比吹嘘更可信：

- **单公司内部系统**，不是多租户 SaaS；规模是 16 个工号、每月 3 次批量导入，不是高并发场景；
- **金额仍是 `double precision`**：从 SQLite/Python 迁移时留下的技术债，正确做法是 `NUMERIC(18,2)` + `BigDecimal`（改造 SQL 已写在审查报告里，尚未落库）；
- **AI 的数字校验还不够严**：当前白名单是"trace 里出现过的数字"，拦得住凭空编造，拦不住"符号翻转 / 把订单数说成 GMV"；
- **`/api/**` 关闭了 CSRF**、默认口令只用于本地、无登录限流、无改密页面——内网单机的取舍，不是不知道；
- 对账仍有部分人工核对；未做分布式、未做 Prometheus/OpenTelemetry。

---

## 九、文档索引

| 文档 | 内容 |
|---|---|
| [docs/01-总体设计方案.md](docs/01-总体设计方案.md) | 目标范围、数据源对比、总体架构 |
| [docs/02-数据模型与指标口径.md](docs/02-数据模型与指标口径.md) | 数仓分层、表结构、指标字典、利润模型 |
| [docs/03-采集服务与前端设计.md](docs/03-采集服务与前端设计.md) | 同步引擎、导入管线、API 清单、安全 |
| [docs/04-实施计划与风险.md](docs/04-实施计划与风险.md) | 里程碑、成本、风险登记 |
| [docs/real_eval.md](docs/real_eval.md) | 真实脱敏数据评测 |
| [docs/hardening_round2.md](docs/hardening_round2.md) | periods 推导、空库启动、V4 落库 |
| [docs/p1_fixes.md](docs/p1_fixes.md) | 单 L2 源、CI、最新月契约、坏情况测试、标注脚手架 |
| [docs/backup_restore_drill.md](docs/backup_restore_drill.md) | 备份恢复演练 |
| [docs/monitoring.md](docs/monitoring.md) | 健康检查、错误率、LLM 失败率 |
| [bench/README.md](bench/README.md) | 评测基准与红队 |
| [ledger-java/README.md](ledger-java/README.md) | 后端实现细节与运维 |
