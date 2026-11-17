"""
RepoInsight - answer-quality eval for ask.py.
Runs every question in eval/answer_questions.json through the same pipeline as ask.py
(default retrieval settings, default OmniRoute model list) and checks each answer:
  (a) every [n] citation is between 1 and the number of retrieved chunks
  (b) answerable questions cite at least one chunk
  (c) unanswerable questions say "not in the retrieved context"
  (d) every file path in the answer is one of the retrieved chunks' files (a bare file name
      or a trailing part of a path counts if it matches the end of a retrieved path)
Writes every question, answer and check result to eval/answer_results.json, prints the pass
rate per check and the full text of every answer that fails a check. Waits 3 seconds between
calls. If the model server cannot be reached, stops and says so.

Usage: python eval_answers.py [--questions eval/answer_questions.json] [--out eval/answer_results.json]
"""
import argparse
import json
import re
import sys
import time

from ask import (DEFAULT_OPENAI_MODELS, NOT_FOUND, SYSTEM, build_user_message, call_with_fallback,
                 normalize_citations)
from search import retrieve

DELAY = 3
CITE_RE = re.compile(r"\[(\d+)\]")
PATH_RE = re.compile(r"(?<![\w.])[\w./\-]+\.(?:py|pyi|md|rst|txt|toml|ini|cfg|json|ya?ml|c|h|js|ts)\b")
SERVED_RE = re.compile(r"\n*\[served by [^\]]*\]\s*$")


def check_answer(answer, n_chunks, chunk_files, answerable):
    body = SERVED_RE.sub("", answer)
    cites = [int(m) for m in CITE_RE.findall(body)]
    out_of_range = sorted({n for n in cites if not 1 <= n <= n_chunks})
    paths = sorted({p.strip("./").replace("\\", "/") for p in PATH_RE.findall(body)})
    known = {f.replace("\\", "/") for f in chunk_files}
    bad_paths = [p for p in paths if not any(f == p or f.endswith("/" + p) for f in known)]
    checks = {"a_citations_in_range": not out_of_range, "d_paths_retrieved": not bad_paths}
    if answerable:
        checks["b_has_citation"] = bool(cites)
    else:
        checks["c_says_not_found"] = NOT_FOUND in body.lower()
    return checks, {"citations": cites, "out_of_range": out_of_range,
                    "paths_in_answer": paths, "unretrieved_paths": bad_paths}


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--questions", default="eval/answer_questions.json")
    ap.add_argument("--out", default="eval/answer_results.json")
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    spec = json.load(open(a.questions, encoding="utf-8"))
    models = DEFAULT_OPENAI_MODELS.split(",")
    results, stopped = [], None
    for i, q in enumerate(spec["questions"]):
        if i:
            time.sleep(DELAY)
        hits, _ = retrieve(q["question"], spec["index"])
        chunks = [c for c, _ in hits]
        user = build_user_message(q["question"], chunks)
        try:
            text, (tin, tout), model = call_with_fallback(SYSTEM, user, models)
        except SystemExit as e:
            stopped = f"{q['id']}: {e}"
            break
        answer = normalize_citations(text)
        checks, detail = check_answer(answer, len(chunks), [c["file"] for c in chunks],
                                      q["answerable"])
        results.append({**q, "model": model,
                        "chunks": [f"{c['file']}:{c['startLine']}-{c['endLine']}" for c in chunks],
                        "answer": answer, "checks": checks, "detail": detail,
                        "passed": all(checks.values())})
        print(f"{q['id']} {'ok  ' if results[-1]['passed'] else 'FAIL'} {q['question']}", flush=True)
    json.dump({"questions_file": a.questions, "models": models, "stopped": stopped,
               "results": results}, open(a.out, "w", encoding="utf-8"), indent=2, ensure_ascii=False)
    if stopped:
        sys.exit(f"\nStopped early ({len(results)} of {len(spec['questions'])} done, partial "
                 f"results in {a.out}): {stopped}")

    print("\nPass rate per check:")
    for name in sorted({k for r in results for k in r["checks"]}):
        rel = [r for r in results if name in r["checks"]]
        ok = sum(r["checks"][name] for r in rel)
        print(f"  {name:22s} {ok}/{len(rel)} ({100 * ok // len(rel)}%)")
    print(f"  all checks passed      {sum(r['passed'] for r in results)}/{len(results)}")
    for r in results:
        if not r["passed"]:
            bad = [k for k, v in r["checks"].items() if not v]
            print(f"\n{'=' * 70}\n{r['id']} FAILED {bad}: {r['question']}\n"
                  f"retrieved: {', '.join(r['chunks'])}\ndetail: {json.dumps(r['detail'])}\n"
                  f"{'-' * 70}\n{r['answer']}")


if __name__ == "__main__":
    main()
