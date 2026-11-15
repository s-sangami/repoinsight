# RepoInsight scoring method

How `risk.py` turns a repo's git history into a 0–100 risk score per file, written so it can be
reimplemented in another language. The numbers in the worked example (section 9) were checked
against an independent reimplementation written only from this description: it reproduced
`risk.py` exactly (score, churn, partners, top owner, share and all three signals) for all 24
Flask files, with and without `--until 2024-01-01`, and for all 20 Requests files.

Files: `extract_commits.py` (history → CSV), `risk.py` (CSV → scores), `ownership.py` (bot and
identity helpers that `risk.py` imports), `config/weights.json` (all constants).

---

## 1. Input: the commits CSV

`extract_commits.py <repo> <out.csv>` writes one row per (commit, file touched):

```
commit,author,email,timestamp_utc,file
d086db856be1…,David Lord,davidism@gmail.com,2026-10-07T14:02:54+00:00,src/flask/sansio/app.py
```

It runs, on the clone's **checked-out branch**:

```
git log <branch> --no-merges --no-renames --name-only --date-order --pretty=format:<RS>%H<US>%an<US>%ae<US>%at
```

- `--no-merges`: merge commits are never read (they carry no file changes of their own).
- `--no-renames`: a rename shows up as two rows, the old path and the new path, in the same commit.
- Commits with no file changes are skipped. `timestamp_utc` is the author timestamp (`%at`) as an
  ISO 8601 UTC string with a `+00:00` offset.
- The clone must have a branch checked out (not a detached HEAD) and must have full history.

## 2. Which commits count, and for what

| Commit kind | Churn | Coupling | Ownership |
|---|---|---|---|
| Normal commit | counts | counts | counts for its author |
| Bot commit (name or email contains `[bot]`, `dependabot`, `pre-commit-ci` or `github-actions`, case-insensitive) | **counts** | **counts** | excluded (not in any share, not in the denominator) |
| Commit touching more than `maxFilesPerCommit` = 30 files | counts | **skipped** | counts |
| Merge commit | never read | | |

The "more than 30 files" size is the number of **distinct raw paths** the commit has in the CSV,
measured on all rows, before `--until` filtering and before rename mapping (a bulk rename lists
both the old and the new path).

`--until YYYY-MM-DD` keeps only rows with `timestamp_utc[:10] < until` (string comparison, so a
commit on the `until` date itself is excluded). Rename joining and the "exists at HEAD" test
below still use the whole repo, so file names are today's names and files deleted since are
dropped even when scoring an older date.

## 3. Following renames

Always pass `--repo`. Without it there is no rename joining and no HEAD filter.

1. List history oldest to newest: `git -C <repo> log --reverse --no-merges -M --name-status --format=@@%H`.
   Lines starting with `@@` start a commit; lines starting with `R` are tab-separated
   `R<score> <old> <new>` renames of that commit.
2. Keep `cur` (path → file id), `label` (file id → latest path) and a counter for new ids.
   For each commit in order:
   - For each rename `(old, new)` of the commit: take the id `cur.pop(old)`, or a fresh id if
     `old` was unknown; remember `old_lid[old] = id`; set `cur[new] = id` and `label[id] = new`.
   - For each raw path `p` the commit touches in the CSV: if `p` is in `old_lid` use that id,
     otherwise use `cur[p]`, creating a fresh id (with `cur[p] = id`, `label[id] = p`) if `p` is
     unknown. Record `(commit, p) → id`.
3. Every CSV row's path is replaced by `label[id]`, which is the file's **current** path.
   Rows whose `(commit, path)` is not in the map keep their raw path.
4. Because the CSV was written with `--no-renames`, a rename commit lists both the old and the new
   path, and both map to the same id, so that commit counts **once** for the file.
5. Scored files must exist at HEAD: `git -C <repo> ls-tree -r --name-only -z HEAD`.

**Known limitation:** git records a *split* (one file becoming two) as a rename of one half and a
new file for the other, so the new file starts with no history. Example: `src/requests/models.py`
shows 735 commits here against 832 for `git log --follow`, because 97 early commits belong to
`core.py`, which `models.py` was split from. `src/flask/app.py` shows only post-split commits; the
earlier history is credited to `sansio/app.py`.

## 4. Which files are scored

A path is scored if all of these hold (`in_scope`, using `config/weights.json → excluded`):

- the lower-cased file extension is in `sourceExtensions`
  (`.py .js .jsx .ts .tsx .java .kt .go .rb .rs .c .cc .cpp .h .hpp .cs .php .swift .scala`);
- no **directory** component (not the file name) is in `dirs`
  (`test tests testing __tests__ testsuite testing_utils docs doc examples example packages vendor vendored third_party build dist`),
  compared lower-case;
- the lower-cased file name does not start with `test_`, does not end with `_test.py`,
  `_tests.py`, `_test.go`, `.test.ts`, `.test.tsx`, `.test.js`, `.spec.ts` or `.spec.js`, and is not
  `conftest.py`;
- it exists at HEAD, and has at least one commit in the history used;
- optionally, for one run only: its first path component is not in `--exclude-dirs a,b,c`
  (lower-case, top-level folders only; root-level files are unaffected). The config file is never
  edited by this option.

Scored files are called *scope* below. Churn, partners and the percentile caps are computed over
scope only.

## 5. People

Two author identities are the same person if they share an email **or** a name.

- `person_id(email)`: lower-case and strip the email; if it matches
  `^\d+\+(.+@users\.noreply\.github\.com)$`, use group 1 (so `123+alice@users…` equals `alice@users…`).
- For every non-bot row (after `--until`): union the keys `"name:" + lower(strip(author))` and
  `"email:" + person_id(email)` (union-find).
- A row's person is `find("email:" + person_id(email))`. A commit's person is that of its rows.
- Display name of a person: among the author strings of their rows, the one used by most **rows**
  (file-rows, not commits), ties to the alphabetically first (code-point order).

## 6. The three signals

For each scored file `f`, with `cs(f)` = the set of distinct commits (after `--until`) that touched
`f` under any of its names:

**Churn.** `churn(f) = |cs(f)|`, bots and large commits included.
`s_churn = min(1, churn / churn_cap)`.

**Ownership.** Let `owners` count, per person, the commits in `cs(f)` that have a non-bot author;
`n_owned` is the sum. If `n_owned = 0`: top owner is `"(bots only)"`, `top_share = 0`.
Otherwise rank people by `(−count / n_owned, −count, display name)`; the first is the top owner
and `top_share = count / n_owned`. That ordering is the **tie-breaker**: highest share, then most
commits, then name alphabetically (the share and commit orderings agree within a single file;
the name makes the result deterministic).
`s_own = top_share × min(1, n_owned / ownershipFadeInCommits)`, with `ownershipFadeInCommits = 20`:
a file with few commits cannot look fully "single-owner" from a tiny sample.

**Coupling.** Take every commit with at most 30 raw files (section 2). Let `kept` be its scored
files (current paths). For each scored file in `kept` add 1 to `cc(file)`, and for every unordered
pair in `kept` add 1 to `pair(a, b)`. A pair is *regular* when `pair(a, b) ≥ minCoChangeSupport`
(5). `partners(f)` is the number of other scored files `g` for which `(f, g)` is regular
(0 when none). `s_coup = min(1, partners / partner_cap)`.

**Caps.** Each cap is the 95th percentile (`capPercentile`) of the values over scope, with no
interpolation: sort ascending as `v`, then use `v[int(95 / 100 * (len(v) − 1))]`, computed in
IEEE double precision (`95/100` is `0.95`, multiplied by `len−1`, then truncated). Then
`churn_cap = max(p95(churn values), 1)` and
`partner_cap = max(p95(partners of every scored file, zeros included), 1)`.
The cap keeps one extreme file from flattening everyone else's signal.

## 7. Risk, levels, reliability, reasons

```
risk = round(100 × (0.4 × s_churn + 0.3 × s_own + 0.3 × s_coup), 1)
```

computed from the **unrounded** signals (weights from `config/weights.json`).

- `level`: `HIGH` if `risk ≥ 65`, else `MEDIUM` if `risk ≥ 40`, else `LOW` (`--frontend-json`
  writes it lower-case). Thresholds are applied to the rounded risk.
- `reliable = churn ≥ minCommitsForReliableScore` (10).
- `reasons`, in this order, using the **rounded** values (signals and share rounded to 3 decimals):
  1. `churn_score ≥ reasonThreshold` (0.8): `"High churn: {churn} commits"`
  2. `top_share ≥ ownershipReasonShare` (0.5): `"Top owner has {round(top_share × 100)}% of commits"`
  3. `coupling_score ≥ 0.8`: `"Changes with {partners} other files"`
  4. `churn < 10`: `"Limited history: {churn} commits"` (so `reliable` is false exactly when this appears)

Files are sorted by `(−risk, path)` with the rounded risk and code-point path order.

**Rounding.** Python's `round(x, n)` and `format(x, ".0f")` round the exact binary value of the
double, with exact ties going to even. To match them in another language use
`BigDecimal(double).setScale(n, HALF_EVEN)` or equivalent, not "round half up" (for example Java's
`String.format("%.0f")` rounds half up and can differ on a value like 30.5).
Rounded outputs: `risk` and owner `percent` to 1 decimal; `top_share` and the three signals to 3
decimals. Parity tolerance used between implementations: ±0.1 on scores, ±0.001 on shares, exact
on counts.

## 8. Output fields

### 8.1 `risk.py <commits.csv> <out.csv>`

CSV columns: `file, risk, churn, top_owner, top_share, partners, churn_score, ownership_score,
coupling_score`.

### 8.2 `--json PATH` (API contract section 3.2)

```
{ "meta": { ... }, "files": [ ... ] }
```

`meta`:

| Field | Value |
|---|---|
| `repo` | `owner/name` from `git remote get-url origin` (strip `.git`, `:` → `/`, last two segments), `null` if unavailable |
| `historyUntil` | the `--until` string, or `null` |
| `lastCommitUsed` | latest commit time among rows used, UTC, `YYYY-MM-DDTHH:MM:SSZ` |
| `commitsUsed` | distinct commits among rows used |
| `filesScored` | number of scored files |
| `configVersion` | `version` from `config/weights.json` (`weights-v0.2`) |
| `generatedAt` | run time, UTC, seconds |

Each `files[]` entry:

| Field | Value |
|---|---|
| `path` | current path |
| `risk` | as section 7 |
| `level` | `HIGH` / `MEDIUM` / `LOW` |
| `churn` | commit count |
| `partners` | number of regular co-change partners |
| `topOwner` | `{ "name", "share" }` (share to 3 decimals), `null` when only bots touched the file |
| `signals` | `{ "churn", "ownership", "coupling" }`, the three scaled 0–1 values (3 decimals) |
| `reliable` | boolean |
| `reasons` | list of strings, `[]` when none |
| `owners` | the top 5 people by the tie-breaker order, each `{ "name", "commits", "percent" }` (percent of `n_owned`, 1 decimal), then `{ "name": "Others", "commits", "percent" }` summing everyone else **only if** more than 5 people; `[]` when only bots touched the file |
| `churnHistory` | `[{ "month": "YYYY-MM", "commits": n }]`, commits per UTC calendar month of the commit time, oldest first, from the file's first commit month to the **latest month in the whole history used**, months with no commits included as `0` (so the values sum to `churn`) |

### 8.3 `--frontend-json PATH [--months N]` (API contract section 4)

```
{ "repo", "analyzedAt", "summary": { ... }, "files": [ ... ] }
```

`repo` as above; `analyzedAt` is the run time (UTC, seconds).

**Order and cap.** `files` is sorted by the 1-decimal `riskScore` descending, then `churn` descending,
then `path` ascending, and cut to the first `maxFilesReturned` (200) entries. (This differs from
the `(−risk, path)` order of 8.1 and 8.2 only for equal risks with different churn.)

**Path comparison.** `path` ascending means: compare by Unicode code point, case-sensitive, with
no locale, collation or Unicode normalization. Paths are taken exactly as git reports them (read with
`-z`, so never quoted or escaped whatever `core.quotepath` says), decoded as UTF-8, and compared
as they are, so `"Z.py" < "a.py"` and `"a_b.py" < "ab.py"` (`_` is U+005F, before `b`).
Python's `str` comparison does exactly this. A Java implementation must compare by code point
(for example with `codePoints()`) or by UTF-8 bytes, which give the same order. Do **not** use
`String.compareTo`, which compares UTF-16 code units and orders characters above U+FFFF
(such as emoji) *before* U+E000 to U+FFFF, unlike Python; and do not use `Collator` or
`compareToIgnoreCase`.

*Non-ASCII paths (fixed 2026-10-28):* `extract_commits.py` and `risk.py` read every path from git
with `-z` (NUL-separated, so git never quotes or octal-escapes a name, whatever `core.quotepath`
says) and decode the bytes as UTF-8 explicitly, not with the platform default (cp1252 on
Windows). `risk.py` parses the `-z` rename stream by position (status, then old and new path for
`R`), so odd names cannot be misread. Before the fix, a non-ASCII path was written to the CSV
quoted and escaped (`"src/naÃ¯ve.py"`) and then dropped as "not at HEAD", and the HEAD
file list was mis-decoded on Windows. `tests/test_nonascii_paths.py` builds a temp repo with
non-ASCII, uppercase and renamed paths and checks all of this.

Express is the one sample repo with non-ASCII paths, for example `test/fixtures/snow ☃/.gitkeep`
and `examples/downloads/files/utf-8 한中日.txt`. They sit under `test/` and `examples/`, which
are excluded from scoring, so they do not appear in any output, and the express scores are the
same before and after the fix. Only the commits CSV changed: eight rows now hold the real UTF-8
path instead of the escaped form. The flask, requests and black samples contain only ASCII paths.

**Example: a tie at the cutoff.** With `maxFilesReturned = 3` and these scored files:

| path | riskScore | churn |
|---|---|---|
| `src/b.py` | 61.2 | 40 |
| `src/Z.py` | 52.0 | 30 |
| `src/a.py` | 52.0 | 30 |
| `src/c.py` | 52.0 | 12 |
| `src/d.py` | 30.4 | 90 |

`b.py` is first on risk. Three files tie at 52.0, so churn decides: `Z.py` and `a.py` (30) come
before `c.py` (12). `Z.py` and `a.py` tie again, so the path decides, by code point: `Z` (U+005A)
is before `a` (U+0061), so `Z.py` then `a.py`. The returned list is `b.py`, `Z.py`, `a.py`, and
`c.py` and `d.py` are cut, even though `d.py` has the most commits. A locale-aware or
case-insensitive sort would put `a.py` before `Z.py`, which is exactly the parity failure to
test. `summary` still reports `filesScored: 5` and `filesReturned: 3`, with `averageRisk` taken
over all five files.

**Summary.** Computed over **every scored file, before the cut**:

| Field | Value |
|---|---|
| `filesScored` | number of scored files |
| `filesReturned` | `min(filesScored, maxFilesReturned)`, the length of `files` |
| `high`, `medium`, `low` | exact counts by `riskLevel`, using the rounded risk (they sum to `filesScored`) |
| `unreliable` | exact count of scored files with `reliable: false` |
| `averageRisk` | mean of the **unrounded** risk over all scored files, rounded to 1 decimal (`0.0` if none), using the rounding rule above |

Each file, in the order above:

| Field | Value |
|---|---|
| `path` | current path |
| `riskScore` | the file's `risk` |
| `riskLevel` | `"high"`, `"medium"` or `"low"` |
| `reliable` | boolean, same rule as above |
| `reasons` | same list |
| `churnHistory` | the last `N` months (default 12) ending at the latest month of the history used, oldest first, `commits: 0` for quiet months, identical month list for every file |
| `ownership` | the `owners` list with `name` renamed `author` and without `commits`: `[{ "author", "percent" }]` |
| `coChanged` | up to 10 regular partner paths, strongest first: sort by Jaccard `pair(f,g) / (cc(f) + cc(g) − pair(f,g))` descending, then `pair` descending, then path |

Lists are always present and `[]` when empty, never `null`. `risk.py` prints a summary to stdout
(weights, rows read, files scored, the top 15) and, with the optional second argument, writes the
CSV above.

## 9. Worked example: `src/flask/json/provider.py` (full history)

Run: `python risk.py flask_commits.csv --repo repos/flask` (24 scored files, 3,828 commits used).

**Caps.** The 24 churn values sorted ascending: the index is `int(0.95 × 23) = int(21.85) = 21`,
so `churn_cap = 182`. The 24 partner counts give `partner_cap = 17`.

**Churn.** The file has 12 commits (2022-07-13 to 2026-06-10), none by bots:
`s_churn = min(1, 12 / 182) = 0.06593…` → `0.066`.

**Ownership.** Authors: David Lord 11 commits, pgjones 1. `n_owned = 12`.
Ranking by `(−share, −commits, name)`: David Lord first, `top_share = 11/12 = 0.91667` → `0.917`.
Fade-in: `min(1, 12 / 20) = 0.6`, so `s_own = 0.91667 × 0.6 = 0.55` → `0.55`.

**Coupling.** Pairs with this file and their co-change counts (commits of ≤ 30 files): `sansio/app.py` 9,
`helpers.py` 6, `sansio/blueprints.py` 6, `sansio/scaffold.py` 6 are at or above the minimum of 5; 17
other files changed with it 2 to 4 times (below the minimum) and the remaining 2 never did. So `partners = 4` and
`s_coup = 4 / 17 = 0.23529…` → `0.235`.

**Risk.** `100 × (0.4 × 0.065934 + 0.3 × 0.55 + 0.3 × 0.235294) = 100 × (0.026374 + 0.165 + 0.070588)
= 26.1962` → **26.2**. `26.2 < 40` → `LOW`. `churn = 12 ≥ 10` → `reliable = true`.

**Reasons.** `churn_score 0.066 < 0.8` no; `top_share 0.917 ≥ 0.5` yes → "Top owner has 92% of
commits"; `coupling 0.235 < 0.8` no; `12 ≥ 10` no limited-history reason. →
`["Top owner has 92% of commits"]`.

**Co-change order.** With `cc` counts 12 (this file), 55 (`scaffold`), 102 (`blueprints`), 279
(`helpers`), 465 (`sansio/app`): Jaccard `scaffold` 6/(12+55−6) = 0.0984, `blueprints`
6/(12+102−6) = 0.0556, `helpers` 6/(12+279−6) = 0.0211, `sansio/app` 9/(12+465−9) = 0.0192.

**`--json` entry** (`churnHistory` shortened; the real one has 52 months, 2022-07 … 2026-10):

```json
{
  "path": "src/flask/json/provider.py", "risk": 26.2, "level": "LOW", "churn": 12, "partners": 4,
  "topOwner": { "name": "David Lord", "share": 0.917 },
  "signals": { "churn": 0.066, "ownership": 0.55, "coupling": 0.235 },
  "reliable": true,
  "reasons": ["Top owner has 92% of commits"],
  "owners": [ { "name": "David Lord", "commits": 11, "percent": 91.7 },
              { "name": "pgjones", "commits": 1, "percent": 8.3 } ],
  "churnHistory": [ { "month": "2022-07", "commits": 1 }, { "month": "2022-08", "commits": 1 },
                    { "month": "2022-09", "commits": 0 }, "…", { "month": "2026-10", "commits": 0 } ]
}
```

**`--frontend-json` entry** (12 months, 2025-11 … 2026-10; only 2026-06 has a commit):

```json
{
  "path": "src/flask/json/provider.py", "riskScore": 26.2, "riskLevel": "low", "reliable": true,
  "reasons": ["Top owner has 92% of commits"],
  "churnHistory": [ { "month": "2025-11", "commits": 0 }, "…", { "month": "2026-06", "commits": 1 },
                    "…", { "month": "2026-10", "commits": 0 } ],
  "ownership": [ { "author": "David Lord", "percent": 91.7 }, { "author": "pgjones", "percent": 8.3 } ],
  "coChanged": [ "src/flask/sansio/scaffold.py", "src/flask/sansio/blueprints.py",
                 "src/flask/helpers.py", "src/flask/sansio/app.py" ]
}
```

Reference results for regression checks: Flask 24 files, `src/flask/sansio/app.py` 79.1 (79.4 with
`--until 2024-01-01`); Requests 20 files, `src/requests/models.py` 80.9.

## 10. Running the pipeline from a service

**Requirements.** Python 3.11 (reference numbers produced with 3.11.9; the code needs 3.9+ for
`str.removesuffix`) and `git` on the PATH (tested with 2.50.1). Install the packages with
`pip install -r backend/requirements-scoring.txt` (`GitPython==3.2.1`, `gitdb==4.0.12`,
`smmap==5.0.3`). Only `extract_commits.py` needs a third-party package (GitPython);
`risk.py`, `ownership.py`, `cochange.py` and `churn.py` use the standard library only. Set
`PYTHONIOENCODING=utf-8` (and ideally `PYTHONUTF8=1`) for every Python process: author names such
as "Łukasz" cannot be printed by the default Windows console encoding. `risk.py` also
reconfigures its own stdout to UTF-8.

**Steps** (the backend runs exactly these; each is an argument list, never a shell string):

1. Get a full clone with a branch checked out, or refresh the cached one:
   - new: `git clone --quiet -- https://github.com/<owner>/<repo>.git <repos>/<owner>/<repo>`
   - cached: `git -C <clone> fetch --prune origin`, then `git -C <clone> reset --hard @{upstream}`
2. `python extract_commits.py <clone> <work>/commits.csv`
   Input: the clone. Output: `commits.csv` (section 1), plus a short summary on stdout.
3. `python risk.py <work>/commits.csv --repo <clone> --frontend-json <work>/frontend.json --months 12`
   Inputs: `commits.csv`, the clone (for renames and the HEAD file list), `config/weights.json`
   (read from next to `risk.py`; do not move the script away from `config/`). Output: `frontend.json`
   (section 8.3). Optional: `--json <file>` for the section 3.2 shape, a positional `<out.csv>`,
   `--until YYYY-MM-DD`, and `--exclude-dirs a,b` for per-run folder exclusions.
4. Read `frontend.json` and return it as the job result. Use one working folder per job and delete
   it afterwards; the clone is the only cache.

Both scripts are CPU-light; the clone dominates the run time (about 2 minutes for Flask, Requests
or Express), while extraction and scoring together take 5 to 20 seconds. `risk.py` exits non-zero
on failure; treat a missing or unparsable `frontend.json` as a failed job.
