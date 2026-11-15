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

The PR review logic reads the full scored set from the DB, not the 200-file capped frontend JSON. The 200-file cap is for the UI only.

If the base branch HEAD has moved since the stored result, the backend re-scores on the cached clone and stores the new result before posting the comment. No stale data is ever served.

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

For each PR event, the App posts a comment and a check run.

**Comment.** The comment shows a Markdown table of all changed files that are scored, up to 20 rows. If more than 20, add "and N more files not shown". Columns: `file`, `score`, `level`, `top owner`. Changed files not in the scored set get a row with the path, dashes for score and level, and "not in scored set". Below the table:

- **Missing co-change partners:** up to 5 per file, then "and N more".
- **Suggested reviewers:** up to 3, then "and N more".

Muted files (`mutedFiles`, section 4) are excluded from the table and from the check colour.

**Check run.** Title: "RepoInsight risk check". The check is red if any changed non-muted file is HIGH. Unscored files do not affect the check colour.

| Condition | Conclusion |
|---|---|
| No changed non-muted file is HIGH | `success` (green) |
| Any changed non-muted file is HIGH | `failure` (red) |

### pr_review input and output

**Input:**

- List of changed file paths (from the webhook payload via the GitHub API).
- Full scored set from the DB for the base HEAD (not the capped frontend JSON).
- Repo settings (`highThreshold`, `mutedFiles`).

**Output:** an array with one object per changed file:

| Field | Meaning |
|---|---|
| `path` | Changed file path |
| `riskScore` | Score, or null if not in the scored set |
| `riskLevel` | Level, or null if not in the scored set |
| `topOwner` | Object with `name` and `percent` |
| `missingPartners` | List of co-change partners not in the PR |
| `isMuted` | Boolean |

Plus a top-level `suggestedReviewers` list: the top owner of each HIGH non-muted changed file, deduplicated, with the PR author excluded and bots excluded (name ending in `[bot]` or `bot`). If the PR author is the sole owner, show the second owner or say "No reviewer suggestion (author is top owner)".

## 4. Settings endpoint

`GET /api/settings/{repoId}` and `POST /api/settings/{repoId}`.

Request body (POST) and response body (GET and POST):

| Field | Type | Rule |
|---|---|---|
| `highThreshold` | integer 41-100 | Default 65. Range is 41-100 (must be greater than 40) |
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

### Post-install repo list

Screen 2 reads the repos from `GET /api/installations`, after a repo-less sign-in.

**Sign-in.** Send the browser to `GET /auth/github/login` with no `repo` parameter (an optional `installationId` is accepted and carried in the state, but it does not filter the list). The callback lists everything the user can see: every installation of the App they can access (`GET /user/installations`) and each one's repositories (`GET /user/installations/{installation_id}/repositories`). It then discards the user token, keeps the list on the server under a new random session id, sets the `ri_user_session` cookie (httpOnly, `Secure`, SameSite per config, path `/api/installations`, valid as long as the settings session and never longer than the GitHub token), and redirects to `{app.frontend-url}{app.post-install-path}` (default `/installed`). On failure it redirects there with `?error=CODE` (`UNAUTHORIZED`, `FORBIDDEN`, `RATE_LIMITED` or `INTERNAL_ERROR`) and sets no cookie. With a `repo` parameter the login is the settings sign-in of section 7, unchanged.

**Request.** `GET /api/installations`, no parameters and no body. Authentication is the `ri_user_session` cookie only; the frontend sends no header. It is a different cookie from the settings session, and neither is accepted in place of the other.

**Response** (200, `Cache-Control: no-store`):

```json
{
  "installations": [
    { "installationId": 123, "account": "s-sangami", "repositories": ["s-sangami/repoinsight"] }
  ],
  "truncated": true
}
```

`repositories` holds full names (`owner/name`). `truncated` is present, and `true`, only when a cap cut the list short; show "list incomplete" when it is set. The caps are 20 installations, 500 repositories per installation and 1000 repositories in all; an installation that no longer fits is still listed, with an empty `repositories`.

**Errors.**

| HTTP | `code` | When |
|---|---|---|
| 401 | `UNAUTHORIZED` | No cookie, a forged or expired cookie, or the server no longer holds the list (it expired, was evicted, or the server restarted). Send the user back to `GET /auth/github/login` |
| 429 | `RATE_LIMITED` | More than 60 reads per minute for one session (`app.installations.reads-per-minute`) |

The list is a snapshot taken at sign-in, held in memory by one server instance (at most `app.installations.max-snapshots`, default 200) and not refreshed. After installing another repo, sign in again. Behind several instances a request that reaches another instance gets a 401 and the user signs in again.

The landing page is hosted on GitHub Pages at s-sangami.github.io/repoinsight. The privacy policy is a `privacy.md` on the same site (one paragraph: stores repo names, file paths and risk scores; no data sold; uninstall removes all data). The support URL is the GitHub Issues link on the repo.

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

OAuth scope: `repo`. `GITHUB_CLIENT_SECRET` is the secret env var name.

The user token is used only for steps 4-5 and is not stored beyond the session. The repo-less sign-in of section 5 (post-install repo list) uses the token only to list the user's installations and repositories; the token is discarded before that list is stored, and only the list is kept.

Error codes (flat error shape, `api-contract.md` section 5):

| HTTP | `code` | When |
|---|---|---|
| 401 | `UNAUTHORIZED` | Not signed in |
| 403 | `FORBIDDEN` | Not an admin |

## 8. Install webhook handler

`POST /webhooks/github` receives GitHub App events. The handler verifies the `X-Hub-Signature-256` header against the webhook secret before doing anything.

Before AWS exists, use ngrok (`ngrok http 8080`) for the webhook URL. The URL changes each ngrok session on the free tier, so update it in the App settings each time.

On `installation` with `action: created`:

- For each repository in the payload's `repositories` list, queue one scoring job (the same job as `POST /api/analyze`, see `api-contract.md` 4.1; behaviour on oversized repos is in section 6).
- Respond `202` immediately; scoring runs asynchronously and writes to the result store (section 1).

On `installation` with `action: deleted`: cancel any queued jobs for that installation and log the deletion. Stored results are not deleted.

## 9. Deployment

The backend (Spring Boot, Java 21) and the PostgreSQL store are deployed on **AWS** (ap-south-1 (Mumbai)). This replaces the earlier Railway plan.

## 10. App registration checklist

- GitHub App name: RepoInsight
- Owner: s-sangami
- Permissions: pull requests read/write, contents read, metadata read, checks write
- Webhook events: `pull_request` (opened, synchronize, reopened), `installation` (created, deleted)
- Webhook URL: ngrok URL for dev, AWS URL for production
- Webhook secret: `GITHUB_WEBHOOK_SECRET` env var
- Private key: generate in GitHub App settings, store directly in AWS Secrets Manager as `GITHUB_APP_PRIVATE_KEY`; never commit to the repo or paste in chat

---

## Open items

- MEDIUM threshold adjustability (post-launch).
- Glob pattern support for `mutedFiles` (post-launch).
- ap-south-1 (Mumbai), Vasuki owns the account.
- Whether the landing page is on GitHub Pages or a custom domain.
- Confirmed: cache miss triggers re-score.
