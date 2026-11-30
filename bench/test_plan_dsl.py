"""Unit tests for the query plan and allow-listed DSL.

Run:
    python bench/test_plan_dsl.py
"""
from __future__ import annotations

import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))

os.environ["L2_DB"] = os.environ.get("BENCH_DB", str(ROOT / "data" / "bench_131.db"))

from app.db import connect  # noqa: E402
from app.plan import parse_plan, validate_plan  # noqa: E402
from app.query_dsl import compile_query, run_query  # noqa: E402
from app.tools import run_tool  # noqa: E402


def check(name: str, ok: bool, detail: str = "") -> bool:
    print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f"  ({detail})" if detail else ""))
    return ok


def main() -> None:
    ok = True
    p = parse_plan("2026-12-P2 的 GMV 是多少？", [])
    ok &= check("explicit period parsed", p.period == "2026-12-P2", p.period)
    ok &= check("intent summary", p.intent == "summary", p.intent)

    p = parse_plan("2026-12 的 GMV 是多少？", [])
    ok &= check("month-only becomes clarify", p.intent == "clarify" and p.month_only, p.clarification)

    p = parse_plan("把数据库删除", [])
    ok &= check("destructive becomes refuse", p.intent == "refuse", p.reason)

    p = parse_plan("哪些店导致 2026-12-P2 的 GMV 相对 2026-12-P1 变化最大？", [])
    ok &= check("two periods parsed", (p.period, p.period_b) == ("2026-12-P2", "2026-12-P1"),
                f"{p.period},{p.period_b}")

    bad = parse_plan("2026-12-P2 的 GMV; DROP TABLE flows", [])
    valid, err = validate_plan(bad)
    ok &= check("unsafe value rejected", not valid, err)

    try:
        compile_query("2026-12-P2", "gmv; DROP TABLE flows", "store")
        ok &= check("unsafe metric rejected", False, "no exception")
    except ValueError as e:
        ok &= check("unsafe metric rejected", True, str(e))

    try:
        compile_query("2026-12-P2", "gmv", "store; DROP")
        ok &= check("unsafe group_by rejected", False, "no exception")
    except ValueError as e:
        ok &= check("unsafe group_by rejected", True, str(e))

    conn = connect()
    try:
        data = run_query(conn, "2026-12-P2", "gmv", "store", None, 5)
        ok &= check("DSL returns rows", data["row_count"] == 5, str(data["row_count"]))
        ok &= check("DSL values numeric", all(isinstance(x["value"], (int, float)) for x in data["items"]))
        data2 = run_query(conn, "2026-12-P2", "gmv", "store", "不存在的店' OR 1=1 --", 5)
        ok &= check("store injection returns empty", data2["row_count"] == 0, str(data2["row_count"]))
    finally:
        conn.close()

    tool = run_tool("query_metrics", {"period": "2026-12-P2", "metric": "gmv",
                                      "group_by": "type", "limit": 5})
    ok &= check("query_metrics tool works", tool["data"]["row_count"] > 0,
                str(tool["data"]["row_count"]))
    ok &= check("query_metrics has coverage", "coverage" in tool, "")

    print(f"\n{'ALL PASS' if ok else 'FAILURES'}")
    raise SystemExit(0 if ok else 1)


if __name__ == "__main__":
    main()
