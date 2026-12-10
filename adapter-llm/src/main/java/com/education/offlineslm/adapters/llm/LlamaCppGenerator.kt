package com.education.offlineslm.adapters.llm

import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.Token
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

class LlamaCppGenerator(
    private val modelPath: String,
    private val staticPrefix: String = "",
    override val maxContext: Int = 4096,
    private val threads: Int = 4
) : Generator, Closeable {

    interface TokenCallback {
        fun onToken(token: String): Boolean
    }

    private external fun nativeInit(modelPath: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeCountTokens(handle: Long, text: String): Int
    private external fun nativeGenerate(
        handle: Long,
        prefix: String,
        prompt: String,
        maxNewTokens: Int,
        temperature: Float,
        topP: Float,
        callback: TokenCallback
    ): Int
    private external fun nativeFree(handle: Long)

    private val lock = Any()

    @Volatile
    private var handle: Long = 0L

    private fun ensureLoaded(): Long {
        val current = handle
        if (current != 0L) return current
        synchronized(lock) {
            if (handle != 0L) return handle
            val h = nativeInit(modelPath, maxContext, threads)
            if (h == 0L) {
                throw GenerationOutOfMemoryException("Failed to load GGUF model at $modelPath")
            }
            handle = h
            return h
        }
    }

    override fun countTokens(text: String): Int {
        return try {
            val h = ensureLoaded()
            synchronized(lock) {
                nativeCountTokens(h, text)
            }
        } catch (_: Throwable) {
            // Safe fallback estimate if called before model load
            (text.length / 4).coerceAtLeast(1)
        }
    }

    override fun generate(prompt: String, params: GenerationParams): Flow<Token> = callbackFlow {
        val cancelled = AtomicBoolean(false)
        val job = launch(Dispatchers.IO) {
            try {
                val h = ensureLoaded()
                val rc = synchronized(lock) {
                    nativeGenerate(
                        handle = h,
                        prefix = staticPrefix,
                        prompt = prompt,
                        maxNewTokens = params.maxNewTokens,
                        temperature = params.temperature,
                        topP = params.topP,
                        callback = object : TokenCallback {
                            override fun onToken(token: String): Boolean {
                                if (cancelled.get() || !isActive) return false
                                trySend(Token(token))
                                return true
                            }
                        }
                    )
                }
                if (rc == -2) {
                    close(GenerationOutOfMemoryException("Decode failed / out of context memory"))
                } else {
                    close()
                }
            } catch (t: Throwable) {
                close(t)
            }
        }
        awaitClose {
            cancelled.set(true)
            job.cancel()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                nativeFree(handle)
                handle = 0L
            }
        }
    }

    companion object {
        init {
            System.loadLibrary("llama_jni")
        }
    }
}
