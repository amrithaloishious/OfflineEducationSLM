package com.education.offlineslm.adapters.embedder

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer
import java.io.File

/**
 * Tokenized sequence ready for ONNX Runtime input tensors (`input_ids`, `attention_mask`).
 */
data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TokenizedInput) return false
        return inputIds.contentEquals(other.inputIds) &&
            attentionMask.contentEquals(other.attentionMask)
    }

    override fun hashCode(): Int {
        var result = inputIds.contentHashCode()
        result = 31 * result + attentionMask.contentHashCode()
        return result
    }
}

/**
 * Lazy, reusable wrapper around DJL's [HuggingFaceTokenizer] for Granite 97M R2 (`tokenizer.json`).
 */
class TokenizerHelper(
    private val tokenizerFile: File
) : AutoCloseable {

    private var tokenizer: HuggingFaceTokenizer? = null
    private val lock = Any()

    private fun getOrLoad(): HuggingFaceTokenizer {
        synchronized(lock) {
            tokenizer?.let { return it }
            require(tokenizerFile.exists()) {
                "Tokenizer file not found: ${tokenizerFile.absolutePath}"
            }
            // Ensure libc++_shared.so is loaded before libdjl_tokenizer.so on all Android linkers.
            runCatching { System.loadLibrary("c++_shared") }
            val loaded = HuggingFaceTokenizer.newInstance(tokenizerFile.toPath(), null)
            tokenizer = loaded
            return loaded
        }
    }

    fun encode(text: String): TokenizedInput {
        val encoding = synchronized(lock) {
            getOrLoad().encode(text)
        }
        return TokenizedInput(
            inputIds = encoding.ids,
            attentionMask = encoding.attentionMask
        )
    }

    override fun close() {
        synchronized(lock) {
            tokenizer?.close()
            tokenizer = null
        }
    }
}
