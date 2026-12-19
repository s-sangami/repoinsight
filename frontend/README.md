
# RepoInsight Frontend

RepoInsight is a GitHub repository risk analysis and developer
onboarding platform developed as a final-year project.

## Technology Stack

- React
- Vite
- Tailwind CSS
- Axios
- React Router
- Recharts
- Mermaid
- React Markdown

## Prerequisites

- Node.js (tested with v24.22.0)
- npm

## Run Locally

```bash
npm ci
npm run dev
```

Open http://localhost:5173.

## Application Pages

| Page | Route |
|---|---|
| Home | / |
| Dashboard | /dashboard |
| File Detail | /file |
| Onboarding | /onboarding |
| AI Repository Chat | /chat?repo=owner%2Frepo |
| My Repositories | /installed |
| Repository Settings | /settings/:owner/:repo |

## Offline Mock Mode

Mock mode is off by default. To turn it on for the dev server, put
this in frontend/.env.development.local and restart it:

```env
VITE_USE_MOCK=true
```

A production build (`npm run build`) fails while VITE_USE_MOCK is true.

No backend, database, Docker, GitHub credentials or AI API
key is required for offline frontend testing.

Supported repository analysis fixtures:

- pallets/flask
- psf/requests
- psf/black
- expressjs/express

The pallets/click onboarding fixture contains a recorded
backend response. It is not live repository analysis and
does not provide a separate dashboard analysis fixture.

## Backend Integration

For local development the backend runs at http://localhost:8080. Create a
.env.development.local file inside the frontend directory:

```env
VITE_API_BASE_URL=http://localhost:8080
```

Restart the Vite development server after changing these
environment variables.

The backend must be running separately.

To return to offline mode, set VITE_USE_MOCK=true
and restart the development server.

A production build needs no variables: requests go to /api/... (and sign-in
to /auth/...) on the page's own domain, so serve both from the backend's
origin or proxy them to it.

Do not commit secrets or credentials.

## API Configuration

- Default backend URL: same origin. For local development set VITE_API_BASE_URL=http://localhost:8080
- Frontend origin: http://localhost:5173
- CORS configuration confirmed by the backend teammate.
- Allowed methods: GET, POST and OPTIONS.
- Allowed custom request header: Content-Type.
- Session credentials are enabled only for installation
  discovery and repository settings requests.

## GitHub App Integration

Installation URL:

https://github.com/apps/repoinsight-tool/installations/new

The frontend provides installation navigation, repository
selection and settings access states.

Live GitHub authentication, installation discovery and
server-side authorization require backend configuration.

## Onboarding Verification

The onboarding interface supports:

- Ready
- Pending
- Failed
- Stale results
- Not indexed
- Missing overview
- Missing guide
- Repository not found

Pending indexing status is polled every three seconds,
with a maximum of 60 requests.

Retry fetches the current status and does not trigger
reindexing.

The recorded pallets/click response has been tested
offline, including its overview, ten risky files,
two contributors and AI disclaimer.

All nine onboarding browser scenarios passed local testing.

## Settings

Mock settings are stored locally per repository.

Supported features include:

- High-risk threshold configuration
- Muted file selection
- Save and reset
- Repository-specific settings
- Unauthorized and forbidden access states

Mock settings do not recalculate fixture risk scores.

Live settings summary and file selection require an agreed
read-only backend endpoint.

## Project Structure

- src/api: API client and data hooks
- src/pages: Application pages
- src/components: Charts, tables and reusable UI
- src/mock: Offline fixtures and simulated responses
- tests: Automated frontend logic tests
- docs: Frontend API contract

## Automated Tests

```bash
npm test
npm run lint
npm audit
npm run build
```

Tests cover onboarding fixtures, Chat logic, rendered Chat interactions, Markdown security and the client against a local HTTP stub. The stub is not live backend verification.

## Production Build

```bash
npm run build
```

Latest local build: successful.

Large JavaScript chunk warnings remain a non-blocking
performance optimization task.

## Integration Status

Offline frontend functionality has been tested locally.

Remaining integration tasks:

- Live repository analysis and polling verification
- Live onboarding endpoint verification
- GitHub authentication and installation discovery
- Live repository settings verification
- Settings analysis data endpoint agreement
- Live Chat verification with Vasuki (ready, refusal, stale/older index and errors).

See docs/api-contract.md for API integration details.


## Chat handoff (Week 6)

- Mock mode is opt-in (VITE_USE_MOCK=true). With it on, open `/chat?repo=pallets%2Fclick` for an illustrative response; ask "What is the weather on Mars?" to simulate a full refusal. Mock answers are not real repository retrieval.
- Valid answer citations open/focus the corresponding main source cards. Other retrieved chunks are collapsed by default, including all chunks on a full refusal. A partial refusal is still a successful answer.
- Chat checks onboarding first. Ready enables sending even with no overview. A stale result remains usable; the answer shows the indexed commit reported by Chat.
- Pending polls every 3 seconds (60 requests maximum); failed/not indexed/missing do not continuously poll. Check again only refetches status. Pending/failed keeps Chat enabled when the current onboarding response includes previous guide data, even on first load. A coded Chat REPO_NOT_FOUND/REPO_NOT_INDEXED disables Chat until status is checked again.
- **Contract clarification (Vasuki, 17 Dec 2026, code inspection; live failed-run verification pending):** pending/failed plus previous guide data (guide, overview, riskyFiles or whoToAsk) signals an older ready index. Show the previous guide and a notice. Empty guide data in pending/failed stays disabled; scoring SHA or stale flag alone is not proof. Newest-run and scoring SHAs must not be labelled as the ready index SHA. Actual Chat response meta.commitSha supplies the answer commit; no new backend fields required. Demo pending-older and failed-older simulate this, and chatdisabled simulates the uncoded HTTP 404.
- Errors preserve the typed question. Rate limit/LLM unavailability show the supplied retry delay; no automatic question retries. Chat has no server conversation history. Clear chat and repository switches discard local conversation, and active requests are cancelled.
- Model-controlled raw HTML, links and remote images are not rendered as active content in Chat; only validated local citation links are interactive. No AI keys are used in the frontend.

### Live check with Vasuki (no backend installation)

1. Obtain a reachable development backend URL; localhost on Vasuki's machine is not reachable from yours. Ask him to allow the frontend origin in CORS; keep credentials out of frontend configuration.
2. Set `VITE_USE_MOCK=false` and `VITE_API_BASE_URL` in frontend/.env.local, then restart Vite.
3. Open `/onboarding?repo=pallets%2Fclick`; record index state and commit. Open `/chat?repo=pallets%2Fclick`, ask "How does Click handle command invocation?", and verify HTTP 200, source numbers and commit metadata.
4. Ask "What is the weather on Mars?" (unrelated to Click). Confirm a normal HTTP 200 refusal with no main citations and the returned chunks in the collapsed section, if the backend returns them.
5. Compare pending/failed, stale and older ready behavior with backend state; verify 404/429/503 messages using teammate-provided test scenarios, not repeated production requests.
6. Record actual status codes and response shapes in the PR; do not include secrets, tokens or private source content. Restore `VITE_USE_MOCK=true` afterward.
