#!/usr/bin/env python3
"""
Phase 8a: Gate threshold calibration script for golden-gate-features.csv.

Per (question_type, language_mode), finds thresholds (min_rrf, min_vector, min_bm25, min_gap)
subject to the HARD constraint of ZERO false PASS on out-of-book items, while maximising PASS
on in-book items.

Does NOT modify PipelineConfig.kt. Outputs proposed thresholds JSON + results table, prints
every FAIL whose label is not NOT_COVERED (suspected in-book rejections), and warns clearly
if cross-language rows are missing.
"""

from __future__ import annotations

import argparse
import csv
import json
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple


@dataclass
class GateRow:
    row_id: str
    question_type: str
    language_mode: str
    is_cross_language: bool
    is_out_of_book: bool
    expected_label: str
    gate_verdict: str
    top_rrf: float
    rrf_gap: float
    best_vector: float
    vector_gap: float
    top_bm25: float
    in_both_lanes: int
    vector_available: bool


def _to_float(val: str, default: float = 0.0) -> float:
    s = (val or "").strip()
    if not s:
        return default
    try:
        return float(s)
    except ValueError:
        return default


def _to_int(val: str, default: int = 0) -> int:
    s = (val or "").strip()
    if not s:
        return default
    try:
        return int(float(s))
    except ValueError:
        return default


def _to_bool(val: str, default: bool = False) -> bool:
    s = (val or "").strip().lower()
    if s in ("true", "1", "yes"):
        return True
    if s in ("false", "0", "no"):
        return False
    return default


def load_rows(csv_path: Path) -> List[GateRow]:
    rows: List[GateRow] = []
    with csv_path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        for raw in reader:
            raw_type = (raw.get("raw_type") or "").strip().lower()
            expected_outcome = (raw.get("expected_outcome") or "").strip().upper()
            fallback_reason = (raw.get("fallback_reason") or "").strip().upper()
            is_oob = (
                raw_type == "out-of-book"
                or expected_outcome == "NOT_COVERED"
                or (expected_outcome == "UNLABELED" and raw_type == "out-of-book")
            )
            expected_label = "NOT_COVERED" if is_oob else (expected_outcome or raw_type or "IN_BOOK")
            is_cross = _to_bool(raw.get("is_cross_language", ""), False)
            lang_mode = (raw.get("language_mode") or "").strip()
            if not lang_mode:
                lang_mode = "cross" if is_cross else "same"
            rows.append(
                GateRow(
                    row_id=(raw.get("id") or "").strip(),
                    question_type=(raw.get("question_type") or "CONCEPT").strip().upper(),
                    language_mode=lang_mode,
                    is_cross_language=is_cross,
                    is_out_of_book=is_oob,
                    expected_label=expected_label,
                    gate_verdict=(raw.get("gate_verdict") or "").strip().upper(),
                    top_rrf=_to_float(raw.get("top_rrf", "")),
                    rrf_gap=_to_float(raw.get("rrf_gap", "")),
                    best_vector=_to_float(raw.get("best_vector", "")),
                    vector_gap=_to_float(raw.get("vector_gap", "")),
                    top_bm25=_to_float(raw.get("top_bm25", "")),
                    in_both_lanes=_to_int(raw.get("in_both_lanes", "")),
                    vector_available=_to_bool(raw.get("vector_available", "true"), True),
                )
            )
    return rows


def would_pass(
    row: GateRow,
    min_rrf: float,
    min_vec: float,
    min_bm25: float,
    min_gap: float,
) -> bool:
    if not row.vector_available:
        return row.top_bm25 >= min_bm25
    has_strong_evidence = (
        row.in_both_lanes > 0
        or row.vector_gap >= min_gap
        or row.top_bm25 >= min_bm25
    )
    return row.top_rrf >= min_rrf and row.best_vector >= min_vec and has_strong_evidence


def calibrate_group(group_rows: List[GateRow]) -> Dict[str, object]:
    in_book = [r for r in group_rows if not r.is_out_of_book]
    out_of_book = [r for r in group_rows if r.is_out_of_book]

    rrf_candidates = sorted({round(r.top_rrf, 4) for r in group_rows} | {0.010, 0.014, 0.015, 0.0155, 0.016, 0.018, 0.020, 0.024, 0.028, 0.032})
    vec_candidates = sorted({round(r.best_vector, 3) for r in group_rows} | {0.16, 0.18, 0.20, 0.22, 0.24, 0.26, 0.28, 0.30, 0.32, 0.35, 0.40, 0.44, 0.48, 0.50, 0.55, 0.60})
    bm25_candidates = sorted({round(r.top_bm25, 2) for r in group_rows} | {0.7, 1.0, 1.4, 1.8, 2.0, 2.5, 3.0, 4.0})
    gap_candidates = sorted({round(r.vector_gap, 3) for r in group_rows} | {0.004, 0.006, 0.010, 0.015, 0.020, 0.030, 0.050})

    best_score: Optional[Tuple[int, float]] = None
    best_params: Optional[Tuple[float, float, float, float]] = None

    for min_rrf in rrf_candidates:
        for min_vec in vec_candidates:
            for min_bm25 in bm25_candidates:
                for min_gap in gap_candidates:
                    false_pass = sum(
                        1 for r in out_of_book if would_pass(r, min_rrf, min_vec, min_bm25, min_gap)
                    )
                    if false_pass > 0:
                        continue
                    true_pass = sum(
                        1 for r in in_book if would_pass(r, min_rrf, min_vec, min_bm25, min_gap)
                    )
                    # Tie-break: prefer slightly higher margin on thresholds for safety
                    margin_bonus = min_rrf + min_vec * 0.01 + min_bm25 * 0.001
                    key = (true_pass, -margin_bonus)
                    if best_score is None or key > best_score:
                        best_score = key
                        best_params = (min_rrf, min_vec, min_bm25, min_gap)

    if best_params is None:
        # Fallback ultra-conservative thresholds if even max couldn't separate
        best_params = (
            max(rrf_candidates) + 0.001,
            max(vec_candidates) + 0.01,
            max(bm25_candidates) + 0.1,
            max(gap_candidates) + 0.01,
        )
        true_pass = 0
    else:
        true_pass = best_score[0]

    false_pass = sum(1 for r in out_of_book if would_pass(r, *best_params))
    return {
        "pass_min_rrf": best_params[0],
        "pass_min_vector": best_params[1],
        "pass_min_bm25": best_params[2],
        "pass_min_gap": best_params[3],
        "in_book_total": len(in_book),
        "in_book_pass": true_pass,
        "out_of_book_total": len(out_of_book),
        "out_of_book_false_pass": false_pass,
    }


def calibrate(csv_path: Path, json_out: Optional[Path] = None) -> Dict[str, object]:
    rows = load_rows(csv_path)
    grouped: Dict[Tuple[str, str], List[GateRow]] = defaultdict(list)
    for r in rows:
        grouped[(r.question_type, r.language_mode)].append(r)

    has_cross_lang = any(r.is_cross_language or r.language_mode != "same" for r in rows)
    thresholds_by_slice: Dict[str, Dict[str, object]] = {}
    for (qtype, lmode), grp in sorted(grouped.items()):
        key = f"{qtype}:{lmode}"
        thresholds_by_slice[key] = {
            "question_type": qtype,
            "language_mode": lmode,
            **calibrate_group(grp),
        }

    suspected_in_book_fails = [
        {
            "id": r.row_id,
            "question_type": r.question_type,
            "language_mode": r.language_mode,
            "expected_label": r.expected_label,
            "top_rrf": r.top_rrf,
            "best_vector": r.best_vector,
            "top_bm25": r.top_bm25,
        }
        for r in rows
        if r.gate_verdict == "FAIL" and not r.is_out_of_book
    ]

    result: Dict[str, object] = {
        "total_rows": len(rows),
        "has_cross_language_rows": has_cross_lang,
        "cross_language_note": (
            "Cross-language rows present and calibrated."
            if has_cross_lang
            else "WARNING: Cross-language rows are MISSING; cross-language thresholds remain placeholders."
        ),
        "slices": thresholds_by_slice,
        "suspected_in_book_rejections": suspected_in_book_fails,
    }

    if json_out is not None:
        json_out.parent.mkdir(parents=True, exist_ok=True)
        json_out.write_text(json.dumps(result, indent=2), encoding="utf-8")

    return result


def main() -> None:
    parser = argparse.ArgumentParser(description="Calibrate gate thresholds from golden-gate-features.csv")
    parser.add_argument("csv_path", type=Path, help="Path to golden-gate-features.csv")
    parser.add_argument("--out", type=Path, default=None, help="Optional output JSON path")
    args = parser.parse_args()

    result = calibrate(args.csv_path, args.out)
    print(f"Total rows: {result['total_rows']}")
    print(result["cross_language_note"])
    print()
    print(f"{'Slice':<24} {'InBook':>10} {'OOB_FP':>8} {'RRF':>8} {'Vec':>7} {'BM25':>7} {'Gap':>7}")
    print("-" * 76)
    for slice_key, data in result["slices"].items():
        in_str = f"{data['in_book_pass']}/{data['in_book_total']}"
        print(
            f"{slice_key:<24} {in_str:>10} {data['out_of_book_false_pass']:>8} "
            f"{data['pass_min_rrf']:>8.4f} {data['pass_min_vector']:>7.3f} "
            f"{data['pass_min_bm25']:>7.2f} {data['pass_min_gap']:>7.3f}"
        )

    fails = result["suspected_in_book_rejections"]
    print()
    print(f"FAIL rows whose label is not NOT_COVERED (suspected in-book rejections): {len(fails)}")
    for item in fails:
        print(
            f"  - {item['id']} [{item['question_type']}/{item['language_mode']}] "
            f"label={item['expected_label']} rrf={item['top_rrf']:.4f} "
            f"vec={item['best_vector']:.3f} bm25={item['top_bm25']:.2f}"
        )

    if args.out is None:
        print()
        print("Proposed thresholds JSON:")
        print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
