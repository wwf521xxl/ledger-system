"""Semantic-layer contract tests.

These are the tests that stop the dashboard and the agent from drifting apart:
- v_flow_fact must equal raw flows for the same filters;
- v_store_period_metric must equal raw-fact aggregation;
- sum(period metrics) must equal month metrics;
- metric_defs must be present and versioned.

Usage:
    python bench/contract_semantic.py bench/data/bench_131.db
    L2_DB_URL=postgresql://... python bench/contract_semantic.py --pg
"""
from __future__ import annotations

import argparse
import os
import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent


def _r2(v) -> float:
    return round(float(v or 0), 2)


def check_sqlite(db_path: str | Path) -> list[tuple[str, bool, str]]:
    db = Path(db_path)
    conn = sqlite3.connect(str(db))
    conn.row_factory = sqlite3.Row
    checks: list[tuple[str, bool, str]] = []
    try:
        def q(sql, params=()):
            return conn.execute(sql, params).fetchone()

        # 1) Fact view row count equals raw flows.
        cols = {r[1] for r in conn.execute("PRAGMA table_info(flows)")}
        type_col = "biz_type" if "biz_type" in cols else "type"
        raw = q("SELECT COUNT(*) c FROM flows")["c"]
        view = q("SELECT COUNT(*) c FROM v_flow_fact")["c"]
        checks.append(("v_flow_fact row count", raw == view, f"raw={raw}, view={view}"))

        # 2) Period metrics equal raw aggregation (totals over all periods).
        raw_sum = q(f"""
            SELECT
              COALESCE(SUM(CASE WHEN is_transfer=0 AND {type_col}='交易收入' THEN income ELSE 0 END),0) gmv,
              COALESCE(SUM(CASE WHEN is_transfer=0 AND {type_col}='交易收入' THEN 1 ELSE 0 END),0) orders,
              COALESCE(SUM(CASE WHEN is_transfer=0 AND {type_col}='退款' THEN ABS(expense) ELSE 0 END),0) refund,
              COALESCE(SUM(CASE WHEN is_transfer=0 THEN net ELSE 0 END),0) net
            FROM flows
        """)
        view_sum = q("SELECT SUM(gmv) gmv, SUM(orders) orders, SUM(refund) refund, SUM(net) net FROM v_store_period_metric")
        for key in ("gmv", "orders", "refund", "net"):
            ok = abs(_r2(raw_sum[key]) - _r2(view_sum[key])) <= 0.02
            checks.append((f"period metric {key}", ok, f"raw={_r2(raw_sum[key])}, view={_r2(view_sum[key])}"))

        # 3) Month = sum of three periods (no double counting, no gaps).
        bad = conn.execute("""
            SELECT m.month, SUM(m.gmv) month_gmv, p.gmv period_gmv
            FROM v_store_month_metric m
            JOIN (SELECT substr(period,1,7) month, SUM(gmv) gmv
                  FROM v_store_period_metric GROUP BY substr(period,1,7)) p
              ON p.month = m.month
            GROUP BY m.month, p.gmv
            HAVING ABS(SUM(m.gmv) - p.gmv) > 0.02
            LIMIT 5
        """).fetchall()
        checks.append(("month = sum(periods)", not bad, f"mismatches={len(bad)}"))

        # 4) Transfer rows must not leak into operating GMV/net.
        transfer = q("SELECT COALESCE(SUM(net),0) v FROM flows WHERE is_transfer=1")["v"]
        if abs(_r2(transfer)) > 0:
            gmv_with_transfer = q("SELECT COALESCE(SUM(income),0) v FROM flows")["v"]
            gmv_operating = q("SELECT SUM(gmv) v FROM v_store_period_metric")["v"]
            checks.append(("transfer excluded from GMV", _r2(gmv_operating) < _r2(gmv_with_transfer),
                           f"operating={_r2(gmv_operating)}, all_income={_r2(gmv_with_transfer)}"))

        # 5) Metric catalog is populated and versioned.
        n = q("SELECT COUNT(*) c FROM metric_defs")["c"]
        checks.append(("metric_defs populated", n >= 10, f"count={n}"))
        unversioned = q("SELECT COUNT(*) c FROM metric_defs WHERE version IS NULL OR version=''")["c"]
        checks.append(("metric_defs versioned", unversioned == 0, f"unversioned={unversioned}"))

        # 6) DQ/lineage tables exist.
        for table in ("dq_rules", "dq_results", "lineage_edges"):
            exists = q("SELECT COUNT(*) c FROM sqlite_master WHERE type='table' AND name=?", (table,))["c"]
            checks.append((f"{table} exists", exists == 1, ""))

        return checks
    finally:
        conn.close()


def check_pg(url: str) -> list[tuple[str, bool, str]]:
    sys.path.insert(0, str(PROJECT / "tools" / "pydeps"))
    import psycopg2  # type: ignore
    import psycopg2.extras  # type: ignore

    conn = psycopg2.connect(url)
    conn.autocommit = True
    checks: list[tuple[str, bool, str]] = []
    try:
        cur = conn.cursor(cursor_factory=psycopg2.extras.RealDictCursor)

        def q(sql, params=()):
            cur.execute(sql, params)
            return cur.fetchone()

        # Existing Java pre-aggregation vs semantic month view.
        rows = cur.execute("""
            SELECT m.biz_month, m.gmv summary_gmv, v.gmv view_gmv
            FROM month_store_summary m
            JOIN (SELECT month, SUM(gmv) gmv FROM v_store_month_metric GROUP BY month) v
              ON v.month = m.biz_month
            WHERE ABS(m.gmv - v.gmv) > 0.02
            LIMIT 5
        """)
        mismatches = cur.fetchall()
        checks.append(("PG month_store_summary = v_store_month_metric", not mismatches,
                       f"mismatches={len(mismatches)}"))
        n = q("SELECT COUNT(*) c FROM metric_defs")["c"]
        checks.append(("PG metric_defs populated", n >= 10, f"count={n}"))
        return checks
    finally:
        conn.close()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("db", nargs="?", default=str(ROOT / "data" / "bench_131.db"))
    ap.add_argument("--pg", action="store_true", help="also test PostgreSQL via L2_DB_URL")
    args = ap.parse_args()

    checks = check_sqlite(args.db)
    if args.pg:
        url = os.getenv("L2_DB_URL", "")
        if not url.startswith(("postgres://", "postgresql://")):
            print("SKIP PG: L2_DB_URL is not set")
        else:
            checks += check_pg(url)

    failed = 0
    for name, ok, detail in checks:
        print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f"  ({detail})" if detail else ""))
        if not ok:
            failed += 1
    print(f"\n{len(checks) - failed}/{len(checks)} checks passed")
    raise SystemExit(1 if failed else 0)


if __name__ == "__main__":
    main()
