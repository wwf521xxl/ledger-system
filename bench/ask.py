"""Ask one question against a benchmark DB (debug/demo helper)."""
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
    ap.add_argument("--q", required=True)
    ap.add_argument("--mode", choices=["rule", "llm"], default="rule")
    args = ap.parse_args()
    os.environ["L2_DB"] = str(Path(args.db).resolve())
    if args.mode == "rule":
        os.environ["L2_FORCE_RULE"] = "1"
    else:
        os.environ.pop("L2_FORCE_RULE", None)

    from app.agent import answer  # noqa: E402

    result = answer(args.q)
    print(json.dumps({
        "question": result["question"],
        "status": result["status"],
        "answer": result["answer"],
        "coverage": result.get("coverage"),
        "evidence": result.get("evidence"),
        "related_stores": result.get("related_stores"),
        "trace": [{"tool": t.get("tool"), "args": t.get("args"),
                   "latency_ms": t.get("latency_ms"), "error": t.get("error")}
                  for t in result.get("trace") or []],
        "validation": result.get("validation"),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
