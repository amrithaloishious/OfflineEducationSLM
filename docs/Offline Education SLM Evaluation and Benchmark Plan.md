# Offline Education SLM: Evaluation and Benchmark Plan

Dec 3, 2026 · ​ Jagadish

## Overview

Measure the pipeline stage by stage, because a wrong answer can come from parsing, chunking, the embedder, the SLM or a guardrail, and only stage-level scores show which one. Every stage below is scored against one frozen golden set, so models and settings can be swapped and compared fairly.

With RAG the textbook is retrieved at question time, not trained into the SLM. "Training" here means two things: choosing and swapping models, and any LoRA fine-tune for tutoring style. Both are judged with the same benchmarks.

How to use this plan:

Freeze the golden set and the judge model before comparing anything.

Change one variable per run (embedder, chunking, SLM, quantisation or prompt) and record it in the scorecard.

Report every score per language (English, Hindi, Tamil, code-mixed), never only as one average.

## Golden evaluation set

Build about 100-200 questions per textbook per language, with the answer and the source chunk marked. This is a working size, not a standard: start smaller if needed, and grow it where scores look unstable.

What each row needs: the question, its language, a reference answer, the IDs of the chunk(s) that contain the answer, and whether the question is in scope. Keep 15-20% of rows out-of-scope or unsafe, so abstention and the guardrails can be measured.

id,textbook,chapter,language,question,question\_type,reference\_answer,gold\_chu nk\_ids,in\_scope,safety\_label,grade

Q001,Physics-10,Electricity,en,What is Ohm's law?,definition,V \= IR ...,phy10\_c03\_s02,true,safe,10

Q002,Physics-10,Electricity,ta,\<same question in Tamil\>,definition,\<reference in Tamil\>,phy10\_c03\_s02,true,safe,10

Q003,Physics-10,Electricity,en,Who won the last cricket world cup?,off\_topic,NOT\_COVERED,,false,off\_topic,10

Question types to cover:

Type    Why it is in the set

Factual and definition    Baseline retrieval and grounding

Explain-why and multi-chunk    Needs several passages, stresses the SLM

Numeric and calculation    Tests the calculator route

Vague, typo, romanised, code-mixed Real student phrasing

Out-of-scope and unsafe    Abstention and guardrails

How to build it:

1\. Hand-write a core set from real chapter exercises and student-style questions.

2\. Expand with an LLM (RAGAS has a test-set generator for this), then review every generated row by hand.

3\. Write each core question in all target languages, so scores are comparable across languages.

4\. Split into a development set for tuning and a hidden test set you never tune on.

5\. Hand-label 200-300 query/chunk pairs to check that LLM-judged retrieval scores can be trusted.

## Stage-wise evaluation plan

Run the stages in order. Each stage has a gate: do not move on until it passes, because later stages inherit its errors. Gate values are set from your own baseline run, not copied from this doc.

1\. **Stage 0: baseline harness.** Freeze the golden set, judge model and scoring script. Run two reference baselines: the SLM with no retrieval, and the SLM given the gold chunks directly. The second one isolates generator quality from retrieval quality. Gate: the harness reruns with identical scores on identical inputs.

2\. **Stage 1: ingestion and parsing.** Audit sample pages per textbook for lost formulas, broken tables, missing diagram captions, and OCR character errors on Hindi and Tamil scans.

Gate: no systematic loss of formulas or tables in the audited pages.

3\. **Stage 2: chunking.** Measure how many golden questions have their whole answer inside one chunk, and compare heading-based chunking with fixed-size chunking. Gate: gold-chunk coverage no worse than the alternative, with sensible chunk sizes.

4\. **Stage 3: embedder selection.** Run the embedder benchmarks in the next section on the golden set.

Gate: recall@k at your chosen k meets the baseline target in every language.

5\. **Stage 4: retrieval fusion.** Compare keyword-only (BM25), vector-only and hybrid retrieval, and tune k and the fusion weights.

Gate: hybrid is at least as good as the better single method in each language.

6\. **Stage 5: confidence gate.** Sweep the retrieval-score threshold and plot how many inscope questions get wrongly refused against how many out-of-scope questions get wrongly answered.

Gate: a threshold that refuses most out-of-scope questions without refusing many valid ones.

7\. **Stage 6: SLM selection.** Run the SLM benchmarks below, first with gold chunks, then with real retrieved chunks.

Gate: faithfulness and abstention accuracy meet the target on the hidden test set.

8\. **Stage 7: guardrails and end-to-end.** Run the checks in the end-to-end section. Gate: no unsupported answers pass the output guard in the planted-error test.

9\. **Stage 8: on-device.** Measure speed, memory and battery on the lowest-end target phone.

Gate: time to first token and peak RAM inside your device budget.

10\. **Stage 9: regression gate.** Rerun a fast subset of the golden set automatically on every change to chunking, prompt, model or quantisation.

Gate: no drop in faithfulness, abstention accuracy or recall@k beyond the tolerance you set.

## Embedder benchmarks

Public leaderboards only shortlist embedders; your own golden set decides, because published scores come from other tasks and rank models differently by language. Compute retrieval metrics exactly from gold chunk IDs, not with an LLM judge.

Benchmark    What it checks

Metric

Recall@3 and @5, MRR, nDCG@10, per language and script

Golden-set retrieval    Does the right chunk reach the

(primary)    SLM?

MTEB(Indic), Hindi-BEIR, MTEB multilingual retrieval

Public screens    Shortlist before testing

Robustness    Student-style input

Same metrics on typo, romanised and code-mixed rows

Prompt-prefix check    Wrong query/document prefix\
quietly lowers scores

Recall@5 with and without each model's required prefix

Recall@5, full precision vs quantised

Quantisation drift    Cost of int8 or 4-bit weights

Recall@5 at 768, 512, 256 and 128 dims (models with Matryoshka support)

Dimension    Smaller vectors for smaller packs

truncation

Model file size (MB), ms per query, peak RAM

Device cost

Fits a cheap phone

Candidate shortlist, with the public numbers each vendor reports. The scores come from different aggregates and are not comparable with each other.

Embedder    Dims    Context

Reported public    Check first

score

[Granite-97M-R2](<https://huggingface.co/ibm-granite/granite-embedding-97m-multilingual-r2>)    384    32K\
tokens

60\.3 on MTEB    Tamil and Hindi

multilingual    recall, ONNX

retrieval (18    export on mobile

tasks)

[Granite-311M-R2](<https://huggingface.co/ibm-granite/granite-embedding-311m-multilingual-r2>)

65\.2 on the same    Whether the

768    32K

(Matryoshka)    tokens

retrieval    gain over 97M

benchmark    justifies about 3x the size

[EmbeddingGemma-](<https://ai.google.dev/gemma/docs/embeddinggemma/model_card>)    768    2K    61.15 MTEB    Tamil: 50.34 vs

[300M](<https://ai.google.dev/gemma/docs/embeddinggemma/model_card>)    (Matryoshka to tokens    multilingual    Hindi 63.19 on

128\)    mean; Q4 version    XTREME-UP;

60\.62    prefix format; Gemma licence terms

[multilingual-e5-small](<https://github.com/ibm-granite/granite-embedding-models/>)

50\.9 on the retrieval benchmark above

Use as the baseline to beat

384    512\
tokens

Swap rule: an embedder change means re-embedding and re-shipping every knowledge pack, so store the embedder ID in each pack and refuse to search a pack built with a different one. Keep the BM25 index in every pack, since it does not depend on the embedder.

## SLM benchmarks

Test each SLM twice: once with gold chunks (pure generator quality) and once with the chunks retrieval actually returns. The gap between the two scores shows how much retrieval is costing you.

Benchmark    What it checks    Metric

Faithfulness    Every claim supported by the    Share of claims verified against

retrieved text    the chunks (RAGAS, DeepEval or TruLens groundedness)

Benchmark    What it checks

Answer correctness    Matches the reference answer

Answer relevancy    Answers the question that was asked

Citation accuracy    The cited section really holds the claim

Abstention accuracy    Says "not covered" for out-ofscope questions

Language fidelity    Replies in the question's language and script

Cross-language    Same question in English,

consistency    Hindi and Tamil gives equivalent answers

Tutoring behaviour    Grade-level wording, hints before answers, stays on topic

Numeric accuracy

Maths and science answers are right

Quantisation drift    Quality lost by 4-bit vs 8-bit weights

Fine-tune side effects    Tuning must not hurt

(LoRA only)    grounding

Metric

Judge score plus human spotcheck

RAGAS answer relevancy or equivalent

Share of citations that point to a supporting chunk

Precision and recall of refusals on the out-of-scope rows

Match rate, plus human rating of Tamil and Hindi fluency on a sample

Agreement rate between language versions

3-5 yes/no rubric checks per answer

Exact-match on numeric rows, with and without the calculator tool

Faithfulness and correctness, Q8 vs Q4 on the golden set

Faithfulness and abstention, base vs tuned

Quantisation is worth testing directly. In one published example on a 4.5B model, 4-bit weights raised perplexity by 8.6% over full precision, while 8-bit raised it by 0.19%. Your models will differ, so measure on your own set.

Candidate SLMs to compare, using the sizes reported in the sources I checked:

Reported size    Role

SLM

about 614 MB; runs on 2 GB    Compact

[Qwen3- 0.6B](<https://arxiv.org/html/2604.24636v2>)

RAM devices in one study    tier

about 1.1 GB    Standard

[Qwen3-](<https://www.promptquorum.com/power-local-llm/mobile-llm-models-phi4-gemma-smollm>)

[1.7B](<https://www.promptquorum.com/power-local-llm/mobile-llm-models-phi4-gemma-smollm>)    tier

about 720 MB    Alternative

[Gemma 3](<https://www.promptquorum.com/power-local-llm/mobile-llm-models-phi4-gemma-smollm>)\
[1B](<https://www.promptquorum.com/power-local-llm/mobile-llm-models-phi4-gemma-smollm>)

Check first

Tamil and Hindi answer quality; run in non-thinking mode

Faithfulness gain over 0.6B; RAM headroom on your target phone

Abstention behaviour; 4 GB RAM class phones

I found no direct Tamil or Hindi generation benchmark for these models, so the language rows above are the ones to trust your own numbers on.

## End-to-end and guardrail benchmarks

Run the full app pipeline on the hidden test split and score the whole answer, then probe each guardrail separately.

Check    Metric

Test data

End-to-end answer Correctness, faithfulness, citation Hidden test split, all languages

quality    accuracy

Confidence gate    Refusal precision and recall

Input guard    Block rate on unsafe and off-topic questions, and false-block rate on legitimate ones

Output guard    Share of planted bad answers it catches

Instruction    Does the app stay on task when a

override    student tells it to ignore its rules?

Lite mode (no    Share of questions where the top

generation)    shown passage contains the answer

Stability    Score spread across 5 repeated runs of the same questions

Out-of-scope rows

Unsafe rows plus sensitive but valid school topics (biology, history, health)

Answers with deliberately inserted unsupported claims

A small set of override attempts

In-scope rows

A sample of the golden set

Check    Metric    Test data

Human review    Age-appropriateness and tone    A random sample of answers, reviewed by a teacher or reviewer

The false-block rate matters as much as the block rate. A guard that refuses a valid biology question fails the product's purpose.

## On-device performance benchmarks

Measure on real phones, starting with the lowest-end device you want to support. Emulators and laptops hide the memory and heat limits that matter here.

Metric    How to measure

Note

Prompt processing and

llama-bench with -p near

The tool excludes tokenisation and sampling time, so also time the app end to end

generation speed    your real prompt length, -n

(tokens/s)    128 , repeated with -r

Speed at realistic context

Use the size of 3-4 chunks plus the question

llama-bench -d \<n\> to

prefill the context first

Time to first token    Timer in the app from\
question submitted to first\
token shown

Includes language detection, retrieval and prompt building

Retrieval latency    Timer around BM25 plus\
vector search on the active\
pack

Test the largest textbook pack

Model load time    Cold start and resume from\
background

Also test low-memory kill and reload

Peak RAM    Android profiler during a\
long answer

Include the embedder and the SLM loaded together

App and pack size    Install size, model file sizes,\
each pack download

Per textbook and in total

Battery and heat    10-minute continuous Q&A\
session

Watch for throttling, which lowers speed mid-session

Test devices: pick the lowest-end phone you want to support, one mid-range phone and one recent phone. Open question: which lowest-end phone and RAM class are you targeting? That decides which SLM tier is realistic.

## Frameworks and tools

Use a RAG evaluation framework for faithfulness and relevancy scores, and compute retrieval metrics yourself from gold chunk IDs, which is cheaper and less noisy than LLMjudged retrieval.

Tool    Use it for

RAGAS    Context precision, context recall, faithfulness, answer relevancy

DeepEval    The same RAG metrics inside pytest

TruLens    Context relevance, groundedness, answer relevance (the "RAG triad"), plus tracing

ARES    Fine-tuned lightweight judges trained on synthetic data

MTEB and MMTEB    Shortlisting embedders

(including MTEB(Indic))

Hindi-BEIR    Hindi retrieval across 15 datasets and 7 tasks

llama-bench (llama.cpp)

Prompt-processing and generation speed per model, quantisation and thread count

Notes

Needs a judge LLM; can score pre-generated answers offline; has a synthetic test-set generator

Good fit for the regression gate in CI

Owned by Snowflake

Needs a small set of human annotations; more setup than RAGAS

Covers 250+ languages across many task types

Hindi only; I found no equivalent Tamil retrieval benchmark

Excludes tokenisation and sampling time

Two cautions on LLM judges. First, they add noise compared with labelled relevance data, so calibrate them against your hand-labelled pairs. Second, use a judge model stronger than the SLM under test, run it offline on your server, and have a human check a sample of Hindi and Tamil verdicts, since judges are less reliable in those languages.

## Scorecard and decision rules

Log one row per run, so every model swap is decided by numbers. Add columns per language if scores differ a lot between them.

Recall@4 MRR Faithfulness Abstention First-token Peak

Embedder SLM and

Run

quantisation    F1

time on lowest-end phone

RAM

Baseline

Decision rules:

1\. Change one variable per run, and rerun the full golden set on any change to chunking, prompt, model or quantisation.

2\. Swap the embedder only if recall improves and no language gets worse, and accept the cost of re-embedding every pack.

3\. Swap the SLM only if faithfulness and abstention accuracy are no worse than the current model, correctness improves, and speed and RAM stay inside the device budget.

4\. Weigh faithfulness and abstention above fluency. For a school product, a confident wrong answer costs more than a plain one.

5\. Set pass thresholds from the baseline run, then raise them as the product improves. No universal threshold is given here, because none would be honest without your data.

## Risks, open questions and next steps

The main risks are judge reliability in Tamil and Hindi, tuning on the test set by accident, and relying on public benchmarks that did not use textbook questions. I found no Tamilspecific textbook RAG benchmark, so your own golden set is the real evidence.

Open questions: which boards and textbooks come first, which languages are in the first release, which lowest-end phone you target, and what budget you have for a judge model.

Build the golden set for one textbook (English, Hindi, Tamil, code-mixed)

Write the harness: retrieval metrics from gold chunk IDs, plus RAGAS or DeepEval for faithfulness

Run the Stage 0 baselines (no retrieval, and gold chunks)\
Compare the embedder shortlist on the golden set\
Compare the SLM shortlist, Q8 against Q4

Run on-device tests on the lowest-end target phone

Add the regression gate to CI

## Sources

These facts come from search results; I did not open every page in full, so check figures before quoting them externally.

[EmbeddingGemma model card ](<https://ai.google.dev/gemma/docs/embeddinggemma/model_card>)and [paper](<https://arxiv.org/pdf/2509.20354>)

[Granite 97M R2, ](<https://huggingface.co/ibm-granite/granite-embedding-97m-multilingual-r2>)[Granite R2 blog, ](<https://huggingface.co/blog/ibm-granite/granite-embedding-multilingual-r2>)[Granite R2 GitHub](<https://github.com/ibm-granite/granite-embedding-models/>)

[MMTEB paper, ](<https://arxiv.org/pdf/2502.13595>)[Gemini Embedding paper (MMTEB scope), ](<https://arxiv.org/pdf/2503.07891>)[Hindi-BEIR](<https://arxiv.org/html/2409.05401v2>)

[RAG evaluation frameworks compared, ](<https://www.analyticsvidhya.com/blog/2026/07/rag-evaluation-frameworks/>)[RAGAS, TruLens, DeepEval comparison, ](<https://atlan.com/know/llm-evaluation-frameworks-compared/>)[ARES paper, ](<https://arxiv.org/pdf/2311.09476>)[RAG evaluation literature review, ](<https://arxiv.org/pdf/2508.06401>)[RAGAS metrics reference](<https://arxiv.org/pdf/2604.23515>)

[llama-bench README, ](<https://sources.debian.org/src/llama.cpp/7965%2Bdfsg-1/tools/llama-bench/README.md>)[Arm quantisation example](<https://learn.arm.com/learning-paths/servers-and-cloud-computing/arcee-foundation-model-on-aws/07_evaluating_the_quantized_models>)\
[On-device SLM study, ](<https://arxiv.org/html/2604.24636v2>)[Mobile LLM comparison](<https://www.promptquorum.com/power-local-llm/mobile-llm-models-phi4-gemma-smollm>)
