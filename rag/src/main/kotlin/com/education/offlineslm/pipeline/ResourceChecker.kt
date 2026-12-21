package com.education.offlineslm.pipeline

/**
 * Stage 4: Resource check.
 * 1. Rules first:
 *    - Math symbols (with digits) or pure math intent in a Tamil pack -> WRONG_RESOURCE (suggest Math).
 *    - Tamil script (letters, NOT Tamil digits) in a Math pack -> WRONG_RESOURCE (suggest Tamil).
 * 2. Then cross-pack evidence comparison via [PackEvidenceProvider] (stub returns no evidence in Phase 0/1).
 */
class ResourceChecker(
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
    private val evidenceProvider: PackEvidenceProvider = NoOpPackEvidenceProvider(),
) {
    fun check(
        question: String,
        activePack: PackInfo,
        installedPacks: List<PackInfo>,
        analysis: QueryAnalysis,
    ): Pair<ResourceCheckResult, Boolean> {
        val mathPack = installedPacks.firstOrNull { it.isMathPack } ?: PipelineConfig.DEFAULT_MATH_PACK
        val tamilPack = installedPacks.firstOrNull { it.isTamilPack } ?: PipelineConfig.DEFAULT_TAMIL_PACK

        // Rule 1: Real math expression inside the Tamil pack (not incidental digits/hyphens like CRISPR-Cas9).
        if (activePack.isTamilPack && isClearlyMathForTamilPack(question, analysis)) {
            val subjectName = mathPack.subject.ifBlank { config.defaultMathPackName }
            return ResourceCheckResult.WrongResource(
                suggestedPack = mathPack,
                message = config.wrongResourceTemplate.format(subjectName, subjectName),
                reason = "rule_math_in_tamil_pack",
            ) to false
        }

        // Rule 2: Tamil script letters inside the Math pack.
        // Note: Tamil digits (U+0BE6–U+0BEF) are classified as ScriptType.DIGIT, not TAMIL,
        // so pure Tamil-digit arithmetic like "௧௨ + ௩" stays in the Math pack.
        // Explicit Tamil-phrased deterministic math queries (e.g. "பகாக் காரணிப்படுத்துக 84")
        // also stay in the Math pack so they reach MATH_ENGINE instead of the Tamil literature pack.
        if (activePack.isMathPack && analysis.hasTamil &&
            analysis.intent !in setOf(Intent.CALCULATION, Intent.EQUATION)
        ) {
            val subjectName = tamilPack.subject.ifBlank { config.defaultTamilPackName }
            return ResourceCheckResult.WrongResource(
                suggestedPack = tamilPack,
                message = config.wrongResourceTemplate.format(subjectName, subjectName),
                reason = "rule_tamil_in_math_pack",
            ) to false
        }

        // Step 2: Cross-pack evidence comparison (stub returns emptyList() in Phase 0/1).
        if (config.enableEvidenceCheck && installedPacks.size > 1) {
            val evidence = evidenceProvider.compareEvidence(
                question = question,
                activePack = activePack,
                installedPacks = installedPacks,
                analysis = analysis,
            )
            if (evidence.isNotEmpty()) {
                val activeScore = evidence.firstOrNull { it.pack.id == activePack.id }?.score ?: 0.0
                val bestOther = evidence
                    .filter { it.pack.id != activePack.id }
                    .maxByOrNull { it.score }

                if (bestOther != null &&
                    bestOther.score >= config.gateThresholds.minCrossPackEvidenceScore &&
                    bestOther.score - activeScore >= config.gateThresholds.crossPackEvidenceMargin
                ) {
                    val subjectName = bestOther.pack.subject
                    return ResourceCheckResult.WrongResource(
                        suggestedPack = bestOther.pack,
                        message = config.wrongResourceTemplate.format(subjectName, subjectName),
                        reason = "evidence_other_pack_better",
                    ) to true
                }
            }
            return ResourceCheckResult.FitsActivePack("fits_active_pack_after_evidence") to true
        }

        return ResourceCheckResult.FitsActivePack("fits_active_pack") to false
    }

    private fun isClearlyMathForTamilPack(question: String, analysis: QueryAnalysis): Boolean {
        val hasRealExpr = QueryAnalyzer.hasRealMathExpression(question)
        if (analysis.hasTamil) {
            // Require a real math expression (operator between operands or equation) AND math intent.
            return hasRealExpr && analysis.hasDigits &&
                analysis.intent in setOf(Intent.CALCULATION, Intent.EQUATION)
        }
        return (hasRealExpr && analysis.hasDigits) ||
            analysis.intent in setOf(Intent.CALCULATION, Intent.EQUATION, Intent.WORD_PROBLEM)
    }
}
