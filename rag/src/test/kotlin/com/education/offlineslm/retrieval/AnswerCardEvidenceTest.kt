package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.InMemoryPackRepository
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackMeta
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.QueryAnalyzer
import com.education.offlineslm.tamil.TamilLookupStageImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AnswerCardEvidenceTest {

    private val mathMeta = PackMeta(
        packId = "math_pack",
        displayName = "Class 10 Math",
        subject = "Math",
        language = "en",
        gradeClass = "10",
        embedderId = "none",
        subjectKeywords = setOf("math", "arithmetic", "progression", "common", "difference"),
        schemaVersion = 3,
    )

    private val tamilMeta = PackMeta(
        packId = "tamil_pack",
        displayName = "Class 10 Tamil",
        subject = "Tamil",
        language = "ta",
        gradeClass = "10",
        embedderId = "none",
        subjectKeywords = setOf("tamil", "தமிழ்", "செய்யுள்"),
        schemaVersion = 3,
    )

    @Test
    fun `common difference question selects headline with positive negative or zero and never NOT_COVERED when passages exist`() {
        val mathRepo = InMemoryPackRepository(
            meta = mathMeta,
            chunks = listOf(
                PackChunk(
                    chunkId = "ap_1",
                    chapter = "Chapter 5: Arithmetic Progressions",
                    section = "5.2",
                    page = 95,
                    contentLanguage = "en",
                    chunkType = ChunkType.CONCEPT,
                    text = "An arithmetic progression is a list of numbers in which each term is obtained by adding a fixed number d to the preceding term. " +
                        "Remember that common difference can be positive, negative or zero. " +
                        "For example, in 2, 4, 6, 8, the common difference is 2.",
                ),
            ),
        )

        val notFoundSlm = object : ConceptSlm {
            override val isAvailable: Boolean = true
            override val isLoaded: Boolean = true
            override fun countTokens(text: String): Int = text.split(Regex("\\s+")).size
            override suspend fun generate(
                request: SlmGenerationRequest,
                onLoadingChanged: (Boolean) -> Unit,
                onToken: (String) -> Unit,
            ): SlmGenerationResult = SlmGenerationResult("NOT_FOUND", 10.0, 20.0, 50)
        }

        val pipeline = Pipeline(
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { mathRepo },
                slm = notFoundSlm,
            ),
        )

        val res = pipeline.run("is common difference positive or negative?", mathMeta.toPackInfo(), forceGenerateOnUncertain = true)
        assertNotEquals(FallbackReason.NOT_COVERED, res.answerCard.fallbackReason)
        assertEquals(FallbackReason.ANSWER_REJECTED, res.answerCard.fallbackReason)
        assertTrue(res.answerCard.passages.isNotEmpty(), "Expected passages on AnswerCard")
        val headline = res.answerCard.passages.first().bestSentence
        assertTrue(
            headline.contains("positive, negative or zero", ignoreCase = true),
            "Expected headline to contain 'positive, negative or zero', got: $headline",
        )
    }

    @Test
    fun `bare Tamil term செய்யுள் routes to DEFINITION and never picks நேரிசை வெண்பா headline`() {
        val analysis = QueryAnalyzer().analyze("செய்யுள்")
        assertEquals(Intent.DEFINITION, analysis.intent)

        val tamilRepoNoGlossary = InMemoryPackRepository(
            meta = tamilMeta,
            chunks = listOf(
                PackChunk(
                    chunkId = "ta_poem_ex",
                    chapter = "இயல் 2",
                    section = "செய்யுள்",
                    page = 34,
                    contentLanguage = "ta",
                    chunkType = ChunkType.CONCEPT,
                    text = "இப்பாடலில் நேரிசை வெண்பா இலக்கணம் அமைந்துள்ளது. செய்யுள் என்பது எதுகை மோனை இயைபு முதலிய தொடை நயங்களுடன் அமையப்பெற்ற பாடல் வடிவம் ஆகும்.",
                ),
            ),
            glossaryEntries = emptyList(),
        )

        val pipeline = Pipeline(
            tamilLookup = TamilLookupStageImpl(repositoryProvider = { tamilRepoNoGlossary }),
            conceptRetrieval = ConceptRetrievalStageImpl(repositoryProvider = { tamilRepoNoGlossary }),
        )

        val res = pipeline.run("செய்யுள்", tamilMeta.toPackInfo())
        assertFalse(res.answerCard.body.contains("நேரிசை வெண்பா"), "Headline must not be about நேரிசை வெண்பா: ${res.answerCard.body}")
        assertTrue(res.answerCard.passages.isNotEmpty(), "Expected passages to be shown")
    }

    @Test
    fun `context builder trims mid-word start and drops garbled chunks`() {
        assertTrue(ConceptContextBuilder.isGarbledChunk("HCF(,,)"))
        assertEquals(
            "This is a clean sentence.",
            BestSentenceSelector.trimMidWordStart("broken start of chunk. This is a clean sentence."),
        )
    }
}
