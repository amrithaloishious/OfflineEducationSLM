package com.education.offlineslm.pipeline

import com.education.offlineslm.math.MathEngine
import com.education.offlineslm.math.MathEngineResult

/**
 * Stage contracts for Pages 2 and 3 of the v3 architecture.
 * Phase 2 replaces the math engine stub with [DeterministicMathEngineStage].
 * Other stages remain stubs until later phases fill them in.
 */

/** Output from [MathEngineStage] carrying optional internal math trace metadata. */
data class MathStageOutput(
    val answerCard: AnswerCard,
    val taskType: String? = null,
    val stepCount: Int? = null,
    val verificationMethod: String? = null,
    val verificationPassed: Boolean? = null,
    val isApproximate: Boolean? = null,
    val engineMs: Double? = null,
)

/** Page 2 fallback helper: provides up to [limit] similar worked examples on UNSUPPORTED_MATH. */
interface SimilarExamplesProvider {
    fun findSimilar(question: String, limit: Int = 2): List<Citation>
}

/** Stub returning no similar examples. */
class EmptySimilarExamplesProvider : SimilarExamplesProvider {
    override fun findSimilar(question: String, limit: Int): List<Citation> = emptyList()
}

/** Page 2 Path A: Deterministic math engine (no SLM). */
interface MathEngineStage {
    fun solve(request: RouteRequest): AnswerCard
    fun solveWithTrace(request: RouteRequest): MathStageOutput = MathStageOutput(answerCard = solve(request))
}

/** Output from [WordProblemStage] carrying optional internal word-problem trace metadata. */
data class WordProblemStageOutput(
    val answerCard: AnswerCard,
    val trace: WordProblemTrace? = null,
)

/** Page 2 Path B: Word-problem setup (SLM grammar) + exact solver. */
interface WordProblemStage {
    fun solve(request: RouteRequest): AnswerCard

    fun solveWithTrace(request: RouteRequest): WordProblemStageOutput =
        WordProblemStageOutput(answerCard = solve(request))

    suspend fun solveWithTraceSuspend(
        request: RouteRequest,
        onLoadingChanged: (Boolean) -> Unit = {},
    ): WordProblemStageOutput = solveWithTrace(request)
}

/** Output from [TamilLookupStage] carrying internal lookup trace metadata and fall-through signal. */
data class TamilLookupOutput(
    val answerCard: AnswerCard,
    val lookupLane: String? = null,
    val matchedEntryKeys: List<String> = emptyList(),
    val fallThroughToConcept: Boolean = false,
    val lookupMs: Double? = null,
)

/** Page 3 Paths A & B: Tamil glossary/synonym lookup and lesson-fact table lookup (no SLM). */
interface TamilLookupStage {
    fun lookup(request: RouteRequest): AnswerCard
    fun lookupWithTrace(request: RouteRequest): TamilLookupOutput =
        TamilLookupOutput(answerCard = lookup(request))
}

/** Output from [ConceptRetrievalStage] carrying internal trace metadata and optional pack suggestion. */
data class ConceptStageOutput(
    val answerCard: AnswerCard,
    val trace: ConceptRetrievalTrace? = null,
    val suggestedPack: PackInfo? = null,
)

/** Page 3 Path C: Active-pack hybrid retrieval + gate + answer mode + output checks. */
interface ConceptRetrievalStage {
    fun retrieveAndAnswer(request: RouteRequest): AnswerCard

    fun retrieveAndAnswerWithTrace(
        request: RouteRequest,
        forceGenerateOnUncertain: Boolean = false,
    ): ConceptStageOutput = ConceptStageOutput(answerCard = retrieveAndAnswer(request))

    suspend fun retrieveAndAnswerWithTraceSuspend(
        request: RouteRequest,
        forceGenerateOnUncertain: Boolean = false,
        onLoadingChanged: (Boolean) -> Unit = {},
    ): ConceptStageOutput = retrieveAndAnswerWithTrace(request, forceGenerateOnUncertain)
}

/** Page 1 Stage 4: Cross-pack evidence comparison invoked after rule-based resource checks. */
interface PackEvidenceProvider {
    fun compareEvidence(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo>,
        analysis: QueryAnalysis,
    ): List<PackEvidence>
}

/** Real deterministic Phase 2 math engine stage (no SLM). */
class DeterministicMathEngineStage(
    private val engine: MathEngine = MathEngine(),
    private val similarExamplesProvider: SimilarExamplesProvider = EmptySimilarExamplesProvider(),
    private val maxSimilarExamples: Int = PipelineConfig.DEFAULT.tamilLookup.maxSimilarExamples,
) : MathEngineStage {
    override fun solve(request: RouteRequest): AnswerCard = solveWithTrace(request).answerCard

    override fun solveWithTrace(request: RouteRequest): MathStageOutput =
        when (val result = engine.solveText(request.question)) {
            is MathEngineResult.Solved -> MathStageOutput(
                answerCard = AnswerCard(
                    body = result.verbalizedBody,
                    steps = result.verbalizedSteps,
                    citations = emptyList(),
                    fallbackReason = null,
                    tryAnywayAvailable = false,
                    isApproximate = result.isApproximate,
                ),
                taskType = result.task.taskType,
                stepCount = result.steps.size,
                verificationMethod = result.verification.method,
                verificationPassed = result.verification.passed,
                isApproximate = result.isApproximate,
                engineMs = result.engineMs,
            )

            is MathEngineResult.Unsupported -> MathStageOutput(
                answerCard = AnswerCard(
                    body = result.friendlyMessage,
                    steps = emptyList(),
                    citations = similarExamplesProvider.findSimilar(request.question, limit = maxSimilarExamples),
                    fallbackReason = FallbackReason.UNSUPPORTED_MATH,
                    tryAnywayAvailable = false,
                ),
                taskType = result.taskType,
                stepCount = 0,
                verificationMethod = result.verification?.method,
                verificationPassed = result.verification?.passed,
                engineMs = result.engineMs,
            )
        }
}

// ---------- Default Phase 0/1 Stubs ----------

class StubMathEngineStage : MathEngineStage {
    override fun solve(request: RouteRequest): AnswerCard = AnswerCard(
        body = "Math engine is not implemented yet. Your ${request.analysis.intent.name.lowercase()} question reached the math engine route.",
        steps = listOf("Route reached: Math engine (deterministic, no model)"),
        fallbackReason = null,
        tryAnywayAvailable = false,
    )
}

class StubWordProblemStage : WordProblemStage {
    override fun solve(request: RouteRequest): AnswerCard = AnswerCard(
        body = "Word problem solver is not implemented yet. Your question reached the word problem route.",
        steps = listOf("Route reached: Word problem (equation setup + exact solver)"),
        fallbackReason = null,
        tryAnywayAvailable = false,
    )
}

class StubTamilLookupStage : TamilLookupStage {
    override fun lookup(request: RouteRequest): AnswerCard {
        val kind = when (request.analysis.intent) {
            Intent.DEFINITION -> "Tamil glossary/synonym lookup"
            Intent.LESSON_FACT -> "Tamil lesson fact table lookup"
            else -> "Tamil lookup"
        }
        return AnswerCard(
            body = "$kind is not implemented yet. Your question reached the Tamil lookup route.",
            steps = listOf("Route reached: $kind (verbatim, no model)"),
            fallbackReason = null,
            tryAnywayAvailable = false,
        )
    }
}

class StubConceptRetrievalStage : ConceptRetrievalStage {
    override fun retrieveAndAnswer(request: RouteRequest): AnswerCard = AnswerCard(
        body = "Concept retrieval is not implemented yet. Your question reached the concept retrieval route.",
        steps = listOf("Route reached: Concept retrieval (hybrid search + gate)"),
        fallbackReason = null,
        tryAnywayAvailable = false,
    )
}

/** Stub returning no evidence for all packs. */
class NoOpPackEvidenceProvider : PackEvidenceProvider {
    override fun compareEvidence(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo>,
        analysis: QueryAnalysis,
    ): List<PackEvidence> = emptyList()
}
