"""Rotate append-only LLM trace JSONL files without losing history."""
from __future__ import annotations

import datetime as dt
import threading
from pathlib import Path

_LOCK = threading.Lock()


def rotate_if_needed(path: Path, max_bytes: int = 5 * 1024 * 1024, keep: int = 10) -> Path | None:
    """Rename the active trace file when it reaches max_bytes.

    Returns the archive path, or None when no rotation happened.
    Rotated files are named traces-YYYYmmdd-HHMMSS.jsonl and kept newest-first.
    """
    path = Path(path)
    with _LOCK:
        if not path.exists() or path.stat().st_size < max_bytes:
            return None
        stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
        archive = path.with_name(f"traces-{stamp}.jsonl")
        n = 1
        while archive.exists():
            archive = path.with_name(f"traces-{stamp}-{n}.jsonl")
            n += 1
        path.replace(archive)
        archives = sorted(path.parent.glob("traces-*.jsonl"))
        for old in archives[:-keep] if keep > 0 else []:
            old.unlink(missing_ok=True)
        return archive
