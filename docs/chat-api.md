# RepoInsight Chat API

Status: v0.1 draft. Builds on `api-contract.md` (general rules, error shape, `meta` block) and `chatbot-settings.md` (chunking, embedding and retrieval settings). The prompt and the retrieval are the ones in `ask.py` and `search.py`, which are the Python reference for the Java port.

---

## 1. Endpoint

`POST /api/repos/{owner}/{repo}/chat`

Answers one question about a repo from its indexed code chunks. Each call stands alone: there is no conversation history in v1.

Flow:

1. Embed the question with `all-MiniLM-L6-v2`, normalised (the same model as the chunks).
2. Score every chunk of the repo as `(1 - w) * cosine + w * bm25 / max(bm25)`, where `cosine` is the embedding similarity and `bm25` is a keyword score over the chunk text and its file path (identifiers split on snake_case and camelCase, common question words ignored). `w` is 0.5 (`app.chat.bm25-weight`). Take the top `k` chunks (`k` = 5, `app.chat.top-k`), at most 2 per file (`app.chat.max-per-file`; 0 = no cap). Ties keep index order. Test code is left out (`search.is_test_path`, the same rule as `risk.in_scope`: folders named `test`, `tests`, `testing` or `__tests__`, files named `test_*`, `*_test.py`, `*.test.ts` and similar, and `conftest.py`; `--include-tests` turns this off in the Python tools).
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
- Cite sources only as [n], and never add line numbers or ranges, because the line numbers come from the source list.
- Do not use outside knowledge of the project to fill gaps.
- If the excerpts do not contain the answer, or only part of it, say "not in the retrieved context" for the missing part instead of guessing.
- Be concise; refer to code by file name rather than repeating large blocks.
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

After the call, citations the model writes as `【n】` or `【n†...】` (full-width brackets, optionally a dagger and a line range) are rewritten to `[n]` (`ask.normalize_citations`), and the `[served by ...]` note some routers add is dropped from `answer` and used for `model`.

A missing `riskLevel` is written as `n/a` and a missing `topOwner` as `unknown`. Chunk text is sent with trailing whitespace stripped.

**Call settings.**

| Setting | Value |
|---|---|
| Messages | One system message, one user message. No history |
| Max output tokens | 16000 for Claude; 4096 for OpenAI-compatible endpoints (free routed models cap output lower) |
| Timeout | 45 s without a response for OpenAI-compatible endpoints |
| Fallback | The model setting is an ordered list (default `groq/openai/gpt-oss-120b`, then `gemini/gemini-3.8-flash`). The next model is tried when one answers 503, times out, or returns a blank answer; any other error stops. `LLM_UNAVAILABLE` (section 5) is returned only when every model failed, and the response's `model` is the one that answered |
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
| 413 | `REPO_TOO_LARGE` | The repo has more chunks than `app.chat.max-chunks` (section 6, memory guard) |
| 429 | `RATE_LIMITED` | More than 10 chat requests a minute from one IP. `Retry-After` header and `retryAfterSeconds` are set |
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

Retrieval reads only the newest `commit_sha` that `IndexStatusStore.latestReady(repo)` reports. It does not use the `embedding` column's HNSW index: the score in section 1, `(1 - w) * cosine + w * bm25 / max(bm25)`, divides by the maximum BM25 over **all** of the repo's chunks, so it cannot be computed from an approximate top-N. The service scores every chunk exactly, the way `search.py` does:

1. Load the chunks of `(repo, newest commit_sha)` once: `file`, `chunk_id`, `start_line`, `end_line`, `text`, `risk_level`, `top_owner` and the embedding, ordered by `file, chunk_id` (the index order that breaks ties). Test code is not in the table (it is skipped when chunking), so the query-time test filter is a no-op for new indexes and is kept only for indexes built before the change.
2. Keep them in an in-memory cache keyed by `(repo, commit_sha)`. A new commit gets a new key; entries for other commits of the same repo are dropped when the new one is loaded, and the cache holds at most `app.chat.cache-repos` repos (least recently used goes first).
3. Per question: embed the question, take the dot product with every chunk's vector (vectors are L2-normalised), compute BM25 over the chunk texts and paths, combine, apply the per-file cap, take the top `k`.

**Memory guard.** A repo with more than `app.chat.max-chunks` chunks (default 20000) is not loaded. The endpoint answers 413 `REPO_TOO_LARGE` with a message saying the repo has too many chunks for chat, instead of running out of memory. A 384-float vector is 1.5 KB, so 20000 chunks is about 30 MB of vectors plus the text; the cache holds at most `app.chat.cache-repos` (default 3) repos.

For scale: pytest at `fc9a7ef67` is 5431 chunks from 265 files.

## 7. Retrieval evaluation

`eval_retrieval.py` with `eval/pytest_questions.json` (40 questions) measures retrieval. Each question lists the file or files that should be retrieved, chosen by reading the pytest source before any search was run. A question hits when at least one expected file is among the top-5 chunks' files; a `"match": "all"` question needs every expected file there. Index `pytest_embeddings.json`, k = 5.

The 40 questions are the 20 original ones (named after the code, `direct`) and 20 harder ones (`hard`):

| Category | Count | What it asks |
|---|---|---|
| `direct` | 20 | Wording uses the code's own names (q01-q20) |
| `vague` | 8 | No function or class names, e.g. "How does the tool decide to quit early after too many things have gone wrong?" (q21-q28) |
| `two-file` | 6 | Needs two different files, both in the top 5 (q29-q34) |
| `doc` | 3 | Behaviour shown in `doc/` examples (q35-q37) |
| `tests` | 3 | Behaviour shown in test code (q38-q40). The default test filter removes these files, so they cannot hit unless `--include-tests` is given |

Test code is left out of the search by default: 3491 chunks from 168 files, leaving 1940 chunks from 97 files. The rule is `search.is_test_path`, which reads the same lists in `config/weights.json` as `risk.in_scope` and the Java `FileScorer.inScope`: a folder named `test`, `tests`, `testing`, `__tests__` (any depth, any case), or a file name that starts with `test_`, ends in `_test.py`, `_tests.py`, `_test.go`, `.test.ts`, `.test.tsx`, `.test.js`, `.spec.ts` or `.spec.js`, or is `conftest.py`. Whole names only, so `latest_util.py` is kept. `eval/test_path_cases.json` (28 cases) and `tests/test_test_paths.py` check both functions against the same cases. No `src/` file is affected; `conftest.py` files and `bench/unit_test.py` are now excluded. An earlier rule matched `test_` anywhere in a file name and only `testing/` and `tests/` at the repo root.

**Two questions became unreachable with this rule.** q35 and q36 expect `conftest.py` files (the `doc/` examples for a JSON manifest directory and for YAML tests), which are now excluded, so they cannot hit unless `--include-tests` is given. They were not changed. With the 3 `tests` questions (q38-q40) that makes 5 of the 40 unreachable by default, so the by-default rates below are best read against 35 reachable questions.

### Settings compared (tests excluded)

Hit rate @5. `max/file` is `--max-per-file` (0 = no cap) and `bm25` is `--bm25-weight` (0 = embeddings only).

| max/file | bm25 | All 40 | Original 20 | New 20 | vague (8) | two-file (6) | doc (3) | tests (3) |
|---|---|---|---|---|---|---|---|---|
| 0 | 0 | 26/40 (65%) | 20/20 | 6/20 | 4/8 | 2/6 | 0/3 | 0/3 |
| 0 | 0.3 | 25/40 (62%) | 20/20 | 5/20 | 5/8 | 0/6 | 0/3 | 0/3 |
| 2 | 0 | 26/40 (65%) | 20/20 | 6/20 | 4/8 | 2/6 | 0/3 | 0/3 |
| 2 | 0.3 | 26/40 (65%) | 20/20 | 6/20 | 5/8 | 1/6 | 0/3 | 0/3 |
| **2** | **0.5 (default)** | **27/40 (68%)** | **20/20** | **7/20** | **5/8** | **2/6** | **0/3** | **0/3** |
| 2 | 0.7 | 26/40 (65%) | 20/20 | 6/20 | 4/8 | 2/6 | 0/3 | 0/3 |
| 1 | 0 | 27/40 (68%) | 20/20 | 7/20 | 5/8 | 2/6 | 0/3 | 0/3 |
| 1 | 0.3 | 30/40 (75%) | 20/20 | 10/20 | 6/8 | 4/6 | 0/3 | 0/3 |

- **A cap of 2 alone changes nothing** (26/40, the same as no cap). BM25 alone, with no cap, is slightly worse (25/40 at 0.3): it pulls more chunks from the file that already dominates, and the two-file questions drop to 0/6.
- **The best score is 1 chunk per file with BM25 at 0.2-0.3 (30/40, 75%).** The 0.2 and 0.3 weights gave 30/40 with identical category results; 0.5 gives 29/40. It is not the default: with one chunk per file the model gets 5 chunks from 5 different files, and for a question such as "how are fixtures resolved" that means a single `fixtures.py` chunk plus unrelated files. The hit rate only checks which file was found, so it cannot show that loss. Cap 2 with BM25 at 0.5 keeps more depth per file and scores 27/40.
- **With tests included** (`--include-tests`, 5431 chunks) the defaults score 28/40 (70%): original 18/20, new 10/20, vague 6/8, two-file 0/6, doc 2/3, tests 2/3. Before the cap and BM25 existed the same setting scored 25/40 (62.5%).

### Defaults (cap 2, BM25 0.5, tests excluded)

27/40 (68%), or 27/35 (77%) on the questions that can be reached. Compared with no cap and no BM25 (26/40): q28 (slowest tests), q29 (marker and keyword expressions) and q31 (debugger and capture) now hit; q33 (assertion truncation) and q34 (ini options) now miss. The 13 misses are q22, q24, q27 (vague), q30, q32, q33, q34 (two-file), q37 (doc), q35, q36 (conftest files, unreachable) and q38, q39, q40 (tests, unreachable). Under the earlier test-path rule the same settings scored 29/40 (29/37 reachable, 78%); the 2-question drop is q35 and q36 becoming unreachable, not a retrieval change. With tests included nothing changes: 28/40.

**These numbers are optimistic.** The cap, the BM25 weight and the test filter were all chosen on these same 40 questions, about 30 combinations in total, and the 20 harder questions were written by the same person who then tuned the settings. A different question set, or another repo, will probably score lower. Treat the table as a comparison between settings, not as the expected hit rate, and measure on fresh questions before relying on it.

Two-file questions remain the weakest. When one file fills the top 5, its partner never appears (all five chunks for q30 were `junitxml.py` before the cap).

---

## Open items

- `REPO_NOT_INDEXED` and `LLM_UNAVAILABLE` are new codes; add them to `api-contract.md` section 5. That section currently says 503 reuses `INTERNAL_ERROR`.
- `RepoChunker.isTestPath` (Java, `backend/`) still uses the old rule: `test_` anywhere in the file name, and `testing/` or `tests/` only at the repo root. It decides which files go into `code_chunks`, so it treats `latest_util.py` as a test and keeps `conftest.py`, `*_test.py` and nested `tests/` folders. It should use the `excluded` lists from `config/weights.json`, like `FileScorer.inScope`, and be checked against `eval/test_path_cases.json`.
- Test code is filtered at query time but still chunked and embedded. Skipping it at chunking time (`chatbot-settings.md` section 1) would shrink the pytest index from 5431 to 1940 chunks; the filter would then only matter for older indexes.
- Post-answer checks (`chatbot-settings.md` section 6) are not in `ask.py` yet, so the response has no field for their result.
- Whether the Ollama fallback is tried before returning `LLM_UNAVAILABLE`.
- Auth: whether chat needs the signed-in cookie or is open for analysed public repos.
