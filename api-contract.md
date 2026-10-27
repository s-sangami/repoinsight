# RepoInsight API Contract (v0.1, draft)

Owners: Sangami (Python scoring, reference numbers), Vasuki (Spring Boot API), Yuva (frontend)
Status: draft, to be agreed at Week 3 Day 5. Any change after that is announced to all three before it is merged.

---

## 1. General rules

| Rule | Value |
|---|---|
| Format | JSON, UTF-8 |
| Base path | `/api/v1` |
| File paths | Repo-relative, forward slashes, e.g. `src/flask/helpers.py` |
| Dates | ISO 8601 in UTC, e.g. `2023-12-14T09:30:00Z` |
| Scores | 0 to 100, rounded to 1 decimal |
| Shares / normalized signals | 0 to 1, rounded to 3 decimals |
| Percentages (`owners[].percent`) | 0 to 100, rounded to 1 decimal |
| Counts | Integers |
| Missing value | `null`, never omitted, never `0` as a stand-in |
| Field names | `camelCase` |
| Parity tolerance (Python vs Java) | ±0.1 on scores, ±0.001 on shares, exact on counts |

All responses that describe one repo include a `meta` block:

```json
"meta": {
  "repo": "pallets/flask",
  "historyUntil": "2024-01-01",
  "lastCommitUsed": "2023-12-14T16:58:13Z",
  "commitsUsed": 3623,
  "filesScored": 24,
  "configVersion": "weights-v0.1",
  "generatedAt": "2026-10-26T23:31:54Z"
}
```

`historyUntil` is `null` when the full history is used.

---

## 2. Shared scoring config

Both Python and Spring Boot read the same file: `config/weights.json`. Neither side hard-codes weights or thresholds.

```json
{
  "version": "weights-v0.1",
  "weights": { "churn": 0.4, "ownership": 0.3, "coupling": 0.3 },
  "capPercentile": 95,
  "riskLevels": { "high": 65.0, "medium": 40.0 },
  "minCommitsForReliableScore": 10,
  "ownershipFadeInCommits": 20,
  "maxFilesPerCommit": 30,
  "minCoChangeSupport": 5,
  "reasonThreshold": 0.8,
  "excluded": {
    "sourceExtensions": [".py", ".js", ".jsx", ".ts", ".tsx", ".java", ".kt", ".go", ".rb", ".rs",
                         ".c", ".cc", ".cpp", ".h", ".hpp", ".cs", ".php", ".swift", ".scala"],
    "dirs": ["test", "tests", "testsuite", "testing_utils", "docs", "doc", "examples", "example",
             "packages", "vendor", "vendored", "third_party", "build", "dist"],
    "filePrefixes": ["test_"],
    "fileSuffixes": ["_test.py", "_tests.py"],
    "fileNames": ["conftest.py"]
  }
}
```

Settings:

| Key | Meaning |
|---|---|
| `weights` | Weight of each signal in the formula; they sum to 1. |
| `capPercentile` | Each signal is divided by its value at this percentile of the scored files and capped at 1. |
| `riskLevels` | Minimum risk for `HIGH` and for `MEDIUM`; anything lower is `LOW`. |
| `minCommitsForReliableScore` | Files with fewer commits than this get `reliable: false`. |
| `ownershipFadeInCommits` | The ownership signal is scaled down linearly for files with fewer commits than this. |
| `maxFilesPerCommit` | Commits touching more files than this are ignored for co-change (bulk renames, format sweeps). |
| `minCoChangeSupport` | Two files count as coupled only after changing together in at least this many commits. |
| `reasonThreshold` | A normalized signal at or above this value adds a human-readable reason. |
| `excluded.sourceExtensions` | Only files with one of these extensions are scored (docs, changelogs, configs, lockfiles drop out here). |
| `excluded.dirs` | A file is skipped if any directory in its path has one of these names (tests, docs, examples, vendored code, build output). |
| `excluded.filePrefixes` | Files whose name starts with one of these are skipped (test files). |
| `excluded.fileSuffixes` | Files whose name ends with one of these are skipped (test files). |
| `excluded.fileNames` | Files with exactly one of these names are skipped. |

All exclusion matching is case-insensitive on the repo-relative path. Files that no longer exist at HEAD are also dropped.

Formula: `risk = 100 × (w.churn × churn + w.ownership × ownership + w.coupling × coupling)`, where each signal is normalized to 0–1 and capped at the 95th-percentile file.

Risk levels (provisional, tuned in Weeks 5–7):

| Level | Rule |
|---|---|
| `HIGH` | risk ≥ 65.0 |
| `MEDIUM` | 40.0 ≤ risk < 65.0 |
| `LOW` | risk < 40.0 |

---

## 3. Endpoints

### 3.1 `GET /api/v1/repos`
Repos available to the UI.

```json
{
  "repos": [
    { "id": "pallets/flask", "name": "Flask", "filesScored": 24, "lastAnalyzed": "2026-10-27T05:00:00Z" },
    { "id": "psf/requests", "name": "Requests", "filesScored": 20, "lastAnalyzed": "2026-10-27T05:00:00Z" }
  ]
}
```

### 3.2 `GET /api/v1/repos/{repoId}/files`
Ranked list of scored source files, highest risk first.

Query parameters: `until` (date, optional), `level` (`HIGH|MEDIUM|LOW`, optional), `limit` (default 50).

```json
{
  "meta": { "...": "see section 1" },
  "files": [
    {
      "path": "src/flask/sansio/app.py",
      "risk": 79.4,
      "level": "HIGH",
      "churn": 462,
      "partners": 20,
      "topOwner": { "name": "Armin Ronacher", "share": 0.314 },
      "signals": { "churn": 1.0, "ownership": 0.314, "coupling": 1.0 },
      "reliable": true,
      "reasons": ["High churn: 462 commits", "Changes with 20 other files"],
      "owners": [
        { "name": "Armin Ronacher", "commits": 145, "percent": 31.4 },
        { "name": "David Lord", "commits": 102, "percent": 22.1 },
        { "name": "pgjones", "commits": 19, "percent": 4.1 },
        { "name": "Ron DuPlain", "commits": 15, "percent": 3.2 },
        { "name": "defuz", "commits": 10, "percent": 2.2 },
        { "name": "Others", "commits": 171, "percent": 37.0 }
      ],
      "churnHistory": [
        { "month": "2010-07", "commits": 36 },
        { "month": "2010-08", "commits": 1 },
        "... 158 more months ...",
        { "month": "2023-11", "commits": 2 },
        { "month": "2023-12", "commits": 1 }
      ]
    },
    {
      "path": "src/flask/helpers.py",
      "risk": 78.4,
      "level": "HIGH",
      "churn": 274,
      "partners": 18,
      "topOwner": { "name": "Armin Ronacher", "share": 0.278 },
      "signals": { "churn": 1.0, "ownership": 0.278, "coupling": 1.0 },
      "reliable": true,
      "reasons": ["High churn: 274 commits", "Changes with 18 other files"],
      "owners": [
        { "name": "Armin Ronacher", "commits": 76, "percent": 27.8 },
        { "name": "David Lord", "commits": 65, "percent": 23.8 },
        { "name": "Ron DuPlain", "commits": 13, "percent": 4.8 },
        { "name": "pgjones", "commits": 10, "percent": 3.7 },
        { "name": "Markus Unterwaditzer", "commits": 9, "percent": 3.3 },
        { "name": "Others", "commits": 100, "percent": 36.6 }
      ],
      "churnHistory": [
        { "month": "2010-07", "commits": 25 },
        { "month": "2010-08", "commits": 2 },
        "... 158 more months ...",
        { "month": "2023-11", "commits": 3 },
        { "month": "2023-12", "commits": 2 }
      ]
    }
  ]
}
```

Example values are real, from the Flask run with `--until 2024-01-01` (`python risk.py flask_commits.csv --repo repos/flask --until 2024-01-01 --json ...`). `commitsUsed` counts distinct commits. `risk.py --json` writes this shape. `churnHistory` is shortened here; the real output has every month (162 for these two files).

Field notes:
- `strength` (co-change, used in 3.3 and 3.5): the Jaccard index, `together / (commitsA + commitsB − together)`, where `together` is the number of commits that changed both files and `commitsA`, `commitsB` are the commits (within the co-change rules) that changed each file. Range 0–1, rounded to 3 decimals.
- `churn`: commits touching the file, joined across renames.
- `partners`: number of other source files it regularly changes with.
- `topOwner`: the person with the highest share of the file's non-bot commits. Ties are broken by most commits, then by name alphabetically, so the result is deterministic. A person's name is their most-used author name (ties alphabetical). `null` when only bots touched the file.
- `signals`: the normalized, capped 0–1 inputs to the formula, so the UI can explain the score.
- `reliable`: `false` when the file has fewer than `minCommitsForReliableScore` commits. The UI should show the score with a "limited history" note.
- `reasons`: short, human-readable strings with real numbers. For each signal with a normalized value ≥ `reasonThreshold` one reason is added: churn gives "High churn: N commits", ownership gives "Top owner has P% of commits" (P = `topOwner.share` × 100, rounded to a whole number), coupling gives "Changes with N other files" (N = `partners`). A file with fewer than `minCommitsForReliableScore` commits also gets "Limited history: N commits". `[]` when none apply. Optional for the UI to show.
- `owners`: up to 5 people by commits (same tie-breaker as `topOwner`), plus an `{"name": "Others", ...}` entry summing everyone else when there are more than 5. `percent` is 0–100 of the file's non-bot commits; bots are not listed. `[]` when only bots touched the file.
- `churnHistory`: commits per calendar month (UTC), oldest first, joined across renames like `churn`. It runs from the file's first commit month to the last month of history used, and months with no commits are included with `commits: 0`, so the values always sum to `churn`.

### 3.3 `GET /api/v1/repos/{repoId}/files/detail?path={path}`
One file in detail. The path is passed as a query parameter because it contains slashes.

```json
{
  "meta": { "...": "see section 1" },
  "file": {
    "path": "src/flask/helpers.py",
    "risk": 78.4,
    "level": "HIGH",
    "churn": 274,
    "firstCommit": "2010-07-02T18:20:58Z",
    "lastCommit": "2023-12-14T16:58:13Z",
    "previousPaths": ["flask/helpers.py"],
    "signals": { "churn": 1.0, "ownership": 0.278, "coupling": 1.0 },
    "owners": [
      { "name": "Armin Ronacher", "commits": 76, "share": 0.278 }
    ],
    "coChange": [
      { "path": "src/flask/sansio/app.py", "together": 89, "strength": 0.142 }
    ],
    "reliable": true,
    "reasons": ["High churn: 274 commits", "Changes with 18 other files"]
  }
}
```

Values are real (Flask, `--until 2024-01-01`). `strength` is the Jaccard index from `cochange.py`: together / (commits of A + commits of B − together).

### 3.4 `GET /api/v1/repos/{repoId}/files/owners`
Owners per file, or files per owner when `?owner={name}` is given.

```json
{
  "meta": { "...": "see section 1" },
  "owners": [
    {
      "path": "src/flask/cli.py",
      "owners": [ { "name": "David Lord", "commits": 64, "share": 0.374 } ]
    }
  ]
}
```

### 3.5 `GET /api/v1/repos/{repoId}/co-change`
File pairs that change together. Query parameter: `minTogether` (default from config).

```json
{
  "meta": { "...": "see section 1" },
  "pairs": [
    { "a": "src/flask/sansio/app.py", "b": "src/flask/helpers.py", "together": 89, "strength": 0.142 }
  ]
}
```

Pairs are unordered; `a` is always the alphabetically smaller path, so each pair appears once.

### 3.6 `GET /api/v1/config`
Returns `config/weights.json` as-is, so the UI can show the formula and thresholds.

---

## 4. Errors

```json
{
  "error": {
    "code": "REPO_NOT_FOUND",
    "message": "No analysis found for repo 'pallets/flaskk'."
  }
}
```

| HTTP | `code` | When |
|---|---|---|
| 400 | `BAD_PARAMETER` | Invalid `until`, `level`, `limit` or path |
| 404 | `REPO_NOT_FOUND` | Repo not analyzed |
| 404 | `FILE_NOT_FOUND` | Path not among scored files (may be excluded as test/doc/config) |
| 500 | `INTERNAL_ERROR` | Anything else |

---

## 5. Who checks what

- **Sangami:** Python outputs are the reference. Provides sample JSON for Flask and Requests in this shape so Yuva can build screens before the endpoints exist.
- **Vasuki:** Endpoints return exactly this shape. Parity script compares his JSON to the Python outputs within the tolerances in section 1.
- **Yuva:** UI reads only these fields, shows `level` labels from the config thresholds, and handles `reliable: false` and `null` values.

## 6. Open questions

1. Are the risk-level thresholds (65 / 40) acceptable as a starting point?
2. Is `minCommitsForReliableScore = 10` sensible?
3. Should owners be identified by name only, or name plus a stable ID (merging duplicate author names/emails)?
4. Does the chatbot need its own endpoint here, or is that a separate contract?
5. Do validation results (correlation, hit rate) need an endpoint, or are they report-only?

## 7. Known limitation

File splits are not captured by rename tracking. Example: `src/requests/models.py` shows 735 commits versus `git log --follow`'s 832, because 97 early commits belong to `core.py`, which `models.py` was split from. `src/flask/app.py` shows only post-split commits; its earlier history is credited to `sansio/app.py`.
