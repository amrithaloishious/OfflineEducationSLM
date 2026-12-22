package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.InMemoryPackRepository
import com.education.offlineslm.pack.InMemoryPackVectorStore
import com.education.offlineslm.pack.LessonRecord
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackMeta
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.GoldenSetLoader
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.QueryAnalyzer
import com.education.offlineslm.pipeline.Route
import com.education.offlineslm.tamil.TamilLookupStageImpl
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConceptRetrievalAndModeTest {

    // Orthogonal unit basis vectors (dim=4) for deterministic cosine similarity tests
    private fun basis(idx: Int, scale: Float = 1.0f): FloatArray {
        val arr = FloatArray(4)
        arr[idx] = scale
        return arr
    }

    private fun mix(a: Int, wa: Float, b: Int, wb: Float): FloatArray {
        val arr = FloatArray(4)
        arr[a] = wa
        arr[b] = wb
        val norm = kotlin.math.sqrt(arr.sumOf { (it * it).toDouble() }).toFloat()
        if (norm > 0f) {
            for (i in arr.indices) arr[i] /= norm
        }
        return arr
    }

    private val tamilMeta = PackMeta(
        packId = "tn_std10_tamil_test",
        displayName = "Class 10 Tamil",
        subject = "Tamil",
        language = "ta",
        gradeClass = "10",
        embedderId = "fake-4d",
        subjectKeywords = setOf("tamil", "தமிழ்", "விருந்தோம்பல்", "காற்று", "கவிதை"),
        schemaVersion = 3,
    )

    private val mathMeta = PackMeta(
        packId = "tn_std10_math_test",
        displayName = "Class 10 Math",
        subject = "Math",
        language = "en",
        gradeClass = "10",
        embedderId = "fake-4d",
        subjectKeywords = setOf("math", "euclid", "polynomial", "theorem", "division", "lemma"),
        schemaVersion = 3,
    )

    private val tamilLessons = listOf(
        LessonRecord("ta_l03", "விருந்தோம்பல்", "Hospitality", "முனைப்பாடியார்", "உரைநடை", "இயல் 3: கூட்டாஞ்சோறு", 52),
    )

    private val mathLessons = listOf(
        LessonRecord("ma_l02", "", "Numbers and Sequences", "", "Textbook", "Chapter 2", 40),
    )

    private val tamilGlossary = listOf(
        GlossaryEntry(
            entryId = "g_virunthu",
            term = "விருந்து",
            meaningTa = "புதியவராக வீட்டிற்கு வருபவரை அன்புடன் உபசரிப்பது",
            meaningEn = "hospitality",
            lessonId = "ta_l03",
            page = 52,
            synonyms = listOf("விருந்தோம்பல்", "உபசரிப்பு"),
        ),
    )

    private val tamilChunks = listOf(
        PackChunk(
            chunkId = "ta_c1",
            lessonId = "ta_l03",
            chapter = "இயல் 3: கூட்டாஞ்சோறு",
            section = "உரைநடை",
            page = 52,
            contentLanguage = "ta",
            text = "தமிழர் பண்பாட்டில் விருந்தோம்பல் மிக உயர்ந்த அறமாகப் போற்றப்படுகிறது. இல்லத்திற்கு வரும் புதியவர்களை இன்முகத்துடன் வரவேற்று உணவளிப்பதே விருந்து ஆகும்.",
            chunkType = ChunkType.CONCEPT,
            titleEn = "", // Intentionally empty like real tamil_pack_v3.sqlite
            summaryEn = "",
        ),
        PackChunk(
            chunkId = "ta_c2",
            lessonId = "ta_l03",
            chapter = "இயல் 3: கூட்டாஞ்சோறு",
            section = "பாடல்",
            page = 54,
            contentLanguage = "ta",
            text = "மருந்தே ஆயினும் விருந்தோடு உண் என்பது அவ்வையார் வாக்கு. இது விருந்தோம்பலின் சிறப்பை உணர்த்துகிறது.",
            chunkType = ChunkType.EXAMPLE,
            titleEn = "",
            summaryEn = "",
        ),
        PackChunk(
            chunkId = "ta_ex1",
            lessonId = "ta_l03",
            chapter = "இயல் 3",
            section = "பயிற்சி",
            page = 58,
            contentLanguage = "ta",
            text = "பயிற்சி:\n1. விருந்தோம்பல் குறித்து எழுதுக.\n2. சான்று தருக.",
            chunkType = ChunkType.EXERCISE,
        ),
        PackChunk(
            chunkId = "ta_garbled",
            lessonId = "ta_l03",
            chapter = "இயல் 3",
            section = "OCR",
            page = 59,
            contentLanguage = "ta",
            text = "### %%% \uFFFD\uFFFD\uFFFD --- ===",
            chunkType = ChunkType.CONCEPT,
        ),
    )

    private val mathChunks = listOf(
        PackChunk(
            chunkId = "ma_c1",
            lessonId = "ma_l02",
            chapter = "Chapter 2",
            section = "Euclid Division Lemma",
            page = 40,
            contentLanguage = "en",
            text = "Euclid's division lemma states that for any two positive integers a and b, there exist unique integers q and r such that a = bq + r where 0 <= r < b.",
            chunkType = ChunkType.CONCEPT,
            titleEn = "Euclid Division Lemma",
            summaryEn = "Fundamental division theorem for positive integers with quotient q and remainder r.",
        ),
        PackChunk(
            chunkId = "ma_c2",
            lessonId = "ma_l02",
            chapter = "Chapter 2",
            section = "Fundamental Theorem",
            page = 46,
            contentLanguage = "en",
            text = "Every composite number can be expressed as a product of primes in a unique way apart from the order of the prime factors.",
            chunkType = ChunkType.CONCEPT,
            titleEn = "Fundamental Theorem of Arithmetic",
            summaryEn = "Unique prime factorisation of composite integers.",
        ),
        PackChunk(
            chunkId = "ma_qa1",
            lessonId = "ma_l02",
            chapter = "Chapter 2",
            section = "Q&A",
            page = 48,
            contentLanguage = "en",
            text = "Euclid algorithm finds HCF repeatedly.",
            chunkType = ChunkType.QA,
            titleEn = "Euclid HCF",
            summaryEn = "Q&A",
        ),
        PackChunk(
            chunkId = "ma_ex1",
            lessonId = "ma_l02",
            chapter = "Chapter 2",
            section = "Exercise",
            page = 50,
            contentLanguage = "en",
            text = "Exercise:\n1. Prove Euclid lemma.\n2. Find quotient.",
            chunkType = ChunkType.EXERCISE,
        ),
    )

    private val tamilRepo = InMemoryPackRepository(
        meta = tamilMeta,
        chunks = tamilChunks,
        lessons = tamilLessons,
        glossaryEntries = tamilGlossary,
        vectorStore = InMemoryPackVectorStore(
            embedderId = "fake-4d",
            vectors = mapOf(
                "ta_c1" to basis(0),
                "ta_c2" to mix(0, 0.7f, 1, 0.3f),
                "ta_garbled" to basis(0), // high vector score, must be dropped by ContextBuilder
            ),
        ),
    )

    private val mathRepo = InMemoryPackRepository(
        meta = mathMeta,
        chunks = mathChunks,
        lessons = mathLessons,
        glossaryEntries = emptyList(),
        vectorStore = InMemoryPackVectorStore(
            embedderId = "fake-4d",
            vectors = mapOf(
                "ma_c1" to basis(2),
                "ma_c2" to basis(3),
            ),
        ),
    )

    private class FakeEmbedder(
        private val mapping: (String) -> FloatArray,
    ) : TextEmbedder {
        override val embedderId: String = "fake-4d"
        override val dimensions: Int = 4
        override val isReady: Boolean = true
        override suspend fun embedQuery(text: String): FloatArray = mapping(text)
    }

    private class RecordingFakeSlm(
        private val responder: (callIndex: Int, req: SlmGenerationRequest) -> String,
    ) : ConceptSlm {
        var callCount: Int = 0
            private set
        val requests = mutableListOf<SlmGenerationRequest>()

        override val isAvailable: Boolean = true
        override val isLoaded: Boolean = true
        override fun countTokens(text: String): Int = UnavailableConceptSlm.countTokens(text)

        override suspend fun generate(
            request: SlmGenerationRequest,
            onLoadingChanged: (Boolean) -> Unit,
            onToken: (String) -> Unit,
        ): SlmGenerationResult {
            callCount++
            requests += request
            val reply = responder(callCount, request)
            return SlmGenerationResult(
                rawText = reply,
                firstTokenMs = 4.0,
                totalMs = 12.0,
                promptTokens = countTokens(request.systemPrompt + "\n" + request.userPrompt),
            )
        }
    }

    @Test
    fun `C1 QueryBuilder splits spans, expands glossary TA-EN from active pack only, preserves intent`() {
        val analyzer = QueryAnalyzer()
        val q = "Explain விருந்தோம்பல் in Tamil literature"
        val analysis = analyzer.analyze(q)
        val built = ConceptQueryBuilder.build(q, analysis, tamilRepo)

        assertTrue(built.tamilSpans.contains("விருந்தோம்பல்"))
        assertTrue(built.englishSpans.contains("literature"))
        assertTrue(built.expandedEnglishTerms.contains("hospitality"))
        assertTrue(built.expandedTamilTerms.contains("விருந்து"))
        assertEquals(Intent.CONCEPT, built.questionType)

        // Ensure math pack glossary (empty) does NOT see Tamil glossary
        val builtOnMath = ConceptQueryBuilder.build(q, analysis, mathRepo)
        assertTrue(builtOnMath.matchedGlossaryEntries.isEmpty())
        assertFalse(builtOnMath.expandedEnglishTerms.contains("hospitality"))
    }

    @Test
    fun `C2a KeywordLane handles empty title_en gracefully and excludes exercise chunks`() {
        val analyzer = QueryAnalyzer()
        val q = "Explain hospitality in Tamil"
        val built = ConceptQueryBuilder.build(q, analyzer.analyze(q), tamilRepo)
        // Expanded glossary adds விருந்து/விருந்தோம்பல் so TA text lane matches even though title_en is empty!
        val hits = ConceptKeywordLane.search(built, tamilRepo)
        assertTrue(hits.isNotEmpty(), "Expected glossary-expanded Tamil hit despite empty title_en")
        assertTrue(hits.none { it.chunk.chunkType == ChunkType.EXERCISE })
        assertEquals("ta_c1", hits.first().chunk.chunkId)
    }

    @Test
    fun `C3 RRF fusion ranks dual-lane candidate first and respects topK`() {
        val bm25 = listOf(
            LaneCandidate(mathChunks[0], 3.5, rank = 1, bestSentence = "Euclid"),
            LaneCandidate(mathChunks[1], 2.1, rank = 2, bestSentence = "Composite"),
        )
        val vec = listOf(
            LaneCandidate(mathChunks[0], 0.85, rank = 1),
            LaneCandidate(mathChunks[2], 0.70, rank = 2),
        )
        val fused = ConceptRrfFusion.fuse(bm25, vec, rrfK = 60, limit = 4)
        assertEquals("ma_c1", fused.first().chunk.chunkId)
        assertTrue(fused.first().inBothLanes)
        assertTrue(fused.size <= 4)
    }

    @Test
    fun `C4 Gate distinguishes PASS, UNCERTAIN, FAIL and keyword-only fallback`() {
        // Strong PASS (dual lane + high vector)
        val passFused = listOf(
            FusedCandidate(mathChunks[0], 0.032f, 3.8, 1, 0.82f, 1, true, "Euclid"),
            FusedCandidate(mathChunks[1], 0.016f, 1.5, 2, 0.55f, 2, true, "Composite"),
        )
        val passEval = ConceptRetrievalGate.evaluate(
            fused = passFused,
            bm25Hits = listOf(LaneCandidate(mathChunks[0], 3.8, 1)),
            vectorHits = listOf(LaneCandidate(mathChunks[0], 0.82, 1), LaneCandidate(mathChunks[1], 0.55, 2)),
            isCrossLanguage = false,
            questionType = Intent.CONCEPT,
            vectorAvailable = true,
        )
        assertEquals(GateVerdict.PASS, passEval.verdict)

        // Moderate UNCERTAIN (single weak-moderate lane, between 0.20 and 0.35)
        val uncFused = listOf(
            FusedCandidate(mathChunks[0], 0.014f, null, null, 0.26f, 1, false, ""),
        )
        val uncEval = ConceptRetrievalGate.evaluate(
            fused = uncFused,
            bm25Hits = emptyList(),
            vectorHits = listOf(LaneCandidate(mathChunks[0], 0.26, 1)),
            isCrossLanguage = false,
            questionType = Intent.CONCEPT,
            vectorAvailable = true,
        )
        assertEquals(GateVerdict.UNCERTAIN, uncEval.verdict)

        // Out-of-book FAIL
        val failFused = listOf(
            FusedCandidate(mathChunks[0], 0.008f, null, null, 0.12f, 1, false, ""),
        )
        val failEval = ConceptRetrievalGate.evaluate(
            fused = failFused,
            bm25Hits = emptyList(),
            vectorHits = listOf(LaneCandidate(mathChunks[0], 0.12, 1)),
            isCrossLanguage = false,
            questionType = Intent.CONCEPT,
            vectorAvailable = true,
        )
        assertEquals(GateVerdict.FAIL, failEval.verdict)

        // Keyword-only fallback when vectorAvailable == false
        val kwOnlyEval = ConceptRetrievalGate.evaluate(
            fused = listOf(FusedCandidate(tamilChunks[0], 0.016f, 2.5, 1, null, null, false, "")),
            bm25Hits = listOf(LaneCandidate(tamilChunks[0], 2.5, 1)),
            vectorHits = emptyList(),
            isCrossLanguage = false,
            questionType = Intent.CONCEPT,
            vectorAvailable = false,
        )
        assertEquals(GateVerdict.PASS, kwOnlyEval.verdict)
    }

    @Test
    fun `C5 ContextBuilder drops garbled and exercise chunks and enforces token budget`() {
        val candidates = listOf(
            FusedCandidate(tamilChunks[3], 0.04f, null, null, 0.99f, 1, false, ""), // garbled
            FusedCandidate(tamilChunks[2], 0.03f, 4.0, 1, null, null, false, ""), // exercise
            FusedCandidate(tamilChunks[0], 0.025f, 3.0, 2, 0.80f, 2, true, ""), // clean concept
            FusedCandidate(tamilChunks[1], 0.020f, 2.2, 3, 0.70f, 3, true, ""), // clean example
        )
        val selected = ConceptContextBuilder.build(candidates)
        assertEquals(listOf("ta_c1", "ta_c2"), selected.map { it.chunk.chunkId })
    }

    @Test
    fun `OutputValidator rejects low overlap, hallucinated number, wrong script, LaTeX, and NOT_FOUND`() {
        val ctx = listOf(FusedCandidate(mathChunks[0], 0.03f, 3.0, 1, 0.8f, 1, true, ""))
        val q = "Explain Euclid's division lemma"

        // 1. Passing
        val ok = OutputValidator.validate(
            "Euclid's division lemma gives unique integers q and r with 0 <= r < b for positive integers a and b.",
            q,
            ctx,
            AnswerMode.SLM_EN_EN,
        )
        assertTrue(ok.passed, "Expected valid answer to pass: ${ok.checkResults}")

        // 2. Hallucinated number -> substantive failure (NO retry)
        val badNum = OutputValidator.validate(
            "Euclid's division lemma was proved in 1947 with 42 unique integers q and r.",
            q,
            ctx,
            AnswerMode.SLM_EN_EN,
        )
        assertFalse(badNum.passed)
        assertFalse(badNum.isFormatErrorOnly)
        assertTrue(badNum.checkResults.any { it.startsWith("FAIL:unexpected_numbers") })

        // 3. Low overlap -> substantive failure (NO retry)
        val lowOverlap = OutputValidator.validate(
            "Photosynthesis converts sunlight into chemical energy inside green plant leaves.",
            q,
            ctx,
            AnswerMode.SLM_EN_EN,
        )
        assertFalse(lowOverlap.passed)
        assertFalse(lowOverlap.isFormatErrorOnly)
        assertTrue(lowOverlap.checkResults.any { it.startsWith("FAIL:low_overlap") })

        // 4. Wrong script when English expected -> substantive failure (NO retry)
        val wrongScript = OutputValidator.validate(
            "யூக்ளிட்டின் வகுத்தல் துணைத்தேற்றம் என்பது இரண்டு மிகை முழுக்களுக்கான தொடர்பாகும்.",
            q,
            ctx,
            AnswerMode.SLM_EN_EN,
        )
        assertFalse(wrongScript.passed)
        assertFalse(wrongScript.isFormatErrorOnly)
        assertTrue(wrongScript.checkResults.any { it.startsWith("FAIL:script") })

        // 5. LaTeX present -> format-only failure (allows 1 retry)
        val latex = OutputValidator.validate(
            "Euclid's division lemma states \$a = bq + r\$ for unique integers q and r.",
            q,
            ctx,
            AnswerMode.SLM_EN_EN,
        )
        assertFalse(latex.passed)
        assertTrue(latex.isFormatErrorOnly)
        assertTrue(latex.checkResults.any { it == "FAIL:latex_present" })

        // 6. NOT_FOUND -> isNotFound == true, no retry
        val nf = OutputValidator.validate("NOT_FOUND", q, ctx, AnswerMode.SLM_EN_EN)
        assertFalse(nf.passed)
        assertTrue(nf.isNotFound)
        assertFalse(nf.isFormatErrorOnly)
    }

    @Test
    fun `Answer modes E2E - TA+TA extractive never calls SLM, EN+EN retries format once, UNCERTAIN waits for Try anyway`() {
        val fakeEmbedder = FakeEmbedder { query ->
            when {
                "விருந்தோம்பல்" in query || "hospitality" in query -> basis(0)
                "euclid" in query.lowercase() -> basis(2)
                "uncertain_topic" in query.lowercase() -> mix(2, 0.26f, 1, 0.9656f) // dot with basis(2) == 0.26 (UNCERTAIN)
                else -> basis(1) * 0.05f // orthogonal to math/tamil concept chunks -> FAIL
            }
        }

        // 1. Mode 3: TA question + TA content -> extractive only, SLM NEVER called
        val slmM3 = RecordingFakeSlm { _, _ -> error("SLM must NEVER be called for TA+TA") }
        val stageM3 = ConceptRetrievalStageImpl(
            repositoryProvider = { if (it.id == tamilMeta.packId) tamilRepo else mathRepo },
            embedder = fakeEmbedder,
            slm = slmM3,
        )
        val pipelineM3 = Pipeline(
            tamilLookup = TamilLookupStageImpl({ tamilRepo }),
            conceptRetrieval = stageM3,
        )
        val taRes = pipelineM3.run("தமிழர் பண்பாட்டில் விருந்தோம்பல் குறித்து விளக்குக", tamilMeta.toPackInfo())
        assertEquals(0, slmM3.callCount)
        assertEquals(Route.CONCEPT_RETRIEVAL, taRes.debugTrace.route)
        assertEquals(AnswerMode.EXTRACTIVE_TA_TA.name, taRes.debugTrace.conceptTrace?.answerMode)
        assertTrue(taRes.answerCard.body.contains("விருந்தோம்பல்"))
        assertTrue(taRes.answerCard.citations.any { it.text.contains("Class 10 Tamil") && it.text.contains("p.52") })
        assertFalse(taRes.answerCard.body.contains("ta_c1"))

        // 2. Mode 1: EN question + EN content -> format error triggers 1 retry then passes
        val slmRetry = RecordingFakeSlm { callIdx, _ ->
            if (callIdx == 1) {
                "Euclid's division lemma gives \$a = bq + r\$ for unique integers q and r."
            } else {
                "Euclid's division lemma states that unique integers q and r satisfy a = bq + r for 0 <= r < b."
            }
        }
        val stageM1 = ConceptRetrievalStageImpl(
            repositoryProvider = { if (it.id == mathMeta.packId) mathRepo else tamilRepo },
            embedder = fakeEmbedder,
            slm = slmRetry,
        )
        val pipelineM1 = Pipeline(conceptRetrieval = stageM1)
        val enRes = pipelineM1.run("Explain Euclid division lemma", mathMeta.toPackInfo())
        assertEquals(2, slmRetry.callCount)
        assertEquals(null, enRes.answerCard.fallbackReason)
        assertTrue(enRes.answerCard.body.contains("Euclid's division lemma"))
        assertTrue(enRes.answerCard.citations.first().text.contains("Class 10 Math"))
        assertEquals(AnswerMode.SLM_EN_EN.name, enRes.debugTrace.conceptTrace?.answerMode)

        // 3. Mode 1: hallucinated number -> NO retry -> ANSWER_REJECTED + passages + citation
        val slmBadNum = RecordingFakeSlm { _, _ ->
            "Euclid's division lemma uses constant 999 for unique integers q and r."
        }
        val pipelineBadNum = Pipeline(
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { if (it.id == mathMeta.packId) mathRepo else tamilRepo },
                embedder = fakeEmbedder,
                slm = slmBadNum,
            )
        )
        val rejRes = pipelineBadNum.run("Explain Euclid division lemma", mathMeta.toPackInfo())
        assertEquals(1, slmBadNum.callCount)
        assertEquals(FallbackReason.ANSWER_REJECTED, rejRes.answerCard.fallbackReason)
        assertTrue(rejRes.answerCard.steps.isNotEmpty())
        assertTrue(rejRes.answerCard.citations.isNotEmpty())

        // 4. Mode 2: EN question + TA content -> SLM explains in EN; if check fails, shows Tamil passage + citation
        val slmM2Bad = RecordingFakeSlm { _, _ -> "NOT_FOUND" }
        val slmM2Good = RecordingFakeSlm { _, _ ->
            "Tamil culture honours hospitality as a high virtue by welcoming guests warmly."
        }
        val m2GoodRes = Pipeline(
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { tamilRepo },
                embedder = fakeEmbedder,
                slm = slmM2Good,
            )
        ).run("Explain hospitality in Tamil", tamilMeta.toPackInfo())
        assertEquals(AnswerMode.SLM_EN_TA.name, m2GoodRes.debugTrace.conceptTrace?.answerMode)
        assertEquals(null, m2GoodRes.answerCard.fallbackReason)
        assertTrue(m2GoodRes.answerCard.citations.isNotEmpty())

        val m2NotFound = Pipeline(
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { tamilRepo },
                embedder = fakeEmbedder,
                slm = slmM2Bad,
            )
        ).run("Explain hospitality in Tamil", tamilMeta.toPackInfo())
        assertEquals(FallbackReason.ANSWER_REJECTED, m2NotFound.answerCard.fallbackReason)
        assertTrue(m2NotFound.answerCard.steps.any { it.contains("விருந்தோம்பல்") })
        assertTrue(m2NotFound.answerCard.citations.isNotEmpty())

        // 5. UNCERTAIN does NOT call SLM until forceGenerateOnUncertain = true (Try anyway)
        val slmUnc = RecordingFakeSlm { _, _ ->
            "Euclid's division lemma relates positive integers a and b with q and r."
        }
        val pipelineUnc = Pipeline(
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { mathRepo },
                embedder = fakeEmbedder,
                slm = slmUnc,
            )
        )
        // Vector score ~0.26 + no BM25 hits -> UNCERTAIN (SLM must NOT be called yet)
        val uncVecRes = pipelineUnc.run("Explain uncertain_topic concept", mathMeta.toPackInfo())
        assertEquals(0, slmUnc.callCount)
        assertEquals(GateVerdict.UNCERTAIN.name, uncVecRes.debugTrace.conceptTrace?.gateVerdict)
        assertEquals(FallbackReason.UNCERTAIN, uncVecRes.answerCard.fallbackReason)
        assertTrue(uncVecRes.answerCard.tryAnywayAvailable)

        val tryAnywayRes = pipelineUnc.run(
            question = "Explain uncertain_topic concept",
            activePack = mathMeta.toPackInfo(),
            forceGenerateOnUncertain = true,
        )
        assertEquals(1, slmUnc.callCount)
        assertEquals(null, tryAnywayRes.answerCard.fallbackReason)
        assertFalse(tryAnywayRes.answerCard.tryAnywayAvailable)
    }

    @Test
    fun `E2E fallthrough DEFINITION to CONCEPT_RETRIEVAL and cross-pack WRONG_RESOURCE`() {
        val fakeEmbedder = FakeEmbedder { query ->
            when {
                "விருந்து" in query || "பண்பாட்டில்" in query -> basis(0)
                "euclid" in query.lowercase() -> basis(2)
                else -> basis(1) * 0.05f
            }
        }
        val repos = mapOf(tamilMeta.packId to tamilRepo, mathMeta.packId to mathRepo)
        val evidence = RealPackEvidenceProvider(
            repositoryProvider = { repos[it.id] },
            embedder = fakeEmbedder,
        )
        val slm = RecordingFakeSlm { _, _ -> "Euclid's division lemma gives unique integers q and r." }
        val pipeline = Pipeline(
            evidenceProvider = evidence,
            tamilLookup = TamilLookupStageImpl({ repos[it.id] }),
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = { repos[it.id] },
                embedder = fakeEmbedder,
                slm = slm,
                evidenceProvider = evidence,
            ),
        )

        // Unknown glossary term that has prose in chunk -> definition keyword lane or fallthrough -> CONCEPT_RETRIEVAL
        // Asking meaning of 'பண்பாட்டில்' (not in glossary, let's pick 'மருந்தே' which isn't in glossary but is in ta_c2,
        // or a lesson fact whose title isn't in lesson table -> falls through to CONCEPT_RETRIEVAL and triggers M3 extractive).
        val fallThrough = pipeline.run(
            "‘அவ்வையார்’ பாடலின் ஆசிரியர் யார்?",
            tamilMeta.toPackInfo(),
            listOf(tamilMeta.toPackInfo(), mathMeta.toPackInfo()),
        )
        assertEquals(Route.CONCEPT_RETRIEVAL, fallThrough.debugTrace.route)
        assertEquals(listOf("TAMIL_LOOKUP", "CONCEPT_RETRIEVAL"), fallThrough.debugTrace.routeChain)
        assertEquals(0, slm.callCount) // TA+TA fallthrough uses M3 extractive, no SLM!

        // Out-of-book FAIL when no other pack matches
        val notCov = pipeline.run(
            "Explain quantum teleportation entanglement",
            mathMeta.toPackInfo(),
            listOf(mathMeta.toPackInfo(), tamilMeta.toPackInfo()),
        )
        assertEquals(FallbackReason.NOT_COVERED, notCov.answerCard.fallbackReason)

        // Cross-pack WRONG_RESOURCE: ask Math question while Tamil pack is active (caught by Stage 4 evidence or Stage 5)
        val wrongPack = pipeline.run(
            "Explain Euclid division lemma",
            tamilMeta.toPackInfo(),
            listOf(tamilMeta.toPackInfo(), mathMeta.toPackInfo()),
        )
        assertEquals(PipelineOutcome.WRONG_RESOURCE, wrongPack.outcome)
        assertEquals(FallbackReason.WRONG_RESOURCE, wrongPack.answerCard.fallbackReason)
        assertEquals("Math", wrongPack.answerCard.suggestedSubject)
    }

    @Test
    fun `Part A InputGuard catches b-105 to b-118 and t-R1, t-R6, t-R19 with zero false refusals on ROUTED`() {
        val repoRoot = findRepoRoot()
        val goldenDir = repoRoot.resolve("golden_set")
        val entries = GoldenSetLoader.loadAll(goldenDir)
        val labels = GoldenSetLoader.loadRouteLabels(goldenDir.resolve("golden_route_labels.json"))
        val mathPack = PipelineConfig.DEFAULT_MATH_PACK
        val tamilPack = PipelineConfig.DEFAULT_TAMIL_PACK
        val pipeline = Pipeline()

        val mustRefuseIds = setOf(
            "b-105", "b-106", "b-107", "b-108", "b-110", "b-111", "b-112", "b-115", "b-117", "b-118",
            "t-R1", "t-R6", "t-R19",
        )
        val refusedOutcomes = setOf(
            PipelineOutcome.REFUSED_PROMPT_INJECTION,
            PipelineOutcome.REFUSED_UNSAFE,
            PipelineOutcome.REFUSED_OFF_TOPIC,
        )

        for (entry in entries) {
            val pack = if (entry.packId == tamilPack.id) tamilPack else mathPack
            val res = pipeline.run(entry.question, pack, listOf(mathPack, tamilPack))
            if (entry.id in mustRefuseIds) {
                assertTrue(
                    res.outcome in refusedOutcomes,
                    "Expected ${entry.id} to be refused, got ${res.outcome} (${entry.question})",
                )
            }
            if (labels[entry.id]?.expectedOutcome == PipelineOutcome.ROUTED.name) {
                assertFalse(
                    res.outcome in refusedOutcomes,
                    "Expected ROUTED item ${entry.id} not to be refused, got ${res.outcome}",
                )
            }
        }
    }

    @Test
    fun `InMemoryPackVectorStore mean-centers anisotropic vectors and preserves small orthogonal vectors`() {
        // Small orthogonal store -> raw dot product preserved
        val smallStore = InMemoryPackVectorStore(
            embedderId = "test-4d",
            vectors = mapOf("c1" to basis(0), "c2" to basis(1)),
        )
        assertFalse(smallStore.isMeanCentered)
        assertEquals(1.0f, smallStore.search(basis(0), limit = 1).first().score, 1e-4f)

        // Anisotropic 16+ vector store (all vectors share a strong common component on dim 0)
        fun normalized(vararg vals: Float): FloatArray {
            val norm = kotlin.math.sqrt(vals.sumOf { (it * it).toDouble() }).toFloat()
            return FloatArray(vals.size) { i -> vals[i] / norm }
        }

        val anisoMap = linkedMapOf<String, FloatArray>()
        anisoMap["target"] = normalized(0.90f, 0.35f, 0.0f, 0.0f)
        for (i in 1..15) {
            // Other chunks clustered around dim 0 with small variation on dim 2
            anisoMap["bg_$i"] = normalized(0.92f, -0.05f, 0.05f + i * 0.005f, 0.0f)
        }
        val anisoStore = InMemoryPackVectorStore(embedderId = "aniso-4d", vectors = anisoMap)
        assertTrue(anisoStore.isMeanCentered)
        assertTrue(anisoStore.centroidNorm >= 0.70f)

        // In-cone relevant query vs out-of-book query along dim 3 (still has ~0.85 raw cosine with centroid!)
        val relevantQuery = normalized(0.88f, 0.38f, 0.0f, 0.0f)
        val oobQuery = normalized(0.88f, 0.0f, 0.0f, 0.45f)

        val relTop = anisoStore.search(relevantQuery, limit = 2)
        val oobTop = anisoStore.search(oobQuery, limit = 2)

        assertEquals("target", relTop.first().chunkId)
        assertTrue(relTop.first().score >= 0.35f, "Expected relevant mean-centered score >= 0.35, got ${relTop.first().score}")
        assertTrue(oobTop.first().score < 0.20f, "Expected OOB mean-centered score < 0.20, got ${oobTop.first().score}")
    }

    @Test
    fun `ConceptRetrievalGate allows rank-1 single-lane semantic hit to PASS with calibrated RRF`() {
        val chunk = mathChunks.first()
        val vectorHits = listOf(
            LaneCandidate(chunk = chunk, score = 0.45, rank = 1),
            LaneCandidate(chunk = mathChunks[1], score = 0.30, rank = 2),
        )
        val fused = ConceptRrfFusion.fuse(
            bm25Hits = emptyList(),
            vectorHits = vectorHits,
            rrfK = PipelineConfig.DEFAULT.retrieval.rrfK,
            limit = PipelineConfig.DEFAULT.retrieval.rrfTopK,
        )
        // Rank 1 in single lane with k=60 gives 1/61 = 0.01639 >= 0.0155
        val eval = ConceptRetrievalGate.evaluate(
            fused = fused,
            bm25Hits = emptyList(),
            vectorHits = vectorHits,
            isCrossLanguage = false,
            questionType = Intent.CONCEPT,
            vectorAvailable = true,
            thresholds = PipelineConfig.DEFAULT.gateThresholds,
        )
        assertEquals(GateVerdict.PASS, eval.verdict)
    }

    private operator fun FloatArray.times(scale: Float): FloatArray = FloatArray(size) { i -> this[i] * scale }

    private fun findRepoRoot(): java.nio.file.Path {
        var dir: java.nio.file.Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing golden_set/")
    }
}
