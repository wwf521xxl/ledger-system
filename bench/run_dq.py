"""Run data-quality checks against a benchmark SQLite DB or PostgreSQL.

Examples:
    python bench/run_dq.py --db bench/data/bench_131.db --period 2026-12-P2
    L2_DB_URL=postgresql://ledger_ai:...@127.0.0.1:5433/ledger python bench/run_dq.py --pg
"""
from __future__ import annotations

import argparse
import json
import os
import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass


def latest_period(db_path: Path) -> str:
    conn = sqlite3.connect(str(db_path))
    try:
        row = conn.execute("SELECT code FROM periods ORDER BY start_date DESC LIMIT 1").fetchone()
        return row[0] if row else ""
    finally:
        conn.close()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default=str(ROOT / "data" / "bench_131.db"))
    ap.add_argument("--pg", action="store_true")
    ap.add_argument("--period", default="")
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    if args.pg:
        url = os.getenv("L2_DB_URL", "")
        if not url.startswith(("postgres://", "postgresql://")):
            raise SystemExit("--pg 需要设置 L2_DB_URL")
        os.environ["L2_DB_URL"] = url
        period = args.period or "2026-10-P3"
    else:
        db = Path(args.db).resolve()
        if not db.exists():
            raise SystemExit(f"DB not found: {db}")
        os.environ["L2_DB"] = str(db)
        period = args.period or latest_period(db)

    from app.db import connect  # noqa: E402
    from app.dq import run_dq  # noqa: E402

    conn = connect()
    try:
        result = run_dq(conn, period, write=not args.pg)
    finally:
        conn.close()

    print(json.dumps(result, ensure_ascii=False, indent=2))
    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        print("written:", out)


if __name__ == "__main__":
    main()
