package com.education.offlineslm.adapters.llm

/**
 * Formats prompts for **Qwen3 0.6B** in **non-thinking mode** so the model does not
 * spend tokens on hidden `<think>...</think>` reasoning before answering.
 */
object Qwen3ChatTemplate {

    val DEFAULT_STOP_TOKENS: List<String> = listOf("<|im_end|>", "<|endoftext|>")

    fun format(
        systemPrompt: String,
        userPrompt: String
    ): String {
        return buildString {
            append("<|im_start|>system\n")
            append(systemPrompt.trim())
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append(userPrompt.trim())
            append("\n<|im_end|>\n")
            // Empty <think> block disables Qwen3 reasoning mode.
            append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
        }
    }
}
