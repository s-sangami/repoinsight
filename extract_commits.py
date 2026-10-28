"""
RepoInsight - Week 1, Day 1
Extract commit history (commit, author, timestamp, file) from a local git repo into a CSV.

Usage:
    python extract_commits.py <path-to-repo> <output.csv>
"""
import csv
import sys
from datetime import datetime, timezone

from git import Repo

# Unit separators so author names / emails can never break parsing
COMMIT_MARK = "\x1e"
FIELD_SEP = "\x1f"
LOG_FORMAT = COMMIT_MARK + FIELD_SEP.join(["%H", "%an", "%ae", "%at"])


def extract(repo_path: str, out_csv: str) -> dict:
    repo = Repo(repo_path)
    branch = repo.active_branch.name

    # --no-merges: merge commits carry no real file changes of their own
    # --name-only: list files touched by each commit
    # --no-renames: keep one row per path (renames would otherwise show only the new name)
    # -z: paths are NUL-separated and never quoted (otherwise git octal-escapes non-ASCII names)
    # stdout_as_string=False: take the raw bytes and decode them as UTF-8 here, not by platform default
    raw = repo.git.log(
        branch,
        "--no-merges",
        "--no-renames",
        "--name-only",
        "-z",
        "--date-order",
        f"--pretty=format:{LOG_FORMAT}",
        stdout_as_string=False,
    ).decode("utf-8", errors="replace")

    rows = 0
    commits = 0
    authors = set()
    first_ts, last_ts = None, None

    with open(out_csv, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["commit", "author", "email", "timestamp_utc", "file"])

        for block in raw.split(COMMIT_MARK):
            if not block.strip("\n\0"):
                continue
            header, _, paths = block.partition("\n")   # paths: NUL-separated
            sha, author, email, epoch = header.strip("\0").split(FIELD_SEP)
            ts = datetime.fromtimestamp(int(epoch), tz=timezone.utc)
            files = [p for p in paths.split("\0") if p.strip()]
            if not files:
                continue  # commit with no file changes (e.g. empty commit)

            commits += 1
            authors.add(author)
            first_ts = ts if first_ts is None or ts < first_ts else first_ts
            last_ts = ts if last_ts is None or ts > last_ts else last_ts

            for path in files:
                w.writerow([sha, author, email, ts.isoformat(), path])
                rows += 1

    return {
        "repo": repo_path,
        "branch": branch,
        "commits_with_files": commits,
        "file_change_rows": rows,
        "unique_authors": len(authors),
        "first_commit": first_ts.date().isoformat() if first_ts else None,
        "last_commit": last_ts.date().isoformat() if last_ts else None,
    }


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: python extract_commits.py <path-to-repo> <output.csv>")
    stats = extract(sys.argv[1], sys.argv[2])
    for k, v in stats.items():
        print(f"{k}: {v}")