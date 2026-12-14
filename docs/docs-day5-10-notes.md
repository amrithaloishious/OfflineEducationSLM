# RAG B, Days 5–10 Notes

## Days 5–6: Output Guard, Retry Once, and Full Pipeline
- Added [`guard/OutputGuard.kt`](rag/src/main/kotlin/guard/OutputGuard.kt):
  - Verifies non-empty supplied citations (`citedChunks.isNotEmpty()`).
  - Rejects empty responses and model "cannot find it in the textbook" refusals.
  - Checks grounding overlap between generated answer tokens and cited chunk tokens (excluding stop words, preserving numbers and Unicode/Tamil tokens).
- Wired `OutputGuard` into [`answer/AnswerServiceV2.kt`](rag/src/main/kotlin/answer/AnswerServiceV2.kt) with **retry once** (`PromptBuilder.buildRetry` at `temperature = 0.0f`) followed by `AnswerEvent.Fallback("output_guard_<reason>", chunks)` if the retry also fails.
- Updated [`stubs/FakeGenerator.kt`](rag/src/main/kotlin/stubs/FakeGenerator.kt) so default stub runs ground their response in the supplied `Context:` block while explicit `sentence` overrides remain available for negative testing.

## Day 4 & Day 10: Unit Conversions + 30-Case Calculator Suite
- Added [`calc/UnitConverter.kt`](rag/src/main/kotlin/calc/UnitConverter.kt) supporting length (`mm`, `cm`, `m`, `km`), mass (`mg`, `g`, `kg`), volume (`ml`, `l`), time (`s`, `min`, `h`, `d`), and temperature (`°C`, `°F`, `K`), integrated into [`calc/ParserCalculator.kt`](rag/src/main/kotlin/calc/ParserCalculator.kt) and [`route/Router.kt`](rag/src/main/kotlin/route/Router.kt).
- Added a 30-case calculator acceptance test in [`CalculatorTest.kt`](rag/src/test/kotlin/CalculatorTest.kt) (arithmetic, powers, roots, percentages, brackets, and unit conversions).

## Days 7–8: Tunable Confidence Gate & Feature Freeze
- Added [`answer/ConfidenceGate.kt`](rag/src/main/kotlin/answer/ConfidenceGate.kt) with separate same-language and cross-lingual thresholds (`ConfidenceConfig.FROZEN_V1`):
  - `topK = 4`
  - `sameLanguageMinVectorScore = 0.25`
  - `sameLanguageMinKeywordScore = 0.10`
  - `crossLingualMinVectorScore = 0.20`
- Frozen Day 8 prompt template in [`answer/PromptBuilder.kt`](rag/src/main/kotlin/answer/PromptBuilder.kt) (`Qwen3` non-thinking template, `STOP_TOKENS = ["<|im_end|>", "<|endoftext|>"]`).

## Days 9–10: Guard Verification & Evaluation Reporting
- Updated [`eval/EvalRunner.kt`](rag/src/main/kotlin/eval/EvalRunner.kt) to report per-language outcome pass/fail counts (`by_language`) so Tamil and English quality are tracked separately.
- Added [`OutputGuardTest.kt`](rag/src/test/kotlin/OutputGuardTest.kt) covering output guard pass/fail, retry-once recovery, double-failure fallback, and confidence-gate thresholds.
