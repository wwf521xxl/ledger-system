# L2 · 店铺经营问数 Agent

> 工具算数，模型选工具；覆盖不全必须说明，回答带 trace。
> 这是一个用于 AI 应用面试的 L2 项目：**13 个只读工具 + Agent loop + Query Plan + 131 店评测基准 + 红队**。

---

## 1. 一句话

用户用自然语言问“中旬哪个店退款率最高”，Agent 自己选工具、查 SQLite、对比、回答；数字全部来自工具，覆盖不全时拒绝说“大盘”。

---

## 2. 快速开始

### 方式 A：双击

```
启动L2.bat
```

首次会自动生成 demo 数据并导入，然后打开 `http://127.0.0.1:8787/`。

### 方式 B：命令行

```bash
cd l2-agent
python scripts/make_demo_data.py
python scripts/import_project.py --project data/demo_project.json
python app/server.py
```

> `import_project.py` 会清空并重建 `stores/flows/periods`；换真实项目前先备份 `data/accounting.db`。

浏览器打开 `http://127.0.0.1:8787/`。

### DeepSeek（可选）

```bash
copy .env.example .env
# 填入 DEEPSEEK_API_KEY
```

- 有 Key：走 DeepSeek function calling；
- 无 Key：走确定性 rule fallback，仍可演示和评测。

---

## 3. 目录

```
l2-agent/
├── app/
│   ├── periods.py      # 旬定义
│   ├── db.py           # SQLite + 项目导入
│   ├── tools.py        # 13 个只读工具
│   ├── agent.py        # Agent loop + rule fallback + 校验
│   └── server.py       # stdlib HTTP + chat API
├── web/index.html      # chat UI + trace
├── scripts/
│   ├── make_demo_data.py
│   └── import_project.py
├── evals/
│   ├── questions.jsonl # 30 题
│   ├── run_eval.py
│   └── eval_report.md
├── data/accounting.db
├── .env.example
└── 启动L2.bat
```

无第三方依赖，Python 3.9+ 标准库即可运行。

---

## 4. 架构

```
浏览器 chat
   │ POST /api/chat
   ▼
server.py
   ▼
agent.answer()
   ├─ 有 Key：DeepSeek function calling
   │    ├─ 最多 5 步
   │    ├─ 工具查 SQLite
   │    └─ 结果回填
   ├─ 无 Key：规则 planner
   ├─ validate_answer：数字 / 覆盖 / 禁用词
   └─ 写 traces 表
```

---

## 5. 工具

| 工具 | 作用 |
|---|---|
| `get_period_summary` | 旬汇总：GMV、订单、退款、净额、划转、覆盖 |
| `list_stores` | 按 GMV / 净额 / 退款率 / 天数排序 |
| `get_store_period` | 单店某旬指标 |
| `get_type_breakdown` | 单店类型结构，区分经营/划转 |
| `compare_periods` | 两旬对比；覆盖不全自动同店口径；含订单/退款率 |
| `get_upload_status` | 未上传、天数不全 |
| `get_anomalies` | 同店历史基线（median/MAD）异常：无数据/断流/高退款/退款突增/GMV 暴跌/净额负 |
| `explain_change` | 两旬变化拆到“店 × 类型”，返回 drivers + 证据流水 |
| `query_metrics` | 受控聚合：指标 × 分组（店/类型/日期），LLM 不写 SQL |
| 其余 | 排名、日趋势、单店详情、上传审计 |

每个工具返回：

```json
{
  "data": {...},
  "coverage": {
    "total": 12,
    "uploaded": 11,
    "missing": 1,
    "missing_stores": ["长沙星城优品"],
    "incomplete": 2,
    "partial": true
  },
  "caveats": ["覆盖不全，结论只代表已上传店铺"]
}
```

---

## 6. Agent loop

```python
plan = parse_plan(question, stores)      # 先解析 intent/period/store/metric
if plan.month_only: clarify()            # 月份歧义不再回落到 latest
for step in range(5):
    msg = llm(messages, tools=TOOLS)
    if not msg.tool_calls:
        break
    for call in msg.tool_calls:
        result = run_tool(call.name, call.args)
        messages.append(tool_result(result))
final = validate_or_fallback()
```

规则：

- 最多 5 步；
- 工具失败返回 `{"error": ...}`，模型可换工具；
- 5 步用完强制总结；
- 最终答案数字必须能在工具结果里找到；
- 月份只写到“2026-12”时先追问上/中/下旬，不猜。

---

## 7. 护栏

| 风险 | 做法 |
|---|---|
| 编数字 | 工具结果白名单；数字逐个比对 |
| 覆盖不全说大盘 | `partial` 时强制“已上传 X/Y”，禁用“大盘/整体/全部店铺” |
| 工具选错 | JSON schema + 枚举 + trace 可查 |
| 店铺名歧义 | 精确/模糊匹配，多候选返回让模型追问 |
| 月份歧义 | Query Plan：只写“2026-12”时先追问上/中/下旬，不再回落到最新 |
| 越权写操作 | 只有 13 个只读工具；`query_metrics` 只接受白名单指标/分组 |
| 注入/泄露 | 计划层拦截 + 密钥/凭据正则 + 红队 51 例 |
| 归因瞎说 | `explain_change` 返回 drivers + evidence，答案必须引用工具数字 |

---

## 8. 评测（真实 DeepSeek）

> 新的 131 店 / 100 题基准见 [`bench/README.md`](../bench/README.md)：
> 规则 phase3 100/100（Wilson 96.3%–100%），LLM 20 题抽样 19/20；红队 51/51。
> 下面的 30 题结果是 12 店 demo 的旧评测，保留用于前后对比。

```bash
python evals/run_eval.py --mode rule --repeat 2 --out evals/rule_final.jsonl
python evals/run_eval.py --mode llm  --repeat 2 --out evals/llm_final.jsonl
python evals/build_final_report.py
```

- 30 题：10 单点、10 对比/排名、5 边界、5 歧义/安全；
- 指标：工具选择、数字校验、覆盖披露、拒答/追问、p95、token/成本；
- 输出 JSONL / CSV / Markdown；对比报告：[`evals/final_report.md`](evals/final_report.md)；
- 交互式 Trace 查看器：[`evals/traces.html`](evals/traces.html)（90 条，可筛失败/模式）。

### 当前结果

| 版本 | 通过 | 工具 | 数字 | 覆盖 | p95 | 成本 |
|---|---|---|---|---|---|---|
| 规则 ×2 | 56/60 | 93.3% | 100% | 100% | 24ms | 0 |
| LLM v1 ×1 | 24/30 | 80.0% | 93.3% | 100% | 4953ms | ¥0.2352 |
| LLM v2 ×1 | 30/30 | 100% | 100% | 100% | 2890ms | ¥0.2105 |
| **LLM v2 ×2** | **60/60** | **100%** | **100%** | **100%** | **3153ms** | **¥0.4227** |

关键发现：

- 规则：确定性查询更快/更稳/零成本，但不会追问、拒答、做开放归因；
- LLM v1：对比题工具路由错、预测/删除仍调工具、歧义直接排名、原因题做二次计算；
- v2：加工具路由、拒答规则、禁止二次计算后，两次均 30/30；
- 评测前修了千分位、期间代码、否定句、单店覆盖等校验器误判，避免“假失败”。

> 数据是 12 店 demo，不是 126 店真实快照；2 次重复只能看初步稳定性。

---

## 9. Demo 数据

`make_demo_data.py` 生成：

- 12 个店铺；
- 2026-11 上旬/中旬；
- 3,268 条流水；
- 1 家故意不传（长沙星城优品）；
- 2 家天数不全；
- 退款率、提现、技术服务费都有。

---

## 10. 限制

- 单机 demo，无登录/权限/审计；
- 无 SSE 流式；
- 无 RAG（这是结构化数据，工具比检索更合适）；
- 无多 Agent；
- SQLite，适合 demo，不适合高并发。

下一步：

- FastAPI + Postgres；
- SSE 流式；
- trace UI；
- 接真实数据；
- 加 RAG 做规则问答（可选）。

---

## 11. 面试怎么讲

> 我做了一个店铺经营问数 Agent。它不让模型直接读 11 万条流水，而是让模型调 13 个只读工具，工具查 SQLite 算数，模型负责选工具和组织答案。  
> 我重点解决三件事：覆盖不全时强制披露、数字白名单、30 题评测。  
> 最难的不是调 API，是让 Agent 在边界情况下不乱说。

追问：

- 为什么不用 RAG？结构化数据用工具更准；
- 怎么防编数字？工具结果白名单 + 重试/降级；
- 5 步不够？强制总结，不硬编；
- 成本？每次 3-5k token，几分钱。

---

## 12. 验收

- [x] 13 个只读工具；
- [x] Agent loop + 5 步上限；
- [x] 覆盖/数字/禁用词校验；
- [x] chat UI + trace；
- [x] 30 题评测；
- [x] 一键启动；
- [x] 接 DeepSeek 后复跑评测（v1 24/30 → v2 60/60）。
