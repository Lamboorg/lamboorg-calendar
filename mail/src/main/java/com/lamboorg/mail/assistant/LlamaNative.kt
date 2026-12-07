package com.lamboorg.mail.assistant

/** Receives generated text as raw UTF-8 pieces; return false to stop. */
interface TokenSink {
    fun onBytes(bytes: ByteArray): Boolean
}

/** llama.cpp, compiled into the app (arm64 only). */
object LlamaNative {
    val available: Boolean by lazy { runCatching { System.loadLibrary("lamboorg_llm"); true }.getOrDefault(false) }

    @JvmStatic external fun load(path: String, nCtx: Int, nThreads: Int): Long
    @JvmStatic external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, temp: Float, topP: Float, sink: TokenSink): Int
    @JvmStatic external fun stop(handle: Long)
    @JvmStatic external fun free(handle: Long)
}
