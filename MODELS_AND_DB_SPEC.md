# OfflineEducationSLM — Models & Database Specification

This file documents the exact **SLM model**, **Embedding model**, and **SQLite Knowledge Pack database** currently present in this workspace, verified directly against the downloaded files and `pack-builder/packs/textbook_pack.sqlite`.

---

## 1. Small Language Model (SLM)

| Property | Value |
| :--- | :--- |
| **Model** | **Qwen3-0.6B** (`unsloth/Qwen3-0.6B-GGUF`) |
| **Quantization** | `Q5_K_M` (5-bit K-quant medium) |
| **Local File** | `models/llm/qwen3-0.6b-q5.gguf` |
| **File Size** | **423.83 MiB** (`444,415,680` bytes) |
| **SHA-256** | `03c6e2127d155b89c21a512954010486b1e00e1a9eebdfad650d03b53ab4c74a` |
| **Runtime** | `llama.cpp` (Android NDK / CMake / JNI, `use_mmap = true`) |
| **Context Window** | `4096` tokens (configured in `app/src/main/assets/models.json`) |
| **Prompt Mode** | **Non-thinking mode** (`<think>\n\n</think>\n\n` in `chat_template`) to avoid hidden reasoning latency |
| **Target Device RAM** | **8 GB+ RAM** (`arm64-v8a`), kept warm in RAM alongside the embedder (~700–900 MB total RSS) |
| **Caching** | System-prompt Prefix KV-Cache (`llama_kv_cache_seq_rm` / `llama_state_seq_save_file`) + Exact/Semantic Answer Cache |

---

## 2. Embedding Model

| Property | Value |
| :--- | :--- |
| **Model** | **Granite Embedding 97M Multilingual R2** (`ibm-granite/granite-embedding-97m-multilingual-r2`) |
| **Format / Precision** | **ONNX int8** (`model_quint8_avx2.onnx`) |
| **Local Files** | `models/embedder/model_quint8_avx2.onnx`, `tokenizer.json`, `tokenizer_config.json`, `special_tokens_map.json`, `config.json` |
| **ONNX File Size** | **93.70 MiB** (`98,247,878` bytes) |
| **Tokenizer Size** | **24.13 MiB** (`25,301,672` bytes) |
| **ONNX SHA-256** | `a6022dd8220ea6f6595562a1328ee216f4a94faa55362f2f4747c80f1e78772e` |
| **Runtime** | **ONNX Runtime Mobile** (`onnxruntime-android`) + Hugging Face tokenizer via **DJL** |
| **Output Dimensions** | **384** floats (`float32`, `1536` bytes per vector) |
| **Required Settings** | **CLS pooling**, **L2-normalized** (`cosine similarity = dot product`), **no query prefix** |
| **Languages** | 200+ languages including **English**, **Tamil**, and **Hindi** |

> **ARM64 Note:** `model_quint8_avx2.onnx` is named for x86 AVX2; test it on your ARM64 phone first, and if needed re-quantize `onnx/model.onnx` for ARM64 QInt8/QUInt8.

---

## 3. Knowledge Pack Database (`textbook_pack.sqlite`)

| Property | Value |
| :--- | :--- |
| **Local File** | `pack-builder/packs/textbook_pack.sqlite` |
| **File Size** | **2.12 MiB** (`2,220,032` bytes) |
| **Pack ID** | `tn_std10_math_tamil_v1` (Class 10 Maths in English + Class 10 Tamil) |
| **Pack Version** | `1.0.0` (Schema v1) |
| **SHA-256** | `cfa6dac1145b91082df00a5569e519b83df707a25690dfe8843596c2e30f370e` |
| **Driver (Android / JVM)** | `androidx.sqlite` `BundledSQLiteDriver` (phone, FTS5 enabled) / `sqlite-jdbc` or Node `node:sqlite` (desktop) |

### Tables & Observed Row Counts
| Table | Rows | Purpose |
| :--- | :---: | :--- |
| `chunks` | **380** | Textbook sections (`chunk_id`, `chapter`, `section`, `heading_path`, `page`, `content_language` `'en'`/`'ta'`, `text`) |
| `chunks_fts` | **380** | **SQLite FTS5** virtual table (`text`, `heading_path`) for **BM25 keyword search** |
| `chunk_vec` | **380** | Dense vector BLOBs (`1536` bytes each = `384` `float32`s) loaded into memory (`BruteforceIndex`) for **cosine dot-product search** |
| `glossary` | **6** | Key terms (`term`, `language`, `meaning_en`, `chunk_id`) in English & Tamil |
| `meta` | **9** | Pack metadata (`pack_id`, `version`, `embedder_id`, `chunking_version`, `max_chunk_size=1000`, `chunk_overlap=150`, `unicode_normalization=NFC`, `schema_version=1`, `sha256`) |

> **Important Status Note:** In `meta`, `embedder_id` is currently `pending:granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)`. Before shipping on the phone, run the real Granite 97M R2 ONNX embedding pass over `chunks` to populate `chunk_vec` and update `embedder_id` (removing `pending:`) so the app's `embedder_id` check accepts the pack.

---

## 4. Combined Mobile Download Summary (≤ 700 MB Budget)

| Component | Size |
| :--- | ---: |
| `qwen3-0.6b-q5.gguf` (SLM) | **423.83 MiB** |
| `model_quint8_avx2.onnx` + `tokenizer.json` + configs (Embedder) | **117.84 MiB** |
| `textbook_pack.sqlite` (Knowledge Pack DB) | **2.12 MiB** |
| Android Release APK (`arm64-v8a`, estimated) | **~40.00 MiB** |
| **Total Mobile Footprint** | **~583.8 MiB (< 700 MB)** |
