"""
RepoInsight - Week 1, Day 3
Ownership per file = each person's share of the commits that touched the file.

People are identified by merging identities: two commits belong to the same person if
they share an email OR the same author name (same person often has several emails and
several spellings of their name). GitHub "noreply" emails like
123+alice@users.noreply.github.com are merged with alice@users.noreply.github.com.
Bot accounts are excluded.

Usage:
    python ownership.py <commits.csv> [<ownership_out.csv>]
"""
import csv
import re
import sys
from collections import Counter, defaultdict

NOREPLY = re.compile(r"^\d+\+(.+@users\.noreply\.github\.com)$")
BOT_HINTS = ("[bot]", "dependabot", "pre-commit-ci", "github-actions")
MIN_COMMITS = 20   # only call a file "single-owner" if it has enough history
SINGLE_OWNER = 0.80


def person_id(email: str) -> str:
    e = email.strip().lower()
    m = NOREPLY.match(e)
    return m.group(1) if m else e


def is_bot(name: str, email: str) -> bool:
    s = f"{name} {email}".lower()
    return any(h in s for h in BOT_HINTS)


def load(commits_csv):
    with open(commits_csv, newline="", encoding="utf-8") as f:
        rows = list(csv.DictReader(f))

    # union-find over "name:..." and "email:..." keys
    parent = {}

    def find(x):
        parent.setdefault(x, x)
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    bot_commits, all_commits = set(), set()
    for r in rows:
        all_commits.add(r["commit"])
        if is_bot(r["author"], r["email"]):
            bot_commits.add(r["commit"])
            continue
        a = "name:" + r["author"].strip().lower()
        b = "email:" + person_id(r["email"])
        parent[find(a)] = find(b)

    file_commits = defaultdict(dict)      # file -> {commit -> person}
    names = defaultdict(Counter)          # person -> display-name counts
    for r in rows:
        if r["commit"] in bot_commits:
            continue
        p = find("email:" + person_id(r["email"]))
        names[p][r["author"]] += 1
        file_commits[r["file"]][r["commit"]] = p
    return file_commits, names, len(all_commits), len(bot_commits)


def ownership(file_commits, names):
    rows = []
    for path, cm in file_commits.items():
        counts = Counter(cm.values())
        total = sum(counts.values())
        (top, top_n), *rest = counts.most_common()
        second_n = rest[0][1] if rest else 0
        rows.append({
            "file": path,
            "commits": total,
            "authors": len(counts),
            "top_owner": names[top].most_common(1)[0][0],
            "top_owner_id": top,
            "top_share": round(top_n / total, 3),
            "second_share": round(second_n / total, 3),
            "single_owner": int(total >= MIN_COMMITS and top_n / total >= SINGLE_OWNER),
        })
    return rows


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit("Usage: python ownership.py <commits.csv> [<ownership_out.csv>]")
    fc, names, n_commits, n_bot = load(sys.argv[1])
    rows = ownership(fc, names)
    print(f"people (identities merged, bots excluded): {len(names)}")
    print(f"bot commits excluded: {n_bot} of {n_commits}")
    print(f"files: {len(rows)}")

    print("\nOwnership of the 10 most-changed files:")
    for r in sorted(rows, key=lambda r: -r["commits"])[:10]:
        print(f"{r['commits']:5} commits  {r['authors']:3} authors  "
              f"{r['top_owner'][:22]:22} {r['top_share']*100:5.1f}%  {r['file']}")

    single = sorted((r for r in rows if r["single_owner"]), key=lambda r: -r["commits"])
    big = [r for r in rows if r["commits"] >= MIN_COMMITS]
    print(f"\nSingle-owner files (>= {MIN_COMMITS} commits, one person >= {int(SINGLE_OWNER*100)}%): "
          f"{len(single)} of {len(big)} files with enough history")
    for r in single[:10]:
        print(f"{r['commits']:5} commits  {r['top_owner'][:22]:22} {r['top_share']*100:5.1f}%  {r['file']}")

    if len(sys.argv) == 3:
        with open(sys.argv[2], "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
            w.writeheader()
            w.writerows(sorted(rows, key=lambda r: -r["commits"]))
        print(f"\nsaved {sys.argv[2]}")