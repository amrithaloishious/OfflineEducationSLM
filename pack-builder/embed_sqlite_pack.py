"""Embeds all chunks in a C1 SQLite pack using Granite 97M-R2 ONNX + tokenizer.json.

Settings match `OnnxEmbedder.kt` on Android:
- No query/document prefix
- CLS pooling (first token embedding, 384 dims)
- L2 normalization
- Little-endian float32 BLOB (`<f4`) in `chunk_vec`
"""

import argparse
from pathlib import Path
import sqlite3

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


DEFAULT_EMBEDDER_ID = "granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)"


def embed_text(session: ort.InferenceSession, tokenizer: Tokenizer, text: str) -> np.ndarray:
    encoding = tokenizer.encode(text)
    input_ids = np.array([encoding.ids], dtype=np.int64)
    attention_mask = np.array([encoding.attention_mask], dtype=np.int64)

    outputs = session.run(
        None,
        {"input_ids": input_ids, "attention_mask": attention_mask},
    )
    # CLS pooling: [batch=0, token=0, dims]
    cls_vec = outputs[0][0][0].astype(np.float32)
    norm = np.linalg.norm(cls_vec)
    if norm > 0:
        cls_vec = cls_vec / norm
    return cls_vec.astype("<f4")


def check_phone_parity(
    session: ort.InferenceSession,
    tokenizer: Tokenizer,
    phone_csv: Path,
) -> None:
    if not phone_csv.exists():
        return
    phone_vec = np.array([float(x) for x in phone_csv.read_text(encoding="utf-8").strip().split(",")], dtype=np.float32)
    py_vec = embed_text(session, tokenizer, "What is photosynthesis?")
    cosine = float(np.dot(py_vec, phone_vec))
    print(f"Parity vs {phone_csv.name} ('What is photosynthesis?'): cosine={cosine:.6f}")


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description="Embed chunks in SQLite pack with Granite ONNX.")
    parser.add_argument("--pack", type=Path, default=repo_root / "pack-builder" / "packs" / "textbook_pack.sqlite")
    parser.add_argument("--model", type=Path, default=repo_root / "Inference" / "Granite" / "model.onnx")
    parser.add_argument("--tokenizer", type=Path, default=repo_root / "Inference" / "Granite" / "tokenizer.json")
    parser.add_argument("--embedder-id", default=DEFAULT_EMBEDDER_ID)
    args = parser.parse_args()

    tokenizer = Tokenizer.from_file(str(args.tokenizer))
    session = ort.InferenceSession(str(args.model), providers=["CPUExecutionProvider"])

    check_phone_parity(
        session,
        tokenizer,
        repo_root / "Inference" / "Granite" / "phone_embedding.csv",
    )

    conn = sqlite3.connect(args.pack)
    try:
        rows = conn.execute("SELECT chunk_id, heading_path, text FROM chunks ORDER BY rowid").fetchall()
        print(f"Embedding {len(rows)} chunks in {args.pack.name}...")

        for idx, (chunk_id, heading_path, text) in enumerate(rows, start=1):
            content = f"{heading_path}\n{text}" if heading_path else text
            vec = embed_text(session, tokenizer, content)
            conn.execute(
                "INSERT OR REPLACE INTO chunk_vec(chunk_id, embedding) VALUES (?, ?)",
                (chunk_id, vec.tobytes()),
            )
            if idx % 50 == 0 or idx == len(rows):
                print(f"  {idx}/{len(rows)} embedded")

        conn.execute(
            "INSERT OR REPLACE INTO meta(key, value) VALUES ('embedder_id', ?)",
            (args.embedder_id,),
        )
        conn.commit()
        print(f"Updated meta.embedder_id -> {args.embedder_id}")
    finally:
        conn.close()


if __name__ == "__main__":
    main()
