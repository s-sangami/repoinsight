# RepoInsight: Frontend API Contract (mirrors docs/api-contract.md)

This file mirrors `docs/api-contract.md`, which is the source of truth. If the two differ, `docs/api-contract.md` wins; change it first, then update this copy.
Base URL: http://localhost:8080 (local development)

## 1. Analyze a repository

Analysis is asynchronous: `POST /api/analyze` returns **202 Accepted** with a `jobId`, then the frontend polls `GET /api/analyze/{jobId}` until `status` is `done` or `failed`.

`POST /api/analyze`, request:
```json
{ "repoUrl": "https://github.com/owner/repo" }
```
- `repoUrl` is required and must be a `https://github.com/{owner}/{repo}` URL. A trailing `.git` or `/` is allowed and whitespace is trimmed. Other fields are ignored.
- A missing body or `repoUrl`, a URL that does not match, or malformed JSON: 400 `BAD_PARAMETER`.
- The GitHub repository does not exist: 404 `REPO_NOT_FOUND` on the POST itself, no job is created (when no analysis of that repo is already running). Handle it there, not only as a failed job.
- If the same repo is already being analysed, the existing `jobId` is returned (202).

Errors particular to these calls (flat body, see "Errors" below):
- `POST /api/analyze` is limited per client IP (default 5 per minute). Over the limit: 429 `RATE_LIMITED` with `retryAfterSeconds` (and a `Retry-After` header). Show "Try again in N seconds".

Response 202:
```json
{ "jobId": "3f2c9a10-6b1e-4d8e-9a77-1c2d3e4f5a6b" }
```

`GET /api/analyze/{jobId}`:
```json
{ "status": "queued" }
{ "status": "running" }
{ "status": "done", "result": { "repo": "owner/repo", "analyzedAt": "2026-10-19T10:00:00Z", "files": [ "..." ] } }
{ "status": "failed", "error": { "code": "RATE_LIMITED", "message": "GitHub rate limit reached.", "retryAfterSeconds": 600 } }
```
`result` is only present when `status` is `done`; `error` only when it is `failed` (same flat shape as section "Errors" below). An unknown or expired `jobId` is 404 `JOB_NOT_FOUND`.

Each entry of `result.files`:
```json
{
  "path": "src/auth/LoginService.java",
  "riskScore": 82,
  "riskLevel": "high",
  "reasons": ["High churn: 45 commits in 90 days", "One author owns 85% of the file"],
  "churnHistory": [ { "month": "2026-08", "commits": 15 }, { "month": "2026-09", "commits": 22 } ],
  "ownership": [ { "author": "alice", "percent": 85 }, { "author": "bob", "percent": 15 } ],
  "coChanged": ["src/auth/TokenUtil.java", "src/config/SecurityConfig.java"]
}
```

- Empty values: use `[]`, never `null`. A repo with no data returns empty arrays.

## 2. Onboarding guide

GET /api/repos/{owner}/{repo}/onboarding

Replaces `GET /api/onboarding?repoUrl=...` (a placeholder mock). That route is **removed**, not deprecated: the frontend only reads `src/mock/analysis.js` and never called it. The repo must have been analysed (`POST /api/analyze`). `{owner}/{repo}` is matched case-insensitively. Responses are `Cache-Control: no-store`. The guide is built from what analysis and indexing stored, never generated per request, so it is safe to poll.

The index state is only in `indexStatus.state`:

| `indexStatus.state` | When | Content |
|---|---|---|
| `ready` | the newest ready index run exists | full guide (`overview` may still be `null`, see below) |
| `pending` | a newer index run is in progress | previous ready guide data is retained if available; otherwise guide/overview are null and lists empty. Poll again in a few seconds |
| `failed` | the index run failed | previous ready guide data is retained if available; otherwise guide/overview are null and lists empty; `indexStatus.error` is a short message, never a stack trace (for example "No Python files or README were found to index." for a repo with neither) |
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

## Field rules
- `riskScore`: integer 0-100, calculated by the backend.
- `riskLevel`: exactly "low", "medium" or "high" (lowercase).
- `reasons`: list of short human-readable strings explaining the score.
- `churnHistory`: monthly commit totals per file (not raw commits), oldest first.
- `ownership`: percent per author, 0-100, adding up to about 100.
- `coChanged`: list of file paths that often change together with this file.
- Empty values: use `[]`, never `null`. A repo with no data returns 200 with empty arrays.

## Errors
All errors use the standard HTTP status and one flat body (no `error` wrapper):
```json
{ "code": "RATE_LIMITED", "message": "GitHub rate limit reached.", "retryAfterSeconds": 900 }
```
`retryAfterSeconds` is a number, only present for `RATE_LIMITED` and `LLM_UNAVAILABLE` when waiting can help; it is omitted otherwise, never `null`.

| Situation | Status | code |
|---|---|---|
| Invalid URL, parameter or body (including a bad `repoUrl` on analyze) | 400 | BAD_PARAMETER |
| Not signed in | 401 | UNAUTHORIZED |
| Not an admin | 403 | FORBIDDEN |
| Repo not analysed, or (on `POST /api/analyze`) the GitHub repo does not exist | 404 | REPO_NOT_FOUND |
| Repo analysed but no ready chunk index (chat endpoint) | 404 | REPO_NOT_INDEXED |
| Path not among scored files | 404 | FILE_NOT_FOUND |
| Unknown or expired `jobId` | 404 | JOB_NOT_FOUND |
| Repo over the size or commit limit | 413 | REPO_TOO_LARGE |
| GitHub rate limit (`retryAfterSeconds` set) | 429 | RATE_LIMITED |
| Too many `POST /api/analyze` calls from one IP (`retryAfterSeconds` set) | 429 | RATE_LIMITED |
| Language model could not answer: provider unreachable, timed out, error status 401/403/429/5xx, non-JSON body or empty answer (chat endpoint; `retryAfterSeconds` when the provider gave one) | 503 | LLM_UNAVAILABLE |
| Analysis timed out (as a failed job's `error`) | 504 | ANALYSIS_TIMEOUT |
| Other failure | 500 | INTERNAL_ERROR |

## Endpoints switched off in production
`/issues`, `/issues/sync`, `/prs` and `/prs/sync` return 404 in production (`app.sync.enabled=false`). That 404 comes from Spring's default handler and has no `code` field; do not treat it as `REPO_NOT_FOUND`.

## Open questions
1. (Settled: analysis starts a job that the frontend polls, see section 1.)
2. Where should issues appear (per file or repo-wide)? Not in the frontend yet.
3. Does Vasuki's API return Sangami's guide, or does the frontend call her service?
4. Is pagination needed for large repos?
5. CORS: please allow http://localhost:5173.

## Chat frontend integration (Week 6 handoff)

Source of truth: repository root `docs/chat-api.md` sections 2–5 and `docs/api-contract.md` onboarding contract. This section documents frontend behavior and open integration questions; it does not modify the server.

- `POST /api/repos/{owner}/{repo}/chat`, JSON body `{"question":"..."}`: trimmed 1–2000 characters, no history or client model parameters, no session credentials. Response 200: `answer` (Markdown), `sources[]` (all retrieved chunks), `model`, `meta {repo,commitSha,indexedAt,chunksSearched}`, `checks` (reserved/null). Server responses use Cache-Control: no-store.
- Sources are keyed by unique positive integer `n`, with repo-relative `file`, 1-based inclusive `startLine/endLine`, and uppercase `riskLevel` or null. The client validates IDs/line ranges and only treats valid standalone answer-text `[n]` markers as references. Code span/block, HTML and existing Markdown link labels are not citations. Uncited chunks are in collapsed “Other retrieved files”. A full or partial refusal is HTTP 200 and uses the same citation rules; never discard the backend source list just because the answer refuses.
- `GET /api/repos/{owner}/{repo}/onboarding` gates Chat using `indexStatus.state`. Ready is sufficient even with null guide/overview. Pending is polled every 3 seconds up to 60 requests; failed/not_indexed/404 stop polling. Retry refetches onboarding, not reindexing.
- `resultStale` describes scoring/index mismatch, not a guaranteed ready index. Display a stale warning and the actual response `meta.commitSha`. Vasuki clarified from backend code on 17 Dec 2026 (live failed-run verification pending): pending/failed plus nonempty previous guide, overview, risk or owner data indicates an older ready index. Show the previous guide with a newer-run notice and keep Chat enabled even on cold load. Pending/failed with empty guide data disables Chat, as does not_indexed even with scoring details. Chat REPO_NOT_FOUND/REPO_NOT_INDEXED disables input until status is checked again. Top-level commitSha is scoring; indexStatus.commitSha is newest run. Only Chat meta.commitSha identifies the actual answered commit. No readyCommitSha/readyAt field required for current UI.
- Chat errors: 400 BAD_PARAMETER; 404 REPO_NOT_FOUND (analyse first), REPO_NOT_INDEXED (check onboarding); 413 REPO_TOO_LARGE; 429 RATE_LIMITED; 503 LLM_UNAVAILABLE; 500 INTERNAL_ERROR. The client preserves flat `code`, HTTP status and numeric `retryAfterSeconds` (falls back to numeric Retry-After header). No automatic question retry. Onboarding status, not text in errors, determines pending/failed. Vasuki verified a disabled Chat endpoint returns an uncoded Spring HTTP 404: show Chat unavailable, not repository missing; do not claim a disabled feature is certain because absent routes can also return 404.
- Requests are cancelled on unmount or clear; model Markdown does not activate external URLs/images or raw HTML. No keys or authentication cookies are sent for Chat.
- Mock mode, the saved Click fixture, DOM tests and a localhost HTTP stub are offline development checks only. Live backend shape/behavior and CORS must still be checked against Vasuki's running backend.
