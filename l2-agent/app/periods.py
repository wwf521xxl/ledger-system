"""Period helpers for the L2 agent."""
import calendar
import datetime as dt
import re

PERIOD_RE = re.compile(r"^(\d{4})-(\d{2})-P([123])$")


def period_of_date(d):
    """Return (period_code, part) for a date string."""
    date = dt.date.fromisoformat(str(d)[:10])
    part = "P1" if date.day <= 10 else ("P2" if date.day <= 20 else "P3")
    return f"{date.year}-{date.month:02d}-{part}", part


def period_range(code):
    m = PERIOD_RE.match(code)
    if not m:
        raise ValueError("周期格式应为 2026-11-P2")
    y, mo, p = int(m.group(1)), int(m.group(2)), int(m.group(3))
    last = calendar.monthrange(y, mo)[1]
    if p == 1:
        start, end = dt.date(y, mo, 1), dt.date(y, mo, 10)
    elif p == 2:
        start, end = dt.date(y, mo, 11), dt.date(y, mo, 20)
    else:
        start, end = dt.date(y, mo, 21), dt.date(y, mo, last)
    return start.isoformat(), end.isoformat(), (end - start).days + 1


def prev_period(code):
    m = PERIOD_RE.match(code)
    if not m:
        raise ValueError("周期格式应为 2026-11-P2")
    y, mo, p = int(m.group(1)), int(m.group(2)), int(m.group(3))
    if p == 1:
        mo -= 1
        if mo == 0:
            y, mo = y - 1, 12
        return f"{y}-{mo:02d}-P3"
    return f"{y}-{mo:02d}-P{p - 1}"


def latest_period(conn):
    # flows is the source of truth; periods is a legacy metadata table that can
    # lag behind a newly imported month.
    try:
        row = conn.execute("SELECT MAX(period) p FROM v_flow_fact").fetchone()
        if row and row["p"]:
            return row["p"]
    except Exception:
        pass
    row = conn.execute("SELECT code FROM periods ORDER BY start_date DESC LIMIT 1").fetchone()
    return row["code"] if row else None


def all_periods(conn):
    try:
        rows = conn.execute(
            "SELECT DISTINCT period p FROM v_flow_fact ORDER BY period"
        ).fetchall()
        if rows:
            return [r["p"] for r in rows]
    except Exception:
        pass
    return [r["code"] for r in conn.execute("SELECT code FROM periods ORDER BY start_date")]
