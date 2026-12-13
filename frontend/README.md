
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
npm install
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
| My Repositories | /installed |
| Repository Settings | /settings/:owner/:repo |

## Offline Mock Mode

Mock mode is enabled by default.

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

Create a .env.local file inside the frontend directory:

```env
VITE_API_BASE_URL=http://localhost:8083
VITE_USE_MOCK=false
```

Restart the Vite development server after changing these
environment variables.

The backend must be running separately.

To return to offline mode, set VITE_USE_MOCK=true
and restart the development server.

Do not commit secrets or credentials.

## API Configuration

- Default backend URL: http://localhost:8083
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
node --test tests/onboarding.test.mjs
```

Latest local result: 3 passed, 0 failed.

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
- Chat frontend scope confirmation

See docs/api-contract.md for API integration details.
