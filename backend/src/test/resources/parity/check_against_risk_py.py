"""
Runs the real risk.py on one parity fixture (no clone needed: its git calls are served from the
fixture files) and compares the result with expected_frontend.json. With --write it also saves
risk.py's --json output as expected_files.json, and creates expected_frontend.json if it is missing.

    python check_against_risk_py.py <fixture_dir> [--write]

Use it after make_fixtures.py to confirm the fixture is the snapshot the reference JSON came from.
"""
import csv
import gzip
import json
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[5]))  # repoinsight-shared/, where risk.py lives
import risk  # noqa: E402


def main(fixture, write):
    d = Path(fixture)
    read = lambda name: gzip.decompress((d / name).read_bytes()).decode("utf-8")

    # the commits CSV exactly as extract_commits.py writes it from the -z log
    rows = []
    for block in read("log.txt.gz").split("\x1e"):
        if not block.strip("\n\0"):
            continue
        header, _, paths = block.partition("\n")
        sha, author, email, epoch = header.strip("\0").split("\x1f")
        ts = datetime.fromtimestamp(int(epoch), tz=timezone.utc).isoformat()
        rows += [dict(commit=sha, author=author, email=email, timestamp_utc=ts, file=p)
                 for p in paths.split("\0") if p.strip()]

    def git_output(_repo, *args):
        if args[0] == "ls-tree":
            return read("head.txt.gz")
        if args[:2] == ("log", "--reverse"):
            return read("renames.txt.gz")
        raise subprocess.CalledProcessError(1, args)   # "remote get-url": no origin, repo name is None

    risk.git_output = git_output

    with tempfile.TemporaryDirectory() as tmp:
        csv_path = Path(tmp) / "commits.csv"
        with open(csv_path, "w", newline="", encoding="utf-8") as fh:
            w = csv.DictWriter(fh, fieldnames=["commit", "author", "email", "timestamp_utc", "file"])
            w.writeheader()
            w.writerows(rows)
        result, _n, _scope, used_rows, details = risk.score(str(csv_path), repo="fixture")

    frontend = risk.build_frontend_json(result, "fixture", details, 12)
    if write and not (d / "expected_frontend.json").exists():     # a fixture with no committed reference yet
        text = json.dumps(frontend, indent=2, ensure_ascii=False) + "\n"
        (d / "expected_frontend.json").write_text(text, encoding="utf-8")
        print("wrote expected_frontend.json (there was none)")
    expected = json.loads((d / "expected_frontend.json").read_text(encoding="utf-8"))
    ours = {f["path"]: f for f in frontend["files"]}
    problems = []
    if frontend["summary"] != expected["summary"]:
        problems.append(f"summary {frontend['summary']} != {expected['summary']}")
    if [f["path"] for f in frontend["files"]] != [f["path"] for f in expected["files"]]:
        problems.append("file order differs")
    for e in expected["files"]:
        f = ours.get(e["path"])
        if f is None or any(f[k] != e[k] for k in ("riskScore", "riskLevel", "reliable", "reasons",
                                                   "churnHistory", "ownership", "coChanged")):
            problems.append(f"differs: {e['path']}")
    print(f"{d.name}: risk.py on this fixture {'MATCHES' if not problems else 'DIFFERS from'} expected_frontend.json")
    for p in problems[:10]:
        print("  ", p)

    if write:
        out = risk.build_json(result, used_rows, None, None, details)
        (d / "expected_files.json").write_text(json.dumps(out, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print("wrote expected_files.json")
    return 1 if problems else 0


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1], "--write" in sys.argv[2:]))
