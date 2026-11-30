"""Database access: PostgreSQL (L2_DB_URL) or SQLite fallback."""
import json
import os
import re
import sqlite3
import sys
from pathlib import Path

from .periods import period_of_date, period_range

ROOT = Path(__file__).resolve().parent.parent
PROJECT_ROOT = ROOT.parent
# 项目内自带的 psycopg2（不要污染系统 Python）
sys.path.insert(0, str(PROJECT_ROOT / "tools" / "pydeps"))

DB_PATH = Path(os.getenv("L2_DB", str(ROOT / "data" / "accounting.db")))
L2_DB_URL = os.getenv("L2_DB_URL", "").strip()
USING_PG = L2_DB_URL.startswith(("postgres://", "postgresql://"))

TRANSFER_TYPES = {"提现", "转账", "保证金", "充值", "资金划转"}


def is_transfer(t, d=""):
    t = str(t or "")
    d = str(d or "")
    return t in TRANSFER_TYPES or any(k in (t + d) for k in ("提现", "转账", "保证金", "充值"))


class _PgCursor:
    def __init__(self, cur):
        self._cur = cur

    def fetchone(self):
        return self._cur.fetchone()

    def fetchall(self):
        return self._cur.fetchall()

    def __iter__(self):
        return iter(self._cur)

    @property
    def rowcount(self):
        return self._cur.rowcount


class PgConnection:
    """Thin sqlite3-like adapter so tools.py keeps using ? placeholders."""

    def __init__(self):
        import psycopg2
        import psycopg2.extras
        self._psycopg2 = psycopg2
        self._real = psycopg2.extras.RealDictCursor
        self._conn = psycopg2.connect(L2_DB_URL)
        self._conn.autocommit = True

    @staticmethod
    def _translate(sql):
        # L2 的 period 参数是 2026-10-P3；Java 旧数据/新数据可能存 P3 或完整值。
        def period_pred(m):
            # PostgreSQL 生成列 period_full，已建索引。
            return "period_full = ?"
        sql = re.sub(r"(?<![\w.])([a-zA-Z_]\w*\.)?period\s*=\s*\?", period_pred, sql)
        # Java 表字段名是 biz_*，L2 的 SQL 仍用 SQLite 的短字段名。
        sql = re.sub(r"\bdate\b", "biz_date", sql)
        sql = re.sub(r"\bmonth\b", "biz_month", sql)
        sql = re.sub(r"\btype\b", "biz_type", sql)
        sql = re.sub(r"\bdesc\b", "biz_desc", sql)
        sql = sql.replace("?", "%s")
        sql = re.sub(r"\bis_transfer\s*=\s*0\b", "is_transfer = FALSE", sql)
        sql = re.sub(r"\bis_transfer\s*=\s*1\b", "is_transfer = TRUE", sql)
        return sql

    def execute(self, sql, params=()):
        cur = self._conn.cursor(cursor_factory=self._real)
        cur.execute(self._translate(sql), params)
        return _PgCursor(cur)

    def executescript(self, script):
        # PostgreSQL 生产库不让 L2 建表；schema 由 Java/Flyway 管理。
        return None

    def commit(self):
        return None

    def close(self):
        self._conn.close()

    def cursor(self):
        return self._conn.cursor(cursor_factory=self._real)


def connect(path=None):
    if USING_PG and path is None:
        return PgConnection()
    p = Path(path or DB_PATH)
    p.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(p), check_same_thread=False)
    conn.row_factory = sqlite3.Row
    return conn


def init_db(conn):
    if USING_PG and isinstance(conn, PgConnection):
        return
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS stores (
          id INTEGER PRIMARY KEY,
          name TEXT UNIQUE NOT NULL
        );
        CREATE TABLE IF NOT EXISTS flows (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          store_id INTEGER NOT NULL,
          date TEXT NOT NULL,
          month TEXT NOT NULL,
          period TEXT NOT NULL,
          type TEXT NOT NULL,
          desc TEXT,
          income REAL DEFAULT 0,
          expense REAL DEFAULT 0,
          net REAL DEFAULT 0,
          is_transfer INTEGER DEFAULT 0,
          hash TEXT,
          order_no TEXT,
          batch_id INTEGER DEFAULT 0,
          uploaded_by TEXT DEFAULT '',
          UNIQUE(store_id, hash)
        );
        CREATE INDEX IF NOT EXISTS idx_flows_period ON flows(period);
        CREATE INDEX IF NOT EXISTS idx_flows_store_period ON flows(store_id, period);
        CREATE TABLE IF NOT EXISTS periods (
          code TEXT PRIMARY KEY,
          start_date TEXT,
          end_date TEXT,
          days INTEGER
        );
        CREATE TABLE IF NOT EXISTS traces (
          id TEXT PRIMARY KEY,
          question TEXT,
          steps_json TEXT,
          answer TEXT,
          coverage_json TEXT,
          status TEXT,
          latency_ms INTEGER,
          tokens_in INTEGER DEFAULT 0,
          tokens_out INTEGER DEFAULT 0,
          cost REAL DEFAULT 0,
          created_at TEXT
        );
        """
    )
    # Older local DBs predate the order_no/batch_id columns; add them in place.
    flow_cols = {r[1] for r in conn.execute("PRAGMA table_info(flows)")}
    for col, ddl in (("order_no", "order_no TEXT"),
                     ("batch_id", "batch_id INTEGER DEFAULT 0"),
                     ("uploaded_by", "uploaded_by TEXT DEFAULT ''")):
        if col not in flow_cols:
            conn.execute(f"ALTER TABLE flows ADD COLUMN {ddl}")
    # Semantic views are part of the local schema; production uses db/semantic_layer.sql.
    # Evaluation DBs may materialise v_store_period_metric as a table; don't DROP it.
    views = Path(__file__).with_name("semantic_views.sql")
    if views.exists():
        obj = conn.execute(
            "SELECT type FROM sqlite_master WHERE name='v_store_period_metric'"
        ).fetchone()
        if obj is None or obj[0] == "view":
            conn.executescript(views.read_text(encoding="utf-8"))
        else:
            # Evaluation DB: period metric is materialised as a table. Ensure the
            # fact view still exists without touching the table.
            fact = conn.execute(
                "SELECT type FROM sqlite_master WHERE name='v_flow_fact'"
            ).fetchone()
            if fact is None:
                text = views.read_text(encoding="utf-8")
                start = text.index("CREATE VIEW v_flow_fact")
                end = text.index("CREATE VIEW v_store_period_metric")
                conn.executescript(text[start:end])
    conn.commit()


def import_project(project_path, db_path=None):
    data = json.loads(Path(project_path).read_text(encoding="utf-8"))
    stores = data.get("stores") or []
    flows = data.get("flows") or []
    if not stores or not flows:
        raise ValueError("项目里没有店铺或流水")

    # 这个函数只用于本地 SQLite 开发/演示，生产 PG 不走这里。
    p = Path(db_path or DB_PATH)
    p.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(p), check_same_thread=False)
    conn.row_factory = sqlite3.Row
    init_db(conn)
    conn.execute("DELETE FROM flows")
    conn.execute("DELETE FROM stores")
    conn.execute("DELETE FROM periods")
    conn.commit()

    name_to_id = {}
    for s in stores:
        sid = int(s.get("id"))
        name = str(s.get("name") or "").strip()
        if not name:
            continue
        conn.execute("INSERT OR REPLACE INTO stores(id,name) VALUES(?,?)", (sid, name))
        name_to_id[sid] = name

    period_set = set()
    inserted = 0
    for f in flows:
        date = str(f.get("date") or "")[:10]
        if not date:
            continue
        sid = int(f.get("storeId"))
        if sid not in name_to_id:
            continue
        month = date[:7]
        period, _ = period_of_date(date)
        period_set.add(period)
        h = str(f.get("hash") or f"{sid}|{date}|{f.get('type')}|{f.get('income')}|{f.get('expense')}")
        cur = conn.execute(
            """INSERT OR IGNORE INTO flows
               (store_id,date,month,period,type,desc,income,expense,net,is_transfer,hash)
               VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
            (
                sid, date, month, period, str(f.get("type") or "其他"), str(f.get("desc") or ""),
                float(f.get("income") or 0), float(f.get("expense") or 0), float(f.get("net") or 0),
                1 if is_transfer(f.get("type"), f.get("desc")) else 0, h,
            ),
        )
        inserted += cur.rowcount

    for code in period_set:
        start, end, days = period_range(code)
        conn.execute(
            "INSERT OR REPLACE INTO periods(code,start_date,end_date,days) VALUES(?,?,?,?)",
            (code, start, end, days),
        )

    conn.commit()
    total = conn.execute("SELECT COUNT(*) c FROM flows").fetchone()["c"]
    store_count = conn.execute("SELECT COUNT(*) c FROM stores").fetchone()["c"]
    conn.close()
    return {"inserted": inserted, "flows": total, "stores": store_count, "periods": sorted(period_set)}
