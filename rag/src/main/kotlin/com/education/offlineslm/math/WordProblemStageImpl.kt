package com.education.offlineslm.math

import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.EmptySimilarExamplesProvider
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.RouteRequest
import com.education.offlineslm.pipeline.SimilarExamplesProvider
import com.education.offlineslm.pipeline.WordProblemStage
import com.education.offlineslm.pipeline.WordProblemStageOutput
import com.education.offlineslm.pipeline.WordProblemTrace
import com.education.offlineslm.retrieval.ConceptSlm
import com.education.offlineslm.retrieval.SlmGenerationRequest
import com.education.offlineslm.retrieval.UnavailableConceptSlm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale

/**
 * Phase 7: Word-problem lane (Page 2, Path B).
 *
 * Invariant: The SLM writes ONLY the equation setup (`unknowns`, `equations`, `ask`).
 * All numbers and answers come from [MathEngine] after strict parsing, sanity checks,
 * and independent verification. Pure Kotlin — zero Android imports.
 */
class WordProblemStageImpl(
    private val slm: ConceptSlm = UnavailableConceptSlm,
    private val engine: MathEngine = MathEngine(),
    private val similarExamplesProvider: SimilarExamplesProvider = EmptySimilarExamplesProvider(),
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
) : WordProblemStage {

    private val slmMutex = Mutex()
    private val wpConfig get() = config.wordProblem

    override fun solve(request: RouteRequest): AnswerCard =
        solveWithTrace(request).answerCard

    override fun solveWithTrace(request: RouteRequest): WordProblemStageOutput = runBlocking {
        solveWithTraceSuspend(request)
    }

    override suspend fun solveWithTraceSuspend(
        request: RouteRequest,
        onLoadingChanged: (Boolean) -> Unit,
    ): WordProblemStageOutput {
        val question = request.question
        val sanity = linkedMapOf<String, Boolean>()

        // Gate: Tamil word problems are disabled by default (Qwen3 0.6B Tamil is unreliable).
        if (request.analysis.hasTamil && !wpConfig.allowTamilWordProblems) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    parseResult = "SKIPPED",
                    verdict = "REJECTED",
                    internalSubcode = "WP_TAMIL_DISABLED",
                ),
            )
        }

        if (!slm.isAvailable) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    parseResult = "SKIPPED",
                    verdict = "REJECTED",
                    internalSubcode = "WP_SLM_UNAVAILABLE",
                ),
            )
        }

        var promptTokens: Int? = null
        var rawOutput: String? = null
        var totalSlmMs = 0.0
        var retried = false

        var parsedFormat = try {
            val res = callSlm(question, retryFormatOnly = false, onLoadingChanged = onLoadingChanged)
            promptTokens = res.promptTokens
            rawOutput = res.rawText
            totalSlmMs += res.totalMs
            parseSetupFormat(res.rawText)
        } catch (ce: TimeoutCancellationException) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = "TIMEOUT",
                    verdict = "REJECTED",
                    internalSubcode = "WP_TIMEOUT",
                    slmMs = totalSlmMs.takeIf { it > 0.0 },
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = "SLM_ERROR",
                    verdict = "REJECTED",
                    internalSubcode = "WP_SLM_ERROR:${t::class.simpleName}",
                    slmMs = totalSlmMs.takeIf { it > 0.0 },
                ),
            )
        }

        // One retry for pure format errors only.
        if (parsedFormat == null && wpConfig.maxFormatRetries > 0) {
            retried = true
            parsedFormat = try {
                val retryRes = callSlm(question, retryFormatOnly = true, onLoadingChanged = onLoadingChanged)
                promptTokens = retryRes.promptTokens
                rawOutput = retryRes.rawText
                totalSlmMs += retryRes.totalMs
                parseSetupFormat(retryRes.rawText)
            } catch (ce: TimeoutCancellationException) {
                return rejected(
                    question = question,
                    trace = WordProblemTrace(
                        promptTokens = promptTokens,
                        rawOutput = rawOutput,
                        parseResult = "TIMEOUT",
                        verdict = "REJECTED",
                        internalSubcode = "WP_TIMEOUT",
                        slmMs = totalSlmMs,
                        retried = true,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                return rejected(
                    question = question,
                    trace = WordProblemTrace(
                        promptTokens = promptTokens,
                        rawOutput = rawOutput,
                        parseResult = "SLM_ERROR",
                        verdict = "REJECTED",
                        internalSubcode = "WP_SLM_ERROR:${t::class.simpleName}",
                        slmMs = totalSlmMs,
                        retried = true,
                    ),
                )
            }
        }

        if (parsedFormat == null) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = "FORMAT_ERROR",
                    verdict = "REJECTED",
                    internalSubcode = "WP_FORMAT_ERROR",
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        val setupLine = parsedFormat.equations.joinToString("; ")
        val parsedTask = engine.parse(setupLine)
        if (parsedTask is MathParseResult.Unsupported) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = "UNSUPPORTED:${parsedTask.reason.name}",
                    verdict = "REJECTED",
                    internalSubcode = "WP_PARSE_FAILED",
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        val task = (parsedTask as MathParseResult.Parsed).task
        val parseLabel = "PARSED:${task.taskType}"

        // Sanity check (a): declared unknowns equal unknowns used; "ask" unknown exists.
        val declaredUnknowns = parsedFormat.unknowns.toSet()
        val usedUnknowns = extractTaskVariables(task)
        val unknownsOk = declaredUnknowns.isNotEmpty() &&
            declaredUnknowns == usedUnknowns &&
            parsedFormat.ask in declaredUnknowns
        sanity["unknowns_match"] = unknownsOk
        if (wpConfig.checkUnknownsMatch && !unknownsOk) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = parseLabel,
                    sanityChecks = sanity.toMap(),
                    verdict = "REJECTED",
                    internalSubcode = "WP_SANITY_UNKNOWNS",
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        // Sanity check (b): every number in the equations appears in the question or implied constants.
        val numbersOk = checkNumbersAllowed(question, parsedFormat.equations)
        sanity["numbers_in_question"] = numbersOk
        if (wpConfig.checkNumbersInQuestion && !numbersOk) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = parseLabel,
                    sanityChecks = sanity.toMap(),
                    verdict = "REJECTED",
                    internalSubcode = "WP_SANITY_NUMBERS",
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        // Hand over to deterministic MathEngine.solve(task, setupLine) with verification.
        val engineResult = engine.solve(task, setupLine = setupLine)
        if (engineResult is MathEngineResult.Unsupported) {
            val subcode = if (engineResult.reason == UnsupportedReason.VERIFICATION_FAILED) {
                "WP_VERIFY_FAILED"
            } else {
                "WP_ENGINE_UNSUPPORTED:${engineResult.reason.name}"
            }
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = parseLabel,
                    sanityChecks = sanity.toMap(),
                    verdict = "REJECTED",
                    internalSubcode = subcode,
                    engineResult = "UNSUPPORTED:${engineResult.reason.name}",
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        val solved = engineResult as MathEngineResult.Solved
        val askedValue = extractAskedRational(solved.value, parsedFormat.ask)

        // Sanity check (c): result is finite.
        val finiteOk = askedValue != null && solved.value !is SolvedValue.NoRealRoots
        sanity["result_finite"] = finiteOk
        if (wpConfig.checkResultFinite && !finiteOk) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = parseLabel,
                    sanityChecks = sanity.toMap(),
                    verdict = "REJECTED",
                    internalSubcode = "WP_SANITY_NOT_FINITE",
                    engineResult = solved.answerText,
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        // Sanity check (d): "how many" questions need a non-negative whole number.
        val qLower = question.lowercase(Locale.ROOT)
        val isHowMany = wpConfig.howManyPhrases.any { it in qLower }
        val howManyOk = !isHowMany || (
            askedValue != null &&
                askedValue.isInteger &&
                askedValue.num >= BigInteger.ZERO
            )
        sanity["how_many_non_neg_int"] = howManyOk
        if (wpConfig.checkHowManyNonNegativeInt && !howManyOk) {
            return rejected(
                question = question,
                trace = WordProblemTrace(
                    promptTokens = promptTokens,
                    rawOutput = rawOutput,
                    parseResult = parseLabel,
                    sanityChecks = sanity.toMap(),
                    verdict = "REJECTED",
                    internalSubcode = "WP_SANITY_HOW_MANY",
                    engineResult = solved.answerText,
                    slmMs = totalSlmMs,
                    retried = retried,
                ),
            )
        }

        // Sanity check (e): keep the question's unit word in the answer line.
        val unitWord = if (wpConfig.checkKeepUnitWord) extractUnitWord(question) else null
        sanity["unit_word_kept"] = unitWord != null || !wpConfig.checkKeepUnitWord

        val finalBody = buildString {
            val baseLines = solved.verbalizedBody.lines()
            if (baseLines.isNotEmpty()) {
                appendLine(baseLines.first()) // "My setup: ..."
                appendLine(wpConfig.setupCheckPromptLine)
                val rest = baseLines.drop(1).joinToString("\n").let { bodyRest ->
                    if (unitWord != null && !bodyRest.contains(unitWord, ignoreCase = true)) {
                        "$bodyRest $unitWord"
                    } else {
                        bodyRest
                    }
                }
                if (rest.isNotBlank()) append(rest)
            } else {
                append(solved.verbalizedBody)
            }
        }.trimEnd()

        return WordProblemStageOutput(
            answerCard = AnswerCard(
                body = finalBody,
                steps = solved.verbalizedSteps,
                citations = emptyList(),
                fallbackReason = null,
                tryAnywayAvailable = false,
                isApproximate = solved.isApproximate,
            ),
            trace = WordProblemTrace(
                promptTokens = promptTokens,
                rawOutput = rawOutput,
                parseResult = parseLabel,
                sanityChecks = sanity.toMap(),
                verdict = "SOLVED",
                internalSubcode = null,
                engineResult = solved.answerText,
                slmMs = totalSlmMs,
                retried = retried,
            ),
        )
    }

    private suspend fun callSlm(
        question: String,
        retryFormatOnly: Boolean,
        onLoadingChanged: (Boolean) -> Unit,
    ) = slmMutex.withLock {
        withTimeout(wpConfig.timeoutMs) {
            val basePrompt = wpConfig.userPromptTemplate.replace("{{QUESTION}}", question)
            val userPrompt = if (retryFormatOnly) {
                "$basePrompt\nRespond ONLY with:\nunknowns: <var>\nequations:\n<equation>\nask: <var>"
            } else {
                basePrompt
            }
            slm.generate(
                request = SlmGenerationRequest(
                    systemPrompt = wpConfig.systemPrompt,
                    userPrompt = userPrompt,
                    maxNewTokens = minOf(wpConfig.maxNewTokens, config.tokenBudgets.wordProblemSetupMaxTokens),
                    temperature = wpConfig.temperature,
                    topP = wpConfig.topP,
                    topK = wpConfig.topK,
                    stopTokens = config.retrieval.slmStopTokens,
                    enableThinking = false,
                    grammar = wpConfig.gbnfGrammar,
                ),
                onLoadingChanged = onLoadingChanged,
            )
        }
    }

    private fun rejected(
        question: String,
        trace: WordProblemTrace,
    ): WordProblemStageOutput = WordProblemStageOutput(
        answerCard = AnswerCard(
            body = wpConfig.setupRejectedMessage,
            steps = emptyList(),
            citations = similarExamplesProvider.findSimilar(
                question = question,
                limit = config.tamilLookup.maxSimilarExamples,
            ),
            fallbackReason = FallbackReason.UNSUPPORTED_MATH,
            tryAnywayAvailable = false,
        ),
        trace = trace,
    )

    internal data class ParsedSetupFormat(
        val unknowns: List<Char>,
        val equations: List<String>,
        val ask: Char,
    )

    internal fun parseSetupFormat(raw: String): ParsedSetupFormat? {
        val cleaned = raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isEmpty()) return null

        val lines = cleaned.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var unknowns: List<Char>? = null
        val equations = mutableListOf<String>()
        var ask: Char? = null
        var inEquations = false

        for (line in lines) {
            val lower = line.lowercase(Locale.ROOT)
            when {
                lower.startsWith("unknowns:") || lower.startsWith("unknown:") -> {
                    inEquations = false
                    val rest = line.substringAfter(':').trim()
                    val vars = rest.split(',', ' ')
                        .map { it.trim().lowercase(Locale.ROOT) }
                        .filter { it.length == 1 && it[0] in 'a'..'z' }
                        .map { it[0] }
                    if (vars.isEmpty()) return null
                    unknowns = vars
                }
                lower.startsWith("equations:") || lower.startsWith("equation:") -> {
                    inEquations = true
                    val rest = line.substringAfter(':').trim()
                    if (rest.isNotEmpty()) {
                        equations += rest.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                    }
                }
                lower.startsWith("ask:") -> {
                    inEquations = false
                    val rest = line.substringAfter(':').trim().lowercase(Locale.ROOT)
                    if (rest.length != 1 || rest[0] !in 'a'..'z') return null
                    ask = rest[0]
                }
                inEquations -> {
                    equations += line.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                }
            }
        }

        if (unknowns == null || equations.isEmpty() || ask == null) return null
        if (equations.any { '=' !in it }) return null
        return ParsedSetupFormat(unknowns, equations, ask)
    }

    private fun extractTaskVariables(task: Task): Set<Char> = when (task) {
        is Task.LinearEquation -> setOf(task.variable)
        is Task.LinearSystem -> setOf(task.var1, task.var2)
        is Task.Arithmetic -> extractExprVariables(task.expr)
        else -> emptySet()
    }

    private fun extractExprVariables(expr: Expr): Set<Char> = when (expr) {
        is Expr.Num -> emptySet()
        is Expr.Var -> setOf(expr.name)
        is Expr.UnaryMinus -> extractExprVariables(expr.operand)
        is Expr.Add -> extractExprVariables(expr.left) + extractExprVariables(expr.right)
        is Expr.Sub -> extractExprVariables(expr.left) + extractExprVariables(expr.right)
        is Expr.Mul -> extractExprVariables(expr.left) + extractExprVariables(expr.right)
        is Expr.Div -> extractExprVariables(expr.left) + extractExprVariables(expr.right)
        is Expr.Pow -> extractExprVariables(expr.base) + extractExprVariables(expr.exponent)
        is Expr.Sqrt -> extractExprVariables(expr.operand)
    }

    private fun checkNumbersAllowed(question: String, equations: List<String>): Boolean {
        val normQ = normalizeDigits(question)
        val qNumbers = NUMBER_REGEX.findAll(normQ)
            .mapNotNull { canonicalNumber(it.value) }
            .toMutableSet()

        val qLower = normQ.lowercase(Locale.ROOT)
        for ((keyword, constants) in wpConfig.impliedConstantsByKeyword) {
            val matched = if (keyword.all { it.isLetterOrDigit() || it == ' ' }) {
                Regex("\\b${Regex.escape(keyword)}\\b").containsMatchIn(qLower)
            } else {
                keyword in qLower
            }
            if (matched) {
                constants.mapNotNullTo(qNumbers) { canonicalNumber(it) }
            }
        }

        val eqNumbers = equations.flatMap { eq ->
            NUMBER_REGEX.findAll(normalizeDigits(eq)).mapNotNull { canonicalNumber(it.value) }.toList()
        }
        return eqNumbers.all { it in qNumbers }
    }

    private fun normalizeDigits(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (ch in '\u0BE6'..'\u0BEF') {
                append(('0'.code + (ch.code - 0x0BE6)).toChar())
            } else if (Character.isDigit(ch) && ch !in '0'..'9') {
                val d = Character.getNumericValue(ch)
                if (d in 0..9) append(('0'.code + d).toChar()) else append(ch)
            } else {
                append(ch)
            }
        }
    }

    private fun canonicalNumber(raw: String): String? =
        try {
            BigDecimal(raw).stripTrailingZeros().toPlainString()
        } catch (_: NumberFormatException) {
            null
        }

    private fun extractAskedRational(value: SolvedValue, ask: Char): Rational? = when (value) {
        is SolvedValue.LinearSolution -> value.value
        is SolvedValue.SystemSolution -> when (ask) {
            value.var1 -> value.val1
            value.var2 -> value.val2
            else -> null
        }
        is SolvedValue.ExactRational -> value.value
        else -> null
    }

    private fun extractUnitWord(question: String): String? {
        HOW_MANY_UNIT_REGEX.find(question)?.groupValues?.getOrNull(1)?.let { candidate ->
            val clean = candidate.lowercase(Locale.ROOT)
            if (clean !in NON_UNIT_STOP_WORDS) return clean
        }
        IN_UNIT_REGEX.find(question)?.groupValues?.getOrNull(1)?.let { candidate ->
            val clean = candidate.lowercase(Locale.ROOT)
            if (clean !in NON_UNIT_STOP_WORDS) return clean
        }
        val lower = question.lowercase(Locale.ROOT)
        for (unit in KNOWN_UNITS) {
            if (Regex("\\b${Regex.escape(unit)}\\b").containsMatchIn(lower)) {
                return unit
            }
        }
        return null
    }

    companion object {
        private val NUMBER_REGEX = Regex("\\d+(?:\\.\\d+)?")
        private val HOW_MANY_UNIT_REGEX = Regex(
            "\\bhow\\s+many\\s+(?:more\\s+|total\\s+)?([a-zA-Z]{2,20})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val IN_UNIT_REGEX = Regex(
            "\\bin\\s+(rupees|dollars|euros|km|cm|mm|m|kg|g|mg|hours|minutes|seconds|days|weeks|months|years|liters|litres|ml)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val NON_UNIT_STOP_WORDS = setOf(
            "are", "were", "is", "was", "do", "does", "did", "can", "will", "would",
            "more", "less", "left", "total", "there", "they", "each", "altogether",
        )
        private val KNOWN_UNITS = listOf(
            "rupees", "km", "cm", "mm", "kg", "mg", "hours", "minutes", "seconds",
            "days", "weeks", "months", "years", "liters", "litres", "degrees",
        )
    }
}
