# SLM Integration Audit Report — Qwen3 Inference, Performance & Hallucination Investigation

**Date:** 2026-12-16  
**Scope:** Audit-only inspection of `OfflineEducationSLM` (no source code modified)  
**Target Models:** `Qwen3-0.6B` (`Q5_K_M` GGUF via `llama.cpp`) and `Granite 97M R2` (ONNX via ONNX Runtime Android + DJL Hugging Face Tokenizers)

---

## Executive Summary

An end-to-end code and data inspection of the repository confirms that the modular architecture (`:contracts`, `:rag`, `:adapter-sqlite`, `:adapter-vector`, `:adapter-embedder`, `:adapter-slm`, `:app`) and the bundled `textbook_pack.sqlite` (380 chunks with L2-normalized 384-d Granite embeddings) are in place, **but multiple critical discrepancies between the previously validated configuration and the integrated production wiring explain both the slow performance and the hallucinations**:

1. **Performance bottlenecks:**
   - `adapter-slm/src/main/cpp/CMakeLists.txt` and `adapter-slm/build.gradle.kts` do not enforce `CMAKE_BUILD_TYPE=Release` or ARMv8.2-a/dot-product CPU flags, and `third_party/llama.cpp` is absent/unpinned in the checkout (no `b13098` / `7b9a6d7ec` pin). Unoptimized Debug CMake builds of `llama.cpp` drop Snapdragon 778G+ (Nothing Phone 1) throughput from ~53.9 / 31.4 t/s down to ~1–4 t/s.
   - `LlamaCppGenerator.ensureLoaded()` lazy-loads the GGUF model on the **first user query** rather than preloading in the background, while `llama_android.cpp` clears the entire KV cache (`llama_memory_clear`) on every turn, re-prefilling the system prompt every time.
   - `ContextBudget.fromPromptSpeed(...)` exists in `:rag` but is **never called** by `AnswerServiceV2`, which hardcodes `contextTokenBudget = 600` (~4,000 chars of context) and calls `countTokens()` *before* `LlamaCppGenerator` is loaded (falling back to a `length / 4` estimate).
   - When `OutputGuard` rejects a response, `AnswerServiceV2` runs a full second generation (`maxOutputRetries = 1`), doubling latency.

2. **Hallucination & retrieval/grounding failures:**
   - **Silent Granite ONNX disablement:** `:adapter-embedder` bundles `tokenizer.json` in `src/main/assets/tokenizer.json`, yet `AppServices.hasOnnxEmbedderFiles` checks `filesDir/tokenizer.json` without copying it from assets. If only `model.onnx` is pushed to `filesDir`, `AppServices` silently falls back to `ZeroFallbackEmbedder` (all-zero vectors) and sets `minVectorScoreSameLang = 0f`—running FTS5-only retrieval.
   - **Stop-word `OR` FTS5 poisoning + ConfidenceGate bypass:** `FtsQuerySanitizer` joins *every* token (including `"what"`, `"is"`, `"the"`) with `OR`. Testing the bundled `textbook_pack.sqlite` confirms out-of-book queries like `"What is photosynthesis?"` match 4 Math chunks with BM25 scores up to `7.5589`. Worse, in `rag/gate.kt`, if top FTS5 hits fall outside the top-12 vector results (`vectorScore == null`), `gate.kt` **bypasses the vector threshold check** (`bestVectorScore == null`) and passes them as `HIGH`/`UNCERTAIN` confidence.
   - **Qwen3 sampling, `/no_think`, and Jinja template gaps:** `AnswerServiceV2` uses `temperature = 0.2f` (and `0.0f` on retry) and `maxGenTokens = 200` instead of `0.7` / `180`; `topP = 0.8` is dropped in `ContractGeneratorBridge` (defaulting to `0.9f`); `topK = 20` is completely missing from `GenerationParams` and `llama_android.cpp`; `/no_think` is absent; and `llama_android.cpp` does not use Jinja (`llama_chat_apply_template`).
   - **Premature streaming & weak `OutputGuard`:** `AnswerServiceV2` streams tokens directly to `ChatScreen` *before* `OutputGuard` validates them (concatenating failed + retry text on retry), while `OutputGuard` requires only `overlap >= 2 || ratio >= 0.05` and skips grounding overlap checks entirely for cross-script Tamil answers.
   - **Language mismatch:** `PromptBuilder` (`RULES_TA`) forces the 0.6B model to translate English passages and reply in Tamil when Tamil script is detected, conflicting with the validated English-response constraint.

---

## PHASE 1 — Existing Architecture & Production Execution Path

### 1. Repository & Module Structure

| Module / Directory | Role |
|---|---|
| `app` | Jetpack Compose Android UI (`MainActivity`, `ChatScreen`), asset pack copy (`PackLoader`), dependency wiring (`AppServices`), `assets/packs/textbook_pack.sqlite`, `assets/models.json` |
| `contracts` | Platform-agnostic interfaces (`AnswerService`, `Retriever`, `Embedder`, `Generator`, `PackStore`, `PackProvider`, `KeywordIndex`, `VectorIndex`, `Guard`, `LanguageProcessor`, `Tool`) |
| `rag` | Pure-JVM answering pipeline (`AnswerServiceV2`, `PromptBuilder`, `ContextBuilder`, `ContextBudget`, `ConfidenceGate`, `InputGuard`, `OutputGuard`), deterministic math (`Router`, `ParserCalculator`, `UnitConverter`, `MathTables`), hybrid retrieval (`HybridRetriever`, `RRF`, `gate.kt`), contract bridges (`AnswerServiceAdapters.kt`), and eval CLI (`EvalCli`, `EvalRunner`, `GoldenSet`) |
| `adapter-sqlite` | `BundledSQLiteDriver` (`androidx.sqlite:sqlite-bundled:2.5.0`) pack loader (`SqlitePackProvider`), `PackStore` (`SqlitePackStore`), and FTS5 BM25 search (`SqliteKeywordIndex`, `FtsQuerySanitizer`) |
| `adapter-vector` | In-memory L2 dot-product `VectorIndex` (`BruteforceIndex`) decoding little-endian `<f4` BLOBs from `chunk_vec` |
| `adapter-embedder` | Granite 97M R2 ONNX embedder (`OnnxEmbedder`, `TokenizerHelper`, `src/main/assets/tokenizer.json`) |
| `adapter-slm` | Qwen3 0.6B GGUF `Generator` (`LlamaCppGenerator`, `LlamaCppNative`, `Qwen3ChatTemplate`) + C++/JNI wrapper (`llama_android.cpp`, `CMakeLists.txt`) |
| `pack-builder` | Offline textbook extraction, cleaning, chunking, embedding (`build_sqlite_pack.mjs`, `embed_sqlite_pack.py`), Tamil glossary importer (`import_tamil_glossary.py`) |
| `Inference` | Handover configs, parity CSVs (`laptop_embedding.csv`, `phone_embedding.csv`), `tokenizer.json`, reference `GraniteOnnxTest.kt` / `MainActivity.kt`, and `Read_me.md` |
| `golden_set` & `eval` | Draft JSONL (`golden_rag_b_draft.jsonl`), 100 Math Q&As, 110 Tamil Q&As, and `eval/Logs.xlsx` |

### 2. Actual Production Execution Path

1. **Entry point:** `app/src/main/java/com/offlineeducationslm/MainActivity.kt` (`MainActivity.onCreate`) creates `AppServices(this)` and renders `ChatScreen(appServices)` (`app/src/main/java/com/offlineeducationslm/ChatScreen.kt`).
2. **Initialization (`LaunchedEffect` on `Dispatchers.IO`):** `ChatScreen.kt:74-89` calls `appServices.createAnswerService()` (`app/src/main/java/com/offlineeducationslm/AppServices.kt:48-92`), which:
   - Copies bundled `.sqlite` packs from `assets/packs/` via `PackLoader.ensurePackCopied()`.
   - Instantiates `OnnxEmbedder` if `filesDir/model.onnx` AND `filesDir/tokenizer.json` exist; otherwise `ZeroFallbackEmbedder`.
   - Instantiates `HybridRetriever` backed by `SqlitePackProvider` (or `StubRetriever` if no packs exist).
   - Instantiates `LlamaCppGenerator` if `filesDir/Qwen3-0.6B-Q5_K_M.gguf` exists; otherwise `MissingModelGenerator`.
   - Wraps `HybridRetriever` and `LlamaCppGenerator` in `ContractRetrieverBridge` and `ContractGeneratorBridge` (`rag/src/main/java/com/education/offlineslm/rag/AnswerServiceAdapters.kt`) and passes them into `AnswerServiceV2`.
3. **Per-query execution (`AnswerServiceV2.answer` on `Dispatchers.IO`):**
   `Preprocessor.process()` → `InputGuard.check()` → `Router.route()` (branches to `ParserCalculator` if arithmetic/conversion) → `ContractRetrieverBridge.search()` → `HybridRetriever.retrieve()` (`SqliteKeywordIndex` FTS5 + `OnnxEmbedder.embedQuery` + `BruteforceIndex.search` → `RRF.fuse` → `rag/gate.kt` `ConfidenceGate`) → `answer/ConfidenceGate.isConfident()` → `ContextBuilder.fit()` → `PromptBuilder.build()` / `buildRetry()` → `ContractGeneratorBridge.generate()` → `LlamaCppGenerator.generate()` → `LlamaCppNative.nativeGenerate()` (`llama_android.cpp`) → `OutputGuard.check()` → `AnswerEvent.Done` / `AnswerEvent.Fallback`.

*(Note: Two distinct `contracts` packages exist—`com.education.offlineslm.contracts.*` in `:contracts` and `contracts.*` in `:rag/src/main/kotlin/contracts/Contracts.kt`. `ChatScreen` and `AnswerServiceV2` consume `:rag`'s `contracts.*`, while adapters implement `:contracts` and are bridged via `AnswerServiceAdapters.kt`.)*

---

## PHASE 2 — Qwen3 Model Configuration Verification

| Parameter | Expected Configuration | Current Implementation | Status | Evidence |
|---|---|---|---|---|
| **Model** | Qwen3-0.6B | `Qwen3-0.6B-Q5_K_M.gguf` in `LlamaCppGenerator`; `app/src/main/assets/models.json` lists `"file": "qwen3-0.6b-q5.gguf"` (unused) | **Inconsistent / File missing in repo** | `LlamaCppGenerator.kt:125`, `AppServices.kt:45-46`, `models.json:4-5`. `*.gguf` is gitignored (`.gitignore:20`). |
| **Android quantization** | `Q5_K_M` | `Qwen3-0.6B-Q5_K_M.gguf` (`DEFAULT_MODEL_FILENAME`) | **Confirmed in code** (`models.json` filename mismatch) | `LlamaCppGenerator.kt:125` vs `models.json:5`. |
| **Inference engine** | `llama.cpp` | `llama.cpp` via JNI (`llama_android.cpp`, `CMakeLists.txt`) | **Implemented in code; source missing locally** | `adapter-slm/build.gradle.kts:24-31`, `CMakeLists.txt:8-15`. `third_party/` is gitignored and absent (`Test-Path third_party\llama.cpp` = `False`). |
| **llama.cpp version / Git commit** | `b13098` / `7b9a6d7ec` | **Not pinned or recorded** | **Missing** | `CMakeLists.txt:13` only has a generic `git clone` comment; no submodule, lockfile, or version check enforces `b13098` / `7b9a6d7ec`. |
| **Chat template** | Jinja | **Hardcoded ChatML string** in `PromptBuilder.kt`; duplicated in `Qwen3ChatTemplate.kt` (unused by `PromptBuilder` and `LlamaCppGenerator`) | **Missing / Incorrect** | `PromptBuilder.kt:39-46`, `Qwen3ChatTemplate.kt:11-25`, `models.json:7` (`"chat_template": ""`). `llama_android.cpp` never calls `llama_model_chat_template` / `llama_chat_apply_template`. |
| **Thinking mode** | Disabled | Empty `<think>\n\n</think>\n\n` injected at end of assistant prefix | **Partially / Fragilely Implemented** | `PromptBuilder.kt:44`, `Qwen3ChatTemplate.kt:23`. Relies on raw `<think>` tag prefill rather than Jinja + `/no_think`. |
| **Thinking suppression** | `/no_think` | **Not present anywhere** | **Missing** | Repo-wide search for `no_think` returned 0 matches. |
| **Temperature** | `0.7` | `0.2f` (initial) and `0.0f` (retry) | **Incorrect** | `AnswerServiceV2.kt:48,133`, `Contracts.kt:18` (despite `Generator.kt:20` defaulting to `0.7f`, overridden by `ContractGeneratorBridge.kt:54`). |
| **Top-P** | `0.8` | `0.9f` (hardcoded default in `:contracts/Generator.kt`, unreachable from `:rag`) | **Incorrect / Unwired** | `Contracts.kt:16-20` (`GenParams` has no `topP`), `ContractGeneratorBridge.kt:52-56`, `Generator.kt:21` (`topP = 0.9f`). |
| **Top-K** | `20` | **Completely missing** | **Missing** | Absent from `GenParams`, `GenerationParams`, `LlamaNativeBackend`, `LlamaCppNative`, and `llama_android.cpp:164-168` sampler chain. |
| **Max output tokens** | `180` | `200` | **Incorrect** | `AnswerServiceV2.kt:47` (`maxGenTokens = 200`), `Contracts.kt:17`. Enforced in `llama_android.cpp:181`. |
| **Response language** | English | English for English prompts; **Tamil (`RULES_TA`)** when Tamil script is detected | **Incorrect / Conflicting** | `PromptBuilder.kt:15-21,24-25`, `AnswerServiceV2.kt:98,127`, `tamilLiteModeOnly = false` at `AnswerServiceV2.kt:51`. |
| **Prompt consistency** | Consistent, non-duplicated | Template duplicated between `PromptBuilder.kt` and `Qwen3ChatTemplate.kt`; `PromptBuilder` puts `[chunkId]` inside context while instructing `"Do not write source IDs"` | **Inconsistent** | `PromptBuilder.kt:13,40` vs `Qwen3ChatTemplate.kt:7-25`. |

### Additional JNI Tracing Findings (`llama_android.cpp`)
- **Fixed RNG seed & sampler chain (`llama_android.cpp:164-167`):** Chains `top_p` before `temp` and ends with `llama_sampler_init_dist(LLAMA_DEFAULT_SEED)` (fixed seed, no `top_k`, no greedy sampler when `temp == 0.0f`).
- **Stop-token partial leak (`llama_android.cpp:188-197`):** `endsWithAny(generated, stopTokens)` is evaluated *after* earlier tokens of a multi-token stop sequence (e.g., `<|im_end|>`) have already been sent via `onToken`, leaking fragments into `ChatScreen`.
- **Silent native failure (`LlamaCppGenerator.kt:80-95`):** `nativeGenerate` returns `-1`, `-2`, or `-3` on tokenization or `llama_decode` errors, but `LlamaCppGenerator.generate` ignores the return value and closes the `Flow` with 0 tokens instead of throwing.
- **Modified UTF-8 risk (`llama_android.cpp:193`):** Calls `env->NewStringUTF(piece.c_str())` per token piece; incomplete multi-byte UTF-8 sequences split across BPE tokens can corrupt characters or abort JNI (`CheckJNI`).

---

## PHASE 3 — Model Loading, Memory & Inference Performance Investigation

### Model Lifecycle Audit
- **Lazy loading stalls first user message:** `AppServices.createAnswerService()` (`AppServices.kt:48-92`) only constructs `OnnxEmbedder` and `LlamaCppGenerator`. Native model initialization (`OnnxEmbedder.ensureSession()`, 27.1 MB `tokenizer.json` parse, and `LlamaCppGenerator.ensureLoaded()`) occurs lazily during the **first chat message** (`LlamaCppGenerator.kt:79`), while `ChatScreen.kt:243-246` only displays `"Searching textbook..."`.
- **Confirmed non-issues:**
  - `createAnswerService()` runs once inside `LaunchedEffect` on `Dispatchers.IO` (`ChatScreen.kt:74-89`), not on the main thread and not per message.
  - `LlamaCppGenerator` caches `nativeHandle` (`LlamaCppGenerator.kt:41`) and only unloads in `MainActivity.onDestroy()` (`MainActivity.kt:35-40`).
  - `PackLoader.ensurePackCopied` (`PackLoader.kt:32-51`) checks `dest.exists() && dest.length() > 0L`, avoiding repeated copies of `textbook_pack.sqlite`.
  - `OnnxEmbedder` and `TokenizerHelper` cache `OrtEnvironment`, `OrtSession`, and `HuggingFaceTokenizer`.

### Memory, Threading & Inference Bottlenecks vs. Historical Benchmarks

| Benchmark Source | Prompt Processing | Generation | Notes |
|---|---:|---:|---|
| Prompt: Android Q8_0 initial / later | 2.1 → 0.9 t/s | 2.7 → 0.6 t/s | Thermal throttling / scheduler drift (`eval/Logs.xlsx` `sheet3` rows 5–6) |
| Prompt: Android Q5_K_M baseline | 2.9 t/s | 3.8 t/s | `eval/Logs.xlsx` `sheet3` row 8 |
| `eval/Logs.xlsx` `sheet3` row 9 (Mobile Q5_K_M tuned: `-t 4 -tb 4 -c 2048`) | **53.9 t/s** | **31.4 t/s** | Post-optimization benchmark |

Why the current integrated app regresses toward the slow (~1–4 t/s) profile:

1. **No Release optimization or ARMv8.2-a/dotprod flags in CMake (`CMakeLists.txt`, `adapter-slm/build.gradle.kts`):**
   - `adapter-slm/build.gradle.kts:24-31` and `adapter-slm/src/main/cpp/CMakeLists.txt:18-24` do not set `CMAKE_BUILD_TYPE=Release` or ARM CPU architecture flags (`-march=armv8.2-a+dotprod+fp16` / `GGML_CPU_AARCH64`). Android debug builds compile `llama.cpp` / `ggml` unoptimized (`-O0`), causing ~10–20× slower prompt processing and generation.
2. **Full KV-cache wipe on every query (`llama_android.cpp:143`):**
   - `llama_memory_clear(llama_get_memory(instance->ctx), true)` discards the KV cache on every request, forcing full re-prefill of the static system prompt + Qwen3 tags every turn.
3. **`ContextBudget` ignored + pre-load `countTokens` inaccuracy (`AnswerServiceV2.kt:46,118`, `LlamaCppGenerator.kt:58-67`):**
   - `ContextBudget.fromPromptSpeed(...)` (`ContextBudget.kt:10-23`) is unused. `AnswerServiceV2.kt:46` hardcodes `contextTokenBudget = 600` (~4× the `minBudget = 150` intended for slow phones).
   - `ContextBuilder.fit()` calls `generator.countTokens()` *before* `generator.generate()` triggers `ensureLoaded()`. Because `nativeHandle == 0L`, `LlamaCppGenerator.countTokens` uses `(text.length + 3) / 4`, which miscounts dense/non-ASCII tokens and can admit ~750+ prompt tokens.
4. **CPU thread scheduling (`LlamaCppGenerator.kt:127-128`, `llama_android.cpp:72-73`):**
   - `DEFAULT_THREADS` sets `n_threads = 4`, `n_threads_batch = 4` (good count for Nothing Phone 1's 1×Prime + 3×Performance Kryo 670 cores), but no thread affinity/CPU mask or batch/ubatch tuning (`cparams.n_batch`, `cparams.n_ubatch`) is configured, allowing OS scheduling onto 1.8 GHz efficiency cores (matching the run-to-run degradation noted in `Logs.xlsx` rows 6 & 8).
5. **Sequential embedder init & double generation:**
   - First-query `OnnxEmbedder` loads `tokenizer.json` (27.1 MB) and runs CPU `OrtSession` with default `SessionOptions` (no `intraOpNumThreads`).
   - OutputGuard failure triggers a full second generation (`AnswerServiceV2.kt:125-174`).

---

## PHASE 4 — Granite Embedding Implementation Verification

| Component | Expected | Current Implementation | Status | Evidence |
|---|---|---|---|---|
| **Model** | Granite 97M R2 | `OnnxEmbedder` targets `model.onnx` (`ModernBertModel`, 384d, CLS) | **Implemented; binary absent from repo** | `OnnxEmbedder.kt:23-28`, `Inference/Granite/config.json:2-22`. |
| **Runtime** | ONNX Runtime Android | `com.microsoft.onnxruntime:onnxruntime-android:1.32.0` | **Confirmed** | `adapter-embedder/build.gradle.kts:29`. |
| **Tokenizer** | DJL Hugging Face Tokenizers | `ai.djl.huggingface:tokenizers:0.33.0` + `ai.djl.android:tokenizer-native:0.33.0` | **Confirmed** | `adapter-embedder/build.gradle.kts:30-31`, `TokenizerHelper.kt:3,43`. |
| **Tokenizer config & special tokens** | BOS/CLS `179934`, PAD `179935`, EOS/SEP `179938`, MASK `179955` | `adapter-embedder/src/main/assets/tokenizer.json` matches `Inference/Granite/tokenizer.json` (SHA-256 `d230784319cc...`). `TemplateProcessing` wraps inputs with `179934` (`<|startoftext|>`) and `179938` (`<|return|>`); pad ID is `179935`. **However**, `AppServices` never copies `tokenizer.json` from assets to `filesDir`! | **Tokenizer file valid; asset wiring broken** | `tokenizer.json` inspection, `AppServices.kt:41-43`, `Inference/Read_me.md:23`. |
| **Padding & attention mask** | Correct padding & mask | Encodes 1 string at a time (`OnnxEmbedder.kt:62-75`) passing `encoding.ids` and `encoding.attentionMask` with shape `[1, len]`. No explicit truncation guard below `max_length: 32768`. | **Confirmed (single-item)** | `OnnxEmbedder.kt:62-82`, `TokenizerHelper.kt:49-57`. |
| **CLS pooling** | CLS pooling | `output[0][0]` (`OnnxEmbedder.kt:88`) | **Confirmed** | Matches `GraniteOnnxTest.kt:79` and `embed_sqlite_pack.py:32`. |
| **L2 normalization & 384 dims** | L2 norm, 384 dims | `OnnxEmbedder.l2Normalize(clsEmbedding)` (`DEFAULT_DIMENSIONS = 384`, asserted) | **Confirmed** | `OnnxEmbedder.kt:89-92,113,118-126`. |
| **Doc vs Query preprocessing** | Identical pipeline | `embed_sqlite_pack.py:76` embeds `f"{heading_path}\n{text}"` (NFC); `HybridRetriever` embeds NFC query (`no_prefix`). Both use `tokenizer.json` + CLS + L2 norm. | **Confirmed parity** | `embed_sqlite_pack.py:22-37,76`, `HybridRetriever.kt:72,130`. |
| **Storage** | Expected CSV; actual SQLite BLOBs | Stored in `textbook_pack.sqlite` (`chunk_vec`, 380 rows × 1536-byte `<f4` BLOBs, all norm ≈ 1.0, `embedder_id = granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)`) loaded into `BruteforceIndex`. CSVs in `Inference/Granite/` are parity artifacts only. | **Migrated to SQLite + `BruteforceIndex`** | `SqlitePackProvider.kt:65-76`, `BruteforceIndex.kt:132-138`, SQLite inspection output. |
| **Cosine similarity & Top-4** | Cosine similarity, Top-4 | `BruteforceIndex.dotProduct()` sorted descending (`PriorityQueue` min-heap); `HybridRetriever` fetches top 12 (`candidateLimit = max(4*3, 12)`) and fuses top 4 (`topK = 4`). | **Confirmed** | `BruteforceIndex.kt:93-105`, `HybridRetriever.kt:68,78-83`. |

### Reusable Components & Parity Preservation Check
- **Proposed component names:**
  - `GraniteEmbedder`: **Does not exist** (implemented as `OnnxEmbedder` implementing `:contracts/Embedder`).
  - `VectorStore`: **Does not exist** (split across `:contracts/VectorIndex` + `BruteforceIndex` in `:adapter-vector` and `PackStore`/`SqlitePackProvider` in `:adapter-sqlite`).
  - `Retriever`: **Exists** in `:contracts` (implemented by `HybridRetriever`), plus a duplicate `contracts.Retriever` in `:rag`.
- **Parity preservation:** Mathematical logic in `OnnxEmbedder.kt` matches `GraniteOnnxTest.kt` and `embed_sqlite_pack.py`, **but** there is no automated test verifying `OnnxEmbedder` against `Inference/Granite/laptop_embedding.csv` or `phone_embedding.csv` (`OnnxEmbedderUnitTest.kt` only tests `l2Normalize` on synthetic floats), and `AppServices` silently disables `OnnxEmbedder` when `filesDir/tokenizer.json` is missing.

---

## PHASE 5 — Hallucination Investigation

Tracing `User query → Query embedding → Vector retrieval → Context construction → System prompt → Qwen3 inference → OutputGuard → ChatScreen`:

### A. Retrieval Quality
- **Top-4 sorting & duplicates:** `BruteforceIndex.search` sorts descending by dot product (`BruteforceIndex.kt:105`); `RRF.fuse` deduplicates per index (`seenInKeyword`, `seenInVector`) and sorts descending by `rrfScore`; `ContextBuilder.fit` deduplicates `distinctBy { it.chunkId }`.
- **Not reading outdated CSV:** Production reads `app/src/main/assets/packs/textbook_pack.sqlite` (SHA-256 matches `pack-builder/packs/textbook_pack.sqlite`, containing 380 non-zero normalized vectors, 112 `en` + 268 `ta` chunks).
- **Critical Retrieval Bugs Causing Irrelevant Context:**
  1. **Silent FTS5-only fallback (`AppServices.kt:41-43,58,69`):** When `filesDir/tokenizer.json` is absent, `ZeroFallbackEmbedder` returns zero vectors and `ConfidenceGateConfig` is overridden with `minVectorScoreSameLang = 0f, minVectorScoreCrossLang = 0f`.
  2. **Stop-word `OR` queries (`FtsQuerySanitizer.kt:15-28`):** Every word—including `"what"`, `"is"`, `"the"`, `"who"`, `"of"`—is joined with `OR`. Running the actual FTS5 query from `"What is photosynthesis?"` against `textbook_pack.sqlite` returns 4 Math chunks (`math10_c01_s02_p2` BM25 `7.5589`, `math10_c05_s21_p2` `7.5376`, `math10_c05_s14_p2` `7.2417`, `math10_c05_s05_p1` `6.9648`). Running `"Who won the 2011 cricket world cup?"` returns 4 Math chunks (`math10_c01_s01_p1` BM25 `8.4452`, `math10_cq_s02` `1.9064`, etc.).
  3. **Vector-score `null` gate bypass (`rag/gate.kt:73-86`):** `HybridRetriever` takes only the top `12` vector hits (`candidateLimit = 12`). If the top-4 RRF chunks came solely from FTS5 stop-word matches and were outside the top-12 vector hits, their `vectorScore` is `null`. `gate.kt:74` checks `if (bestVectorScore != null && bestVectorScore < minVectorThreshold)` and line 82 sets `isHighVector = bestVectorScore == null || ...`—**letting pure keyword stop-word hits pass as `HIGH`/`UNCERTAIN` with zero semantic validation!**
  4. **Ignored `UNCERTAIN` tier (`AnswerServiceAdapters.kt:25-40`):** `ContractRetrieverBridge` discards `ConfidenceLevel.UNCERTAIN` and `needsUserFeedback`, treating weak matches the same as `HIGH`.
  5. **Chunking noise (`build_sqlite_pack.mjs:154,306-331`):** PDF items are joined with single spaces (flattening math layouts/equations) and custom Q&As (`math10_cq`, `math10_ca`, `tamil10_cq`, `tamil10_ca`) are sliced at 1000 chars (`overlap = 150`), which can split questions from their answers or cut proofs mid-step.

### B. Context Construction
- Retrieved chunks *are* included in `PromptBuilder.buildWithRules` (`PromptBuilder.kt:40-44`) under `Context:` and separated from `Question:`.
- **Issues:**
  - `ContextBuilder.fit` (`ContextBuilder.kt:12`) unconditionally keeps the first chunk even if it exceeds `budget`, and relies on inaccurate pre-load `length / 4` token counting (`LlamaCppGenerator.kt:65`).
  - Chunk headers expose `[chunk_id]` (e.g., `[math10_c01_s01_p1]`) inside `Context:` while the system prompt simultaneously tells Qwen3 `"Do not write source IDs"`, confusing a 0.6B model.
  - Chunk `page` and `chapter` metadata are omitted unless embedded in `headingPath`.

### C. System Prompt (`PromptBuilder.kt:9-21`)
Current `RULES_EN`:
> `"You are a study helper for school students. Answer only from the context below. Use simple words for the student's grade. Answer in English. If the context does not contain the answer, say you cannot find it in the textbook. Do not write source IDs; the app adds them."`

**Problems:**
1. Lacks explicit rules against inventing facts, formulas, or document contents, and does not instruct the model to distinguish retrieved facts from general knowledge or stay concise.
2. Lacks `/no_think` and uses a hardcoded template instead of the GGUF Jinja template.
3. `RULES_TA` (`PromptBuilder.kt:15-21`) forces Qwen3-0.6B to translate English textbook chunks and answer strictly in Tamil (`தமிழில் மட்டுமே முழுமையாக பதிலளிக்கவும்`), which heavily increases hallucination risk on a 0.6B model and violates the English response requirement.

### D. Output Guard & Conversation History
- **Conversation history:** Single-turn only (`ChatScreen.kt:239` sends only the current `asked` string). **Old retrieved contexts and previous turns are NOT contaminating new queries.**
- **Premature streaming bug (`AnswerServiceV2.kt:140-174`, `ChatScreen.kt:254-260`):** `AnswerServiceV2` emits `AnswerEvent.Token` live *before* `OutputGuard` checks the response. If attempt 0 fails `OutputGuard` and attempt 1 passes, `ChatScreen` appends attempt 1's tokens onto attempt 0's ungrounded tokens in the same `tokenBuffer`!
- **Ineffective `OutputGuard` (`OutputGuard.kt:18-59`):**
  - Line 53 uses `&&` (`if (overlap < requiredOverlap && ratio < minOverlapRatio)`), so **any response with ≥ 2 overlapping words OR ≥ 5% overlap passes**, regardless of how much ungrounded/hallucinated content it contains.
  - Line 46-47 skips grounding overlap checks completely for cross-script Tamil (`!isCrossScriptTamil`).

---

## PHASE 6 — Detailed Findings, Prioritized Corrections & Modification Plan

### 1. Confirmed Correct
- **Android entry & lifecycle:** `MainActivity.kt` / `ChatScreen.kt` run initialization and queries on `Dispatchers.IO`, cache `AnswerService` across messages, copy SQLite packs once (`PackLoader.ensurePackCopied`), and release native handles in `onDestroy()`.
- **Granite ONNX math & tokenizer asset:** `OnnxEmbedder.kt` and `TokenizerHelper.kt` use `onnxruntime-android:1.32.0`, DJL `0.33.0`, exact `tokenizer.json` (SHA-256 `d230784319cc...`, special tokens `179934`/`179935`/`179938`/`179955`), CLS pooling (`output[0][0]`), L2 normalization, and 384 dimensions matching `embed_sqlite_pack.py`.
- **Vector index & RRF:** `BruteforceIndex.kt` decodes `<f4` BLOBs, computes dot-product cosine similarity, and returns top-K sorted descending; `RRF.kt` deduplicates and fuses keyword + vector ranks (`k = 60`).
- **Bundled textbook pack:** `app/src/main/assets/packs/textbook_pack.sqlite` matches `pack-builder/packs/textbook_pack.sqlite` (380 chunks, 380 FTS5 rows, 380 L2-normalized 384-d vectors, matching `embedder_id`).
- **Single-turn isolation:** `AnswerServiceV2` and `ChatScreen` do not leak prior turns or old retrieved chunks into subsequent prompts.

### 2. Missing Implementations
1. **Unpinned/missing `llama.cpp` (`b13098`, commit `7b9a6d7ec`) & Release/CPU CMake flags**
   - *File:* `adapter-slm/src/main/cpp/CMakeLists.txt` (lines 7–25), `adapter-slm/build.gradle.kts` (lines 24–31)
   - *Current:* Expects unpinned `third_party/llama.cpp`; no `CMAKE_BUILD_TYPE=Release`, no ARMv8.2-a/dotprod flags.
   - *Expected:* Pinned `llama.cpp` `b13098` (`7b9a6d7ec`) compiled in Release mode with ARM64 optimizations (`-O3`, `-march=armv8.2-a+dotprod+fp16` or equivalent `GGML_*` flags).
   - *Evidence:* `CMakeLists.txt:7-25`, `Test-Path third_party\llama.cpp` = `False`.
   - *Correction:* Pin `llama.cpp` at `7b9a6d7ec` (`b13098`) and configure Release + ARMv8.2 dotprod flags in `CMakeLists.txt` / `build.gradle.kts`.
2. **Jinja chat template & `/no_think` suppression**
   - *File:* `adapter-slm/src/main/cpp/llama_android.cpp`, `rag/src/main/kotlin/answer/PromptBuilder.kt` (lines 23–46), `adapter-slm/src/main/java/com/education/offlineslm/adapters/llm/Qwen3ChatTemplate.kt`
   - *Current:* Hardcodes `<|im_start|>...<think>\n\n</think>\n\n`; `/no_think` absent; no `llama_chat_apply_template` / Jinja call.
   - *Expected:* Use GGUF Jinja template (or native `llama_chat_apply_template`) with `/no_think` suppression consistently in one place.
   - *Evidence:* Repo search for `no_think` = 0 matches; `PromptBuilder.kt:41-45`; `models.json:7` (`"chat_template": ""`).
   - *Correction:* Apply GGUF chat template / Jinja in native or template layer and include `/no_think` per Qwen3 spec.
3. **Top-K (`20`) sampling parameter**
   - *File:* `contracts/.../Generator.kt`, `rag/src/main/kotlin/contracts/Contracts.kt`, `rag/.../AnswerServiceAdapters.kt`, `adapter-slm/.../LlamaCppNative.kt`, `adapter-slm/src/main/cpp/llama_android.cpp` (lines 164–168)
   - *Current:* Sampler chain has `top_p`, `temp`, `dist` only; `topK` does not exist in any Kotlin or JNI signature.
   - *Expected:* `top_k = 20` passed from config → `GenerationParams` → JNI → `llama_sampler_init_top_k(20)`.
   - *Evidence:* `llama_android.cpp:164-168`, `Generator.kt:18-23`.
   - *Correction:* Add `topK: Int = 20` to `GenParams`/`GenerationParams`, wire through `ContractGeneratorBridge` and JNI, and add `llama_sampler_init_top_k(topK)` before `top_p`/`temp`.
4. **Automatic asset copy for `tokenizer.json`**
   - *File:* `app/src/main/java/com/offlineeducationslm/AppServices.kt` (lines 41–59)
   - *Current:* Requires `tokenizer.json` to exist manually in `appContext.filesDir`, ignoring `adapter-embedder/src/main/assets/tokenizer.json` and `OnnxEmbedder.fromAssets`.
   - *Expected:* Copy `tokenizer.json` from APK assets into `filesDir` automatically if missing, so `OnnxEmbedder` activates whenever `model.onnx` is present.
   - *Evidence:* `AppServices.kt:41-43`, `Inference/Read_me.md:23`, `OnnxEmbedder.kt:132-146`.
   - *Correction:* Copy `tokenizer.json` from assets during `createAnswerService()` before checking `model.onnx`.
5. **Automated Granite parity test & named component verification**
   - *File:* `adapter-embedder/src/test/.../OnnxEmbedderUnitTest.kt`, `Inference/Granite/laptop_embedding.csv`, `Inference/Granite/phone_embedding.csv`
   - *Current:* Only `l2Normalize` is unit-tested; no parity test runs against CSVs; `GraniteEmbedder`/`VectorStore` were renamed to `OnnxEmbedder`/`BruteforceIndex`+`SqlitePackProvider`.
   - *Expected:* Automated JVM parity test verifying `OnnxEmbedder` output matches `laptop_embedding.csv` / `phone_embedding.csv` within `2.35e-7`.
   - *Evidence:* `OnnxEmbedderUnitTest.kt:1-26`.
   - *Correction:* Add a parity test (guarded by `assumeTrue` when `model.onnx` is present locally) against `phone_embedding.csv` / `laptop_embedding.csv`.

### 3. Incorrect Implementations
1. **Sampling parameters (`temperature`, `topP`, `maxGenTokens`) & `models.json` mismatch**
   - *Files:* `rag/src/main/kotlin/answer/AnswerServiceV2.kt` (lines 47–48, 133), `rag/src/main/kotlin/contracts/Contracts.kt` (lines 16–20), `rag/src/main/java/com/education/offlineslm/rag/AnswerServiceAdapters.kt` (lines 51–56), `contracts/.../Generator.kt` (lines 18–23), `app/src/main/assets/models.json`
   - *Current:* `maxGenTokens = 200`, `temperature = 0.2f` (retry `0.0f`), `topP` missing in `GenParams` so `Generator.kt` defaults to `0.9f`; `models.json` cites `qwen3-0.6b-q5.gguf` and `context_size: 4096` vs `LlamaCppGenerator`'s `Qwen3-0.6B-Q5_K_M.gguf` and `2048`.
   - *Expected:* `temperature = 0.7f`, `topP = 0.8f`, `topK = 20`, `maxGenTokens = 180`, aligned model filename/context size.
   - *Evidence:* `AnswerServiceV2.kt:47-48`, `ContractGeneratorBridge.kt:52-56`, `models.json:4-8`.
   - *Correction:* Expose `topP` & `topK` on `GenParams`, set `temperature = 0.7f`, `topP = 0.8f`, `topK = 20`, `maxTokens = 180`, and align `models.json` or remove stale config.
2. **Response language forced to Tamil on Tamil inputs**
   - *Files:* `rag/src/main/kotlin/answer/AnswerServiceV2.kt` (lines 51, 98, 127), `rag/src/main/kotlin/answer/PromptBuilder.kt` (lines 15–25)
   - *Current:* `replyInTamil = pre.isTamil` selects `RULES_TA`, instructing Qwen3-0.6B to translate English chunks and respond only in Tamil (`tamilLiteModeOnly = false`).
   - *Expected:* Response language **English** (`Response language: English`), or Lite mode passages for Tamil-only queries as originally specified in `10-Day MVP Plan` Decision #6.
   - *Evidence:* `PromptBuilder.kt:15-21`, `AnswerServiceV2.kt:98-127`, `10-Day MVP Plan` lines 101–107.
   - *Correction:* Default responses to English (or route Tamil-script queries to `tamilLiteModeOnly = true` if English explanation isn't desired).
3. **`rag/gate.kt` allows `vectorScore == null` chunks to pass**
   - *File:* `rag/src/main/java/com/education/offlineslm/rag/gate.kt` (lines 73–86)
   - *Current:* `if (bestVectorScore != null && bestVectorScore < minVectorThreshold)` and `isHighVector = bestVectorScore == null || ...` allow chunks with *no* vector score (outside top-12 vector results) to pass as `HIGH`/`UNCERTAIN`.
   - *Expected:* Chunks without a confident vector score should not pass as `HIGH`, and out-of-book keyword-only stop-word hits should fail `LOW`.
   - *Evidence:* `gate.kt:73-86` + FTS5 test showing `"What OR is OR photosynthesis"` scores `7.5589` in BM25.
   - *Correction:* Require `bestVectorScore != null && bestVectorScore >= minVectorThreshold` when an active embedder is present (or compute exact vector scores for all FTS5 candidates).
4. **JNI stop-token leakage, ignored return codes, fixed seed, & `NewStringUTF`**
   - *File:* `adapter-slm/src/main/cpp/llama_android.cpp` (lines 164–204), `adapter-slm/.../LlamaCppGenerator.kt` (lines 80–95)
   - *Current:* Fixed `LLAMA_DEFAULT_SEED`; partial stop-token pieces emitted before `endsWithAny`; `NewStringUTF` used for partial token bytes; native error codes (`-1/-2/-3`) silently ignored.
   - *Expected:* Random or configurable seed (with greedy sampler when `temp <= 0`), buffered UTF-8 / stop-token prefix holding before emit, and exceptions propagated on negative return codes.
   - *Evidence:* `llama_android.cpp:167,188-197`, `LlamaCppGenerator.kt:80-95`.
   - *Correction:* Buffer partial stop-token matches and incomplete UTF-8 sequences in `llama_android.cpp`, check return code in `LlamaCppGenerator.kt`, and use proper sampler ordering (`top_k` → `top_p` → `temp` → `dist(seed)`).

### 4. Performance Bottlenecks (Prioritized)
1. **Unoptimized CMake build (`-O0`) & unpinned `llama.cpp` (`CMakeLists.txt`, `adapter-slm/build.gradle.kts`):** Primary cause of 2.9 / 3.8 t/s (or 0.9 / 0.6 t/s) vs. tuned 53.9 / 31.4 t/s on Nothing Phone 1.
2. **Full KV cache wipe (`llama_android.cpp:143`):** `llama_memory_clear(..., true)` forces full system-prompt re-prefill on every query.
3. **Unused `ContextBudget` & oversized context (`AnswerServiceV2.kt:46,118`):** Hardcoded `600` chunk tokens + ~150 prompt tokens ≈ 750 prefill tokens per query; `ContextBudget.fromPromptSpeed` is never invoked, and `countTokens()` runs before model load using `length / 4`.
4. **First-query cold load (`AppServices.kt:48-92`, `LlamaCppGenerator.kt:39-56`, `OnnxEmbedder.kt:36-52`):** Both `OnnxEmbedder` (27.1 MB JSON tokenizer + ORT session) and `LlamaCppGenerator` (GGUF load) initialize lazily on the first user message instead of background preload after app launch.
5. **No thread pinning / batch tuning / ORT thread config (`LlamaCppGenerator.kt:127-128`, `llama_android.cpp:70-74`, `OnnxEmbedder.kt:48`):** `n_batch`/`n_ubatch` left at defaults; threads can migrate to LITTLE cores; `OrtSession` uses default options.
6. **Double generation on `OutputGuard` failure (`AnswerServiceV2.kt:125-174`):** Retrying generation doubles total latency whenever attempt 0 fails the guard.

### 5. Hallucination Causes (Prioritized)
1. **Silent fallback to `ZeroFallbackEmbedder` + `minVectorScore = 0f` (`AppServices.kt:41-43,58,69`):** Missing `filesDir/tokenizer.json` silently disables Granite embeddings, leaving FTS5-only retrieval.
2. **Stop-word `OR` queries in `FtsQuerySanitizer` (`FtsQuerySanitizer.kt:15-28`) + `vectorScore == null` bypass (`gate.kt:74,82`):** Out-of-book questions match random Math chunks on `"what"`, `"is"`, `"the"` (empirically verified BM25 `7.56–8.45` on `textbook_pack.sqlite`) and pass into the SLM.
3. **Weak `OutputGuard` + premature token streaming (`OutputGuard.kt:46-56`, `AnswerServiceV2.kt:140-174`, `ChatScreen.kt:255`):** `&&` instead of `||` lets 2-word overlap pass; cross-script Tamil bypasses grounding checks; failed attempt tokens stay concatenated in `ChatScreen` when retry succeeds.
4. **System prompt & Qwen3 configuration gaps (`PromptBuilder.kt:9-45`, `AnswerServiceV2.kt:47-48`, `llama_android.cpp:164-168`):** Missing `/no_think`, missing anti-fabrication/general-knowledge-separation rules, `RULES_TA` forcing a 0.6B model to translate into Tamil, `[chunkId]` shown in context despite `"Do not write source IDs"`, and `temp=0.2` / missing `top_k=20` / `top_p=0.9`.
5. **Discarded `UNCERTAIN` confidence signal (`AnswerServiceAdapters.kt:25-40`):** `ContractRetrieverBridge` drops `ConfidenceLevel.UNCERTAIN` and `needsUserFeedback`, hiding low-margin retrievals from `AnswerServiceV2` and `ChatScreen`.

### 6. Recommended Corrections (Prioritized by Impact)

1. **[P0 — Performance] Enforce Release + ARM64 dotprod CMake build & pin `llama.cpp` `b13098` (`7b9a6d7ec`):** Restores expected 30–50+ t/s on Snapdragon 778G+ (Nothing Phone 1).
2. **[P0 — Hallucination] Fix `AppServices` asset copying for `tokenizer.json` + remove stop words / fix `gate.kt` `null` vector bypass:** Prevents silent FTS5-only degradation and stops out-of-book queries from reaching Qwen3 with unrelated Math chunks.
3. **[P0 — Hallucination & Correctness] Fix Qwen3 sampling (`temp=0.7`, `top_p=0.8`, `top_k=20`, `max_tokens=180`), add `/no_think`, Jinja template support, and English system prompt:** Eliminates sampling/thinking-mode instability and grounds answers strictly in English.
4. **[P1 — Hallucination] Harden `OutputGuard` & fix premature streaming concatenation:** Require `overlap >= minOverlapTokens && ratio >= minOverlapRatio`, buffer or reset UI state on retry so failed attempts never concatenate with retry output, and surface `ConfidenceLevel.UNCERTAIN` to the UI.
5. **[P1 — Performance] Background model preload + KV-cache prefix reuse + `ContextBudget` wiring:** Preload `OnnxEmbedder` and `LlamaCppGenerator` off the UI thread on startup, reuse system-prompt KV prefix instead of wiping all memory, and compute token budget with real `countTokens` after load.
6. **[P2 — Quality & Maintainability] Consolidate duplicate `contracts`/`ConfidenceGate`/`Qwen3ChatTemplate`, add Granite parity test, and fix JNI UTF-8 / stop-token buffering.**

### 7. File-by-File Modification Plan

| File | Function / Symbol | Planned Change |
|---|---|---|
| `adapter-slm/build.gradle.kts` & `adapter-slm/src/main/cpp/CMakeLists.txt` | `externalNativeBuild`, target flags | Add Release optimization flags (`-O3`, `-march=armv8.2-a+dotprod+fp16` for `arm64-v8a`), pin/verify `third_party/llama.cpp` at `b13098` (`7b9a6d7ec`), and tune `GGML_OPENMP=OFF` / CPU backend options. |
| `adapter-slm/src/main/cpp/llama_android.cpp` | `nativeLoadModel`, `nativeGenerate` | Add `jint topK` parameter and `llama_sampler_init_top_k(topK)`; support Jinja / `llama_chat_apply_template`; handle `temp <= 0` with greedy sampler and random seed for `temp > 0`; buffer stop-token prefix & UTF-8 boundaries before `onToken`; configure `n_batch`/`n_ubatch`; preserve static system-prompt KV prefix (`llama_memory_seq_rm` from prefix end instead of full wipe). |
| `adapter-slm/.../LlamaCppNative.kt` & `LlamaCppGenerator.kt` | `generate`, `countTokens`, `ensureLoaded` | Add `topK` to JNI signature; throw on negative `nativeGenerate` return codes; align `DEFAULT_THREADS` / preload helper. |
| `contracts/.../Generator.kt` & `rag/.../Contracts.kt` | `GenerationParams`, `GenParams` | Add `topK: Int = 20` and `topP: Float = 0.8f`; align `maxTokens = 180` and `temperature = 0.7f`. |
| `rag/.../AnswerServiceAdapters.kt` | `ContractGeneratorBridge`, `ContractRetrieverBridge` | Forward `topP` and `topK`; preserve `ConfidenceLevel` / `needsUserFeedback` / `failureReason` instead of collapsing to `List<ScoredChunk>`. |
| `app/.../AppServices.kt` | `createAnswerService`, `preload` | Copy `tokenizer.json` from APK assets (`OnnxEmbedder` assets) to `filesDir` automatically; preload embedder & SLM asynchronously on `Dispatchers.IO`; align `models.json` or remove stale config; do not set `minVectorScore = 0f` silently without explicit indicator. |
| `adapter-sqlite/.../FtsQuerySanitizer.kt` | `toMatchExpression` | Filter English/Tamil stop words before building `OR` FTS5 queries (falling back cleanly if all tokens are stop words) and sanitize embedded operators. |
| `rag/.../gate.kt` | `ConfidenceGate.evaluate` | Reject or require vector similarity scoring for all fused candidates (do not treat `bestVectorScore == null` as passing `HIGH`); tune thresholds empirically against `golden_set` after `OnnxEmbedder` parity verification. |
| `rag/.../PromptBuilder.kt` & `AnswerServiceV2.kt` | `build`, `buildRetry`, `answer` | Include `/no_think`, strengthen English-only grounded system prompt (explicit anti-fabrication, conciseness, general-knowledge separation), remove `[chunkId]` markers from prompt body, set `maxGenTokens = 180`, `temperature = 0.7f`, wire `ContextBudget.fromPromptSpeed`, and avoid emitting unvalidated attempt-0 tokens permanently if retrying. |
| `rag/.../OutputGuard.kt` | `check` | Change line 53 `&&` to `||` so both minimum overlap count and ratio must hold; avoid skipping grounding silently. |
| `app/.../ChatScreen.kt` | `ChatScreen` collection loop | Show `"Loading offline models..."` during startup preload; reset `tokenBuffer` on retry or display `UNCERTAIN` user-feedback banner when triggered. |
| `adapter-embedder/.../OnnxEmbedderUnitTest.kt` | New parity test | Add unit/instrumentation parity test comparing `OnnxEmbedder` output on `"What is photosynthesis?"` against `Inference/Granite/phone_embedding.csv` / `laptop_embedding.csv`. |

---

*Awaiting your approval before making any code changes.*
