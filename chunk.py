"""
RepoInsight - chunker for retrieval
Splits every .py file in a local repo clone into ~200-token chunks and tags each chunk with
its file's risk metadata from a scored JSON file (the frontend shape written by
risk.py --frontend-json, e.g. pytest_frontend.json).

Splitting:
  1. Top-level functions and classes (decorators included) are the first boundaries; the
     code between them (imports, constants, module docstring) forms its own segments.
  2. A class that is too big is split again on its method boundaries.
  3. Anything still too big is split by lines, up to the token budget.
  4. Small neighbouring segments are merged back together while they fit the budget,
     so chunks land near the target size instead of being tiny.
Chunks are exact slices of the source: joining a file's chunks in chunk_id order gives the
file back byte for byte. A single line longer than the budget stays whole. Files that do
not parse (e.g. Python 2) are split by lines only.

Tokens are counted with a regex (each word/number is one token, each other non-space
character is one), a stdlib-only approximation of an LLM tokenizer for code.

Per chunk:
  {"file", "chunk_id", "startLine", "endLine", "text", "riskScore", "riskLevel", "topOwner",
   "coChanged"}
startLine/endLine are the 1-based numbers of the chunk's first and last source line.
Files that are not in the scored JSON (tests, excluded folders) are still chunked, with
riskScore/riskLevel/topOwner null and coChanged []. topOwner is the author with the largest
ownership share ("Others" skipped); the scored JSON carries names, not emails.

Usage:
    python chunk.py <repo_path> <scored.json> [-o out.json] [--max-tokens 200]
Default output: <repo>_chunks.json, <repo> being the last part of the scored JSON's "repo"
field (pytest-dev/pytest -> pytest_chunks.json).
"""
import argparse
import ast
import json
import os
import re
import subprocess
import sys
import tokenize

TOKEN_RE = re.compile(r"\w+|[^\w\s]")
SKIP_DIRS = {".git", ".hg", ".tox", ".nox", ".venv", "venv", "env", "__pycache__",
             "node_modules", "build", "dist", ".eggs", ".mypy_cache", ".pytest_cache"}


def count_tokens(text):
    return len(TOKEN_RE.findall(text))


def list_py_files(repo):
    """Tracked .py files when repo is a git clone (skips venvs and build output), else a walk."""
    try:
        out = subprocess.run(["git", "-C", repo, "-c", "core.quotepath=off", "ls-files", "-z",
                              "--", "*.py"], capture_output=True, check=True).stdout
        files = [p for p in out.decode("utf-8").split("\0") if p]
        return sorted(p for p in files if os.path.isfile(os.path.join(repo, p)))
    except (OSError, subprocess.CalledProcessError):
        pass
    files = []
    for root, dirs, names in os.walk(repo):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS and not d.endswith(".egg-info")]
        for n in names:
            if n.endswith(".py"):
                files.append(os.path.relpath(os.path.join(root, n), repo).replace(os.sep, "/"))
    return sorted(files)


def read_source(path):
    """Text with the file's declared encoding and its original line endings."""
    with open(path, "rb") as f:
        enc, _ = tokenize.detect_encoding(f.readline)
    with open(path, encoding=enc, errors="replace", newline="") as f:
        return f.read()


def start_line(node):
    """First line of a def/class, counting its decorators (1-based)."""
    return min([node.lineno] + [d.lineno for d in getattr(node, "decorator_list", [])])


def is_block(node):
    return isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef))


def spans(body, lo, hi):
    """Cut lines [lo, hi) (0-based) at each def/class in body: (start, end, node or None)."""
    out, pos = [], lo
    for node in body:
        if not is_block(node):
            continue
        s, e = start_line(node) - 1, node.end_lineno
        if s > pos:
            out.append((pos, s, None))
        out.append((s, e, node))
        pos = e
    if pos < hi:
        out.append((pos, hi, None))
    return out


def split_lines(lines, lo, hi, budget):
    """Greedy line-based cut of [lo, hi) into ranges of at most budget tokens."""
    out, start, size = [], lo, 0
    for i in range(lo, hi):
        t = count_tokens(lines[i])
        if size and size + t > budget:
            out.append((start, i))
            start, size = i, 0
        size += t
    if start < hi:
        out.append((start, hi))
    return out


def segment(lines, body, lo, hi, budget):
    """Ranges covering [lo, hi), each within budget where boundaries allow."""
    out = []
    for s, e, node in spans(body, lo, hi):
        if count_tokens("".join(lines[s:e])) <= budget:
            out.append((s, e))
        elif isinstance(node, ast.ClassDef) and any(is_block(n) for n in node.body):
            out += segment(lines, node.body, s, e, budget)     # split on methods
        else:
            out += split_lines(lines, s, e, budget)
    return out


def merge(lines, ranges, budget):
    """Join neighbouring ranges while the joined text stays within budget."""
    out = []
    for s, e in ranges:
        if out and count_tokens("".join(lines[out[-1][0]:e])) <= budget:
            out[-1] = (out[-1][0], e)
        else:
            out.append((s, e))
    return out


def chunk_source(text, budget):
    lines = text.splitlines(keepends=True)
    if not lines:
        return []
    try:
        body = ast.parse(text).body
    except (SyntaxError, ValueError):
        body = []
    ranges = merge(lines, segment(lines, body, 0, len(lines), budget), budget)
    return [(s + 1, e, "".join(lines[s:e])) for s, e in ranges]     # 1-based, inclusive


def top_owner(ownership):
    named = [o for o in ownership or [] if o.get("author") and o["author"] != "Others"]
    return max(named, key=lambda o: o.get("percent", 0))["author"] if named else None


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("repo_path")
    ap.add_argument("scored_json")
    ap.add_argument("-o", "--out")
    ap.add_argument("--max-tokens", type=int, default=200)
    a = ap.parse_args()
    if a.max_tokens < 1:
        ap.error("--max-tokens must be at least 1")

    with open(a.scored_json, encoding="utf-8") as f:
        scored = json.load(f)
    meta = {f["path"]: f for f in scored.get("files", [])}
    repo_name = (scored.get("repo") or os.path.basename(os.path.abspath(a.repo_path)))
    out_path = a.out or f"{repo_name.rstrip('/').split('/')[-1]}_chunks.json"

    chunks, n_files, n_scored = [], 0, 0
    listed = list_py_files(a.repo_path)
    for rel in listed:
        texts = chunk_source(read_source(os.path.join(a.repo_path, rel)), a.max_tokens)
        if not texts:
            continue
        m = meta.get(rel)
        n_files += 1
        n_scored += m is not None
        for i, (first, last, t) in enumerate(texts):
            chunks.append({
                "file": rel, "chunk_id": i, "startLine": first, "endLine": last, "text": t,
                "riskScore": m.get("riskScore") if m else None,
                "riskLevel": m["riskLevel"].upper() if m and m.get("riskLevel") else None,
                "topOwner": top_owner(m.get("ownership")) if m else None,
                "coChanged": list(m.get("coChanged", [])) if m else [],
            })

    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(chunks, f, ensure_ascii=False, indent=1)
    missing = sorted(set(meta) - set(listed))       # empty files are listed but give no chunks
    print(f"{len(chunks)} chunks from {n_files} files ({n_scored} with risk metadata) -> {out_path}")
    if missing:
        print(f"scored files not found in the repo: {', '.join(missing)}", file=sys.stderr)


if __name__ == "__main__":
    main()
