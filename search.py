"""
RepoInsight - Week 4 semantic search
Embeds a query with the same model as embed.py and prints the top chunks by cosine
similarity: file, line range, risk level and a snippet.

Usage:
    python search.py "how are fixtures resolved" [--index pytest_embeddings.json] [-k 5]
"""
import argparse
import json
import sys

import numpy as np

from embed import MODEL

SNIPPET_LINES = 6
SNIPPET_WIDTH = 100


def load_index(path):
    with open(path, encoding="utf-8") as f:
        chunks = json.load(f)
    if not chunks or "embedding" not in chunks[0]:
        sys.exit(f"{path} has no embeddings; run embed.py first")
    mat = np.asarray([c.pop("embedding") for c in chunks], dtype=np.float32)
    mat /= np.maximum(np.linalg.norm(mat, axis=1, keepdims=True), 1e-12)   # rounding drift
    return chunks, mat


def snippet(text):
    lines = [l.rstrip() for l in text.strip("\n").splitlines() if l.strip()][:SNIPPET_LINES]
    return "\n".join("      " + (l if len(l) <= SNIPPET_WIDTH else l[:SNIPPET_WIDTH - 3] + "...")
                     for l in lines)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("query")
    ap.add_argument("--index", default="pytest_embeddings.json")
    ap.add_argument("-k", type=int, default=5)
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")     # source text may hold non-ASCII

    from sentence_transformers import SentenceTransformer
    chunks, mat = load_index(a.index)
    q = SentenceTransformer(MODEL).encode([a.query], normalize_embeddings=True)[0]
    scores = mat @ q.astype(np.float32)
    top = np.argsort(-scores, kind="stable")[:a.k]

    print(f'Top {len(top)} for "{a.query}" ({len(chunks)} chunks)\n')
    for rank, i in enumerate(top, 1):
        c = chunks[i]
        print(f"{rank}. {c['file']}:{c['startLine']}-{c['endLine']}  "
              f"risk {c.get('riskLevel') or 'n/a'}  (similarity {scores[i]:.3f})")
        print(snippet(c["text"]) + "\n")


if __name__ == "__main__":
    main()
