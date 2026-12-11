# RAG B: answering module (Days 1-4)

Folder map (matches the repo layout in the team guide):
- `rag/`        Kotlin JVM module (no Android imports). Run `gradle test` and `gradle runEval` inside it.
- `contracts/`  C3 (Generator) and C4 (Answer service) agreements
- `eval/`       Draft golden-set questions (JSONL)
- `docs-day2-notes.md`    Day 2 decisions and known limitations
- `docs-day3-4-notes.md`  Day 1-2 verification + Day 3-4 guard, Lite mode, and eval CLI notes

Source map (`rag/src/main/kotlin`):
| Package | File | Added |
|---|---|---|
| contracts | Contracts.kt | Day 1 (+ Day 3 OOM error) |
| stubs | FakeGenerator.kt, FakeRetriever.kt | Day 1 |
| answer | ContextBuilder.kt, PromptBuilder.kt, AnswerServiceV0.kt | Day 1 |
| text | ExpressionText.kt | Day 2 |
| preprocess | Preprocessor.kt | Day 2 |
| route | Router.kt | Day 2 |
| calc | Calculator.kt, ParserCalculator.kt | Day 2 |
| answer | AnswerServiceV1.kt (wraps V0) | Day 2 |
| guard | InputGuard.kt | Day 3 |
| answer | ContextBudget.kt, AnswerServiceV2.kt | Day 3-4 |
| eval | GoldenSet.kt, EvalRunner.kt, EvalCli.kt | Day 3 |

Use `AnswerServiceV2` as the entry point (with `InputGuard`, Lite mode, Tamil Lite-mode routing, OOM/error fallbacks, and safe cancellation).
