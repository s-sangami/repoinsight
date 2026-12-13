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

Replaces `GET /api/onboarding?repoUrl=...` (a placeholder mock). That route is **removed**, not deprecated: the frontend only reads `src/mock/analysis.js` and never called it. The repo must have been analysed (`POST /api/analyze`). `{owner}/{repo}` is matched case-insensitively. Responses are `Cache-Control: no-store`. The guide is built from what analysis and indexing stored, never generated per request, so it is safe to poll.

The index state is only in `indexStatus.state`:

| `indexStatus.state` | When | Content |
|---|---|---|
| `ready` | the newest ready index run exists | full guide (`overview` may still be `null`, see below) |
| `pending` | an index run is in progress | no guide: `guide`, `overview`, `commitSha` are `null`, lists are `[]`. Poll again in a few seconds |
| `failed` | the index run failed | as `pending`; `indexStatus.error` is a short message, never a stack trace |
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