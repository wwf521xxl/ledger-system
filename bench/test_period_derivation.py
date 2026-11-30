"""Regression: flows are newer than the legacy periods table.

Scenario mirrored here:
  flows latest = 2026-11-P2
  periods max  = 2026-10-P3

Run: python bench/test_period_derivation.py
"""
from __future__ import annotations

import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / "l2-agent"))

from app.periods import all_periods, latest_period, period_range  # noqa: E402
from app.tools import _period_days  # noqa: E402


def main() -> None:
    conn = sqlite3.connect(":memory:")
    conn.row_factory = sqlite3.Row
    conn.executescript("""
        CREATE TABLE periods (code TEXT PRIMARY KEY, start_date TEXT, end_date TEXT, days INTEGER);
        INSERT INTO periods VALUES
          ('2026-10-P1','2026-10-01','2026-10-10',10),
          ('2026-10-P2','2026-10-11','2026-10-20',10),
          ('2026-10-P3','2026-10-21','2026-10-31',11);
        CREATE VIEW v_flow_fact AS
          SELECT '2026-10-P3' AS period, '2026-10-21' AS date
          UNION ALL SELECT '2026-11-P1', '2026-11-01'
          UNION ALL SELECT '2026-11-P2', '2026-11-11';
    """)
    try:
        assert conn.execute("SELECT MAX(code) p FROM periods").fetchone()["p"] == "2026-10-P3"
        assert latest_period(conn) == "2026-11-P2", latest_period(conn)
        assert all_periods(conn) == ["2026-10-P3", "2026-11-P1", "2026-11-P2"], all_periods(conn)
        assert _period_days(conn, "2026-11-P2") == 10
        assert period_range("2026-11-P3")[2] == 10
        print("PASS periods max=2026-10-P3 but latest=2026-11-P2")
        print("PASS _period_days('2026-11-P2')=10 (calendar, not stale periods)")
    finally:
        conn.close()


if __name__ == "__main__":
    main()
