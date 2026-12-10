package com.education.offlineslm.adapters.embedder

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer
import java.io.Closeable
import java.nio.file.Paths

data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray
)

class TokenizerHelper(
    tokenizerJsonPath: String,
    private val maxLength: Int = 512
) : Closeable {

    private val tokenizer: HuggingFaceTokenizer = HuggingFaceTokenizer.newInstance(
        Paths.get(tokenizerJsonPath),
        mapOf(
            "maxLength" to maxLength.toString(),
            "truncation" to "true",
            "padding" to "false"
        )
    )

    fun encode(text: String): TokenizedInput {
        val encoding = tokenizer.encode(text)
        val ids = encoding.ids
        val mask = encoding.attentionMask
        val len = minOf(ids.size, maxLength)
        return TokenizedInput(
            inputIds = ids.copyOf(len),
            attentionMask = mask.copyOf(len)
        )
    }

    override fun close() {
        tokenizer.close()
    }
}
