# Pipeline Invariants (v3 Architecture)

Always follow these invariants when modifying pipeline, retrieval, math, or UI code:

1. **The SLM never writes final numbers.** Math numbers come from the exact solver.
2. **Rules and routing decide first.** The SLM is the last resort.
3. **Internal codes and IDs never appear in student-facing UI.** Show friendly text from string resources; restrict internal codes/IDs to the debug panel and `DebugTrace`.
4. **All thresholds and token budgets live in config.** Nothing hardcoded in logic (`PipelineConfig`).
5. **Every stage emits `DebugTrace` data** (including per-stage timings and serialisable JSON).
6. **Every module ships with unit tests.** Keep pipeline code pure Kotlin with zero Android imports.
