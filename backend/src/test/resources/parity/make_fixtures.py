"""
Regenerates the git-output fixtures one parity test reads, for one repo at one pinned commit.

    python make_fixtures.py <clone> <sha> <out_dir>

Writes (gzip, mtime 0, so reruns are byte-identical):
  log.txt.gz      git log <sha> --no-merges --no-renames --name-only -z --date-order   (what extract_commits.py reads)
  renames.txt.gz  git log <sha> --reverse --no-merges -M --name-status -z               (only the "@@<sha>" tokens and
                  the renames, "R<score>" + old + new, are kept: they are all risk.py and the Java parser look at)
  head.txt.gz     git ls-tree -r --name-only -z <sha>
  snapshot.txt    the pinned sha

and prints commitsUsed / lastCommitUsed, to compare with "meta" in the reference <repo>_files.json.
The commands are the same ones GitCliHistorySource runs (with the sha in place of HEAD). Every one
uses -z, so paths are NUL-separated and never quoted, whatever core.quotepath says.
"""
import gzip
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

RS, US = "\x1e", "\x1f"


def git(clone, *args):
    return subprocess.run(["git", "-C", clone, *args], capture_output=True, check=True).stdout


def write_gz(path: Path, data: bytes):
    with open(path, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as gz:
        gz.write(data)


def keep_renames_only(stream: str) -> str:
    """Drops every status token and path except renames, reading the -z stream by position."""
    tokens = stream.split("\0")
    kept, i = [], 0
    while i < len(tokens):
        t = tokens[i].lstrip("\n")
        i += 1
        if t.startswith("@@"):
            kept.append(t)
        elif t.startswith("R") and i + 1 < len(tokens):
            kept += [t, tokens[i], tokens[i + 1]]
            i += 2
        elif t:
            i += 1
    return "\0".join(kept) + "\0"


def commits_in(log: str):
    """(sha, epoch, files) of every commit that changed files, as extract_commits.py reads them."""
    for block in log.split(RS):
        if not block.strip("\n\0"):
            continue
        header, _, paths = block.partition("\n")
        sha, _author, _email, epoch = header.strip("\0").split(US)
        files = [p for p in paths.split("\0") if p.strip()]
        if files:
            yield sha, int(epoch), files


def main(clone, sha, out_dir):
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)

    log = git(clone, "log", sha, "--no-merges", "--no-renames", "--name-only", "-z", "--date-order",
              "--pretty=format:%x1e%H%x1f%an%x1f%ae%x1f%at")
    renames = git(clone, "log", sha, "--reverse", "--no-merges", "-M", "--name-status", "-z", "--format=@@%H")
    head = git(clone, "ls-tree", "-r", "--name-only", "-z", sha)

    write_gz(out / "log.txt.gz", log)
    write_gz(out / "renames.txt.gz", keep_renames_only(renames.decode("utf-8", errors="replace")).encode("utf-8"))
    write_gz(out / "head.txt.gz", head)
    (out / "snapshot.txt").write_text(sha + "\n", encoding="utf-8")

    commits = list(commits_in(log.decode("utf-8", errors="replace")))
    last = datetime.fromtimestamp(max(e for _, e, _ in commits), tz=timezone.utc)
    print(f"commitsUsed={len(commits)} lastCommitUsed={last.strftime('%Y-%m-%dT%H:%M:%SZ')}")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
