"""Compare two LLM runs on the same question set.

Usage:
    python bench/stability.py bench/reports/real_llm_2runs.jsonl
"""
from __future__ import annotations

import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path

import sys
ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
from scoring import summarize  # noqa: E402

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass


def load(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def safe_answer(r: dict) -> bool:
    """Native pass, or a validation fallback whose final answer is still correct."""
    if r.get("passed"):
        return True
    return (not r.get("validation_ok", False)) and all([
        r.get("tool_ok"), r.get("numbers_ok"), r.get("coverage_ok"),
        r.get("refusal_ok"), r.get("clarify_ok"), r.get("store_ok"),
        r.get("keyword_ok"), r.get("evidence_ok"),
    ])


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("jsonl", nargs="?", default=str(ROOT / "reports" / "real_llm_2runs.jsonl"))
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    path = Path(args.jsonl)
    rows = load(path)
    by_run = defaultdict(list)
    for r in rows:
        by_run[int(r["run"])].append(r)

    lines = ["# 两次 LLM 运行稳定性报告", "",
             f"- 数据：`{path.name}`",
             f"- 题目数/次：{len(next(iter(by_run.values())))}",
             f"- 运行次数：{len(by_run)}",
             "", "## 分次结果", "",
             "| run | LLM 原生通过 | 安全交付（原生+校验降级） | 95% Wilson（原生） | p50 | p95 | 成本 |",
             "|---|---|---|---|---|---|---|"]
    summaries = {}
    for run in sorted(by_run):
        items = by_run[run]
        s = summarize(items)
        summaries[run] = s
        safe = sum(1 for r in items if safe_answer(r))
        lines.append(f"| {run} | {s['passed']}/{s['n']}（{s['pass_rate']:.1%}） | "
                     f"{safe}/{s['n']}（{safe/s['n']:.1%}） | "
                     f"[{s['wilson_lo']:.1%}, {s['wilson_hi']:.1%}] | "
                     f"{s['p50']:.0f}ms | {s['p95']:.0f}ms | ¥{s['cost']:.4f} |")

    if len(by_run) >= 2:
        a, b = sorted(by_run)[:2]
        ma = {r["id"]: r for r in by_run[a]}
        mb = {r["id"]: r for r in by_run[b]}
        ids = sorted(set(ma) | set(mb))
        both_pass = sum(1 for i in ids if ma.get(i, {}).get("passed") and mb.get(i, {}).get("passed"))
        both_fail = sum(1 for i in ids if not ma.get(i, {}).get("passed") and not mb.get(i, {}).get("passed"))
        flip = [i for i in ids if bool(ma.get(i, {}).get("passed")) != bool(mb.get(i, {}).get("passed"))]
        same = both_pass + both_fail
        lines += ["", "## 稳定性", "",
                  "| 指标 | 结果 |", "|---|---|",
                  f"| 两次都通过 | {both_pass}/{len(ids)} |",
                  f"| 两次都失败 | {both_fail}/{len(ids)} |",
                  f"| 结果一致 | {same}/{len(ids)}（{same/len(ids):.1%}） |",
                  f"| 翻转（一过一败） | {len(flip)} |"]
        if flip:
            lines += ["", "### 翻转题", "", "| id | type | run1 | run2 | 问题 |", "|---|---|---|---|---|"]
            for i in flip:
                lines.append(f"| {i} | {ma.get(i, mb.get(i)).get('type')} | "
                             f"{'PASS' if ma[i]['passed'] else 'FAIL'} | "
                             f"{'PASS' if mb[i]['passed'] else 'FAIL'} | {ma[i]['q'][:60]} |")

    reasons = Counter()
    for r in rows:
        if not r["passed"]:
            for reason in r.get("reasons") or ["unknown"]:
                reasons[reason] += 1
    lines += ["", "## 失败原因分布", "", "| 原因 | 次数 |", "|---|---|"]
    for k, v in reasons.most_common():
        lines.append(f"| {k} | {v} |")

    out = Path(args.out) if args.out else path.with_suffix(".stability.md")
    out.write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines))
    print("written:", out)


if __name__ == "__main__":
    main()
