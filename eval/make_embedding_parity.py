"""
Writes backend/src/test/resources/embedding-parity.json — the golden file for the Java
EmbeddingParityTest.

Picks ~20 chunks from pytest_chunks.json across three word-piece length buckets (under 128,
128–256, over 256) and embeds them with sentence-transformers all-MiniLM-L6-v2 at
max_seq_length 256. The Java test embeds the same texts and asserts cosine >= 0.999.

Usage:
    C:\\Users\\VAISHU\\venv-st\\Scripts\\python eval/make_embedding_parity.py
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
os.chdir(ROOT)

from sentence_transformers import SentenceTransformer  # noqa: E402

MODEL = "sentence-transformers/all-MiniLM-L6-v2"
OUT = os.path.join(ROOT, "backend", "src", "test", "resources", "embedding-parity.json")


def main():
    model = SentenceTransformer(MODEL)
    tokenizer = model.tokenizer
    assert model.max_seq_length == 256, f"expected max_seq_length 256, got {model.max_seq_length}"

    with open("pytest_chunks.json", encoding="utf-8") as f:
        chunks = json.load(f)

    # Bucket by word-piece count (excluding [CLS] and [SEP])
    buckets = {"under_128": [], "128_256": [], "over_256": []}
    for i, c in enumerate(chunks):
        tokens = tokenizer.encode(c["text"], add_special_tokens=False)
        n = len(tokens)
        if n < 128:
            buckets["under_128"].append((i, n))
        elif n <= 256:
            buckets["128_256"].append((i, n))
        else:
            buckets["over_256"].append((i, n))

    # Pick ~7 from each bucket, spread evenly
    selected = []
    for name, items in buckets.items():
        if not items:
            continue
        step = max(1, len(items) // 7)
        picks = items[::step][:7]
        for idx, wp in picks:
            selected.append({"index": idx, "word_pieces": wp, "bucket": name})

    texts = [chunks[s["index"]]["text"] for s in selected]
    vecs = model.encode(texts, normalize_embeddings=True, convert_to_numpy=True, show_progress_bar=False)

    cases = []
    for s, text, vec in zip(selected, texts, vecs):
        cases.append({
            "file": chunks[s["index"]]["file"],
            "chunk_id": chunks[s["index"]]["chunk_id"],
            "word_pieces": s["word_pieces"],
            "bucket": s["bucket"],
            "text": text,
            "embedding": [round(float(x), 7) for x in vec],
        })

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump({"model": MODEL, "max_seq_length": 256, "cases": cases},
                  f, ensure_ascii=False, indent=2)
    print(f"wrote {OUT}: {len(cases)} cases")
    for b in ("under_128", "128_256", "over_256"):
        n = sum(1 for c in cases if c["bucket"] == b)
        print(f"  {b}: {n} cases")


if __name__ == "__main__":
    main()
