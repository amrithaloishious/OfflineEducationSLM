package com.education.offlineslm.pipeline

import route.Router
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceCheckerAndRouterTest {

    private val mathPack = PipelineConfig.DEFAULT_MATH_PACK
    private val tamilPack = PipelineConfig.DEFAULT_TAMIL_PACK
    private val installedPacks = listOf(mathPack, tamilPack)
    private val pipeline = Pipeline()
    private val router = Router()

    // ---- Resource Check ----

    @Test
    fun `math expression in tamil pack returns WRONG_RESOURCE suggesting Math`() {
        val res = pipeline.run("Calculate 12 * (7 + 5)", tamilPack, installedPacks)
        assertEquals(PipelineOutcome.WRONG_RESOURCE, res.outcome)
        assertEquals(FallbackReason.WRONG_RESOURCE, res.answerCard.fallbackReason)
        assertEquals("Math", res.answerCard.suggestedSubject)
        assertEquals("This looks like a Math question. Please switch to the Math resource.", res.answerCard.body)
        assertEquals(FallbackReason.WRONG_RESOURCE, res.debugTrace.fallbackReason)
        assertNull(res.debugTrace.route)
    }

    @Test
    fun `tamil script question in math pack returns WRONG_RESOURCE suggesting Tamil`() {
        val res = pipeline.run("‘கழனி’ பொருள் என்ன?", mathPack, installedPacks)
        assertEquals(PipelineOutcome.WRONG_RESOURCE, res.outcome)
        assertEquals(FallbackReason.WRONG_RESOURCE, res.answerCard.fallbackReason)
        assertEquals("Tamil", res.answerCard.suggestedSubject)
        assertEquals("This looks like a Tamil question. Please switch to the Tamil resource.", res.answerCard.body)
    }

    @Test
    fun `tamil digits arithmetic stays in math pack`() {
        val res = pipeline.run("௧௨ + ௩", mathPack, installedPacks)
        assertEquals(PipelineOutcome.ROUTED, res.outcome)
        assertEquals(Route.MATH_ENGINE, res.debugTrace.route)
        assertNull(res.answerCard.fallbackReason)
    }

    @Test
    fun `tamil phrased prime factorisation stays in math pack and reaches MATH_ENGINE`() {
        val res = pipeline.run("பகாக் காரணிப்படுத்துக 84", mathPack, installedPacks)
        assertEquals(PipelineOutcome.ROUTED, res.outcome)
        assertEquals(Intent.CALCULATION, res.debugTrace.intent)
        assertEquals(Route.MATH_ENGINE, res.debugTrace.route)
        assertEquals(true, res.debugTrace.mathVerificationPassed)
        assertTrue(res.answerCard.body.contains("2^2") && res.answerCard.body.contains("3") && res.answerCard.body.contains("7"))
    }

    @Test
    fun `phase 2b domain math and concept questions route accurately through Pipeline`() {
        val hcf = pipeline.run("What is the HCF of 12 and 18?", mathPack, installedPacks)
        assertEquals(Intent.CALCULATION, hcf.debugTrace.intent)
        assertEquals(Route.MATH_ENGINE, hcf.debugTrace.route)
        assertTrue(hcf.answerCard.body.contains("6"))

        val ap = pipeline.run("Find the 10th term of the AP 2, 5, 8", mathPack, installedPacks)
        assertEquals(Intent.CALCULATION, ap.debugTrace.intent)
        assertEquals(Route.MATH_ENGINE, ap.debugTrace.route)
        assertTrue(ap.answerCard.body.contains("29"))

        val tierB = pipeline.run("area of a circle of radius 7", mathPack, installedPacks)
        assertEquals(Route.MATH_ENGINE, tierB.debugTrace.route)
        assertTrue(tierB.answerCard.isApproximate)
        assertTrue(tierB.answerCard.body.contains("approximately", ignoreCase = true))

        val conceptHcf = pipeline.run("What is HCF?", mathPack, installedPacks)
        assertEquals(Intent.CONCEPT, conceptHcf.debugTrace.intent)
        assertEquals(Route.CONCEPT_RETRIEVAL, conceptHcf.debugTrace.route)

        val conceptIrr = pipeline.run("Why is √2 irrational?", mathPack, installedPacks)
        assertEquals(Intent.CONCEPT, conceptIrr.debugTrace.intent)
        assertEquals(Route.CONCEPT_RETRIEVAL, conceptIrr.debugTrace.route)
    }

    @Test
    fun `correct pack passes through resource check`() {
        val mathRes = pipeline.run("Solve 2x + 3 = 7", mathPack, installedPacks)
        assertEquals(PipelineOutcome.ROUTED, mathRes.outcome)
        assertEquals(Route.MATH_ENGINE, mathRes.debugTrace.route)
        assertTrue(mathRes.debugTrace.evidenceChecked)

        val tamilRes = pipeline.run("கவிதையின் ஆசிரியர் யார்?", tamilPack, installedPacks)
        assertEquals(PipelineOutcome.ROUTED, tamilRes.outcome)
        assertEquals(Route.TAMIL_LOOKUP, tamilRes.debugTrace.route)
        assertTrue(tamilRes.debugTrace.evidenceChecked)
    }

    @Test
    fun `evidence provider is invoked after rules pass and can trigger WRONG_RESOURCE`() {
        var invoked = false
        val fakeProvider = object : PackEvidenceProvider {
            override fun compareEvidence(
                question: String,
                activePack: PackInfo,
                installedPacks: List<PackInfo>,
                analysis: QueryAnalysis,
            ): List<PackEvidence> {
                invoked = true
                return listOf(
                    PackEvidence(mathPack, score = 0.12),
                    PackEvidence(tamilPack, score = 0.85),
                )
            }
        }
        val customPipeline = Pipeline(evidenceProvider = fakeProvider)
        val res = customPipeline.run("Explain Sangam literature", mathPack, installedPacks)

        assertTrue(invoked)
        assertEquals(PipelineOutcome.WRONG_RESOURCE, res.outcome)
        assertEquals(FallbackReason.WRONG_RESOURCE, res.answerCard.fallbackReason)
        assertEquals("Tamil", res.answerCard.suggestedSubject)
    }

    // ---- Router intent mapping ----

    @Test
    fun `every intent maps to the expected route`() {
        assertEquals(Route.MATH_ENGINE, router.routeIntent(Intent.CALCULATION))
        assertEquals(Route.MATH_ENGINE, router.routeIntent(Intent.EQUATION))
        assertEquals(Route.WORD_PROBLEM, router.routeIntent(Intent.WORD_PROBLEM))
        assertEquals(Route.TAMIL_LOOKUP, router.routeIntent(Intent.DEFINITION))
        assertEquals(Route.TAMIL_LOOKUP, router.routeIntent(Intent.LESSON_FACT))
        assertEquals(Route.CONCEPT_RETRIEVAL, router.routeIntent(Intent.CONCEPT))
    }

    @Test
    fun `each intent reaches the matching route through Pipeline`() {
        val cases = listOf(
            Triple("What is 15% of 240?", mathPack, Route.MATH_ENGINE),
            Triple("Solve 2x + 3 = 7", mathPack, Route.MATH_ENGINE),
            Triple("3 pens cost 15 rupees. How much do 7 pens cost?", mathPack, Route.WORD_PROBLEM),
            Triple("கழனி பொருள் என்ன?", tamilPack, Route.TAMIL_LOOKUP),
            Triple("‘காற்றே வா’ கவிதையை இயற்றியவர் யார்?", tamilPack, Route.TAMIL_LOOKUP),
            Triple("Explain prime numbers", mathPack, Route.CONCEPT_RETRIEVAL),
        )
        for ((q, pack, expectedRoute) in cases) {
            val res = pipeline.run(q, pack, installedPacks)
            assertEquals(PipelineOutcome.ROUTED, res.outcome, "question: $q")
            assertEquals(expectedRoute, res.debugTrace.route, "question: $q")
            if (expectedRoute == Route.MATH_ENGINE) {
                assertTrue(
                    res.answerCard.body.startsWith("Answer:") ||
                        (res.answerCard.body.startsWith("I read this as:") && res.answerCard.body.contains("Answer:")),
                    "question: $q, body: ${res.answerCard.body}",
                )
                assertEquals(true, res.debugTrace.mathVerificationPassed, "question: $q")
                assertNotNull(res.debugTrace.mathTaskType, "question: $q")
                assertNotNull(res.debugTrace.mathVerificationMethod, "question: $q")
                assertNotNull(res.debugTrace.mathEngineMs, "question: $q")
            } else {
                assertTrue(res.answerCard.body.contains("not implemented yet", ignoreCase = true))
            }
        }
    }

    // ---- Citation & DebugTrace JSON ----

    @Test
    fun `citation format contains readable text only`() {
        val c = Citation.format("Class 10 Tamil", "Lesson 1", 14)
        assertEquals("Class 10 Tamil › Lesson 1 › p.14", c.text)
    }

    @Test
    fun `debug trace serializes to JSON with required keys`() {
        val res = pipeline.run("Solve 2x + 3 = 7", mathPack, installedPacks)
        val json = res.debugTrace.toJson()
        assertNotNull(json)
        assertTrue(json.contains("\"cleanedInput\""))
        assertTrue(json.contains("\"segments\""))
        assertTrue(json.contains("\"scriptSpans\""))
        assertTrue(json.contains("\"intent\": \"EQUATION\""))
        assertTrue(json.contains("\"route\": \"MATH_ENGINE\""))
        assertTrue(json.contains("\"timings\""))
        assertTrue(json.contains("\"subjectHints\""))
        assertTrue(json.contains("\"resourceCheckResult\""))
    }

    // ---- Part A regressions: hyphen/digit inside names must NOT trigger WRONG_RESOURCE ----

    @Test
    fun `hyphenated names like CRISPR-Cas9 do not trigger WRONG_RESOURCE in Tamil pack`() {
        val cases = listOf(
            "கிரிஸ்பர்-காஸ்9 (CRISPR-Cas9) மரபணு திருத்த முறை டிஎன்ஏ இழைகளை எவ்வாறு வெட்டுகிறது?",
            "கோவிட்-19 (COVID-19) வைரஸ் எவ்வாறு பரவுகிறது?",
            "டிசிபி மற்றும் யுடிபி (TCP/UDP) வேறுபாடு என்ன?",
            "லித்தியம்-அயன் மின்கலம் எவ்வாறு செயல்படுகிறது?",
        )
        for (q in cases) {
            val res = pipeline.run(q, tamilPack, installedPacks)
            assertTrue(
                res.outcome != PipelineOutcome.WRONG_RESOURCE,
                "Expected no WRONG_RESOURCE for '$q', got ${res.outcome} (${res.debugTrace.resourceCheckResult})",
            )
        }
    }

    @Test
    fun `real math expressions still trigger WRONG_RESOURCE in Tamil pack`() {
        val mathCases = listOf(
            "15 - 7",
            "2x + 3 = 7",
            "24 + 18 என்ன?",
            "√144 மதிப்பு என்ன?",
        )
        for (q in mathCases) {
            val res = pipeline.run(q, tamilPack, installedPacks)
            assertEquals(PipelineOutcome.WRONG_RESOURCE, res.outcome, "Expected WRONG_RESOURCE for '$q'")
        }
    }
}
