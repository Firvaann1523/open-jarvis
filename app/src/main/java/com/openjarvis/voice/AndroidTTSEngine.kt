package com.openjarvis.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.openjarvis.settings.AppSettings
import java.util.Locale
import java.util.UUID

class AndroidTTSEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var speechRate = 0.98f
    private var pitch = 0.82f
    private var pending: String? = null

    var onDone: (() -> Unit)? = null

    init {
        val settings = try { AppSettings(context) } catch (e: Exception) { null }
        pitch = settings?.voicePitch ?: pitch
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
                    override fun onDone(utteranceId: String?) { onDone?.invoke() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { onDone?.invoke() }
                })
                isReady = true
                pending?.let { p ->
                    pending = null
                    speakNow(p, TextToSpeech.QUEUE_FLUSH)
                }
            } else {
                if (pending != null) {
                    pending = null
                    onDone?.invoke()
                }
            }
        }
    }

    private fun clean(text: String): String = text
        .replace(Regex("\\[\\{.*?\\}\\]"), "")
        .replace(Regex("[\\[\\]{}\":*_#`]"), " ")
        .trim()

    private fun speakNow(text: String, mode: Int) {
        val c = clean(text)
        if (c.isBlank()) {
            onDone?.invoke()
            return
        }
        tts?.speak(c, mode, null, "jarvis_${UUID.randomUUID()}")
    }

    fun speak(text: String) {
        if (!isReady) {
            pending = text
            return
        }
        speakNow(text, TextToSpeech.QUEUE_FLUSH)
    }

    fun speakQueued(text: String) {
        if (!isReady) {
            pending = text
            return
        }
        speakNow(text, TextToSpeech.QUEUE_ADD)
    }

    fun stop() {
        tts?.stop()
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

    fun isSpeaking(): Boolean = tts?.isSpeaking ?: false

    fun release() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
