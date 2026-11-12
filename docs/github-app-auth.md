# PR review: proposed wording for `github-app.md` section 3

Status: proposal. `docs/github-app.md` has uncommitted edits owned by Sangami, so this is kept here until they can fold it in. It replaces section 3 ("PR comment and check run") and adds the settings source the review reads.

## 3. PR comment and check run (replacement text)

For each PR event (`opened`, `synchronize`, `reopened`) the App scores the repo's default branch, picks out the scored files the PR touches and posts one comment and one check run.

**Scored commit.** The backend runs `git fetch` on its clone and scores the default branch's HEAD at that moment (reusing a stored result for the same SHA and config version). It is not pinned to the PR's base. The SHA actually scored is shown in the comment and check footer.

**Files.** A PR file counts if it exists after the PR and is in the scored result. Deleted files are skipped; a renamed file counts under its new name. Files in the repo's `mutedFiles` (section 4) stay in the backend's review objects with `isMuted = true` but are left out of the comment table, the co-change list, the reviewer list and the check.

**Levels.** Each file's level is judged by the repo's `highThreshold` (section 4, default 65), with MEDIUM fixed at 40. When the threshold equals the scoring config's own (65), the stored level is used as is, so the comment cannot disagree with the dashboard. The threshold used is printed in the footer.

**Comment.** One comment per PR, found by the hidden marker `<!-- repoinsight:risk-review sha=<head sha> -->` and edited in place on every later event; a new one is posted only if none exists. Only a comment authored by a bot is treated as ours. The marker records the PR head SHA the comment was built for. Before editing, the backend asks GitHub how the event's head compares with that SHA; if the event's head is behind it (a later push finished first), the update is skipped. A comment without a SHA, a force-pushed-away SHA (diverged or not found) or a failed comparison is updated. Contents:

- A Markdown table with columns `file`, `score`, `level`, `top owner`, one row per touched scored, non-muted file, highest risk first (at most 100 rows). A file with `reliable: false` shows `(limited history)` after its level.
- **Missing co-change partners:** files in the touched files' `coChanged` lists that the PR does not touch (renamed-away and deleted paths count as touched) and that are not muted. At most 10.
- **Suggested reviewers:** the top owner of each blocking HIGH file (below), without duplicates, without bots (names ending in `[bot]`), without the PR author where the author's login equals the owner name case-insensitively (no mapping from git author names to logins exists yet, so a miss is accepted), at most 3. Names are shown in code spans and never as `@` mentions, because they are git author names, not GitHub logins.
- Footer: `Scored against <short sha> (default branch) · HIGH at <highThreshold> and above`, and, when any touched file is muted, `N muted files not shown`.

**Check run.** Name and title: "RepoInsight risk check". It is created on the PR's head SHA.

| Condition | Conclusion |
|---|---|
| No non-muted HIGH file with a reliable score in the PR | `success` (green) |
| Any non-muted HIGH file with a reliable score in the PR | `failure` (red) |

A HIGH file with `reliable: false` gets the "limited history" note and does not turn the check red; the check summary says how many such files were ignored. Muted files never count.

**When the review fails** (GitHub error, rate limit, clone or scoring failure), no comment is posted or changed. A check run named "RepoInsight risk check" with conclusion `neutral` and title "Could not analyse this PR" is created on the head SHA, with the fixed text "RepoInsight could not score this pull request. This is not a risk finding. It will be tried again on the next push." The cause is logged only (exception class and message), never shown on the PR.

## Settings source

The review reads `highThreshold` and `mutedFiles` through a `SettingsProvider` (`forRepo(owner/name)`). Until the settings endpoint of section 4 exists, `DefaultSettingsProvider` returns the defaults (65, no muted files). The endpoint's store replaces that bean; nothing else changes.

# Settings endpoint and sign-in: proposed wording for `github-app.md` sections 4 and 7

Same status as above: a proposal, kept here until `docs/github-app.md` is free to edit.

## 4. Settings endpoint (replacement text)

`GET /api/settings/{owner}/{repo}` and `POST /api/settings/{owner}/{repo}` (the repo is two path segments because `owner/name` has a slash).

Request body (POST) and response body (GET and POST):

| Field | Type | Rule |
|---|---|---|
| `highThreshold` | integer | 41 to 100, default 65. Must be greater than 40 (a number with a fraction, or a string, is rejected) |
| `mutedFiles` | list of strings | Exact repo-relative paths, at most 500 entries of at most 1,024 characters. Entries are trimmed and de-duplicated. No glob patterns: `*` and `?` are rejected (other characters, such as `[id].tsx`, are fine). No leading or trailing `/`, no `\`, no `//`, no `.` or `..` segments, no control characters. Default `[]` |
| `updatedAt` | ISO 8601 or `null` | Response only; `null` until saved |
| `saved` | boolean | Response only; `false` when nothing is saved yet and the defaults are returned |
| `canEdit` | boolean | Response only; `true` for an admin session |

POST replaces the whole record: an omitted field takes its default. Unknown fields are rejected. The response lists `mutedFiles` in code-point order. MEDIUM is fixed at 40.

A GET for a repo with nothing saved is `200` with the defaults and `saved: false`. (`SETTINGS_NOT_FOUND` is dropped.)

| HTTP | `code` | When |
|---|---|---|
| 400 | `BAD_PARAMETER` | Invalid input; message for a low threshold: "highThreshold must be greater than 40" |
| 401 | `UNAUTHORIZED` | No session cookie, or it is expired or invalid: sign in again |
| 403 | `FORBIDDEN` | POST without an admin session, a session for another repo, or a POST whose `Origin` is not a configured origin |
| 429 | `RATE_LIMITED` | More than 10 writes (or 60 reads) per minute for the repo; `retryAfterSeconds` and `Retry-After` are set |
| 500 | `SETTINGS_SAVE_FAILED` | The settings could not be saved. **New code, not in the contract yet** |
| 500 | `INTERNAL_ERROR` | GitHub sign-in is not configured |

Contract changes to announce: `SETTINGS_SAVE_FAILED` is new; `RATE_LIMITED` is now also returned for the backend's own request limits (the contract says it only covers GitHub calls).

**Auth.** The httpOnly session cookie `ri_session` (section 7). GET needs a session for that repo (read access is enough). POST needs an admin session. The dashboard sends requests with `credentials: "include"` and never holds a GitHub token.

**Review.** The PR review reads these settings. If the read fails, the review fails and the neutral "Could not analyse this PR" check is posted, instead of judging the PR by the defaults.

## 7. Settings authentication (replacement text)

Only someone with access to the repo, on a repo the App is installed on, gets a settings session; only an admin can change settings.

Environment variables (environment only, never `application.properties`; read on first use, so the app starts without them and a missing or unusable value then fails with `INTERNAL_ERROR` "GitHub sign-in is not configured."):

| Variable | Meaning |
|---|---|
| `GITHUB_CLIENT_ID` | OAuth client ID of the GitHub App |
| `GITHUB_CLIENT_SECRET` | OAuth client secret. Also the root of the keys that sign `state` and the session; rotating it signs everyone out |
| `GITHUB_OAUTH_CALLBACK_URL` | Registered callback, `https://{api-host}/auth/github/callback` (`http` only for `localhost`) |

Flow:

1. **Login.** The dashboard sends the browser to `GET /auth/github/login?repo=owner/name[&installationId=N]`. The backend creates a random nonce, signs a `state` (repo, optional installation ID, expiry 10 minutes, nonce), sets the nonce as the httpOnly cookie `ri_state` (`SameSite=Lax`, so it survives the redirect back from GitHub; path `/auth/github`) and redirects to GitHub's authorize URL.
2. **Callback.** `GET /auth/github/callback?code&state`. The backend rejects the request (`400 BAD_PARAMETER`, flat JSON) unless the `state` signature and expiry are valid and its nonce equals the `ri_state` cookie. The state cookie is cleared whatever happens, so a state is used once.
3. **Token exchange.** The backend posts the code, client ID, secret and callback URL to GitHub and receives the user token and its `expires_in` (if any).
4. **Repo access.** `GET /repos/{owner}/{repo}` with the user token. No read access: `FORBIDDEN`. `permissions.admin` decides the session's admin flag.
5. **Installation.** As the App (JWT), `GET /repos/{owner}/{repo}/installation`. The App not being installed there, or an `installationId` from step 1 that differs, is `FORBIDDEN`.
6. **Session.** The user token is dropped here. It is never stored, logged or sent to the dashboard. The backend sets `ri_session`, a signed value holding the repo, the admin flag and an expiry: `httpOnly`, `Secure`, `SameSite=Strict`, path `/api`, lifetime 30 minutes or the token's `expires_in`, whichever is shorter. Then it redirects to `{frontend}/settings/{owner}/{repo}`.

If step 3, 4 or 5 fails, the backend redirects to the same dashboard URL with `?error=UNAUTHORIZED`, `FORBIDDEN`, `REPO_NOT_FOUND` or `RATE_LIMITED`, for the not-signed-in and not-an-admin screens.

**Re-login.** When the session expires or is missing, the settings API returns `401 UNAUTHORIZED`; the dashboard sends the user through step 1 again. There is no refresh flow.

**CSRF and CORS.** The session cookie is `SameSite=Strict`, which requires the dashboard and the API to be on the same site (for example `app.example.com` and `api.example.com`); `app.session.same-site` can be changed if they are not. POST also requires an `Origin` header that equals a configured origin. CORS allows only the exact origins in `app.cors.allowed-origins`, with credentials, the methods GET, POST and OPTIONS and the `Content-Type` header; a wildcard origin stops the app from starting.
