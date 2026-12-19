package com.openjarvis.settings

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class AppSettings(private val context: Context) {

    private fun open(name: String): SharedPreferences {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            context, name, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val main = open("jarvis_encrypted_prefs")
    private val voice = open("voice_prefs")

    init {
        try {
            if (!main.getBoolean("mig_v3", false)) {
                val e = main.edit()
                e.remove("model_OpenAI")
                if (main.getString("provider_name", "") == "OpenAI") e.remove("provider_model")
                e.putBoolean("mig_v3", true)
                e.apply()
            }
        } catch (ex: Exception) {
        }
    }

    val provider: String get() = main.getString("provider_name", "Groq") ?: "Groq"

    fun apiKeyFor(p: String): String =
        main.getString("apikey_$p", null)
            ?: (if (p == provider) main.getString("provider_api_key", "") else "") ?: ""

    fun modelFor(p: String): String =
        main.getString("model_$p", null)
            ?: (if (p == provider) main.getString("provider_model", null) else null)
            ?: defaultModel(p)

    fun baseUrlFor(p: String): String =
        main.getString("baseurl_$p", null)
            ?: (if (p == provider) main.getString("provider_base_url", "") else "") ?: ""

    fun saveProvider(name: String, baseUrl: String, apiKey: String, model: String) {
        main.edit()
            .putString("provider_name", name)
            .putString("provider_base_url", baseUrl)
            .putString("provider_api_key", apiKey)
            .putString("provider_model", model)
            .putString("apikey_$name", apiKey)
            .putString("model_$name", model)
            .putString("baseurl_$name", baseUrl)
            .apply()
    }

    var voiceEnabled: Boolean
        get() = voice.getBoolean("voice_enabled", false)
        set(v) { voice.edit().putBoolean("voice_enabled", v).apply() }

    var speakResults: Boolean
        get() = voice.getBoolean("speak_results", true)
        set(v) { voice.edit().putBoolean("speak_results", v).apply() }

    var islandEnabled: Boolean
        get() = main.getBoolean("island_enabled", false)
        set(v) { main.edit().putBoolean("island_enabled", v).apply() }

    var wakeWordEnabled: Boolean
        get() = main.getBoolean("wake_word_enabled", false)
        set(v) { main.edit().putBoolean("wake_word_enabled", v).apply() }

    var voiceName: String
        get() = voice.getString("tts_voice_name", "") ?: ""
        set(v) { voice.edit().putString("tts_voice_name", v).apply() }

    var voicePitch: Float
        get() = voice.getFloat("tts_pitch", 0.82f)
        set(v) { voice.edit().putFloat("tts_pitch", v).apply() }

    var premiumVoice: Boolean
        get() = voice.getBoolean("premium_voice", false)
        set(v) { voice.edit().putBoolean("premium_voice", v).apply() }

    var musicApp: String
        get() = main.getString("music_app", "") ?: ""
        set(v) { main.edit().putString("music_app", v).apply() }

    var sttModeName: String
        get() = voice.getString("stt_mode", "PUSH_TO_TALK") ?: "PUSH_TO_TALK"
        set(v) { voice.edit().putString("stt_mode", v).apply() }

    companion object {
        fun defaultModel(p: String): String = when (p) {
            "Groq" -> "llama-3.3-70b-versatile"
            "Google Gemini" -> "gemini-2.0-flash"
            "OpenRouter" -> "meta-llama/llama-3.3-70b-instruct:free"
            "Anthropic Claude" -> "claude-3-5-haiku-latest"
            "OpenAI" -> "gpt-6-astra"
            "Ollama (Local)" -> "llama3.2"
            else -> ""
        }

        fun isAccessibilityOn(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.contains(context.packageName)
        }

        fun isOverlayOn(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
