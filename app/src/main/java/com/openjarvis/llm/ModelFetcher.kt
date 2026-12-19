package com.openjarvis.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object ModelFetcher {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val excluded = listOf(
        "whisper", "tts", "embed", "dall-e", "moderation", "guard", "transcribe",
        "speech", "image", "audio", "realtime", "davinci", "babbage", "imagen", "veo", "aqa"
    )

    private fun bearer(url: String, key: String): Request {
        val b = Request.Builder().url(url)
        if (key.isNotBlank()) b.header("Authorization", "Bearer $key")
        return b.build()
    }

    suspend fun fetch(provider: String, baseUrl: String, apiKey: String): Result<List<String>> =
        withContext(Dispatchers.IO) {
            try {
                val base = baseUrl.trim().trimEnd('/')
                val req = when (provider) {
                    "Groq" -> bearer("https://api.groq.com/openai/v1/models", apiKey)
                    "OpenAI" -> bearer("https://api.openai.com/v1/models", apiKey)
                    "OpenRouter" -> Request.Builder().url("https://openrouter.ai/api/v1/models").build()
                    "Google Gemini" -> Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200&key=$apiKey")
                        .build()
                    "Anthropic Claude" -> Request.Builder()
                        .url("https://api.anthropic.com/v1/models?limit=100")
                        .header("x-api-key", apiKey)
                        .header("anthropic-version", "2023-06-01")
                        .build()
                    "Ollama (Local)" -> Request.Builder().url("$base/api/tags").build()
                    else -> bearer("$base/models", apiKey)
                }
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = try {
                            val j = JSONObject(body)
                            j.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                                ?: j.optString("message")
                        } catch (e: Exception) {
                            ""
                        }
                        return@withContext Result.failure(
                            Exception("HTTP ${resp.code}" + if (msg.isNotBlank()) ": $msg" else "")
                        )
                    }
                    val json = JSONObject(body)
                    val ids = ArrayList<String>()
                    when (provider) {
                        "Google Gemini" -> {
                            val arr = json.optJSONArray("models")
                            if (arr != null) for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val methods = o.optJSONArray("supportedGenerationMethods")
                                var ok = false
                                if (methods != null) for (k in 0 until methods.length()) {
                                    if (methods.getString(k) == "generateContent") ok = true
                                }
                                if (ok) ids.add(o.getString("name").removePrefix("models/"))
                            }
                        }
                        "Ollama (Local)" -> {
                            val arr = json.optJSONArray("models")
                            if (arr != null) for (i in 0 until arr.length()) {
                                ids.add(arr.getJSONObject(i).getString("name"))
                            }
                        }
                        else -> {
                            val arr = json.optJSONArray("data")
                            if (arr != null) for (i in 0 until arr.length()) {
                                ids.add(arr.getJSONObject(i).getString("id"))
                            }
                        }
                    }
                    val clean = ids.filter { id -> excluded.none { id.contains(it, ignoreCase = true) } }
                        .distinct().sortedDescending()
                    Result.success(clean)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun detectProvider(key: String): String? = when {
        key.startsWith("gsk_") -> "Groq"
        key.startsWith("AIza") -> "Google Gemini"
        key.startsWith("sk-ant-") -> "Anthropic Claude"
        key.startsWith("sk-or-") -> "OpenRouter"
        key.startsWith("sk-") -> "OpenAI"
        else -> null
    }

    fun pickDefault(provider: String, list: List<String>): String {
        if (provider == "OpenAI") {
            val skip = listOf("pro", "mini", "nano", "codex", "search", "deep", "audio", "transcribe", "tts", "image", "realtime", "preview")
            list.filter { it.startsWith("gpt-6") && skip.none { k -> it.contains(k, true) } }.maxOrNull()?.let { return it }
        }
        val prefs = when (provider) {
            "Groq" -> listOf("llama-3.3-70b", "llama-3.1-8b-instant", "llama")
            "Google Gemini" -> listOf("flash")
            "OpenAI" -> listOf("gpt-4o-mini", "mini")
            "Anthropic Claude" -> listOf("haiku", "sonnet")
            "OpenRouter" -> listOf("llama-3.3-70b-instruct:free", ":free")
            else -> emptyList()
        }
        val bad = listOf("preview", "exp", "thinking", "live", "latest-image")
        for (k in prefs) {
            val c = list.filter { it.contains(k, true) && bad.none { b -> it.contains(b, true) } }.maxOrNull()
            if (c != null) return c
        }
        return list.first()
    }
}
