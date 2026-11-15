# RepoInsight Chat API

Status: v0.1 draft. Builds on `api-contract.md` (general rules, error shape, `meta` block) and `chatbot-settings.md` (chunking, embedding and retrieval settings). The prompt and the retrieval are the ones in `ask.py` and `search.py`, which are the Python reference for the Java port.

---

## 1. Endpoint

`POST /api/repos/{owner}/{repo}/chat`

Answers one question about a repo from its indexed code chunks. Each call stands alone: there is no conversation history in v1.

Flow:

1. Embed the question with `all-MiniLM-L6-v2`, normalised (the same model as the chunks).
2. Take the top `k` chunks of the repo by cosine similarity (`k` = 5, server config `app.chat.top-k`). Ties keep index order. Test code is left out: chunks whose path starts with `testing/` or `tests/`, or whose file name contains `test_` (`search.is_test_path`; `--include-tests` turns this off in the Python tools).
3. Build the prompt from those chunks (section 4) and call the LLM once.
4. Return the answer and the `k` chunks as `sources`, in the order they were numbered in the prompt.

`{owner}/{repo}` is matched case-insensitively, the same as `repo` in the result store (`github-app.md` section 1).

## 2. Request

```json
{ "question": "how are fixtures resolved" }
```

| Field | Type | Rule |
|---|---|---|
| `question` | string | Required. Trimmed before use; must be 1-2000 characters after trimming |

Unknown fields are ignored. `k` and the model are server settings, not request fields, so evaluation runs stay comparable.

## 3. Response

200, `Cache-Control: no-store`:

```json
{
  "answer": "Fixture resolution happens in two phases ... `_get_active_fixturedef` looks up `_arg2fixturedefs` [4] ...",
  "sources": [
    { "n": 1, "file": "src/_pytest/fixtures.py", "startLine": 1119, "endLine": 1125, "riskLevel": "HIGH" },
    { "n": 2, "file": "src/_pytest/fixtures.py", "startLine": 1764, "endLine": 1794, "riskLevel": "HIGH" },
    { "n": 3, "file": "src/_pytest/fixtures.py", "startLine": 1527, "endLine": 1538, "riskLevel": "HIGH" },
    { "n": 4, "file": "src/_pytest/fixtures.py", "startLine": 718,  "endLine": 742,  "riskLevel": "HIGH" },
    { "n": 5, "file": "src/_pytest/fixtures.py", "startLine": 450,  "endLine": 472,  "riskLevel": "HIGH" }
  ],
  "model": "gemini-3.8-flash",
  "meta": { "repo": "pytest-dev/pytest", "...": "see api-contract.md section 1" }
}
```

| Field | Meaning |
|---|---|
| `answer` | Markdown. Cites sources as `[n]`. May contain the phrase `not in the retrieved context` (section 4) for parts the chunks do not cover. If the model stopped at its token limit, ends with `[answer cut off at the max_tokens limit]` |
| `sources` | Every chunk given to the model, citation order, length `k`. A source the answer does not cite is still listed |
| `sources[].n` | The number the answer uses to cite it, 1..`k` |
| `sources[].file` | Repo-relative path, forward slashes |
| `sources[].startLine`, `endLine` | 1-based, inclusive |
| `sources[].riskLevel` | `HIGH`, `MEDIUM`, `LOW`, or `null` for files outside the scored set (tests, docs, excluded folders) |
| `model` | The model that actually served the answer, as the provider reports it. A router (OmniRoute) may serve a different model than the one requested |
| `meta` | The repo `meta` block (`api-contract.md` section 1) |

The answer is returned as one JSON body; there is no streaming in v1.

## 4. Prompt rules

Taken from `ask.py`; the Java port must send the same text so answers can be compared with the Python reference.

**System prompt** (verbatim):

```
You are RepoInsight's codebase assistant. You answer questions about a software repository using only the code excerpts provided in the user's message.

Each excerpt is numbered [n] and labelled with its file, line range, risk level and top owner. Risk levels come from RepoInsight's history analysis (HIGH means the file changes often, has concentrated ownership or is tightly coupled to other files); mention them only when they matter to the answer.

Rules:
- Base every claim on the excerpts. Cite the excerpt that supports it as [n], e.g. [2] or [1][3].
- Do not use outside knowledge of the project to fill gaps.
- If the excerpts do not contain the answer, or only part of it, say "not in the retrieved context" for the missing part instead of guessing.
- Be concise; refer to code by file and line range rather than repeating large blocks.
```

**User message.** One block per chunk, numbered from 1 in similarity order, then the question:

````
Code excerpts:

[1] src/_pytest/fixtures.py:1119-1125 (risk: HIGH, owner: Ran Benita)
```python
<chunk text>
```

[2] ...

Question: how are fixtures resolved

Answer using only the excerpts above and cite them as [n]. If they do not contain the answer, say "not in the retrieved context".
````

A missing `riskLevel` is written as `n/a` and a missing `topOwner` as `unknown`. Chunk text is sent with trailing whitespace stripped.

**Call settings.**

| Setting | Value |
|---|---|
| Messages | One system message, one user message. No history |
| Max output tokens | 16000 for Claude; 4096 for OpenAI-compatible endpoints (free routed models cap output lower) |
| Timeout | 180 s for OpenAI-compatible endpoints |
| Temperature | 0.1 |
| Providers | Anthropic API (default model `claude-haiku-4-5`), or any OpenAI-compatible `/chat/completions` endpoint such as a local OmniRoute (`http://localhost:20128/v1`) |
| Keys | From environment variables only (`ANTHROPIC_API_KEY`, `OPENAI_API_KEY`); never logged, stored or returned |

## 5. Errors

Flat error shape, `api-contract.md` section 5.

| HTTP | `code` | When |
|---|---|---|
| 400 | `BAD_PARAMETER` | `question` missing, not a string, empty or only whitespace (message: "question must not be empty"), or longer than 2000 characters |
| 404 | `REPO_NOT_FOUND` | The repo has not been analysed |
| 404 | `REPO_NOT_INDEXED` | The repo is analysed but has no chunks yet (chunking or embedding has not run, or failed) |
| 503 | `LLM_UNAVAILABLE` | The LLM could not answer: provider unreachable, timed out, returned an error status (401/403/429/5xx), a body that is not JSON, or an empty answer. `retryAfterSeconds` is set when the provider gave one (e.g. Gemini's "high demand" 503 with `retry_after: 24`) |
| 500 | `INTERNAL_ERROR` | Anything else |

Provider error text is logged but not copied into `message`, since it can carry account details. The message says which kind of failure it was, e.g. "The language model is busy; try again in 24 seconds."

An answer that says `not in the retrieved context` is a normal 200, not an error.

## 6. Chunk table (PostgreSQL + pgvector)

One row per chunk from `chunk.py`, with its embedding from `embed.py`.

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE code_chunks (
  id          bigserial    PRIMARY KEY,
  repo        text         NOT NULL,   -- owner/name, lower case, e.g. 'pytest-dev/pytest'
  commit_sha  text         NOT NULL,   -- HEAD commit SHA the chunks were cut from
  file        text         NOT NULL,   -- repo-relative path, forward slashes
  chunk_id    integer      NOT NULL,   -- 0-based position within the file
  start_line  integer      NOT NULL,   -- 1-based, inclusive
  end_line    integer      NOT NULL,   -- 1-based, inclusive
  text        text         NOT NULL,   -- exact source slice; a file's chunks in chunk_id order rebuild it
  risk_score  real,                    -- file's score, null if the file is not scored
  risk_level  text,                    -- 'HIGH' | 'MEDIUM' | 'LOW', null if not scored
  top_owner   text,                    -- name of the largest owner ('Others' skipped), null if not scored
  co_changed  jsonb        NOT NULL DEFAULT '[]',  -- up to 10 partner paths
  embedding   vector(384)  NOT NULL,   -- all-MiniLM-L6-v2, L2-normalised
  UNIQUE (repo, commit_sha, file, chunk_id),
  CHECK (start_line >= 1 AND end_line >= start_line)
);

CREATE INDEX code_chunks_repo_sha ON code_chunks (repo, commit_sha);
CREATE INDEX code_chunks_embedding ON code_chunks USING hnsw (embedding vector_cosine_ops);
```

Field mapping to the chunk JSON: `startLine` → `start_line`, `endLine` → `end_line`, `riskScore` → `risk_score`, `riskLevel` → `risk_level`, `topOwner` → `top_owner`, `coChanged` → `co_changed`. The risk columns copy the file's values from the scoring output at chunking time; they are not recomputed per chunk.

Retrieval reads only the newest `commit_sha` indexed for the repo:

```sql
SELECT file, start_line, end_line, text, risk_level, top_owner,
       1 - (embedding <=> :q) AS similarity
FROM code_chunks
WHERE repo = :repo AND commit_sha = :sha
ORDER BY embedding <=> :q, id
LIMIT :k;
```

The HNSW index is approximate. The Python reference does an exact search, so for parity checks either run the query with `SET hnsw.ef_search` high enough to return exact results, or compare against an exact scan.

For scale: pytest at `fc9a7ef67` is 5431 chunks from 265 files.

## 7. Retrieval baseline

`eval_retrieval.py` with `eval/pytest_questions.json` (20 questions, each with the file or files that should be retrieved) measures retrieval. A question hits when at least one expected file is among the top-5 chunks' files. Index `pytest_embeddings.json`, k = 5.

| Run | Chunks searched | Hit rate @5 | Misses |
|---|---|---|---|
| Baseline, tests included (`--include-tests`) | 5431 | 18/20 (90%) | q04 stdout/stderr capture (`capture.py`): top 5 are `_py/path.py` and test files. q16 `pytest.warns` (`recwarn.py`): top 5 are `hookspec.py`, `terminal.py` and test files |
| Tests excluded (default) | 1948 | 20/20 (100%) | None |

Excluding test code drops 3483 chunks from 162 files (all of `testing/` plus 12 `test_*.py` examples under `doc/`); no `src/` file is affected. No question got worse: q04 now hits at rank 2 and q16 at rank 4, and q02, q09, q11, q17 and q18 move up to rank 1. Every other question keeps its rank.

20/20 means the set no longer separates settings at k = 5; harder questions are needed before tuning k or chunk size. Changes are measured one at a time (`chatbot-settings.md` section 8).

---

## Open items

- `REPO_NOT_INDEXED` and `LLM_UNAVAILABLE` are new codes; add them to `api-contract.md` section 5. That section currently says 503 reuses `INTERNAL_ERROR`.
- Test code is filtered at query time but still chunked and embedded. Skipping it at chunking time (`chatbot-settings.md` section 1) would shrink the pytest index from 5431 to 1948 chunks; the filter would then only matter for older indexes.
- Post-answer checks (`chatbot-settings.md` section 6) are not in `ask.py` yet, so the response has no field for their result.
- Whether the Ollama fallback is tried before returning `LLM_UNAVAILABLE`.
- Auth: whether chat needs the signed-in cookie or is open for analysed public repos.
