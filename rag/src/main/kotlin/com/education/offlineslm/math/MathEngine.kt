package com.education.offlineslm.math

import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Deterministic exact Math Engine (Page 2, Path A — no SLM).
 * Pipeline: front-door extract -> normalise -> strict parse -> exact solve (BigInteger) -> verify -> template verbalise.
 *
 * Pure Kotlin, zero Android imports. Exposed API for Phase 7 word-problem reuse:
 * - [parse]
 * - [solve]
 * - [solveText]
 */
class MathEngine(
    val limits: MathLimits = MathLimits(),
    private val frontDoorConfig: PipelineConfig.MathFrontDoorConfig = PipelineConfig.DEFAULT.mathFrontDoor,
    private val parser: MathParser = MathParser(limits),
    private val solver: MathSolver = MathSolver(limits),
    private val verifier: MathVerifier = MathVerifier(limits),
    private val verbalizer: MathVerbalizer = MathVerbalizer(limits),
) {
    fun parse(text: String): MathParseResult {
        val extracted = MathQueryExtractor.extract(text, parser, frontDoorConfig, limits)
        return parser.parse(extracted.canonical)
    }

    fun solve(task: Task, setupLine: String? = null): MathEngineResult {
        val start = System.nanoTime()
        return try {
            val (value, steps) = solver.solve(task)
            val verification = verifier.verify(task, value)
            if (!verification.passed) {
                return MathEngineResult.Unsupported(
                    reason = UnsupportedReason.VERIFICATION_FAILED,
                    friendlyMessage = "I couldn't verify a solution for this math problem, so I won't guess.",
                    taskType = task.taskType,
                    verification = verification,
                    engineMs = elapsedMs(start),
                )
            }
            val (answerText, body, verbalizedSteps) = verbalizer.verbalize(task, value, steps, setupLine)
            MathEngineResult.Solved(
                task = task,
                value = value,
                answerText = answerText,
                steps = steps,
                verification = verification,
                verbalizedBody = body,
                verbalizedSteps = verbalizedSteps,
                isApproximate = DomainMathVerbalizer.isApproximate(value),
                engineMs = elapsedMs(start),
            )
        } catch (e: MathDomainException) {
            MathEngineResult.Unsupported(
                reason = UnsupportedReason.DIVISION_BY_ZERO,
                friendlyMessage = e.message ?: "This calculation is mathematically undefined.",
                taskType = task.taskType,
                engineMs = elapsedMs(start),
            )
        } catch (e: MathLimitException) {
            MathEngineResult.Unsupported(
                reason = UnsupportedReason.LIMIT_EXCEEDED,
                friendlyMessage = e.message ?: "This calculation is too large to solve safely.",
                taskType = task.taskType,
                engineMs = elapsedMs(start),
            )
        } catch (e: MathTimeoutException) {
            MathEngineResult.Unsupported(
                reason = UnsupportedReason.TIMEOUT,
                friendlyMessage = e.message ?: "This calculation took too long to solve.",
                taskType = task.taskType,
                engineMs = elapsedMs(start),
            )
        } catch (e: MathSyntaxException) {
            MathEngineResult.Unsupported(
                reason = e.reason,
                friendlyMessage = e.message ?: "I can't solve this type of math problem yet.",
                taskType = task.taskType,
                engineMs = elapsedMs(start),
            )
        } catch (_: ArithmeticException) {
            MathEngineResult.Unsupported(
                reason = UnsupportedReason.DIVISION_BY_ZERO,
                friendlyMessage = "This calculation is mathematically undefined (check division by zero or overflow).",
                taskType = task.taskType,
                engineMs = elapsedMs(start),
            )
        }
    }

    fun solveText(text: String, setupLine: String? = null): MathEngineResult {
        val start = System.nanoTime()
        val extracted = MathQueryExtractor.extract(text, parser, frontDoorConfig, limits)
        return when (val parsed = parser.parse(extracted.canonical)) {
            is MathParseResult.Unsupported -> MathEngineResult.Unsupported(
                reason = parsed.reason,
                friendlyMessage = parsed.message,
                engineMs = elapsedMs(start),
            )
            is MathParseResult.Parsed -> when (val res = solve(parsed.task, setupLine)) {
                is MathEngineResult.Solved -> {
                    val bodyWithReadAs = if (extracted.wasTransformed) {
                        "I read this as: ${extracted.canonical}\n${res.verbalizedBody}"
                    } else {
                        res.verbalizedBody
                    }
                    res.copy(
                        verbalizedBody = bodyWithReadAs,
                        engineMs = elapsedMs(start),
                    )
                }
                is MathEngineResult.Unsupported -> res.copy(engineMs = elapsedMs(start))
            }
        }
    }

    private fun elapsedMs(startNanos: Long): Double =
        (System.nanoTime() - startNanos) / 1_000_000.0
}
