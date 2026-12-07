package com.lamboorg.mail.assistant

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val done: Long, val total: Long) : ModelState
    data object Ready : ModelState
    data class Failed(val message: String) : ModelState
    data object Unsupported : ModelState
}

enum class AssistTask(val label: String) {
    REPLY("Write a reply"),
    IMPROVE("Improve"),
    SHORTER("Shorter"),
    FORMAL("More formal"),
    FRIENDLY("Friendlier"),
    FIX("Fix spelling & grammar"),
    TRANSLATE("Translate"),
    CUSTOM("Custom"),
}

/**
 * The writing assistant: Qwen3 1.7B running fully on the phone through llama.cpp.
 * It's good in Italian, German, English and Japanese (and ~100 other languages).
 * Nothing you write leaves the phone.
 */
class Assistant(private val ctx: Context, private val scope: CoroutineScope) {
    private val dir = File(ctx.filesDir, "models").apply { mkdirs() }
    val modelFile = File(dir, MODEL_FILE)
    private val partFile = File(dir, "$MODEL_FILE.part")
    private val lock = Mutex()
    private var handle = 0L
    private var unloadJob: Job? = null
    private var downloadJob: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private fun initialState(): ModelState = when {
        !LlamaNative.available -> ModelState.Unsupported
        modelFile.exists() && modelFile.length() > 500_000_000 -> ModelState.Ready
        else -> ModelState.Missing
    }

    fun download() {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch(Dispatchers.IO) {
            val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
            try {
                var have = if (partFile.exists()) partFile.length() else 0L
                val req = Request.Builder().url(MODEL_URL).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("Download failed (HTTP ${resp.code})")
                    if (resp.code != 206) have = 0 // server ignored the range: start over
                    val body = resp.body ?: throw IllegalStateException("Empty download")
                    val total = have + body.contentLength().coerceAtLeast(0)
                    FileOutputStream(partFile, have > 0).use { out ->
                        val buf = ByteArray(256 * 1024)
                        val input = body.byteStream()
                        var done = have
                        var lastEmit = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit > 300) { _state.value = ModelState.Downloading(done, total); lastEmit = now }
                        }
                    }
                }
                if (partFile.length() < 500_000_000) throw IllegalStateException("Download incomplete, try again")
                partFile.renameTo(modelFile)
                _state.value = ModelState.Ready
            } catch (e: Exception) {
                _state.value = ModelState.Failed(e.message ?: "Download failed")
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        _state.value = initialState()
    }

    fun delete() {
        scope.launch {
            lock.withLock { unloadNow() }
            modelFile.delete()
            partFile.delete()
            _state.value = initialState()
        }
    }

    private fun unloadNow() {
        if (handle != 0L) {
            LlamaNative.free(handle)
            handle = 0L
        }
    }

    fun stop() {
        val h = handle
        if (h != 0L) LlamaNative.stop(h)
    }

    /**
     * Writes text for [task]. [draft] is what you've typed so far, [original] the e-mail you're
     * answering (if any), [instruction] your own words. [onText] gets the growing result.
     */
    suspend fun write(
        task: AssistTask,
        draft: String,
        original: String?,
        instruction: String,
        targetLanguage: String?,
        senderName: String,
        onText: (String) -> Unit,
    ): String = lock.withLock {
        withContext(Dispatchers.Default) {
            unloadJob?.cancel()
            if (handle == 0L) {
                if (!modelFile.exists()) throw IllegalStateException("Download the assistant first")
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8).let { if (it >= 8) 6 else it - 1 }
                handle = LlamaNative.load(modelFile.absolutePath, N_CTX, threads)
                if (handle == 0L) throw IllegalStateException("Couldn't load the model. Delete it in Settings and download it again.")
            }
            var budget = 2600
            var result = ""
            while (true) {
                val prompt = buildPrompt(task, draft.take(budget), original?.take(budget), instruction, targetLanguage, senderName)
                val bytes = ByteArrayOutputStream()
                val sink = object : TokenSink {
                    override fun onBytes(bytes2: ByteArray): Boolean {
                        bytes.write(bytes2)
                        val text = clean(String(bytes.toByteArray(), Charsets.UTF_8).trimEnd('�'))
                        onText(text)
                        return true
                    }
                }
                val n = LlamaNative.generate(handle, prompt.toByteArray(Charsets.UTF_8), MAX_NEW, 0.6f, 0.9f, sink)
                if (n == -2 && budget > 400) { budget /= 2; continue }
                if (n < 0) throw IllegalStateException("The assistant stopped (error $n)")
                result = clean(String(bytes.toByteArray(), Charsets.UTF_8))
                break
            }
            // Free the ~1.5 GB of memory a while after the last use.
            unloadJob = scope.launch {
                delay(3 * 60_000)
                lock.withLock { unloadNow() }
            }
            result
        }
    }

    private fun clean(s: String): String =
        s.replace(Regex("(?s)<think>.*?</think>"), "").replace("<think>", "").trim()

    private fun buildPrompt(
        task: AssistTask,
        draft: String,
        original: String?,
        instruction: String,
        lang: String?,
        sender: String,
    ): String {
        val system = buildString {
            append("You are the writing assistant of an e-mail app. Write only the e-mail body text that was asked for: ")
            append("no subject line, no explanations, no notes, no quotation marks around it, no placeholders like [Name] unless the name is unknown. ")
            append("Sound like a real person, natural and concise. ")
            if (sender.isNotBlank()) append("The user's name is $sender; sign with it when a sign-off fits. ")
            append("Language: ")
            append(
                when {
                    lang != null -> "write in $lang."
                    task == AssistTask.REPLY && original != null -> "answer in the language of the e-mail being answered, unless the user's instruction asks for another language."
                    else -> "keep the language of the text, or use the language of the user's instruction if there is no text yet."
                },
            )
        }
        val user = buildString {
            when (task) {
                AssistTask.REPLY -> {
                    append("Write a reply to the e-mail below.")
                    if (instruction.isNotBlank()) append(" What the reply should say: ").append(instruction)
                    if (draft.isNotBlank()) append("\n\nUse and improve these notes of mine:\n").append(draft)
                }
                AssistTask.IMPROVE -> append("Rewrite my draft so it reads clearly and naturally. Keep my meaning and tone.\n\nDraft:\n").append(draft)
                AssistTask.SHORTER -> append("Make my draft shorter and to the point. Keep everything important.\n\nDraft:\n").append(draft)
                AssistTask.FORMAL -> append("Rewrite my draft in a polite, formal tone (business / university).\n\nDraft:\n").append(draft)
                AssistTask.FRIENDLY -> append("Rewrite my draft in a warm, friendly tone.\n\nDraft:\n").append(draft)
                AssistTask.FIX -> append("Fix spelling, grammar and punctuation in my draft. Change nothing else.\n\nDraft:\n").append(draft)
                AssistTask.TRANSLATE -> append("Translate my draft. Keep the formatting and the tone.\n\nDraft:\n").append(draft)
                AssistTask.CUSTOM -> {
                    append(instruction)
                    if (draft.isNotBlank()) append("\n\nMy current draft:\n").append(draft)
                }
            }
            if (original != null && (task == AssistTask.REPLY || task == AssistTask.CUSTOM)) {
                append("\n\nThe e-mail I'm answering:\n<<<\n").append(original).append("\n>>>")
            }
        }
        // Qwen3 chat format, with an empty thinking block so it answers right away.
        return "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$user /no_think<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    companion object {
        const val MODEL_FILE = "Qwen3-1.7B-Q4_K_M.gguf"
        const val MODEL_URL = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf"
        const val MODEL_SIZE_LABEL = "1.1 GB"
        private const val N_CTX = 3072
        private const val MAX_NEW = 700
    }
}
