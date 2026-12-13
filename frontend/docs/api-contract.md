
# RepoInsight - Frontend API Contract

Status: Frontend integration handoff - Week 6
Last updated: 13 December 2026

This document describes the frontend implementation,
team-confirmed API requirements and pending integration work.

## 1. Environment Configuration

Frontend URL: http://localhost:5173
Backend URL: http://localhost:8083

Mock mode is enabled by default.

For live backend integration, create frontend/.env.local:

```env
VITE_API_BASE_URL=http://localhost:8083
VITE_USE_MOCK=false
```

Restart Vite after changing environment variables.

## 2. API Endpoints

| Method | Endpoint | Session credentials |
|---|---|---|
| POST | /api/analyze | No |
| GET | /api/analyze/{jobId} | No |
| GET | /api/repos/{owner}/{repo}/onboarding | No |
| GET | /api/installations | Yes |
| GET | /api/settings/{owner}/{repo} | Yes |
| POST | /api/settings/{owner}/{repo} | Yes |
| POST | /api/repos/{owner}/{repo}/chat | No |

Chat endpoint is documented for integration planning.
Chat frontend implementation is pending scope confirmation.

## 3. Repository Analysis

POST /api/analyze

Request:

```json
{
  "repoUrl": "https://github.com/pallets/click"
}
```

The frontend expects a jobId in the successful response.

Poll:

GET /api/analyze/{jobId}

Frontend polling configuration:

- Interval: 2 seconds
- Maximum: 120 polling attempts
- Completed jobs return the analysis result.
- Failed jobs display the returned error.
- Unexpected statuses and polling timeouts are handled.

A nonexistent repository may return HTTP 404 immediately
without creating a job.

The frontend handles both initial request errors and
errors returned during job polling.

The exact live job response envelope must be verified
during backend integration.

## 4. Analysis Result Fields

Expected frontend result structure:

```json
{
  "repo": "owner/repo",
  "analyzedAt": "2026-12-13T04:28:07Z",
  "files": [
    {
      "path": "src/example.py",
      "riskScore": 78.3,
      "riskLevel": "high",
      "reliable": true,
      "reasons": [
        "High churn: 451 commits"
      ],
      "churnHistory": [
        {
          "month": "2026-11",
          "commits": 15
        }
      ],
      "ownership": [
        {
          "author": "alice",
          "percent": 70
        },
        {
          "author": "bob",
          "percent": 30
        }
      ],
      "coChanged": [
        "src/utils.py"
      ]
    }
  ]
}
```

This is an illustrative frontend-compatible response,
not a verified live analysis response.

## 5. Field Rules

| Field | Expected format |
|---|---|
| repo | owner/repo |
| analyzedAt | ISO 8601 timestamp |
| path | Repository-relative file path |
| riskScore | Number from 0 to 100, including decimals |
| riskLevel | low, medium or high |
| reliable | Boolean |
| reasons | Array of strings |
| churnHistory | Array of month and commits objects |
| ownership | Array of author and percent objects |
| coChanged | Array of repository-relative file paths |

Use empty arrays for unavailable list data where possible.

Default risk thresholds:

- High: score >= 65
- Medium: score >= 40 and below 65
- Low: score below 40

The high-risk threshold is configurable in Settings.
The medium-risk threshold remains fixed at 40.

The frontend displays a Limited history badge when
reliable is false.

## 6. Developer Onboarding

GET /api/repos/{owner}/{repo}/onboarding

This endpoint is separate from repository analysis jobs.

### Expected Response Fields

| Field | Type |
|---|---|
| repo | String |
| commitSha | String or null |
| resultStale | Boolean |
| indexStatus | Object |
| overview | String or null |
| overviewModel | String or null |
| riskyFiles | Array |
| whoToAsk | Array |
| guide | Markdown string or null |
| note | String |

indexStatus fields:

- state
- commitSha
- fileCount
- chunkCount
- error
- updatedAt

riskyFiles entries:

- path
- riskScore
- riskLevel
- reliable
- reasons
- topOwner
- ownership
- coChanged

whoToAsk entries:

- author
- files

### Onboarding States

| State | Frontend behaviour |
|---|---|
| ready | Display available guide and overview |
| pending | Display loading status and poll |
| failed | Display indexing error |
| not_indexed | Display available scoring information |

Additional conditions:

- resultStale: display outdated analysis warning.
- Missing overview: display available guide or scoring.
- Missing guide: display structured risk and owner details.
- HTTP 404: prompt the user to analyse the repository first.

A ready response may contain a null overview.
The frontend must not continue polling solely because
the overview is missing.

Pending status is polled every three seconds, up to
60 requests.

Retry fetches the current status and does not initiate
reindexing.

### Recorded Backend Response

Fixture:

src/mock/click-onboarding.json

Repository: pallets/click

Commit SHA:

656c391b60c93f2cb052967f7e9c66a8d678900d

Recorded response characteristics:

- Index state: ready
- Stale result: false
- Indexed files: 31
- Indexed chunks: 634
- Overview: available
- Risky files: 10
- Contributors in whoToAsk: 2
- Markdown guide: available
- AI disclaimer: available

The recorded response passed offline frontend rendering.

The UI displays the complete guide without duplicating
risk sections, contributor sections or the disclaimer.

This fixture is not a live API test.

## 7. GitHub App Integration

GitHub App installation URL:

https://github.com/apps/repoinsight-tool/installations/new

Frontend configuration:

src/config.js

Supported frontend flows:

- GitHub App installation navigation
- Installed repository selection
- Repository settings navigation
- Checking access
- Unauthorized access
- Forbidden access

GET /api/installations requires session credentials.

Live authentication and installation discovery require
GitHub App configuration on the backend.

The backend is responsible for session management and
server-side repository authorization.

## 8. Repository Settings

GET /api/settings/{owner}/{repo}

POST /api/settings/{owner}/{repo}

Both requests require session credentials.

Frontend settings fields:

```json
{
  "highThreshold": 65,
  "mutedFiles": []
}
```

Rules:

- Default highThreshold: 65
- Allowed highThreshold: 41 to 100
- Medium threshold: fixed at 40
- mutedFiles: array of repository-relative file paths

Expected access handling:

- HTTP 401: prompt the user to sign in.
- HTTP 403: display insufficient repository permissions.

Mock settings are stored locally per repository.

Mock settings do not recalculate fixture risk scores.

Live settings summary and file selection require an
agreed read-only backend endpoint.

Until that endpoint is integrated, these sections may
display an empty state in live mode.

The exact live settings and installation response
structures require integration verification.

## 9. CORS and Credentials

Backend configuration confirmed by the backend teammate:

- Allowed frontend origin: http://localhost:5173
- Allowed methods: GET, POST and OPTIONS
- Allowed custom request header: Content-Type
- Credentials support: enabled

Frontend Axios configuration:

- Global withCredentials: false
- Installation requests: withCredentials true
- Settings GET and POST: withCredentials true

Analysis, onboarding and chat requests do not require
GitHub session cookies under the agreed configuration.

Do not add unnecessary custom request headers.

## 10. Error Handling

The frontend supports API error messages and error codes.

Illustrative error response:

```json
{
  "code": "REPO_NOT_FOUND",
  "message": "Repository not found."
}
```

| Status | Frontend handling |
|---|---|
| 400 | Display invalid request error |
| 401 | Handle missing authentication |
| 403 | Handle insufficient permissions |
| 404 | Display repository not found or analyse-first message |
| 429 | Handle rate-limit errors if returned |
| 500 | Display server error |
| 503 | Handle service or LLM unavailable errors if returned |

Network failures, cancelled requests and polling timeouts
are also handled by the frontend API logic.

Exact backend error codes and response envelopes must
be confirmed during live integration.

## 11. Chat Integration

POST /api/repos/{owner}/{repo}/chat

Session credentials are not required according to the
backend teammate.

Frontend chat implementation and final request/response
contract are pending scope confirmation.

Refer to the shared repository's backend chat API
documentation before implementing the chat interface.

## 12. Frontend Verification

Completed local checks:

- Dashboard mock data rendering
- File detail navigation
- Risk distribution filtering
- File sorting and pagination controls
- Limited history badge
- Mock repository settings
- Recorded Click onboarding response
- All nine onboarding browser scenarios
- Backend URL configuration
- Session credential configuration review

Automated tests:

```bash
node --test tests/onboarding.test.mjs
```

Latest result: 3 passed, 0 failed.

Production build:

```bash
npm run build
```

Latest result: successful.

Build environment:

- Node.js v24.22.0
- Vite v8.3.4
- 2668 modules transformed
- Build duration: 3.42 seconds

Large JavaScript chunk warnings remain a non-blocking
performance optimization task.

## 13. Pending Backend Integration

- Verify live analysis job responses and polling.
- Verify live dashboard and file detail response fields.
- Verify live onboarding responses.
- Configure GitHub App authentication.
- Verify installation discovery.
- Verify repository settings authorization and saving.
- Agree on a read-only settings analysis endpoint.
- Confirm chat frontend scope and response contract.
- Confirm backend error response structures.

Offline frontend testing does not require installing
the backend, PostgreSQL, Docker or AI API credentials.

Live end-to-end testing remains pending.

## 14. Frontend Handoff

Frontend branch: frontend-yuva-week6

The frontend is prepared for backend integration,
subject to the pending items listed above.

The backend teammate can pull the frontend branch,
install npm dependencies, configure the environment
variables and test against the running backend.

The shared backend API documentation remains the
authoritative reference for final endpoint behaviour.
