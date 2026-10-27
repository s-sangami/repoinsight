"""
RepoInsight - Week 2
Bug-to-file linking: which scored source files were changed by bug-fix PRs.

  1. fetch closed issues with the bug label(s), closed in [--since, --until], that do not
     also carry an exclusion label ("R: not a bug" by default)
  2. find the merged PR(s) that closed each issue:
       - GitHub's own links (closingIssuesReferences / the issue's "closed by" event)
       - fallback: "Fixes #N" / "Closes #N" / "Resolves #N" in PR titles and bodies, and in
         local commit messages (squash commits carry the PR number as "(#1234)")
  3. list the files each PR changed, map them to their CURRENT path with the same rename
     handling as risk.py, and keep only files risk.py would score

Output CSV: issue, pr, mergedAt, file   (one row per issue x PR x file)

gh does the authentication; this script never reads or stores a token.
API responses are cached in --cache (default .gh_cache/) so re-runs do not refetch.

Usage:
    python link_bugs.py <owner/name> <repo_path> <out.csv>
                        [--labels "T: bug,C: crash"] [--exclude-labels "R: not a bug"]
                        [--since 2024-01-01] [--until YYYY-MM-DD] [--cache .gh_cache]
                        [--exclude-dirs testing,bench]   (same per-run option as risk.py)
"""
import argparse
import csv
import hashlib
import json
import os
import re
import subprocess
import sys
from collections import Counter, defaultdict
from datetime import date, timedelta

from risk import head_files, in_scope, lineage_labels, parse_dirs, renames_by_commit

sys.stdout.reconfigure(encoding="utf-8")   # non-ASCII names print on Windows consoles

PR_SCAN_FROM = "2023-01-01"   # merged PRs from this date on are scanned for links
CLOSING = re.compile(
    r"\b(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)\b\s*:?\s+"
    r"(?:https://github\.com/{repo}/issues/|#)(\d+)", re.I)
SQUASH_PR = re.compile(r"\(#(\d+)\)\s*$")


# ---------------------------------------------------------------- gh + cache

def gh_graphql(query, variables, cache_dir):
    payload = json.dumps({"query": query, "variables": variables}, sort_keys=True)
    key = hashlib.sha1(payload.encode()).hexdigest()
    path = os.path.join(cache_dir, key + ".json")
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    out = subprocess.run(["gh", "api", "graphql", "--input", "-"], input=payload,
                         capture_output=True, text=True, encoding="utf-8")
    if out.returncode != 0:
        raise RuntimeError(f"gh api graphql failed: {out.stderr.strip()}")
    data = json.loads(out.stdout)
    if data.get("errors"):
        raise RuntimeError(f"GraphQL errors: {data['errors']}")
    os.makedirs(cache_dir, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f)
    return data


def search_all(q, node_fields, cache_dir, quiet=False):
    query = """
    query($q: String!, $after: String) {
      search(query: $q, type: ISSUE, first: 50, after: $after) {
        issueCount
        pageInfo { hasNextPage endCursor }
        nodes { %s }
      }
    }""" % node_fields
    nodes, after = [], None
    while True:
        s = gh_graphql(query, {"q": q, "after": after}, cache_dir)["data"]["search"]
        nodes += [n for n in s["nodes"] if n]
        if not s["pageInfo"]["hasNextPage"]:
            break
        after = s["pageInfo"]["endCursor"]
    if len(nodes) >= 1000 and not quiet:
        print(f"warning: search hit GitHub's 1000-result cap: {q}")
    return nodes


ISSUE_FIELDS = """
  ... on Issue {
    number closedAt
    labels(first: 30) { nodes { name } }
    closedByPullRequestsReferences(first: 10, includeClosedPrs: false) {
      nodes { number merged }
    }
    timelineItems(itemTypes: [CLOSED_EVENT], last: 5) {
      nodes { ... on ClosedEvent {
        closer {
          ... on PullRequest { number merged }
          ... on Commit { oid messageHeadline }
        }
      } }
    }
  }"""

PR_FIELDS = """
  ... on PullRequest {
    number title body mergedAt
    mergeCommit { oid }
    closingIssuesReferences(first: 20) { nodes { number } }
    files(first: 100) { totalCount pageInfo { endCursor } nodes { path } }
  }"""

PR_FILES_QUERY = """
query($owner: String!, $name: String!, $pr: Int!, $after: String) {
  repository(owner: $owner, name: $name) {
    pullRequest(number: $pr) {
      files(first: 100, after: $after) { pageInfo { hasNextPage endCursor } nodes { path } }
    }
  }
}"""


def pr_files(repo, pr, cache_dir):
    owner, name = repo.split("/")
    nodes = pr["files"]["nodes"]
    paths = [n["path"] for n in nodes]
    after = pr["files"]["pageInfo"]["endCursor"]
    while len(paths) < pr["files"]["totalCount"]:
        f = gh_graphql(PR_FILES_QUERY, {"owner": owner, "name": name, "pr": pr["number"],
                                        "after": after}, cache_dir)
        f = f["data"]["repository"]["pullRequest"]["files"]
        paths += [n["path"] for n in f["nodes"]]
        if not f["pageInfo"]["hasNextPage"]:
            break
        after = f["pageInfo"]["endCursor"]
    return paths


# ---------------------------------------------------------------- linking

def fetch_issues(repo, labels, exclude, since, until, cache_dir):
    issues = {}
    for label in labels:     # one search per label: their union is the bug set
        q = f'repo:{repo} is:issue is:closed label:"{label}" closed:{since}..{until}'
        for n in search_all(q, ISSUE_FIELDS, cache_dir):
            names = {l["name"] for l in n["labels"]["nodes"]}
            if not names & exclude:
                issues[n["number"]] = n
    return issues


def local_commit_links(repo_path, repo):
    """From local commit messages: {issue: {pr}} via 'Fixes #N' in a squash commit '(#PR)',
    and {commit oid: pr}."""
    out = subprocess.run(["git", "-C", repo_path, "log", "--format=%H%x1f%B%x1e"],
                         capture_output=True, text=True, encoding="utf-8", check=True).stdout
    closing = re.compile(CLOSING.pattern.format(repo=re.escape(repo)), re.I)
    issue_prs, oid_pr = defaultdict(set), {}
    for rec in out.split("\x1e"):
        if "\x1f" not in rec:
            continue
        oid, msg = rec.strip().split("\x1f", 1)
        m = SQUASH_PR.search(msg.strip().splitlines()[0]) if msg.strip() else None
        if not m:
            continue
        pr = int(m.group(1))
        oid_pr[oid] = pr
        for n in closing.findall(msg):
            issue_prs[int(n)].add(pr)
    return issue_prs, oid_pr


def month_windows(start, end):
    """[(first day, last day)] of each calendar month from start's month through end's."""
    y, m = int(start[:4]), int(start[5:7])
    out = []
    while f"{y:04d}-{m:02d}" <= end[:7]:
        ny, nm = (y + 1, 1) if m == 12 else (y, m + 1)
        last = (date(ny, nm, 1) - timedelta(days=1)).isoformat()
        out.append((f"{y:04d}-{m:02d}-01", last))
        y, m = ny, nm
    return out


def scan_merged_prs(repo, cache_dir):
    """Merged PRs from PR_SCAN_FROM on. GitHub search returns at most 1000 results, so when
    the single query hits that cap the scan is redone one calendar month at a time (a repo
    under the cap, like black, keeps its original single query and cache)."""
    base = f"repo:{repo} is:pr is:merged"
    nodes = search_all(f"{base} merged:>={PR_SCAN_FROM}", PR_FIELDS, cache_dir, quiet=True)
    if len(nodes) < 1000:
        return nodes
    print("PR scan hit GitHub's 1000-result cap; repeating it month by month")
    seen = {}
    for lo, hi in month_windows(PR_SCAN_FROM, date.today().isoformat()):
        part = search_all(f"{base} merged:{lo}..{hi}", PR_FIELDS, cache_dir)
        for p in part:
            seen[p["number"]] = p
    return list(seen.values())


def link(repo, repo_path, issues, cache_dir):
    prs = {p["number"]: p for p in scan_merged_prs(repo, cache_dir)}
    closing = re.compile(CLOSING.pattern.format(repo=re.escape(repo)), re.I)

    by_github, by_text = defaultdict(set), defaultdict(set)
    for p in prs.values():
        for n in p["closingIssuesReferences"]["nodes"]:
            by_github[n["number"]].add(p["number"])
        for n in closing.findall(f"{p['title']}\n{p['body'] or ''}"):
            by_text[int(n)].add(p["number"])
    commit_issue_prs, oid_pr = local_commit_links(repo_path, repo)

    links, how = {}, Counter()
    for num, iss in issues.items():
        found = set(by_github.get(num, ()))
        found |= {n["number"] for n in iss["closedByPullRequestsReferences"]["nodes"] if n["merged"]}
        for ev in iss["timelineItems"]["nodes"]:
            c = (ev or {}).get("closer") or {}
            if c.get("merged"):
                found.add(c["number"])
            elif c.get("oid") in oid_pr:
                found.add(oid_pr[c["oid"]])
        merged = confirm_merged(repo, found, prs, cache_dir)
        if merged:
            how["github"] += 1
        else:
            # no link, or GitHub's closing PR was not merged: try "Fixes #N" text
            if found:
                how["github_unmerged"] += 1
            text = by_text.get(num, set()) | commit_issue_prs.get(num, set())
            merged = confirm_merged(repo, text - found, prs, cache_dir)
            if merged:
                how["text"] += 1
        if merged:
            links[num] = sorted(merged)
    return links, prs, how


def confirm_merged(repo, found, prs, cache_dir):
    """The PRs in found that were merged; ones merged before the scan window are fetched."""
    merged = {pr for pr in found if pr in prs}
    for pr in found - merged:
        p = fetch_pr(repo, pr, cache_dir)
        if p and p["mergedAt"]:
            prs[pr] = p
            merged.add(pr)
    return merged


PR_QUERY = """
query($owner: String!, $name: String!, $pr: Int!) {
  repository(owner: $owner, name: $name) { pullRequest(number: $pr) { %s } }
}""" % PR_FIELDS


def fetch_pr(repo, number, cache_dir):
    owner, name = repo.split("/")
    try:
        d = gh_graphql(PR_QUERY, {"owner": owner, "name": name, "pr": number}, cache_dir)
    except RuntimeError:     # number belongs to an issue, not a PR
        return None
    return d["data"]["repository"]["pullRequest"]


def current_paths(repo_path, pr_files_by_oid):
    """(oid, path) -> current path, via risk.py's lineage; falls back to following every
    later rename when the merge commit is not in the linear --no-merges history."""
    labels = lineage_labels(repo_path, pr_files_by_oid)
    order, ren = renames_by_commit(repo_path)
    pos = {c: i for i, c in enumerate(order)}
    return labels, order, ren, pos


def follow_from(path, start, order, ren):
    for c in order[start:]:
        for old, new in ren.get(c, ()):
            if old == path:
                path = new
    return path


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("repo", help="owner/name on GitHub, e.g. psf/black")
    ap.add_argument("repo_path", help="local clone, e.g. repos/black")
    ap.add_argument("out_csv")
    ap.add_argument("--labels", default="T: bug")
    ap.add_argument("--exclude-labels", default="R: not a bug")
    ap.add_argument("--since", default="2024-01-01")
    ap.add_argument("--until", default=date.today().isoformat())
    ap.add_argument("--cache", default=".gh_cache")
    ap.add_argument("--exclude-dirs", default="",
                    help="top-level folders risk.py leaves out for this run (e.g. testing,bench)")
    a = ap.parse_args()

    labels = [l.strip() for l in a.labels.split(",") if l.strip()]
    exclude = {l.strip() for l in a.exclude_labels.split(",") if l.strip()}
    issues = fetch_issues(a.repo, labels, exclude, a.since, a.until, a.cache)
    links, prs, how = link(a.repo, a.repo_path, issues, a.cache)

    files_by_pr = {pr: pr_files(a.repo, prs[pr], a.cache) for prl in links.values() for pr in prl}
    by_oid = {prs[pr]["mergeCommit"]["oid"]: set(fs) for pr, fs in files_by_pr.items()
              if prs[pr]["mergeCommit"]}
    labels_map, order, ren, pos = current_paths(a.repo_path, by_oid)
    existing = head_files(a.repo_path)
    skip_dirs = parse_dirs(a.exclude_dirs)

    rows, fallback = [], 0
    for issue in sorted(links):
        for pr in links[issue]:
            oid = (prs[pr]["mergeCommit"] or {}).get("oid")
            seen = set()
            for f in files_by_pr[pr]:
                if (oid, f) in labels_map:
                    cur = labels_map[(oid, f)]
                else:
                    fallback += 1
                    cur = follow_from(f, pos.get(oid, 0), order, ren)
                if cur in seen or cur not in existing or not in_scope(cur, skip_dirs):
                    continue
                seen.add(cur)
                rows.append({"issue": issue, "pr": pr, "mergedAt": prs[pr]["mergedAt"], "file": cur})

    with open(a.out_csv, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=["issue", "pr", "mergedAt", "file"])
        w.writeheader()
        w.writerows(rows)

    linked = len(links)
    per_file = Counter()
    for r in {(r["issue"], r["file"]) for r in rows}:
        per_file[r[1]] += 1
    print(f"labels: {', '.join(labels)}  (excluding {', '.join(sorted(exclude))})")
    print(f"closed {a.since} .. {a.until}")
    print(f"bug issues found: {len(issues)}")
    print(f"linked to a merged PR: {linked}  ({100 * linked / max(len(issues), 1):.1f}%)"
          f"  [github links: {how['github']}, text fallback: {how['text']}"
          f", GitHub PR unmerged: {how['github_unmerged']}]")
    print(f"issues whose PR touched a scored file: {len({r['issue'] for r in rows})}")
    print(f"distinct scored files with >= 1 bug fix: {len(per_file)}")
    if fallback:
        print(f"(paths mapped by rename-chain fallback: {fallback})")
    print("\nTop 10 files by bug-fix count (distinct issues):")
    for f, n in per_file.most_common(10):
        print(f"{n:5}  {f}")
    print(f"\nsaved {a.out_csv}")


if __name__ == "__main__":
    main()
