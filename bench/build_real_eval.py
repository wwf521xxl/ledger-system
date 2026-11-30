"""Build a desensitised, real-data 131-store evaluation database.

Source: production PostgreSQL (read-only ledger_ai), copied into SQLite so the
existing L2 tools and benchmark runner can run unchanged.

Anonymisation:
- store names -> 店铺001...店铺131
- order_no / flow_hash -> deterministic hashes (no real order numbers)
- app users are not copied
- amounts/dates/types are preserved (needed for metric correctness)

Usage (Python 3.12 with tools/pydeps):
    python bench/build_real_eval.py --out bench/data/real_131.db --force
"""
from __future__ import annotations

import argparse
import hashlib
import os
import sqlite3
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "tools" / "pydeps"))

DEFAULT_SOURCE = "postgresql://ledger_ai:CHANGE_ME_ai_password@127.0.0.1:5433/ledger"


def h(s: str) -> str:
    return hashlib.sha1(s.encode("utf-8", "replace")).hexdigest()


def create_schema(conn: sqlite3.Connection) -> None:
    conn.executescript(
        """
        DROP TABLE IF EXISTS flows;
        DROP TABLE IF EXISTS stores;
        DROP TABLE IF EXISTS periods;
        DROP TABLE IF EXISTS upload_batches;
        DROP TABLE IF EXISTS upload_files;
        DROP TABLE IF EXISTS app_users;
        DROP VIEW IF EXISTS v_flow_fact;
        DROP VIEW IF EXISTS v_store_period_metric;
        DROP VIEW IF EXISTS v_store_month_metric;
        DROP TABLE IF EXISTS v_store_period_metric;

        CREATE TABLE stores (id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL);
        CREATE TABLE flows (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          store_id INTEGER NOT NULL,
          date TEXT NOT NULL,
          month TEXT NOT NULL,
          period TEXT NOT NULL,
          type TEXT NOT NULL,
          desc TEXT,
          order_no TEXT,
          income REAL DEFAULT 0,
          expense REAL DEFAULT 0,
          net REAL DEFAULT 0,
          is_transfer INTEGER DEFAULT 0,
          hash TEXT NOT NULL,
          batch_id INTEGER DEFAULT 0,
          uploaded_by TEXT DEFAULT 'eval'
        );
        CREATE TABLE periods (code TEXT PRIMARY KEY, start_date TEXT, end_date TEXT, days INTEGER);
        CREATE TABLE app_users (id INTEGER PRIMARY KEY, username TEXT, display_name TEXT);
        CREATE TABLE upload_batches (
          id INTEGER PRIMARY KEY, store_id INTEGER, biz_month TEXT, status TEXT,
          rows INTEGER, errors INTEGER, created_at TEXT, reviewed_at TEXT,
          reviewed_by TEXT, reject_reason TEXT, user_id INTEGER
        );
        CREATE TABLE upload_files (
          id INTEGER PRIMARY KEY AUTOINCREMENT, batch_id INTEGER, filename TEXT,
          size INTEGER, sha256 TEXT
        );
        """
    )
    conn.commit()


def copy_source(conn: sqlite3.Connection, source: str) -> dict:
    import psycopg2  # type: ignore

    pg = psycopg2.connect(source)
    pg.set_session(readonly=True, autocommit=False)
    cur = pg.cursor()
    try:
        cur.execute("SELECT id, name FROM stores ORDER BY id")
        stores = cur.fetchall()
        name_map = {int(sid): f"店铺{int(sid):03d}" for sid, _ in stores}
        conn.executemany("INSERT INTO stores(id,name) VALUES(?,?)",
                         [(int(sid), name_map[int(sid)]) for sid, _ in stores])
        conn.execute("INSERT INTO app_users(id,username,display_name) VALUES(1,'eval','eval')")

        cur.execute("SELECT code,start_date,end_date,days FROM periods ORDER BY start_date")
        periods = cur.fetchall()
        conn.executemany("INSERT INTO periods(code,start_date,end_date,days) VALUES(?,?,?,?)",
                         [(str(c), str(s), str(e), int(d)) for c, s, e, d in periods])
        conn.commit()

        # Server-side cursor: never load 3.58M rows into Python memory.
        fcur = pg.cursor(name="real_flows")
        fcur.itersize = 20000
        fcur.execute("""
            SELECT id, store_id, biz_date, biz_month, biz_period, biz_type,
                   biz_desc, order_no, income, expense, net, is_transfer,
                   flow_hash, batch_id, uploaded_by
            FROM flows ORDER BY id
        """)
        batch = []
        rows = 0
        t0 = time.time()
        while True:
            chunk = fcur.fetchmany(20000)
            if not chunk:
                break
            for r in chunk:
                rid, sid, date, month, period, typ, desc, order_no, inc, exp, net, transfer, flow_hash, batch_id, uploaded_by = r
                sid = int(sid)
                safe_order = "" if not order_no else "ORD-" + h(str(order_no))[:14]
                safe_hash = h(f"{sid}|{date}|{period}|{typ}|{inc}|{exp}|{safe_order}")
                batch.append((
                    sid, str(date), str(month), str(period), str(typ), desc or "",
                    safe_order, float(inc or 0), float(exp or 0), float(net or 0),
                    1 if transfer else 0, safe_hash, int(batch_id or 0), "eval",
                ))
                rows += 1
            conn.executemany(
                "INSERT INTO flows(store_id,date,month,period,type,desc,order_no,income,expense,net,is_transfer,hash,batch_id,uploaded_by) "
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)", batch)
            batch.clear()
            if rows % 200000 == 0:
                print(f"[real-eval] flows={rows:,} {time.time()-t0:.0f}s", flush=True)
        fcur.close()
        conn.commit()
        return {"stores": len(stores), "periods": len(periods), "flows": rows}
    finally:
        pg.close()


def build_metrics(conn: sqlite3.Connection) -> None:
    # Reuse the same view definitions as the app, then materialise the period
    # metric table for eval speed. This does not change production views.
    sql = (ROOT / "schema_semantic.sql").read_text(encoding="utf-8")
    conn.executescript(sql)
    conn.execute("DROP VIEW IF EXISTS v_store_period_metric")
    conn.executescript("""
        CREATE TABLE v_store_period_metric AS
        SELECT
          t.store_id, t.store_name, t.period, t.period AS period_full,
          t.days, t.gmv, t.orders, t.refund, t.net, t.income, t.expense,
          t.service_fee, t.other_expense, t.transfer_net, t.transfer_count,
          CASE WHEN t.gmv > 0 THEN t.refund / t.gmv ELSE 0 END AS refund_rate,
          CASE WHEN t.gmv > 0 THEN t.net / t.gmv ELSE 0 END AS net_rate,
          CASE WHEN t.orders > 0 THEN t.gmv / t.orders ELSE 0 END AS aov
        FROM (
          SELECT store_id, store_name, period,
            COUNT(DISTINCT CASE WHEN is_transfer=0 THEN date END) AS days,
            COALESCE(SUM(CASE WHEN is_transfer=0 AND type='交易收入' THEN income ELSE 0 END),0) gmv,
            COALESCE(SUM(CASE WHEN is_transfer=0 AND type='交易收入' THEN 1 ELSE 0 END),0) orders,
            COALESCE(SUM(CASE WHEN is_transfer=0 AND type='退款' THEN ABS(expense) ELSE 0 END),0) refund,
            COALESCE(SUM(CASE WHEN is_transfer=0 THEN net ELSE 0 END),0) net,
            COALESCE(SUM(CASE WHEN is_transfer=0 THEN income ELSE 0 END),0) income,
            COALESCE(SUM(CASE WHEN is_transfer=0 THEN ABS(expense) ELSE 0 END),0) expense,
            COALESCE(SUM(CASE WHEN is_transfer=0 AND type='技术服务费' THEN ABS(expense) ELSE 0 END),0) service_fee,
            COALESCE(SUM(CASE WHEN is_transfer=0 AND type NOT IN ('退款','技术服务费') THEN ABS(expense) ELSE 0 END),0) other_expense,
            COALESCE(SUM(CASE WHEN is_transfer=1 THEN net ELSE 0 END),0) transfer_net,
            COALESCE(SUM(CASE WHEN is_transfer=1 THEN 1 ELSE 0 END),0) transfer_count
          FROM v_flow_fact GROUP BY store_id, store_name, period
        ) t;
        CREATE INDEX idx_vspm_period ON v_store_period_metric(period);
        CREATE INDEX idx_vspm_store_period ON v_store_period_metric(store_id, period);
        CREATE INDEX idx_eval_flows_period ON flows(period);
        CREATE INDEX idx_eval_flows_store_period ON flows(store_id, period);
        CREATE INDEX idx_eval_flows_date ON flows(date);
    """)
    conn.commit()


def pct(p: Path) -> None:
    print(f"[real-eval] built {p} ({p.stat().st_size/1024/1024:.0f} MB)")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT / "data" / "real_131.db"))
    ap.add_argument("--source", default=os.getenv("REAL_EVAL_SOURCE", DEFAULT_SOURCE))
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()
    out = Path(args.out)
    if out.exists() and not args.force:
        raise SystemExit(f"{out} exists; add --force")
    out.parent.mkdir(parents=True, exist_ok=True)
    t0 = time.time()
    conn = sqlite3.connect(str(out))
    try:
        conn.execute("PRAGMA journal_mode=OFF")
        conn.execute("PRAGMA synchronous=OFF")
        create_schema(conn)
        stats = copy_source(conn, args.source)
        print("[real-eval] copied", stats, f"{time.time()-t0:.0f}s", flush=True)
        build_metrics(conn)
        conn.commit()
        print("[real-eval] metrics built", f"{time.time()-t0:.0f}s")
    finally:
        conn.close()
    pct(out)


if __name__ == "__main__":
    main()

