package com.openjarvis.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.openjarvis.settings.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Entrada de voz. Si hay clave de Groq u OpenAI usa Whisper (mucho más preciso);
 * si no, usa el reconocimiento de Google con mensajes de error detallados.
 */
class VoiceInput(private val ctx: Context) {

    interface Callback {
        fun onListening()
        fun onTranscribing()
        fun onResult(text: String)
        fun onError(message: String)
    }

    private data class Creds(val url: String, val key: String, val models: List<String>, val label: String)

    private val main = Handler(Looper.getMainLooper())
    private var cb: Callback? = null
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var recording = false
    private var startMs = 0L
    private var lastVoiceMs = 0L
    private var heard = false
    private var recognizer: SpeechRecognizer? = null

    @Volatile
    var active = false
        private set

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun creds(): Creds? {
        val s = try { AppSettings(ctx) } catch (e: Exception) { return null }
        val groq = s.apiKeyFor("Groq")
        if (groq.isNotBlank()) {
            return Creds(
                "https://api.groq.com/openai/v1/audio/transcriptions", groq,
                listOf("whisper-large-v3-turbo", "whisper-large-v3"), "Whisper (Groq)"
            )
        }
        val oa = s.apiKeyFor("OpenAI")
        if (oa.isNotBlank()) {
            return Creds(
                "https://api.openai.com/v1/audio/transcriptions", oa,
                listOf("gpt-4o-mini-transcribe", "whisper-1"), "Whisper (OpenAI)"
            )
        }
        return null
    }

    fun engineLabel(): String = creds()?.label ?: "Google (menos preciso; guarda una clave de Groq para mejorar)"

    private fun hasMic() =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(callback: Callback) {
        if (active) cancel()
        cb = callback
        if (!hasMic()) {
            callback.onError("Falta el permiso del micrófono (Ajustes → Permisos).")
            return
        }
        active = true
        if (creds() != null) startCloud() else startLocal()
    }

    fun stop() {
        if (recording) finishCloud()
        else recognizer?.let { try { it.stopListening() } catch (e: Exception) {} }
    }

    fun cancel() {
        main.removeCallbacksAndMessages(null)
        if (recording) {
            try { recorder?.stop() } catch (e: Exception) {}
            recorder?.release()
            recorder = null
            recording = false
        }
        try { recognizer?.cancel() } catch (e: Exception) {}
        try { recognizer?.destroy() } catch (e: Exception) {}
        recognizer = null
        file?.delete()
        file = null
        active = false
    }

    private fun fail(msg: String) {
        active = false
        val c = cb
        main.post { c?.onError(msg) }
    }

    // ---------------------------------------------------------------- Whisper

    private val vad = object : Runnable {
        override fun run() {
            if (!recording) return
            val now = SystemClock.elapsedRealtime()
            val amp = try { recorder?.maxAmplitude ?: 0 } catch (e: Exception) { 0 }
            if (amp > 1500) {
                heard = true
                lastVoiceMs = now
            }
            val total = now - startMs
            when {
                heard && now - lastVoiceMs > 1400 && total > 900 -> { finishCloud(); return }
                !heard && total > 7000 -> {
                    cancel()
                    fail("No te escuché. Habla más cerca del micrófono e inténtalo de nuevo.")
                    return
                }
                total > 25000 -> { finishCloud(); return }
            }
            main.postDelayed(this, 150)
        }
    }

    private fun startCloud() {
        try {
            val f = File(ctx.cacheDir, "stt_${System.nanoTime()}.m4a")
            file = f
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16000)
            mr.setAudioChannels(1)
            mr.setAudioEncodingBitRate(48000)
            mr.setOutputFile(f.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            recording = true
            startMs = SystemClock.elapsedRealtime()
            lastVoiceMs = startMs
            heard = false
            cb?.onListening()
            main.postDelayed(vad, 200)
        } catch (e: Exception) {
            cancel()
            fail("No pude usar el micrófono: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun finishCloud() {
        main.removeCallbacks(vad)
        val f = file
        val c = creds()
        try { recorder?.stop() } catch (e: Exception) {}
        recorder?.release()
        recorder = null
        recording = false
        if (f == null || c == null || !f.exists() || f.length() < 800) {
            fail("El audio quedó vacío. Inténtalo de nuevo.")
            return
        }
        cb?.onTranscribing()
        val callback = cb
        Thread {
            try {
                val text = transcribe(f, c)
                f.delete()
                main.post {
                    active = false
                    callback?.onResult(text)
                }
            } catch (e: Exception) {
                f.delete()
                fail("Transcripción falló: ${e.message ?: e.javaClass.simpleName}")
            }
        }.start()
    }

    private fun transcribe(f: File, c: Creds): String {
        var firstErr: String? = null
        for (model in c.models) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "audio.m4a", f.asRequestBody("audio/mp4".toMediaType()))
                .addFormDataPart("model", model)
                .addFormDataPart("language", "es")
                .addFormDataPart("temperature", "0")
                .addFormDataPart(
                    "prompt",
                    "Asistente Jarvis. Comandos: abre WhatsApp, pon una alarma a las siete y media, enciende la linterna, respóndele a Juan que ya voy."
                )
                .build()
            val req = Request.Builder().url(c.url)
                .header("Authorization", "Bearer ${c.key}")
                .post(body).build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val t = JSONObject(raw).optString("text").trim()
                    val phantom = listOf("gracias por ver", "subtitulos", "subtítulos", "suscríbete", "amara.org")
                    if (t.length < 2 || phantom.any { t.contains(it, ignoreCase = true) }) {
                        throw Exception("No se entendió el audio. Habla más claro e inténtalo de nuevo.")
                    }
                    return t
                }
                val m = try { JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw } catch (e: Exception) { raw }
                if (firstErr == null) firstErr = "${c.label} HTTP ${resp.code}: ${m.take(200)}"
                if (resp.code == 401 || resp.code == 403 || resp.code == 429) throw Exception(firstErr!!)
            }
        }
        throw Exception(firstErr ?: "Error desconocido")
    }

    // ---------------------------------------------------------------- Google (respaldo)

    private fun errorText(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO: falló la grabación de audio."
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT: error interno del reconocimiento. Vuelve a intentarlo."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Falta el permiso del micrófono."
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK: sin conexión para reconocer la voz."
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT: la red tardó demasiado."
        SpeechRecognizer.ERROR_NO_MATCH -> "No entendí lo que dijiste (NO_MATCH). Habla más claro, o guarda una clave de Groq para usar Whisper."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY: el reconocimiento está ocupado. Espera un momento e inténtalo otra vez."
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER: el servicio de voz de Google falló."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No escuché nada (SPEECH_TIMEOUT)."
        11 -> "ERROR_SERVER_DISCONNECTED: el servicio de voz se desconectó."
        12 -> "ERROR_LANGUAGE_NOT_SUPPORTED: tu teléfono no soporta reconocimiento en español."
        13 -> "ERROR_LANGUAGE_UNAVAILABLE: falta el paquete de voz en español."
        else -> "Error de reconocimiento de voz (código $code)."
    }

    private fun startLocal() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            active = false
            cb?.onError("Este teléfono no tiene reconocimiento de voz disponible (instala/activa «Servicios de voz de Google»).")
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) { cb?.onListening() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { cb?.onTranscribing() }
            override fun onPartialResults(partialResults: android.os.Bundle?) {}
            override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            override fun onError(error: Int) { fail(errorText(error)) }
            override fun onResults(results: android.os.Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                active = false
                if (t.isEmpty()) cb?.onError("No entendí lo que dijiste.") else cb?.onResult(t)
            }
        })
        val lang = if (Locale.getDefault().language == "es") Locale.getDefault().toLanguageTag() else "es-ES"
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        }
        try {
            r.startListening(i)
        } catch (e: Exception) {
            fail("No pude iniciar el reconocimiento: ${e.message}")
        }
    }
}
