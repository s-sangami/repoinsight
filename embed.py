"""
RepoInsight - Week 4 embeddings
Embeds the "text" of every chunk from chunk.py with sentence-transformers all-MiniLM-L6-v2
(384 dimensions) and writes the chunks back out with an "embedding" array added.

Embeddings are L2-normalised, so cosine similarity is a plain dot product (search.py
relies on this), and rounded to 6 decimals to keep the JSON a manageable size.
The model reads at most 256 word pieces per chunk; longer chunks are truncated by it.

Needs: pip install sentence-transformers  (installs torch; the model downloads on first run)

Usage:
    python embed.py [pytest_chunks.json] [-o pytest_embeddings.json] [--batch-size 64]
Default output: <name>_embeddings.json next to <name>_chunks.json.
"""
import argparse
import json
import sys
import time

MODEL = "sentence-transformers/all-MiniLM-L6-v2"
DIMS = 384
PROGRESS_EVERY = 500


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("chunks_json", nargs="?", default="pytest_chunks.json")
    ap.add_argument("-o", "--out")
    ap.add_argument("--batch-size", type=int, default=64)
    a = ap.parse_args()
    out = a.out or (a.chunks_json.removesuffix("_chunks.json").removesuffix(".json")
                    + "_embeddings.json")
    if out == a.chunks_json:
        ap.error("output would overwrite the input; pass -o")

    try:
        from sentence_transformers import SentenceTransformer
    except ImportError:
        sys.exit("sentence-transformers is missing: pip install sentence-transformers")

    with open(a.chunks_json, encoding="utf-8") as f:
        chunks = json.load(f)
    if not chunks:
        sys.exit(f"no chunks in {a.chunks_json}")

    model = SentenceTransformer(MODEL)
    get_dims = (getattr(model, "get_embedding_dimension", None)       # sentence-transformers >= 6
                or model.get_sentence_embedding_dimension)
    dims = get_dims()
    if dims != DIMS:
        sys.exit(f"{MODEL} gave {dims} dimensions, expected {DIMS}")

    total, start = len(chunks), time.time()
    print(f"embedding {total} chunks with {MODEL}", flush=True)
    for lo in range(0, total, PROGRESS_EVERY):
        part = chunks[lo:lo + PROGRESS_EVERY]
        vecs = model.encode([c["text"] for c in part], batch_size=a.batch_size,
                            normalize_embeddings=True, convert_to_numpy=True,
                            show_progress_bar=False)
        for c, v in zip(part, vecs):
            c["embedding"] = [round(float(x), 6) for x in v]
        done = lo + len(part)
        print(f"  {done}/{total} ({time.time() - start:.0f}s)", flush=True)

    with open(out, "w", encoding="utf-8") as f:
        json.dump(chunks, f, ensure_ascii=False)
    print(f"{total} embeddings ({DIMS} dims) -> {out}")


if __name__ == "__main__":
    main()
