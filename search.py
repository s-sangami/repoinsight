"""
RepoInsight - Week 4 semantic search
Embeds a query with the same model as embed.py and prints the top chunks by cosine
similarity: file, line range, risk level and a snippet.

Usage:
    python search.py "how are fixtures resolved" [--index pytest_embeddings.json] [-k 5]
                     [--include-tests]
Test code (paths under testing/ or tests/, or a file name containing test_) is left out of
the search unless --include-tests is given.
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


def is_test_path(path):
    """Test code: under testing/ or tests/ at the repo root, or a file name containing test_."""
    return path.startswith(("testing/", "tests/")) or "test_" in path.rsplit("/", 1)[-1]


def drop_tests(chunks, mat):
    """The chunks (and their embedding rows) that are not test code."""
    keep = [i for i, c in enumerate(chunks) if not is_test_path(c["file"])]
    return [chunks[i] for i in keep], mat[keep]


def retrieve(query, index="pytest_embeddings.json", k=5, include_tests=False):
    """Top-k chunks for query as (chunk, similarity) pairs, best first, plus the number of
    chunks searched. Test code (is_test_path) is left out unless include_tests is set."""
    from sentence_transformers import SentenceTransformer
    chunks, mat = load_index(index)
    if not include_tests:
        chunks, mat = drop_tests(chunks, mat)
    q = SentenceTransformer(MODEL).encode([query], normalize_embeddings=True)[0]
    scores = mat @ q.astype(np.float32)
    top = np.argsort(-scores, kind="stable")[:k]
    return [(chunks[i], float(scores[i])) for i in top], len(chunks)


def snippet(text):
    lines = [l.rstrip() for l in text.strip("\n").splitlines() if l.strip()][:SNIPPET_LINES]
    return "\n".join("      " + (l if len(l) <= SNIPPET_WIDTH else l[:SNIPPET_WIDTH - 3] + "...")
                     for l in lines)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("query")
    ap.add_argument("--index", default="pytest_embeddings.json")
    ap.add_argument("-k", type=int, default=5)
    ap.add_argument("--include-tests", action="store_true",
                    help="also search test code (testing/, tests/, test_*.py); off by default")
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")     # source text may hold non-ASCII

    hits, total = retrieve(a.query, a.index, a.k, a.include_tests)

    print(f'Top {len(hits)} for "{a.query}" ({total} chunks)\n')
    for rank, (c, score) in enumerate(hits, 1):
        print(f"{rank}. {c['file']}:{c['startLine']}-{c['endLine']}  "
              f"risk {c.get('riskLevel') or 'n/a'}  (similarity {score:.3f})")
        print(snippet(c["text"]) + "\n")


if __name__ == "__main__":
    main()
