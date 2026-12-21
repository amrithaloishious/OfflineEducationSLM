package com.education.offlineslm.tamil

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.InMemoryPackRepository
import com.education.offlineslm.pack.LessonRecord
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackMeta
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TamilRoutesAndPipelineTest {

    private val tamilMeta = PackMeta(
        packId = "tn_std10_tamil_fixture",
        displayName = "Class 10 Tamil",
        subject = "Tamil",
        language = "ta",
        gradeClass = "10",
        embedderId = "granite-fixture",
        subjectKeywords = setOf("tamil", "தமிழ்", "கவிதை", "பொருள்", "ஆசிரியர்"),
        schemaVersion = 3,
    )

    private val lessons = listOf(
        LessonRecord(
            lessonId = "ta_l01",
            titleTa = "அன்னை மொழியே",
            titleEn = "Annai mozhiye",
            author = "பாவலரேறு பெருஞ்சித்திரனார்",
            genre = "கவிதைப்பேழை",
            chapter = "இயல் 1: அமுத ஊற்று",
            firstPage = 2,
        ),
        LessonRecord(
            lessonId = "ta_l02",
            titleTa = "காற்றே வா!",
            titleEn = "Kaatra vaa",
            author = "பாரதியார்",
            genre = "கவிதைப்பேழை",
            chapter = "இயல் 2: உயிரின் ஓசை",
            firstPage = 28,
        ),
    )

    private val glossary = listOf(
        GlossaryEntry(
            entryId = "g_vayal",
            term = "வயல்",
            meaningTa = "பயிர் விளைவிக்கும் நிலம்",
            meaningEn = "Paddy Field",
            lessonId = "ta_l01",
            page = 3,
            synonyms = listOf("கழனி", "செய்"),
        ),
        GlossaryEntry(
            entryId = "g_parithi",
            term = "பரிதி",
            meaningTa = "பகலில் ஒளி தரும் விண்மீன்",
            meaningEn = "Sun",
            lessonId = "ta_l01",
            page = 4,
            synonyms = listOf("கதிரவன்", "ஞாயிறு"),
        ),
        GlossaryEntry(
            entryId = "g_kodu_1",
            term = "கோடு",
            meaningTa = "மலை",
            meaningEn = "Mountain",
            lessonId = "ta_l02",
            page = 29,
            synonyms = listOf("குன்று"),
        ),
        GlossaryEntry(
            entryId = "g_kodu_2",
            term = "கோடு",
            meaningTa = "மரக்கிளை",
            meaningEn = "Branch",
            lessonId = "ta_l01",
            page = 6,
            synonyms = listOf("கிளை"),
        ),
    )

    private val chunks = listOf(
        PackChunk(
            chunkId = "c_saru",
            lessonId = "ta_l01",
            chapter = "இயல் 1: அமுத ஊற்று",
            section = "உரைநடை",
            page = 6,
            contentLanguage = "ta",
            text = "காய்ந்த தாள் சண்டு எனப்படும். தாவரங்களின் காய்ந்த இலை சருகு என அழைக்கப்படுகிறது.",
            chunkType = ChunkType.CONCEPT,
        ),
        PackChunk(
            chunkId = "c_qa_ignore",
            lessonId = "ta_l01",
            chapter = "இயல் 1",
            section = "Q&A",
            page = 19,
            contentLanguage = "ta",
            text = "விண்வெளி என்பது புத்தகத்தில் இல்லாத எடுத்துக்காட்டு.",
            chunkType = ChunkType.QA,
        ),
    )

    private val repo = InMemoryPackRepository(
        meta = tamilMeta,
        chunks = chunks,
        lessons = lessons,
        glossaryEntries = glossary,
    )

    private val tamilPack = tamilMeta.toPackInfo()
    private val config = PipelineConfig.DEFAULT.tamilLookup

    // ---- Definition Route Tests ----

    @Test
    fun `exact glossary match returns verbatim meaning English gloss synonyms and readable citation`() {
        val out = TamilDefinitionRoute.run("‘பரிதி’ பொருள் யாது?", repo, config)
        assertEquals("exact", out.lookupLane)
        assertTrue(out.matchedEntryKeys.contains("g_parithi"))
        assertTrue(out.answerCard.body.contains("பகலில் ஒளி தரும் விண்மீன்"))
        assertTrue(out.answerCard.body.contains("Sun"))
        assertTrue(out.answerCard.body.contains("கதிரவன்"))
        assertTrue(out.answerCard.citations.any { it.text.contains("Class 10 Tamil") && it.text.contains("p.4") })
        assertFalse(out.answerCard.body.contains("g_parithi"))
    }

    @Test
    fun `reverse synonym lookup maps கழனி to வயல் verbatim`() {
        val out = TamilDefinitionRoute.run("‘கழனி’ பொருள் என்ன?", repo, config)
        assertEquals("reverse", out.lookupLane)
        assertTrue(out.matchedEntryKeys.contains("g_vayal"))
        assertTrue(out.answerCard.body.contains("கழனி → வயல்"))
        assertTrue(out.answerCard.body.contains("பயிர் விளைவிக்கும் நிலம்"))
    }

    @Test
    fun `multi-term query returns one block per term`() {
        val out = TamilDefinitionRoute.run("‘கழனி’, ‘பரிதி’ ஆகிய சொற்களின் பொருள் யாது?", repo, config)
        assertTrue(out.answerCard.body.contains("வயல்"))
        assertTrue(out.answerCard.body.contains("பரிதி"))
        assertEquals(2, out.matchedEntryKeys.size)
        val lane = out.lookupLane.orEmpty()
        assertTrue(lane.contains("reverse") && lane.contains("exact"))
    }

    @Test
    fun `ambiguous term lists all glossary entries verbatim`() {
        val out = TamilDefinitionRoute.run("‘கோடு’ பொருள் என்ன?", repo, config)
        assertEquals("exact", out.lookupLane)
        assertEquals(2, out.matchedEntryKeys.size)
        assertTrue(out.answerCard.body.contains("மலை"))
        assertTrue(out.answerCard.body.contains("மரக்கிளை"))
    }

    @Test
    fun `term not in glossary falls back to best sentence in concept chunk verbatim`() {
        val out = TamilDefinitionRoute.run("‘சருகு’ பொருள் என்ன?", repo, config)
        assertEquals("keyword", out.lookupLane)
        assertEquals(listOf("c_saru"), out.matchedEntryKeys)
        assertEquals("தாவரங்களின் காய்ந்த இலை சருகு என அழைக்கப்படுகிறது.", out.answerCard.body)
        assertFalse(out.answerCard.body.contains("சண்டு"))
        assertTrue(out.answerCard.citations.first().text.contains("p.6"))
    }

    @Test
    fun `unknown term returns NOT_COVERED without unrelated passages`() {
        val out = TamilDefinitionRoute.run("‘விண்வெளி’ பொருள் என்ன?", repo, config)
        assertEquals("not_covered", out.lookupLane)
        assertEquals(FallbackReason.NOT_COVERED, out.answerCard.fallbackReason)
        assertTrue(out.answerCard.citations.isEmpty())
        assertTrue(out.matchedEntryKeys.isEmpty())
    }

    // ---- Lesson Fact Route Tests ----

    @Test
    fun `lesson fact answers author first for Tamil quoted title`() {
        val out = TamilLessonFactRoute.run("‘காற்றே வா!’ கவிதையின் ஆசிரியர் யார்?", repo, config)
        assertFalse(out.fallThroughToConcept)
        assertEquals("lesson_table", out.lookupLane)
        assertEquals(listOf("ta_l02"), out.matchedEntryKeys)
        assertEquals("Author: பாரதியார்", out.answerCard.body)
        assertTrue(out.answerCard.steps.any { it.contains("Genre: கவிதைப்பேழை") })
        assertTrue(out.answerCard.steps.any { it.contains("Page: 28") })
        assertFalse(out.answerCard.body.contains("ta_l02"))
    }

    @Test
    fun `lesson fact matches English title and genre field`() {
        val out = TamilLessonFactRoute.run("What is the genre of 'Annai mozhiye'?", repo, config)
        assertFalse(out.fallThroughToConcept)
        assertEquals("Genre: கவிதைப்பேழை", out.answerCard.body)
        assertTrue(out.answerCard.steps.any { it.contains("Author: பாவலரேறு பெருஞ்சித்திரனார்") })
    }

    @Test
    fun `lesson fact with no matching title signals fall-through to CONCEPT_RETRIEVAL`() {
        val out = TamilLessonFactRoute.run("‘சிலப்பதிகாரம்’ பாடலின் ஆசிரியர் யார்?", repo, config)
        assertTrue(out.fallThroughToConcept)
        assertEquals("no_lesson_match", out.lookupLane)
        assertTrue(out.matchedEntryKeys.isEmpty())
    }

    // ---- Pipeline End-to-End Tests ----

    @Test
    fun `pipeline records routeChain lookupLane matchedEntryKeys and lookupMs on Tamil lookup and fall-through`() {
        val pipeline = Pipeline(
            tamilLookup = TamilLookupStageImpl(
                repositoryProvider = { if (it.id == tamilPack.id) repo else null },
                config = config,
            ),
        )

        val defRes = pipeline.run("‘கழனி’ பொருள் என்ன?", tamilPack, listOf(tamilPack))
        assertEquals(PipelineOutcome.ROUTED, defRes.outcome)
        assertEquals(Route.TAMIL_LOOKUP, defRes.debugTrace.route)
        assertEquals(listOf("TAMIL_LOOKUP"), defRes.debugTrace.routeChain)
        assertEquals("reverse", defRes.debugTrace.lookupLane)
        assertEquals(listOf("g_vayal"), defRes.debugTrace.matchedEntryKeys)
        assertNotNull(defRes.debugTrace.lookupMs)
        assertTrue(defRes.debugTrace.toJson().contains("\"routeChain\""))

        val fallRes = pipeline.run("‘சிலப்பதிகாரம்’ பாடலின் ஆசிரியர் யார்?", tamilPack, listOf(tamilPack))
        assertEquals(PipelineOutcome.ROUTED, fallRes.outcome)
        assertEquals(Route.CONCEPT_RETRIEVAL, fallRes.debugTrace.route)
        assertEquals(listOf("TAMIL_LOOKUP", "CONCEPT_RETRIEVAL"), fallRes.debugTrace.routeChain)
        assertEquals("no_lesson_match", fallRes.debugTrace.lookupLane)
    }
}
