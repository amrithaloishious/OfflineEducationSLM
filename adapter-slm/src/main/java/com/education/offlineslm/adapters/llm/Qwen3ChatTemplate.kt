package com.education.offlineslm.adapters.llm

/**
 * Fallback prompt formatter and stop-token definitions for **Qwen3 0.6B** in
 * **non-thinking mode** (`/no_think`).
 *
 * At runtime, [LlamaCppGenerator] passes structured `chatMessages` + `enableThinking = false`
 * directly to `llama.cpp`'s GGUF Jinja template engine (`common_chat_templates_apply`);
 * [format] is used only when a raw prompt fallback is needed without Jinja.
 */
object Qwen3ChatTemplate {

    const val NO_THINK_DIRECTIVE = "/no_think"
    val DEFAULT_STOP_TOKENS: List<String> = listOf("<|im_end|>", "<|endoftext|>")

    fun format(
        systemPrompt: String,
        userPrompt: String
    ): String {
        val trimmedUser = userPrompt.trim()
        val userWithDirective = if (NO_THINK_DIRECTIVE in trimmedUser) {
            trimmedUser
        } else {
            "$trimmedUser\n$NO_THINK_DIRECTIVE"
        }
        return buildString {
            append("<|im_start|>system\n")
            append(systemPrompt.trim())
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append(userWithDirective)
            append("\n<|im_end|>\n")
            append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
        }
    }
}
