"""Add synthetic upload_files to an existing benchmark DB (for lineage demos)."""
from __future__ import annotations

import sqlite3
import sys
from pathlib import Path

if __name__ == "__main__":
    db = Path(sys.argv[1] if len(sys.argv) > 1 else "bench/data/bench_131.db")
    conn = sqlite3.connect(str(db))
    try:
        if conn.execute("SELECT COUNT(*) FROM upload_files").fetchone()[0] == 0:
            rows = conn.execute("SELECT id, store_id, biz_month FROM upload_batches").fetchall()
            conn.executemany(
                "INSERT INTO upload_files(batch_id,filename,size,sha256) VALUES(?,?,?,?)",
                [(bid, f"pdd-bill-{sid}-{month}.csv", 1024 + bid * 7, f"bench-sha-{bid:04d}")
                 for bid, sid, month in rows],
            )
            conn.commit()
        print({"db": str(db), "files": conn.execute("SELECT COUNT(*) FROM upload_files").fetchone()[0]})
    finally:
        conn.close()
