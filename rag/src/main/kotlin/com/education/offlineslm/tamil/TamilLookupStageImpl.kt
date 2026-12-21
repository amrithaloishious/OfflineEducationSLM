package com.education.offlineslm.tamil

import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.RouteRequest
import com.education.offlineslm.pipeline.TamilLookupOutput
import com.education.offlineslm.pipeline.TamilLookupStage

/**
 * Real deterministic Phase 4 implementation of [TamilLookupStage] (no model).
 * Handles [Intent.DEFINITION] (glossary/synonym/reverse/keyword) and [Intent.LESSON_FACT]
 * (lesson metadata table with fall-through to `CONCEPT_RETRIEVAL` when no title matches).
 */
class TamilLookupStageImpl(
    private val repositoryProvider: (PackInfo) -> PackRepository?,
    private val config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
) : TamilLookupStage {

    override fun lookup(request: RouteRequest): AnswerCard = lookupWithTrace(request).answerCard

    override fun lookupWithTrace(request: RouteRequest): TamilLookupOutput {
        val repo = repositoryProvider(request.activePack)
        if (repo == null) {
            return TamilLookupOutput(
                answerCard = AnswerCard(
                    body = config.notCoveredMessage,
                    fallbackReason = FallbackReason.NOT_COVERED,
                    tryAnywayAvailable = false,
                ),
                lookupLane = "no_pack",
                matchedEntryKeys = emptyList(),
                fallThroughToConcept = false,
                lookupMs = 0.0,
            )
        }

        return when (request.analysis.intent) {
            Intent.LESSON_FACT -> TamilLessonFactRoute.run(request.question, repo, config)
            Intent.DEFINITION -> TamilDefinitionRoute.run(request.question, repo, config)
            else -> TamilDefinitionRoute.run(request.question, repo, config)
        }
    }
}
