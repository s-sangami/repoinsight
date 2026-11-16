"""
RepoInsight - Week 4 semantic search
Embeds a query with the same model as embed.py and prints the top chunks: file, line range,
risk level and a snippet.

Ranking:
  score = (1 - w) * cosine + w * bm25 / max(bm25)
where cosine is the embedding similarity and bm25 is a keyword score over the chunk text and
its file path (identifiers are split on snake_case and camelCase). w is --bm25-weight; 0 is
pure embedding search. At most --max-per-file chunks of one file are kept in the top k (0 =
no cap), so one big file cannot fill all the slots.

Usage:
    python search.py "how are fixtures resolved" [--index pytest_embeddings.json] [-k 5]
                     [--include-tests] [--max-per-file 2] [--bm25-weight 0.0]
Test code (is_test_path: a folder named test, tests, testing or __tests__, a file name that
starts with test_ or ends in _test.py, .test.ts and similar, or conftest.py; the same rule as
risk.in_scope) is left out of the search unless --include-tests is given.
"""
import argparse
import json
import math
import os
import re
import sys
from collections import Counter

import numpy as np

from embed import MODEL

CONFIG_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "config", "weights.json")
SNIPPET_LINES = 6
SNIPPET_WIDTH = 100
DEFAULT_MAX_PER_FILE = 2          # chunks of one file kept in the top k; 0 = no cap
DEFAULT_BM25_WEIGHT = 0.5         # BM25 share of the score; 0 = embeddings only
BM25_K1, BM25_B = 1.5, 0.75
WORD_RE = re.compile(r"\w+")
CAMEL_RE = re.compile(r"[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+")
QUERY_STOPWORDS = frozenset(
    "a an and are as at be by can do does for from how i in is it its of on or so that the "
    "their then there these this to was what when where which who why will with without "
    "get gets got use used uses using".split())


def load_index(path):
    with open(path, encoding="utf-8") as f:
        chunks = json.load(f)
    if not chunks or "embedding" not in chunks[0]:
        sys.exit(f"{path} has no embeddings; run embed.py first")
    mat = np.asarray([c.pop("embedding") for c in chunks], dtype=np.float32)
    mat /= np.maximum(np.linalg.norm(mat, axis=1, keepdims=True), 1e-12)   # rounding drift
    return chunks, mat


def _load_test_rules():
    """The test-code part of the scope rules in config/weights.json, the same lists that
    risk.in_scope() and the Java FileScorer.inScope() read: folder names (the test-like ones:
    test, tests, testing, __tests__, testsuite, testing_utils), file-name prefixes and
    suffixes, and exact file names (conftest.py). docs, vendor, build and similar folders
    are scoring exclusions, not test code, so they are not part of this rule."""
    with open(CONFIG_PATH, encoding="utf-8") as f:
        excl = json.load(f)["excluded"]
    dirs = frozenset(d for d in excl["dirs"] if d.startswith("test") or d == "__tests__")
    return (dirs, tuple(excl["filePrefixes"]), tuple(excl["fileSuffixes"]),
            frozenset(excl["fileNames"]))


TEST_DIRS, TEST_PREFIXES, TEST_SUFFIXES, TEST_NAMES = _load_test_rules()


def is_test_path(path):
    """Test code, by the same rule as risk.in_scope(): any folder in the path is named like
    TEST_DIRS (any depth, any case), or the lower-cased file name starts with a TEST_PREFIXES
    entry, ends with a TEST_SUFFIXES entry, or is one of TEST_NAMES. Whole names only:
    latest_util.py and a folder called tests_helpers are not test code."""
    parts = path.lower().split("/")
    base = parts[-1]
    return (any(p in TEST_DIRS for p in parts[:-1]) or base.startswith(TEST_PREFIXES)
            or base.endswith(TEST_SUFFIXES) or base in TEST_NAMES)


def drop_tests(chunks, mat):
    """The chunks (and their embedding rows) that are not test code."""
    keep = [i for i, c in enumerate(chunks) if not is_test_path(c["file"])]
    return [chunks[i] for i in keep], mat[keep]


def tokenize(text):
    """Lower-case terms: each identifier whole, plus its snake_case / camelCase parts."""
    terms = []
    for word in WORD_RE.findall(text):
        whole = word.lower()
        parts = [p.lower() for p in CAMEL_RE.findall(word.replace("_", " "))]
        terms.append(whole)
        if parts != [whole]:
            terms.extend(parts)
    return terms


def query_terms(query):
    return [t for t in tokenize(query) if t not in QUERY_STOPWORDS and len(t) > 1]


class BM25:
    """Okapi BM25 over a list of chunks; each document is the chunk text plus its file path."""

    def __init__(self, chunks, k1=BM25_K1, b=BM25_B):
        docs = [tokenize(c["file"].replace("/", " ").replace(".", " ") + " " + c["text"])
                for c in chunks]
        self.n = len(docs)
        self.k1 = k1
        lengths = np.asarray([len(d) for d in docs], dtype=np.float64)
        self.norm = k1 * (1 - b + b * lengths / max(lengths.mean(), 1e-9))
        post = {}
        for i, d in enumerate(docs):
            for term, tf in Counter(d).items():
                ix, tfs = post.setdefault(term, ([], []))
                ix.append(i)
                tfs.append(tf)
        self.post = {t: (np.asarray(ix), np.asarray(tfs, dtype=np.float64))
                     for t, (ix, tfs) in post.items()}

    def scores(self, query):
        out = np.zeros(self.n)
        for term in set(query_terms(query)):
            if term not in self.post:
                continue
            ix, tf = self.post[term]
            idf = math.log(1 + (self.n - len(ix) + 0.5) / (len(ix) + 0.5))
            out[ix] += idf * tf * (self.k1 + 1) / (tf + self.norm[ix])
        return out


def combine(cosine, bm25, weight):
    """(1 - w) * cosine + w * bm25 scaled to 0..1 by its best score for this query."""
    if weight <= 0:
        return cosine
    top = bm25.max()
    return (1 - weight) * cosine + (weight * bm25 / top if top > 0 else 0.0)


def select_top(scores, chunks, k, max_per_file=0):
    """Indices of the k best-scoring chunks, best first, at most max_per_file per file
    (0 = no cap). Ties keep index order."""
    picked, per_file = [], Counter()
    for i in np.argsort(-scores, kind="stable"):
        f = chunks[i]["file"]
        if max_per_file and per_file[f] >= max_per_file:
            continue
        per_file[f] += 1
        picked.append(int(i))
        if len(picked) == k:
            break
    return picked


def retrieve(query, index="pytest_embeddings.json", k=5, include_tests=False,
             max_per_file=DEFAULT_MAX_PER_FILE, bm25_weight=DEFAULT_BM25_WEIGHT):
    """Top-k chunks for query as (chunk, score) pairs, best first, plus the number of chunks
    searched. The score is the cosine similarity, or the hybrid score when bm25_weight > 0.
    Test code (is_test_path) is left out unless include_tests is set."""
    from sentence_transformers import SentenceTransformer
    chunks, mat = load_index(index)
    if not include_tests:
        chunks, mat = drop_tests(chunks, mat)
    q = SentenceTransformer(MODEL).encode([query], normalize_embeddings=True)[0]
    scores = mat @ q.astype(np.float32)
    if bm25_weight > 0:
        scores = combine(scores, BM25(chunks).scores(query), bm25_weight)
    top = select_top(scores, chunks, k, max_per_file)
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
                    help="also search test code (see is_test_path in search.py); off by default")
    ap.add_argument("--max-per-file", type=int, default=DEFAULT_MAX_PER_FILE,
                    help="most chunks of one file in the top k; 0 = no cap "
                         f"(default {DEFAULT_MAX_PER_FILE})")
    ap.add_argument("--bm25-weight", type=float, default=DEFAULT_BM25_WEIGHT,
                    help="weight 0..1 of the BM25 keyword score against the embedding "
                         f"similarity; 0 = embeddings only (default {DEFAULT_BM25_WEIGHT})")
    a = ap.parse_args()
    if a.max_per_file < 0:
        ap.error("--max-per-file must be 0 or more")
    if not 0 <= a.bm25_weight <= 1:
        ap.error("--bm25-weight must be between 0 and 1")
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")     # source text may hold non-ASCII

    hits, total = retrieve(a.query, a.index, a.k, a.include_tests, a.max_per_file, a.bm25_weight)

    print(f'Top {len(hits)} for "{a.query}" ({total} chunks)\n')
    for rank, (c, score) in enumerate(hits, 1):
        print(f"{rank}. {c['file']}:{c['startLine']}-{c['endLine']}  "
              f"risk {c.get('riskLevel') or 'n/a'}  (score {score:.3f})")
        print(snippet(c["text"]) + "\n")


if __name__ == "__main__":
    main()
