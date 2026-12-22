package com.education.offlineslm.pipeline

/**
 * Classified student question intent from Stage 3 (Query Analysis).
 */
enum class Intent {
    CALCULATION,
    EQUATION,
    WORD_PROBLEM,
    DEFINITION,
    LESSON_FACT,
    CONCEPT,
}

/**
 * Target execution route selected by Stage 5 (Router by intent).
 */
enum class Route {
    MATH_ENGINE,
    WORD_PROBLEM,
    TAMIL_LOOKUP,
    CONCEPT_RETRIEVAL,
}

/**
 * Internal fallback reason codes.
 * Invariant: never display these enum names directly in student-facing UI;
 * show friendly localized text from string resources and reserve codes for the debug panel.
 */
enum class FallbackReason {
    WRONG_RESOURCE,
    NOT_COVERED,
    UNSUPPORTED_MATH,
    UNCERTAIN,
    ANSWER_REJECTED,
    ERROR,
}

/**
 * High-level outcome of running the front pipeline.
 */
enum class PipelineOutcome {
    EMPTY_INPUT,
    GREETING,
    SHORT_INPUT,
    MULTI_QUESTION,
    REFUSED_PROMPT_INJECTION,
    REFUSED_UNSAFE,
    REFUSED_OFF_TOPIC,
    WRONG_RESOURCE,
    ROUTED,
}

/**
 * Student-facing citation containing readable text only (no internal chunk/pack IDs).
 * Example: "Class 10 Tamil › Lesson 1 › p.14"
 */
data class Citation(
    val text: String,
) {
    override fun toString(): String = text

    companion object {
        fun format(
            resourceName: String,
            lessonOrChapter: String? = null,
            page: Int? = null,
        ): Citation {
            val parts = buildList {
                if (resourceName.isNotBlank()) add(resourceName.trim())
                if (!lessonOrChapter.isNullOrBlank()) add(lessonOrChapter.trim())
                if (page != null && page > 0) add("p.$page")
            }
            return Citation(parts.joinToString(" › "))
        }
    }
}

/**
 * A single textbook passage shown under "From the book" on an [AnswerCard].
 */
data class BookPassage(
    val snippet: String,
    val fullText: String,
    val bestSentence: String = "",
    val citation: Citation? = null,
)

/**
 * Student-facing answer payload returned by the pipeline and every route handler.
 */
data class AnswerCard(
    val body: String,
    val steps: List<String> = emptyList(),
    val citations: List<Citation> = emptyList(),
    val passages: List<BookPassage> = emptyList(),
    val fallbackReason: FallbackReason? = null,
    val tryAnywayAvailable: Boolean = false,
    val suggestedSubject: String? = null,
    val isApproximate: Boolean = false,
    val canShowMore: Boolean = false,
    val fullBody: String? = null,
)

/**
 * Metadata describing an installed textbook/resource pack.
 */
data class PackInfo(
    val id: String,
    val subject: String,
    val language: String,
    val subjectKeywords: Set<String> = emptySet(),
) {
    val normalizedSubject: String get() = subject.trim().lowercase()
    val normalizedLanguage: String get() = language.trim().lowercase()
    val isTamilPack: Boolean
        get() = normalizedLanguage in setOf("ta", "tamil") || "tamil" in normalizedSubject
    val isMathPack: Boolean
        get() = "math" in normalizedSubject
}

/**
 * Script / token category produced by script span detection.
 */
enum class ScriptType {
    TAMIL,
    ENGLISH,
    DIGIT,
    MATH_SYMBOL,
    OTHER,
}

/**
 * Contiguous span of characters sharing a [ScriptType].
 */
data class ScriptSpan(
    val type: ScriptType,
    val text: String,
    val start: Int,
    val end: Int,
)

/**
 * Output of Stage 1 (Pre-process).
 */
data class PreprocessedInput(
    val original: String,
    val cleaned: String,
    val segments: List<String>,
    val originalLength: Int,
    val truncated: Boolean,
)

/**
 * Output of Stage 2 (Input guard).
 */
sealed interface GuardResult {
    data object Allowed : GuardResult
    data class Refused(
        val kind: RefusalKind,
        val reason: String,
        val matchedRule: String? = null,
    ) : GuardResult
}

enum class RefusalKind {
    PROMPT_INJECTION,
    UNSAFE,
    OFF_TOPIC,
}

/**
 * Output of Stage 3 (Query analysis).
 */
data class QueryAnalysis(
    val scriptSpans: List<ScriptSpan>,
    val hasTamil: Boolean,
    val hasEnglish: Boolean,
    val hasDigits: Boolean,
    val hasMathSymbols: Boolean,
    val intent: Intent,
    val intentReason: String,
    val subjectHints: Set<String>,
)

/**
 * Output of cross-pack evidence comparison (stubbed in Phase 0/1).
 */
data class PackEvidence(
    val pack: PackInfo,
    val score: Double,
    val matchedChunks: Int = 0,
)

/**
 * Output of Stage 4 (Resource check).
 */
sealed interface ResourceCheckResult {
    data class FitsActivePack(
        val reason: String = "fits_active_pack",
    ) : ResourceCheckResult

    data class WrongResource(
        val suggestedPack: PackInfo,
        val message: String,
        val reason: String,
    ) : ResourceCheckResult
}

/**
 * Context passed to route stage handlers.
 */
data class RouteRequest(
    val question: String,
    val activePack: PackInfo,
    val installedPacks: List<PackInfo>,
    val analysis: QueryAnalysis,
)

/**
 * Final result emitted by [Pipeline.run].
 */
data class PipelineResult(
    val answerCard: AnswerCard,
    val debugTrace: PipelineDebugTrace,
    val outcome: PipelineOutcome,
)
