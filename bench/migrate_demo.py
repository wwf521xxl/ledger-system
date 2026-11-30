"""Migrate the local demo DB (adds columns + semantic views)."""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))

from app.db import connect, init_db  # noqa: E402

if __name__ == "__main__":
    db = PROJECT / "l2-agent" / "data" / "accounting.db"
    conn = connect(str(db))
    try:
        init_db(conn)
        cols = [r[1] for r in conn.execute("PRAGMA table_info(flows)")]
        views = conn.execute("SELECT COUNT(*) FROM sqlite_master WHERE type='view'").fetchone()[0]
        print({"db": str(db), "columns": cols, "views": views})
    finally:
        conn.close()
