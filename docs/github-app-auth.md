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
