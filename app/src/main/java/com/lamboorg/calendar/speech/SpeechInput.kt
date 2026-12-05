package com.lamboorg.calendar.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.lamboorg.calendar.data.VoiceEngine
import com.lamboorg.calendar.data.VoiceLang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import java.io.File
import java.util.zip.ZipInputStream

sealed interface Listening {
    data object Idle : Listening
    data class Active(val partial: String, val engine: String) : Listening
    data class Done(val text: String) : Listening
    data class Error(val message: String) : Listening
    /** Offline voice is needed but its model isn't downloaded yet. */
    data class NeedsModel(val lang: VoiceLang) : Listening
}

/**
 * Hold-to-talk speech input. Uses the phone's speech service when there is one;
 * otherwise (e.g. GrapheneOS without Google) runs Vosk fully offline.
 */
class SpeechInput(
    private val context: Context,
    private val systemBroken: () -> Boolean = { false },
    private val markSystemBroken: () -> Unit = {},
) {
    private val _state = MutableStateFlow<Listening>(Listening.Idle)
    val state: StateFlow<Listening> = _state.asStateFlow()

    private var system: SpeechRecognizer? = null
    private var vosk: SpeechService? = null
    private var voskModel: Model? = null
    private var voskModelLang: VoiceLang? = null
    private var lastPartial = ""
    private var stopRequested = false
    private var currentLang = VoiceLang.EN

    fun systemAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun usesOffline(engine: VoiceEngine): Boolean = when (engine) {
        VoiceEngine.OFFLINE -> true
        VoiceEngine.SYSTEM -> false
        VoiceEngine.AUTO -> !systemAvailable() || systemBroken()
    }

    fun reset() { _state.value = Listening.Idle }

    /** Starts listening. Call [stop] when the button is released. */
    fun start(lang: VoiceLang, engine: VoiceEngine) {
        stopRequested = false
        lastPartial = ""
        currentLang = lang
        if (usesOffline(engine)) startVosk(lang) else startSystem(lang)
    }

    fun stop() {
        stopRequested = true
        system?.stopListening()
        vosk?.let { svc ->
            svc.stop()
            // Vosk delivers its final result asynchronously; don't wait forever for it.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (vosk === svc && _state.value is Listening.Active) finish(lastPartial)
            }, 1500)
        }
    }

    fun cancel() {
        stopRequested = true
        system?.cancel()
        vosk?.cancel()
        _state.value = Listening.Idle
    }

    fun release() {
        system?.destroy(); system = null
        vosk?.shutdown(); vosk = null
        voskModel?.close(); voskModel = null; voskModelLang = null
    }

    private fun finish(text: String) {
        vosk?.shutdown(); vosk = null
        val t = text.trim()
        _state.value = if (t.isEmpty()) Listening.Error("Didn't catch that") else Listening.Done(t)
    }

    // ---- system recognizer ---------------------------------------------------------

    private fun startSystem(lang: VoiceLang) {
        val rec = system ?: SpeechRecognizer.createSpeechRecognizer(context).also { system = it }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { _state.value = Listening.Active("", "system") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (lastPartial.isNotBlank() && stopRequested) { _state.value = Listening.Done(lastPartial); return }
                val benign = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                if (!benign) {
                    // The phone's speech service is there but doesn't work (common on de-Googled phones):
                    // switch to offline voice now and from now on.
                    markSystemBroken()
                    _state.value = when {
                        !VoskModels.installed(context, currentLang) -> Listening.NeedsModel(currentLang)
                        !stopRequested -> { startVosk(currentLang); return }
                        else -> Listening.Error("Phone speech service failed, switched to offline voice. Hold again.")
                    }
                    return
                }
                _state.value = Listening.Error(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech service needs a connection"
                        else -> "Speech recognition failed ($error)"
                    },
                )
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                _state.value = if (text.isBlank()) Listening.Error("Didn't catch that") else Listening.Done(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) {
                    lastPartial = text
                    _state.value = Listening.Active(text, "system")
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
        }
        _state.value = Listening.Active("", "system")
        rec.startListening(intent)
    }

    // ---- Vosk (offline) ------------------------------------------------------------

    private fun startVosk(lang: VoiceLang) {
        val dir = VoskModels.dir(context, lang)
        if (!VoskModels.installed(context, lang)) {
            _state.value = Listening.NeedsModel(lang)
            return
        }
        try {
            if (voskModel == null || voskModelLang != lang) {
                voskModel?.close()
                voskModel = Model(dir.absolutePath)
                voskModelLang = lang
            }
            val recognizer = Recognizer(voskModel, 16000f)
            val svc = SpeechService(recognizer, 16000f)
            vosk = svc
            _state.value = Listening.Active("", "offline")
            svc.startListening(object : org.vosk.android.RecognitionListener {
                override fun onPartialResult(hypothesis: String?) {
                    val p = field(hypothesis, "partial")
                    if (p.isNotBlank()) {
                        lastPartial = joinVosk(committed, p, lang)
                        _state.value = Listening.Active(lastPartial, "offline")
                    }
                }
                override fun onResult(hypothesis: String?) {
                    val r = field(hypothesis, "text")
                    if (r.isNotBlank()) {
                        committed = joinVosk(committed, r, lang)
                        lastPartial = committed
                        _state.value = Listening.Active(lastPartial, "offline")
                    }
                }
                override fun onFinalResult(hypothesis: String?) {
                    val r = field(hypothesis, "text")
                    if (r.isNotBlank()) committed = joinVosk(committed, r, lang)
                    if (committed.isNotBlank()) lastPartial = committed
                    if (stopRequested) finish(lastPartial)
                }
                override fun onError(exception: Exception?) { _state.value = Listening.Error(exception?.message ?: "Offline recognition failed") }
                override fun onTimeout() {}
                private var committed = ""
            })
        } catch (e: Exception) {
            _state.value = Listening.Error(e.message ?: "Offline recognition failed")
        }
    }

    private fun joinVosk(a: String, b: String, lang: VoiceLang): String {
        val sep = if (lang == VoiceLang.JA) "" else " "
        val bb = if (lang == VoiceLang.JA) b.replace(" ", "") else b
        return if (a.isBlank()) bb else a + sep + bb
    }

    private fun field(json: String?, key: String): String =
        runCatching { Json.parseToJsonElement(json ?: "{}").jsonObject[key]?.jsonPrimitive?.content }.getOrNull().orEmpty()
}

/** Offline Vosk models, downloaded on demand (they're too big to ship in the APK). */
object VoskModels {
    data class Info(val lang: VoiceLang, val name: String, val url: String, val sizeMb: Int)

    val models = mapOf(
        VoiceLang.EN to Info(VoiceLang.EN, "vosk-model-small-en-us-0.15", "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip", 40),
        VoiceLang.JA to Info(VoiceLang.JA, "vosk-model-small-ja-0.22", "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip", 48),
    )

    fun dir(context: Context, lang: VoiceLang) = File(context.filesDir, "vosk/${lang.name.lowercase()}")
    fun installed(context: Context, lang: VoiceLang) = File(dir(context, lang), ".ready").exists()

    fun delete(context: Context, lang: VoiceLang) { dir(context, lang).deleteRecursively() }

    /** Downloads and unpacks a model; [progress] gets 0..1. */
    suspend fun download(context: Context, http: OkHttpClient, lang: VoiceLang, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val info = models.getValue(lang)
        val target = dir(context, lang)
        val tmp = File(context.filesDir, "vosk/${lang.name.lowercase()}.tmp")
        tmp.deleteRecursively(); tmp.mkdirs()
        http.newCall(Request.Builder().url(info.url).build()).execute().use { r ->
            if (!r.isSuccessful) error("Download failed (${r.code})")
            val body = r.body ?: error("Empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: (info.sizeMb * 1_000_000L)
            var read = 0L
            val counting = object : java.io.FilterInputStream(body.byteStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) { read += n; progress((read.toFloat() / total).coerceAtMost(1f)) }
                    return n
                }
            }
            ZipInputStream(counting).use { zip ->
                val root = tmp.canonicalFile
                while (true) {
                    val entry = zip.nextEntry ?: break
                    // Strip the top folder ("vosk-model-small-en-us-0.15/...").
                    val rel = entry.name.substringAfter('/', "")
                    if (rel.isEmpty()) continue
                    val out = File(tmp, rel).canonicalFile
                    if (!out.path.startsWith(root.path)) continue // zip-slip guard
                    if (entry.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
        }
        target.deleteRecursively()
        if (!tmp.renameTo(target)) error("Could not install model")
        File(target, ".ready").writeText(info.name)
    }
}
