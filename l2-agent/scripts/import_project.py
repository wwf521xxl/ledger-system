"""Import a project JSON into the L2 SQLite database."""
import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from app.db import import_project  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--project", required=True)
    ap.add_argument("--db", default=str(ROOT / "data" / "accounting.db"))
    args = ap.parse_args()
    report = import_project(args.project, args.db)
    print("imported:", report)


if __name__ == "__main__":
    main()
