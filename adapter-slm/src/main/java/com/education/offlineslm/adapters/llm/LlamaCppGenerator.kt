package com.education.offlineslm.adapters.llm

import android.content.Context
import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.ModelInitializationException
import com.education.offlineslm.contracts.Token
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [Generator] backed by `llama.cpp` for **Qwen3 0.6B GGUF** (`Qwen3-0.6B-Q5_K_M.gguf`).
 *
 * Features:
 * - Lazy model loading off the main thread (`ensureLoaded`) with explicit error distinction.
 * - GGUF Jinja chat-template rendering (`chatMessages`, `enableThinking`) when structured messages are supplied.
 * - Full sampling parameter forwarding (`temperature`, `topP`, `topK`, `maxNewTokens`, `stopTokens`).
 * - Streaming token emission via [callbackFlow] with native cancellation on coroutine cancel.
 * - Typed [GenerationOutOfMemoryException] / [ModelInitializationException] / [IllegalStateException] propagation.
 */
class LlamaCppGenerator(
    private val modelFile: File,
    override val maxContext: Int = DEFAULT_CONTEXT_SIZE,
    private val threads: Int = DEFAULT_THREADS,
    private val backendProvider: () -> LlamaNativeBackend = { LlamaCppNative }
) : Generator, AutoCloseable {

    private val stateLock = Any()
    private var nativeHandle: Long = 0L

    @Volatile
    var lastStopReason: com.education.offlineslm.contracts.StopReason = com.education.offlineslm.contracts.StopReason.EOS
        private set

    @Volatile
    var lastGeneratedTokens: Int = 0
        private set

    val isLoaded: Boolean
        get() = synchronized(stateLock) { nativeHandle != 0L }

    fun ensureLoaded(): Long {
        synchronized(stateLock) {
            if (nativeHandle != 0L) return nativeHandle
            if (!modelFile.exists() || modelFile.length() == 0L) {
                throw ModelInitializationException(
                    "GGUF model file missing or empty: ${modelFile.absolutePath}"
                )
            }
            val handle = try {
                backendProvider().loadModel(modelFile.absolutePath, maxContext, threads)
            } catch (oom: OutOfMemoryError) {
                throw GenerationOutOfMemoryException(
                    "Out of memory loading ${modelFile.name}: ${oom.message}"
                )
            } catch (err: LinkageError) {
                throw ModelInitializationException(
                    "Native llama.cpp library failed to load: ${err.message}",
                    err
                )
            }
            if (handle == 0L) {
                throw GenerationOutOfMemoryException(
                    "Failed to allocate llama.cpp model/context for ${modelFile.name} (n_ctx=$maxContext)"
                )
            }
            nativeHandle = handle
            return handle
        }
    }

    override fun countTokens(text: String): Int {
        if (text.isEmpty()) return 0
        val handle = synchronized(stateLock) { nativeHandle }
        return if (handle != 0L) {
            backendProvider().countTokens(handle, text)
        } else {
            // Fast fallback estimate before model is loaded:
            // ASCII averages ~4 chars/token; non-ASCII scripts (e.g. Tamil) average ~1.5-2 tokens/char.
            var asciiChars = 0
            var nonAsciiChars = 0
            for (ch in text) {
                if (ch.code < 128) asciiChars++ else nonAsciiChars++
            }
            maxOf(1, (asciiChars + 3) / 4 + nonAsciiChars * 2)
        }
    }

    override fun generate(
        prompt: String,
        params: GenerationParams
    ): Flow<Token> = callbackFlow {
        val cancelled = AtomicBoolean(false)
        val stopTokens = params.stopTokens.ifEmpty { Qwen3ChatTemplate.DEFAULT_STOP_TOKENS }
        val roles = params.chatMessages.map { it.role }.toTypedArray()
        val contents = params.chatMessages.map { it.content }.toTypedArray()

        val job = launch(Dispatchers.IO) {
            try {
                val handle = ensureLoaded()
                val status = backendProvider().generate(
                    handle = handle,
                    prompt = prompt,
                    maxNewTokens = params.maxNewTokens,
                    temperature = params.temperature,
                    topP = params.topP,
                    topK = params.topK,
                    stopTokens = stopTokens.toTypedArray(),
                    messageRoles = roles,
                    messageContents = contents,
                    enableThinking = params.enableThinking,
                    grammar = params.grammar,
                    callback = TokenCallback { piece ->
                        if (cancelled.get()) return@TokenCallback false
                        if (piece.isNotEmpty()) {
                            trySend(Token(piece))
                        }
                        !cancelled.get()
                    }
                )
                if (status != 0 && !cancelled.get()) {
                    throw IllegalStateException(describeNativeError(status))
                }
                val stopCode = backendProvider().lastStopReason(handle)
                val genTokens = backendProvider().lastGeneratedTokens(handle)
                lastStopReason = when {
                    cancelled.get() -> com.education.offlineslm.contracts.StopReason.CANCEL
                    stopCode == 1 -> com.education.offlineslm.contracts.StopReason.MAX_TOKENS
                    stopCode == 2 -> com.education.offlineslm.contracts.StopReason.STOP_STRING
                    stopCode == 3 -> com.education.offlineslm.contracts.StopReason.CANCEL
                    stopCode == 4 -> com.education.offlineslm.contracts.StopReason.ERROR
                    !params.grammar.isNullOrBlank() -> com.education.offlineslm.contracts.StopReason.GRAMMAR
                    else -> com.education.offlineslm.contracts.StopReason.EOS
                }
                lastGeneratedTokens = genTokens
                close()
            } catch (t: Throwable) {
                close(t)
            }
        }

        awaitClose {
            cancelled.set(true)
            val handle = synchronized(stateLock) { nativeHandle }
            if (handle != 0L) {
                backendProvider().cancel(handle)
            }
            job.cancel()
        }
    }

    private fun describeNativeError(status: Int): String = when (status) {
        -1 -> "llama.cpp native context is not initialized"
        -2 -> "llama.cpp prompt tokenization or parameter validation failed"
        -3 -> "llama.cpp prompt evaluation failed (context window exceeded or decode error)"
        -4 -> "llama.cpp token generation decode failed or prompt exceeded context limit"
        -5 -> "llama.cpp JNI callback or UTF-8 conversion failed"
        else -> "llama.cpp generation failed with native status code $status"
    }

    fun unload() {
        synchronized(stateLock) {
            if (nativeHandle != 0L) {
                backendProvider().unloadModel(nativeHandle)
                nativeHandle = 0L
            }
        }
    }

    override fun close() {
        unload()
    }

    companion object {
        const val DEFAULT_MODEL_FILENAME = "Qwen3-0.6B-Q5_K_M.gguf"
        const val DEFAULT_CONTEXT_SIZE = 2048
        val DEFAULT_THREADS: Int
            get() = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        /**
         * Copies the GGUF model from Android assets to [targetDir] if not already present.
         */
        suspend fun fromAssets(
            context: Context,
            assetName: String = DEFAULT_MODEL_FILENAME,
            targetDir: File = context.filesDir,
            maxContext: Int = DEFAULT_CONTEXT_SIZE,
            threads: Int = DEFAULT_THREADS
        ): LlamaCppGenerator = withContext(Dispatchers.IO) {
            val destination = File(targetDir, assetName)
            if (!destination.exists() || destination.length() == 0L) {
                destination.parentFile?.mkdirs()
                val tmp = File(destination.parentFile, "${destination.name}.tmp")
                context.assets.open(assetName).use { input ->
                    tmp.outputStream().buffered().use { output ->
                        input.copyTo(output, bufferSize = 1024 * 1024)
                    }
                }
                if (!tmp.renameTo(destination)) {
                    tmp.copyTo(destination, overwrite = true)
                    tmp.delete()
                }
            }
            LlamaCppGenerator(
                modelFile = destination,
                maxContext = maxContext,
                threads = threads
            )
        }
    }
}
