#!/usr/bin/env python3
"""
Pack Audit Script (REPORT ONLY - does not modify or rebuild any SQLite pack).

Audits math_pack_v3.sqlite and tamil_pack_v3.sqlite for:
1. % chunks starting mid-word or with a combining mark / punctuation
2. % chunks not ending on a sentence terminator
3. Count of Tamil words with an internal space after a leading vowel (e.g., "அ ரிசி", "உ லையிலிட")
4. % garbled formula chunks (e.g., "HCF(,,)", runs of isolated symbols)
5. Chunk length distribution in real Qwen3 tokens (p50 / p90 / max) and % over 700-token budget
6. Top 10 worst examples per pack
"""

import json
import re
import sqlite3
import subprocess
import time
import unicodedata
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
PACKS = [
    REPO_ROOT / "pack-builder" / "packs" / "math_pack_v3.sqlite",
    REPO_ROOT / "pack-builder" / "packs" / "tamil_pack_v3.sqlite",
]
LLAMA_SERVER = Path(
    r"C:\Users\pagal\.lmstudio\extensions\backends\llama.cpp-win-x86_64-avx2-2.31.2\llama-server.exe"
)
GGUF_MODEL = REPO_ROOT / "Inference" / "Model" / "Qwen3-0.6B-Q5_K_M.gguf"
BUDGET_TOKENS = 700

TAMIL_SPLIT_VOWEL_RE = re.compile(r"(?<![\u0B80-\u0BFF])([\u0B85-\u0B94])\s+([\u0B95-\u0BB9][\u0B80-\u0BFF]*)")
GARBLED_PARENS_RE = re.compile(r"\(\s*,+\s*\)|,{2,}")
GARBLED_SYMBOLS_RE = re.compile(r"[^\w\s()\[\]\u0B80-\u0BFF]{4,}")
SENTENCE_END_CHARS = (".", "?", "!", "।")


def starts_mid_word_or_combining(text: str) -> bool:
    t = text.lstrip()
    if not t:
        return True
    ch = t[0]
    cat = unicodedata.category(ch)
    if cat in ("Mn", "Mc", "Me"):  # combining marks
        return True
    if ch in (",", ".", ";", ":", ")", "]", "}", "?", "!"):
        return True
    if "a" <= ch <= "z":  # lowercase ASCII start (mid-sentence/mid-word)
        return True
    return False


def ends_on_terminator(text: str) -> bool:
    t = text.rstrip()
    if not t:
        return False
    return t.endswith(SENTENCE_END_CHARS)


def is_garbled_formula(text: str) -> bool:
    t = text.strip()
    if not t:
        return True
    if GARBLED_PARENS_RE.search(t):
        return True
    if GARBLED_SYMBOLS_RE.search(t):
        return True
    non_ws = [c for c in t if not c.isspace()]
    if not non_ws:
        return True
    alpha_num = sum(1 for c in non_ws if c.isalnum() or "\u0B80" <= c <= "\u0BFF")
    junk = len(non_ws) - alpha_num
    if alpha_num < 8:
        return True
    if junk / len(non_ws) > 0.45:
        return True
    return False


def count_qwen_tokens(text: str, port: int) -> int:
    payload = json.dumps({"content": text}).encode("utf-8")
    req = urllib.request.Request(
        f"http://127.0.0.1:{port}/tokenize",
        data=payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        data = json.loads(resp.read().decode("utf-8"))
        return len(data.get("tokens", []))


def percentile(sorted_vals, p: float) -> float:
    if not sorted_vals:
        return 0.0
    idx = min(len(sorted_vals) - 1, int(len(sorted_vals) * p))
    return float(sorted_vals[idx])


def audit_pack(pack_path: Path, port: int):
    conn = sqlite3.connect(str(pack_path))
    rows = conn.execute("SELECT chunk_id, page, chunk_type, text FROM chunks").fetchall()
    conn.close()

    total = len(rows)
    mid_word = 0
    no_term = 0
    tamil_split_count = 0
    garbled = 0
    token_counts = []
    worst = []

    for cid, page, ctype, text in rows:
        is_mid = starts_mid_word_or_combining(text)
        no_end = not ends_on_terminator(text)
        splits = TAMIL_SPLIT_VOWEL_RE.findall(text)
        is_garb = is_garbled_formula(text)
        toks = count_qwen_tokens(text, port)

        if is_mid:
            mid_word += 1
        if no_end:
            no_term += 1
        tamil_split_count += len(splits)
        if is_garb:
            garbled += 1
        token_counts.append(toks)

        severity = (
            (3 if is_garb else 0)
            + (2 if is_mid else 0)
            + (1 if no_end else 0)
            + len(splits)
            + (2 if toks > BUDGET_TOKENS else 0)
            + (toks / 500.0)
        )
        reasons = []
        if is_garb:
            reasons.append("garbled")
        if is_mid:
            reasons.append("mid_word_start")
        if no_end:
            reasons.append("no_terminator")
        if splits:
            reasons.append(f"tamil_split({len(splits)})")
        if toks > BUDGET_TOKENS:
            reasons.append(f"over_budget({toks})")
        if reasons:
            worst.append((severity, cid, page, ctype, toks, reasons, text[:120].replace("\n", " ")))

    sorted_toks = sorted(token_counts)
    over_budget = sum(1 for t in token_counts if t > BUDGET_TOKENS)
    worst.sort(reverse=True)

    print(f"\n=== PACK AUDIT: {pack_path.name} (chunks={total}) ===")
    print(f"  1. Starts mid-word / combining / punct : {mid_word}/{total} ({100.0 * mid_word / total:.1f}%)")
    print(f"  2. Not ending on sentence terminator   : {no_term}/{total} ({100.0 * no_term / total:.1f}%)")
    print(f"  3. Tamil split-vowel word artifacts    : {tamil_split_count} occurrences")
    print(f"  4. Garbled formula/symbol chunks       : {garbled}/{total} ({100.0 * garbled / total:.1f}%)")
    print(
        f"  5. Real Qwen3 tokens (p50/p90/max)     : "
        f"p50={percentile(sorted_toks, 0.50):.0f}, p90={percentile(sorted_toks, 0.90):.0f}, max={sorted_toks[-1]}"
    )
    print(f"     Over {BUDGET_TOKENS}-token budget                : {over_budget}/{total} ({100.0 * over_budget / total:.1f}%)")
    print("  6. Top 10 worst examples:")
    for _, cid, page, ctype, toks, reasons, preview in worst[:10]:
        print(f"     - {cid} (p.{page}, {ctype}, {toks} tok) [{', '.join(reasons)}]: {preview}")


def main():
    port = 18083
    proc = subprocess.Popen(
        [str(LLAMA_SERVER), "-m", str(GGUF_MODEL), "--port", str(port), "-c", "2048", "-t", "4"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        deadline = time.time() + 30.0
        while time.time() < deadline:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as r:
                    if r.status == 200:
                        break
            except Exception:
                pass
            time.sleep(0.5)

        for p in PACKS:
            audit_pack(p, port)
        print("\nNote: Source textbook PDFs are not present in the repository; PDF extractor comparison was skipped.")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except Exception:
            proc.kill()


if __name__ == "__main__":
    main()
