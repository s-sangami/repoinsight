"""
RepoInsight - retrieval evaluation
Runs every question in a question set through search.py's retrieval and checks whether any
of its expected files appears among the files of the top-k chunks ("match": "all" on a
question needs every expected file there). Reports the hit rate at k overall and per "set"
and "category" of the question file, and lists the questions that miss, with the files that
were retrieved instead. A question whose expected files are all test code cannot hit while
tests are excluded; it is reported as a miss marked "(expected files are excluded test code)".

The embedding model is loaded once and all questions are embedded in one batch; the ranking
(cosine similarity, optional BM25 mix, per-file cap, stable sort) and the test-code filter are
the same as search.retrieve(): test code is left out unless --include-tests is given.

--max-per-file and --bm25-weight take one value or a comma-separated list. With several
values every combination is run and one summary table is printed (no per-question detail).

Question file shape (eval/pytest_questions.json):
  {"index": "pytest_embeddings.json",
   "questions": [{"id": "q01", "question": "...", "expected": ["src/_pytest/fixtures.py"],
                  "set": "original", "category": "direct", "match": "any"}]}
"set", "category" and "match" ("any" or "all", default "any") are optional.

Usage:
    python eval_retrieval.py [--questions eval/pytest_questions.json] [--index PATH] [-k 5]
                             [--include-tests] [--max-per-file 2] [--bm25-weight 0.0]
"""
import argparse
import itertools
import json
import sys

import numpy as np

from embed import MODEL
from search import (BM25, DEFAULT_BM25_WEIGHT, DEFAULT_MAX_PER_FILE, combine, drop_tests,
                    load_index, select_top)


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


def group_rates(rows):
    """{'all': (hits, n), 'set:<x>': ..., '<category>': ...} for a list of result rows."""
    out = {"all": (sum(r["hit"] for r in rows), len(rows))}
    for key in ("set", "category"):
        for r in rows:
            name = r["q"].get(key)
            if name:
                label = f"set:{name}" if key == "set" else name
                hits, n = out.get(label, (0, 0))
                out[label] = (hits + r["hit"], n + 1)
    return out


def pct(hits, n):
    return f"{hits}/{n} ({hits / n:.0%})"


def number_list(text, cast, ap, name):
    try:
        return [cast(x) for x in text.split(",") if x.strip()]
    except ValueError:
        ap.error(f"{name} must be numbers separated by commas")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--questions", default="eval/pytest_questions.json")
    ap.add_argument("--index", help="embeddings file (default: the question file's 'index')")
    ap.add_argument("-k", type=int, default=5)
    ap.add_argument("--include-tests", action="store_true",
                    help="also search test code (see is_test_path in search.py); off by default")
    ap.add_argument("--max-per-file", default=str(DEFAULT_MAX_PER_FILE),
                    help="most chunks of one file in the top k, 0 = no cap; one value or a "
                         f"comma-separated list (default {DEFAULT_MAX_PER_FILE})")
    ap.add_argument("--bm25-weight", default=str(DEFAULT_BM25_WEIGHT),
                    help="weight 0..1 of BM25 against the embedding similarity; one value or a "
                         f"comma-separated list (default {DEFAULT_BM25_WEIGHT})")
    a = ap.parse_args()
    if a.k < 1:
        ap.error("-k must be at least 1")
    caps = number_list(a.max_per_file, int, ap, "--max-per-file")
    weights = number_list(a.bm25_weight, float, ap, "--bm25-weight")
    if not caps or not weights or min(caps) < 0 or min(weights) < 0 or max(weights) > 1:
        ap.error("--max-per-file needs values >= 0 and --bm25-weight values between 0 and 1")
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
    cosine = mat @ np.asarray(vecs, dtype=np.float32).T          # chunks x questions
    bm25 = None
    if any(w > 0 for w in weights):
        bm = BM25(chunks)
        bm25 = np.stack([bm.scores(q["question"]) for q in qs], axis=1)

    def run(cap, weight):
        rows = []
        for j, q in enumerate(qs):
            s = combine(cosine[:, j], bm25[:, j], weight) if weight > 0 else cosine[:, j]
            top = select_top(s, chunks, a.k, cap)
            files = [chunks[i]["file"] for i in top]
            hit = is_hit(q, files)
            ranks = [next(r for r, f in enumerate(files, 1) if f == e) for e in q["expected"]
                     if e in files]
            # best rank for "any", the last needed file's rank for "all"
            rank = (max(ranks) if q.get("match") == "all" else min(ranks)) if hit else None
            reachable = (all(e in searched for e in q["expected"]) if q.get("match") == "all"
                         else any(e in searched for e in q["expected"]))
            rows.append({"q": q, "hit": hit, "rank": rank, "files": files,
                         "reachable": reachable, "sims": [float(s[i]) for i in top]})
        return rows

    mode = f"{len(chunks)} chunks, tests {'included' if a.include_tests else 'excluded'}"
    configs = list(itertools.product(caps, weights))

    if len(configs) > 1:                                         # sweep: one summary table
        results = [(c, group_rates(run(*c))) for c in configs]
        labels = [l for l in results[0][1] if l != "all"]
        print(f"Hit rate @{a.k} ({mode}, {index}, {MODEL})\n")
        print(f"{'max/file':>8} {'bm25':>5}  {'all':>11}  " + "  ".join(f"{l:>11}" for l in labels))
        for (cap, w), rates in results:
            cells = "  ".join(f"{pct(*rates[l]):>11}" for l in labels)
            print(f"{cap:>8} {w:>5}  {pct(*rates['all']):>11}  {cells}")
        return

    cap, weight = configs[0]
    rows = run(cap, weight)
    for r in rows:
        mark = f"hit @{r['rank']}" if r["hit"] else "MISS"
        print(f"{r['q']['id']}  {mark:<7} {r['q']['question']}")

    rates = group_rates(rows)
    hits, n = rates["all"]
    print(f"\nHit rate @{a.k}: {hits}/{n} = {hits / n:.0%}  "
          f"({mode}, max {cap or 'no'} per file, bm25 weight {weight}, {index}, {MODEL})")
    for key in ("set", "category"):
        groups = [(l, v) for l, v in rates.items()
                  if l != "all" and (l.startswith("set:") == (key == "set"))]
        if groups:
            print(f"\nBy {key}:")
            for label, (h, m) in groups:
                print(f"  {label.removeprefix('set:'):<18} {h:>2}/{m:<2} = {h / m:.0%}")

    misses = [r for r in rows if not r["hit"]]
    if misses:
        print(f"\nMisses ({len(misses)}):")
        for r in misses:
            q = r["q"]
            note = "" if r["reachable"] else "  (expected files are excluded test code)"
            print(f"\n{q['id']}: {q['question']}{note}")
            print(f"  expected:  {', '.join(q['expected'])}"
                  + (" (all needed)" if q.get("match") == "all" else ""))
            for n_, (f, sim) in enumerate(zip(r["files"], r["sims"]), 1):
                print(f"  got [{n_}]   {f}  (score {sim:.3f})")


if __name__ == "__main__":
    main()
