"""Run the 131-store benchmark against the L2 agent.

Examples:
    python bench/run_bench.py --db bench/data/bench_smoke.db --mode rule --limit 10
    python bench/run_bench.py --db bench/data/bench_131.db --mode rule --repeat 1
    python bench/run_bench.py --db bench/data/bench_131.db --mode llm --limit 20
"""
from __future__ import annotations

import argparse
import csv
import json
import os
import sqlite3
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PROJECT = ROOT.parent
sys.path.insert(0, str(PROJECT / "l2-agent"))
sys.path.insert(0, str(ROOT))

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

from scoring import load_jsonl, score_result, summarize, write_report  # noqa: E402


def db_meta(db_path: Path, phase: int) -> dict:
    conn = sqlite3.connect(str(db_path))
    try:
        def one(sql, default=0):
            try:
                row = conn.execute(sql).fetchone()
                return row[0] if row else default
            except Exception:
                return default

        meta = {
            "db": str(db_path),
            "stores": one("SELECT COUNT(*) FROM stores"),
            "months": one("SELECT COUNT(DISTINCT month) FROM flows"),
            "periods": one("SELECT COUNT(*) FROM periods"),
            "flows": one("SELECT COUNT(*) FROM flows"),
            "anomalies": one("SELECT COUNT(*) FROM gt_anomalies"),
            "questions": one("SELECT COUNT(*) FROM gt_meta WHERE key='questions'"),
        }
        if meta["questions"] in (0, None):
            meta_path = db_path.with_suffix(".meta.json")
            if meta_path.exists():
                try:
                    extra = json.loads(meta_path.read_text(encoding="utf-8"))
                    meta.update({k: v for k, v in extra.items() if k not in ("source",)})
                except Exception:
                    pass
        raw = None
        try:
            raw = conn.execute("SELECT value FROM gt_meta WHERE key='injected'").fetchone()
        except Exception:
            raw = None
        if raw:
            meta["injected"] = json.loads(raw[0])
        return meta
    finally:
        conn.close()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default=str(ROOT / "data" / "bench_smoke.db"))
    ap.add_argument("--questions", default="")
    ap.add_argument("--mode", choices=["auto", "rule", "llm"], default="rule")
    ap.add_argument("--repeat", type=int, default=1)
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--phase", type=int, choices=[1, 3], default=1)
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    db = Path(args.db).resolve()
    if not db.exists():
        raise SystemExit(f"benchmark DB 不存在：{db}（先跑 gen_bench.py）")
    qfile = Path(args.questions) if args.questions else db.with_suffix(".questions.jsonl")
    if not qfile.exists():
        raise SystemExit(f"题目文件不存在：{qfile}")

    # The agent reads L2_DB at import time; set it before importing app.agent.
    os.environ["L2_DB"] = str(db)
    if args.mode == "rule":
        os.environ["L2_FORCE_RULE"] = "1"
    elif args.mode == "llm":
        os.environ.pop("L2_FORCE_RULE", None)

    from app.agent import API_KEY, answer  # noqa: E402

    if args.mode == "llm" and not API_KEY:
        print("没有加载到 DEEPSEEK_API_KEY，无法运行 llm 模式")
        raise SystemExit(2)

    questions = load_jsonl(qfile)
    questions = [q for q in questions if q.get("phase", 1) <= args.phase]
    if args.limit and args.limit > 0:
        questions = questions[:args.limit]

    out = Path(args.out) if args.out else ROOT / "reports" / f"bench_{args.mode}_phase{args.phase}.jsonl"
    out.parent.mkdir(parents=True, exist_ok=True)

    rows: list[dict] = []
    t_start = time.time()
    for run_idx in range(1, max(1, args.repeat) + 1):
        for q in questions:
            t0 = time.time()
            try:
                result = answer(q["q"])
            except Exception as e:  # keep the benchmark running even if one case explodes
                result = {
                    "answer": f"runner error: {type(e).__name__}: {e}",
                    "trace": [], "coverage": {}, "validation": {"passed": False},
                    "status": "runner_error", "mode": args.mode, "latency_ms": 0,
                    "tokens_in": 0, "tokens_out": 0, "cost": 0,
                }
            row = score_result(result, q)
            row["run"] = run_idx
            row["wall_ms"] = int((time.time() - t0) * 1000)
            rows.append(row)
            print(
                f"[{run_idx}/{args.repeat}] #{row['id']:03d} {row['type']:<11} {row['status']:<20} "
                f"{'PASS' if row['passed'] else 'FAIL':<4} {row['latency_ms']:>5}ms "
                f"tools={','.join(row['tools']) or '-'}"
                + (f" reasons={','.join(row['reasons'])}" if row['reasons'] else ""),
                flush=True,
            )

    with out.open("w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")

    flat = []
    for r in rows:
        flat.append({k: (json.dumps(v, ensure_ascii=False) if isinstance(v, (dict, list)) else v)
                     for k, v in r.items()})
    with out.with_suffix(".csv").open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(flat[0].keys()))
        w.writeheader()
        w.writerows(flat)

    meta = db_meta(db, args.phase)
    meta["elapsed_s"] = round(time.time() - t_start, 1)
    write_report(rows, out.with_suffix(".md"), db_meta=meta, mode=args.mode, phase=args.phase)

    s = summarize(rows)
    print(
        f"\npassed {s['passed']}/{s['n']} ({s['pass_rate']:.1%}), "
        f"Wilson [{s['wilson_lo']:.1%}, {s['wilson_hi']:.1%}], "
        f"tool {s['tool']:.1%}, numbers {s['numbers']:.1%}, coverage {s['coverage']:.1%}, "
        f"p95 {s['p95']:.0f}ms, cost ¥{s['cost']:.4f}"
    )
    print("jsonl:", out)
    print("md:   ", out.with_suffix(".md"))


if __name__ == "__main__":
    main()
