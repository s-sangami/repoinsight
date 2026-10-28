"""
Builds the "nonascii" parity fixture: a throwaway git repo with the history of
tests/test_nonascii_paths.py (non-ASCII, uppercase and astral paths that tie on risk and churn, plus
a renamed non-ASCII file), then saves its git output and risk.py's output for it.

    python make_nonascii_fixture.py <out_dir>        # needs git and GitPython; run from anywhere

The commit times are "now", so the fixture is generated once and committed; the Java test only
reads the saved files.
"""
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[4]
sys.path.insert(0, str(ROOT / "tests"))
sys.path.insert(0, str(ROOT))
import test_nonascii_paths as history  # noqa: E402  (build_repo, TIED, RENAMED_TO ...)


def main(out_dir):
    out = Path(out_dir)
    with tempfile.TemporaryDirectory() as tmp:
        repo = str(Path(tmp) / "repo")
        Path(repo).mkdir()
        history.build_repo(repo)
        sha = subprocess.run(["git", "-C", repo, "rev-parse", "HEAD"], capture_output=True, check=True,
                             text=True).stdout.strip()
        subprocess.run([sys.executable, str(HERE / "make_fixtures.py"), repo, sha, str(out)], check=True)
    subprocess.run([sys.executable, str(HERE / "check_against_risk_py.py"), str(out), "--write"], check=True)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
