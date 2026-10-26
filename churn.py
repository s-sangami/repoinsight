"""
RepoInsight - Week 1, Day 2
Churn per file = number of distinct commits that touched the file.

Usage:
    python churn.py <commits.csv> [<churn_out.csv>]
"""
import csv
import sys
from collections import defaultdict


def churn(commits_csv: str):
    commits_per_file = defaultdict(set)
    with open(commits_csv, newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            commits_per_file[row["file"]].add(row["commit"])
    ranked = sorted(((len(c), p) for p, c in commits_per_file.items()), reverse=True)
    return ranked


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit("Usage: python churn.py <commits.csv> [<churn_out.csv>]")
    ranked = churn(sys.argv[1])
    print(f"files seen: {len(ranked)}")
    print("\nTop 10 most-changed files:")
    for n, path in ranked[:10]:
        print(f"{n:5}  {path}")
    if len(sys.argv) == 3:
        with open(sys.argv[2], "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["file", "churn"])
            for n, path in ranked:
                w.writerow([path, n])
        print(f"\nsaved {sys.argv[2]}")