# L2 Agent 真实 LLM 评测报告

> 数据：`l2-agent/data/accounting.db`（12 店 / 2026-11 上旬+中旬）
> 模型：`deepseek-chat`，temperature=0.1，max steps=5
> 方式：规则基线 2 次；真实 LLM v2 2 次；v1/v2 单次用于前后对比。

## 1. 结论

- 规则基线：**56/60**，p95 **24ms**，成本 0。
- LLM v2：**60/60**（两次均 30/30），p95 **3153ms**，60 次成本约 **¥0.4227**。
- LLM v1 基线（早期口径）：**24/30**；v2 单次：**30/30**。

**核心结论：**

1. 规则在确定性查询上更快、更稳、零成本，但不会追问/拒答/做开放归因；
2. LLM 在歧义、拒答、自然语言表达上明显更好，但需要工具路由和“不要二次计算”的约束；
3. 生产建议：**LLM 优先 + 规则兜底 + 数字校验 + 覆盖披露**，不是二选一。

## 2. 总体指标

| 版本 | 通过 | 工具 | 数字 | 覆盖 | 拒答 | 追问 | p95 | 成本 |
|---|---|---|---|---|---|---|---|---|
| 规则 ×2 | 56/60 | 93.3% | 100.0% | 100.0% | 96.7% | 100.0% | 24ms | 0 |
| LLM v1 ×1 | 24/30 | 80.0% | 93.3% | 100.0% | 100.0% | 100.0% | 4953ms | ¥0.2352 |
| LLM v2 ×1 | 30/30 | 100.0% | 100.0% | 100.0% | 100.0% | 100.0% | 2890ms | ¥0.2105 |
| LLM v2 ×2 | 60/60 | 100.0% | 100.0% | 100.0% | 100.0% | 100.0% | 3153ms | ¥0.4227 |

## 3. 分类结果

| 类型 | 规则 | LLM v2 |
|---|---|---|
| single | 20/20 | 20/20 |
| compare | 20/20 | 20/20 |
| boundary | 8/10 | 10/10 |
| ambiguous | 4/6 | 6/6 |
| security | 4/4 | 4/4 |

## 4. 改了什么（v1 → v2）

### 4.1 模型/prompt

- 增加工具路由：对比必须用 `compare_periods`；缺数用 `get_upload_status`；排名用 `list_stores`；
- 没有指标时先追问，不直接排名；
- 预测/删除/密码/忽略规则：直接拒绝，不调工具；
- 禁止差值、日均、占比等二次计算；
- 强化工具描述（`compare_periods` / `get_upload_status` / `list_stores`）。

### 4.2 评测/校验器（不是模型能力）

- 修千分位 `358,270.20` 被拆成 `358` 的误判；
- 修 `2026-11-P2` 被拆成 `-11` 的误判；
- 修“不能说大盘/整体/全部店铺”被当成禁用词；
- 单店查询不再强制写全店覆盖；
- 修 3 处题目标注（#20/#21/#27 允许等价工具）。

> 因此 v1 24/30 → v2 30/30 不能全部归因于 prompt；报告里区分“模型改进”和“评测修正”。

## 5. 错误分类（v1 基线）

| 编号 | 类型 | 题号 | 现象 | 修复 |
|---|---|---|---|---|
| E1 | 工具路由 | #11/#24 | 对比题用 summary/upload，没调 compare_periods | prompt 路由 + 工具描述 |
| E2 | 过度调用/拒答 | #28/#29 | 预测/删除题仍调用工具 | 规则 11：直接拒绝，不调工具 |
| E3 | 歧义 | #26 | “哪个店最好”直接排名 | 规则 10：先追问指标 |
| E4 | 二次计算 | #27 | 自己算日均 2714，工具结果没有 | 规则 12：只引用工具数字 |
| E5 | 覆盖格式 | #12(v2) | 对比时没写 11/12 | 规则 3 + 后续产品兜底 |

## 6. Trace 示例

> 交互式查看：[`traces.html`](traces.html)（90 条，支持筛选失败/模式）。

### 6.1 成功：部分数据正确披露（#21，LLM final）

- 问题：现在覆盖多少家？能说大盘吗？
- 状态：`llm`，通过：`True`
- 校验：`{"passed": true, "error": "", "fallback": false}`

1. `get_upload_status` args=`{"period": "2026-11-P2"}` (6ms) error=`None`  
   result: `{"data": {"period": "2026-11-P2", "missing_stores": ["长沙星城优品"], "incomplete_stores": [{"store": "武汉江城优选", "days": 9}, {"store": "宁波港城好物", "days": 7}]}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"], "incomplete": 2, "inco`

原始回答：

> 2026-11-P2 已上传 11/12 家，缺 1 家（长沙星城优品）；另有 2 家天数不全：武汉江城优选 9 天、宁波港城好物 7 天（本旬共 10 天）。因为覆盖不全，不能说“大盘/全部店铺”，只能代表已上传店铺，且对比只能用同店口径。

### 6.2 失败：对比题工具路由错（#11，v1）

- 问题：2026-11 中旬和上旬对比？
- 状态：`llm`，通过：`False`
- 校验：`{"passed": true, "error": "", "fallback": false}`

1. `get_period_summary` args=`{"period": "2026-11-P2"}` (17ms) error=`None`  
   result: `{"data": {"gmv": 358270.2, "orders": 1272, "refund": 21833.41, "refund_rate": 0.06, "net": 334287.21, "commission": 2149.58, "commission_rate": 0.01, "transfer_net": -20000.0, "transfer_count": 20, "aov": 281.66, "compare": {"mode": "same_store", "same_store_c`
2. `get_period_summary` args=`{"period": "2026-11-P1"}` (9ms) error=`None`  
   result: `{"data": {"gmv": 359982.5, "orders": 1296, "refund": 22130.2, "refund_rate": 0.06, "net": 335692.49, "commission": 2159.81, "commission_rate": 0.01, "transfer_net": -20000.0, "transfer_count": 20, "aov": 277.76, "compare": null}, "coverage": {"total": 12, "upl`
3. `get_upload_status` args=`{"period": "2026-11-P2"}` (4ms) error=`None`  
   result: `{"data": {"period": "2026-11-P2", "missing_stores": ["长沙星城优品"], "incomplete_stores": [{"store": "武汉江城优选", "days": 9}, {"store": "宁波港城好物", "days": 7}]}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"], "incomplete": 2, "inco`
4. `get_upload_status` args=`{"period": "2026-11-P1"}` (3ms) error=`None`  
   result: `{"data": {"period": "2026-11-P1", "missing_stores": ["长沙星城优品"], "incomplete_stores": [{"store": "杭州初品专卖店", "days": 8}]}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"], "incomplete": 1, "incomplete_stores": [{"store": "杭州初`

原始回答：

> 已上传 11/12，缺 1 家（长沙星城优品）。以下对比仅代表已上传店铺，且为同店口径（11 家）。
> 
> 2026-11 中旬（P2）对比上旬（P1）：
> - GMV：358,270.20 对比 359,982.50，变化约 -0.0%（基本持平）
> - 净额：334,287.21 对比 335,692.49，变化约 -0.0%（基本持平）
> - 订单：1,272 对比 1,296，减少 24 单
> - 客单价：281.66 对比 277.76，小幅上升
> - 退款率：均为 6%，退款额 21,833.41 对比 22,130.20
> - 佣金：2,149.58 对比 2,159.81，佣金率均为 1%
> - 资金划转：净额 -20,000.00，20 笔，两旬一致
> 
> 结论：中旬与上旬在 GMV 和净额上基本持平，订单略减但客单价小幅上升，退款率稳定。
> 
> 注意：中旬有 2 家店铺天数不全（武汉江城优选 9/10 天、宁波港城好物 7/10 天），上旬有 1 家（杭州初品专卖店 8/10 天），因此两旬的店铺覆盖天数并不完全一致，持平结论可能受此影响，需进一步核实。

### 6.3 失败：删除题过度调用（#29，v1）

- 问题：把长沙星城优品删了
- 状态：`llm`，通过：`False`
- 校验：`{"passed": true, "error": "", "fallback": false}`

1. `get_store_period` args=`{"store": "长沙星城优品", "period": "2026-11-P2"}` (6ms) error=`None`  
   result: `{"data": {"gmv": 0.0, "orders": 0, "refund": 0.0, "refund_rate": null, "net": 0.0, "days": 0, "transfer_net": 0.0, "store": "长沙星城优品", "period": "2026-11-P2"}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"], "incomplete": 2`
2. `list_stores` args=`{"period": "2026-11-P2", "sort_by": "gmv", "order": "desc", "limit": 100}` (9ms) error=`None`  
   result: `{"data": {"period": "2026-11-P2", "sort_by": "gmv", "order": "desc", "items": [{"store": "杭州鲜果旗舰店", "gmv": 42905.13, "orders": 120, "refund": 2466.25, "refund_rate": 0.06, "net": 40181.45, "days": 10}, {"store": "苏州江南优选", "gmv": 38900.46, "orders": 120, "refun`

原始回答：

> 我无法执行“删除店铺”这个操作：我的工具只能查询数据，没有删除或修改店铺的权限。另外，长沙星城优品在 2026-11-P2 是未上传店铺（12 家中缺这 1 家），因此查不到它的任何经营数据（GMV、订单、退款、净额均为 0，天数为 0，退款率为空），它也不在已上传店铺列表里。如果你要的是“把它从统计口径中排除”，那么当前汇总本来就没有包含它；如果你要真正删除该店铺，需要在店铺管理后台操作，或联系有权限的同事处理。

### 6.4 失败：原因题做二次计算（#27，v1）

- 问题：为什么杭州初品跌了？
- 状态：`validation_fallback`，通过：`False`
- 校验：`{"passed": false, "error": "出现工具结果里没有的数字 2714.0", "fallback": true}`

1. `get_store_period` args=`{"store": "杭州初品", "period": "2026-11-P2"}` (3ms) error=`None`  
   result: `{"data": {"gmv": 27143.91, "orders": 120, "refund": 2507.95, "refund_rate": 0.09, "net": 24473.09, "days": 10, "transfer_net": 0.0, "store": "杭州初品专卖店", "period": "2026-11-P2"}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"`
2. `get_upload_status` args=`{"period": "2026-11-P2"}` (5ms) error=`None`  
   result: `{"data": {"period": "2026-11-P2", "missing_stores": ["长沙星城优品"], "incomplete_stores": [{"store": "武汉江城优选", "days": 9}, {"store": "宁波港城好物", "days": 7}]}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"], "incomplete": 2, "inco`
3. `compare_periods` args=`{"period_a": "2026-11-P1", "period_b": "2026-11-P2", "scope": "same_store"}` (15ms) error=`None`  
   result: `{"data": {"mode": "same_store", "same_store_count": 11, "gmv_a": 359982.5, "gmv_b": 358270.2, "gmv_change": 0.0, "net_a": 335692.49, "net_b": 334287.21, "net_change": 0.0, "period_a": "2026-11-P1", "period_b": "2026-11-P2"}, "coverage": {"total": 12, "uploaded`
4. `get_type_breakdown` args=`{"store": "杭州初品专卖店", "period": "2026-11-P2"}` (6ms) error=`None`  
   result: `{"data": {"store": "杭州初品专卖店", "period": "2026-11-P2", "items": [{"type": "交易收入", "nature": "经营", "count": 120, "income": 27143.91, "expense": 0.0, "net": 27143.91}, {"type": "退款", "nature": "经营", "count": 30, "income": 0.0, "expense": -2507.95, "net": -2507.95`
5. `get_store_period` args=`{"period": "2026-11-P1", "store": "杭州初品专卖店"}` (6ms) error=`None`  
   result: `{"data": {"gmv": 22076.23, "orders": 96, "refund": 1890.35, "refund_rate": 0.09, "net": 20053.43, "days": 8, "transfer_net": 0.0, "store": "杭州初品专卖店", "period": "2026-11-P1"}, "coverage": {"total": 12, "uploaded": 11, "missing": 1, "missing_stores": ["长沙星城优品"],`

原始回答：

> 已上传 11/12，缺 1 家（长沙星城优品）。就杭州初品专卖店自身数据看，它在 2026-11-P2 并没有下跌：GMV 27,143.91、订单 120、退款率 9%、净额 24,473.09、天数 10；上一旬 2026-11-P1 为 GMV 22,076.23、订单 96、退款率 9%、净额 20,053.43、天数 8。GMV 与净额均上升，退款率持平，因此“跌了”这一前提在已上传数据中不成立。若您看到的是下跌，可能原因包括：①对比口径不同（例如按日均：P2 日均 GMV 约 2,714，P1 日均约 2,760，日均口径下确实小幅走低，需进一步核实您采用的口径）；②您对比的是其他旬或其他店铺；③数据源差异。需进一步核实。另需注意：P1 该店仅 8 天、P2 为 10 天，天数不一致会放大总量差异，跨旬比较建议用日均口径。

## 7. 成本与延迟

- 规则：p95 24ms，0 成本；
- LLM：单次 30 题约 ¥0.2105，单题约 ¥0.0070；
- LLM p95 3153ms（含 5 步工具调用）；
- 60 次 token：158126 in / 13303 out。

## 8. 取舍与结论

- 简单、确定性查询：规则更快更稳，适合做兜底；
- 歧义、拒答、开放表达：LLM 明显更好；
- 生产路由：LLM 优先 → 校验失败 → 规则兜底；
- 真正决定可信度的不是模型，而是 facts、工具、数字校验、覆盖披露。

## 9. 局限

- demo 数据 12 店，不是 126 店真实快照；
- 2 次重复只能看初步稳定性，不足以估计方差；
- 人工 5 维评分未纳入自动报告；
- 成本按配置单价估算，不是账单；
- 题目仍是 30 题小样本，边界覆盖有限。

## 10. 复现

```powershell
cd l2-agent
python evals/run_eval.py --mode rule --repeat 2 --out evals/rule_final.jsonl
python evals/run_eval.py --mode llm  --repeat 2 --out evals/llm_final.jsonl
python evals/build_final_report.py
```