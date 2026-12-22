#!/usr/bin/env python3
"""
Phase 3 Pack v3 Migration & Enrichment CLI (Zero Fabrication).

Subcommands:
  migrate                Build a NEW *_v3.sqlite from an existing v1 *.sqlite without modifying v1.
                         Preserves all chunk_vec embeddings and chunks_fts content verbatim.
  export-needs-enrichment Export chunks lacking title_en or summary_en to JSONL.
  apply-enrichment       Apply enriched title_en/summary_en from JSONL back into a v3 pack.

Never calls any model and never fabricates missing title_en/summary_en text.
"""

import argparse
import hashlib
import json
import re
import shutil
import sqlite3
import sys
import unicodedata
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")

GENRE_MAP_TA_EN = {
    "கவிதைப்பேழை": ("கவிதைப்பேழை", "Poem"),
    "உரைநடை": ("உரைநடை", "Prose"),
    "துணைப்பாடம்": ("துணைப்பாடம்", "Supplementary"),
    "இலக்கணம்": ("இலக்கணம்", "Grammar"),
    "வாழ்வியல்": ("வாழ்வியல்", "Life Values"),
}

MATH_SUBJECT_KEYWORDS = (
    "math,maths,mathematics,algebra,equation,polynomial,quadratic,linear,"
    "hcf,lcm,gcd,prime,factor,multiple,arithmetic,progression,ap,"
    "geometry,triangle,circle,radius,area,volume,perimeter,interest,"
    "percentage,fraction,decimal,ratio,proportion,trigonometry,calculate,solve"
)

TAMIL_SUBJECT_KEYWORDS = (
    "tamil,poem,poet,author,lesson,chapter,grammar,prose,verse,meaning,"
    "synonym,thirukkural,sangam,iyal,கவிதை,பாடல்,கவிஞர்,ஆசிரியர்,"
    "இயல்,பாடம்,பொருள்,இலக்கணம்,உரைநடை,நூல்,திருக்குறள்,தமிழ்"
)


def nfc(s: str) -> str:
    return unicodedata.normalize("NFC", s or "").strip()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def parse_tamil_glossary_source(path: Path) -> list[dict]:
    """Deterministically parses tamil_250_synonyms_and_meanings_unicode.txt."""
    if not path or not path.exists():
        return []
    raw = path.read_text(encoding="utf-8-sig")
    # Collapse line wraps into single text per numbered entry.
    cleaned = re.sub(r"\r?\n", " ", raw)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    parts = re.split(r"(?=\b\d+\.\s*சொல்:)", cleaned)

    entries = []
    entry_re = re.compile(
        r"^\d+\.\s*சொல்:\s*(?P<term>[^|]+?)\s*\|\s*"
        r"இணைச்சொற்கள்:\s*(?P<syns>[^|]+?)\s*\|\s*"
        r"பொருள்:\s*(?P<ta>[^|]+?)\s*\|\s*"
        r"English:\s*(?P<en>.+?)\s*$"
    )
    for part in parts:
        part = part.strip()
        if not part:
            continue
        m = entry_re.match(part)
        if not m:
            continue
        term = nfc(m.group("term"))
        syns = [nfc(x) for x in re.split(r"[,;]+", m.group("syns")) if nfc(x)]
        meaning_ta = nfc(m.group("ta"))
        meaning_en = nfc(m.group("en"))
        entries.append({
            "term": term,
            "synonyms": syns,
            "meaning_ta": meaning_ta,
            "meaning_en": meaning_en,
        })
    return entries


def parse_legacy_glossary_rows(conn: sqlite3.Connection) -> list[dict]:
    """Fallback deterministic parser for v1 glossary rows when no raw glossary txt is supplied."""
    rows = conn.execute("SELECT term, language, meaning_en, chunk_id FROM glossary").fetchall()
    out = []
    for term, lang, packed, chunk_id in rows:
        term = nfc(term)
        packed = nfc(packed)
        parts = packed.split("|")
        main = parts[0].strip()
        syns = []
        if len(parts) > 1:
            syn_part = "|".join(parts[1:])
            if ":" in syn_part:
                syn_part = syn_part.split(":", 1)[1]
            syns = [nfc(x) for x in re.split(r"[,;]+", syn_part) if nfc(x)]
        m = re.match(r"^(.*?)\s*\(([^)]+)\)\s*$", main)
        if m:
            meaning_ta = nfc(m.group(1))
            meaning_en = nfc(m.group(2))
        elif any(0x0B80 <= ord(c) <= 0x0BFF for c in main):
            meaning_ta, meaning_en = main, ""
        else:
            meaning_ta, meaning_en = "", main
        out.append({
            "term": term,
            "synonyms": syns,
            "meaning_ta": meaning_ta,
            "meaning_en": meaning_en,
            "source_chunk_id": chunk_id or "",
        })
    return out


def parse_tamil_lessons_from_book(book_path: Path, chunks_info: list[dict]) -> list[dict]:
    """
    Deterministically extracts Tamil lessons (title_ta, title_en, author, genre, chapter, first_page)
    from `modified_book_perfect_unicode_tamil.txt` headers matched against actual pack chunks.
    Skips teaser-only chapters that have no content chunks in the pack.
    """
    if not book_path or not book_path.exists():
        return []
    lines = book_path.read_text(encoding="utf-8-sig").splitlines()

    # Map chapter number -> pack chapter label & sections present in pack chunks
    pack_chapters = {}
    section_min_page = {}
    for ch in chunks_info:
        chapter = ch["chapter"]
        section = ch["section"]
        if chapter.startswith("தமிழ் இணைச்சொற்கள்"):
            continue
        m_ch = re.search(r"இயல்\s*(\d+)", chapter)
        if m_ch:
            num = m_ch.group(1)
            pack_chapters.setdefault(num, chapter)
        key = nfc(section)
        if key and ch["page"] > 0:
            if key not in section_min_page or ch["page"] < section_min_page[key]:
                section_min_page[key] = ch["page"]

    # Pass 1: Extract Tamil lesson headers like:
    # "கவிதைப்பேழை: அன்னை மொழியே - பாவலரேறு பெருஞ்சித்திரனார் | இயல் 1 | 10 ஆம் வகுப்பு தமிழ்"
    # "இலக்கணம்: எழுத்து, சொல் - இயல் 1 | 10 ஆம் வகுப்பு தமிழ்"
    ta_re = re.compile(
        r"^(?P<genre>கவிதைப்பேழை|உரைநடை|துணைப்பாடம்|இலக்கணம்|வாழ்வியல்):\s*"
        r"(?P<title>.+?)(?:\s*-\s*(?P<author>[^|]+?))?\s*(?:\|\s*இயல்\s*(?P<ch>\d+)\s*\||-\s*இயல்\s*(?P<ch2>\d+)\s*\|)"
    )
    # Pass 2: Extract English title lines like:
    # "10th Tamil : Chapter 1 : Amudha oottru : Poem: Annai mozhiye by Pavalareru Perucithiranaar | Chapter 1"
    en_re = re.compile(
        r"Chapter\s+(?P<ch>\d+)\s*:\s*[^:]+:\s*"
        r"(?P<genre>Poem|Prose|Supplementary|Grammar|Valviyal):\s*"
        r"(?P<title>[^|]+?)(?:\s+by\s+[^|]+?|\s+Chapter\s+\d+)\s*\|"
    )

    lessons_by_key = {}
    for line in lines:
        line = nfc(line)
        m = ta_re.match(line)
        if not m:
            continue
        ch_num = m.group("ch") or m.group("ch2")
        if ch_num not in pack_chapters:
            continue
        genre = nfc(m.group("genre"))
        title_ta = nfc(m.group("title"))
        author = nfc(m.group("author") or "")
        # Avoid capturing "இயல் N" as author when header has no author
        if re.match(r"^இயல்\s*\d+$", author):
            author = ""
        key = (ch_num, genre, title_ta)
        if key not in lessons_by_key:
            # Find matching section min_page in pack chunks
            section_key = nfc(f"{genre}: {title_ta}")
            first_page = section_min_page.get(section_key, 0)
            if first_page == 0:
                for sk, pg in section_min_page.items():
                    if title_ta in sk:
                        first_page = pg
                        break
            lessons_by_key[key] = {
                "ch_num": ch_num,
                "genre": genre,
                "title_ta": title_ta,
                "title_en": "",
                "author": author,
                "chapter": pack_chapters[ch_num],
                "first_page": first_page,
            }
        elif author and not lessons_by_key[key]["author"]:
            lessons_by_key[key]["author"] = author

    # Pair English titles strictly using adjacent Tamil caption inside the exact same SEO line
    en_pair_re = re.compile(
        r"Chapter\s+(?P<ch>\d+)\s*:\s*[^:]+:\s*"
        r"(?P<egenre>Poem|Prose|Supplementary|Grammar|Valviyal):\s*"
        r"(?P<etitle>[^|]+?)(?:\s+by\s+[^|]+?|\s+Chapter\s+\d+)\s*\|.*?"
        r"இயல்\s+\d+\s*:\s*[^:]+:\s*"
        r"(?P<tgenre>கவிதைப்பேழை|உரைநடை|துணைப்பாடம்|இலக்கணம்|வாழ்வியல்):\s*"
        r"(?P<ttitle>[^-|]+?)(?:\s*-\s*[^|]+?)?\s*\|\s*இயல்\s+\d+"
    )
    for line in lines:
        line = nfc(line)
        m = en_pair_re.search(line)
        if not m:
            continue
        ch_num = m.group("ch")
        tgenre = nfc(m.group("tgenre"))
        ttitle = nfc(m.group("ttitle"))
        etitle = nfc(m.group("etitle"))
        key = (ch_num, tgenre, ttitle)
        if key in lessons_by_key and not lessons_by_key[key]["title_en"]:
            lessons_by_key[key]["title_en"] = etitle

    # Stable ordering by chapter, then first_page, then title
    ordered = sorted(
        lessons_by_key.values(),
        key=lambda x: (int(x["ch_num"]), x["first_page"] or 9999, x["title_ta"]),
    )
    result = []
    for idx, item in enumerate(ordered, start=1):
        lesson_id = f"ta_ch{item['ch_num']}_l{idx:02d}"
        item["lesson_id"] = lesson_id
        result.append(item)
    return result


def build_math_lessons_from_chunks(chunks_info: list[dict]) -> list[dict]:
    """Deterministically builds lesson entries for Math chapters from existing chunk metadata."""
    seen = {}
    for ch in chunks_info:
        chapter = nfc(ch["chapter"])
        if not chapter or chapter.startswith("Exercise"):
            continue
        if chapter not in seen or (ch["page"] > 0 and (seen[chapter]["first_page"] == 0 or ch["page"] < seen[chapter]["first_page"])):
            seen.setdefault(chapter, {"chapter": chapter, "first_page": ch["page"]})
            if ch["page"] > 0 and (seen[chapter]["first_page"] == 0 or ch["page"] < seen[chapter]["first_page"]):
                seen[chapter]["first_page"] = ch["page"]

    lessons = []
    for idx, (_, info) in enumerate(sorted(seen.items(), key=lambda kv: kv[1]["first_page"]), start=1):
        chapter = info["chapter"]
        title_en = chapter.split(":", 1)[1].strip() if ":" in chapter else chapter
        lessons.append({
            "lesson_id": f"math_l{idx:02d}",
            "title_ta": "",
            "title_en": title_en,
            "author": "",
            "genre": "Textbook Chapter",
            "chapter": chapter,
            "first_page": info["first_page"],
        })
    return lessons


def classify_chunk_type(chapter: str, section: str, heading: str, text: str) -> str:
    ch_lower = chapter.lower()
    combined = f"{chapter} {section} {heading}".lower()
    # Explicit Exercise chapters (e.g. "Exercise 1.1") take precedence over generic Q&A label.
    if ch_lower.startswith("exercise ") or "பயிற்சி வினா" in combined:
        return "exercise"
    if any(k in combined for k in ("q&a", "கேள்விகள்", "வினா", "மதிப்பீடு", "book-back")):
        return "qa"
    if any(k in combined for k in ("exercise", "பயிற்சி")):
        return "exercise"
    if any(k in combined for k in ("example", "எடுத்துக்காட்டு")):
        return "example"
    if re.search(r"\bexample\s+\d+(?:\.\d+)?\s*[:.]?", text, re.IGNORECASE):
        return "example"
    return "concept"


def match_chunk_lesson_id(chunk: dict, lessons: list[dict], subject: str) -> str | None:
    if subject == "tamil":
        chapter = nfc(chunk["chapter"])
        section = nfc(chunk["section"])
        if chapter.startswith("தமிழ் இணைச்சொற்கள்"):
            return None
        for lesson in lessons:
            title = nfc(lesson["title_ta"])
            if title and (title in section or section in title):
                if lesson["ch_num"] and f"இயல் {lesson['ch_num']}" in chapter:
                    return lesson["lesson_id"]
        # Fallback: exact title match ignoring punctuation differences (e.g. 'காற்றே வா!')
        sec_clean = re.sub(r"[!.,?]+", "", section)
        for lesson in lessons:
            title_clean = re.sub(r"[!.,?]+", "", nfc(lesson["title_ta"]))
            if title_clean and title_clean in sec_clean:
                if lesson["ch_num"] and f"இயல் {lesson['ch_num']}" in chapter:
                    return lesson["lesson_id"]
        return None
    else:
        chapter = nfc(chunk["chapter"])
        for lesson in lessons:
            if lesson["chapter"] == chapter:
                return lesson["lesson_id"]
        # Map Exercise 1.x -> Chapter 1, Exercise 2.x -> Chapter 2, Exercise 5.x -> Chapter 5
        m_ex = re.match(r"^Exercise\s+(\d+)\.", chapter)
        if m_ex:
            prefix = f"Chapter {m_ex.group(1)}:"
            for lesson in lessons:
                if lesson["chapter"].startswith(prefix):
                    return lesson["lesson_id"]
        return None


def migrate_v1_to_v3(
    input_path: Path,
    output_path: Path,
    subject: str,
    book_source: Path | None,
    glossary_source: Path | None,
) -> dict:
    assert input_path.resolve() != output_path.resolve(), "Refusing to overwrite v1 input pack!"
    if output_path.exists():
        output_path.unlink()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    # Copy v1 file intact so chunk_vec & chunks_fts rowids are preserved verbatim.
    shutil.copy2(input_path, output_path)

    conn = sqlite3.connect(str(output_path))
    conn.execute("PRAGMA foreign_keys = OFF")
    cur = conn.cursor()

    meta = dict(cur.execute("SELECT key, value FROM meta").fetchall())
    old_chunks_rows = cur.execute(
        "SELECT chunk_id, chapter, section, heading_path, page, content_language, text FROM chunks ORDER BY rowid"
    ).fetchall()
    chunks_info = [
        {
            "chunk_id": r[0],
            "chapter": r[1] or "",
            "section": r[2] or "",
            "heading_path": r[3] or "",
            "page": int(r[4] or 0),
            "content_language": r[5] or ("ta" if subject == "tamil" else "en"),
            "text": r[6] or "",
        }
        for r in old_chunks_rows
    ]

    # Build deterministic lessons
    if subject == "tamil":
        lessons = parse_tamil_lessons_from_book(book_source, chunks_info)
        glossary_items = parse_tamil_glossary_source(glossary_source) if glossary_source else []
        if not glossary_items:
            glossary_items = parse_legacy_glossary_rows(conn)
    else:
        lessons = build_math_lessons_from_chunks(chunks_info)
        glossary_items = parse_legacy_glossary_rows(conn)

    # Upgrade chunks schema by adding v3 columns (preserves rowid & chunk_vec!)
    existing_chunk_cols = {r[1] for r in cur.execute("PRAGMA table_info(chunks)").fetchall()}
    for col_name, col_def in [
        ("chunk_type", "TEXT NOT NULL DEFAULT 'concept'"),
        ("title_en", "TEXT NOT NULL DEFAULT ''"),
        ("summary_en", "TEXT NOT NULL DEFAULT ''"),
        ("lesson_id", "TEXT"),
    ]:
        if col_name not in existing_chunk_cols:
            cur.execute(f"ALTER TABLE chunks ADD COLUMN {col_name} {col_def}")

    chunk_updates = []
    chunk_type_counts = {"concept": 0, "example": 0, "exercise": 0, "qa": 0}
    matched_lesson_chunks = 0
    for ch in chunks_info:
        ctype = classify_chunk_type(ch["chapter"], ch["section"], ch["heading_path"], ch["text"])
        chunk_type_counts[ctype] += 1
        lid = match_chunk_lesson_id(ch, lessons, subject)
        if lid:
            matched_lesson_chunks += 1
        chunk_updates.append((ctype, "", "", lid, ch["chunk_id"]))
    cur.executemany(
        "UPDATE chunks SET chunk_type=?, title_en=?, summary_en=?, lesson_id=? WHERE chunk_id=?",
        chunk_updates,
    )

    # Create lessons table
    cur.execute("DROP TABLE IF EXISTS lessons")
    cur.execute("""
        CREATE TABLE lessons (
            lesson_id TEXT PRIMARY KEY,
            title_ta TEXT NOT NULL DEFAULT '',
            title_en TEXT NOT NULL DEFAULT '',
            author TEXT NOT NULL DEFAULT '',
            genre TEXT NOT NULL DEFAULT '',
            chapter TEXT NOT NULL DEFAULT '',
            first_page INTEGER NOT NULL DEFAULT 0
        )
    """)
    for l in lessons:
        cur.execute(
            "INSERT INTO lessons(lesson_id, title_ta, title_en, author, genre, chapter, first_page) VALUES (?,?,?,?,?,?,?)",
            (l["lesson_id"], l["title_ta"], l["title_en"], l["author"], l["genre"], l["chapter"], l["first_page"]),
        )

    # Replace glossary with v3 schema + glossary_synonyms index table
    cur.execute("DROP TABLE IF EXISTS glossary_synonyms")
    cur.execute("DROP TABLE IF EXISTS glossary")
    cur.execute("""
        CREATE TABLE glossary (
            entry_id TEXT PRIMARY KEY,
            term TEXT NOT NULL,
            meaning_ta TEXT NOT NULL DEFAULT '',
            meaning_en TEXT NOT NULL DEFAULT '',
            lesson_id TEXT,
            page INTEGER,
            language TEXT NOT NULL DEFAULT 'ta'
        )
    """)
    cur.execute("CREATE INDEX idx_glossary_term ON glossary(term)")
    cur.execute("""
        CREATE TABLE glossary_synonyms (
            synonym TEXT NOT NULL,
            entry_id TEXT NOT NULL,
            PRIMARY KEY (synonym, entry_id)
        )
    """)
    cur.execute("CREATE INDEX idx_glossary_syn ON glossary_synonyms(synonym)")

    # Build quick lookup from non-synonym content chunks for deterministic glossary page/lesson linking
    content_chunks = [
        (ch, match_chunk_lesson_id(ch, lessons, subject))
        for ch in chunks_info
        if not ch["chapter"].startswith("தமிழ் இணைச்சொற்கள்")
    ]

    syn_count = 0
    gloss_linked_count = 0
    for idx, g in enumerate(glossary_items, start=1):
        entry_id = f"{subject}_g_{idx:04d}"
        term = nfc(g["term"])
        lesson_id = None
        page = None
        if term and len(term) >= 2:
            for ch, lid in content_chunks:
                if term in nfc(ch["text"]):
                    lesson_id = lid
                    page = ch["page"] if ch["page"] > 0 else None
                    gloss_linked_count += 1
                    break
        cur.execute(
            "INSERT INTO glossary(entry_id, term, meaning_ta, meaning_en, lesson_id, page, language) VALUES (?,?,?,?,?,?,?)",
            (entry_id, term, g["meaning_ta"], g["meaning_en"], lesson_id, page, "ta" if subject == "tamil" else "en"),
        )
        # Index every synonym -> canonical entry_id (supports reverse lookup).
        for syn in g["synonyms"]:
            syn_clean = nfc(syn)
            if syn_clean:
                cur.execute(
                    "INSERT OR IGNORE INTO glossary_synonyms(synonym, entry_id) VALUES (?,?)",
                    (syn_clean, entry_id),
                )
                syn_count += 1

    # Update meta for v3
    if subject == "tamil":
        new_meta = {
            "pack_id": "tn_std10_tamil_v3",
            "display_name": "Class 10 Tamil",
            "subject": "Tamil",
            "language": "ta",
            "class": "10",
            "subject_keywords": TAMIL_SUBJECT_KEYWORDS,
            "schema_version": "3",
            "migrated_from_pack_id": meta.get("pack_id", ""),
        }
    else:
        new_meta = {
            "pack_id": "tn_std10_math_v3",
            "display_name": "Class 10 Math",
            "subject": "Math",
            "language": "en",
            "class": "10",
            "subject_keywords": MATH_SUBJECT_KEYWORDS,
            "schema_version": "3",
            "migrated_from_pack_id": meta.get("pack_id", ""),
        }
    for k, v in new_meta.items():
        cur.execute("INSERT OR REPLACE INTO meta(key, value) VALUES (?,?)", (k, v))

    conn.commit()
    vec_count = cur.execute("SELECT COUNT(*) FROM chunk_vec").fetchone()[0]
    fts_count = cur.execute("SELECT COUNT(*) FROM chunks_fts").fetchone()[0]
    conn.close()

    # Update sha256 metadata in a second quick pass
    new_sha = sha256_file(output_path)
    summary = {
        "input": str(input_path),
        "output": str(output_path),
        "subject": subject,
        "chunks": len(chunks_info),
        "chunk_vec_preserved": vec_count,
        "chunks_fts_preserved": fts_count,
        "chunk_types": chunk_type_counts,
        "chunks_linked_to_lesson": matched_lesson_chunks,
        "lessons": len(lessons),
        "glossary_entries": len(glossary_items),
        "glossary_linked_to_chunk": gloss_linked_count,
        "glossary_synonyms": syn_count,
        "sha256": new_sha[:12],
    }
    return summary


def export_needs_enrichment(pack_path: Path, out_path: Path) -> int:
    conn = sqlite3.connect(str(pack_path))
    rows = conn.execute(
        """
        SELECT chunk_id, chapter, section, page, content_language, chunk_type, text, title_en, summary_en
        FROM chunks
        WHERE COALESCE(TRIM(title_en), '') = '' OR COALESCE(TRIM(summary_en), '') = ''
        ORDER BY rowid
        """
    ).fetchall()
    conn.close()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        for r in rows:
            obj = {
                "chunk_id": r[0],
                "chapter": r[1] or "",
                "section": r[2] or "",
                "page": int(r[3] or 0),
                "content_language": r[4] or "",
                "chunk_type": r[5] or "",
                "text": r[6] or "",
                "title_en": r[7] or "",
                "summary_en": r[8] or "",
            }
            f.write(json.dumps(obj, ensure_ascii=False) + "\n")
    return len(rows)


def apply_enrichment(pack_path: Path, in_path: Path) -> int:
    conn = sqlite3.connect(str(pack_path))
    cur = conn.cursor()
    updated = 0
    with open(in_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            cid = obj.get("chunk_id", "").strip()
            title_en = nfc(obj.get("title_en", ""))
            summary_en = nfc(obj.get("summary_en", ""))
            if not cid or (not title_en and not summary_en):
                continue
            cur.execute(
                "UPDATE chunks SET title_en=?, summary_en=? WHERE chunk_id=?",
                (title_en, summary_en, cid),
            )
            if cur.rowcount > 0:
                updated += 1
    conn.commit()
    conn.close()
    return updated


def main():
    parser = argparse.ArgumentParser(description="OfflineEducationSLM v3 pack migration & enrichment tool")
    sub = parser.add_subparsers(dest="cmd", required=True)

    m = sub.add_parser("migrate", help="Migrate a v1 sqlite pack into a separate *_v3.sqlite pack")
    m.add_argument("--input", required=True, type=Path)
    m.add_argument("--output", required=True, type=Path)
    m.add_argument("--subject", required=True, choices=["tamil", "math"])
    m.add_argument("--book-source", type=Path, default=None)
    m.add_argument("--glossary-source", type=Path, default=None)

    e = sub.add_parser("export-needs-enrichment", help="Export chunks missing title_en/summary_en to JSONL")
    e.add_argument("--pack", required=True, type=Path)
    e.add_argument("--out", required=True, type=Path)

    a = sub.add_parser("apply-enrichment", help="Apply enriched title_en/summary_en JSONL to a v3 pack")
    a.add_argument("--pack", required=True, type=Path)
    a.add_argument("--in", dest="inp", required=True, type=Path)

    args = parser.parse_args()
    if args.cmd == "migrate":
        summary = migrate_v1_to_v3(args.input, args.output, args.subject, args.book_source, args.glossary_source)
        print(json.dumps(summary, ensure_ascii=False, indent=2))
    elif args.cmd == "export-needs-enrichment":
        count = export_needs_enrichment(args.pack, args.out)
        print(f"Exported {count} chunks needing enrichment to {args.out}")
    elif args.cmd == "apply-enrichment":
        count = apply_enrichment(args.pack, args.inp)
        print(f"Updated {count} chunks in {args.pack}")


if __name__ == "__main__":
    main()
