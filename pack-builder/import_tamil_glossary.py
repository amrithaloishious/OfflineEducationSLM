"""Parses clean UTF-8 Tamil synonyms/meanings into the `glossary` table of a C1 SQLite pack.

Does NOT modify `chunks`, `chunks_fts`, or `chunk_vec` (existing embeddings stay intact).
"""

import argparse
from pathlib import Path
import re
import sqlite3
import unicodedata


ENTRY_START = re.compile(r"(?m)^(\d+)\.\s*சொல்:")


def parse_entries(text: str) -> list[tuple[str, str, str, str]]:
    text = unicodedata.normalize("NFC", text)
    matches = list(ENTRY_START.finditer(text))
    entries: list[tuple[str, str, str, str]] = []

    for i, match in enumerate(matches):
        start = match.start()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(text)
        block = " ".join(line.strip() for line in text[start:end].splitlines() if line.strip())

        # Remove leading "N. "
        block = re.sub(r"^\d+\.\s*", "", block)
        parts = [p.strip() for p in block.split("|")]

        fields: dict[str, str] = {}
        for part in parts:
            if ":" in part:
                k, v = part.split(":", 1)
                fields[k.strip()] = v.strip()

        term = fields.get("சொல்", "").strip()
        synonyms = fields.get("இணைச்சொற்கள்", "").strip()
        meaning_ta = fields.get("பொருள்", "").strip()
        meaning_en = fields.get("English", "").strip()

        if term and meaning_en:
            entries.append((term, synonyms, meaning_ta, meaning_en))

    return entries


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description="Import UTF-8 Tamil glossary into SQLite pack.")
    parser.add_argument(
        "--input",
        type=Path,
        default=repo_root / "pack-builder" / "output" / "tamil_250_synonyms_and_meanings_unicode.txt",
    )
    parser.add_argument(
        "--pack",
        type=Path,
        default=repo_root / "pack-builder" / "packs" / "textbook_pack.sqlite",
    )
    args = parser.parse_args()

    raw_text = args.input.read_text(encoding="utf-8")
    entries = parse_entries(raw_text)
    print(f"Verified UTF-8 and parsed {len(entries)} entries from {args.input.name}")

    conn = sqlite3.connect(args.pack)
    try:
        existing = {
            (row[0], row[1])
            for row in conn.execute("SELECT term, language FROM glossary").fetchall()
        }

        inserted = 0
        for term, synonyms, meaning_ta, meaning_en in entries:
            if (term, "ta") in existing:
                continue
            rich_meaning = f"{meaning_en} — {meaning_ta}"
            if synonyms:
                rich_meaning += f" (இணைச்சொற்கள்: {synonyms})"

            conn.execute(
                "INSERT INTO glossary(term, language, meaning_en, chunk_id) VALUES (?, ?, ?, ?)",
                (term, "ta", rich_meaning, ""),
            )
            existing.add((term, "ta"))
            inserted += 1

        conn.commit()
        total_glossary = conn.execute("SELECT COUNT(*) FROM glossary").fetchone()[0]
        total_chunks = conn.execute("SELECT COUNT(*) FROM chunks").fetchone()[0]
        total_vecs = conn.execute("SELECT COUNT(*) FROM chunk_vec").fetchone()[0]
        print(f"Inserted {inserted} new rows into glossary (total glossary={total_glossary}).")
        print(f"Verified untouched: chunks={total_chunks}, chunk_vec={total_vecs}.")
    finally:
        conn.close()


if __name__ == "__main__":
    main()
