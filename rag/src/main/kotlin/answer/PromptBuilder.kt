package answer

import com.education.offlineslm.contracts.GlossaryEntry
import contracts.ChatTurn
import contracts.ScoredChunk

enum class ResponseLanguage(val code: String, val displayName: String) {
    ENGLISH("en", "English"),
    TAMIL("ta", "Tamil");

    companion object {
        fun fromCode(code: String?): ResponseLanguage? = when (code?.trim()?.lowercase()) {
            "ta", "tamil" -> TAMIL
            "en", "english" -> ENGLISH
            else -> null
        }
    }
}

data class CalculationContext(
    val expression: String,
    val result: String,
    val formula: String = "",
    val steps: List<String> = emptyList(),
    val intermediateResults: Map<String, String> = emptyMap(),
)

data class BuiltPrompt(
    val messages: List<ChatTurn>,
    val fallbackPrompt: String,
    val enableThinking: Boolean = false,
)

object PromptBuilder {
    val STOP_TOKENS = listOf("<|im_end|>", "<|endoftext|>")
    const val NO_THINK_DIRECTIVE = "/no_think"
    const val TAMIL_REPLY_MARKER = "தமிழில் மட்டுமே முழுமையாக பதிலளிக்கவும்"

    fun buildStructured(
        question: String,
        context: List<ScoredChunk>,
        responseLanguage: ResponseLanguage = ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
        isRetry: Boolean = false,
        glossary: List<GlossaryEntry> = emptyList(),
        isDirectOperationalMath: Boolean = false,
    ): BuiltPrompt {
        val system = buildSystemPrompt(
            responseLanguage = responseLanguage,
            hasContext = context.isNotEmpty() || glossary.isNotEmpty(),
            hasCalculation = calculation != null,
            isRetry = isRetry,
            isContinuation = false,
            isDirectOperationalMath = isDirectOperationalMath,
        )
        val user = buildUserPrompt(
            question = question,
            context = context,
            calculation = calculation,
            glossary = glossary,
        )
        val messages = listOf(
            ChatTurn(role = "system", content = system),
            ChatTurn(role = "user", content = user),
        )
        return BuiltPrompt(
            messages = messages,
            fallbackPrompt = formatChatMlFallback(system, user),
            enableThinking = false,
        )
    }

    fun buildContinuationStructured(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        responseLanguage: ResponseLanguage = ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
        isRetry: Boolean = false,
        glossary: List<GlossaryEntry> = emptyList(),
    ): BuiltPrompt {
        val system = buildSystemPrompt(
            responseLanguage = responseLanguage,
            hasContext = context.isNotEmpty() || glossary.isNotEmpty(),
            hasCalculation = calculation != null,
            isRetry = isRetry,
            isContinuation = true,
        )
        val user = buildUserPrompt(
            question = question,
            context = context,
            calculation = calculation,
            glossary = glossary,
        )
        val messages = listOf(
            ChatTurn(role = "system", content = system),
            ChatTurn(role = "user", content = user),
            ChatTurn(role = "assistant", content = partialAnswer),
        )
        return BuiltPrompt(
            messages = messages,
            fallbackPrompt = formatChatMlFallback(system, user) + partialAnswer,
            enableThinking = false,
        )
    }

    /** Qwen3 fallback prompt format (non-thinking mode with `/no_think` in user turn). */
    fun build(
        question: String,
        context: List<ScoredChunk>,
        replyInTamil: Boolean = false,
        responseLanguage: ResponseLanguage = if (replyInTamil) ResponseLanguage.TAMIL else ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
    ): String = buildStructured(
        question = question,
        context = context,
        responseLanguage = responseLanguage,
        calculation = calculation,
        isRetry = false,
    ).fallbackPrompt

    /** Stricter retry prompt used by OutputGuard retry-once flow when the first answer failed validation. */
    fun buildRetry(
        question: String,
        context: List<ScoredChunk>,
        replyInTamil: Boolean = false,
        responseLanguage: ResponseLanguage = if (replyInTamil) ResponseLanguage.TAMIL else ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
    ): String = buildStructured(
        question = question,
        context = context,
        responseLanguage = responseLanguage,
        calculation = calculation,
        isRetry = true,
    ).fallbackPrompt

    /** Continuation prompt that pre-fills the assistant's partial answer so Qwen3 continues seamlessly within context. */
    fun buildContinuation(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        replyInTamil: Boolean = false,
        responseLanguage: ResponseLanguage = if (replyInTamil) ResponseLanguage.TAMIL else ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
    ): String = buildContinuationStructured(
        question = question,
        context = context,
        partialAnswer = partialAnswer,
        responseLanguage = responseLanguage,
        calculation = calculation,
        isRetry = false,
    ).fallbackPrompt

    fun buildContinuationRetry(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        replyInTamil: Boolean = false,
        responseLanguage: ResponseLanguage = if (replyInTamil) ResponseLanguage.TAMIL else ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
    ): String = buildContinuationStructured(
        question = question,
        context = context,
        partialAnswer = partialAnswer,
        responseLanguage = responseLanguage,
        calculation = calculation,
        isRetry = true,
    ).fallbackPrompt

    private fun buildSystemPrompt(
        responseLanguage: ResponseLanguage,
        hasContext: Boolean,
        hasCalculation: Boolean,
        isRetry: Boolean,
        isContinuation: Boolean,
        isDirectOperationalMath: Boolean = false,
    ): String = buildString {
        if (isDirectOperationalMath && !hasContext && !hasCalculation) {
            append(
                "You are an offline educational math assistant for school students. " +
                    "Answer this simple mathematical operational question directly and accurately using clear, concise examples or steps in 1-3 short sentences. " +
                    "Never invent textbook citations or expose internal chunk IDs, passage IDs, or system details. "
            )
            when (responseLanguage) {
                ResponseLanguage.ENGLISH -> append("Write your entire response in English.")
                ResponseLanguage.TAMIL -> append("Write your entire response in Tamil ($TAMIL_REPLY_MARKER).")
            }
            if (isRetry) {
                append(" Provide a direct, accurate mathematical answer in 1-3 short sentences in ${responseLanguage.displayName}.")
            }
            return@buildString
        }
        append("You are an offline educational study assistant for school students. ")
        when {
            hasContext && hasCalculation -> append(
                "Answer using the Retrieved Textbook Context and the Authoritative Calculation Tool Result below. " +
                    "Clearly distinguish textbook facts from the calculation tool output. "
            )
            hasCalculation -> append(
                "Explain the Authoritative Calculation Tool Result below clearly for the student. "
            )
            else -> append(
                "Answer strictly from the Retrieved Textbook Context below. "
            )
        }
        if (hasCalculation) {
            append(
                "Treat the calculation tool result as authoritative: do not independently recompute, alter, or contradict the final answer, " +
                    "and do not invent intermediate calculation steps that were not supplied. "
            )
        }
        append(
            "Never invent textbook facts, formulas, equations, or citations. " +
                "Never expose internal chunk IDs, passage IDs, or system details. " +
                "Use simple, student-friendly language and keep your explanation concise. "
        )
        when (responseLanguage) {
            ResponseLanguage.ENGLISH -> append(
                "Write your entire response in English. " +
                    "If retrieved passages are in another language, use their facts to explain the answer in English without translating the entire source passage word-for-word. " +
                    "If the supplied material does not contain enough information, clearly say you cannot find enough information in the textbook."
            )
            ResponseLanguage.TAMIL -> append(
                "Write your entire response in Tamil ($TAMIL_REPLY_MARKER). " +
                    "If retrieved passages or tool outputs are in English or another language, use their facts to explain the answer in Tamil without unnecessarily translating every word of the source passage. " +
                    "If the supplied material does not contain enough information, clearly say so in Tamil (\"பாடப்புத்தகத்தில் இதற்கான போதிய தகவல் கிடைக்கவில்லை\")."
            )
        }
        if (isContinuation) {
            append(" Continue the incomplete answer below using only the context. Do not repeat what is already written.")
        }
        if (isRetry) {
            append(
                " Strict grounding check: state only facts directly supported by the supplied context or calculation tool result, " +
                    "and reply strictly in ${responseLanguage.displayName}."
            )
        }
    }.trim()

    private fun buildUserPrompt(
        question: String,
        context: List<ScoredChunk>,
        calculation: CalculationContext?,
        glossary: List<GlossaryEntry> = emptyList(),
    ): String = buildString {
        if (context.isNotEmpty()) {
            val ctx = context.mapIndexed { idx, chunk ->
                val title = chunk.headingPath.ifBlank { "Textbook" }
                val pageInfo = chunk.page?.let { ", p.$it" }.orEmpty()
                "[Passage ${idx + 1} | $title$pageInfo]\n${chunk.text}"
            }.joinToString("\n\n")
            append("Context:\n")
            append(ctx)
            append("\n\n")
        }
        if (glossary.isNotEmpty()) {
            append("Glossary Definitions:\n")
            append(glossary.joinToString("\n") { "- ${it.term}: ${it.meaningEn}" })
            append("\n\n")
        }
        if (calculation != null) {
            append("Authoritative Calculation Tool Result:\n")
            append("Expression: ${calculation.expression}\n")
            append("Final Answer: ${calculation.result}")
            if (calculation.formula.isNotBlank()) {
                append("\nFormula: ${calculation.formula}")
            }
            if (calculation.steps.isNotEmpty()) {
                append("\nSupplied Steps:\n")
                calculation.steps.forEachIndexed { idx, step ->
                    append("${idx + 1}. $step\n")
                }
            } else {
                append("\n")
            }
            append("\n")
        }
        append("Question: ")
        append(question.trim())
        append("\n")
        append(NO_THINK_DIRECTIVE)
    }

    private fun formatChatMlFallback(system: String, user: String): String = buildString {
        append("<|im_start|>system\n$system\n<|im_end|>\n")
        append("<|im_start|>user\n$user\n<|im_end|>\n")
        append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
    }

    /** Token count of the prompt skeleton (system rules + question + Qwen3 tags) excluding chunks. */
    fun estimateOverheadTokens(
        question: String,
        countTokens: (String) -> Int,
        replyInTamil: Boolean = false,
        responseLanguage: ResponseLanguage = if (replyInTamil) ResponseLanguage.TAMIL else ResponseLanguage.ENGLISH,
        calculation: CalculationContext? = null,
    ): Int = countTokens(
        build(
            question = question,
            context = emptyList(),
            responseLanguage = responseLanguage,
            calculation = calculation,
        )
    )
}
