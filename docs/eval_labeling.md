# 真实 131 店评测：人工标注流程

> 当前状态：**脚手架完成，人工标注未完成（0/100 approved）**。
> 不能把 AI 生成的 expected 当成人工标注，也不能用规则兜底结果冒充 LLM 原生正确。

## 1. 生成标注表

```powershell
python bench\label_sheet.py --questions bench\data\real_131.questions.jsonl `
  --out bench\data\real_131.labels.csv --force
```

输出 100 行，字段：

| 字段 | 含义 |
|---|---|
| `current_expected` | 生成器当前 expected，仅作对照 |
| `independent_expected` | 人工按业务重新计算/判断的 expected（必填） |
| `reviewed_by` | 标注人（必填） |
| `review_status` | `pending` / `approved` |
| `note` | 口径、歧义、争议记录 |

## 2. 标注规则

- 标注人必须看原始数据或独立 SQL，不看 `current_expected` 抄答案；
- 对比题必须写清“同日店口径还是全店口径”；
- 覆盖题必须写清缺失店、不完整店、期间天数；
- 归因题必须写清 top 驱动和证据；
- 允许误差：金额 ±0.02，率 ±0.1 个百分点；
- 有争议的题标 `rejected`，不要强行给 expected。

## 3. 校验

```powershell
python bench\validate_labels.py --labels bench\data\real_131.labels.csv
```

当前输出：

```text
approved=0/100
BLOCKED: human labeling is incomplete; do not call this a human-labeled benchmark
```

只有全部行 `approved` + `reviewed_by` + `independent_expected` 后，才允许把评测称为“人工标注”。

## 4. 跑评测

人工签核后：

```powershell
python bench\run_bench.py --db bench\data\real_131.db --mode llm --phase 1 --repeat 3 `
  --out bench\reports\real_llm_3runs.jsonl
python bench\stability.py bench\reports\real_llm_3runs.jsonl
```

要求报告三组数字：

- LLM 原生通过率；
- 安全交付率（含 validator 降级）；
- 三次一致性/翻转题。

**不要只报规则 100/100。**
