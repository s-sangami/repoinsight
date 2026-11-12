"""
Regression test: non-ASCII paths must survive extract_commits.py and risk.py unchanged.

Builds a throwaway git repo in a temp folder, runs the real pipeline on it, and checks that every
file is scored under its real (unquoted, UTF-8) path, that a renamed non-ASCII file keeps its
history, and that the frontend order is rounded risk desc, churn desc, path asc by code point.

Run:  python tests/test_nonascii_paths.py      (needs git and GitPython)
"""
import os
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)

import extract_commits  # noqa: E402
import risk  # noqa: E402

# Same history for all five, so risk and churn tie and only the path order decides.
# By code point: Z (U+005A) < a (U+0061) < é (U+00E9) < ｚ (U+FF5A) < 😀 (U+1F600).
# UTF-16 order (Java String.compareTo) would put 😀 (surrogate D83D) before ｚ.
TIED = ["src/Z.py", "src/a.py", "src/é.py", "src/ｚ.py", "src/\U0001F600.py"]
RENAMED_FROM, RENAMED_TO = "src/café.py", "src/naïve.py"
SHARED_COMMITS = 6      # >= minCoChangeSupport, so every file here gets partners


def git(repo, *args):
    subprocess.run(["git", "-C", repo, "-c", "core.autocrlf=false", "-c", "user.name=T",
                    "-c", "user.email=t@example.com", *args], check=True, capture_output=True)


def write(repo, path, text):
    full = os.path.join(repo, *path.split("/"))
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def build_repo(repo):
    git(repo, "init", "-q", "-b", "main")
    for i in range(SHARED_COMMITS):
        for p in TIED + [RENAMED_FROM]:
            write(repo, p, f"v{i}\n")
        git(repo, "add", "-A")
        git(repo, "commit", "-q", "-m", f"change {i}")
    git(repo, "mv", RENAMED_FROM, RENAMED_TO)       # pure rename: git records it as R100
    git(repo, "commit", "-q", "-m", "rename")
    write(repo, RENAMED_TO, "after rename\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "edit after rename")


def main():
    with tempfile.TemporaryDirectory() as tmp:
        repo = os.path.join(tmp, "repo")
        os.makedirs(repo)
        build_repo(repo)
        csv_path = os.path.join(tmp, "commits.csv")
        extract_commits.extract(repo, csv_path)

        with open(csv_path, encoding="utf-8") as f:
            text = f.read()
        assert "\\3" not in text and '"""' not in text, "paths were quoted or octal-escaped"

        result, _, n_scope, _, details = risk.score(csv_path, repo)
        by_path = {r["file"]: r for r in result}
        expected = set(TIED) | {RENAMED_TO}
        assert set(by_path) == expected, f"scored {sorted(by_path)}, expected {sorted(expected)}"
        assert n_scope == len(expected)

        assert RENAMED_FROM not in by_path
        # 6 shared commits + the rename + the edit, all joined under the current path
        assert by_path[RENAMED_TO]["churn"] == SHARED_COMMITS + 2, by_path[RENAMED_TO]["churn"]
        for p in TIED:
            assert by_path[p]["churn"] == SHARED_COMMITS, (p, by_path[p]["churn"])
            assert by_path[p]["risk"] == by_path[TIED[0]]["risk"], "tied files must tie on risk"

        files = risk.build_frontend_json(result, repo, details, 12)["files"]
        paths = [f["path"] for f in files]
        order = sorted(result, key=lambda r: (-r["risk"], -r["churn"], r["file"]))
        assert paths == [r["file"] for r in order]
        tied_in_order = [p for p in paths if p in TIED]
        assert tied_in_order == sorted(TIED), tied_in_order       # str sort = code-point order
        assert tied_in_order == TIED                              # TIED is listed in that order
        assert all(f["path"] == f["path"].encode("utf-8").decode("utf-8") for f in files)

        print(f"ok: {len(paths)} files scored, order: {paths}")


if __name__ == "__main__":
    main()
