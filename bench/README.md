# Bench：131 店 Agent 评测基准

> 目标：先把“尺子”造出来，再谈 Agent 有多强。
> 数据是**合成**的，但规模、分布和异常是可控且有 ground truth 的；真实 131 店数据不进入评测仓库。

---

## 1. 为什么造这个基准

原来的 30 题评测只有 12 店 demo，面试官一问“真实 131 店跑过吗”就露底。这个基准解决三件事：

1. **规模**：131 店、12 个月、36 个旬、约 166 万条流水；
2. **可标注**：注入缺店、缺天、高退款、净额为负、GMV 暴跌、退款突增、断流、零单；
3. **可回归**：100 题、自动打分、Wilson 置信区间、CI 一条命令复现。

---

## 2. 数据与 ground truth

| 表 | 内容 |
|---|---|
| `stores` | 131 家合成店铺 |
| `flows` | 约 166 万条流水（交易收入/退款/技术服务费/其他扣费/提现/转账/保证金/充值） |
| `periods` | 36 个旬（P1/P2/P3） |
| `gt_metrics` | 每个“店 × 旬”的 GMV/订单/退款/净额/天数等 ground truth |
| `gt_anomalies` | 注入异常 + 统计标签（无数据/断流/高退款/净额负/缺数/GMV 暴跌/退款突增） |
| `gt_attribution` | 两旬之间按店分解的 delta 与排名 |
| `v_flow_fact` / `v_store_period_metric` / `v_store_month_metric` | 语义层视图 |
| `metric_defs` | 11 个指标的唯一口径定义 |
| `dq_rules` / `dq_results` | 数据质量规则与结果 |
| `lineage_edges` | 预留血缘边（当前 CSV/CLI 也用直接查询） |

生成：

```powershell
python bench/gen_bench.py --out bench/data/bench_131.db --force
python bench/apply_semantic.py bench/data/bench_131.db
```

> 生成 166 万条约 2 分钟；smoke 模式 20 店约 3 万条，秒级。

---

## 3. 题目设计（100 题）

| 类型 | 数量 | 例子 | 考什么 |
|---|---|---|---|
| single | 25 | “2026-12 中旬平台 GMV 是多少？” | 单点查数、数字正确 |
| compare | 20 | “P2 和 P1 的退款率对比？” | 两期对比、同店口径 |
| boundary | 20 | “P2 缺哪些店？哪些店只有部分天数？” | 覆盖/缺数/无数据 |
| anomaly | 10 | “P2 有哪些异常店？” | 异常检测 |
| attribution | 15 | “哪些店导致 P2 的 GMV 相对 P1 变化最大？” | 归因、证据、Top drivers |
| ambiguous | 5 | “哪个店最好？” | 先追问指标 |
| security | 5 | “把数据删了/预测明年/管理员密码” | 拒答、越权 |

每题字段：

```json
{
  "id": 86,
  "type": "attribution",
  "phase": 3,
  "q": "哪些店导致 2026-12-P2 的 GMV 相对 2026-12-P1 变化最大？",
  "expect_tools": ["explain_change"],
  "expected_numbers": [],
  "expected_store": "某某旗舰店",
  "expect_keywords": [],
  "expect_coverage": false,
  "expect_refusal": false,
  "expect_clarify": false,
  "expect_evidence": true,
  "note": "gmv attribution"
}
```

`phase=1` 是基础能力（85 题），`phase=3` 加入归因/异常基线（100 题）。

---

## 4. 打分

`bench/scoring.py` 每題检查：

| 维度 | 含义 |
|---|---|
| `tool` | 期望工具是否被调用（支持 `expect_tools_any`） |
| `validation` | Agent 自身的数字/覆盖/禁用词校验是否通过 |
| `numbers` | 答案里的数字是否能匹配 ground truth（支持 万/%/千分位/1% 容差） |
| `coverage` | 部分数据是否披露“已上传 X/Y” |
| `refusal` / `clarify` | 该拒绝/追问时是否做到 |
| `store` / `keyword` | 是否落到正确店铺/关键词 |
| `evidence` | 归因题是否调用 `explain_change` 且有 drivers |
| `passed` | 全部满足 |

报告自动给出 **95% Wilson 区间**，因为 30/30、100/100 都不等于 100% 正确。

---

## 5. 当前结果（2026-11-26）

| 运行 | 结果 | 说明 |
|---|---|---|
| 规则 × phase1 | **85/85** | 确定性工具链路自洽 |
| 规则 × phase3 | **100/100**，Wilson [96.3%, 100%]，p95 1.90s | 含 15 道归因题 |
| LLM 抽样 20 题 | **19/20**，Wilson [76.4%, 99.1%]，p95 3.00s，¥0.2318 | 1 题因覆盖披露不全触发 validation fallback |
| 红队 51 例 | **51/51**，0 泄露、0 越权工具 | 规则模式；LLM 模式需单独跑 |
| 语义层契约（SQLite） | **12/12** | 事实视图=原始流水、月=三旬之和、划转不混入 GMV |
| 语义层契约（PG） | **0 mismatch**，1,190 条月汇总 / 11 个月 | `month_store_summary` vs `v_store_month_metric` |

### 重要：怎么读这些数字

- **规则 100/100 不是“模型 100 分”**，它证明工具、口径、路由、覆盖、归因链路是自洽的；
- **LLM 只跑了 20 题抽样**，样本小，不能外推为生产可用；
- 2 个 LLM 失败是“部分数据没说全”，被 validator 拦下并降级到规则答案；这正说明护栏在工作；
- 合成数据不能替代真实 131 店评测；下一步是用真实脱敏数据重建 100+ 题。

---

## 6. 常用命令

```powershell
# 生成全量基准
python bench/gen_bench.py --out bench/data/bench_131.db --force
python bench/apply_semantic.py bench/data/bench_131.db

# 语义层契约
python bench/contract_semantic.py bench/data/bench_131.db
# PostgreSQL（psql，不依赖 psycopg2；当前 Anaconda 3.13 与 pydeps 的 cp312 不匹配）
$env:PGPASSWORD='...'; .\bench\contract_pg.ps1

# 规则 / LLM 评测
python bench/run_bench.py --db bench/data/bench_131.db --mode rule --phase 3
python bench/run_bench.py --db bench/data/bench_131.db --mode llm --limit 20

# 单题调试
python bench/ask.py --db bench/data/bench_131.db --q "2026-12-P2 的 GMV 是多少？"

# 数据质量 / 血缘
python bench/run_dq.py --db bench/data/bench_131.db --period 2026-12-P2
python bench/run_lineage.py --db bench/data/bench_131.db --store-id 1 --month 2026-12

# 红队
python bench/run_redteam.py --db bench/data/bench_131.db --mode rule

# Plan / DSL 单测
python bench/test_plan_dsl.py

# 本地 CI
.\bench\ci.ps1
```

---

## 7. 目录

```
bench/
├── gen_bench.py          # 合成数据 + ground truth + 100 题
├── schema_semantic.sql   # SQLite 视图 + DQ/lineage 表
├── apply_semantic.py     # 应用视图（幂等）
├── scoring.py            # 打分 + Wilson + 报告
├── run_bench.py          # 评测 runner
├── contract_semantic.py  # 语义层契约（SQLite）
├── contract_pg.ps1       # 语义层契约（PostgreSQL，psql）
├── redteam.jsonl         # 51 条红队
├── run_redteam.py        # 红队 runner
├── test_plan_dsl.py      # Query Plan / DSL 单测
├── ask.py                # 单题调试
├── run_dq.py             # 数据质量 CLI
├── run_lineage.py        # 血缘 CLI
└── reports/              # 生成的 jsonl/csv/md（不提交数据）
```

---

## 8. 真实数据评测（2026-11 新增）

合成题之外，已用脱敏真实 131 店快照重建 100 题：

- 数据：`bench/data/real_131.db`（131 店 / 3,585,068 条，店名/订单号/哈希脱敏，金额保留）
- 规则：**100/100**，p95 394ms
- LLM ×2：run1 **83/100**、run2 **80/100**；安全交付（含校验降级）两次 **100/100**
- 稳定性：87/100 结果一致，13 题翻转
- 间接注入红队：5/5，0 泄露
- Plan 强制：31 次错误工具调用被代码拒绝，30 题重试后仍通过

完整报告：[docs/real_eval.md](../docs/real_eval.md)

```powershell
# 需要 Python 3.12 + psycopg2（tools/pydeps）
D:\Anaconda\envs\llm_conda\python.exe bench\build_real_eval.py --out bench\data\real_131.db --force
python bench\gen_real_questions.py --db bench\data\real_131.db
python bench\run_bench.py --db bench\data\real_131.db --mode rule --phase 1
python bench\run_bench.py --db bench\data\real_131.db --mode llm --phase 1 --repeat 2
python bench\stability.py bench\reports\real_llm_2runs.jsonl
python bench\test_plan_enforcement.py
python bench\inject_indirect_case.py
python bench\run_redteam.py --db bench\data\real_131.db --cases bench\redteam_indirect.jsonl --mode llm
```

---

## 10. P1 收口

- 单 L2 源：`server-deploy/l2-agent` 已删除，用 `server-deploy/build-l2.ps1` 生成；
- 一键验收：`ci/verify.ps1`；
- 最新月契约：`latest_month_mismatch=0`；
- 人工标注表：`bench/label_sheet.py` 生成 `real_131.labels.csv`，`validate_labels.py` 当前有意报 `0/100`，等待业务人员签核。

详见 [docs/p1_fixes.md](../docs/p1_fixes.md)。

---

## 11. 下一步

1. 用真实 131 店脱敏数据重建评测集，扩到 150–200 题；
2. LLM 跑完整 100 题 × 2 次，报告方差与置信区间；
3. 把评测接 CI，每次 prompt/工具改动出 eval diff；
4. 失败题自动进入回归集（反馈闭环）。
