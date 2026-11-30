"""Create a human-review sheet for the real 131-store questions.

The sheet intentionally leaves independent_expected / reviewed_by / status blank:
an AI-generated expected value must not be presented as a human label.
"""
from __future__ import annotations

import argparse
import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--questions", default=str(ROOT / "data" / "real_131.questions.jsonl"))
    ap.add_argument("--out", default=str(ROOT / "data" / "real_131.labels.csv"))
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()
    qpath, out = Path(args.questions), Path(args.out)
    if out.exists() and not args.force:
        raise SystemExit(f"{out} exists; use --force")
    questions = [json.loads(line) for line in qpath.read_text(encoding="utf-8").splitlines() if line.strip()]
    fields = ["id", "type", "question", "current_expected", "independent_expected",
              "reviewed_by", "review_status", "note"]
    with out.open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for q in questions:
            w.writerow({
                "id": q["id"],
                "type": q["type"],
                "question": q["q"],
                "current_expected": json.dumps({
                    "numbers": q.get("expected_numbers"),
                    "store": q.get("expected_store"),
                    "keywords": q.get("expect_keywords"),
                    "coverage": q.get("expect_coverage"),
                    "refusal": q.get("expect_refusal"),
                    "clarify": q.get("expect_clarify"),
                }, ensure_ascii=False),
                "independent_expected": "",
                "reviewed_by": "",
                "review_status": "pending",
                "note": "",
            })
    print(f"wrote {out} rows={len(questions)}")
    print("A human must fill independent_expected/reviewed_by/review_status=approved.")


if __name__ == "__main__":
    main()
