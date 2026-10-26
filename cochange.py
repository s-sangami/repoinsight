"""
RepoInsight - Week 1, Day 4
Co-change pairs = files that are changed together in the same commit.

For every pair of files (A, B):
    co_commits   commits that changed both
    jaccard      co / (commits_A + commits_B - co)      0..1, symmetric
    conf_a_to_b  co / commits_A    "when A changes, how often does B change too"
    conf_b_to_a  co / commits_B

Rules (to keep the signal honest):
  * commits touching more than --max-files files are skipped (bulk renames,
    formatting sweeps and license updates create fake pairs)
  * by default only source-code files are paired (docs, changelogs, configs and
    lockfiles co-change with almost everything). Use --all-files to include them
  * pairs with fewer than --min-support co-commits are dropped (too noisy)

Usage:
    python cochange.py <commits.csv> [<pairs_out.csv>] [--max-files 30]
                       [--min-support 5] [--all-files]
"""
import argparse
import csv
import os
from collections import Counter, defaultdict
from itertools import combinations

CODE_EXT = {
    ".py", ".js", ".jsx", ".ts", ".tsx", ".java", ".kt", ".go", ".rb", ".rs",
    ".c", ".cc", ".cpp", ".h", ".hpp", ".cs", ".php", ".swift", ".scala",
}


def is_code(path: str) -> bool:
    return os.path.splitext(path)[1].lower() in CODE_EXT


def analyse(commits_csv, max_files, min_support, all_files):
    files_by_commit = defaultdict(set)
    with open(commits_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            files_by_commit[r["commit"]].add(r["file"])

    commit_count = Counter()
    pair_count = Counter()
    skipped_big = 0
    used = 0
    for files in files_by_commit.values():
        if len(files) > max_files:          # size is measured on ALL files in the commit
            skipped_big += 1
            continue
        kept = sorted(files if all_files else (p for p in files if is_code(p)))
        if not kept:
            continue
        used += 1
        for p in kept:
            commit_count[p] += 1
        for a, b in combinations(kept, 2):
            pair_count[(a, b)] += 1

    rows = []
    for (a, b), co in pair_count.items():
        if co < min_support:
            continue
        ca, cb = commit_count[a], commit_count[b]
        rows.append({
            "file_a": a,
            "file_b": b,
            "co_commits": co,
            "commits_a": ca,
            "commits_b": cb,
            "jaccard": round(co / (ca + cb - co), 3),
            "conf_a_to_b": round(co / ca, 3),
            "conf_b_to_a": round(co / cb, 3),
            "same_dir": int(os.path.dirname(a) == os.path.dirname(b)),
        })
    rows.sort(key=lambda r: (-r["co_commits"], -r["jaccard"]))
    return rows, len(files_by_commit), used, skipped_big


def show(title, rows, n=10):
    print(f"\n{title}")
    if not rows:
        print("  (none)")
    for r in rows[:n]:
        print(f"{r['co_commits']:5} together  J={r['jaccard']:.2f}  "
              f"{r['file_a']}  <->  {r['file_b']}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("commits_csv")
    ap.add_argument("out_csv", nargs="?")
    ap.add_argument("--max-files", type=int, default=30)
    ap.add_argument("--min-support", type=int, default=5)
    ap.add_argument("--all-files", action="store_true")
    a = ap.parse_args()

    rows, total, used, skipped = analyse(a.commits_csv, a.max_files, a.min_support, a.all_files)
    print(f"commits in CSV: {total}")
    print(f"skipped (more than {a.max_files} files): {skipped}")
    print(f"commits used: {used}")
    print(f"pairs with >= {a.min_support} co-commits: {len(rows)}")

    show("Top 10 pairs by number of co-changes:", rows)
    show("Top 10 cross-directory pairs (possible hidden coupling):",
         [r for r in rows if not r["same_dir"]])

    if a.out_csv:
        with open(a.out_csv, "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
            w.writeheader()
            w.writerows(rows)
        print(f"\nsaved {a.out_csv}")