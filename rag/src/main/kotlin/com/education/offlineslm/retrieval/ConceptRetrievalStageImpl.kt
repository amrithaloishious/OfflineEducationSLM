package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.CitationBuilder
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.ConceptFusedHitTrace
import com.education.offlineslm.pipeline.ConceptGateInputsTrace
import com.education.offlineslm.pipeline.ConceptLaneHitTrace
import com.education.offlineslm.pipeline.ConceptRetrievalStage
import com.education.offlineslm.pipeline.ConceptRetrievalTrace
import com.education.offlineslm.pipeline.ConceptStageOutput
import com.education.offlineslm.pipeline.ConceptTimingsTrace
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.NoOpPackEvidenceProvider
import com.education.offlineslm.pipeline.PackEvidenceProvider
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.RouteRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Phases 5 + 6 Concept Retrieval Stage:
 * C1 QueryBuilder (active pack only) ->
 * C2a BM25 keyword lane + C2b Vector lane ->
 * C3 RRF Fusion (top 4) ->
 * C4 Evidence Gate (PASS / UNCERTAIN / FAIL) ->
 * C5 Context Builder (top 2–3 clean chunks inside token budget) ->
 * Answer Mode:
 *   - TA question + TA content: Extractive only (NO SLM)
 *   - EN question + EN content: SLM short EN answer + OutputValidator
 *   - EN question + TA content: SLM explains in EN + OutputValidator (fallback to TA passage + citation)
 *
 * Pure Kotlin — zero Android imports.
 */
class ConceptRetrievalStageImpl(
    private val repositoryProvider: (PackInfo) -> PackRepository?,
    private val embedder: TextEmbedder = NoOpTextEmbedder,
    private val slm: ConceptSlm = UnavailableConceptSlm,
    private val evidenceProvider: PackEvidenceProvider = NoOpPackEvidenceProvider(),
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
) : ConceptRetrievalStage {

    private val slmMutex = Mutex()

    override fun retrieveAndAnswer(request: RouteRequest): AnswerCard =
        retrieveAndAnswerWithTrace(request, forceGenerateOnUncertain = false).answerCard

    override fun retrieveAndAnswerWithTrace(
        request: RouteRequest,
        forceGenerateOnUncertain: Boolean,
    ): ConceptStageOutput = runBlocking {
        retrieveAndAnswerWithTraceSuspend(
            request = request,
            forceGenerateOnUncertain = forceGenerateOnUncertain,
        )
    }

    override suspend fun retrieveAndAnswerWithTraceSuspend(
        request: RouteRequest,
        forceGenerateOnUncertain: Boolean,
        onLoadingChanged: (Boolean) -> Unit,
    ): ConceptStageOutput {
        val repo = repositoryProvider(request.activePack)
        if (repo == null) {
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultNotCoveredMessage,
                    fallbackReason = FallbackReason.NOT_COVERED,
                    tryAnywayAvailable = false,
                ),
                trace = ConceptRetrievalTrace(
                    wholeQuery = request.question,
                    questionType = request.analysis.intent.name,
                    gateVerdict = GateVerdict.FAIL.name,
                    gateReason = "no_active_repository",
                    answerMode = AnswerMode.NONE.name,
                ),
            )
        }

        val isCrossLanguage = when {
            request.activePack.isTamilPack && !request.analysis.hasTamil -> true
            !request.activePack.isTamilPack && request.analysis.hasTamil -> true
            else -> false
        }

        // C1: Query Builder (active pack only)
        val builtQuery = ConceptQueryBuilder.build(
            question = request.question,
            analysis = request.analysis,
            repository = repo,
            config = config.tamilLookup,
        )

        // C2a: BM25 Keyword Lane
        val bm25Start = System.nanoTime()
        val bm25Hits = ConceptKeywordLane.search(
            query = builtQuery,
            repository = repo,
            config = config,
        )
        val bm25Ms = elapsedMs(bm25Start)

        // C2b: Vector Lane
        val vectorOut = ConceptVectorLane.search(
            queryText = builtQuery.wholeQuery,
            repository = repo,
            embedder = embedder,
            config = config,
        )

        // C3: RRF Fusion -> top 4
        val fuseStart = System.nanoTime()
        val fused = ConceptRrfFusion.fuse(
            bm25Hits = bm25Hits,
            vectorHits = vectorOut.candidates,
            rrfK = config.retrieval.rrfK,
            limit = config.retrieval.rrfTopK,
        )
        val fuseMs = elapsedMs(fuseStart)

        // C4: Evidence Gate
        val gateStart = System.nanoTime()
        val gateEval = ConceptRetrievalGate.evaluate(
            fused = fused,
            bm25Hits = bm25Hits,
            vectorHits = vectorOut.candidates,
            isCrossLanguage = isCrossLanguage,
            questionType = builtQuery.questionType,
            vectorAvailable = vectorOut.vectorAvailable,
            thresholds = config.gateThresholds,
        )
        val gateMs = elapsedMs(gateStart)

        fun makeTrace(
            chosenIds: List<String> = emptyList(),
            chosenTokens: Int? = null,
            mode: AnswerMode = AnswerMode.NONE,
            promptTokens: Int? = null,
            rawSlm: String? = null,
            stopReason: String? = null,
            generatedTokens: Int? = null,
            promptTruncated: Boolean = false,
            checks: List<String> = emptyList(),
            contextMs: Double = 0.0,
            firstTokMs: Double? = null,
            slmTotalMs: Double? = null,
            valMs: Double = 0.0,
        ): ConceptRetrievalTrace {
            val g = gateEval.inputs
            return ConceptRetrievalTrace(
                wholeQuery = builtQuery.wholeQuery,
                tamilSpans = builtQuery.tamilSpans,
                englishSpans = builtQuery.englishSpans,
                expandedTamilTerms = builtQuery.expandedTamilTerms,
                expandedEnglishTerms = builtQuery.expandedEnglishTerms,
                questionType = builtQuery.questionType.name,
                bm25TopHits = bm25Hits.take(4).map {
                    ConceptLaneHitTrace(it.chunk.chunkId, it.score, it.chunk.chunkType.name)
                },
                vectorTopHits = vectorOut.candidates.take(4).map {
                    ConceptLaneHitTrace(it.chunk.chunkId, it.score, it.chunk.chunkType.name)
                },
                fusedHits = fused.map {
                    ConceptFusedHitTrace(
                        chunkId = it.chunk.chunkId,
                        rrfScore = it.rrfScore,
                        bm25Score = it.bm25Score,
                        vectorScore = it.vectorScore,
                        inBothLanes = it.inBothLanes,
                    )
                },
                gateInputs = ConceptGateInputsTrace(
                    topRrfScore = g.topRrfScore,
                    rrfGap = g.rrfGap,
                    bestVectorScore = g.bestVectorScore,
                    vectorGap = g.vectorGap,
                    topBm25Score = g.topBm25Score,
                    inBothLanesCount = g.inBothLanesCount,
                    hasKeywordEvidence = g.hasKeywordEvidence,
                    isCrossLanguage = g.isCrossLanguage,
                    questionType = g.questionType.name,
                    vectorAvailable = g.vectorAvailable,
                ),
                gateVerdict = gateEval.verdict.name,
                gateReason = gateEval.reason,
                chosenContextChunkIds = chosenIds,
                chosenContextTokens = chosenTokens,
                answerMode = mode.name,
                promptTokens = promptTokens,
                rawSlmOutput = rawSlm,
                slmStopReason = stopReason,
                slmGeneratedTokens = generatedTokens,
                promptTruncated = promptTruncated,
                outputCheckResults = checks,
                timings = ConceptTimingsTrace(
                    embedMs = vectorOut.embedMs,
                    bm25Ms = bm25Ms,
                    vectorSearchMs = vectorOut.vectorSearchMs,
                    fuseMs = fuseMs,
                    gateMs = gateMs,
                    contextBuildMs = contextMs,
                    slmFirstTokenMs = firstTokMs,
                    slmTotalMs = slmTotalMs,
                    validationMs = valMs,
                ),
            )
        }

        // Gate FAIL -> check if another pack has clearly better evidence (WRONG_RESOURCE), else NOT_COVERED.
        if (gateEval.verdict == GateVerdict.FAIL) {
            val betterOtherPack = checkCrossPackWrongResource(request)
            if (betterOtherPack != null) {
                val subj = betterOtherPack.subject
                return ConceptStageOutput(
                    answerCard = AnswerCard(
                        body = config.wrongResourceTemplate.format(subj, subj),
                        fallbackReason = FallbackReason.WRONG_RESOURCE,
                        tryAnywayAvailable = false,
                        suggestedSubject = subj,
                    ),
                    trace = makeTrace(),
                    suggestedPack = betterOtherPack,
                )
            }
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultNotCoveredMessage,
                    fallbackReason = FallbackReason.NOT_COVERED,
                    tryAnywayAvailable = false,
                ),
                trace = makeTrace(),
            )
        }

        // C5: Context Builder (top 2-3 clean chunks inside token budget, drop garbled/exercise/low-score)
        val ctxStart = System.nanoTime()
        val queryTermsForSelect = (builtQuery.expandedTamilTerms + builtQuery.expandedEnglishTerms).distinct()
        val isGenericQ = BestSentenceSelector.isGenericQuestion(request.question, request.analysis)
        val cleanContext = ConceptContextBuilder.build(
            fused = fused,
            config = config,
            tokenCounter = slm::countTokens,
            queryTerms = queryTermsForSelect,
            isGenericQuestion = isGenericQ,
        )
        val contextMs = elapsedMs(ctxStart)

        if (cleanContext.isEmpty()) {
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultNotCoveredMessage,
                    fallbackReason = FallbackReason.NOT_COVERED,
                    tryAnywayAvailable = false,
                ),
                trace = makeTrace(contextMs = contextMs),
            )
        }

        val citations = buildCitations(repo, cleanContext)
        val chosenIds = cleanContext.map { it.chunk.chunkId }
        val chosenTokens = cleanContext.sumOf { slm.countTokens(it.chunk.text) }
        val corpusTexts = cleanContext.map { it.chunk.text }
        val bookPassages = cleanContext.map { cand ->
            val lesson = cand.chunk.lessonId?.let { repo.getLessonById(it) }
            val cit = CitationBuilder.fromChunk(repo.meta, cand.chunk, lesson)
            val expandedFull = NeighbourExpander.expand(cand.chunk, repo, config.bookMatch.neighbourExpansionMaxChunks)
            val sel = BestSentenceSelector.select(
                text = cand.chunk.text,
                queryTerms = queryTermsForSelect,
                corpusTexts = corpusTexts,
                isGeneric = isGenericQ,
                config = config,
            )
            com.education.offlineslm.pipeline.BookPassage(
                snippet = sel.windowSnippet.ifBlank { cand.chunk.text.trim() },
                fullText = expandedFull,
                bestSentence = sel.bestSentence,
                citation = cit,
            )
        }
        val passages = bookPassages.map { it.snippet }.filter { it.isNotEmpty() }

        // Gate UNCERTAIN without user tap -> return passages + tryAnywayAvailable (NO SLM CALL)
        if (gateEval.verdict == GateVerdict.UNCERTAIN && !forceGenerateOnUncertain) {
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultUncertainMessage,
                    steps = passages,
                    citations = citations,
                    passages = bookPassages,
                    fallbackReason = FallbackReason.UNCERTAIN,
                    tryAnywayAvailable = true,
                ),
                trace = makeTrace(chosenIds = chosenIds, chosenTokens = chosenTokens, mode = AnswerMode.NONE, contextMs = contextMs),
            )
        }

        // Answer Mode Selection
        val contextHasTamil = request.activePack.isTamilPack ||
            cleanContext.any { it.chunk.contentLanguage.equals("ta", ignoreCase = true) }

        val answerMode = when {
            request.analysis.hasTamil && contextHasTamil -> AnswerMode.EXTRACTIVE_TA_TA
            !request.analysis.hasTamil && contextHasTamil -> AnswerMode.SLM_EN_TA
            else -> AnswerMode.SLM_EN_EN
        }

        // Mode 3: TA question + TA content -> Extractive ONLY, NO SLM.
        if (answerMode == AnswerMode.EXTRACTIVE_TA_TA) {
            val extractive = buildExtractiveTamilAnswer(
                builtQuery = builtQuery,
                contextChunks = cleanContext,
                citations = citations,
                bookPassages = bookPassages,
                isGeneric = isGenericQ,
            )
            return ConceptStageOutput(
                answerCard = extractive,
                trace = makeTrace(
                    chosenIds = chosenIds,
                    chosenTokens = chosenTokens,
                    mode = AnswerMode.EXTRACTIVE_TA_TA,
                    contextMs = contextMs,
                    checks = listOf("EXTRACTIVE_NO_SLM"),
                ),
            )
        }

        // Modes 1 & 2: SLM short English explanation + OutputValidator
        if (!slm.isAvailable) {
            val topBest = bookPassages.firstOrNull()?.let { bp ->
                BestSentenceSelector.select(
                    text = bp.fullText,
                    queryTerms = queryTermsForSelect,
                    corpusTexts = corpusTexts,
                    isGeneric = isGenericQ,
                    config = config,
                )
            }
            val headlineBody = if (topBest != null && topBest.score >= config.retrieval.headlineMinScore) {
                topBest.bestSentence
            } else {
                ""
            }
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = headlineBody,
                    steps = passages,
                    citations = citations,
                    passages = bookPassages,
                    fallbackReason = if (headlineBody.isEmpty()) FallbackReason.ANSWER_REJECTED else null,
                    tryAnywayAvailable = false,
                ),
                trace = makeTrace(
                    chosenIds = chosenIds,
                    mode = answerMode,
                    contextMs = contextMs,
                    checks = listOf("FAIL:slm_unavailable"),
                ),
            )
        }

        var promptTokens: Int? = null
        var rawOutput: String? = null
        var stopReason: String? = null
        var generatedTokens: Int? = null
        var promptTruncated = false
        var firstTokMs: Double? = null
        var slmTotalMs: Double? = null
        var validationMs = 0.0
        var checkResults: List<String> = emptyList()

        try {
            val slmRequest = PromptTemplates.buildConceptRequest(
                question = builtQuery.wholeQuery,
                contextChunks = cleanContext,
                mode = answerMode,
                config = config,
                matchedGlossary = builtQuery.matchedGlossaryEntries,
                tokenCounter = slm::countTokens,
                retryFormatOnly = false,
            )
            val estPromptTokens = slm.countTokens(slmRequest.systemPrompt) + slm.countTokens(slmRequest.userPrompt)
            check(estPromptTokens + slmRequest.maxNewTokens <= config.tokenBudgets.maxContextTokens) {
                "Prompt ($estPromptTokens) + maxNewTokens (${slmRequest.maxNewTokens}) exceeds n_ctx (${config.tokenBudgets.maxContextTokens})"
            }
            val rawChunksTokens = cleanContext.sumOf { slm.countTokens(it.chunk.text) }
            if (rawChunksTokens > config.tokenBudgets.contextBudgetTokens) {
                promptTruncated = true
            }
            val genResult = slmMutex.withLock {
                slm.generate(
                    request = slmRequest,
                    onLoadingChanged = onLoadingChanged,
                )
            }
            promptTokens = genResult.promptTokens
            rawOutput = genResult.rawText
            stopReason = genResult.stopReason
            generatedTokens = genResult.generatedTokens
            firstTokMs = genResult.firstTokenMs
            slmTotalMs = genResult.totalMs

            val vStart1 = System.nanoTime()
            var validation = OutputValidator.validate(
                modelOutput = genResult.rawText,
                question = builtQuery.wholeQuery,
                contextChunks = cleanContext,
                mode = answerMode,
                config = config,
                matchedGlossary = builtQuery.matchedGlossaryEntries,
            )
            validationMs += elapsedMs(vStart1)
            checkResults = validation.checkResults

            // Retry ONCE only for format errors (never for hallucinated numbers, low overlap, wrong script, or NOT_FOUND)
            if (!validation.passed &&
                validation.isFormatErrorOnly &&
                config.outputCheck.maxFormatRetries > 0
            ) {
                val retryRequest = PromptTemplates.buildConceptRequest(
                    question = builtQuery.wholeQuery,
                    contextChunks = cleanContext,
                    mode = answerMode,
                    config = config,
                    matchedGlossary = builtQuery.matchedGlossaryEntries,
                    tokenCounter = slm::countTokens,
                    retryFormatOnly = true,
                )
                val retryResult = slmMutex.withLock {
                    slm.generate(
                        request = retryRequest,
                        onLoadingChanged = onLoadingChanged,
                    )
                }
                promptTokens = retryResult.promptTokens
                rawOutput = retryResult.rawText
                stopReason = retryResult.stopReason
                generatedTokens = retryResult.generatedTokens
                slmTotalMs = genResult.totalMs + retryResult.totalMs

                val vStart2 = System.nanoTime()
                validation = OutputValidator.validate(
                    modelOutput = retryResult.rawText,
                    question = builtQuery.wholeQuery,
                    contextChunks = cleanContext,
                    mode = answerMode,
                    config = config,
                    matchedGlossary = builtQuery.matchedGlossaryEntries,
                )
                validationMs += elapsedMs(vStart2)
                checkResults = validation.checkResults.map { "RETRY:$it" }
            }

            if (validation.passed) {
                return ConceptStageOutput(
                    answerCard = AnswerCard(
                        body = rawOutput.trim(),
                        steps = emptyList(),
                        citations = citations,
                        passages = bookPassages,
                        fallbackReason = null,
                        tryAnywayAvailable = false,
                        canShowMore = (stopReason == "MAX_TOKENS" && bookPassages.isNotEmpty()),
                    ),
                    trace = makeTrace(
                        chosenIds = chosenIds,
                        chosenTokens = chosenTokens,
                        mode = answerMode,
                        promptTokens = promptTokens,
                        rawSlm = rawOutput,
                        stopReason = stopReason,
                        generatedTokens = generatedTokens,
                        promptTruncated = promptTruncated,
                        checks = checkResults,
                        contextMs = contextMs,
                        firstTokMs = firstTokMs,
                        slmTotalMs = slmTotalMs,
                        valMs = validationMs,
                    ),
                )
            }

            if (validation.isNotFound) {
                val hasPassages = bookPassages.isNotEmpty()
                return ConceptStageOutput(
                    answerCard = AnswerCard(
                        body = if (hasPassages) config.defaultAnswerRejectedMessage else config.defaultNotCoveredMessage,
                        steps = passages,
                        citations = citations,
                        passages = bookPassages,
                        fallbackReason = if (hasPassages) FallbackReason.ANSWER_REJECTED else FallbackReason.NOT_COVERED,
                        tryAnywayAvailable = false,
                    ),
                    trace = makeTrace(
                        chosenIds = chosenIds,
                        mode = answerMode,
                        promptTokens = promptTokens,
                        rawSlm = rawOutput,
                        checks = checkResults,
                        contextMs = contextMs,
                        firstTokMs = firstTokMs,
                        slmTotalMs = slmTotalMs,
                        valMs = validationMs,
                    ),
                )
            }

            // Failed substantive or post-retry validation -> ANSWER_REJECTED + relevant passages + citations
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultAnswerRejectedMessage,
                    steps = passages,
                    citations = citations,
                    passages = bookPassages,
                    fallbackReason = FallbackReason.ANSWER_REJECTED,
                    tryAnywayAvailable = false,
                ),
                trace = makeTrace(
                    chosenIds = chosenIds,
                    mode = answerMode,
                    promptTokens = promptTokens,
                    rawSlm = rawOutput,
                    checks = checkResults,
                    contextMs = contextMs,
                    firstTokMs = firstTokMs,
                    slmTotalMs = slmTotalMs,
                    valMs = validationMs,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return ConceptStageOutput(
                answerCard = AnswerCard(
                    body = config.defaultErrorMessage,
                    steps = passages,
                    citations = citations,
                    fallbackReason = FallbackReason.ERROR,
                    tryAnywayAvailable = false,
                ),
                trace = makeTrace(
                    chosenIds = chosenIds,
                    mode = answerMode,
                    promptTokens = promptTokens,
                    rawSlm = rawOutput,
                    checks = checkResults + "ERROR:${t::class.simpleName}:${t.message}",
                    contextMs = contextMs,
                    firstTokMs = firstTokMs,
                    slmTotalMs = slmTotalMs,
                    valMs = validationMs,
                ),
            )
        }
    }

    private fun buildExtractiveTamilAnswer(
        builtQuery: BuiltConceptQuery,
        contextChunks: List<FusedCandidate>,
        citations: List<Citation>,
        bookPassages: List<com.education.offlineslm.pipeline.BookPassage>,
        isGeneric: Boolean,
    ): AnswerCard {
        val queryTerms = (builtQuery.expandedTamilTerms + builtQuery.expandedEnglishTerms).distinct()
        val corpusTexts = contextChunks.map { it.chunk.text }

        val scoredSentences = contextChunks.map { cand ->
            BestSentenceSelector.select(
                text = cand.chunk.text,
                queryTerms = queryTerms,
                corpusTexts = corpusTexts,
                isGeneric = isGeneric,
                config = config,
            )
        }

        val sentences = linkedSetOf<String>()
        for (sel in scoredSentences) {
            if (sentences.size >= config.retrieval.extractiveMaxSentences) break
            if (sel.score >= config.retrieval.headlineMinScore && sel.bestSentence.isNotBlank()) {
                sentences += sel.bestSentence.trim()
            }
        }

        val body = if (sentences.isNotEmpty()) {
            sentences.joinToString("\n")
        } else {
            ""
        }

        val glossSteps = builtQuery.matchedGlossaryEntries
            .take(config.retrieval.extractiveMaxGlossaryGlosses)
            .map { g ->
                buildString {
                    append(g.term)
                    if (g.meaningTa.isNotBlank()) append(": ").append(g.meaningTa)
                    if (g.meaningEn.isNotBlank()) append(" (").append(g.meaningEn).append(')')
                }
            }

        return AnswerCard(
            body = body,
            steps = glossSteps,
            citations = citations,
            passages = bookPassages,
            fallbackReason = null,
            tryAnywayAvailable = false,
        )
    }

    private fun checkCrossPackWrongResource(request: RouteRequest): PackInfo? {
        if (!config.enableEvidenceCheck || request.installedPacks.size <= 1) return null
        val evidence = evidenceProvider.compareEvidence(
            question = request.question,
            activePack = request.activePack,
            installedPacks = request.installedPacks,
            analysis = request.analysis,
        )
        if (evidence.isEmpty()) return null
        val activeScore = evidence.firstOrNull { it.pack.id == request.activePack.id }?.score ?: 0.0
        val bestOther = evidence
            .filter { it.pack.id != request.activePack.id }
            .maxByOrNull { it.score }
            ?: return null

        return if (bestOther.score >= config.gateThresholds.minCrossPackEvidenceScore &&
            bestOther.score - activeScore >= config.gateThresholds.crossPackEvidenceMargin
        ) {
            bestOther.pack
        } else {
            null
        }
    }

    private fun buildCitations(
        repo: PackRepository,
        contextChunks: List<FusedCandidate>,
    ): List<Citation> = contextChunks.map { cand ->
        val lesson = cand.chunk.lessonId?.let { repo.getLessonById(it) }
        CitationBuilder.fromChunk(repo.meta, cand.chunk, lesson)
    }.distinctBy { it.text }

    private fun formatPassages(contextChunks: List<FusedCandidate>): List<String> =
        contextChunks.map { it.chunk.text.trim() }.filter { it.isNotEmpty() }

    private fun elapsedMs(startNanos: Long): Double =
        (System.nanoTime() - startNanos) / 1_000_000.0
}
