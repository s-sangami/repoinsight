"""
RepoInsight - retrieval evaluation (baseline)
Runs every question in a question set through search.py's retrieval and checks whether any
of its expected files appears among the files of the top-k chunks ("match": "all" on a
question needs every expected file there). Reports the hit rate at k overall and per "set"
and "category" of the question file, and lists the questions that miss, with the files that
were retrieved instead. A question whose expected files are all test code cannot hit while
tests are excluded; it is reported as a miss marked "(expected files are excluded test code)".

The embedding model is loaded once and all questions are embedded in one batch; the ranking
(cosine similarity, stable sort) and the test-code filter are the same as search.retrieve():
test code is left out unless --include-tests is given.

Question file shape (eval/pytest_questions.json):
  {"index": "pytest_embeddings.json",
   "questions": [{"id": "q01", "question": "...", "expected": ["src/_pytest/fixtures.py"],
                  "set": "original", "category": "direct", "match": "any"}]}
"set", "category" and "match" ("any" or "all", default "any") are optional.

Usage:
    python eval_retrieval.py [--questions eval/pytest_questions.json] [--index PATH] [-k 5]
                             [--include-tests]
"""
import argparse
import json
import sys

import numpy as np

from embed import MODEL
from search import drop_tests, load_index


def load_questions(path):
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    qs = data.get("questions") or []
    if not qs:
        sys.exit(f"{path} has no questions")
    for q in qs:
        if not q.get("question") or not q.get("expected"):
            sys.exit(f"{path}: question {q.get('id')} needs 'question' and 'expected'")
    return data, qs


def is_hit(q, files):
    found = [f for f in q["expected"] if f in files]
    return len(found) == len(q["expected"]) if q.get("match") == "all" else bool(found)


def print_rate(label, rows, k):
    hits = sum(r["hit"] for r in rows)
    print(f"  {label:<18} {hits:>2}/{len(rows):<2} = {hits / len(rows):.0%}")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--questions", default="eval/pytest_questions.json")
    ap.add_argument("--index", help="embeddings file (default: the question file's 'index')")
    ap.add_argument("-k", type=int, default=5)
    ap.add_argument("--include-tests", action="store_true",
                    help="also search test code (testing/, tests/, test_*.py); off by default")
    a = ap.parse_args()
    if a.k < 1:
        ap.error("-k must be at least 1")
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    data, qs = load_questions(a.questions)
    index = a.index or data.get("index") or "pytest_embeddings.json"
    chunks, mat = load_index(index)
    indexed = {c["file"] for c in chunks}
    for q in qs:
        missing = [f for f in q["expected"] if f not in indexed]
        if missing:
            sys.exit(f"{q['id']}: expected file(s) not in {index}: {', '.join(missing)}")
    if not a.include_tests:
        chunks, mat = drop_tests(chunks, mat)
    searched = {c["file"] for c in chunks}

    from sentence_transformers import SentenceTransformer
    vecs = SentenceTransformer(MODEL).encode([q["question"] for q in qs],
                                             normalize_embeddings=True)
    scores = mat @ np.asarray(vecs, dtype=np.float32).T          # chunks x questions

    rows = []
    for j, q in enumerate(qs):
        top = np.argsort(-scores[:, j], kind="stable")[:a.k]
        files = [chunks[i]["file"] for i in top]
        hit = is_hit(q, files)
        ranks = [next(r for r, f in enumerate(files, 1) if f == e) for e in q["expected"]
                 if e in files]
        # best rank for "any", the last needed file's rank for "all"
        rank = (max(ranks) if q.get("match") == "all" else min(ranks)) if hit else None
        reachable = (all(e in searched for e in q["expected"]) if q.get("match") == "all"
                     else any(e in searched for e in q["expected"]))
        rows.append({"q": q, "hit": hit, "rank": rank, "files": files, "reachable": reachable,
                     "sims": [float(scores[i, j]) for i in top]})
        mark = f"hit @{rank}" if hit else "MISS"
        print(f"{q['id']}  {mark:<7} {q['question']}")

    total = sum(r["hit"] for r in rows)
    print(f"\nHit rate @{a.k}: {total}/{len(qs)} = {total / len(qs):.0%}  "
          f"({len(chunks)} chunks, tests {'included' if a.include_tests else 'excluded'}, "
          f"{index}, {MODEL})")
    for key in ("set", "category"):
        groups = {}
        for r in rows:
            if r["q"].get(key):
                groups.setdefault(r["q"][key], []).append(r)
        if groups:
            print(f"\nBy {key}:")
            for name, g in groups.items():
                print_rate(name, g, a.k)

    misses = [r for r in rows if not r["hit"]]
    if misses:
        print(f"\nMisses ({len(misses)}):")
        for r in misses:
            q = r["q"]
            note = "" if r["reachable"] else "  (expected files are excluded test code)"
            print(f"\n{q['id']}: {q['question']}{note}")
            print(f"  expected:  {', '.join(q['expected'])}"
                  + (" (all needed)" if q.get("match") == "all" else ""))
            for n, (f, sim) in enumerate(zip(r["files"], r["sims"]), 1):
                print(f"  got [{n}]   {f}  (similarity {sim:.3f})")


if __name__ == "__main__":
    main()
