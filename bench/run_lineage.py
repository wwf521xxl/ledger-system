"""Print the lineage graph for one store/month."""
from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default=str(ROOT / "data" / "bench_131.db"))
    ap.add_argument("--pg", action="store_true")
    ap.add_argument("--store-id", type=int, required=True)
    ap.add_argument("--month", required=True)
    args = ap.parse_args()

    if args.pg:
        url = os.getenv("L2_DB_URL", "")
        if not url.startswith(("postgres://", "postgresql://")):
            raise SystemExit("--pg 需要设置 L2_DB_URL")
        os.environ["L2_DB_URL"] = url
    else:
        db = Path(args.db).resolve()
        os.environ["L2_DB"] = str(db)

    from app.db import connect  # noqa: E402
    from app.lineage import lineage  # noqa: E402

    conn = connect()
    try:
        result = lineage(conn, args.store_id, args.month)
    finally:
        conn.close()
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
