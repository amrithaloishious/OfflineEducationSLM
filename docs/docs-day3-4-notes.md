# RAG B, Days 3-4 notes

## Day 1-2 Verification Summary
- Verified all 32 Day 1-2 tests pass under Gradle (`AnswerServiceV0Test`, `AnswerServiceV1Test`, `CalculatorTest`, `PreprocessorTest`, `RouterTest`).
- Fixed `rag/build.gradle.kts` so any JDK 17+ (including JDK 21) can compile to JVM 17 target bytecode instead of requiring an exact JDK 17 toolchain binary.
- Added the agreed typed OOM error `contracts.GeneratorOutOfMemoryException` to `contracts/Contracts.kt` and `contracts/C3-C4.md`.
- Fixed two minor Day 1-2 edge cases: `Router.kt` now recognizes subtraction with negative RHS (`10 - -5`), and `FakeRetriever.kt` tokenizes Unicode words cleanly while filtering English stop words.

## What is new (Days 3-4)
| File | Job |
|---|---|
| `guard/InputGuard.kt` | Rule-based input guard: empty, too-long (`> 500` chars or `pre.truncated`), prompt injection, and unsafe content -> `Refused(reason)` without blocking valid biology, history, health, or Tamil schoolwork |
| `answer/ContextBudget.kt` | Calculates context chunk token budget from Inference's `promptTokensPerSec` and target prefill time |
| `answer/PromptBuilder.kt` | Adds `STOP_TOKENS` (`<|im_end|>`, `<|endoftext|>`) and `estimateOverheadTokens` alongside the Qwen3 non-thinking chat template |
| `answer/AnswerServiceV2.kt` | Full Day 3-4 pipeline: preprocess -> input guard -> router/calculator -> retriever -> Lite mode / Tamil Lite-mode -> generation with `CancellationException` propagation and `Fallback` on OOM/errors |
| `eval/GoldenSet.kt` | Zero-dependency JSONL parser for the C5 golden-set schema |
| `eval/EvalRunner.kt` | Runs `AnswerService` over golden questions, tracks events, retrieved chunk IDs, citations, answers, `expected_chunks` pass/fail, and outcome checks |
| `eval/EvalCli.kt` | Command-line runner (`gradle runEval`) logging model, quantisation, pack version, chunk size, commit, and lite mode |
| `src/test/kotlin/InputGuardTest.kt` | Happy/edge schoolwork (biology, health, history, Tamil) and unhappy (too-long, injection, unsafe) tests |
| `src/test/kotlin/AnswerServiceV2Test.kt` | Tests all `AnswerEvent` types, Lite mode, Tamil Lite-mode routing, OOM/generator/retriever fallbacks, `CancellationException` propagation, Qwen3 template, and `ContextBudget` |
| `src/test/kotlin/EvalCliTest.kt` | Tests JSONL parsing, `expected_chunks` & metadata logging, and Lite-mode evaluation |

## How to run
Inside `rag/`:
- Run all unit & integration tests: `gradle test`
- Run the minimal evaluation CLI: `gradle runEval`
  (or pass arguments: `gradle runEval --args="--golden ../eval/golden_rag_b_draft.jsonl --pack math10 --model Qwen3-0.6B --quant Q5_K_M --pack-version v1 --chunk-size 300"`)
