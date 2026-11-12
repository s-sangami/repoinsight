"""
RepoInsight - Week 1, Day 5
First weighted risk score per file, from three signals:

  churn      how many commits touched the file               (capped at the 95th percentile)
  ownership  top owner's share of the commits, scaled down for files with little history
  coupling   how many other source files it regularly changes with

  risk = 100 * (W_CHURN*churn + W_OWNERSHIP*ownership + W_COUPLING*coupling)

Each signal is first scaled to 0..1 by dividing by the 95th-percentile value of the
files being scored (capped at 1), so one extreme file cannot flatten everything.

The weights, cap percentile, risk-level thresholds and reliability cutoff live in
config/weights.json (shared with the Spring Boot API). They are PROVISIONAL and are tuned
against real bug data in Weeks 2 and 5-7.

Only source files are scored: tests, docs, changelogs, configs and vendored libraries are
left out, using the "excluded" rules in config/weights.json.

--repo PATH   REQUIRED for sensible results. Git's rename records are used to join a file's
              history across moves (flask/app.py -> src/flask/app.py are ONE file), and
              files that no longer exist at HEAD are dropped.

--until DATE  scores using only commits BEFORE that date (needed for the validation split).

--exclude-dirs A,B   for this run only, also leave out files under these top-level folders
                     (e.g. testing,bench,scripts,extra). config/weights.json is not changed.

--json PATH   also writes the API-contract shape (meta + files, section 3.2 of docs/api-contract.md).

--frontend-json PATH   writes the frontend response shape (docs/api-contract.md, section 4);
                       --months N sets how many months of churnHistory it carries (default 12).

Usage:
    python risk.py <commits.csv> [<risk_out.csv>] [--repo repos/flask] [--until 2024-01-01]
                          [--exclude-dirs testing,bench] [--json files.json] [--frontend-json f.json] [--months 12]
"""
import argparse
import csv
import json
import os
import subprocess
import sys
from collections import Counter, defaultdict
from datetime import datetime, timezone
from itertools import combinations

from ownership import is_bot, person_id

sys.stdout.reconfigure(encoding="utf-8")   # non-ASCII names print on Windows consoles

CONFIG_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "config", "weights.json")
with open(CONFIG_PATH, encoding="utf-8") as _f:
    CONFIG = json.load(_f)
W_CHURN = CONFIG["weights"]["churn"]
W_OWNERSHIP = CONFIG["weights"]["ownership"]
W_COUPLING = CONFIG["weights"]["coupling"]
CAP_PERCENTILE = CONFIG["capPercentile"]
HIGH_RISK = CONFIG["riskLevels"]["high"]
MEDIUM_RISK = CONFIG["riskLevels"]["medium"]
MIN_RELIABLE_COMMITS = CONFIG["minCommitsForReliableScore"]
REASON_THRESHOLD = CONFIG["reasonThreshold"]
OWNERSHIP_REASON_SHARE = CONFIG["ownershipReasonShare"]
MAX_FILES_RETURNED = CONFIG["maxFilesReturned"]
MAX_OWNERS = 5        # owners list: top N people, the rest folded into "Others"
MAX_COCHANGED = 10    # frontend coChanged: strongest N partners
OWNERSHIP_FADE_IN = CONFIG["ownershipFadeInCommits"]
MAX_FILES_PER_COMMIT = CONFIG["maxFilesPerCommit"]
MIN_COCHANGE_SUPPORT = CONFIG["minCoChangeSupport"]
_EXCL = CONFIG["excluded"]
SOURCE_EXT = set(_EXCL["sourceExtensions"])
SKIP_DIRS = set(_EXCL["dirs"])
SKIP_PREFIXES = tuple(_EXCL["filePrefixes"])
SKIP_SUFFIXES = tuple(_EXCL["fileSuffixes"])
SKIP_NAMES = set(_EXCL["fileNames"])


def parse_dirs(value) -> frozenset:
    """'testing, bench/' -> {'testing', 'bench'}: top-level folder names, lower-cased."""
    return frozenset(d.strip().strip("/").lower() for d in (value or "").split(",") if d.strip().strip("/"))


def in_scope(path: str, exclude_dirs=frozenset()) -> bool:
    """exclude_dirs: extra top-level folders to leave out for this run only."""
    parts = path.lower().split("/")
    base = parts[-1]
    if exclude_dirs and len(parts) > 1 and parts[0] in exclude_dirs:
        return False
    if os.path.splitext(base)[1] not in SOURCE_EXT:
        return False
    if any(p in SKIP_DIRS for p in parts[:-1]):
        return False
    if base.startswith(SKIP_PREFIXES) or base.endswith(SKIP_SUFFIXES) or base in SKIP_NAMES:
        return False
    return True


def git_output(repo: str, *args) -> str:
    """Run git in `repo` and decode stdout as UTF-8 (not the platform default).
    Callers pass -z so paths come back NUL-separated and never quoted."""
    out = subprocess.run(["git", "-C", repo, *args], capture_output=True, check=True).stdout
    return out.decode("utf-8", errors="replace")


def head_files(repo: str) -> set:
    return {p for p in git_output(repo, "ls-tree", "-r", "--name-only", "-z", "HEAD").split("\0") if p}


def p95(values) -> float:
    """Value at the configured cap percentile (95 by default)."""
    v = sorted(values)
    return v[int(CAP_PERCENTILE / 100 * (len(v) - 1))] if v else 1.0


def renames_by_commit(repo: str):
    """Commits oldest -> newest, and the renames (old, new) each one contains."""
    # With -z the stream is NUL-separated tokens: "@@<sha>", then per changed file a status
    # token ("A", "M", "D", "R100", ...) followed by one path, or two paths (old, new) for "R".
    # Paths are consumed by position, so a path that looks like "@@x" or "R100" is never misread.
    tokens = git_output(repo, "log", "--reverse", "--no-merges", "-M", "--name-status", "-z",
                        "--format=@@%H").split("\0")
    order, ren, cur = [], defaultdict(list), None
    i = 0
    while i < len(tokens):
        t = tokens[i].lstrip("\n")     # git puts a newline between the header and the first status
        i += 1
        if t.startswith("@@"):
            cur = t[2:]
            order.append(cur)
        elif t.startswith("R") and cur:
            if i + 1 < len(tokens):
                ren[cur].append((tokens[i], tokens[i + 1]))
            i += 2
        elif t:
            i += 1                     # A, M, D, T, ...: one path follows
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


def display_name(counts: Counter) -> str:
    """A person's most-used author name; ties go to the alphabetically first."""
    return min(counts.items(), key=lambda kv: (-kv[1], kv[0]))[0]


def level(risk: float) -> str:
    return "HIGH" if risk >= HIGH_RISK else "MEDIUM" if risk >= MEDIUM_RISK else "LOW"


def reasons(r) -> list:
    out = []
    if r["churn_score"] >= REASON_THRESHOLD:
        out.append(f"High churn: {r['churn']} commits")
    if r["top_share"] >= OWNERSHIP_REASON_SHARE:
        out.append(f"Top owner has {r['top_share'] * 100:.0f}% of commits")
    if r["coupling_score"] >= REASON_THRESHOLD:
        out.append(f"Changes with {r['partners']} other files")
    if r["churn"] < MIN_RELIABLE_COMMITS:
        out.append(f"Limited history: {r['churn']} commits")
    return out


def repo_name(repo):
    """owner/name from the origin URL, or None."""
    try:
        url = git_output(repo, "remote", "get-url", "origin").strip()
    except (subprocess.CalledProcessError, OSError, TypeError):
        return None
    tail = url.removesuffix(".git").replace(":", "/").split("/")[-2:]
    return "/".join(tail) if len(tail) == 2 else None


def to_utc(ts: str) -> str:
    return datetime.fromisoformat(ts).astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def months_between(first: str, last: str) -> list:
    y, m = int(first[:4]), int(first[5:7])
    out = []
    while f"{y:04d}-{m:02d}" <= last:
        out.append(f"{y:04d}-{m:02d}")
        y, m = (y + 1, 1) if m == 12 else (y, m + 1)
    return out


def build_json(result, meta_rows, repo, until, details):
    """API-contract section 3.2 payload."""
    last = max((r["timestamp_utc"] for r in meta_rows), key=to_utc, default=None)
    meta = {
        "repo": repo_name(repo) if repo else None,
        "historyUntil": until,
        "lastCommitUsed": to_utc(last) if last else None,
        "commitsUsed": len({r["commit"] for r in meta_rows}),
        "filesScored": len(result),
        "configVersion": CONFIG["version"],
        "generatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    files = [{
        "path": r["file"],
        "risk": r["risk"],
        "level": level(r["risk"]),
        "churn": r["churn"],
        "partners": r["partners"],
        "topOwner": None if r["top_owner"] == "(bots only)"
                    else {"name": r["top_owner"], "share": r["top_share"]},
        "signals": {"churn": r["churn_score"], "ownership": r["ownership_score"],
                    "coupling": r["coupling_score"]},
        "reliable": r["churn"] >= MIN_RELIABLE_COMMITS,
        "reasons": reasons(r),
        "owners": details[r["file"]]["owners"],
        "churnHistory": details[r["file"]]["churnHistory"],
    } for r in result]
    return {"meta": meta, "files": files}


def build_frontend_json(result, repo, details, months):
    """Frontend response shape: lowercase levels, last N months of churn, top partners."""
    window = []
    if result:
        last = max(details[r["file"]]["churnHistory"][-1]["month"] for r in result)
        y, m = int(last[:4]), int(last[5:7])
        for _ in range(months):
            window.append(f"{y:04d}-{m:02d}")
            y, m = (y - 1, 12) if m == 1 else (y, m - 1)
        window.reverse()
    summary = {
        "filesScored": len(result),
        "filesReturned": min(len(result), MAX_FILES_RETURNED),
        "high": sum(level(r["risk"]) == "HIGH" for r in result),
        "medium": sum(level(r["risk"]) == "MEDIUM" for r in result),
        "low": sum(level(r["risk"]) == "LOW" for r in result),
        "unreliable": sum(r["churn"] < MIN_RELIABLE_COMMITS for r in result),
        "averageRisk": round(sum(details[r["file"]]["riskRaw"] for r in result) / len(result), 1)
                       if result else 0.0,
    }
    files = []
    # rounded risk desc, then churn desc, then path asc (str compares by Unicode code point)
    for r in sorted(result, key=lambda r: (-r["risk"], -r["churn"], r["file"]))[:MAX_FILES_RETURNED]:
        d = details[r["file"]]
        per_month = {h["month"]: h["commits"] for h in d["churnHistory"]}
        files.append({
            "path": r["file"],
            "riskScore": r["risk"],
            "riskLevel": level(r["risk"]).lower(),
            "reliable": r["churn"] >= MIN_RELIABLE_COMMITS,
            "reasons": reasons(r),
            "churnHistory": [{"month": m, "commits": per_month.get(m, 0)} for m in window],
            "ownership": [{"author": o["name"], "percent": o["percent"]} for o in d["owners"]],
            "coChanged": d["coChanged"],
        })
    return {
        "repo": repo_name(repo) if repo else None,
        "analyzedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "summary": summary,
        "files": files,
    }


def score(commits_csv, repo=None, until=None, exclude_dirs=frozenset()):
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
             if in_scope(r["file"], exclude_dirs) and (existing is None or r["file"] in existing)}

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
    pair, cc_commits = Counter(), Counter()
    for c, files in commit_files.items():
        if raw_size[c] > MAX_FILES_PER_COMMIT:
            continue
        kept = sorted(f for f in files if f in scope)
        cc_commits.update(kept)
        for a, b in combinations(kept, 2):
            pair[(a, b)] += 1
    partners = Counter()
    strongest = defaultdict(list)         # file -> [(jaccard, together, partner)]
    for (a, b), n in pair.items():
        if n >= MIN_COCHANGE_SUPPORT:
            partners[a] += 1
            partners[b] += 1
            j = n / (cc_commits[a] + cc_commits[b] - n)
            strongest[a].append((j, n, b))
            strongest[b].append((j, n, a))

    churn = {f: len(c) for f, c in file_commits.items()}
    churn_cap = max(p95(churn.values()), 1)
    partner_cap = max(p95([partners[f] for f in scope]), 1)

    # --- monthly churn (UTC month of each commit), gaps filled with 0 up to the last month used
    commit_month = {r["commit"]: to_utc(r["timestamp_utc"])[:7] for r in rows}
    last_month = max(commit_month.values(), default="")

    out, details = [], {}
    for f, cs in file_commits.items():
        owners = Counter(commit_person[c] for c in cs if c in commit_person)
        n_owned = sum(owners.values())
        if n_owned:
            # tie-breaker: highest share, then most commits, then name alphabetically
            # (share and commits rank the same within one file; the name makes it deterministic)
            ranked = sorted(owners.items(), key=lambda kv: (-kv[1] / n_owned, -kv[1], display_name(names[kv[0]])))
            top, top_n = ranked[0]
            top_share, top_name = top_n / n_owned, display_name(names[top])
            owner_list = [{"name": display_name(names[p]), "commits": n,
                           "percent": round(100 * n / n_owned, 1)} for p, n in ranked[:MAX_OWNERS]]
            rest = sum(n for _, n in ranked[MAX_OWNERS:])
            if rest:
                owner_list.append({"name": "Others", "commits": rest,
                                   "percent": round(100 * rest / n_owned, 1)})
        else:
            owner_list = []
            top_share, top_name = 0.0, "(bots only)"
        per_month = Counter(commit_month[c] for c in cs)
        details[f] = {
            "owners": owner_list,
            "churnHistory": [{"month": m, "commits": per_month[m]}
                             for m in months_between(min(per_month), last_month)],
            # strongest first; ties by more commits together, then path
            "coChanged": [p for _, _, p in sorted(strongest[f], key=lambda t: (-t[0], -t[1], t[2]))
                          [:MAX_COCHANGED]],
        }
        s_churn = min(1.0, churn[f] / churn_cap)
        s_own = top_share * min(1.0, n_owned / OWNERSHIP_FADE_IN)
        s_coup = min(1.0, partners[f] / partner_cap)
        risk_raw = 100 * (W_CHURN * s_churn + W_OWNERSHIP * s_own + W_COUPLING * s_coup)
        details[f]["riskRaw"] = risk_raw      # unrounded, for the frontend summary's averageRisk
        out.append({
            "file": f,
            "risk": round(risk_raw, 1),
            "churn": churn[f],
            "top_owner": top_name,
            "top_share": round(top_share, 3),
            "partners": partners[f],
            "churn_score": round(s_churn, 3),
            "ownership_score": round(s_own, 3),
            "coupling_score": round(s_coup, 3),
        })
    out.sort(key=lambda r: (-r["risk"], r["file"]))
    return out, len(rows), len(scope), rows, details


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("commits_csv")
    ap.add_argument("out_csv", nargs="?")
    ap.add_argument("--repo")
    ap.add_argument("--until")
    ap.add_argument("--exclude-dirs", default="",
                    help="comma-separated top-level folders to leave out for this run only")
    ap.add_argument("--json")
    ap.add_argument("--frontend-json")
    ap.add_argument("--months", type=int, default=12)
    a = ap.parse_args()

    result, n_rows, n_scope, used_rows, details = score(a.commits_csv, a.repo, a.until, parse_dirs(a.exclude_dirs))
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

    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump(build_json(result, used_rows, a.repo, a.until, details), f, indent=2, ensure_ascii=False)
            f.write("\n")
        print(f"saved {a.json}")

    if a.frontend_json:
        with open(a.frontend_json, "w", encoding="utf-8") as f:
            json.dump(build_frontend_json(result, a.repo, details, a.months), f, indent=2,
                      ensure_ascii=False)
            f.write("\n")
        print(f"saved {a.frontend_json}")
