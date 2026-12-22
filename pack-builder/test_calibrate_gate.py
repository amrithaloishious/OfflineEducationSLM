import tempfile
import unittest
from pathlib import Path

from calibrate_gate import calibrate


class CalibrateGateTest(unittest.TestCase):
    def test_zero_false_pass_and_suspected_fails(self) -> None:
        csv_content = "\n".join(
            [
                "id,source_file,raw_type,question_type,language_mode,is_cross_language,expected_outcome,expected_route,actual_outcome,actual_route,fallback_reason,gate_verdict,gate_reason,answer_mode,top_rrf,rrf_gap,best_vector,vector_gap,top_bm25,in_both_lanes,has_keyword_evidence,vector_available,embed_ms,bm25_ms,vector_ms,fuse_ms,gate_ms,slm_first_token_ms,slm_total_ms,total_ms",
                "q1,g.jsonl,concept,CONCEPT,same,false,ROUTED,CONCEPT_RETRIEVAL,ROUTED,CONCEPT_RETRIEVAL,,PASS,strong,M1_SLM_EN,0.030,0.010,0.72,0.05,4.2,2,true,true,10,2,3,1,1,50,120,180",
                "q2,g.jsonl,concept,CONCEPT,same,false,ROUTED,CONCEPT_RETRIEVAL,ROUTED,CONCEPT_RETRIEVAL,,PASS,strong,M1_SLM_EN,0.025,0.006,0.62,0.03,3.1,1,true,true,10,2,3,1,1,50,120,180",
                "q3,g.jsonl,concept,CONCEPT,same,false,ROUTED,CONCEPT_RETRIEVAL,ROUTED,CONCEPT_RETRIEVAL,NOT_COVERED,FAIL,floor,NONE,0.008,0.001,0.32,0.01,0.8,0,false,true,10,2,3,1,1,,,20",
                "oob1,g.jsonl,out-of-book,CONCEPT,same,false,ROUTED,CONCEPT_RETRIEVAL,ROUTED,CONCEPT_RETRIEVAL,NOT_COVERED,PASS,false_pass,M1_SLM_EN,0.021,0.002,0.52,0.01,1.5,1,true,true,10,2,3,1,1,50,120,180",
            ]
        )
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "golden-gate-features.csv"
            p.write_text(csv_content, encoding="utf-8")
            res = calibrate(p)

        self.assertFalse(res["has_cross_language_rows"])
        self.assertIn("MISSING", res["cross_language_note"])
        sl = res["slices"]["CONCEPT:same"]
        self.assertEqual(sl["out_of_book_false_pass"], 0)
        self.assertEqual(sl["in_book_pass"], 2)
        self.assertEqual(sl["in_book_total"], 3)
        self.assertGreater(sl["pass_min_vector"], 0.52)

        fails = res["suspected_in_book_rejections"]
        self.assertEqual(len(fails), 1)
        self.assertEqual(fails[0]["id"], "q3")


if __name__ == "__main__":
    unittest.main()
