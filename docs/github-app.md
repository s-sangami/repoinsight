# RepoInsight GitHub App

Status: v0.1 draft. Builds on `api-contract.md` (response shapes, job states, error codes) and `scoring-method.md` (how a score is computed).

---

## 1. Result store (PostgreSQL)

Scoring results are cached so a repo is only re-scored when its HEAD moves or the scoring config changes.

```sql
CREATE TABLE scored_results (
  id             bigserial   PRIMARY KEY,
  repo           text        NOT NULL,   -- owner/name, lower case, e.g. 'pallets/flask'
  commit_sha     text        NOT NULL,   -- HEAD commit SHA the result was computed at
  config_version text        NOT NULL,   -- "version" from config/weights.json
  scored_at      timestamptz NOT NULL,
  result_json    jsonb       NOT NULL,   -- the frontend response (api-contract.md section 4)
  UNIQUE (repo, commit_sha, config_version)
);
```

`ScoredResultService`:

- `findForHead(repo, sha, configVersion)`: a plain lookup on the unique key.
- `save(repo, sha, configVersion, result)`: inserts the row and, in the same transaction, deletes the repo's rows beyond the newest 3 by `scored_at`. Retention counts rows across config versions, so a save can evict a result stored under the current config version. Saving an existing key changes nothing.
- `scoreIfMissing(repo)`: runs `git fetch` on the cached clone (a failed fetch fails the call), reads the clone's real HEAD, and returns the stored result for it under the current config version. On a miss it runs the Java scorer and stores the result. The returned `commitSha` is the SHA that was scored. The 500 MB, 50,000-commit and 10-minute limits apply.

`result_json` is stored exactly as returned to the UI, so a cache hit and a fresh score are indistinguishable to the client.

## 2. App permissions and webhooks

Repository permissions:

| Permission | Access |
|---|---|
| Pull requests | Read and write |
| Contents | Read |
| Metadata | Read |
| Checks | Write |

Webhook events subscribed:

| Event | Actions |
|---|---|
| `pull_request` | `opened`, `synchronize`, `reopened` |
| `installation` | `created`, `deleted` |

## 3. PR comment and check run

For each PR event, the App posts a comment and a check run built from the job result for the PR's touched files. Files listed in the repo's `mutedFiles` (section 4) are excluded from both.

**Comment.** A Markdown table with columns `file`, `score`, `level`, `top owner`, one row per touched scored file. Below the table:

- **Missing co-change partners:** files that usually change with a touched file but are not in this PR, taken from the `coChanged` field of the job result.
- **Suggested reviewers:** the top owner of each HIGH file, deduplicated.

**Check run.** Title: "RepoInsight risk check".

| Condition | Conclusion |
|---|---|
| No scored file in the PR is HIGH | `success` (green) |
| Any scored file in the PR is HIGH | `failure` (red) |

## 4. Settings endpoint

`GET /api/settings/{repoId}` and `POST /api/settings/{repoId}`.

Request body (POST) and response body (GET and POST):

| Field | Type | Rule |
|---|---|---|
| `highThreshold` | integer 0-100 | Default 65. Must be greater than 40 |
| `mutedFiles` | list of strings | Exact paths only (no glob patterns in v1). Default `[]` |
| `updatedAt` | ISO 8601 | Response only |

MEDIUM is fixed at 40 and is not adjustable in v1.

Errors:

| HTTP | `code` | When |
|---|---|---|
| 400 | `BAD_PARAMETER` | `highThreshold` is 40 or below; message: "highThreshold must be greater than 40" |
| 404 | `SETTINGS_NOT_FOUND` | No saved settings; the response returns the defaults |
| 500 | `SETTINGS_SAVE_FAILED` | The settings could not be saved |

The existing flat error codes in `api-contract.md` section 5 also apply.

Auth: the httpOnly cookie set after the GitHub OAuth callback, plus the `permissions.admin` check (section 7). The frontend does not send a token in a header.

## 5. Screens (for Yuva)

Five screens:

1. **Landing page** (GitHub Pages): description, one dashboard screenshot, and an Install button linking to the GitHub App install URL.
2. **Post-install confirmation:** lists the repos the App can see, with an Open settings button per repo.
3. **Repo settings page:** risk overview, `highThreshold` slider, `mutedFiles` list, Save and Reset buttons, and a link to the dashboard. The risk overview reads the existing job result `summary` block (`filesScored`, `high`, `medium`, `low`, `unreliable`, `averageRisk`).
4. **Not-signed-in screen.**
5. **Not-an-admin screen.**

## 6. Analyse on install

On `installation.created`, for each repo in the installation, queue a scoring job (same as `POST /api/analyze`). If a repo exceeds the size or commit limits, log it and carry on; do not fail the installation.

## 7. Settings authentication (GitHub OAuth)

Only a repo admin who has installed the app may open that repo's settings.

Environment variables:

| Variable | Meaning |
|---|---|
| `GITHUB_CLIENT_ID` | OAuth client ID of the GitHub App |
| `GITHUB_CLIENT_SECRET` | OAuth client secret (server side only, never sent to the browser) |
| `GITHUB_OAUTH_CALLBACK_URL` | Registered callback; set to `https://{your-domain}/auth/github/callback` |

Flow:

1. **Login.** The UI sends the user to `GET /auth/github/login`. The backend generates a random `state` that encodes the repo ID, stores it in the session, and redirects to `https://github.com/login/oauth/authorize?client_id=…&redirect_uri=…&state=…`.
2. **Callback.** GitHub redirects to `GITHUB_OAUTH_CALLBACK_URL` with `code` and `state`. The backend rejects the request if `state` does not match the session.
3. **Token exchange.** The backend POSTs `code`, `GITHUB_CLIENT_ID` and `GITHUB_CLIENT_SECRET` to `https://github.com/login/oauth/access_token` and receives the user access token.
4. **`permissions.admin` check.** For the repo whose settings were requested, call `GET /repos/{owner}/{repo}` with the user token and require `permissions.admin == true`. Otherwise respond 403.
5. **Installation ID check.** Confirm the app is installed on that repo for this user: call `GET /user/installations/{installation_id}/repositories` (or list the user's installations) and require the repo to be in the result. Otherwise respond 403.
6. On success, the backend opens the settings session for that repo: it sets an httpOnly cookie and redirects to `/settings/{repoId}`.

The user token is used only for steps 4-5 and is not stored beyond the session.

Error codes (flat error shape, `api-contract.md` section 5):

| HTTP | `code` | When |
|---|---|---|
| 401 | `UNAUTHORIZED` | Not signed in |
| 403 | `FORBIDDEN` | Not an admin |

## 8. Install webhook handler

`POST /webhooks/github` receives GitHub App events. The handler verifies the `X-Hub-Signature-256` header against the webhook secret before doing anything.

On `installation` with `action: created`:

- For each repository in the payload's `repositories` list, queue one scoring job (the same job as `POST /api/analyze`, see `api-contract.md` 4.1; behaviour on oversized repos is in section 6).
- Respond `202` immediately; scoring runs asynchronously and writes to the result store (section 1).

On `installation` with `action: deleted`: cancel any queued jobs for that installation and log the deletion. Stored results are not deleted.

## 9. Deployment

The backend (Spring Boot, Java 21) and the PostgreSQL store are deployed on **AWS** (ap-south-1 (Mumbai)). This replaces the earlier Railway plan.

---

## Open items

- MEDIUM threshold adjustability (post-launch).
- Glob pattern support for `mutedFiles` (post-launch).
- ap-south-1 (Mumbai), Vasuki owns the account.
- Whether the landing page is on GitHub Pages or a custom domain.
- Confirmed: cache miss triggers re-score.
