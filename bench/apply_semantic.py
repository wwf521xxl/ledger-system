"""Apply bench/schema_semantic.sql to a benchmark SQLite DB (idempotent)."""
from __future__ import annotations

import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def apply(db_path: str | Path) -> dict:
    db = Path(db_path)
    if not db.exists():
        raise SystemExit(f"DB not found: {db}")
    sql = (ROOT / "schema_semantic.sql").read_text(encoding="utf-8")
    conn = sqlite3.connect(str(db))
    try:
        conn.executescript(sql)
        conn.commit()
        views = conn.execute("SELECT COUNT(*) FROM sqlite_master WHERE type='view'").fetchone()[0]
        metrics = conn.execute("SELECT COUNT(*) FROM metric_defs").fetchone()[0]
        return {"db": str(db), "views": views, "metrics": metrics}
    finally:
        conn.close()


if __name__ == "__main__":
    target = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "data" / "bench_131.db")
    print(apply(target))
