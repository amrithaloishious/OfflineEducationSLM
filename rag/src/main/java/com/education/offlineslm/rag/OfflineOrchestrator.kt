package com.education.offlineslm.rag

import com.education.offlineslm.contracts.AnswerEvent
import com.education.offlineslm.contracts.AnswerService
import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.GuardDecision
import com.education.offlineslm.contracts.InputGuard
import com.education.offlineslm.contracts.LanguageProcessor
import com.education.offlineslm.contracts.OutputGuard
import com.education.offlineslm.contracts.PackStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class OfflineOrchestrator(
    private val packStore: PackStore,
    private val retriever: HybridRetriever,
    private val generator: Generator?,
    private val packVersion: String = "1.0.0",
    private val modelId: String = "qwen3-0.6b-q5",
    private val hasVectors: () -> Boolean = { false },
    private val languageProcessor: LanguageProcessor = DefaultLanguageProcessor(),
    private val inputGuard: InputGuard = RuleInputGuard(),
    private val outputGuard: OutputGuard = OverlapOutputGuard(),
    private val router: QuestionRouter = QuestionRouter(),
    private val confidenceGate: ConfidenceGate = ConfidenceGate(),
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val answerCache: AnswerCache = AnswerCache()
) : AnswerService {

    override fun answer(
        question: String,
        packId: String,
        liteMode: Boolean
    ): Flow<AnswerEvent> = flow {
        // 1. Language detect / normalise
        val normalized = languageProcessor.process(question)

        // 2. Input guard
        when (val decision = inputGuard.check(normalized)) {
            is GuardDecision.Reject -> {
                emit(AnswerEvent.Refused(decision.reason))
                return@flow
            }
            GuardDecision.Allow -> Unit
        }

        // 3. Router (calculator vs retrieval)
        when (val route = router.route(normalized.normalized)) {
            is Route.UseTool -> {
                emit(AnswerEvent.CalculatorResult(route.output.expression, route.output.result))
                emit(AnswerEvent.Done(emptyList(), fromCache = false))
                return@flow
            }
            Route.UseRetrieval -> Unit
        }

        // L2a Exact Answer Cache (skip retrieval + SLM if not in Lite Mode)
        if (!liteMode) {
            answerCache.getExact(packId, packVersion, modelId, normalized.normalized)?.let { cached ->
                emit(AnswerEvent.Passages(cached.passages))
                emit(AnswerEvent.Token(cached.answerText))
                emit(AnswerEvent.Done(cached.citations, fromCache = true))
                return@flow
            }
        }

        // 4. Hybrid Retriever (BM25 + Embeddings -> RRF -> top 4)
        emit(AnswerEvent.Retrieving)
        val passages = retriever.search(normalized, packId, k = 4)
        emit(AnswerEvent.Passages(passages))

        // 5. Confidence Gate & Lite Mode check
        if (!confidenceGate.passes(normalized, passages, hasVectors())) {
            emit(AnswerEvent.Fallback("Not in your textbook", passages))
            return@flow
        }
        if (liteMode || generator == null) {
            val citations = passages.map { it.chunk.chunkId }
            emit(AnswerEvent.Done(citations, fromCache = false))
            return@flow
        }

        // L2b Semantic Answer Cache (cosine >= 0.95)
        retriever.lastQueryVector?.let { qVec ->
            answerCache.getSemantic(packId, packVersion, modelId, qVec)?.let { cached ->
                emit(AnswerEvent.Token(cached.answerText))
                emit(AnswerEvent.Done(cached.citations, fromCache = true))
                return@flow
            }
        }

        // 6–8. Prompt Build -> SLM Generate -> Output Guard (1 strict retry on failure)
        val glossary = packStore.searchGlossary(normalized.normalized, limit = 3)
        val chunks = passages.map { it.chunk }
        val citations = chunks.map { it.chunkId }

        var generatedText: String? = null
        try {
            val prompt1 = promptBuilder.buildPrompt(
                question = normalized.normalized,
                chunks = chunks,
                glossary = glossary,
                generator = generator,
                strict = false
            )
            val sb1 = StringBuilder()
            generator.generate(
                prompt1,
                GenerationParams(maxNewTokens = 256, temperature = 0.2f, topP = 0.9f)
            ).collect { token ->
                sb1.append(token.text)
                emit(AnswerEvent.Token(token.text))
            }
            val candidate1 = sb1.toString().trim()
            if (outputGuard.isSupported(candidate1, chunks)) {
                generatedText = candidate1
            } else {
                // Retry once with stricter grounding prompt
                val prompt2 = promptBuilder.buildPrompt(
                    question = normalized.normalized,
                    chunks = chunks,
                    glossary = glossary,
                    generator = generator,
                    strict = true
                )
                val sb2 = StringBuilder()
                emit(AnswerEvent.Token("\n\n[Refining from textbook...]\n"))
                generator.generate(
                    prompt2,
                    GenerationParams(maxNewTokens = 256, temperature = 0.1f, topP = 0.85f)
                ).collect { token ->
                    sb2.append(token.text)
                    emit(AnswerEvent.Token(token.text))
                }
                val candidate2 = sb2.toString().trim()
                if (outputGuard.isSupported(candidate2, chunks)) {
                    generatedText = candidate2
                }
            }
        } catch (_: GenerationOutOfMemoryException) {
            emit(AnswerEvent.Fallback("Low memory — showing textbook passages (Lite mode).", passages))
            return@flow
        }

        if (generatedText == null) {
            emit(AnswerEvent.Fallback("Showing verified textbook passages.", passages))
            return@flow
        }

        // Cache verified answer
        answerCache.put(
            CachedAnswer(
                packId = packId,
                packVersion = packVersion,
                modelId = modelId,
                normalizedQuestion = normalized.normalized,
                queryVector = retriever.lastQueryVector?.copyOf(),
                answerText = generatedText,
                passages = passages,
                citations = citations
            )
        )
        emit(AnswerEvent.Done(citations, fromCache = false))
    }
}
