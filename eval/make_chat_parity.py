"""
Writes backend/src/test/resources/chat-parity-pytest.json, the golden file for the Java
ChatParityTest (docs/chat-api.md section 7).

For each question in eval/pytest_holdout.json it records the cosine of the question with every
pytest chunk (rounded to 6 decimals, in pytest_chunks.json order) and the top-5 chunks that
search.py's own ranking (BM25 + hybrid score + per-file cap, tests excluded) picks from those
cosines. The Java test feeds the same cosines to its port and must get the same chunks. It also
records one full prompt (system + user message) built by ask.py, which the Java PromptBuilder
must reproduce character for character.

The embedding step is not part of the comparison: Java's ONNX MiniLM and sentence-transformers
give vectors that agree only to a few decimals, so the cosines are taken from Python.

Usage: python eval/make_chat_parity.py     (needs pytest_embeddings.json, which is git-ignored)
"""
import json
import os
import sys

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
os.chdir(ROOT)

from sentence_transformers import SentenceTransformer  # noqa: E402

import ask  # noqa: E402
import search  # noqa: E402
from embed import MODEL  # noqa: E402

OUT = os.path.join(ROOT, "backend", "src", "test", "resources", "chat-parity-pytest.json")
K, MAX_PER_FILE, BM25_WEIGHT = 5, search.DEFAULT_MAX_PER_FILE, search.DEFAULT_BM25_WEIGHT


def main():
    chunks, mat = search.load_index("pytest_embeddings.json")
    with open("pytest_chunks.json", encoding="utf-8") as f:
        plain = json.load(f)
    assert len(plain) == len(chunks) and all(
        a["file"] == b["file"] and a["chunk_id"] == b["chunk_id"] and a["text"] == b["text"]
        for a, b in zip(plain, chunks)), "pytest_chunks.json and pytest_embeddings.json differ"

    keep = [i for i, c in enumerate(chunks) if not search.is_test_path(c["file"])]
    kept = [chunks[i] for i in keep]
    bm25 = search.BM25(kept)
    model = SentenceTransformer(MODEL)

    questions = json.load(open("eval/pytest_holdout.json", encoding="utf-8"))["questions"]
    cases = []
    for q in questions:
        text = q["question"]
        vec = model.encode([text], normalize_embeddings=True)[0]
        cos_all = np.round(mat @ vec.astype(np.float32), 6)
        scores = search.combine(cos_all[keep].astype(np.float64), bm25.scores(text), BM25_WEIGHT)
        top = search.select_top(scores, kept, K, MAX_PER_FILE)
        cases.append({
            "id": q["id"], "question": text,
            "cosines": [float(x) for x in cos_all],
            "top": [{"file": kept[i]["file"], "startLine": kept[i]["startLine"],
                     "endLine": kept[i]["endLine"]} for i in top],
        })

    # one prompt, from the first case's chunks
    first = questions[0]["question"]
    first_chunks = []
    for t in cases[0]["top"]:
        for c in chunks:
            if (c["file"], c["startLine"], c["endLine"]) == (t["file"], t["startLine"], t["endLine"]):
                first_chunks.append(c)
                break
    prompt = {"question": first,
              "chunks": [{k: c.get(k) for k in ("file", "startLine", "endLine", "text", "riskLevel", "topOwner")}
                         for c in first_chunks],
              "system": ask.SYSTEM, "user": ask.build_user_message(first, first_chunks)}

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump({"k": K, "maxPerFile": MAX_PER_FILE, "bm25Weight": BM25_WEIGHT, "chunks": len(chunks),
                   "cases": cases, "prompt": prompt}, f, ensure_ascii=False, separators=(",", ":"))
    print(f"wrote {OUT}: {len(cases)} questions, {os.path.getsize(OUT) // 1024} KB")


if __name__ == "__main__":
    main()
