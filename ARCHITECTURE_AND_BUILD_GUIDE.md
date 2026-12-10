# Offline Education SLM — Exact Architecture, Model Selection (≤ 700 MB) & Build Guide

This guide defines the **exact** architecture, model selection, hybrid RAG pipeline, caching, contracts, tools, and step-by-step build sequence for **OfflineEducationSLM** — targeting **8 GB+ RAM Android devices (`arm64-v8a`)** while keeping the **entire mobile download (APK + SLM + Embedder + Textbook Packs) strictly under 700 MB**.

---

## 1. ≤ 700 MB Total Mobile Size Budget (Target: 8 GB+ RAM Phones)

Everything installed/downloaded on the student's **8 GB+ RAM** Android phone (`arm64-v8a` only) fits within **~577–640 MB** (leaving headroom under the **700 MB** limit):

| Component | Exact Choice | Format / Quantization | Size on Phone |
| :--- | :--- | :--- | :--- |
| **SLM (Generator)** | **Qwen3 0.6B** *(non-thinking mode)* | GGUF `Q5_K_M` *(recommended for 8 GB+ RAM)* or `Q4_K_M` | **~460 MB** (`Q5_K_M`) / **~397 MB** (`Q4_K_M`) |
| **Embedder** | **Granite 97M R2** | int8 ONNX + Hugging Face `tokenizer.json` | **~110 MB** |
| **Android APK** | `:app` (`arm64-v8a` only, `llama.cpp` + `onnxruntime-android` + `BundledSQLiteDriver`) | Release APK | **~40 MB** |
| **Textbook Packs** | Math (English) + Tamil (3–4 chapters each) | `.sqlite` (compressed `.sqlite.zst` for download) | **~20–30 MB** |
| **TOTAL** | **Complete Offline App + Models + Packs** | — | **~640 MB** (`Q5_K_M`) / **~577 MB** (`Q4_K_M`) **< 700 MB** |

### 8 GB+ RAM Runtime Configuration
- **Warm Co-Residency:** With 8 GB+ RAM, keep **both** `Qwen3-0.6B` (`Q5_K_M`, ~460 MB) and `Granite 97M R2` (~110 MB) + KV cache + `chunk_vec` **warm in RAM simultaneously** (~700–900 MB total RSS), eliminating model reload latency between queries.
- **Full Context & Higher Precision:** Use `Q5_K_M` (higher accuracy than `Q4_K_M`) with the full **`context_size: 4096`** (`f16` / `q8_0` KV cache) and **4–6 big-core CPU threads** (`n_threads`).

### Why This Exact Model Pair?
1. **SLM — `Qwen3-0.6B` (GGUF, `Q4_K_M` / `Q5_K_M`, non-thinking mode):**
   - Fits comfortably inside the 700 MB total budget alongside the embedder and packs.
   - Already configured in [models.json](file:///c:/ds/slm%20prototype/OfflineEducationSLM/app/src/main/assets/models.json) (`qwen3-0.6b-q5.gguf`, `context_size: 4096`).
   - **Non-thinking mode is mandatory:** disables hidden `<think>...</think>` reasoning tokens so the student gets fast first-token latency and zero wasted context tokens.
   - **Accuracy comes from Hybrid RAG + Guards, not model size:** `PromptBuilder` feeds only the top 3–4 textbook chunks, `Output Guard` verifies answer-to-chunk overlap, and `Done` attaches citations directly from the retrieved chunk IDs (never trusting a 0.6B model to format citations itself).
2. **Embedder — `Granite 97M R2` (int8 ONNX, 384-dim):**
   - Lightweight (~110 MB), fast on ARM64, and produces **384-float** embeddings.
   - **Exact Settings (must match identically in `pack-builder` and `:adapter-embedder`):**
     - **Pooling:** `CLS` pooling
     - **Normalization:** L2-normalized vectors (`cosine similarity = dot product`)
     - **Prefix:** **No query prefix**

---

## 2. End-to-End Request Flow & Hybrid RAG Pipeline

Every user question follows one shared pipeline (`AnswerService`) parameterized by `packId`:

```mermaid
flowchart TD
    UI["UI (:app - Jetpack Compose)<br/>Chat · Streaming Text · Citation Chips · Source Sheet · Pack Picker · Lite Mode · Calculator Card"]
    UI -->|question + packId| PRE

    subgraph RAG_B["RAG B — Answering & Guards (:rag)"]
        PRE["1. Pre-process<br/>Unicode NFC · whitespace · trim · flag non-English script"]
        IG["2. Input Guard<br/>off-topic · unsafe · too long -> Refused"]
        RT{"3. Router<br/>parseable math / explicit calculate?"}
        CALC["Calculator Tool (exp4j / parser)<br/>Emit CalculatorResult(expr, result)"]
        PRE --> IG --> RT
        RT -->|math expression| CALC --> UI
    end

    subgraph RAG_A["RAG A — Hybrid Retrieval (:rag + :adapter-sqlite + :adapter-vector)"]
        FTS["4a. Keyword Search (BM25)<br/>SQLite FTS5 (BundledSQLiteDriver)<br/>Quoted terms -> MATCH"]
        VEC["4b. Vector Search<br/>Granite 97M R2 (ONNX int8, CLS, norm)<br/>Dot product vs chunk_vec"]
        RRF["4c. Reciprocal Rank Fusion (RRF)<br/>score = sum(1 / (60 + rank))<br/>Keep top 3-4 chunks"]
        GATE{"5. Confidence Gate<br/>Score >= threshold?<br/>(separate same-lang & cross-lang)"}
        FTS --> RRF
        VEC --> RRF
        RRF --> GATE
    end

    RT -->|knowledge question| FTS
    RT -->|knowledge question| VEC
    GATE -->|Emit Passages| UI

    FALLBACK["Lite Mode / Fallback<br/>Emit Fallback('Not in your textbook', passages)<br/>(No SLM generation)"]
    GATE -->|low score or Lite Mode| FALLBACK --> UI

    subgraph GEN["Generation & Output Guard (:rag + :adapter-llm)"]
        PB["6. Context & Prompt Builder<br/>Trim chunks to token budget (countTokens)<br/>Grade level + Qwen3 non-thinking template<br/>'Answer ONLY from context'"]
        SLM["7. SLM Generate (llama.cpp)<br/>Qwen3-0.6B GGUF (Q4_K_M / Q5_K_M)<br/>Stream Token events"]
        OG["8. Output Guard<br/>Answer overlaps supplied chunks?<br/>Retry once stricter -> else Fallback"]
        DONE["9. Cite & Done<br/>Emit Done(citations from supplied chunks)"]
        PB --> SLM --> OG --> DONE
    end

    GATE -->|OK| PB
    OG -->|fail after retry| FALLBACK
    DONE --> UI
```

### Why Hybrid RAG + RRF + Confidence Gate Gives Accurate Output
1. **Keyword Search (FTS5 BM25):** Catches exact textbook terms, chapter numbers, formulas, and Tamil/English vocabulary. All user terms are quoted before `MATCH` so punctuation never breaks FTS5 syntax. *(Test Tamil with default tokenizer vs `trigram` tokenizer in SQLite 3.34+).*
2. **Dense Vector Search (Granite 97M R2):** Catches conceptual/paraphrased questions even when exact keywords differ. Because vectors are L2-normalized, cosine similarity is a fast in-memory **dot product** over `chunk_vec`.
3. **Reciprocal Rank Fusion (`RRF.kt`):** Merges BM25 and Vector lists by **rank position** (`1 / (60 + rank)`), avoiding scale mismatch between BM25 and cosine scores. Keeps the **top 3–4 chunks**.
4. **Confidence Gate (`gate.kt`):** Uses tuned thresholds (separate for same-language vs cross-language queries). If the textbook does not cover the question, it **refuses to hallucinate** and shows **Lite Mode Fallback** (`"Not in your textbook"` + best passages).
5. **Output Guard (`guards.kt`):** Verifies the generated answer overlaps the supplied chunks; retries once with a stricter prompt on failure, otherwise falls back to Lite Mode. Citations in `Done` always come from the retrieved chunk IDs, never from model text.

---

## 3. Tools & Tech Stack

| Layer | Module | Exact Tools & Libraries |
| :--- | :--- | :--- |
| **App UI** | `:app` | Kotlin, Jetpack Compose, Material 3, `arm64-v8a` only, `minSdk 24`, `compileSdk 37`, AGP `9.5.3` |
| **SLM Runtime** | `:adapter-llm` | **llama.cpp** (Android NDK + CMake + JNI) for phone; `llama-server` HTTP client for desktop testing |
| **Embedder Runtime** | `:adapter-embedder` | **ONNX Runtime Mobile** (`onnxruntime-android`) + Hugging Face tokenizer via **DJL** (Android native lib); ONNX Runtime Java on desktop |
| **SQLite + FTS5** | `:adapter-sqlite` | **`androidx.sqlite` `BundledSQLiteDriver`** on Android (has FTS5 enabled, unlike stock Android SQLite); `sqlite-jdbc` (with FTS5) on laptop/JVM |
| **Vector Search** | `:adapter-vector` | Pure-Kotlin in-memory dot-product index (`BruteforceIndex.kt`) loaded from `chunk_vec` on pack open |
| **RAG & Calculator** | `:rag` | Pure Kotlin JVM module (no Android imports, runs on both laptop and phone); **`exp4j`** (or small recursive-descent parser) for calculator |
| **Pack Builder** | `pack-builder/` | Python (`PyMuPDF` / `fitz`, `numpy`, `onnxruntime`, `tokenizers`) + Node.js (`node:sqlite`, `pdfjs-dist`), `zstd` for compression |
| **Evaluation** | `eval/` | Small JVM CLI tool running JSONL **Golden Set** (60 questions: 30 Math, 30 Tamil; 20 held out) against `:rag` |

---

## 4. Exact Contracts Between Roles (`:contracts`)

Freeze these 5 contracts on Day 1:

| ID | Contract | Producer | Consumer | Stub Until Ready |
| :--- | :--- | :--- | :--- | :--- |
| **C1** | Pack schema (`.sqlite`) | Data & Packs | RAG A, App | Hand-made 50-chunk pack |
| **C2** | `Embedder` interface | Inference | Data & Packs (build), RAG A (query) | Precomputed query vectors from Python |
| **C3** | `Generator` interface | Inference | RAG B | Fake generator streaming a fixed sentence |
| **C4** | `AnswerService` & `AnswerEvent` | RAG B | App | Fake stream of canned events |
| **C5** | Golden-set JSONL format | Everyone | Evaluation | 10 hand-written questions |

### Kotlin Interfaces (`:contracts`)

```kotlin
// C2: Embedder (384 floats, CLS pooling, L2-normalised, no query prefix)
interface Embedder {
    fun embed(texts: List<String>): List<FloatArray>
}

// C3: Generator (streaming tokens, cancellable, token counter, typed OOM)
interface Generator {
    val maxContext: Int
    fun countTokens(text: String): Int
    fun generate(prompt: String, params: GenerationParams): Flow<Token>
}

// Retriever (RAG A -> RAG B)
interface Retriever {
    fun search(question: String, packId: String, k: Int = 4): List<ScoredChunk>
}

// C4: AnswerService & AnswerEvent (RAG B -> App)
sealed interface AnswerEvent {
    object Retrieving : AnswerEvent
    data class Passages(val chunks: List<ScoredChunk>) : AnswerEvent
    data class Token(val text: String) : AnswerEvent
    data class CalculatorResult(val expression: String, val result: String) : AnswerEvent
    data class Done(val citations: List<String>) : AnswerEvent
    data class Fallback(val reason: String, val passages: List<ScoredChunk>) : AnswerEvent
    data class Refused(val reason: String) : AnswerEvent
}

interface AnswerService {
    fun answer(question: String, packId: String): Flow<AnswerEvent>
}
```

### C1: SQLite Pack Schema (`pack-builder` & `:adapter-sqlite`)

```sql
CREATE TABLE chunks (
    chunk_id TEXT PRIMARY KEY,      -- e.g. math10_c03_s02
    chapter TEXT,
    section TEXT,
    heading_path TEXT,
    page INTEGER,
    content_language TEXT,          -- 'en' | 'ta'
    text TEXT
);

CREATE VIRTUAL TABLE chunks_fts USING fts5(
    text,
    heading_path,
    content='chunks',
    content_rowid='rowid'
);

CREATE TABLE chunk_vec (
    chunk_id TEXT PRIMARY KEY,
    embedding BLOB                  -- 384 float32s (1536 bytes)
);

CREATE TABLE glossary (
    term TEXT,
    language TEXT,
    meaning_en TEXT,
    chunk_id TEXT
);

CREATE TABLE meta (
    key TEXT PRIMARY KEY,           -- pack_id, version, embedder_id, chunking_version, schema_version, sha256
    value TEXT
);

-- Populate FTS5 index after inserting into chunks:
INSERT INTO chunks_fts(rowid, text, heading_path)
SELECT rowid, text, heading_path FROM chunks;
```

### C5: Golden-Set Format (`JSONL`)

```json
{"id": "m-017", "question": "What is the HCF of 12 and 18?", "language": "en", "expected_chunks": ["math10_c01_s03"], "reference": "6", "type": "concept"}
```
Types: `concept`, `calculation`, `out-of-book`, `unsafe`.

---

## 5. SLM & Hybrid RAG Caching Techniques (Fast TTFT, Warm 8 GB+ RAM, Zero Extra Download)

To keep **Qwen3-0.6B (`Q5_K_M`)** ultra-responsive on **8 GB+ RAM** ARM64 phones without exceeding the **700 MB** storage budget, apply a 4-layer caching strategy across `:adapter-llm`, `:adapter-embedder`, `:adapter-vector`, and `:rag`:

### Layer 1: SLM Prefix KV-Cache (`llama.cpp` in `:adapter-llm`)
- **What it caches:** The static **system prompt + Qwen3 non-thinking template prefix** (grade rules, `"answer only from context"`, formatting instructions).
- **How it works:**
  1. When `LlamaCppGenerator` loads the model, prefill the static system prompt **once** and pin its KV-cache token range (`0 until systemPrefixLen`).
  2. For each new question, clear only the dynamic KV entries from `systemPrefixLen` onward (`llama_kv_cache_seq_rm(ctx, 0, systemPrefixLen, -1)`), then evaluate only the retrieved chunks + user question.
  3. Optionally persist the system-prefix KV state to internal app storage (`llama_state_seq_save_file`, ~2–5 MB) so cold starts after background eviction skip system-prompt prefill.
- **Benefit:** Cuts prompt-processing time and **Time-To-First-Token (TTFT)** on every query.

### Layer 2: Exact + Semantic Answer Cache (`:rag` + local SQLite/LRU)
- **L2a — Exact Normalized Cache (In-Memory LRU, e.g., 100 entries):**
  - Key: `(packId, normalizedQuestion, packVersion, modelId)`
  - Hit returns cached answer + citations in `< 5 ms` without touching `OnnxEmbedder` or `llama.cpp`.
- **L2b — Semantic Query Cache (Cosine Similarity ≥ `0.95`):**
  - Reuses the **384-dim Granite 97M R2** query vector already computed during retrieval.
  - Compares against a small ring buffer / LRU of recent `(queryVector, answer, citations)` for the active `packId`.
  - If `dot(qVec, cachedVec) >= 0.95` (e.g., *"What is HCF of 12 and 18?"* vs *"Find the HCF of 12, 18"*), emits `Passages` + cached `Token`s + `Done(citations)` immediately — **skipping SLM generation completely**.
- **Invalidation:** Always key/invalidate entries by `pack_id`, `pack_version`, `embedder_id`, and `model_id` so stale answers are never served after a pack or model update.

### Layer 3: Retrieval & Embedding Caches (`:adapter-vector` & `:adapter-embedder`)
- **Chunk Vector Cache:** Load `chunk_vec` embeddings into memory **once when a textbook pack is opened** (`BruteforceIndex`), not on every query. Evict when switching packs.
- **Query Embedding LRU Cache:** Cache the last `~50` `(normalizedQuery -> FloatArray[384])` pairs so retries (e.g., `Output Guard` strict retry or user re-asking) do not re-run ONNX inference.

### Layer 4: Weight Memory-Mapping & Lifecycle Eviction (`:adapter-llm` & `:app`)
- **Zero-Copy `mmap` + Warm Co-Residency:** Open `Qwen3-0.6B` (`Q5_K_M`) with `use_mmap = true` in `llama.cpp` and keep both the SLM and `Granite 97M R2` loaded in RAM during active study sessions on 8 GB+ RAM devices (`~700–900 MB` RSS).
- **Lifecycle Eviction:** On `onStop` (background) or `onTrimMemory(TRIM_MEMORY_RUNNING_LOW)`, free the `llama.cpp` context and KV cache while keeping the lightweight L2 answer cache (`≤ 5 MB`) so returning to the app is instant, and fall back to **Lite Mode** automatically if `GenerationOutOfMemoryException` ever occurs.

---

## 6. Build Sequence & Verification Rules

1. **Day 1 — Vertical Fake Slice:** Freeze C1–C5 in `:contracts`, build stubs for every role, and demo one fake question traveling end-to-end on a real phone.
2. **Day 1 Spikes (Inference & Data):**
   - Measure `Qwen3-0.6B` (`Q4_K_M` & `Q5_K_M`, non-thinking) prompt speed (`-p`) and generation speed (`-n`) with `llama-bench` and on the lowest-end phone.
   - Verify Tamil PDF extraction with PyMuPDF (`build_pack.py`) with a Tamil reader (switch to Unicode PDF/EPUB or clean legacy encodings via `clean_tamil_text.mjs`).
   - Run **Embedder Parity Check:** embed 20 fixed sentences in Python and on the phone (`OnnxEmbedder`); verify top-4 retrieved chunks match.
3. **Days 2–4 — Lite Mode First:**
   - Replace stubs one per day: 50-chunk mini pack → 1-chapter Tamil pack → Math pack → full Tamil pack.
   - By **Day 4**, ship working **Lite Mode** on the phone (`Retrieving` → `Passages` + citations + Calculator).
4. **Days 5–7 — Real SLM + Tuning:**
   - Compare two max chunk sizes (`pack-builder` `--max-chunk-size`).
   - Wire `LlamaCppGenerator` (`Qwen3-0.6B` non-thinking) with agreed context budget + `Output Guard`.
   - Tune **Confidence Gate** thresholds on the 40 dev questions of the Golden Set (keep 20 held out for Day 8).
5. **Days 8–10 — Evaluation & Hardening:**
   - Freeze features after Day 8; run the 20 held-out Golden Set questions.
   - Test in **Airplane Mode** on 3 phones: model copy from assets (or `adb push`) with SHA-256 check, `embedder_id` mismatch refusal, background unload, and `GenerationOutOfMemoryException` → automatic Lite Mode fallback.
   - **Never cut:** citations, Lite Mode fallback, Golden Set, offline operation, or `embedder_id` verification.
