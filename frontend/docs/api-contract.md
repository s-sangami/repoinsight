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

Replaces `GET /api/onboarding?repoUrl=...` (a mock, now removed). The repo must have been analysed (`POST /api/analyze`); the guide is built from what the analysis stored and is never generated per request. `{owner}/{repo}` is matched case-insensitively. Responses are `Cache-Control: no-store`.

This endpoint is safe to poll. Whenever the repo is known it answers 200 with the same shape; look at `indexStatus.state`:

| `indexStatus.state` | Meaning | `guide` |
|---|---|---|
| `ready` | The guide below is complete | Markdown string |
| `pending` | Indexing is running; poll again in a few seconds | `null` |
| `failed` | Indexing failed; `indexStatus.error` has a short message | `null` |
| `not_indexed` | Analysed, but no indexing run was recorded (indexing off or unavailable) | `null` |

Response 200 (`ready`):
```json
{
  "repo": "owner/repo",
  "commitSha": "fc9a7ef6...",
  "resultStale": false,
  "indexStatus": { "state": "ready", "commitSha": "fc9a7ef6...", "fileCount": 104, "chunkCount": 1957,
                   "error": null, "updatedAt": "2026-11-15T13:16:34Z" },
  "overview": "One paragraph written once by a language model, or null.",
  "overviewModel": "gemini-3.8-flash",
  "riskyFiles": [
    { "path": "src/a.py", "riskScore": 81.2, "riskLevel": "high", "reliable": true, "reasons": ["High churn: 466 commits"],
      "topOwner": "Ran Benita", "ownership": [{ "author": "Ran Benita", "percent": 37.2 }], "coChanged": ["src/b.py"] }
  ],
  "whoToAsk": [ { "author": "Ran Benita", "files": ["src/a.py"] } ],
  "guide": "# Onboarding guide for owner/repo\n\n## Overview\n...",
  "note": "The overview is AI-generated ..."
}
```
- `guide` is Markdown text built from the fields above. The frontend renders headings, lists, bold and inline code.
- Only `overview` is model-written, and it can be `null` (no key, or the call failed). `overview` comes from a README, so render it as text or Markdown, never as raw HTML. `riskyFiles` (top 10 by risk) and `whoToAsk` (at most 5 people, from the top owner of each risky file) are copied from the stored scoring result, so their numbers match the dashboard.
- `commitSha` is the commit the risky files and owners were scored at. `resultStale` is `true` whenever it differs from `indexStatus.commitSha`, for example while a newer commit is still being indexed or after the older result was evicted. Show "this guide may be slightly out of date".
- When `guide` is `null`, `overview` and `commitSha` are `null` too, `riskyFiles` and `whoToAsk` are `[]`, and `resultStale` is `false`.
- A repo that was never analysed is `404` with `{ "code": "REPO_NOT_FOUND", "message": "..." }`; an invalid owner or repo is `400 BAD_PARAMETER`.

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