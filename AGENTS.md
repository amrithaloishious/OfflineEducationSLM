# AGENTS.md — OfflineEducationSLM Invariants

These invariants apply to all future changes in this repository, especially the v3 pipeline (`docs/architecture/Ed_SLM_Pipeline_v3_Routes.json`).

1. **The SLM never writes final numbers.** Math numbers always come from the exact deterministic solver and pass verification.
2. **Rules and routing decide first.** The SLM is the last resort (only used where it helps: word-problem setup or English concept explanation after retrieval gate pass).
3. **Internal codes and IDs never appear in student-facing UI.** Fallback codes (e.g., `WRONG_RESOURCE`, `NOT_COVERED`), chunk IDs, pack IDs, and internal error names belong only in the debug panel and debug trace.
4. **All thresholds and token budgets live in config.** Do not hardcode max lengths, gate thresholds, token budgets, or rule word lists inside pipeline logic — put them in `PipelineConfig`.
5. **Every stage emits `DebugTrace` data.** Record cleaned input, segments, script spans, intent, subject hints, resource-check result, route, fallback reason (internal code), and per-stage timings.
6. **Every module ships with unit tests.** Pipeline code lives in pure Kotlin/JVM modules with **no Android imports** so all logic is unit-testable on the JVM.

## Style & Architecture Rules
- Prefer simple, readable rules over clever ones. Every rule list is data, not code.
- Put all student-facing fallback/UI texts in Android string resources (`app/src/main/res/values/strings.xml`).
- Keep `AGENTS.md` and `.agent/rules/pipeline-invariants.md` in sync.
