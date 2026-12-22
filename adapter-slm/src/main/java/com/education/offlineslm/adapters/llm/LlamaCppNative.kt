package com.education.offlineslm.adapters.llm

/**
 * Callback invoked by native `llama.cpp` as each decoded token piece is produced.
 */
fun interface TokenCallback {
    /**
     * @return `true` to continue generation, `false` to abort early.
     */
    fun onToken(piece: String): Boolean
}

/**
 * Abstraction over `llama.cpp` native calls so [LlamaCppGenerator] can be unit-tested
 * on JVM without loading Android `.so` binaries.
 */
interface LlamaNativeBackend {
    fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long
    fun unloadModel(handle: Long)
    fun countTokens(handle: Long, text: String): Int
    fun generate(
        handle: Long,
        prompt: String,
        maxNewTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        stopTokens: Array<String>,
        messageRoles: Array<String>,
        messageContents: Array<String>,
        enableThinking: Boolean,
        grammar: String?,
        callback: TokenCallback
    ): Int

    fun cancel(handle: Long)
    fun lastStopReason(handle: Long): Int = 0
    fun lastGeneratedTokens(handle: Long): Int = 0
}

/**
 * Default JNI implementation backed by `libllama_android.so` (arm64-v8a).
 */
object LlamaCppNative : LlamaNativeBackend {

    init {
        System.loadLibrary("llama_android")
    }

    override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long =
        nativeLoadModel(modelPath, contextSize, threads)

    override fun unloadModel(handle: Long) = nativeUnloadModel(handle)

    override fun countTokens(handle: Long, text: String): Int =
        nativeCountTokens(handle, text)

    override fun generate(
        handle: Long,
        prompt: String,
        maxNewTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        stopTokens: Array<String>,
        messageRoles: Array<String>,
        messageContents: Array<String>,
        enableThinking: Boolean,
        grammar: String?,
        callback: TokenCallback
    ): Int = nativeGenerate(
        handle = handle,
        prompt = prompt,
        maxNewTokens = maxNewTokens,
        temperature = temperature,
        topP = topP,
        topK = topK,
        stopTokens = stopTokens,
        messageRoles = messageRoles,
        messageContents = messageContents,
        enableThinking = enableThinking,
        grammar = grammar,
        callback = callback
    )

    override fun cancel(handle: Long) = nativeCancel(handle)
    override fun lastStopReason(handle: Long): Int = nativeLastStopReason(handle)
    override fun lastGeneratedTokens(handle: Long): Int = nativeLastGeneratedTokens(handle)

    private external fun nativeLoadModel(modelPath: String, contextSize: Int, threads: Int): Long
    private external fun nativeUnloadModel(handle: Long)
    private external fun nativeCountTokens(handle: Long, text: String): Int
    private external fun nativeLastStopReason(handle: Long): Int
    private external fun nativeLastGeneratedTokens(handle: Long): Int
    private external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxNewTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        stopTokens: Array<String>,
        messageRoles: Array<String>,
        messageContents: Array<String>,
        enableThinking: Boolean,
        grammar: String?,
        callback: TokenCallback
    ): Int

    private external fun nativeCancel(handle: Long)
}
