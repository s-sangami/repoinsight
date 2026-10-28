# Parity fixtures

Inputs and expected outputs for `ScoringParityTest` (the Java scorer against `risk.py`). No clone is
needed: each folder holds the git output the scorer reads, saved at a pinned commit.

| Folder | Repo | Pinned commit (`snapshot.txt`) |
|---|---|---|
| `black` | psf/black | `9a1f64e920a3c6ab56c4c777522406a675a95619` |
| `flask` | pallets/flask | `d086db856be187255b8ec61ef409357393020f32` |
| `requests` | psf/requests | `611c6162cbc4ac2020a2f91c7cfa4f3abf9bbb60` |
| `nonascii` | throwaway repo built by `make_nonascii_fixture.py` | its HEAD at generation time |

Per folder: `log.txt.gz`, `renames.txt.gz`, `head.txt.gz` (the three git commands, all with `-z`; see
`make_fixtures.py`), `expected_frontend.json` and `expected_files.json` (the `--json` shape: churn,
partners, signals, shares).

Where the expected files come from

- black, flask, requests: `expected_frontend.json` is the committed `<repo>_frontend.json` at the repo
  root, and `check_against_risk_py.py` confirms that the current `risk.py` reproduces it exactly at the
  pinned commit. flask and requests use the committed `<repo>_files.json` as `expected_files.json`.
- black's committed `black_files.json` is from an older commit (2,455 commits) than
  `black_frontend.json` (2,458), so black's `expected_files.json` is `risk.py --json` run on the pinned
  fixture instead.
- nonascii: both files are `risk.py`'s own output. The repo is the history of
  `tests/test_nonascii_paths.py`: a renamed non-ASCII file (`café.py` to `naïve.py`) and five paths
  that tie on risk and churn and differ only by code point (`Z`, `a`, `é`, `ｚ`, and an emoji above
  U+FFFF). It is the only fixture with non-ASCII paths; the other three are ASCII-only.

Order of the returned files: riskScore (1 decimal) desc, churn desc, path asc by Unicode code point
(docs/scoring-method.md 8.3). `ScoringParityTest` compares the reference order as it is.

Regenerating (needs `git`, and a clone with full history for the real repos):

```
python make_fixtures.py <clone> <sha> <this folder>/<name>
cp <repo root>/<name>_frontend.json <this folder>/<name>/expected_frontend.json
python check_against_risk_py.py <this folder>/<name> [--write]   # confirms risk.py reproduces the reference
python make_nonascii_fixture.py <this folder>/nonascii           # needs GitPython too
```
