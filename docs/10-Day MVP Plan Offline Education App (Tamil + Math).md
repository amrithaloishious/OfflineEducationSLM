# 10-Day MVP Plan: Offline Education App (Tamil + Math)

Team of 5 · Android (Kotlin) · Two packs only · Offline after install

## 1. The goal in one paragraph

By Day 10, a student installs one APK, picks the **Tamil** or **Math** pack, asks a question, and gets a short cited answer, fully offline. Math questions that are pure calculation go to the calculator tool and show their working. Every other question goes through hybrid retrieval, then the SLM. If the SLM is slow, fails to load or produces something unsupported, the student still sees the best textbook passages (Lite mode). That fallback is the safety net for the whole plan: **by Day 4 we have a working retrieval-only app, and everything after that is an upgrade on a product that already works.**

## 2. Cut line: what is in and what is out

In the MVP    Cut for now

Android app (Kotlin, Compose), arm64 only    iOS, tablets layout work, accounts, sync

Two packs: Math (English medium) and    Full textbooks, Hindi, Korean, any third pack

Tamil, 3 to 4 chapters each

Hybrid retrieval: keyword (FTS5) plus    Reranker, multi-book search

vectors, fused with RRF

Router (rules) plus calculator tool    Symbolic algebra, equation solving, graphs

Confidence gate, citations, "view source    Fast path from stored Q and A pairs

passage", Lite mode fallback

Input guard and output guard (simple rules)    Embedder-based per-sentence support check (only if time remains)

Small glossary for Tamil (about 100 terms)    Large Q and A generation, full glossaries

Side-loaded packs with checksum and    CDN, signing, Play Asset Delivery, in-app

embedder-ID check    downloads over the network

In the MVP    Cut for now

60-question golden set and a desktop    Broad public benchmark runs (do these

evaluation runner    after the MVP)

## 3. Decisions already made for you

These are the choices that keep complexity down. Challenge them on Day 1 only if you have a concrete reason; otherwise treat them as settled.

Decision    Why

\#

Use **text-based PDFs only;** no OCR. Pick    OCR for Tamil is the single biggest

1

3 to 4 chapters per book.    schedule risk. Chapters are enough to prove the pipeline.

**Check Tamil extraction in the first two**    Everything downstream depends on

2

**hours.** Many Tamil PDFs extract as    clean Tamil text.

garbled text because of legacy font\
encoding. If it is garbled, use an\
alternative source (Unicode-text PDF,\
EPUB, or a cleaned page range) or type\
and clean about 30 pages by hand.

Vector search in the MVP is **brute-force**\
**cosine over embeddings stored as**\
**BLOBs,** behind the Retriever interface.\
Keep sqlite-vec as a later swap.

A pack of a few thousand chunks searches in milliseconds, and it avoids the fiddly work of loading SQLite extensions on Android. The decoupled design makes the swap a one-file change.

3

**Day 1 spike: is FTS5 available** in the\
phones' system SQLite? If not, bundle a\
SQLite library that includes it. Also test\
Tamil tokenisation (vowel signs can split\
words). If the default tokenizer\
misbehaves, try the trigram tokenizer.

Keyword search for Tamil must be verified, not assumed.

4

Embedder: Granite 97M R2, int8 ONNX\
on ONNX Runtime Mobile. Backup:\
GGUF through llama.cpp.

Matches your diagram; one runtime fewer to fight if ONNX works.

5

Decision    Why

\#

SLM: Qwen3 0.6B, Q5 GGUF , non-    Smallest model that fits the lightweight

6

thinking template, answers in **English,**    goal. Answering in English avoids asking

Tamil passages shown as the source.    a 0.6B model to write Tamil.

Compare Q4 and Q6 on Day 5 only.

Router is **rules, not a model:** digits plus    Fast, testable, no extra model.

7

operators, or words like calculate,\
percent, square root, convert.

Calculator covers arithmetic,    Enough to test routing and the math tool;

8

percentages, powers and roots, brackets, no algebra.\
and simple unit conversions. It shows the

expression and the result.

Guards are **rule-based.** Output guard:

Cheap, explainable, good enough for the

9

citation present, and the answer overlaps MVP.\
the cited chunks. Fail: retry once, then

fall back.

Packs are **side-loaded** (app assets or\
adb) with a sha256 and embedder-ID\
check.

Skips the entire distribution stack for now.

10

**Known quality risk to watch from Day 6:** a 0.6B model reading Tamil passages may produce weak answers. That is why Lite mode is a first-class feature, and why Role 5 measures answer quality on Tamil separately from Math.

## 4. Roles

Same five roles as before, with scopes cut for 10 days. Assign a name to each now.

Role    Owns

\#

**Android App**    Compose UI, chat and streaming, citation chips, source sheet, pack loader and picker, Lite mode UI, calculator result card, APK

1

**Inference**

llama.cpp on Android, ONNX embedder, generator API, model loading and memory, quantisation choice, device performance

2

Role    Owns

\#

**RAG and Tools**    Pre-processing, router, calculator, FTS5 and vector search, RRF , confidence gate, context and prompt builders, guards, fallback, C4 service, desktop build of the pipeline

3

**Data and Packs**

Source choice and licence, parsing and cleaning, chunker, embedding at build time, SQLite pack builder, glossary, validation, manifest

4

**Eval and Product** Golden set, acceptance gates, evaluation runner,

5

guard test cases, Tamil review, scope control, daily demo, pilot, release report

**Cover plan:** Role 1 and Role 2 back each other up on the app and JNI layer; Role 3 and Role 5 on guards and tests; Role 4 and Role 5 on pack checks and golden-set quality.

## 5. Contracts to freeze by end of Day 1

Write each as a short file in /contracts . Two lines each is enough.

**C1 Pack schema:** tables chunks , chunks\_fts , chunk\_vec (plain table with an embedding BLOB, 384 floats), glossary , meta (pack\_id, version, embedder\_id, chunking\_version, schema\_version). qa\_pairs exists but stays empty.

**C2 Embedder:** embed(texts) -\> float\[384\]\[\] , CLS pooling, normalised, no query prefix, same settings on server and phone. Compatibility key: embedder\_id .

**C3 Generator:** generate(prompt, params) -\> Flow\<Token\> , cancel, max tokens, stop tokens, typed out-of-memory error.

**C4 Answer service:** answer(question, packId) -\> Flow\<AnswerEvent\> with events Retrieving , Passages , Token , CalculatorResult , Done(citations) , Fallback(reason, passages) , Refused(reason) . The UI only renders events.

**C5 Golden-set format:** JSONL with question, language, expected chunk IDs, reference answer, type (concept, calculation, out-of-book, unsafe).

Role 3 builds the pipeline as a **JVM module** that runs on a laptop and on Android, so Role 5 can evaluate without a phone.

## 6. Day-by-day plan

Each cell is the main deliverable for that day. "Gate" lines are the checks the whole team agrees on at the end of the day.

Role 1: App

Role 2: Inference

Role 3: RAG and    Role 4: Data and Role 5: Eval and

Day

Tools    Packs    Product

Repo, modules,\
Compose shell,\
fake answer()\
stream

Build llama.cpp for

FTS5 and Tamil    Pick two    Freeze scope and

**1**

Android; load Qwen3 tokenisation    sources, licence contracts, list

on a real phone,\
record tokens per\
second and RAM;\
ONNX embedder

spike on laptop    check, Tamil    three test phones

and phone; start    extraction    and minSdk,

Retriever with    check, **hand-**    golden set

BM25    **built mini pack**    skeleton

spike    **(about 50 chunks) in C1 schema by evening**

Chat screen,\
streaming text,\
citation chips,\
source sheet\
(still fake data)

Embedder running    Vector search    Chunker

Golden set: first

**2**

on phone; vector    (brute force),    (heading-based, 30 questions (15

Math, 15 Tamil)

parity test on 20    RRF fusion,    size as a

fixed sentences    retrieval from the parameter),

against server    mini pack on    embed script,

vectors    laptop    Math pack first build

Generator API (C3)    Context builder,    **Math pack v1** (3 Evaluation

Pack loader:\
open SQLite,\
sha256 and\
embedder-ID

**3**

with streaming and    prompt builder,    to 4 chapters),    runner: JSONL in,

cancel; tokenizer and confidence gate    build report    results out,

batching stable    (placeholder    scoring script

check, pack    thresholds), C4

picker    with stub\
generator

**Tamil pack v1,** glossary draft (about 100 terms)

Wire to the real\
C4; show\
retrieved\
passages

Memory    Router and

Golden set to 60 questions; baseline: keyword-only versus hybrid

**4**

measurements; stop calculator with\
tokens; typed out-of- 30 test cases;\
memory error

Lite mode path

**Gate Day 4:**\
**retrieval-only**\
**app works on a**\
**phone for both**\
**packs, offline.**

Role 1: App

Role 2: Inference

Role 3: RAG and    Role 4: Data and Role 5: Eval and

Day

Tools    Packs    Product

Lite mode toggle Compare Q4, Q5 and Plug in the real    Validation script Quick quality

**5**

generator; input    (row counts,    check of 15

and fallback\
screen; Tamil\
font check

Q6 for speed and\
RAM; pick two

guard v1    keyword and    prompts per

candidates    vector index    quantisation;

agree,    guard test cases

embedder ID);    (off-topic, unsafe,

build two chunk valid edge) sizes for the A/B

test

Model lifecycle (lazy Output guard    Rebuild both    Full golden-set

Streaming\
tokens, cancel\
button,\
background

**6**

load, free in    (citation plus    packs with the    run; manual

background); fix top overlap), retry    chunk size that    rating of 30

performance issues    once, fallback;    won; fix parse    answers (citation

unload of    **first full-pipeline** issues found by    correct,

models    **run**    Role 5    supported, readable); Tamil fluent reviewer checks Tamil outputs

**Gate Day 6: first**\
**full cited answer**\
**on a phone,**\
**offline.**

Calculator result Heat and battery test Tune top-k and

Final pack    Tuning report:

**7**

card; refusal and over a 10-minute    confidence

rebuild; add    chunk size, k,

session; final    thresholds

glossary entries thresholds;

error states

quantisation    (same-language

that failed    update golden

recommendation    and cross-lingual retrieval    set with real

separately)    failures

Polish; test on\
three phones;\
check APK size

Freeze model files    **Feature freeze.**    **Packs v1.0**    Dry run of the

**8**

and settings; help    Freeze    **frozen;** manifest release checklist;

Role 1 with device    thresholds and    and checksums    write the demo

bugs    prompt; fix bugs    script

only

Bug fixes from\
pilot; release\
candidate APK

Device bugs;    Bug fixes; guard    Hotfix packs    Pilot with 3 to 5

**9**

performance    false-positive    only if a blocker students or

hotfixes    fixes    is found    teachers (30 minutes each); collect issues, triage by severity

Role 1: App

Role 2: Inference    Role 3: RAG and    Role 4: Data and Role 5: Eval and

Day

Tools    Packs    Product

Final APK with

Support    Support    Support; deliver Release report

**10**

packs and    final packs    with numbers;

models    demo; list of post- MVP items

## 7. Acceptance criteria for Day 10

These are proposed targets. Confirm or change them on Day 1, then do not move them.

Check    Target

Works fully offline (airplane mode) on all    Yes

test phones

Retrieval finds the right chunk in the top 4    Math at least 80 percent; Tamil at least 70

(golden set)    percent (cross-lingual is harder)

Every answer has a valid citation, or    100 percent

becomes a fallback

Out-of-book questions are correctly    At least 80 percent

declined

Valid questions wrongly refused by the    Below 5 percent

input guard

Calculator correct on the 30 test cases    100 percent for arithmetic; at least 90 percent including units

Math questions routed correctly (calculator    At least 95 percent

versus retrieval)

First token on the mid-range reference    Agree a number on Day 1 (a few seconds is a

phone    sensible start); retrieval-only answer well under a second or two

Crash-free during a 30-minute test session    Yes

APK plus models size    Within the budget set on Day 1; record the actual size

The benchmark reference sheet in the project remains the guide for post-MVP checks (for example instruction following and safety). In these 10 days, the golden set is the judge.

## 8. Day 1 spikes (de-risk the plan fast)

Spike    Owner    Pass condition    If it fails

Tamil text extracts    Role 4    Sample pages read    Switch source or hand-

cleanly    correctly as Unicode    clean about 30 pages

Tamil

FTS5 and Tamil

Role 3    Tamil keyword search    Bundle SQLite with FTS5;

tokenisation work on    returns sensible hits    try trigram tokenizer; or

Android    vector-only for Tamil

Qwen3 0.6B runs on the

Role 2    Loads and streams; RAM Drop to Q4; shorten

low-end phone    within budget    context; Lite mode as default

ONNX embedder runs

Role 2    Output matches the    Use GGUF embedder

on phone    server vectors (cosine    through llama.cpp

close to 1)

Hand-built mini pack\
loads in the app

Roles 1    App opens it and lists    Fix the schema together

and 4    chunks    before Day 2

If any spike is red at the end of Day 1, the whole team spends Day 2 morning on it before continuing.

## 9. Working rules for 10 days

**One shared repo,** folders: /app , /inference , /rag , /pack-builder , /eval , /contracts .

**Daily:** 10-minute standup at the start; **a phone demo at the end of every day** (even if it is a stub). Whatever is not demoed is not done.

**Pull requests under half a day old.** Review by someone outside the area; merge by evening so Day N+1 builds on Day N.

**Contracts change only by announcement;** consumers get until the next standup to object.

**No new features after Day 8.** Role 5 owns the scope and says no.

**Log every evaluation run** with model, quantisation, pack version, chunk size and commit, so numbers can be compared like with like.

## 10. If we fall behind: cut in this order

1\. Unit conversions in the calculator (keep arithmetic, percentages, powers).

2\. Glossary beyond the terms that failed retrieval.

3\. Output guard beyond the citation check.

4\. The Q5 versus Q4 versus Q6 comparison (take Q5 and move on).

5\. Tamil generation: ship Tamil in **Lite mode only** (passages plus citation) and keep the SLM for Math.

6\. Pack size: reduce each pack to 2 chapters.

Never cut: citations, Lite mode fallback, the golden set, offline operation, the embedder- ID check.

## 11. Demo script for Day 10 (about 5 minutes)

1\. Airplane mode on. Open the app; show the pack list (Tamil and Math).

2\. Math pack: ask a concept question; show the streamed answer, the citation chip, then the source passage.

3\. Math pack: type a calculation (for example a percentage and a square root); show the calculator card with its working.

4\. Math pack: ask something not in the book; show the "not in your textbook" fallback with the nearest passages.

5\. Tamil pack: ask an English question about the lesson; show the answer, the Tamil source passage and the glossary meaning.

6\. Tamil pack: paste a Tamil sentence with an English question; show retrieval working across languages.

7\. Force Lite mode (or low-memory case); show the passages-only answer.

8\. Show the release report: golden-set numbers, device results, known issues.

## 12. What comes right after the MVP

Signed packs and a real download channel, sqlite-vec swap, Q and A fast path, embedder-based output guard, public benchmark runs from the reference sheet, more subjects and languages, iOS, and a teacher view.
