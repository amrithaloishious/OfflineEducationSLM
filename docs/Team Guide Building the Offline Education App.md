# Team Guide: Building the Offline Education App (First-Time RAG Team)

Dec 9, 2026 · ​ Jagadish

## Overview

This guide shows five first-time builders how to split and sequence the work on an offline, RAG-powered study app, so every day ends with something that runs. A student picks a textbook pack, asks a question, and gets a short answer with a citation, with no internet.

Every question takes the same path: question → search the textbook pack → check the match is good enough → build a prompt → small model writes the answer → check the answer → show it with its source.

Ten days is tight for a team that has never built RAG. The plan protects you with Lite mode: if the small model is slow or wrong, the app still shows the best textbook passages. Get that working first (Day 4), then upgrade it.

How to use this guide: read the guide for your own role, then the contracts and shared evaluation sections, which belong to everyone.

## The five roles and who hands what to whom

Each role produces a file or an interface that the next role can use, which is what lets all five work at the same time. Evaluation is not a role: all five of you inspect it together.

Role    Owns    Hands to others    Needs from others

App    Screens, streaming text,    A working APK for    Answer events from

citation chips, pack    everyone to test    RAG B; pack files from

picker and loader, Lite    Data and Packs

mode screen, calculator\
card

Pack files (.sqlite)    The embedder file and

Data and\
Packs

Source choice, text

cleaning, chunking,    settings from Inference

embedding at build\
time, SQLite packs,\
validation

Role    Owns    Hands to others

Needs from others

Inference    Running the small model The Generator and

Model files; test packs

(llama.cpp) and the    Embedder

embedder (ONNX) on a    interfaces

phone and a laptop

Keyword search, vector    Ranked chunks with Packs; the Embedder

RAG A\
(retrieval)

search, rank fusion,    scores

confidence gate

Router, calculator,    One stream of    Chunks from RAG A;

RAG B\
(answering)

prompt building, guards, answer events    the Generator from

the answer service    Inference

Pairings keep nobody stuck alone:

App pairs with Inference on the embedder in Days 2-3, because the phone-side tokenizer and ONNX plumbing is Kotlin work.

RAG A and RAG B pair daily and share one pure-Kotlin module that also runs on a laptop.

Data and Packs pairs with a Tamil reader. Someone who reads Tamil must check the extracted text, because the pipeline cannot tell garbled Tamil from real Tamil.

## How the work flows: a fake slice first, then real parts

On Day 1 you build a fake version of the whole app, then replace one fake part with a real one each day. A stub is a fake part that returns hard-coded output in the agreed shape. Stubs let five people build at once and show integration problems on Day 2 instead of Day

9\.

1\. **Day 1 morning:** agree the contracts in the Contracts section and write each as a short file in a /contracts folder.

2\. **Day 1:** every role builds the stub for what it needs from others: a canned answer stream for the App, a canned generator for RAG B, a hand-made 50-chunk pack for RAG A.

3\. **Day 1 end:** one fake question travels through every box and shows a fake answer on a phone.

4\. **Every day after:** replace one stub with the real part, run the whole slice, and demo it on a phone before you stop.

5\. **If a real part fails:** keep its stub, ship Lite mode, and move on. Lite mode is the safety net, not a failure.

One rule makes this work: whatever was not demoed on a phone at the end of the day is not done.

## Role guide: Data and Packs

Your job is to turn two textbooks (Math in English, Tamil) into pack files the app can open: 3-4 chapters each, using text-based PDFs only, no OCR. Everyone downstream waits on your files, so the first small pack matters most.

**First two hours.** Extract one Tamil page with PyMuPDF and read it. Old Tamil PDFs often use legacy font encodings and come out garbled. If yours does, switch to a Unicode-text PDF or EPUB, or hand-clean about 30 pages. Check the licence for each source at the same time.

**Steps, in order**

1\. Extract the text page by page with headings, and save it as plain files you can read.

2\. Clean it: remove headers and footers, join broken lines, keep page numbers.

3\. Chunk by heading, one chunk per section, and keep the heading path. Make the maximum chunk size a parameter, because you will compare two sizes on Day 5.

4\. Give every chunk an ID such as math10\_c03\_s02 and a content\_language .

5\. Embed every chunk with Granite 97M R2, using the exact ONNX file the phone will use. Settings: CLS pooling, normalised vectors, no query prefix. Inference gives you the file, the tokenizer and the settings.

6\. Write the pack as one SQLite file (starter schema below).

7\. Validate: row counts match across tables, five hand-run keyword searches return sensible chunks, embedder\_id and a sha256 are recorded in meta .

Starter schema (a sketch; freeze the real one with RAG A and App on Day 1):

CREATE TABLE chunks(

chunk\_id TEXT PRIMARY KEY, chapter TEXT, section TEXT, heading\_path TEXT, page INTEGER, content\_language TEXT, text TEXT);

CREATE VIRTUAL TABLE chunks\_fts USING fts5(text, heading\_path, content\='chunks', content\_rowid\='rowid');

CREATE TABLE chunk\_vec(chunk\_id TEXT PRIMARY KEY, embedding BLOB); -- 384 floats

CREATE TABLE glossary(term TEXT, language TEXT, meaning\_en TEXT, chunk\_id TEXT);

CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT); -- pack\_id, version, embedder\_id, chunking\_version, schema\_version

INSERT INTO chunks\_fts(rowid, text, heading\_path) SELECT rowid, text, heading\_path FROM chunks;

**Handoffs.** A hand-built mini pack of about 50 chunks by the end of Day 1, a one-chapter Tamil pack by Day 2, the Math pack by Day 3, and the Tamil pack by Day 4.

**Common traps**

Embedding with different settings than the phone uses. Search then returns nonsense. Check with Inference's parity test on 20 sentences.

Forgetting to fill the keyword (FTS) table after loading chunks. Very long chunks, which make the app slow to start answering later.

Different Unicode normalisation in the builder and the app. Apply the same rule on both sides.

**Done when** the App opens your pack and lists its chunks, the keyword and vector tables agree, and embedder\_id and the checksum are recorded.

## Role guide: Inference

Your job is to run two models on the phone and on a laptop, each behind a simple interface: the small language model (Qwen3 0.6B, GGUF , llama.cpp) that writes answers, and the embedder (Granite 97M R2, int8 ONNX) that turns text into vectors. You carry the riskiest work in the project, so Day 1 is all spikes.

**Steps, in order**

1\. **Feel it on a laptop first.** Download the Qwen3 0.6B GGUF files (try Q4 and Q5), run llama-cli , and ask a few questions. You will use non-thinking mode.

2\. **Measure.** llama-bench reports prompt-processing speed ( -p ) and generation speed ( -n ) in tokens per second, and -d prefills the context first. Note that it excludes tokenisation and sampling time.

3\. **Run on a real phone.** Build llama.cpp for Android with the NDK and CMake, and load the model. Start from the Android example inside the llama.cpp repository (from memory, so check it exists in the current repo). Record speed and RAM on the lowestend phone.

4\. **Wrap it as the Generator interface:** stream tokens, cancel, max tokens, stop tokens, a countTokens method, and a typed out-of-memory error.

5\. **Build the embedder** with onnxruntime-android plus the Hugging Face tokenizer through DJL, which ships an Android native library. Run the int8 ONNX, apply CLS pooling, normalise the vector. The App role pairs with you here.

6\. **Parity check.** Embed 20 fixed sentences in Python and on the phone. Judge by whether the same top-4 chunks come back for test questions, not only by how close the vectors are.

7\. **Desktop versions.** The same embedder through ONNX Runtime Java, and the Generator as an HTTP client to llama-server , so RAG and evaluation run without a phone.

8\. **Lifecycle.** Load models lazily, free them when the app goes to the background, and copy model files from app assets to app storage on first run, because llama.cpp needs a real file path.

**Common traps**

A tokenizer that differs from the Python one. This is the most likely reason vectors look wrong.

The int8 ONNX file in the Granite repository is named for x86 ( avx2 ). Test it on an ARM phone or quantise it yourself.

A long prompt delays the first token, because the model must read all of it first. Measure prompt speed on Day 1 so RAG B can set a context budget.

Thinking mode spends tokens on reasoning nobody sees.

**If it fails:** use a GGUF embedder through llama.cpp (not verified for this model), drop to Q4, shorten the context, or make Lite mode the default.

**Done when** tokens stream on the lowest-end phone with speed and RAM recorded, embedder results match Python, and both models sit behind interfaces with desktop versions.

## Role guide: RAG A (retrieval)

Your job is to take a question and an open pack and return the best 3-4 chunks with scores, or say that nothing matches well enough. Build it as a pure Kotlin JVM module with no Android imports, so the same code runs on a laptop and on the phone.

**Learn first**

BM25 ranks chunks by shared keywords. FTS5 is the SQLite feature that does it. With normalised vectors, cosine similarity is just a dot product.

Reciprocal Rank Fusion (RRF) merges two ranked lists using ranks, not scores.

**Steps, in order**

1\. **Define the Retriever interface** with RAG B on Day 1, and build against the 50-chunk mini pack.

2\. **Keyword search with FTS5.** Android's built-in SQLite has not enabled FTS5, so use the bundled driver, androidx.sqlite BundledSQLiteDriver , which supports it. On the laptop use sqlite-jdbc (check that it includes FTS5). Quote each user term before sending it to MATCH , because punctuation can break the query syntax.

3\. **Tamil keyword test (Day 1).** Search a few Tamil words and check the hits make sense. If the default tokenizer splits words badly, try the trigram tokenizer, which needs SQLite 3.34 or newer and returns nothing for tokens shorter than three characters.

4\. **Vector search.** When a pack opens, load all vectors from chunk\_vec into memory. For a question vector, compute the dot product with each chunk vector and keep the top

N. A few thousand chunks is small work for a phone.

5\. **Fuse with RRF .** For each chunk, add up 1 / (k + rank) across the two lists. A common default for k is 60. Keep the top 4 to start.

6\. **Confidence gate.** Start with placeholder thresholds and tune them on Day 7 from the golden set, with separate values for same-language and cross-language questions. If nothing passes, RAG B shows the Lite mode fallback.

7\. **Return** each chunk with its ID, text, heading path and both scores.

**Common traps**

Adding raw keyword scores to raw vector scores. They are on different scales, which is why RRF uses ranks.

Tuning thresholds on the same questions you grade yourself on.

Search code that only works on Android. Keep the module testable on a laptop.

**Done when** 10 hand-written questions find the right chunk in the top 4 on the mini pack, on a laptop and then on a phone.

## Role guide: RAG B (answering)

Your job is to turn a question into a stream of events the app can show: Retrieving, Passages, Token, CalculatorResult, Done with citations, Fallback, or Refused. You sit between retrieval and the model, so you decide what the model sees and what the student is allowed to see.

**Steps, in order**

1\. **Pre-process.** Normalise Unicode and whitespace, trim very long input, and flag pasted non-English script.

2\. **Input guard (rules).** Off-topic, unsafe or too-long input returns Refused. Test it on valid edge questions (biology, history, health) so it does not block real schoolwork.

3\. **Router.** Send a question to the calculator only if it contains a parseable expression, such as digits with operators, or an explicit calculate or convert request with numbers. Everything else goes to retrieval. "What is a square root?" has the keyword but is a concept question.

4\. **Calculator.** Use a small expression-parsing library such as exp4j or write a short parser. Never evaluate the raw text as code. Show the expression and the result. Arithmetic, percentages, powers, roots and brackets are enough for the MVP.

5\. **Lite mode path.** After retrieval, emit Passages. If the confidence gate fails, or the generator fails or runs out of memory, emit Fallback with the passages.

6\. **Context builder.** Take the top chunks, attach each heading path and chunk ID, and trim to a token budget using the Generator's countTokens .

7\. **Prompt builder.** System rules: use the grade level, answer only from the context, answer in English, say so when the context lacks the answer. Then the context, then the question. Use the Qwen3 chat template in non-thinking mode.

8\. **Generate.** Call the Generator and pass its tokens through as Token events.

9\. **Output guard.** Check that the answer overlaps the chunks it was given. On failure, retry once with a stricter prompt, then fall back to Lite mode.

10\. **Cite.** Emit Done with citations taken from the chunks you supplied, not from text the model wrote.

**Common traps**

Asking a 0.6B model to write citation IDs itself. It will get the format wrong.

Long prompts, which delay the first token. Agree a context budget with Inference after their Day 1 speed test.

Sending word problems to the calculator. They need reading, and the model is weak at arithmetic, so mark them as known failures.

Testing the guards only on happy paths.

**Done when** a test with a stub Generator and real retrieval emits every event type, and with the real Generator every answer has a valid citation or becomes a Fallback.

## Role guide: App

Your job is an Android app (Kotlin, Jetpack Compose, arm64 only) that renders the answer events and never contains search or model logic. Early on you have lighter days, so you also pair with Inference on the phone-side embedder.

**Steps, in order**

1\. **Day 1:** a Compose shell with a fake answer service that streams canned text and one fake citation, so the whole team can see something on a phone.

2\. **Chat screen:** streaming text, a cancel button, and citation chips. Tapping a chip opens a source sheet with the chunk text. Check that Tamil renders correctly on your test phones.

3\. **Pack loader:** open the SQLite pack through the bundled driver, check the sha256, and compare embedder\_id in meta with the embedder on the phone. Refuse a pack that does not match. Add a pack picker (Tamil, Math).

4\. **Day 4:** connect the real answer service, starting with retrieval only: show the Passages event.

5\. **Lite mode:** a toggle and a fallback screen that shows the passages and a "not in your textbook" message.

6\. **Calculator card:** show the expression and the result.

7\. **Model files:** copy models from app assets to internal storage on first launch and verify the checksum, or push them with adb during development.

8\. **Lifecycle:** do model loading off the main thread, unload models in the background, and show Lite mode when the typed out-of-memory error arrives.

**Common traps**

Loading a model on the main thread, which freezes the screen.

Fonts that show Tamil as boxes on older phones.

Bundling large model files inside the APK without checking install size and firstlaunch time.

Ignoring cancellation, so a stopped answer keeps using the CPU.

**Done when** the demo runs in airplane mode on three phones: pick a pack, ask a question, see a cited answer or the Lite mode fallback, and see a calculator card for a calculation.

## Contracts between roles

A contract is a short written agreement about what one role gives another: the inputs, the outputs, and their shapes. Freeze all five by the end of Day 1, two lines each. After that a contract changes only by announcement, and consumers have until the next standup to object. Contracts are also what make parts swappable later: a new model or library only has to honour the same contract.

Producer\
Data and\
Packs\
Inference

Contract\
C1 Pack\
schema\
C2 Embedder

Consumer RAG A, App

Data and Packs (build time), RAG A (questions)

Inference

C3 Generator

RAG B

C4 Answer\
service

RAG B

App

C5 Golden-set\
format

Evaluation

Everyone

Interface sketches in Kotlin (agree exact names on Day 1):

Stub until the real one exists A hand-made 50-chunk pack

Query vectors precomputed by a Python script

A fake generator that streams a fixed sentence

A fake stream of canned events

10 hand-written questions

interface Embedder { fun embed(texts: List\<String\>): List\<FloatArray\> } // 384 floats, CLS pooling, normalised

interface Generator {

fun generate(prompt: String, params: GenParams): Flow\<String\> streams tokens, can cancel

//

fun countTokens(text: String): Int

}

interface Retriever { fun search(question: String, packId: String, k: Int): List\<ScoredChunk\> }

sealed interface AnswerEvent {

object Retrieving : AnswerEvent

data class Passages(val chunks: List\<ScoredChunk\>) : AnswerEvent data class Token(val text: String) : AnswerEvent

data class CalculatorResult(val expression: String, val result: String) : AnswerEvent

data class Done(val citations: List\<String\>) : AnswerEvent

data class Fallback(val reason: String, val passages: List\<ScoredChunk\>) : AnswerEvent

data class Refused(val reason: String) : AnswerEvent

}

interface AnswerService { fun answer(question: String, packId: String): Flow\<AnswerEvent\> }

One golden-set line (JSONL, one question per line):

{"id": "m-017", "question": "What is the HCF of 12 and 18?", "language": "en", "expected\_chunks": \["math10\_c01\_s03"\], "reference": "6", "type": "concept"}

Types to use: concept, calculation, out-of-book, unsafe.

## Shared evaluation

The golden set is the judge: a fixed list of questions with known answers that all five of you write, run and read. If it passes, the app works; if it fails, the table below tells you whose area to open first.

1\. **Days 1-2:** each person writes 12 questions, 60 in total (about 30 Math and 30 Tamil), mixing concept, calculation, out-of-book, unsafe, and valid-but-edgy questions.

2\. **Write answers before chunk IDs.** The Tamil pack does not exist yet, so write the question and reference answer first, and attach the expected chunk IDs once the packs are built.

3\. **Hold out 20 questions** that nobody tunes against. Use them only for the final check on Day 8.

4\. **Run it from a small command-line tool** that RAG A and RAG B provide: questions in, results out, on a laptop.

5\. **Every day, review 10 answers together for 15 minutes.** Ask three things: is the right chunk in the top 4, is the answer supported by it, and is the citation correct.

6\. **Log every run** with the model, quantisation, pack version, chunk size and commit, so numbers compare like with like.

When something fails, find the stage first:

Symptom    Look first at

Owner\
Data and Packs, RAG A\
RAG B, Inference

The right chunk is never    Chunking, keyword and vector

retrieved    search, thresholds

The right chunk is retrieved but    Prompt, context size, model

the answer is wrong

Not in the book, but the app    Confidence gate, output guard

RAG A, RAG B

answers anyway

A valid question is refused    Input guard rules

RAG B\
Data and Packs, App\
Inference, Data and Packs Inference, RAG B

Tamil text looks broken    Extraction and cleaning, fonts

Search results look random    Embedder settings, tokenizer\
match

The first token is slow    Context length, prompt speed,\
quantisation

Crash or freeze on the phone    Memory, model loading thread

Inference, App

With 60 questions, one miss moves a score by about 7 points, so read the counts, not only the percentages.

## Working rules and the cut order

Five rules keep a first-time team moving:

Hold a 10-minute standup every morning and a phone demo every evening, even if it is a stub.

Keep pull requests under half a day old, reviewed by someone outside that area, and merged by evening so Day N+1 builds on Day N.

If you are stuck for 45 minutes, ask a teammate. This number is a suggestion; the point is to ask early.

Add no new features after Day 8. One person says no to scope creep.

Use one repository with folders /app , /inference , /rag , /pack-builder , /eval and /contracts .

If you fall behind, cut in this order:

1\. Unit conversions in the calculator (keep arithmetic, percentages and powers).

2\. Glossary beyond the terms that failed retrieval.

3\. The output guard beyond the citation check.

4\. The Q4, Q5 and Q6 comparison (take Q5 and move on).

5\. Tamil generation: ship Tamil in Lite mode only and keep the model for Math.

6\. Pack size: reduce each pack to 2 chapters.

Never cut citations, the Lite mode fallback, the golden set, offline operation, or the embedder-ID check.

## Glossary

Term    What it means in this project

Chunk    One section of a textbook stored as one\
searchable unit

Embedding    A list of 384 numbers that represents the meaning of a text

Embedder    The model (Granite 97M R2) that produces\
embeddings

Cosine similarity    A score of how close two embeddings are; a dot product when vectors are normalised

BM25    A keyword-ranking method; FTS5 in SQLite uses it

Term    What it means in this project

FTS5    SQLite's built-in full-text search feature

Hybrid retrieval    Using keyword search and vector search together

RRF    Reciprocal Rank Fusion: merging two ranked lists by rank position

Confidence gate    The check that decides whether retrieved chunks are good enough to answer from

Token    A piece of text the model reads or writes, usually part of a word

Context window    How much text the model can read in one prompt

Prefill    The model reading the whole prompt before the first answer token appears

GGUF    The single-file model format llama.cpp loads

Quantisation (Q4, Q5) Storing model weights with fewer bits, making the

file smaller and slightly less accurate

ONNX    A model file format; ONNX Runtime runs it on the phone

Stub    A fake part that returns fixed output in the agreed shape

Lite mode    Showing the best textbook passages without a model-written answer

Golden set    The fixed list of questions with known answers used to grade the app

Embedder ID    A label stored in each pack so the app can refuse packs built with a different embedder

## Risks and unverified items

The biggest risk is the schedule: ten days is ambitious for a team that has never built RAG, which is why the cut order and Lite mode exist. These items are unverified, so each has a Day 1 test:

**Tamil text extraction.** Old font encodings may produce garbled text. Fallback: another source, or hand-cleaning about 30 pages.

**Tamil keyword search.** I have not verified how the default FTS5 tokenizer treats Tamil vowel signs. Test it, and try the trigram tokenizer if it misbehaves.

**Granite int8 ONNX on ARM phones.** The file is named for x86. Test on a real phone or quantise it yourself.

**GGUF embedder backup.** Whether this model converts and runs correctly in llama.cpp is unverified.

**Qwen3 0.6B on Tamil passages.** I found no benchmark for it. Lite mode and Englishonly answers limit the damage.

**First-token time on the lowest-end phone.** Unmeasured until the Day 1 speed test. **llama.cpp Android example.** Named from memory; confirm it exists in the current repository.
