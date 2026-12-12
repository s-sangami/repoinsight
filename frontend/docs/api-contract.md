# RepoInsight: Frontend API Contract (proposed)

Status: DRAFT. Vasuki and Sangami, please comment on any field you want renamed.
Base URL: http://localhost:8080 (to be confirmed)

## 1. Analyze a repository

POST /api/analyze
Request:
```json
{ "repoUrl": "https://github.com/owner/repo" }
```
Response 200:
```json
{
  "repo": "owner/repo",
  "analyzedAt": "2026-10-19T10:00:00Z",
  "files": [
    {
      "path": "src/auth/LoginService.java",
      "riskScore": 82,
      "riskLevel": "high",
      "reasons": ["High churn: 45 commits in 90 days", "One author owns 85% of the file"],
      "churnHistory": [
        { "month": "2026-08", "commits": 15 },
        { "month": "2026-09", "commits": 22 }
      ],
      "ownership": [
        { "author": "alice", "percent": 85 },
        { "author": "bob", "percent": 15 }
      ],
      "coChanged": ["src/auth/TokenUtil.java", "src/config/SecurityConfig.java"]
    }
  ]
}
```

## 2. Onboarding guide

GET /api/repos/{owner}/{repo}/onboarding

Replaces `GET /api/onboarding?repoUrl=...` (a placeholder mock). That route is **removed**, not deprecated: the frontend only reads `src/mock/analysis.js` and never called it. `{owner}/{repo}` is matched case-insensitively. Responses are `Cache-Control: no-store`. The guide is built from what the analysis and indexing stored, never generated per request, so it is safe to poll.

| `status` | Meaning |
|---|---|
| `ready` | The latest index run is ready. All fields are filled (`overview` and `overviewModel` can still be `null`). |
| `pending` | An index run is in progress. Poll again in a few seconds. |
| `not_indexed` | The repo was analysed but has no ready index: no run was recorded, or the runs failed. |

Fields (always all present; `null` where noted):

| Field | Type | Notes |
|---|---|---|
| `status` | string | `"ready"`, `"pending"` or `"not_indexed"` |
| `repo` | string | `owner/repo` as in the request |
| `commitSha` | string or null | commit the risky files and owners were scored at; `null` unless ready |
| `overview` | string or null | one paragraph written once by a language model at index time; `null` if no model key, the call failed, or not ready. It comes from a README: render as text, never raw HTML |
| `overviewModel` | string or null | model that wrote `overview` |
| `riskyFiles` | array | top 10 by risk: `{ "file": string, "riskScore": number 0-100, "riskLevel": "low"\|"medium"\|"high" }`. Test paths and the repo's muted files are left out |
| `whoToAsk` | array | at most 5: `{ "author": string, "share": number 0-100, "files": [string] }`. Each risky file counts once, for its top owner (never "Others" or a bot). `share` is the mean ownership percent that person holds over `files` |
| `resultStale` | boolean | `true` when the scored result is not for the newest index run (a newer commit is still indexing or failed, or the old result was evicted). Show "may be slightly out of date" |
| `generatedAt` | string | ISO-8601 time the response was built, UTC, whole seconds |

Every number and name in `riskyFiles` and `whoToAsk` is copied from the stored scoring result, so they match the dashboard. Only `overview` is model-written.

`ready`:
```json
{
  "status": "ready",
  "repo": "acme/widgets",
  "commitSha": "9f2c4a7e1b3d5f60718293a4b5c6d7e8f9a0b1c2",
  "overview": "Widgets is a small Python library for building configurable dashboard widgets. Its main areas are the rendering code in src/widgets and the plugin loader.",
  "overviewModel": "gemini-3.8-flash",
  "riskyFiles": [
    { "file": "src/widgets/render.py", "riskScore": 81.2, "riskLevel": "high" },
    { "file": "src/widgets/plugins.py", "riskScore": 63.5, "riskLevel": "medium" }
  ],
  "whoToAsk": [
    { "author": "Priya Raman", "share": 62.0, "files": ["src/widgets/render.py"] },
    { "author": "Tom Becker", "share": 48.5, "files": ["src/widgets/plugins.py"] }
  ],
  "resultStale": false,
  "generatedAt": "2026-12-12T09:30:00Z"
}
```

`pending`:
```json
{
  "status": "pending",
  "repo": "acme/widgets",
  "commitSha": null,
  "overview": null,
  "overviewModel": null,
  "riskyFiles": [],
  "whoToAsk": [],
  "resultStale": false,
  "generatedAt": "2026-12-12T09:30:00Z"
}
```

`not_indexed` is the same body with `"status": "not_indexed"`.

Errors (flat body `{ "code", "message" }`; `retryAfterSeconds` is only added for `RATE_LIMITED` and `LLM_UNAVAILABLE`):
- `404 REPO_NOT_FOUND`: no analysis exists for the repo (no stored result and no index row). Example: `{ "code": "REPO_NOT_FOUND", "message": "No analysis was found for 'acme/widgets'. Analyse it first." }`
- `400 BAD_PARAMETER`: invalid owner or repo name.

## Field rules
- `riskScore`: integer 0-100, calculated by the backend.
- `riskLevel`: exactly "low", "medium" or "high" (lowercase).
- `reasons`: list of short human-readable strings explaining the score.
- `churnHistory`: monthly commit totals per file (not raw commits), oldest first.
- `ownership`: percent per author, 0-100, adding up to about 100.
- `coChanged`: list of file paths that often change together with this file.
- Empty values: use `[]`, never `null`. A repo with no data returns 200 with empty arrays.

## Errors
All errors use the standard HTTP status and this body:
```json
{ "code": "RATE_LIMITED", "message": "GitHub rate limit reached.", "retryAfterSeconds": 900 }
```
| Situation | Status | code |
|---|---|---|
| Invalid URL | 400 | INVALID_REPO_URL |
| Repo not found or private | 404 | REPO_NOT_FOUND |
| GitHub rate limit | 429 | RATE_LIMITED |
| Other failure | 500 | INTERNAL_ERROR |

## Open questions
1. Is analysis instant, or does it start a job that the frontend polls?
2. Where should issues appear (per file or repo-wide)? Not in the frontend yet.
3. Does Vasuki's API return Sangami's guide, or does the frontend call her service?
4. Is pagination needed for large repos?
5. CORS: please allow http://localhost:5173.