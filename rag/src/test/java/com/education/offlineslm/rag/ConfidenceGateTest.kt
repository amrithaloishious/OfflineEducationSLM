package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.ScoredChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfidenceGateTest {

    private val gate = ConfidenceGate(
        ConfidenceGateConfig(
            minVectorScoreSameLang = 0.35f,
            highVectorScoreSameLang = 0.55f,
            minVectorScoreCrossLang = 0.30f,
            highVectorScoreCrossLang = 0.48f,
            minRrfScore = 0.010f,
            highRrfScore = 0.020f
        )
    )

    @Test
    fun evaluate_emptyChunks_returnsLow() {
        val decision = gate.evaluate(emptyList(), isCrossLanguage = false)
        assertEquals(ConfidenceLevel.LOW, decision.level)
        assertFalse(decision.passed)
        assertFalse(decision.needsFeedback)
    }

    @Test
    fun evaluate_highConfidence_returnsHighWithoutFeedback() {
        val strongChunk = ScoredChunk(
            chunkId = "c1",
            text = "Sample",
            keywordScore = 4.2f,
            vectorScore = 0.80f,
            rrfScore = 0.032f
        )
        val decision = gate.evaluate(
            chunks = listOf(strongChunk),
            isCrossLanguage = false,
            keywordTop5Ids = setOf("c1"),
            vectorTop5Ids = setOf("c1"),
            vectorTopScoreGap = 0.10f,
            hasKeywordEvidence = true
        )
        assertEquals(ConfidenceLevel.HIGH, decision.level)
        assertTrue(decision.passed)
        assertFalse(decision.needsFeedback)
    }

    @Test
    fun evaluate_moderateConfidence_returnsUncertainWithFeedback() {
        val moderateChunk = ScoredChunk(
            chunkId = "c1",
            text = "Sample",
            keywordScore = 2.0f,
            vectorScore = 0.45f,
            rrfScore = 0.016f
        )
        val decision = gate.evaluate(
            chunks = listOf(moderateChunk),
            isCrossLanguage = false,
            keywordTop5Ids = setOf("c1"),
            vectorTop5Ids = setOf("c2"),
            vectorTopScoreGap = 0.02f,
            hasKeywordEvidence = true
        )
        assertEquals(ConfidenceLevel.UNCERTAIN, decision.level)
        assertTrue(decision.passed)
        assertTrue(decision.needsFeedback)
    }

    @Test
    fun evaluate_flatVectorWithoutKeywordEvidence_returnsLow() {
        val outOfDomainChunk = ScoredChunk(
            chunkId = "c1",
            text = "Sample",
            keywordScore = null,
            vectorScore = 0.865f,
            rrfScore = 0.0164f
        )
        val decision = gate.evaluate(
            chunks = listOf(outOfDomainChunk),
            isCrossLanguage = false,
            keywordTop5Ids = emptySet(),
            vectorTop5Ids = setOf("c1", "c2", "c3"),
            vectorTopScoreGap = 0.015f,
            hasKeywordEvidence = false
        )
        assertEquals(ConfidenceLevel.LOW, decision.level)
        assertFalse(decision.passed)
    }

    @Test
    fun evaluate_sameVsCrossLanguageVectorThreshold() {
        val borderlineChunk = ScoredChunk(
            chunkId = "c1",
            text = "Sample",
            vectorScore = 0.32f,
            rrfScore = 0.016f
        )

        val sameLang = gate.evaluate(listOf(borderlineChunk), isCrossLanguage = false)
        assertEquals(ConfidenceLevel.LOW, sameLang.level)
        assertFalse(sameLang.passed)

        val crossLang = gate.evaluate(listOf(borderlineChunk), isCrossLanguage = true)
        assertEquals(ConfidenceLevel.UNCERTAIN, crossLang.level)
        assertTrue(crossLang.passed)
        assertTrue(crossLang.needsFeedback)
    }

    @Test
    fun evaluate_lowRrfScore_returnsLow() {
        val weakRrf = ScoredChunk(
            chunkId = "c1",
            text = "Sample",
            vectorScore = 0.80f,
            rrfScore = 0.005f
        )
        val decision = gate.evaluate(listOf(weakRrf), isCrossLanguage = false)
        assertEquals(ConfidenceLevel.LOW, decision.level)
        assertFalse(decision.passed)
    }
}
