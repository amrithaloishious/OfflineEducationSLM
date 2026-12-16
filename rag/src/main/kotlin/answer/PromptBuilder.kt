package answer

import contracts.ScoredChunk

object PromptBuilder {
    val STOP_TOKENS = listOf("<|im_end|>", "<|endoftext|>")
    const val TAMIL_REPLY_MARKER = "தமிழில் மட்டுமே முழுமையாக பதிலளிக்கவும்"

    private const val RULES_EN =
        "You are a study helper for school students. Answer only from the context below. " +
        "Use simple words for the student's grade. Answer in English. " +
        "If the context does not contain the answer, say you cannot find it in the textbook. " +
        "Do not write source IDs; the app adds them."

    private const val RULES_TA =
        "You are a study helper for school students. Answer only from the context below. " +
        "Use simple words for the student's grade. " +
        "Answer completely and strictly in Tamil ($TAMIL_REPLY_MARKER). " +
        "Even if the retrieved context passages are in English or another language, translate and explain all retrieved answers fully in Tamil without replying in English. " +
        "If the context does not contain the answer, say in Tamil that you cannot find it in the textbook (\"பாடப்புத்தகத்தில் இதற்கான விடை கிடைக்கவில்லை\"). " +
        "Do not write source IDs; the app adds them."

    /** Qwen3 chat template, non-thinking mode (empty think block). Verify against the GGUF's own template. */
    fun build(question: String, context: List<ScoredChunk>, replyInTamil: Boolean = false): String =
        buildWithRules(question, context, if (replyInTamil) RULES_TA else RULES_EN)

    /** Stricter retry prompt used by OutputGuard retry-once flow when the first answer failed grounding or language checks. */
    fun buildRetry(question: String, context: List<ScoredChunk>, replyInTamil: Boolean = false): String =
        buildWithRules(
            question,
            context,
            if (replyInTamil) {
                "$RULES_TA Ground every statement directly in the words and facts of the Context, and write the entire response only in Tamil (தமிழில் மட்டுமே எழுதவும்)."
            } else {
                "$RULES_EN Ground every statement directly in the words and facts of the Context."
            },
        )

    /** Continuation prompt that pre-fills the assistant's partial answer so Qwen3 continues seamlessly within context. */
    fun buildContinuation(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        replyInTamil: Boolean = false,
    ): String = buildContinuationWithRules(
        question = question,
        context = context,
        partialAnswer = partialAnswer,
        rules = if (replyInTamil) RULES_TA else RULES_EN,
    )

    fun buildContinuationRetry(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        replyInTamil: Boolean = false,
    ): String = buildContinuationWithRules(
        question = question,
        context = context,
        partialAnswer = partialAnswer,
        rules = if (replyInTamil) {
            "$RULES_TA Ground every statement directly in the words and facts of the Context, and write the entire response only in Tamil (தமிழில் மட்டுமே எழுதவும்)."
        } else {
            "$RULES_EN Ground every statement directly in the words and facts of the Context."
        },
    )

    private fun buildWithRules(question: String, context: List<ScoredChunk>, rules: String): String {
        val ctx = context.joinToString("\n\n") { "[${it.chunkId}] (${it.headingPath})\n${it.text}" }
        return buildString {
            append("<|im_start|>system\n$rules<|im_end|>\n")
            append("<|im_start|>user\nContext:\n$ctx\n\nQuestion: $question<|im_end|>\n")
            append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
        }
    }

    private fun buildContinuationWithRules(
        question: String,
        context: List<ScoredChunk>,
        partialAnswer: String,
        rules: String,
    ): String {
        val ctx = context.joinToString("\n\n") { "[${it.chunkId}] (${it.headingPath})\n${it.text}" }
        return buildString {
            append("<|im_start|>system\n$rules Continue the incomplete answer below using only the context. Do not repeat what is already written.<|im_end|>\n")
            append("<|im_start|>user\nContext:\n$ctx\n\nQuestion: $question<|im_end|>\n")
            append("<|im_start|>assistant\n<think>\n\n</think>\n\n$partialAnswer")
        }
    }

    /** Token count of the prompt skeleton (system rules + question + Qwen3 tags) excluding chunks. */
    fun estimateOverheadTokens(
        question: String,
        countTokens: (String) -> Int,
        replyInTamil: Boolean = false,
    ): Int = countTokens(build(question, emptyList(), replyInTamil = replyInTamil))
}
