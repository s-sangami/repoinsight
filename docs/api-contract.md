# RepoInsight API Contract (v0.1, draft)

Owners: Sangami (Python scoring, reference numbers), Vasuki (Spring Boot API), Yuva (frontend)
Status: draft, to be agreed at Week 3 Day 5. Any change after that is announced to all three before it is merged.

---

## 1. General rules

| Rule | Value |
|---|---|
| Format | JSON, UTF-8 |
| Base path | `/api` |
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
  "version": "weights-v0.2",
  "weights": { "churn": 0.4, "ownership": 0.3, "coupling": 0.3 },
  "capPercentile": 95,
  "riskLevels": { "high": 65.0, "medium": 40.0 },
  "minCommitsForReliableScore": 10,
  "ownershipFadeInCommits": 20,
  "maxFilesPerCommit": 30,
  "minCoChangeSupport": 5,
  "reasonThreshold": 0.8,
  "ownershipReasonShare": 0.5,
  "maxFilesReturned": 200,
  "excluded": {
    "sourceExtensions": [".py", ".js", ".jsx", ".ts", ".tsx", ".java", ".kt", ".go", ".rb", ".rs",
                         ".c", ".cc", ".cpp", ".h", ".hpp", ".cs", ".php", ".swift", ".scala"],
    "dirs": ["test", "tests", "testing", "__tests__", "testsuite", "testing_utils", "docs", "doc",
             "examples", "example", "packages", "vendor", "vendored", "third_party", "build", "dist"],
    "filePrefixes": ["test_"],
    "fileSuffixes": ["_test.py", "_tests.py", "_test.go", ".test.ts", ".test.tsx", ".test.js",
                     ".spec.ts", ".spec.js"],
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
| `reasonThreshold` | A normalized churn or coupling signal at or above this value adds a human-readable reason. |
| `ownershipReasonShare` | When the top owner's share of commits is at least this value, the reason "Top owner has N% of commits" is added. |
| `maxFilesReturned` | The frontend response (section 4) returns at most this many files, highest risk first. The `summary` object still covers every scored file. |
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

### 3.1 `GET /api/repos`
Repos available to the UI.

```json
{
  "repos": [
    { "id": "pallets/flask", "name": "Flask", "filesScored": 24, "lastAnalyzed": "2026-10-27T05:00:00Z" },
    { "id": "psf/requests", "name": "Requests", "filesScored": 20, "lastAnalyzed": "2026-10-27T05:00:00Z" }
  ]
}
```

### 3.2 `GET /api/repos/{repoId}/files`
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
- `reasons`: short, human-readable strings with real numbers. A churn signal ≥ `reasonThreshold` gives "High churn: N commits"; a coupling signal ≥ `reasonThreshold` gives "Changes with N other files" (N = `partners`); a top-owner share ≥ `ownershipReasonShare` gives "Top owner has P% of commits" (P = `topOwner.share` × 100, rounded to a whole number). A file with fewer than `minCommitsForReliableScore` commits also gets "Limited history: N commits". `[]` when none apply. Optional for the UI to show.
- `owners`: up to 5 people by commits (same tie-breaker as `topOwner`), plus an `{"name": "Others", ...}` entry summing everyone else when there are more than 5. `percent` is 0–100 of the file's non-bot commits; bots are not listed. `[]` when only bots touched the file.
- `churnHistory`: commits per calendar month (UTC), oldest first, joined across renames like `churn`. It runs from the file's first commit month to the last month of history used, and months with no commits are included with `commits: 0`, so the values always sum to `churn`.

### 3.3 `GET /api/repos/{repoId}/files/detail?path={path}`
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

### 3.4 `GET /api/repos/{repoId}/files/owners`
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

### 3.5 `GET /api/repos/{repoId}/co-change`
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

### 3.6 `GET /api/config`
Returns `config/weights.json` as-is, so the UI can show the formula and thresholds.

### 3.7 `GET /api/repos/{owner}/{repo}/onboarding`

Replaces `GET /api/onboarding?repoUrl=...` (a placeholder mock). That route is **removed**, not deprecated: the frontend only reads `src/mock/analysis.js` and never called it. The repo must have been analysed (`POST /api/analyze`). `{owner}/{repo}` is matched case-insensitively. Responses are `Cache-Control: no-store`. The guide is built from what analysis and indexing stored, never generated per request, so it is safe to poll.

The index state is only in `indexStatus.state`:

| `indexStatus.state` | When | Content |
|---|---|---|
| `ready` | the newest ready index run exists | full guide (`overview` may still be `null`, see below) |
| `pending` | an index run is in progress | no guide: `guide`, `overview`, `commitSha` are `null`, lists are `[]`. Poll again in a few seconds |
| `failed` | the index run failed | as `pending`; `indexStatus.error` is a short message, never a stack trace (for example "No Python files or README were found to index." for a repo with neither) |
| `not_indexed` | a scored result exists but there is no index row at all | `overview` is `null`; `riskyFiles` and `whoToAsk` come from the scored result; `guide` says the repo is not indexed yet |

(`pending`, `ready` and `failed` are the only values the `repo_index_status` table allows; `not_indexed` is added by this endpoint.)

Fields (always all present):

| Field | Type | Notes |
|---|---|---|
| `repo` | string | `owner/repo` as in the request |
| `commitSha` | string or null | commit the risky files and owners were scored at |
| `resultStale` | boolean | `true` when `commitSha` differs from `indexStatus.commitSha` (a newer run is pending or failed, or the old result was evicted). Show "may be slightly out of date" |
| `indexStatus` | object | `{ state, commitSha, fileCount, chunkCount, error, updatedAt }`; all but `state` can be `null` |
| `overview` | string or null | one paragraph written once by a language model at index time, then sanitised (HTML, links, images and unlisted file names removed). `null` if no model key, the call failed, or not ready |
| `overviewModel` | string or null | model that wrote `overview` |
| `riskyFiles` | array | top 10 by risk: `{ path, riskScore, riskLevel, reliable, reasons[], topOwner, ownership[{author, percent}], coChanged[] }`. Test paths and the repo's muted files are left out |
| `whoToAsk` | array | at most 5: `{ author, files[] }`; each risky file counts once, for its top owner (never "Others" or a bot) |
| `guide` | string or null | the same content as Markdown, built from the fields above |
| `note` | string | fixed disclaimer: the overview is AI-generated; scores and owners are computed from git history |

Render `guide` with a Markdown renderer that does not allow raw HTML.

Only `overview` is model-written. Every number and name elsewhere is copied from the stored scoring result, so it matches the dashboard.

**`ready` can still have `overview: null`.** The overview is generated once, just before the index is marked ready, and is stored with it. If there is no model key, the model call failed or timed out, or the answer had no complete sentence, the index is still `ready` and `overview` and `overviewModel` are `null`. The guide then says no overview is available (it never prints "null"). The frontend must render the guide without an overview and may refresh once after it first sees `ready`, but must not wait for one: it will not appear later for the same commit. The overview always ends on a full sentence (at most 2000 characters); older stored text that was cut off mid-sentence is trimmed to its last full sentence when served.

`ready`:
```json
{
  "repo": "acme/widgets",
  "commitSha": "9f2c4a7e1b3d5f60718293a4b5c6d7e8f9a0b1c2",
  "resultStale": false,
  "indexStatus": { "state": "ready", "commitSha": "9f2c4a7e1b3d5f60718293a4b5c6d7e8f9a0b1c2",
                   "fileCount": 48, "chunkCount": 612, "error": null, "updatedAt": "2026-12-12T09:30:00Z" },
  "overview": "Widgets is a small Python library for building configurable dashboard widgets.",
  "overviewModel": "gemini-3.8-flash",
  "riskyFiles": [
    { "path": "src/widgets/render.py", "riskScore": 81.2, "riskLevel": "high", "reliable": true,
      "reasons": ["High churn: 120 commits"], "topOwner": "Priya Raman",
      "ownership": [{ "author": "Priya Raman", "percent": 62.0 }, { "author": "Tom Becker", "percent": 38.0 }],
      "coChanged": ["src/widgets/plugins.py"] }
  ],
  "whoToAsk": [ { "author": "Priya Raman", "files": ["src/widgets/render.py"] } ],
  "guide": "# Onboarding guide for acme/widgets\n\n## Overview\n\nWidgets is a small Python library ...",
  "note": "The overview is AI-generated and may be inaccurate. Risk scores, owners and file lists are computed from git history, not written by a model."
}
```

`pending` (`failed` is the same with `"state": "failed"` and a message in `error`, e.g. `"Indexing failed unexpectedly."`):
```json
{
  "repo": "acme/widgets", "commitSha": null, "resultStale": false,
  "indexStatus": { "state": "pending", "commitSha": "9f2c4a7e1b3d5f60718293a4b5c6d7e8f9a0b1c2",
                   "fileCount": null, "chunkCount": null, "error": null, "updatedAt": "2026-12-12T09:30:00Z" },
  "overview": null, "overviewModel": null, "riskyFiles": [], "whoToAsk": [], "guide": null,
  "note": "The overview is AI-generated and may be inaccurate. ..."
}
```

`not_indexed`:
```json
{
  "repo": "acme/widgets",
  "commitSha": "9f2c4a7e1b3d5f60718293a4b5c6d7e8f9a0b1c2",
  "resultStale": false,
  "indexStatus": { "state": "not_indexed", "commitSha": null, "fileCount": null, "chunkCount": null,
                   "error": null, "updatedAt": null },
  "overview": null, "overviewModel": null,
  "riskyFiles": [ { "path": "src/widgets/render.py", "riskScore": 81.2, "riskLevel": "high", "reliable": true,
                    "reasons": ["High churn: 120 commits"], "topOwner": "Priya Raman",
                    "ownership": [{ "author": "Priya Raman", "percent": 62.0 }], "coChanged": [] } ],
  "whoToAsk": [ { "author": "Priya Raman", "files": ["src/widgets/render.py"] } ],
  "guide": "# Onboarding guide for acme/widgets\n\n## Overview\n\n_This repository is not indexed yet, so there is no overview. ..._",
  "note": "The overview is AI-generated and may be inaccurate. ..."
}
```

Errors (flat body `{ "code", "message" }`; `retryAfterSeconds` is only added for `RATE_LIMITED` and `LLM_UNAVAILABLE`):
- `404 REPO_NOT_FOUND`: no stored result for the repo. `{ "code": "REPO_NOT_FOUND", "message": "No analysis was found for 'acme/widgets'. Analyse it first." }` (`REPO_NOT_INDEXED` belongs to the chat endpoint, not this one.)
- `400 BAD_PARAMETER`: invalid owner or repo name.

---

## 4. Frontend response

The single payload the UI renders for one analyzed repo. `risk.py --frontend-json <file> [--months N]` writes it; Spring Boot returns it as the `result` of a finished analysis job (4.1).

```json
{
  "repo": "pallets/flask",
  "analyzedAt": "2026-10-27T08:41:03Z",
  "summary": {
    "filesScored": 24,
    "filesReturned": 24,
    "high": 4,
    "medium": 9,
    "low": 11,
    "unreliable": 1,
    "averageRisk": 44.8
  },
  "files": [
    {
      "path": "src/flask/sansio/app.py",
      "riskScore": 79.1,
      "riskLevel": "high",
      "reliable": true,
      "reasons": ["High churn: 477 commits", "Changes with 20 other files"],
      "churnHistory": [
        { "month": "2025-11", "commits": 0 },
        { "month": "2025-12", "commits": 0 },
        { "month": "2026-01", "commits": 2 },
        "... 8 more months ...",
        { "month": "2026-10", "commits": 1 }
      ],
      "ownership": [
        { "author": "Armin Ronacher", "percent": 30.4 },
        { "author": "David Lord", "percent": 23.5 },
        { "author": "pgjones", "percent": 4.2 },
        { "author": "Ron DuPlain", "percent": 3.1 },
        { "author": "defuz", "percent": 2.1 },
        { "author": "Others", "percent": 36.7 }
      ],
      "coChanged": [
        "src/flask/helpers.py",
        "src/flask/sansio/blueprints.py",
        "src/flask/ctx.py",
        "..."
      ]
    }
  ]
}
```

Real values from the full-history Flask run (`flask_frontend.json`), shortened where marked.

`files` is sorted by `riskScore` descending, then `churn` descending, then path ascending (Unicode code-point order, case-sensitive; see `scoring-method.md` 8.3) and holds at most `maxFilesReturned` entries (section 2). For repos with more scored files than that, the lowest-risk files are left out.

`summary` is computed over **every scored file, before that cut**, so the UI can show whole-repo totals even when `files` is capped:

| Field | Meaning |
|---|---|
| `filesScored` | Number of files that were scored |
| `filesReturned` | Number of entries in `files` (`min(filesScored, maxFilesReturned)`); if smaller than `filesScored`, the list was capped |
| `high`, `medium`, `low` | Count of scored files at each risk level (`high + medium + low = filesScored`) |
| `unreliable` | Count of scored files with `reliable: false` |
| `averageRisk` | Mean of the unrounded risk over all scored files, rounded to one decimal (`0.0` if none) |

Scores, levels and the per-file fields are not affected by the cap.

A file with limited history (real values from `requests_frontend.json`; `churnHistory` shortened). It has two owners, so there is no "Others", and no co-changing partners, so `coChanged` is `[]`:

```json
{
  "path": "src/requests/_types.py",
  "riskScore": 9.8,
  "riskLevel": "low",
  "reliable": false,
  "reasons": ["Top owner has 86% of commits", "Limited history: 7 commits"],
  "churnHistory": [
    "... 9 more months ...",
    { "month": "2026-07", "commits": 0 },
    { "month": "2026-08", "commits": 0 },
    { "month": "2026-09", "commits": 0 }
  ],
  "ownership": [
    { "author": "Nate Prewitt", "percent": 85.7 },
    { "author": "Sebastian Meyer", "percent": 14.3 }
  ],
  "coChanged": []
}
```

A file only bots touched has an empty `ownership` (illustrative; none of the four sample repos has one): `"ownership": []`.

| Field | Rule |
|---|---|
| `repo` | `owner/name` |
| `analyzedAt` | When the analysis ran, ISO 8601 UTC |
| `files` | Every scored file, highest risk first |
| `riskScore` | Same value as `risk` in 3.2 (0–100, 1 decimal) |
| `riskLevel` | `high`, `medium` or `low` (lowercase), from `riskLevels` in the config |
| `reliable` | Boolean, always present. `true` when the file has at least `minCommitsForReliableScore` commits (same rule as 3.2 and as the "Limited history" reason); `false` exactly when `reasons` contains "Limited history: N commits". The UI shows the score with a "limited history" note when it is `false` |
| `reasons` | Same strings and rules as 3.2 |
| `churnHistory` | The last N calendar months of the history used (N = `--months`, default 12), oldest first, `commits: 0` for quiet months. Every file has the same months |
| `ownership` | The `owners` list from 3.2 (top 5 people, then "Others"), with `name` renamed to `author`; `percent` 0–100. **"Others" is not always present**: it appears only when more than 5 people touched the file, so show whatever entries are there. **`ownership` can be `[]`** when only bots touched the file |
| `coChanged` | Up to 10 partner paths, strongest Jaccard co-change first (ties: more commits together, then path) |

Lists are always present and `[]` when empty, never `null`.

### 4.1 Analysis jobs

Cloning dominates the run time: about 2 minutes for Flask, Requests or Express, while history extraction and scoring together take 5 to 20 seconds. Analysis is therefore asynchronous.

`POST /api/analyze` starts a job and returns **202 Accepted**:

```json
{ "jobId": "3f2c9a10-6b1e-4d8e-9a77-1c2d3e4f5a6b" }
```

**Request body.** `POST /api/analyze` takes a JSON body with one field:

| Field | Type | Required | Description |
|---|---|---|---|
| `repoUrl` | string | yes | `https://github.com/{owner}/{repo}`. Only `https://github.com/` URLs are accepted. A trailing `.git` or `/` is allowed and surrounding whitespace is trimmed. |

```json
{ "repoUrl": "https://github.com/pallets/flask" }
```

Other fields are ignored. A missing body, a missing or blank `repoUrl`, a URL that does not match, or malformed JSON returns 400 `BAD_PARAMETER`. If the GitHub repository does not exist, the request fails with 404 `REPO_NOT_FOUND` and no job is created, when no analysis of that repo is already running; clients must handle this on the POST itself, not only as a failed job. If an analysis of the same repo is already running, the existing `jobId` is returned (202) and GitHub is not called again.

`GET /api/analyze/{jobId}` returns the job state:

```json
{ "status": "queued" }
{ "status": "running" }
{ "status": "done", "result": { "repo": "pallets/flask", "analyzedAt": "...", "files": [ "..." ] } }
{ "status": "failed", "error": { "code": "ANALYSIS_TIMEOUT", "message": "Analysis did not finish within the time limit." } }
{ "status": "failed", "error": { "code": "RATE_LIMITED", "message": "GitHub rate limit reached.", "retryAfterSeconds": 600 } }
```

| Field | Present when |
|---|---|
| `status` | Always: `queued`, `running`, `done` or `failed` |
| `result` | Only when `status` is `done`; the frontend response above |
| `error` | Only when `status` is `failed`; the same flat shape as an error body (section 5): `code`, `message` and, when known, `retryAfterSeconds`, with a code from section 5 |

---

## 5. Errors

Every error response has the same flat body. There is no `error` wrapper:

```json
{
  "code": "REPO_NOT_FOUND",
  "message": "No analysis found for repo 'pallets/flaskk'.",
  "retryAfterSeconds": 600
}
```

| Field | Rule |
|---|---|
| `code` | One of the codes below |
| `message` | Human-readable, safe to show |
| `retryAfterSeconds` | A number, only when waiting and retrying can help (currently `RATE_LIMITED` and `LLM_UNAVAILABLE`). **Omitted** otherwise, never `null` (this is the one exception to "missing value is `null`") |

A failed job (4.1) carries the same object as its `error` field.

| HTTP | `code` | When |
|---|---|---|
| 400 | `BAD_PARAMETER` | Invalid `until`, `level`, `limit`, path, or a `repoUrl` of `POST /api/analyze` that is not a valid GitHub repository URL |
| 401 | `UNAUTHORIZED` | Not signed in |
| 403 | `FORBIDDEN` | Not an admin |
| 404 | `REPO_NOT_FOUND` | Repo not analyzed, or the GitHub repo does not exist (for `POST /api/analyze` this is returned without creating a job, when no analysis of that repo is already running) |
| 404 | `REPO_NOT_INDEXED` | The repo is analysed but has no ready chunk index yet (chunking or embedding has not run, or failed). Returned by the chat endpoint (`chat-api.md`) |
| 404 | `FILE_NOT_FOUND` | Path not among scored files (may be excluded as test/doc/config) |
| 404 | `JOB_NOT_FOUND` | Unknown `jobId`. Also expected after a backend restart or once a finished job has expired (see Operational notes, section 10) |
| 413 | `REPO_TOO_LARGE` | The repo exceeds the size or commit limit for analysis. Returned by `POST /api/analyze` when known up front, otherwise as a failed job's `error` |
| 429 | `RATE_LIMITED` | Either the backend's calls to the GitHub API hit a rate limit, or the caller exceeded the per-IP request limit on `POST /api/analyze` (default 5 per minute, configurable via `analysis.requests-per-minute`) or on `POST /api/repos/{owner}/{repo}/chat` (default 10 per minute, configurable via `app.chat.requests-per-minute`). Either limit must be at least 1: 0 or less fails startup. `retryAfterSeconds` says when to retry |
| 503 | `LLM_UNAVAILABLE` | The language model could not answer (chat endpoint): provider unreachable, timed out, returned an error status (401/403/429/5xx), a body that is not JSON, or an empty answer. `retryAfterSeconds` is set when the provider gave one. See `chat-api.md` section 5 |
| 504 | `ANALYSIS_TIMEOUT` | Clone or analysis did not finish in time. Reported as a failed job's `error` (the HTTP code applies only if a synchronous endpoint times out) |
| 500 | `INTERNAL_ERROR` | Anything else |

413 and 415 errors reuse `BAD_PARAMETER`; 503 reuses `INTERNAL_ERROR`, except `LLM_UNAVAILABLE`.

---

## 6. Who checks what

- **Sangami:** Python outputs are the reference. Provides sample JSON for Flask and Requests in this shape so Yuva can build screens before the endpoints exist.
- **Vasuki:** Endpoints return exactly this shape. Parity script compares his JSON to the Python outputs within the tolerances in section 1.
- **Yuva:** UI reads only these fields, shows `level` labels from the config thresholds, and handles `reliable: false` and `null` values.

## 7. Open questions

1. Are the risk-level thresholds (65 / 40) acceptable as a starting point?
2. Is `minCommitsForReliableScore = 10` sensible?
3. Should owners be identified by name only, or name plus a stable ID (merging duplicate author names/emails)?
4. Do validation results (correlation, hit rate) need an endpoint, or are they report-only?

## 8. Known limitation

File splits are not captured by rename tracking. Example: `src/requests/models.py` shows 735 commits versus `git log --follow`'s 832, because 97 early commits belong to `core.py`, which `models.py` was split from. `src/flask/app.py` shows only post-split commits; its earlier history is credited to `sansio/app.py`.

---

## 9. Deployment flags

| Property | Environment variable | Default | Effect when `false` |
|---|---|---|---|
| `app.sync.enabled` | `APP_SYNC_ENABLED` | `true` | `/issues`, `/issues/sync`, `/prs` and `/prs/sync` return 404 and make no GitHub calls. Set to `false` in production (`docker-compose.prod.yml`). |

---

## 10. Operational notes

- **Jobs live in memory.** The backend keeps analysis jobs in memory, so a restart loses them. `GET /api/analyze/{jobId}` then returns `JOB_NOT_FOUND`, which is expected. The frontend should treat it as "start the analysis again" (call `POST /api/analyze` anew), not as a fatal error.
- **Finished jobs expire.** A `done` or `failed` job is kept for about an hour, then removed; after that its `jobId` also returns `JOB_NOT_FOUND`. The frontend should keep the result it has fetched rather than polling an old `jobId`.
- **The backend machine needs** Python (3.11 was used for the reference numbers), `git` on the PATH, and the packages in `backend/requirements-scoring.txt` (`pip install -r backend/requirements-scoring.txt`). `risk.py` itself uses only the standard library; `extract_commits.py` needs GitPython.
- **Set `PYTHONIOENCODING=utf-8`** for the Python processes the backend starts. Author names contain non-ASCII characters (for example "Łukasz"), and on Windows the default console encoding cannot print them. The scripts also reconfigure their own stdout, but the variable also covers the pipes the backend reads.

---

## 11. Chat vs onboarding: states and errors

The chat endpoint (`POST /api/repos/{owner}/{repo}/chat`, see `chat-api.md`) and the onboarding endpoint (`GET /api/repos/{owner}/{repo}/onboarding`, section 3.7) look at different stores and return different errors for the same repo state. This table is built from `ChatService.answer`, `ChatController`, `OnboardingService.guide` and the `@ConditionalOnProperty` on `ChatController`.

| Situation | Onboarding (`GET .../onboarding`) | Chat (`POST .../chat`) | Frontend should |
|---|---|---|---|
| Never analysed (no scored result, no index rows) | 404 `REPO_NOT_FOUND` | 404 `REPO_NOT_FOUND` | Show "Analyse this repo first" |
| Scored but never indexed (scored result exists, no index rows) | 200, `indexStatus.state = "not_indexed"`, risky files from scored result, no overview | 404 `REPO_NOT_FOUND` | Show onboarding without overview or chat; prompt user to re-analyse to enable chat |
| Indexing pending, no ready index yet (newest index row `pending`; `OnboardingService.java:41`, `:44`) | 200, `indexStatus.state = "pending"`, no guide (`OnboardingService.java:45`, `:101-103`) | 404 `REPO_NOT_INDEXED` (`ChatService.java:76-77`) | Show "Indexing in progress", poll onboarding (`OnboardingService.java:45`) |
| Indexing failed, no ready index yet (newest index row `failed`; `OnboardingService.java:41`, `:44`) | 200, `indexStatus.state = "failed"`, `indexStatus.error` set, no guide (`OnboardingService.java:45`, `:106-109`) | 404 `REPO_NOT_INDEXED` (`ChatService.java:76-77`) | Show the error from `indexStatus.error` (`OnboardingService.java:109`) |
| Ready index + newer pending/failed (`OnboardingService.java:38-42`) | 200 with the guide from the older commit, `indexStatus.state` `pending`/`failed` (`OnboardingService.java:42`, `:74`, `:85`), `resultStale` `true` if the commits differ (`OnboardingService.java:79`) | 200, still answers from the older index (`ChatService.java:76`, `:79`, `:97`) | Show the older guide with a newer-run notice and keep chat enabled (`OnboardingService.java:42`; `ChatService.java:76`) |
| Ready index with no chunks (index row `ready`, no stored chunks; `ChatService.java:79-80`) | 200, `indexStatus.state = "ready"`, guide as usual: onboarding does not read chunks (`OnboardingService.java:41-42`, `:76-86`) | 404 `REPO_NOT_INDEXED` (`ChatService.java:80-81`) | Show the guide and disable chat on this error (`ChatService.java:81`) |
| Index ready, `overview` is `null` | 200, `indexStatus.state = "ready"`, guide without overview | 200, answer and sources | Show guide without overview paragraph; chat works |
| Index ready, `overview` present | 200, full guide | 200, answer and sources | Full experience |
| Chat disabled (`app.chat.enabled=false`) | 200 (unaffected, always registered) | 404 from Spring Boot's default error handler (`BasicErrorController`): `{"timestamp":"...","status":404,"error":"Not Found","path":"..."}`, no `code` field. `ChatController` is not registered (`@ConditionalOnProperty`, `ChatController.java:22`) so `NoResourceFoundException` is thrown; neither `ApiExceptionHandler` nor `AnalyzeApiExceptionHandler` catches it | Hide the chat UI when the response has no `code` field |
| Rate limited | n/a (onboarding has no rate limit) | 429 `RATE_LIMITED`, `retryAfterSeconds` set | Show "Try again in N seconds" |

Key differences:

- **Scored-but-never-indexed** is the main divergence: onboarding returns 200 with partial data, chat returns 404 `REPO_NOT_FOUND`. The chat endpoint checks `IndexStatusStore.hasAny` (any row in `repo_index_status`), while onboarding falls through to `ScoredResultService.findLatest` when no index rows exist.
- **Indexing pending/failed, no ready index yet**: onboarding returns 200 with the state so the frontend can poll; chat returns 404 `REPO_NOT_INDEXED` because there are no ready chunks to search. With an older ready index, both endpoints keep serving it.
- **Chat disabled**: the `ChatController` bean is not registered (`@ConditionalOnProperty`, `ChatController.java:22`), so there is no handler for the path. Spring throws `NoResourceFoundException`, which neither `ApiExceptionHandler` nor `AnalyzeApiExceptionHandler` catches (the latter is scoped to specific controllers, `AnalyzeApiExceptionHandler.java:20`). Spring Boot's default `BasicErrorController` handles it and returns `{"timestamp":"...","status":404,"error":"Not Found","path":"..."}` with no `code` field. The frontend should detect the missing `code` field and hide the chat feature. Verified with `POST /api/repos/pallets/click/chat` on a local backend started with `app.chat.enabled=false`: the response was `{"timestamp":"...","status":404,"error":"Not Found","path":"/api/repos/pallets/click/chat"}` with no `code` field.
