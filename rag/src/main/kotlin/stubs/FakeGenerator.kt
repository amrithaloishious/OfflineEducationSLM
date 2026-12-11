package stubs

import answer.PromptBuilder
import contracts.GenParams
import contracts.Generator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Streams an answer word by word.
 * When [sentence] is null, extracts a short grounded snippet from the prompt's Context section
 * so stub runs pass OutputGuard grounding checks; pass an explicit [sentence] to test fixed outputs.
 */
class FakeGenerator(
    private val sentence: String? = null,
    private val delayMs: Long = 20,
) : Generator {
    override fun generate(prompt: String, params: GenParams): Flow<String> = flow {
        val text = sentence ?: groundedSnippet(prompt)
        for (word in text.split(" ")) {
            emit("$word ")
            if (delayMs > 0) delay(delayMs)
        }
    }

    // Rough stand-in: one token per whitespace-separated word.
    override fun countTokens(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }

    private fun groundedSnippet(prompt: String): String {
        val isTamilPrompt = PromptBuilder.TAMIL_REPLY_MARKER in prompt
        val ctxIndex = prompt.indexOf("Context:\n")
        if (ctxIndex < 0) return if (isTamilPrompt) DEFAULT_TAMIL_SENTENCE else DEFAULT_SENTENCE
        val qIndex = prompt.indexOf("\n\nQuestion:", ctxIndex)
        val ctxBlock = if (qIndex > ctxIndex) prompt.substring(ctxIndex + 9, qIndex) else prompt.substring(ctxIndex + 9)
        val firstBodyLine = ctxBlock.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("[") }
            ?: return if (isTamilPrompt) DEFAULT_TAMIL_SENTENCE else DEFAULT_SENTENCE
        val words = firstBodyLine.split(Regex("\\s+")).take(12).joinToString(" ")
        return if (isTamilPrompt) {
            "பாடப்புத்தகத்தின் அடிப்படையில், $words"
        } else {
            "Based on the textbook, $words"
        }
    }

    private companion object {
        const val DEFAULT_SENTENCE = "This is a fake answer from the stub generator."
        const val DEFAULT_TAMIL_SENTENCE = "இது மாதிரி பதிலளிப்பான் வழங்கும் தமிழ் பதில் ஆகும்."
    }
}
