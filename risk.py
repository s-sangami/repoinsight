"""
RepoInsight - Week 1, Day 5
First weighted risk score per file, from three signals:

  churn      how many commits touched the file               (capped at the 95th percentile)
  ownership  top owner's share of the commits, scaled down for files with little history
  coupling   how many other source files it regularly changes with

  risk = 100 * (W_CHURN*churn + W_OWNERSHIP*ownership + W_COUPLING*coupling)

Each signal is first scaled to 0..1 by dividing by the 95th-percentile value of the
files being scored (capped at 1), so one extreme file cannot flatten everything.

The weights below are PROVISIONAL. They are tuned against real bug data in Weeks 2 and 5-7.

Only source files are scored: tests, docs, changelogs, configs and vendored libraries are
left out.

--repo PATH   REQUIRED for sensible results. Git's rename records are used to join a file's
              history across moves (flask/app.py -> src/flask/app.py are ONE file), and
              files that no longer exist at HEAD are dropped.

--until DATE  scores using only commits BEFORE that date (needed for the validation split).

Usage:
    python risk.py <commits.csv> [<risk_out.csv>] [--repo repos/flask] [--until 2024-01-01]
"""
import argparse
import csv
import os
import subprocess
from collections import Counter, defaultdict
from itertools import combinations

from cochange import CODE_EXT
from ownership import is_bot, person_id

W_CHURN, W_OWNERSHIP, W_COUPLING = 0.4, 0.3, 0.3
MIN_COMMITS = 20      # ownership signal fades in for files with fewer commits than this
MAX_FILES = 30        # skip bulk commits
MIN_SUPPORT = 5       # co-changes needed to count two files as coupled
SKIP_DIRS = {"test", "tests", "testsuite", "testing_utils", "docs", "doc", "examples",
             "example", "packages", "vendor", "vendored", "third_party", "build", "dist"}


def in_scope(path: str) -> bool:
    parts = path.lower().split("/")
    base = parts[-1]
    if os.path.splitext(base)[1] not in CODE_EXT:
        return False
    if any(p in SKIP_DIRS for p in parts[:-1]):
        return False
    if base.startswith("test_") or base.endswith(("_test.py", "_tests.py")) or base == "conftest.py":
        return False
    return True


def head_files(repo: str) -> set:
    out = subprocess.run(["git", "-C", repo, "ls-tree", "-r", "--name-only", "-z", "HEAD"],
                         capture_output=True, text=True, check=True).stdout
    return {p for p in out.split("\0") if p}


def p95(values) -> float:
    v = sorted(values)
    return v[int(0.95 * (len(v) - 1))] if v else 1.0


def renames_by_commit(repo: str):
    """Commits oldest -> newest, and the renames (old, new) each one contains."""
    out = subprocess.run(
        ["git", "-C", repo, "log", "--reverse", "--no-merges", "-M", "--name-status", "--format=@@%H"],
        capture_output=True, text=True, check=True).stdout
    order, ren, cur = [], defaultdict(list), None
    for line in out.splitlines():
        if line.startswith("@@"):
            cur = line[2:]
            order.append(cur)
        elif line.startswith("R") and cur:
            parts = line.split("\t")
            if len(parts) == 3:
                ren[cur].append((parts[1], parts[2]))
    return order, ren


def lineage_labels(repo: str, commit_files):
    """Map (commit, path) -> the file's CURRENT path, following renames in time order."""
    order, ren = renames_by_commit(repo)
    cur, label, nxt, mapping = {}, {}, 0, {}
    for c in order:
        old_lid = {}
        for old, new in ren.get(c, []):
            lid = cur.pop(old, None)
            if lid is None:
                lid, nxt = nxt, nxt + 1
            old_lid[old] = lid
            cur[new] = lid
            label[lid] = new
        for p in commit_files.get(c, ()):
            if p in old_lid:
                lid = old_lid[p]
            else:
                lid = cur.get(p)
                if lid is None:
                    lid, nxt = nxt, nxt + 1
                    cur[p] = lid
                    label[lid] = p
            mapping[(c, p)] = lid
    return {k: label[v] for k, v in mapping.items()}


def score(commits_csv, repo=None, until=None):
    with open(commits_csv, newline="", encoding="utf-8") as f:
        all_rows = list(csv.DictReader(f))

    # commit size is measured on RAW paths (a bulk rename lists old + new path)
    raw_files = defaultdict(set)
    for r in all_rows:
        raw_files[r["commit"]].add(r["file"])
    raw_size = {c: len(fs) for c, fs in raw_files.items()}

    existing = head_files(repo) if repo else None
    if repo:
        label_of = lineage_labels(repo, raw_files)
        for r in all_rows:
            r["file"] = label_of.get((r["commit"], r["file"]), r["file"])

    rows = [r for r in all_rows if not until or r["timestamp_utc"][:10] < until]
    scope = {r["file"] for r in rows
             if in_scope(r["file"]) and (existing is None or r["file"] in existing)}

    # --- people: merge identities that share an email OR a name; bots excluded
    parent = {}

    def find(x):
        parent.setdefault(x, x)
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    for r in rows:
        if not is_bot(r["author"], r["email"]):
            parent[find("name:" + r["author"].strip().lower())] = find("email:" + person_id(r["email"]))

    # --- per-commit facts
    commit_files = defaultdict(set)       # files in the commit, as current paths
    commit_person = {}                    # commit -> person (non-bot only)
    names = defaultdict(Counter)
    for r in rows:
        commit_files[r["commit"]].add(r["file"])
        if not is_bot(r["author"], r["email"]):
            p = find("email:" + person_id(r["email"]))
            commit_person[r["commit"]] = p
            names[p][r["author"]] += 1

    # --- churn and ownership (per scored file)
    file_commits = defaultdict(set)
    for r in rows:
        if r["file"] in scope:
            file_commits[r["file"]].add(r["commit"])

    # --- coupling: partners per file, among scored files only
    pair = Counter()
    for c, files in commit_files.items():
        if raw_size[c] > MAX_FILES:
            continue
        kept = sorted(f for f in files if f in scope)
        for a, b in combinations(kept, 2):
            pair[(a, b)] += 1
    partners = Counter()
    for (a, b), n in pair.items():
        if n >= MIN_SUPPORT:
            partners[a] += 1
            partners[b] += 1

    churn = {f: len(c) for f, c in file_commits.items()}
    churn_cap = max(p95(churn.values()), 1)
    partner_cap = max(p95([partners[f] for f in scope]), 1)

    out = []
    for f, cs in file_commits.items():
        owners = Counter(commit_person[c] for c in cs if c in commit_person)
        n_owned = sum(owners.values())
        if n_owned:
            top, top_n = owners.most_common(1)[0]
            top_share, top_name = top_n / n_owned, names[top].most_common(1)[0][0]
        else:
            top_share, top_name = 0.0, "(bots only)"
        s_churn = min(1.0, churn[f] / churn_cap)
        s_own = top_share * min(1.0, n_owned / MIN_COMMITS)
        s_coup = min(1.0, partners[f] / partner_cap)
        out.append({
            "file": f,
            "risk": round(100 * (W_CHURN * s_churn + W_OWNERSHIP * s_own + W_COUPLING * s_coup), 1),
            "churn": churn[f],
            "top_owner": top_name,
            "top_share": round(top_share, 3),
            "partners": partners[f],
            "churn_score": round(s_churn, 3),
            "ownership_score": round(s_own, 3),
            "coupling_score": round(s_coup, 3),
        })
    out.sort(key=lambda r: (-r["risk"], r["file"]))
    return out, len(rows), len(scope)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("commits_csv")
    ap.add_argument("out_csv", nargs="?")
    ap.add_argument("--repo")
    ap.add_argument("--until")
    a = ap.parse_args()

    result, n_rows, n_scope = score(a.commits_csv, a.repo, a.until)
    print(f"weights: churn {W_CHURN}, ownership {W_OWNERSHIP}, coupling {W_COUPLING} (provisional)")
    print(f"history used: {'before ' + a.until if a.until else 'all'}  |  rows: {n_rows}  |  files scored: {n_scope}")
    print("\nTop 15 riskiest source files:")
    print(" risk  churn  partners  top owner (share)                 file")
    for r in result[:15]:
        owner = f"{r['top_owner'][:22]} ({r['top_share']*100:.0f}%)"
        print(f"{r['risk']:5.1f}  {r['churn']:5}  {r['partners']:8}  {owner:32}  {r['file']}")

    if a.out_csv:
        with open(a.out_csv, "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=list(result[0].keys()))
            w.writeheader()
            w.writerows(result)
        print(f"\nsaved {a.out_csv}")