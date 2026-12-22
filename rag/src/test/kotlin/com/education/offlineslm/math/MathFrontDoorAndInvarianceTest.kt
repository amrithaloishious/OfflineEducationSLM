package com.education.offlineslm.math

import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MathFrontDoorAndInvarianceTest {

    private val engine = MathEngine()
    private val pipeline = Pipeline()
    private val mathPack = PipelineConfig.DEFAULT_MATH_PACK
    private val allPacks = listOf(mathPack, PipelineConfig.DEFAULT_TAMIL_PACK)

    @Test
    fun `sqrt 10352 returns simplified surd and approx decimal for all phrasings`() {
        val bare = engine.solveText("√10352") as MathEngineResult.Solved
        assertTrue(bare.answerText.contains("4√647"), "Expected 4√647 in ${bare.answerText}")
        assertTrue(bare.answerText.contains("101.74"), "Expected 101.74 in ${bare.answerText}")
        assertFalse(bare.verbalizedBody.startsWith("I read this as:"), "Bare query should not say I read this as")

        for (q in listOf("what is the √10352", "what is the sqrt of 10352", "Calculate square root of 10352?")) {
            val res = engine.solveText(q)
            assertTrue(res is MathEngineResult.Solved, "Expected Solved for '$q', got $res")
            assertEquals(bare.answerText, res.answerText, "Answer mismatch for '$q'")
            assertTrue(
                res.verbalizedBody.startsWith("I read this as: "),
                "Expected 'I read this as:' prefix for '$q', got: ${res.verbalizedBody}",
            )
        }
    }

    @Test
    fun `find x equation routes to MATH_ENGINE and solves x = 4`() {
        val res = pipeline.run("find x, 2x + 3 = 11", mathPack, allPacks)
        assertEquals(Route.MATH_ENGINE, res.debugTrace.route)
        assertTrue(
            res.answerCard.body.startsWith("I read this as: 2x + 3 = 11"),
            "Expected 'I read this as: 2x + 3 = 11', got: ${res.answerCard.body}",
        )
        assertTrue(res.answerCard.body.contains("x = 4"), "Expected x = 4 in ${res.answerCard.body}")
    }

    @Test
    fun `last resort does not pull formula out of real narrative sentence`() {
        val res = engine.solveText("Yesterday 2 + 3 apples fell from the tree in the garden")
        assertTrue(res is MathEngineResult.Unsupported, "Must not extract 2 + 3 from real sentence, got $res")
    }

    @Test
    fun `phrasing invariance across English and Tamil wrappers`() {
        val enWrappers = listOf<(String) -> String>(
            { "what is $it" },
            { "What is the value of $it?" },
            { "WHAT'S $it?" },
            { "find $it" },
            { "calculate $it" },
            { "compute $it" },
            { "evaluate $it" },
            { "solve $it" },
            { "simplify $it" },
            { "determine $it" },
            { "tell me $it please" },
            { "  $it = ?  " },
        )
        val taWrappers = listOf<(String) -> String>(
            { "கணக்கிடுக $it" },
            { "மதிப்பு காண்க: $it" },
            { "$it மதிப்பு என்ன?" },
            { "தீர்க்க $it" },
        )

        val casesByOp = linkedMapOf(
            "arithmetic" to listOf("12 * (7 + 5)", "180 / 15 + 6"),
            "percentage" to listOf("15% of 240", "200 + 10%"),
            "sqrt_exact" to listOf("√144", "sqrt(225)"),
            "sqrt_surd" to listOf("√10352", "√10.5"),
            "linear_eq" to listOf("2x + 3 = 11", "5x - 10 = 0"),
            "quadratic_eq" to listOf("x^2 - 5x + 6 = 0"),
            "hcf_lcm" to listOf("HCF of 12 and 18", "LCM of 12 and 18"),
        )

        val failuresByOp = linkedMapOf<String, MutableList<String>>()
        for ((op, bareInputs) in casesByOp) {
            for (bare in bareInputs) {
                val baseRes = engine.solveText(bare)
                assertTrue(baseRes is MathEngineResult.Solved, "Bare case '$bare' failed: $baseRes")
                val expectedAns = baseRes.answerText

                for (wrap in enWrappers + taWrappers) {
                    val wrapped = wrap(bare)
                    val res = engine.solveText(wrapped)
                    if (res !is MathEngineResult.Solved) {
                        failuresByOp.getOrPut(op) { mutableListOf() }
                            .add("UNSUPPORTED: '$wrapped' -> ${(res as MathEngineResult.Unsupported).reason}")
                    } else if (res.answerText != expectedAns) {
                        failuresByOp.getOrPut(op) { mutableListOf() }
                            .add("WRONG: '$wrapped' -> '${res.answerText}' != '$expectedAns'")
                    }
                }
            }
        }

        if (failuresByOp.isNotEmpty()) {
            val report = buildString {
                appendLine("=== Phrasing Invariance Report ===")
                failuresByOp.forEach { (op, errs) ->
                    appendLine("[$op] (${errs.size} failures):")
                    errs.forEach { appendLine("  $it") }
                }
            }
            println(report)
        }
        val wrongAnswers = failuresByOp.values.flatten().filter { it.startsWith("WRONG:") }
        assertTrue(wrongAnswers.isEmpty(), "Wrong answers found: $wrongAnswers")
        assertTrue(failuresByOp.isEmpty(), "Unsupported wrapped forms found: $failuresByOp")
    }
}
