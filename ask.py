"""
RepoInsight - Week 4 question answering over the codebase
Retrieves the top-k chunks for a question with search.py, builds a prompt that labels each
chunk [n] with its file, line range, risk level and top owner, and asks Claude to answer
from those chunks only, citing them as [n].

--dry-run   print the full prompt and a token estimate; no API call, no key needed.

Providers (--provider):
  anthropic (default)  Anthropic API via the anthropic SDK, model claude-haiku-4-5 unless
                       --model is given. Key from ANTHROPIC_API_KEY (read by the SDK).
  openai               any OpenAI-compatible chat completions endpoint, called with the
                       standard library: POST $OPENAI_BASE_URL/chat/completions. The base URL
                       defaults to the local OmniRoute server (http://localhost:20128/v1; port
                       from OmniRoute's PORT setting). OPENAI_API_KEY is sent as a bearer token
                       when set (a local OmniRoute may not need one).
                       --model takes one name or a comma-separated list, tried in order (default:
                       groq/openai/gpt-oss-120b,gemini/gemini-3.8-flash). The next model is tried
                       when one answers 503, takes longer than 45 seconds, or returns a blank
                       answer; each skipped model is reported on stderr and the model that
                       answered is named at the end. Any other error stops immediately.
Keys are only read from the environment; they are never printed, logged or stored.

Needs: pip install anthropic  (anthropic provider only), plus embed.py's packages.

Usage:
    python ask.py "how are fixtures resolved" [--index pytest_embeddings.json] [-k 5] [--dry-run]
                  [--provider anthropic|openai] [--model NAME[,NAME...]] [--include-tests]
                  [--max-per-file N] [--bm25-weight W]
Answers use temperature 0.1. Test code is left out of retrieval unless --include-tests is given.
Retrieval defaults (search.py): at most 2 chunks per file, 0.5 weight on BM25 keyword matching.
Citations the model writes as 【n】 or 【n†...】 are rewritten to [n].
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request

from search import DEFAULT_BM25_WEIGHT, DEFAULT_MAX_PER_FILE, retrieve

CLAUDE_MODEL = "claude-haiku-4-5"
MAX_TOKENS = 16000
TEMPERATURE = 0.1                 # factual answers about code (chatbot-settings.md section 4)
OMNIROUTE_BASE_URL = "http://localhost:20128/v1"
OPENAI_MAX_TOKENS = 4096          # free routed models often cap output lower than Claude
OPENAI_TIMEOUT = 45               # seconds without a response before the next model is tried
DEFAULT_OPENAI_MODELS = "groq/openai/gpt-oss-120b,gemini/gemini-3.8-flash"
NOT_FOUND = "not in the retrieved context"


class ModelFailed(Exception):
    """A model failed in a way that is worth retrying with the next one: 503, timeout, blank answer."""

SYSTEM = f"""You are RepoInsight's codebase assistant. You answer questions about a software \
repository using only the code excerpts provided in the user's message.

Each excerpt is numbered [n] and labelled with its file, line range, risk level and top owner. \
Risk levels come from RepoInsight's history analysis (HIGH means the file changes often, has \
concentrated ownership or is tightly coupled to other files); mention them only when they matter \
to the answer.

Rules:
- Base every claim on the excerpts. Cite the excerpt that supports it as [n], e.g. [2] or [1][3].
- Cite sources only as [n], and never add line numbers or ranges, because the line numbers come from the source list.
- Do not use outside knowledge of the project to fill gaps.
- If the excerpts do not contain the answer, or only part of it, say "{NOT_FOUND}" for the \
missing part instead of guessing.
- Be concise; refer to code by file and line range rather than repeating large blocks."""


def format_chunk(n, c):
    head = (f"[{n}] {c['file']}:{c['startLine']}-{c['endLine']} "
            f"(risk: {c.get('riskLevel') or 'n/a'}, owner: {c.get('topOwner') or 'unknown'})")
    return f"{head}\n```python\n{c['text'].rstrip()}\n```"


def build_user_message(question, chunks):
    parts = ["Code excerpts:", ""]
    parts += [format_chunk(n, c) + "\n" for n, c in enumerate(chunks, 1)]
    parts += [f"Question: {question}", "",
              f"Answer using only the excerpts above and cite them as [n]. If they do not "
              f'contain the answer, say "{NOT_FOUND}".']
    return "\n".join(parts)


# Some models cite as 【2】 or 【2†L5-L9】 (full-width brackets, a dagger, then a line range they
# invented); [2†L5-L9] with ordinary brackets is handled the same way.
CITATION_BRACKETS = re.compile(r"【\s*(\d+)\s*(?:†[^】]*)?】|\[(\d+)†[^\]]*\]")


def normalize_citations(text):
    """Turn 【n】 and 【n†...】 citations into the [n] the prompt asks for, dropping any text
    after the dagger (the line range the model added)."""
    return CITATION_BRACKETS.sub(lambda m: f"[{m.group(1) or m.group(2)}]", text)


def estimate_tokens(text):
    return round(len(text) / 4)          # rough: ~4 characters per token


def call_claude(system, user, model=CLAUDE_MODEL):
    if not os.environ.get("ANTHROPIC_API_KEY"):
        sys.exit("ANTHROPIC_API_KEY is not set. Set it in the environment, or use --dry-run.")
    try:
        import anthropic
    except ImportError:
        sys.exit("the anthropic package is missing: pip install anthropic")

    client = anthropic.Anthropic()       # reads ANTHROPIC_API_KEY itself
    try:
        response = client.messages.create(
            model=model, max_tokens=MAX_TOKENS, temperature=TEMPERATURE, system=system,
            messages=[{"role": "user", "content": user}],
        )
    except anthropic.AuthenticationError:
        sys.exit("The API rejected ANTHROPIC_API_KEY (authentication failed).")
    except anthropic.RateLimitError:
        sys.exit("Rate limited by the API; try again shortly.")
    except anthropic.APIStatusError as e:
        sys.exit(f"API error {e.status_code}: {e.message}")
    except anthropic.APIConnectionError:
        sys.exit("Could not reach the Anthropic API (network error).")

    if response.stop_reason == "refusal":
        sys.exit("The model declined to answer this question.")
    text = "".join(b.text for b in response.content if b.type == "text")
    if response.stop_reason == "max_tokens":
        text += "\n\n[answer cut off at the max_tokens limit]"
    return text, (response.usage.input_tokens, response.usage.output_tokens)


def call_openai_compatible(system, user, model):
    """POST an OpenAI-style chat completion; returns (text, (input_tokens, output_tokens))."""
    base = os.environ.get("OPENAI_BASE_URL") or OMNIROUTE_BASE_URL
    url = base.rstrip("/") + "/chat/completions"
    headers = {"Content-Type": "application/json"}
    key = os.environ.get("OPENAI_API_KEY")
    if key:
        headers["Authorization"] = f"Bearer {key}"
    body = json.dumps({
        "model": model, "max_tokens": OPENAI_MAX_TOKENS, "temperature": TEMPERATURE, "stream": False,
        "messages": [{"role": "system", "content": system},
                     {"role": "user", "content": user}],
    }).encode("utf-8")

    req = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=OPENAI_TIMEOUT) as resp:
            data = json.load(resp)
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", "replace")[:500]
        if e.code in (401, 403):
            hint = "set OPENAI_API_KEY" if not key else "OPENAI_API_KEY was rejected"
            sys.exit(f"{url} returned {e.code} ({hint}): {detail}")
        if e.code == 503:
            raise ModelFailed(f"503 from {url}: {detail}")
        sys.exit(f"{url} returned {e.code}: {detail}")
    except urllib.error.URLError as e:
        if isinstance(e.reason, TimeoutError):           # connect timeout
            raise ModelFailed(f"no answer within {OPENAI_TIMEOUT}s")
        sys.exit(f"Could not reach {url} ({e.reason}). Is the server running "
                 f"(OmniRoute: omniroute serve)? Set OPENAI_BASE_URL for another endpoint.")
    except TimeoutError:
        raise ModelFailed(f"no answer within {OPENAI_TIMEOUT}s")
    except json.JSONDecodeError:
        sys.exit(f"{url} returned a response that is not JSON.")

    if "error" in data and not data.get("choices"):
        err = data["error"]
        sys.exit(f"API error: {err.get('message', err) if isinstance(err, dict) else err}")
    try:
        choice = data["choices"][0]
        text = choice["message"].get("content") or ""
    except (KeyError, IndexError, TypeError, AttributeError):
        sys.exit("Unexpected response shape (no choices[0].message).")
    if not text.strip():
        raise ModelFailed(f"empty answer (finish_reason: {choice.get('finish_reason')})")
    if choice.get("finish_reason") == "length":
        text += "\n\n[answer cut off at the max_tokens limit]"
    served = data.get("model")
    if served and served != model:               # routers such as OmniRoute combos
        text += f"\n\n[served by {served}]"
    usage = data.get("usage") or {}
    return text, (usage.get("prompt_tokens", "?"), usage.get("completion_tokens", "?"))


def call_with_fallback(system, user, models):
    """Try each model in order; returns (text, usage, model that answered).

    Only ModelFailed (503, timeout, blank answer) moves on to the next model; each skipped
    model is reported on stderr. Any other error exits straight from call_openai_compatible.
    If every model fails, exits with one line per model.
    """
    failures = []
    for i, model in enumerate(models):
        try:
            text, usage = call_openai_compatible(system, user, model)
            return text, usage, model
        except ModelFailed as e:
            failures.append(f"{model}: {e}")
            more = f", trying {models[i + 1]}" if i + 1 < len(models) else ""
            print(f"{model} failed ({e}){more}", file=sys.stderr, flush=True)
    sys.exit("All models failed:\n  " + "\n  ".join(failures))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("question")
    ap.add_argument("--index", default="pytest_embeddings.json")
    ap.add_argument("-k", type=int, default=5)
    ap.add_argument("--include-tests", action="store_true",
                    help="also retrieve test code (see is_test_path in search.py); off by default")
    ap.add_argument("--max-per-file", type=int, default=DEFAULT_MAX_PER_FILE,
                    help=f"most chunks of one file in the top k, 0 = no cap (default "
                         f"{DEFAULT_MAX_PER_FILE})")
    ap.add_argument("--bm25-weight", type=float, default=DEFAULT_BM25_WEIGHT,
                    help=f"weight 0..1 of BM25 keyword matching (default {DEFAULT_BM25_WEIGHT})")
    ap.add_argument("--dry-run", action="store_true",
                    help="print the prompt and a token estimate without calling the API")
    ap.add_argument("--provider", choices=("anthropic", "openai"), default="anthropic")
    ap.add_argument("--model", help=f"model name (anthropic default: {CLAUDE_MODEL}). With "
                                    "--provider openai a comma-separated list, tried in order "
                                    f"(default: {DEFAULT_OPENAI_MODELS})")
    a = ap.parse_args()
    if a.k < 1:
        ap.error("-k must be at least 1")
    if a.max_per_file < 0 or not 0 <= a.bm25_weight <= 1:
        ap.error("--max-per-file must be 0 or more and --bm25-weight between 0 and 1")
    models = [m.strip() for m in (a.model or "").split(",") if m.strip()]
    if a.provider == "openai":
        models = models or DEFAULT_OPENAI_MODELS.split(",")
    elif len(models) > 1:
        ap.error("--model takes a list only with --provider openai")
    model = ", ".join(models) if a.provider == "openai" else (models[0] if models else CLAUDE_MODEL)
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    hits, _ = retrieve(a.question, a.index, a.k, a.include_tests, a.max_per_file, a.bm25_weight)
    chunks = [c for c, _ in hits]
    user = build_user_message(a.question, chunks)

    if a.dry_run:
        print("=== SYSTEM ===\n" + SYSTEM + "\n\n=== USER ===\n" + user + "\n")
        print(f"=== ESTIMATE ===\n~{estimate_tokens(SYSTEM + user)} input tokens "
              f"(system ~{estimate_tokens(SYSTEM)}, user ~{estimate_tokens(user)}; "
              f"~4 chars per token), {len(chunks)} chunks, {a.provider} model {model} (not called)")
        return

    if a.provider == "openai":
        answer, (tin, tout), model = call_with_fallback(SYSTEM, user, models)
    else:
        answer, (tin, tout) = call_claude(SYSTEM, user, model)
    print(normalize_citations(answer))
    print("\nSources:")
    for n, c in enumerate(chunks, 1):
        print(f"  [{n}] {c['file']}:{c['startLine']}-{c['endLine']} (risk: {c.get('riskLevel') or 'n/a'})")
    print(f"\nAnswered by {model} ({tin} input / {tout} output tokens, {a.provider})")


if __name__ == "__main__":
    main()
