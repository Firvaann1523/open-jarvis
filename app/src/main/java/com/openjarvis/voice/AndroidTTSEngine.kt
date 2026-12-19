package com.openjarvis.voice

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.openjarvis.settings.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class AndroidTTSEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var speechRate = 0.98f
    private var pitch = 0.82f
    private var pending: String? = null
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var premium = false
    private var premiumKey = ""

    var onDone: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    init {
        val settings = try { AppSettings(context) } catch (e: Exception) { null }
        pitch = settings?.voicePitch ?: pitch
        reloadSettings()
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val loc = Locale.getDefault()
                val target = if (loc.language == "es") loc else Locale("es", "ES")
                tts?.setLanguage(target)
                val wanted = settings?.voiceName.orEmpty()
                if (wanted.isNotBlank()) {
                    tts?.voices?.firstOrNull { it.name == wanted }?.let { tts?.voice = it }
                }
                tts?.setSpeechRate(speechRate)
                tts?.setPitch(pitch)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { main.post { this@AndroidTTSEngine.onDone?.invoke() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { main.post { this@AndroidTTSEngine.onDone?.invoke() } }
                })
                isReady = true
                pending?.let { p ->
                    pending = null
                    speakNow(p, TextToSpeech.QUEUE_FLUSH)
                }
            } else {
                main.post { onError?.invoke("No se pudo iniciar la voz del sistema") }
                if (pending != null) {
                    pending = null
                    main.post { onDone?.invoke() }
                }
            }
        }
    }

    fun reloadSettings() {
        try {
            val s = AppSettings(context)
            premiumKey = s.apiKeyFor("OpenAI")
            premium = s.premiumVoice && premiumKey.isNotBlank()
        } catch (e: Exception) {
            premium = false
        }
    }

    private fun clean(text: String): String = text
        .replace(Regex("\\[\\{.*?\\}\\]"), "")
        .replace(Regex("[\\[\\]{}\":*_#`]"), " ")
        .trim()

    private fun speakNow(text: String, mode: Int) {
        val c = clean(text)
        if (c.isBlank()) {
            main.post { onDone?.invoke() }
            return
        }
        tts?.speak(c, mode, null, "jarvis_${UUID.randomUUID()}")
    }

    private fun fallback(c: String) {
        if (!isReady) {
            pending = c
            return
        }
        speakNow(c, TextToSpeech.QUEUE_FLUSH)
    }

    private fun speakPremium(text: String) {
        val c = clean(text)
        if (c.isBlank()) {
            onDone?.invoke()
            return
        }
        val key = premiumKey
        Thread {
            try {
                val file = fetchOpenAi(c, key)
                main.post { play(file, c) }
            } catch (e: Exception) {
                main.post {
                    onError?.invoke(e.message ?: e.javaClass.simpleName)
                    fallback(c)
                }
            }
        }.start()
    }

    private fun fetchOpenAi(text: String, key: String): File {
        var firstError: String? = null
        for (model in listOf("gpt-4o-mini-tts", "tts-1")) {
            val body = JSONObject()
                .put("model", model)
                .put("voice", "onyx")
                .put("input", text)
                .put("response_format", "mp3")
            if (model == "gpt-4o-mini-tts") {
                body.put(
                    "instructions",
                    "Habla en español con voz grave, serena y elegante, como Jarvis, un mayordomo digital británico: educado, tranquilo y preciso."
                )
            }
            val req = Request.Builder()
                .url("https://api.openai.com/v1/audio/speech")
                .header("Authorization", "Bearer $key")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val f = File(context.cacheDir, "jarvis_tts_${System.nanoTime()}.mp3")
                    f.writeBytes(resp.body!!.bytes())
                    return f
                }
                val raw = resp.body?.string().orEmpty()
                val msg = try { JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw } catch (e: Exception) { raw }
                if (firstError == null) firstError = "OpenAI voz HTTP ${resp.code}: ${msg.take(160)}"
            }
        }
        throw Exception(firstError ?: "OpenAI voz: error desconocido")
    }

    private fun play(file: File, text: String) {
        try {
            player?.release()
            val mp = MediaPlayer()
            player = mp
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                it.release()
                if (player === it) player = null
                file.delete()
                onDone?.invoke()
            }
            mp.setOnErrorListener { m, what, extra ->
                m.release()
                if (player === m) player = null
                file.delete()
                onError?.invoke("Reproducción de voz falló ($what/$extra)")
                fallback(text)
                true
            }
            mp.prepare()
            mp.start()
        } catch (e: Exception) {
            onError?.invoke("Reproducción de voz falló: ${e.message}")
            fallback(text)
        }
    }

    fun speak(text: String) {
        if (premium) {
            speakPremium(text)
            return
        }
        if (!isReady) {
            pending = text
            return
        }
        speakNow(text, TextToSpeech.QUEUE_FLUSH)
    }

    fun speakQueued(text: String) {
        if (premium) {
            speakPremium(text)
            return
        }
        if (!isReady) {
            pending = text
            return
        }
        speakNow(text, TextToSpeech.QUEUE_ADD)
    }

    fun stop() {
        tts?.stop()
        try { player?.stop() } catch (e: Exception) {}
        player?.release()
        player = null
    }

    fun spanishVoiceNames(): List<String> =
        tts?.voices?.filter { it.locale.language == "es" }?.map { it.name }?.sorted() ?: emptyList()

    fun setVoiceByName(name: String) {
        tts?.voices?.firstOrNull { it.name == name }?.let { tts?.voice = it }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(speechRate)
    }

    fun setPitch(pitchValue: Float) {
        pitch = pitchValue.coerceIn(0.5f, 2.0f)
        tts?.setPitch(pitch)
    }

    fun getSpeechRate(): Float = speechRate
    fun getPitch(): Float = pitch

    fun isSpeaking(): Boolean = (tts?.isSpeaking ?: false) || (player?.isPlaying ?: false)

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
    }
}
