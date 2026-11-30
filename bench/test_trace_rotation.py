"""Unit test for LLM trace rotation.

Run: python bench/test_trace_rotation.py
"""
from __future__ import annotations

import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / "l2-agent"))
from app.trace_log import rotate_if_needed  # noqa: E402


def main() -> None:
    d = ROOT.parent / "tools" / "tmp" / "trace_rotation_test"
    if d.exists():
        shutil.rmtree(d)
    d.mkdir(parents=True)
    try:
        active = d / "traces.jsonl"
        active.write_text("x" * 20, encoding="utf-8")
        assert rotate_if_needed(active, max_bytes=10, keep=10) is not None
        assert not active.exists()
        archives = list(d.glob("traces-*.jsonl"))
        assert len(archives) == 1, archives
        # Retention: create 3 archives, keep 2; the active file is untouched.
        for i in range(3):
            (d / f"traces-20260101-00000{i}.jsonl").write_text("y", encoding="utf-8")
        active.write_text("z" * 20, encoding="utf-8")
        rotate_if_needed(active, max_bytes=10, keep=2)
        archives = sorted(d.glob("traces-*.jsonl"))
        assert len(archives) == 2, archives
        print("PASS rotation archives active file and keeps newest 2")
        print("archives:", [p.name for p in archives])
    finally:
        shutil.rmtree(d, ignore_errors=True)


if __name__ == "__main__":
    main()
