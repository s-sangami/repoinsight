# RepoInsight chatbot settings (proposed starting values)

Status: DRAFT v0.1. These are proposed defaults for the RAG chatbot and the onboarding guide, not settings taken from existing code. They are starting points to be tuned against the test set in Weeks 6-9.

Owner: Sangami (settings and evaluation). Vasuki ports them to LangChain4j + pgvector.

---

## 1. Chunking

| Setting | Value | Why |
|---|---|---|
| Language order | Configured via `app.index.extensions` (default `.py`). Python chunks are never counted against the total chunk cap; non-Python chunks are capped at `app.index.max-chunks` | A repo in an unsupported language that contains only a README still gets a README-only index |
| Unit | One chunk per function or class (split on code structure) | Cutting code in the middle of a function loses its meaning |
| Chunk size | About 200 tokens, 30 tokens overlap | all-MiniLM-L6-v2 has a limit of about 256 tokens and silently truncates anything longer, so chunks must stay under it |
| Stored text | The full function text is stored with the chunk and used in the prompt | The embedding sees only the ~200-token chunk, but the model answers from the whole function |
| Fallback | Same 200 / 30 token windows | For files or blocks that can't be split by structure (config, long scripts, docs) |
| Skip | Same files the scorer excludes (tests, docs, vendored libraries, data) | Keeps the chatbot's view of the repo consistent with the risk scores |

Metadata stored with every chunk:
- `repo` (owner/repo)
- `path` (repo-relative, forward slashes, same format as the scoring output)
- `startLine` and `endLine`
- `riskScore` and `riskLevel` for the file (from the scoring output)
- `topOwner` and its share
- `coChanged` (top 10 partner paths)

Why: the chatbot can answer "who owns this?" and "what changes with it?" from metadata, and it can cite exact paths and lines.

## 2. Embeddings

| Setting | Value |
|---|---|
| Model | `all-MiniLM-L6-v2` (about 256-token input limit) |
| Dimension | 384. Must match the pgvector column exactly. Changing it later means re-embedding everything |
| Similarity | Cosine |
| `app.index.embed-max-seq-length` | Default 256. The maximum number of word-piece tokens the BERT tokenizer keeps per chunk before embedding. Valid range: 1 to 510 (the ONNX model accepts at most 512, with 2 reserved for `[CLS]` and `[SEP]`). The startup check rejects values outside this range. Already-indexed repos keep their old vectors until re-indexed |

## 3. Retrieval

| Setting | Starting value | Notes |
|---|---|---|
| Top-k | 5 chunks | Try 3 and 8 in the Week 8 evaluation |
| Similarity threshold | None | Use top-k only. Log similarity scores for every answer and tune a threshold from those logs in Week 8. Don't set a fixed cutoff before then |
| Extra retrieval | Also search literal identifiers and file names (exact text match) | Embeddings match concepts loosely and can miss an obvious file. Combine both and merge the results |
| Re-ranking | None at first | Add only if the evaluation shows irrelevant chunks ranking high |

## 4. Generation

| Setting | Value |
|---|---|
| LLM | Claude via the Anthropic API. The model is configurable |
| Fallback | Local Ollama model when the API is unavailable |
| Temperature | 0.1 (factual answers about code, not creative ones) |
| Max answer length | 16000 output tokens for Claude; 4096 for OpenAI-compatible endpoints such as OmniRoute, whose free routed models cap output lower (`ask.py`). The onboarding guide may be longer |
| Output format | Markdown. Inline code for paths and identifiers |

### API key

The Anthropic API key is read from an environment variable only. It is never written to config files, the repo or logs.

## 5. Prompt rules (system prompt)

The system prompt must say, in plain words:
1. Answer only from the retrieved context. Don't use outside knowledge about the repo.
2. Cite the file path (and lines) for every claim about the code.
3. If the context doesn't contain the answer, or only part of it, say "not in the retrieved context" for the missing part. Never guess.
4. Never invent file paths, function names, owners or scores.
5. Risk scores show potential areas of concern, not guaranteed bugs. Say so when discussing them.
6. Don't claim to understand the whole codebase. Only the retrieved parts.

## 6. Post-answer checks (guards against made-up output)

After each answer, the backend checks:
- Every file path mentioned in the answer exists in the repo's scored or indexed file list. If not, remove the claim or flag the answer.
- Every owner named in the answer appears in that file's metadata.
- Every risk score quoted matches the scoring output.

The share of answers that fail these checks is the hallucination measure for the Weeks 7-9 evaluation.

### Per-answer logging

For every answer, log: the retrieved chunks (path and lines), their similarity scores, the model name and version, and the result of each check above. The scores feed the Week 8 threshold tuning, and the rest feeds the evaluation.

## 7. Onboarding guide (`GET /api/repos/{owner}/{repo}/onboarding`)

Suggested structure for the generated Markdown:
1. Overview: what the repo is and its main folders
2. Where to start: README, entry points
3. Files that need extra care: top risk files with real numbers, taken from the scoring output and not written by the model
4. Who to ask: owners of those files
5. Files that change together: co-change groups
6. A fixed note: "AI-generated overview. It may contain inaccuracies, so verify against the code."

Rule: all numbers (scores, commit counts, owner shares) are inserted from the scoring output, not generated by the model.

## 8. How these will be tuned and evaluated (Weeks 6-9)

Metrics, scored on a frozen question set:
- Relevance: were the retrieved files the right ones?
- Correct owner: does the stated owner match the scoring output?
- Hallucination: share of answers failing the section 6 checks

Try one change at a time: chunk size (150, 200, 250 tokens), top-k (3, 5, 8), a similarity threshold (chosen from the logged scores), with and without literal search. Keep the test set fixed so results are comparable.

## 9. Open points to agree with Vasuki

1. Confirm the 384-dimension pgvector column for `all-MiniLM-L6-v2`
2. Which Claude model and which Ollama fallback model, and their context limits
3. Whether chunks are built at analysis time (in the job) or lazily on first question
4. Where the file and owner lookups for the post-answer checks come from (the analyze result is enough)
