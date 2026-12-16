
package com.example.oflineeducationapp

import android.content.Context
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

class GraniteOnnxTest(private val context: Context) {

    fun testModelInference(
        text: String = "What is photosynthesis?"
    ): String {

        // 1. Load the tokenizer from assets.
        val tokenizer = context.assets.open("tokenizer.json").use { input ->
            HuggingFaceTokenizer.newInstance(input, null)
        }

        try {

            // 2. Convert ordinary text into token IDs.
            val encoding = tokenizer.encode(text)

            val ids = encoding.ids
            val mask = encoding.attentionMask

            // 3. Prepare the ONNX model.
            val modelFile = File(context.filesDir, "model.onnx")

            if (!modelFile.exists()) {
                context.assets.open("model.onnx").use { input ->
                    modelFile.outputStream().buffered().use { output ->
                        input.copyTo(output, 1024 * 1024)
                    }
                }
            }

            val environment = OrtEnvironment.getEnvironment()
            val session = environment.createSession(modelFile.absolutePath)

            try {

                // 4. Create ONNX input tensors.
                val inputShape = longArrayOf(1, ids.size.toLong())

                val idsTensor = OnnxTensor.createTensor(
                    environment,
                    LongBuffer.wrap(ids),
                    inputShape
                )

                val maskTensor = OnnxTensor.createTensor(
                    environment,
                    LongBuffer.wrap(mask),
                    inputShape
                )

                try {

                    val inputs = mapOf(
                        "input_ids" to idsTensor,
                        "attention_mask" to maskTensor
                    )

                    // 5. Run Granite inference.
                    val results = session.run(inputs)

                    try {

                        val outputTensor = results[0] as OnnxTensor
                        val output =
                            outputTensor.value as Array<Array<FloatArray>>

                        // 6. CLS pooling: take the first token's embedding.
                        val embedding = output[0][0]

                        // 7. L2 normalization.
                        val norm = sqrt(
                            embedding.sumOf {
                                it.toDouble() * it.toDouble()
                            }
                        )

                        val normalized = embedding.map {
                            (it / norm).toFloat()
                        }

                        // 8. Save embedding to CSV.
                        val embeddingFile = File(
                            context.getExternalFilesDir(null),
                            "phone_embedding.csv"
                        )

                        embeddingFile.writeText(
                            normalized.joinToString(",")
                        )

                        return """
                            GRANITE INFERENCE SUCCESSFUL!

                            Input text:
                            $text

                            Tokens:
                            ${encoding.tokens.contentToString()}

                            Input IDs:
                            ${ids.contentToString()}

                            Attention Mask:
                            ${mask.contentToString()}

                            Output shape:
                            ${output.size} x ${output[0].size} x ${embedding.size}

                            Embedding dimensions:
                            ${normalized.size}

                            Embedding norm:
                            ${
                            sqrt(
                                normalized.sumOf {
                                    it.toDouble() * it.toDouble()
                                }
                            )
                        }

                            First 5 values:
                            ${normalized.take(5)}
                        """.trimIndent()

                    } finally {
                        results.close()
                    }

                } finally {
                    idsTensor.close()
                    maskTensor.close()
                }

            } finally {
                session.close()
            }

        } finally {
            tokenizer.close()
        }
    }
}
