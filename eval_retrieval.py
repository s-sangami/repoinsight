"""
RepoInsight - retrieval evaluation (baseline)
Runs every question in a question set through search.py's retrieval and checks whether any
of its expected files appears among the files of the top-k chunks. Reports the hit rate at k
and lists the questions that miss, with the files that were retrieved instead.

The embedding model is loaded once and all questions are embedded in one batch; the ranking
(cosine similarity, stable sort) and the test-code filter are the same as search.retrieve():
test code is left out unless --include-tests is given.

Question file shape (eval/pytest_questions.json):
  {"index": "pytest_embeddings.json",
   "questions": [{"id": "q01", "question": "...", "expected": ["src/_pytest/fixtures.py"]}]}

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
    if not a.include_tests:
        chunks, mat = drop_tests(chunks, mat)
    indexed = {c["file"] for c in chunks}
    for q in qs:
        missing = [f for f in q["expected"] if f not in indexed]
        if missing:
            sys.exit(f"{q['id']}: expected file(s) not in {index}: {', '.join(missing)}")

    from sentence_transformers import SentenceTransformer
    vecs = SentenceTransformer(MODEL).encode([q["question"] for q in qs],
                                             normalize_embeddings=True)
    scores = mat @ np.asarray(vecs, dtype=np.float32).T          # chunks x questions

    misses = []
    for j, q in enumerate(qs):
        top = np.argsort(-scores[:, j], kind="stable")[:a.k]
        files = [chunks[i]["file"] for i in top]
        hit_ranks = [r for r, f in enumerate(files, 1) if f in q["expected"]]
        mark = f"hit @{hit_ranks[0]}" if hit_ranks else "MISS"
        print(f"{q['id']}  {mark:<7} {q['question']}")
        if not hit_ranks:
            misses.append((q, files, [float(scores[i, j]) for i in top]))

    hits = len(qs) - len(misses)
    print(f"\nHit rate @{a.k}: {hits}/{len(qs)} = {hits / len(qs):.0%}  "
          f"({len(chunks)} chunks, tests {'included' if a.include_tests else 'excluded'}, "
          f"{index}, {MODEL})")

    if misses:
        print(f"\nMisses ({len(misses)}):")
        for q, files, sims in misses:
            print(f"\n{q['id']}: {q['question']}")
            print(f"  expected:  {', '.join(q['expected'])}")
            for r, (f, s) in enumerate(zip(files, sims), 1):
                print(f"  got [{r}]   {f}  (similarity {s:.3f})")


if __name__ == "__main__":
    main()
