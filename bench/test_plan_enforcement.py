"""Unit tests for code-level Query Plan enforcement.

Run: python bench/test_plan_enforcement.py
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))

import app.agent as agent  # noqa: E402
from app.plan import Plan  # noqa: E402


def main() -> None:
    ok = True
    plan = Plan(question="q", intent="summary", period="2026-10-P2",
                period_b="2026-10-P1", store="店铺001", metric="gmv")

    called = []

    def fake_execute(name, args, trace):
        called.append((name, args))
        return {"data": {"ok": True}, "coverage": {"partial": False}}

    old = agent._execute
    agent._execute = fake_execute
    try:
        trace = []
        res = agent._execute_planned("get_period_summary", {"period": "2026-10-P1"}, trace, plan)
        ok &= "error" in res and not called and trace[-1].get("rejected") is True
        print("PASS wrong period rejected" if ok else "FAIL wrong period rejected")

        trace = []
        res = agent._execute_planned("compare_periods",
                                     {"period_a": "2026-10-P2", "period_b": "2026-10-P3"}, trace, plan)
        ok &= "error" in res and not called
        print("PASS wrong compare period rejected" if "error" in res else "FAIL compare")

        trace = []
        res = agent._execute_planned("query_metrics",
                                     {"period": "2026-10-P2", "metric": "net", "group_by": "store"}, trace, plan)
        ok &= "error" in res and not called
        print("PASS wrong metric rejected" if "error" in res else "FAIL metric")

        trace = []
        res = agent._execute_planned("get_store_period",
                                     {"period": "2026-10-P2", "store": "店铺002"}, trace, plan)
        ok &= "error" in res and not called
        print("PASS wrong store rejected" if "error" in res else "FAIL store")

        trace = []
        res = agent._execute_planned("get_period_summary", {"period": "2026-10-P2"}, trace, plan)
        ok &= "data" in res and bool(called)
        print("PASS correct call executed" if "data" in res else "FAIL correct call")
    finally:
        agent._execute = old

    print("ALL PASS" if ok else "FAILURES")
    raise SystemExit(0 if ok else 1)


if __name__ == "__main__":
    main()
