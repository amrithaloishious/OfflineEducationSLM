package com.education.offlineslm.pipeline

import com.education.offlineslm.math.MathEngine
import com.education.offlineslm.pack.PackRepository
import kotlinx.coroutines.runBlocking
import route.Router

/**
 * Orchestrates Phase 1 front pipeline (Page 1, Stages 1–5):
 *   1. Pre-process (NFC, whitespace, split on ? / — / newlines, trim length)
 *   1b. Greeting / short input / multi-question check
 *   2. Input guard (rules only: prompt injection, unsafe, off-topic; school topics allowed)
 *   3. Query analysis (script spans, intent, subject hints)
 *   4. Resource check (rules first, then PackEvidenceProvider)
 *   5. Router by intent -> stage handler stub
 *
 * Pure Kotlin — zero Android imports.
 */
class Pipeline(
    val config: PipelineConfig = PipelineConfig.DEFAULT,
    private val inputGuard: PipelineInputGuard = PipelineInputGuard(config),
    private val queryAnalyzer: QueryAnalyzer = QueryAnalyzer(config),
    private val evidenceProvider: PackEvidenceProvider = NoOpPackEvidenceProvider(),
    private val resourceChecker: ResourceChecker = ResourceChecker(config, evidenceProvider),
    private val router: Router = Router(),
    private val similarExamplesProvider: SimilarExamplesProvider = EmptySimilarExamplesProvider(),
    private val mathEngine: MathEngineStage = DeterministicMathEngineStage(
        engine = MathEngine(config.mathLimits, config.mathFrontDoor),
        similarExamplesProvider = similarExamplesProvider,
        maxSimilarExamples = config.tamilLookup.maxSimilarExamples,
    ),
    private val wordProblemStage: WordProblemStage = StubWordProblemStage(),
    private val tamilLookup: TamilLookupStage = StubTamilLookupStage(),
    private val conceptRetrieval: ConceptRetrievalStage = StubConceptRetrievalStage(),
    private val repositoryProvider: (PackInfo) -> PackRepository? = { null },
) {
    fun run(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo> = listOf(activePack),
        forceGenerateOnUncertain: Boolean = false,
    ): PipelineResult = runBlocking {
        runSuspend(
            question = question,
            activePack = activePack,
            installedPacks = installedPacks,
            forceGenerateOnUncertain = forceGenerateOnUncertain,
        )
    }

    suspend fun runSuspend(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo> = listOf(activePack),
        forceGenerateOnUncertain: Boolean = false,
        onLoadingChanged: (Boolean) -> Unit = {},
    ): PipelineResult {
        val totalStart = System.nanoTime()
        val notes = mutableListOf<String>()
        val installedIds = installedPacks.map { it.id }

        // Stage 1: Pre-process
        val preStart = System.nanoTime()
        val pre = PipelinePreprocessor.process(question, config)
        val preMs = elapsedMs(preStart)
        if (pre.truncated) {
            notes += "Input trimmed to ${config.maxInputLength} code points (original ${pre.originalLength})."
        }

        // Stage 1b: Greeting / short input / multi-question
        val greetStart = System.nanoTime()
        val shortCircuit = GreetingAndShortInput.check(pre, config)
        val greetMs = elapsedMs(greetStart)
        if (shortCircuit is ShortCircuitResult.Reply) {
            val totalMs = elapsedMs(totalStart)
            notes += "Short-circuited: ${shortCircuit.reason}"
            val trace = PipelineDebugTrace(
                originalInput = question,
                cleanedInput = pre.cleaned,
                segments = pre.segments,
                truncated = pre.truncated,
                activePackId = activePack.id,
                installedPackIds = installedIds,
                guardResult = "SKIPPED",
                resourceCheckResult = "SKIPPED",
                outcome = shortCircuit.outcome,
                timings = StageTimings(
                    preprocessMs = preMs,
                    greetingCheckMs = greetMs,
                    totalMs = totalMs,
                ),
                stageNotes = notes,
            )
            return PipelineResult(
                answerCard = AnswerCard(body = shortCircuit.body),
                debugTrace = trace,
                outcome = shortCircuit.outcome,
            )
        }

        // Stage 2: Input guard (rules only)
        val guardStart = System.nanoTime()
        val guardResult = inputGuard.check(pre)
        val guardMs = elapsedMs(guardStart)
        if (guardResult is GuardResult.Refused) {
            val outcome = when (guardResult.kind) {
                RefusalKind.PROMPT_INJECTION -> PipelineOutcome.REFUSED_PROMPT_INJECTION
                RefusalKind.UNSAFE -> PipelineOutcome.REFUSED_UNSAFE
                RefusalKind.OFF_TOPIC -> PipelineOutcome.REFUSED_OFF_TOPIC
            }
            val body = when (guardResult.kind) {
                RefusalKind.PROMPT_INJECTION -> config.friendlyPromptInjectionRefusal
                RefusalKind.UNSAFE -> config.friendlyUnsafeRefusal
                RefusalKind.OFF_TOPIC -> config.friendlyOffTopicRefusal
            }
            notes += "Refused by input guard: ${guardResult.reason}"
            val trace = PipelineDebugTrace(
                originalInput = question,
                cleanedInput = pre.cleaned,
                segments = pre.segments,
                truncated = pre.truncated,
                activePackId = activePack.id,
                installedPackIds = installedIds,
                guardResult = "REFUSED:${guardResult.reason}",
                resourceCheckResult = "SKIPPED",
                outcome = outcome,
                timings = StageTimings(
                    preprocessMs = preMs,
                    greetingCheckMs = greetMs,
                    inputGuardMs = guardMs,
                    totalMs = elapsedMs(totalStart),
                ),
                stageNotes = notes,
            )
            return PipelineResult(
                answerCard = AnswerCard(body = body),
                debugTrace = trace,
                outcome = outcome,
            )
        }

        // Stage 3: Query analysis (rules only, no model)
        val analysisStart = System.nanoTime()
        val analysis = queryAnalyzer.analyze(pre.cleaned)
        val analysisMs = elapsedMs(analysisStart)

        // Stage 4: Resource check (rules first, then PackEvidenceProvider)
        val resourceStart = System.nanoTime()
        val (resourceResult, evidenceChecked) = resourceChecker.check(
            question = pre.cleaned,
            activePack = activePack,
            installedPacks = installedPacks,
            analysis = analysis,
        )
        val resourceMs = elapsedMs(resourceStart)

        if (resourceResult is ResourceCheckResult.WrongResource) {
            notes += "Resource mismatch: ${resourceResult.reason} -> ${resourceResult.suggestedPack.id}"
            val trace = PipelineDebugTrace(
                originalInput = question,
                cleanedInput = pre.cleaned,
                segments = pre.segments,
                truncated = pre.truncated,
                activePackId = activePack.id,
                installedPackIds = installedIds,
                guardResult = "ALLOWED",
                scriptSpans = analysis.scriptSpans,
                intent = analysis.intent,
                intentReason = analysis.intentReason,
                subjectHints = analysis.subjectHints,
                resourceCheckResult = "WRONG_RESOURCE:${resourceResult.reason}",
                evidenceChecked = evidenceChecked,
                route = null,
                fallbackReason = FallbackReason.WRONG_RESOURCE,
                outcome = PipelineOutcome.WRONG_RESOURCE,
                timings = StageTimings(
                    preprocessMs = preMs,
                    greetingCheckMs = greetMs,
                    inputGuardMs = guardMs,
                    queryAnalysisMs = analysisMs,
                    resourceCheckMs = resourceMs,
                    totalMs = elapsedMs(totalStart),
                ),
                stageNotes = notes,
            )
            return PipelineResult(
                answerCard = AnswerCard(
                    body = resourceResult.message,
                    fallbackReason = FallbackReason.WRONG_RESOURCE,
                    tryAnywayAvailable = false,
                    suggestedSubject = resourceResult.suggestedPack.subject,
                ),
                debugTrace = trace,
                outcome = PipelineOutcome.WRONG_RESOURCE,
            )
        }

        val fitsReason = (resourceResult as ResourceCheckResult.FitsActivePack).reason

        // Stage 4b: Exact / Near Textbook Text Matcher (active pack only, before intent routing)
        val bookMatch = com.education.offlineslm.retrieval.BookTextMatcher.match(
            question = pre.cleaned,
            repository = repositoryProvider(activePack),
            config = config,
        )
        if (bookMatch.matchType != com.education.offlineslm.retrieval.BookMatchType.NONE && !bookMatch.isExerciseOnly) {
            notes += "BookTextMatcher ${bookMatch.matchType} (${bookMatch.chunk?.chunkId}, score=${bookMatch.score})"
            val card = AnswerCard(
                body = bookMatch.verbatimBody,
                citations = listOfNotNull(bookMatch.citation),
                passages = listOfNotNull(bookMatch.passage),
            )
            val cardWithExerciseBanner = if (
            bookMatch.matchType != com.education.offlineslm.retrieval.BookMatchType.NONE &&
            bookMatch.isExerciseOnly
        ) {
            val citText = bookMatch.citation?.text ?: activePack.subject
            val banner = config.bookMatch.exerciseMatchPrefixTemplate.format(citText)
            card.copy(body = if (card.body.isBlank()) banner else "$banner\n${card.body}")
        } else {
            card
        }

        val trace = PipelineDebugTrace(
                originalInput = question,
                cleanedInput = pre.cleaned,
                segments = pre.segments,
                truncated = pre.truncated,
                activePackId = activePack.id,
                installedPackIds = installedIds,
                guardResult = "ALLOWED",
                scriptSpans = analysis.scriptSpans,
                intent = analysis.intent,
                intentReason = analysis.intentReason,
                subjectHints = analysis.subjectHints,
                resourceCheckResult = fitsReason,
                evidenceChecked = evidenceChecked,
                route = null,
                outcome = PipelineOutcome.ROUTED,
                bookMatch = bookMatch.matchType.name,
                bookMatchScore = bookMatch.score,
                bookMatchChunkId = bookMatch.chunk?.chunkId,
                timings = StageTimings(
                    preprocessMs = preMs,
                    greetingCheckMs = greetMs,
                    inputGuardMs = guardMs,
                    queryAnalysisMs = analysisMs,
                    resourceCheckMs = resourceMs,
                    totalMs = elapsedMs(totalStart),
                ),
                stageNotes = notes,
            )
            return PipelineResult(answerCard = card, debugTrace = trace, outcome = PipelineOutcome.ROUTED)
        }

        // Stage 5: Router by intent -> stage handler (with fall-through support)
        val routeStart = System.nanoTime()
        val targetRoute = router.routeIntent(analysis.intent)
        var finalRoute = targetRoute
        val routeChain = mutableListOf(targetRoute.name)
        val request = RouteRequest(
            question = pre.cleaned,
            activePack = activePack,
            installedPacks = installedPacks,
            analysis = analysis,
        )
        var mathOutput: MathStageOutput? = null
        var wordProblemOutput: WordProblemStageOutput? = null
        var tamilOutput: TamilLookupOutput? = null
        var conceptOutput: ConceptStageOutput? = null
        val card = when (targetRoute) {
            Route.MATH_ENGINE -> {
                val output = mathEngine.solveWithTrace(request)
                mathOutput = output
                output.answerCard
            }
            Route.WORD_PROBLEM -> {
                val output = wordProblemStage.solveWithTraceSuspend(
                    request = request,
                    onLoadingChanged = onLoadingChanged,
                )
                wordProblemOutput = output
                output.answerCard
            }
            Route.TAMIL_LOOKUP -> {
                val output = tamilLookup.lookupWithTrace(request)
                tamilOutput = output
                if (output.fallThroughToConcept) {
                    notes += "TAMIL_LOOKUP fell through to CONCEPT_RETRIEVAL (${output.lookupLane ?: "no_match"})."
                    finalRoute = Route.CONCEPT_RETRIEVAL
                    routeChain += Route.CONCEPT_RETRIEVAL.name
                    val cOut = conceptRetrieval.retrieveAndAnswerWithTraceSuspend(
                        request = request,
                        forceGenerateOnUncertain = forceGenerateOnUncertain,
                        onLoadingChanged = onLoadingChanged,
                    )
                    conceptOutput = cOut
                    cOut.answerCard
                } else {
                    output.answerCard
                }
            }
            Route.CONCEPT_RETRIEVAL -> {
                val cOut = conceptRetrieval.retrieveAndAnswerWithTraceSuspend(
                    request = request,
                    forceGenerateOnUncertain = forceGenerateOnUncertain,
                    onLoadingChanged = onLoadingChanged,
                )
                conceptOutput = cOut
                cOut.answerCard
            }
        }
        val routeMs = elapsedMs(routeStart)
        val lookupMs = tamilOutput?.lookupMs
        val lookupBudgetExceeded = lookupMs?.let { it > config.tamilLookup.lookupLatencyBudgetMs }
        val finalOutcome = if (card.fallbackReason == FallbackReason.WRONG_RESOURCE) {
            conceptOutput?.suggestedPack?.let { suggested ->
                notes += "Concept retrieval fallback WRONG_RESOURCE -> ${suggested.id}"
            }
            PipelineOutcome.WRONG_RESOURCE
        } else {
            PipelineOutcome.ROUTED
        }

        val cardWithExerciseBanner = if (
            bookMatch.matchType != com.education.offlineslm.retrieval.BookMatchType.NONE &&
            bookMatch.isExerciseOnly
        ) {
            val citText = bookMatch.citation?.text ?: activePack.subject
            val banner = config.bookMatch.exerciseMatchPrefixTemplate.format(citText)
            card.copy(body = if (card.body.isBlank()) banner else "$banner\n${card.body}")
        } else {
            card
        }

        val trace = PipelineDebugTrace(
            originalInput = question,
            cleanedInput = pre.cleaned,
            segments = pre.segments,
            truncated = pre.truncated,
            activePackId = activePack.id,
            installedPackIds = installedIds,
            guardResult = "ALLOWED",
            scriptSpans = analysis.scriptSpans,
            intent = analysis.intent,
            intentReason = analysis.intentReason,
            subjectHints = analysis.subjectHints,
            resourceCheckResult = fitsReason,
            evidenceChecked = evidenceChecked,
            route = finalRoute,
            routeChain = routeChain,
            lookupLane = tamilOutput?.lookupLane,
            matchedEntryKeys = tamilOutput?.matchedEntryKeys.orEmpty(),
            lookupMs = lookupMs,
            lookupBudgetExceeded = lookupBudgetExceeded,
            fallbackReason = card.fallbackReason,
            outcome = finalOutcome,
            mathTaskType = mathOutput?.taskType,
            mathStepCount = mathOutput?.stepCount,
            mathVerificationMethod = mathOutput?.verificationMethod,
            mathVerificationPassed = mathOutput?.verificationPassed,
            mathIsApproximate = mathOutput?.isApproximate,
            mathEngineMs = mathOutput?.engineMs,
            wordProblemTrace = wordProblemOutput?.trace,
            conceptTrace = conceptOutput?.trace,
            bookMatch = bookMatch.matchType.name,
            bookMatchScore = bookMatch.score.takeIf { bookMatch.matchType != com.education.offlineslm.retrieval.BookMatchType.NONE },
            bookMatchChunkId = bookMatch.chunk?.chunkId,
            timings = StageTimings(
                preprocessMs = preMs,
                greetingCheckMs = greetMs,
                inputGuardMs = guardMs,
                queryAnalysisMs = analysisMs,
                resourceCheckMs = resourceMs,
                routeMs = routeMs,
                totalMs = elapsedMs(totalStart),
            ),
            stageNotes = notes,
        )

        return PipelineResult(
            answerCard = cardWithExerciseBanner,
            debugTrace = trace,
            outcome = finalOutcome,
        )
    }

    private fun elapsedMs(startNanos: Long): Double =
        (System.nanoTime() - startNanos) / 1_000_000.0
}
