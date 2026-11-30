"""Validate that the real-data label sheet has been human-reviewed."""
from __future__ import annotations

import argparse
import csv
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--labels", default=str(ROOT / "data" / "real_131.labels.csv"))
    args = ap.parse_args()
    path = Path(args.labels)
    if not path.exists():
        raise SystemExit(f"label sheet missing: {path}")
    rows = list(csv.DictReader(path.open(encoding="utf-8-sig", newline="")))
    approved = [r for r in rows if r.get("review_status") == "approved"
                and r.get("reviewed_by", "").strip()
                and r.get("independent_expected", "").strip()]
    print(f"approved={len(approved)}/{len(rows)}")
    if len(approved) != len(rows):
        print("BLOCKED: human labeling is incomplete; do not call this a human-labeled benchmark")
        raise SystemExit(1)
    print("ALL LABELS APPROVED")


if __name__ == "__main__":
    main()
