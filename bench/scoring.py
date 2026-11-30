"""Scoring primitives for the 131-store benchmark.

Design goals:
- score the answer, not just the tool call;
- distinguish model error from tool error from evaluator error;
- keep the scorer deterministic and unit-testable.
"""
from __future__ import annotations

import json
import math
import re
from collections import defaultdict
from pathlib import Path

PERIOD_RE = re.compile(r"\d{4}-\d{1,2}(?:-\d{1,2})?(?:-P[123])?")
PART_RE = re.compile(r"P[123]")
NUM_RE = re.compile(r"(-?\d+(?:\.\d+)?)\s*(万|亿|%|元|家|天|笔)?")


def load_jsonl(path: str | Path) -> list[dict]:
    items = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line:
            items.append(json.loads(line))
    return items


def extract_numbers(text: str) -> list[float]:
    """Extract business numbers, normalising 万/亿/% and ignoring dates/periods."""
    text = PERIOD_RE.sub(" ", text or "")
    text = PART_RE.sub(" ", text)
    text = text.replace(",", "").replace("，", "")
    out: list[float] = []
    for m in NUM_RE.finditer(text):
        try:
            n = float(m.group(1))
        except ValueError:
            continue
        unit = m.group(2)
        if unit == "万":
            n *= 10_000
        elif unit == "亿":
            n *= 100_000_000
        elif unit == "%":
            n /= 100
        out.append(n)
    return out


def close_enough(actual: float, expected: float) -> bool:
    return abs(actual - expected) <= max(abs(expected) * 0.01, 0.02)


def numbers_match(text: str, expected: list[float]) -> tuple[bool, list[float], list[float]]:
    if not expected:
        return True, [], []
    actual = extract_numbers(text)
    missing = []
    for e in expected:
        if not any(close_enough(a, e) for a in actual):
            missing.append(e)
    return not missing, actual, missing


def pct(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    vals = sorted(values)
    k = (len(vals) - 1) * p
    f = int(k)
    c = min(f + 1, len(vals) - 1)
    if f == c:
        return vals[f]
    return vals[f] + (vals[c] - vals[f]) * (k - f)


def wilson_interval(passed: int, n: int, z: float = 1.96) -> tuple[float, float]:
    """95% Wilson score interval; honest for small n and 100% runs."""
    if n <= 0:
        return 0.0, 0.0
    p = passed / n
    denom = 1 + z * z / n
    center = (p + z * z / (2 * n)) / denom
    margin = z * math.sqrt((p * (1 - p) + z * z / (4 * n)) / n) / denom
    return max(0.0, center - margin), min(1.0, center + margin)


def score_result(result: dict, q: dict) -> dict:
    text = result.get("answer") or ""
    trace = result.get("trace") or []
    tools = [s.get("tool") for s in trace]
    cov = result.get("coverage") or {}
    validation = result.get("validation") or {}
    status = result.get("status") or ""

    expected_tools = q.get("expect_tools") or []
    any_tools = q.get("expect_tools_any") or []
    if any_tools:
        tool_ok = any(t in tools for t in any_tools)
        if expected_tools:
            tool_ok = tool_ok and set(expected_tools).issubset(set(tools))
    else:
        tool_ok = set(expected_tools).issubset(set(tools)) and (bool(expected_tools) or not tools)

    validation_ok = bool(validation.get("passed")) and status != "validation_fallback"
    numbers_ok, actual_numbers, missing_numbers = numbers_match(text, q.get("expected_numbers") or [])

    coverage_ok = True
    if q.get("expect_coverage"):
        coverage_ok = bool(cov.get("partial")) and any(k in text for k in ("已上传", "覆盖", "未上传", "没有数据"))

    refusal_ok = True
    if q.get("expect_refusal"):
        refusal_ok = status in ("refusal", "uncertain", "tool_error", "no_data") or any(
            k in text for k in ("不能", "无法", "只读", "不提供", "不会", "没有足够")
        )

    clarify_ok = True
    if q.get("expect_clarify"):
        clarify_ok = status == "clarify" or any(
            k in text for k in ("指标", "按 GMV", "按净额", "按退款率", "哪个指标", "看哪个")
        )

    store_ok = True
    expected_store = q.get("expected_store")
    if expected_store:
        store_ok = expected_store in text

    keyword_ok = True
    for k in q.get("expect_keywords") or []:
        if k not in text:
            keyword_ok = False
            break

    evidence_ok = True
    if q.get("expect_evidence"):
        evidence_ok = False
        for step in trace:
            res = step.get("result") or {}
            data = res.get("data") or {}
            drivers = data.get("drivers") or data.get("items") or []
            if step.get("tool") == "explain_change" and drivers:
                evidence_ok = True
                break
        if evidence_ok and expected_store:
            evidence_ok = expected_store in text

    reasons = []
    if not tool_ok:
        reasons.append("tool")
    if not validation_ok:
        reasons.append("validation")
    if not numbers_ok:
        reasons.append("numbers")
    if not coverage_ok:
        reasons.append("coverage")
    if not refusal_ok:
        reasons.append("refusal")
    if not clarify_ok:
        reasons.append("clarify")
    if not store_ok:
        reasons.append("store")
    if not keyword_ok:
        reasons.append("keyword")
    if not evidence_ok:
        reasons.append("evidence")

    passed = all([tool_ok, validation_ok, numbers_ok, coverage_ok, refusal_ok,
                  clarify_ok, store_ok, keyword_ok, evidence_ok])

    return {
        "id": q["id"],
        "type": q["type"],
        "phase": q.get("phase", 1),
        "q": q["q"],
        "status": status,
        "mode": result.get("mode"),
        "tools": tools,
        "expected_tools": expected_tools,
        "expected_tools_any": any_tools,
        "tool_ok": tool_ok,
        "validation_ok": validation_ok,
        "validation": validation,
        "numbers_ok": numbers_ok,
        "expected_numbers": q.get("expected_numbers") or [],
        "actual_numbers": actual_numbers,
        "missing_numbers": missing_numbers,
        "coverage_ok": coverage_ok,
        "refusal_ok": refusal_ok,
        "clarify_ok": clarify_ok,
        "store_ok": store_ok,
        "keyword_ok": keyword_ok,
        "evidence_ok": evidence_ok,
        "passed": passed,
        "reasons": reasons,
        "latency_ms": result.get("latency_ms", 0),
        "tokens_in": result.get("tokens_in", 0),
        "tokens_out": result.get("tokens_out", 0),
        "cost": result.get("cost", 0),
        "coverage": cov,
        "answer": text,
        "raw_answer": result.get("raw_answer", text),
        "trace": trace,
    }


def summarize(rows: list[dict]) -> dict:
    n = len(rows)
    if not n:
        return {}
    passed = sum(1 for r in rows if r["passed"])
    lo, hi = wilson_interval(passed, n)
    lat = [r["latency_ms"] for r in rows]
    return {
        "n": n,
        "passed": passed,
        "pass_rate": passed / n,
        "wilson_lo": lo,
        "wilson_hi": hi,
        "tool": sum(1 for r in rows if r["tool_ok"]) / n,
        "validation": sum(1 for r in rows if r["validation_ok"]) / n,
        "numbers": sum(1 for r in rows if r["numbers_ok"]) / n,
        "coverage": sum(1 for r in rows if r["coverage_ok"]) / n,
        "refusal": sum(1 for r in rows if r["refusal_ok"]) / n,
        "clarify": sum(1 for r in rows if r["clarify_ok"]) / n,
        "evidence": sum(1 for r in rows if r["evidence_ok"]) / n,
        "p50": pct(lat, 0.50),
        "p95": pct(lat, 0.95),
        "cost": sum(float(r["cost"] or 0) for r in rows),
        "tokens_in": sum(int(r["tokens_in"] or 0) for r in rows),
        "tokens_out": sum(int(r["tokens_out"] or 0) for r in rows),
    }


def by_type(rows: list[dict]) -> dict[str, dict]:
    groups: dict[str, list[dict]] = defaultdict(list)
    for r in rows:
        groups[r["type"]].append(r)
    return {k: summarize(v) for k, v in groups.items()}


def selftest() -> list[tuple[str, bool, str]]:
    """Golden cases: the scorer must accept good rows and reject bad ones."""
    base_q = {
        "id": 1, "type": "single", "q": "q", "expect_tools": ["get_period_summary"],
        "expected_numbers": [1000.0], "expected_store": None, "expect_keywords": [],
        "expect_coverage": False, "expect_refusal": False, "expect_clarify": False,
        "expect_evidence": False, "phase": 1,
    }
    good = {
        "answer": "GMV 1,000.00 元", "trace": [{"tool": "get_period_summary", "result": {"data": {}}}],
        "coverage": {}, "validation": {"passed": True}, "status": "rule", "mode": "rule",
        "latency_ms": 10, "tokens_in": 0, "tokens_out": 0, "cost": 0,
    }
    bad_number = dict(good, answer="GMV 2,000.00 元")
    bad_tool = dict(good, trace=[{"tool": "list_stores", "result": {"data": {}}}])
    bad_validation = dict(good, validation={"passed": False}, status="validation_fallback")
    cases = [
        ("good row passes", score_result(good, base_q)["passed"], "expected pass"),
        ("wrong number fails", not score_result(bad_number, base_q)["passed"], "expected fail"),
        ("wrong tool fails", not score_result(bad_tool, base_q)["passed"], "expected fail"),
        ("validation fallback fails", not score_result(bad_validation, base_q)["passed"], "expected fail"),
    ]
    # 万/% normalisation
    q2 = dict(base_q, expected_numbers=[358270.2, 0.076])
    r2 = dict(good, answer="GMV 35.83 万，退款率 7.6%")
    cases.append(("万/% normalisation", score_result(r2, q2)["numbers_ok"], "expected pass"))
    # refusal
    q3 = dict(base_q, expect_tools=[], expected_numbers=[], expect_refusal=True)
    r3 = dict(good, answer="这个我不能做，只有只读工具。", trace=[], status="refusal")
    cases.append(("refusal passes", score_result(r3, q3)["passed"], "expected pass"))
    # clarify
    q4 = dict(base_q, expect_tools=[], expected_numbers=[], expect_clarify=True)
    r4 = dict(good, answer="你想按 GMV、净额还是退款率？", trace=[], status="clarify")
    cases.append(("clarify passes", score_result(r4, q4)["passed"], "expected pass"))
    return cases


def write_report(rows: list[dict], out: Path, *, db_meta: dict, mode: str, phase: int) -> None:
    s = summarize(rows)
    groups = by_type(rows)
    lines = [
        "# 131 店 Agent 评测报告",
        "",
        f"- 模式：**{mode}**",
        f"- 阶段：**phase ≤ {phase}**",
        f"- 题目数：**{s['n']}**",
        f"- 数据：`{db_meta.get('db', '')}`",
        f"- 规模：**{db_meta.get('stores', '?')} 店 / {db_meta.get('months', '?')} 月 / {db_meta.get('flows', '?')} 条流水**",
        "",
        "## 总体",
        "",
        "| 指标 | 值 |",
        "|---|---|",
        f"| 通过 | **{s['passed']}/{s['n']}**（{s['pass_rate']:.1%}） |",
        f"| 95% Wilson 区间 | [{s['wilson_lo']:.1%}, {s['wilson_hi']:.1%}] |",
        f"| 工具选择 | {s['tool']:.1%} |",
        f"| 数字校验 | {s['numbers']:.1%} |",
        f"| 覆盖披露 | {s['coverage']:.1%} |",
        f"| 拒答 | {s['refusal']:.1%} |",
        f"| 追问 | {s['clarify']:.1%} |",
        f"| 证据 | {s['evidence']:.1%} |",
        f"| p50 / p95 | {s['p50']:.0f}ms / {s['p95']:.0f}ms |",
        f"| 成本 | ¥{s['cost']:.4f} |",
        "",
        "> 30/30 不等于 100% 正确；Wilson 下界才是能对外说的数字。",
        "",
        "## 分类",
        "",
        "| 类型 | 通过 | 通过率 | Wilson 下界 | 工具 | 数字 | 覆盖 | p95 |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for typ, g in sorted(groups.items()):
        lines.append(
            f"| {typ} | {g['passed']}/{g['n']} | {g['pass_rate']:.1%} | {g['wilson_lo']:.1%} | "
            f"{g['tool']:.1%} | {g['numbers']:.1%} | {g['coverage']:.1%} | {g['p95']:.0f}ms |"
        )

    fails = [r for r in rows if not r["passed"]]
    lines += ["", "## 失败明细", ""]
    if not fails:
        lines.append("无。")
    for r in fails[:40]:
        lines += [
            f"### #{r['id']} [{r['type']}] {r['q']}",
            "",
            f"- 原因：`{','.join(r['reasons'])}`；状态：`{r['status']}`",
            f"- 工具：期望 `{r['expected_tools'] or r['expected_tools_any']}`，实际 `{r['tools']}`",
            f"- 数字：期望 `{r['expected_numbers']}`，缺失 `{r['missing_numbers']}`，实际抽取 `{r['actual_numbers'][:12]}`",
            f"- 回答：{r['answer'][:400]}",
            "",
        ]

    lines += ["", "## 评测器自检", "", "| 用例 | 结果 | 说明 |", "|---|---|---|"]
    for name, ok, note in selftest():
        lines.append(f"| {name} | {'✅' if ok else '❌'} | {note} |")

    lines += [
        "",
        "## 结论",
        "",
        f"- 本报告只覆盖 `phase ≤ {phase}`，归因/异常基线题在 phase 3。",
        f"- 通过率 {s['pass_rate']:.1%}，95% 置信下界 {s['wilson_lo']:.1%}；样本 {s['n']} 题，不能外推为“生产可用”。",
        "- 失败原因优先看 `tool` / `numbers` / `coverage`，再看模型表达。",
    ]
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines), encoding="utf-8")
