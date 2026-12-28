"""Recompute the two shared five-hour totals from the original reports."""
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "qa"))
from verify_runs import verify_phases

if __name__ == "__main__":
    verify_phases(HERE, ("audit", "optimized"), 5 * 3600 * 1000 // 3, "shared-")
