package com.openjarvis.llm

import com.openjarvis.llm.providers.AnthropicProvider
import com.openjarvis.llm.providers.CustomProvider
import com.openjarvis.llm.providers.GeminiProvider
import com.openjarvis.llm.providers.GroqProvider
import com.openjarvis.llm.providers.OllamaProvider
import com.openjarvis.llm.providers.OpenAIProvider
import com.openjarvis.llm.providers.OpenRouterProvider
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

    sealed class AutoResult {
        data class Working(val model: String, val tried: Int) : AutoResult()
        data class Failed(val message: String) : AutoResult()
    }

    private fun makeProvider(provider: String, baseUrl: String, key: String, model: String): LLMProvider = when (provider) {
        "Groq" -> GroqProvider(key, model)
        "Google Gemini" -> GeminiProvider(key, model)
        "OpenRouter" -> OpenRouterProvider(key, model)
        "Anthropic Claude" -> AnthropicProvider(key, model)
        "OpenAI" -> OpenAIProvider(key, model)
        "Ollama (Local)" -> OllamaProvider(baseUrl, model)
        else -> CustomProvider(baseUrl, key, model)
    }

    private fun fallbackCandidates(provider: String): List<String> = when (provider) {
        "OpenAI" -> listOf("gpt-6-astra", "gpt-6.2-astra", "gpt-6", "gpt-5.5", "gpt-5", "gpt-5-mini", "gpt-4.1", "gpt-4o", "gpt-4o-mini")
        "Groq" -> listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "openai/gpt-oss-20b")
        "Google Gemini" -> listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")
        "Anthropic Claude" -> listOf("claude-sonnet-4-5", "claude-3-5-haiku-latest", "claude-3-haiku-20240307")
        "OpenRouter" -> listOf("meta-llama/llama-3.3-70b-instruct:free", "google/gemini-2.0-flash-exp:free")
        else -> emptyList()
    }

    private fun rank(provider: String, list: List<String>): List<String> {
        val penalties = listOf("pro", "preview", "search", "codex", "deep", "audio", "transcribe", "tts", "image", "realtime", "instruct", "exp", "thinking", "live")
        fun score(m: String): Int {
            val l = m.lowercase()
            var s = when (provider) {
                "OpenAI" -> when {
                    l.startsWith("gpt-6") -> 600
                    l.startsWith("gpt-5") -> 500
                    l.startsWith("gpt-4.1") -> 400
                    l.startsWith("gpt-4o") -> 300
                    l.startsWith("o4") || l.startsWith("o3") -> 250
                    l.startsWith("gpt-4") -> 200
                    l.startsWith("gpt-3.5") -> 100
                    else -> 0
                }
                "Google Gemini" -> if (l.contains("flash")) 300 else 0
                "Groq" -> when {
                    l.contains("llama-3.3") -> 300
                    l.contains("llama") -> 200
                    l.contains("gpt-oss") -> 150
                    else -> 0
                }
                "Anthropic Claude" -> when {
                    l.contains("sonnet") -> 300
                    l.contains("haiku") -> 250
                    else -> 0
                }
                "OpenRouter" -> if (l.endsWith(":free")) 300 else 0
                else -> 0
            }
            penalties.forEach { if (provider != "Google Gemini" || it != "pro") { if (l.contains(it)) s -= 150 } }
            return s
        }
        return list.sortedWith(compareByDescending<String> { score(it) }.thenByDescending { it })
    }

    private fun explain(err: String): String {
        val low = err.lowercase()
        return when {
            Regex("\\b401\\b").containsMatchIn(err) || low.contains("incorrect api key") || low.contains("invalid api key") || low.contains("api key not valid") ->
                "La clave no es válida o está mal copiada. Debe ser una clave de API (OpenAI: platform.openai.com/api-keys, Groq: console.groq.com/keys, Gemini: aistudio.google.com/apikey). La suscripción ChatGPT Plus no incluye API. Detalle: $err"
            low.contains("quota") || low.contains("billing") || low.contains("insufficient") ->
                "Tu cuenta no tiene saldo o cuota para usar la API. Agrega crédito en tu proveedor (OpenAI: platform.openai.com/settings/billing). Detalle: $err"
            low.contains("unable to resolve") || low.contains("timeout") || low.contains("timed out") || low.contains("failed to connect") ->
                "No hay conexión con el proveedor. Revisa tu internet. Detalle: $err"
            else -> err
        }
    }

    /** Prueba de verdad (con una llamada mínima) qué modelo acepta tu clave y elige el primero que funciona. */
    suspend fun autoSelect(provider: String, baseUrl: String, key: String, list: List<String>, current: String): AutoResult =
        withContext(Dispatchers.IO) {
            val ordered = LinkedHashSet<String>()
            if (current.isNotBlank()) ordered.add(current)
            rank(provider, list).take(8).forEach { ordered.add(it) }
            fallbackCandidates(provider).forEach { if (list.isEmpty() || it in list) ordered.add(it) }
            if (ordered.isEmpty()) return@withContext AutoResult.Failed("No hay modelos para probar. Escribe el nombre de un modelo manualmente.")
            var lastErr = ""
            var tried = 0
            for (m in ordered.take(12)) {
                tried++
                val r = try {
                    makeProvider(provider, baseUrl, key, m).complete("Responde solo con OK.", "ping")
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (r.isSuccess) return@withContext AutoResult.Working(m, tried)
                lastErr = r.exceptionOrNull()?.message ?: "error desconocido"
                val low = lastErr.lowercase()
                val keyProblem = Regex("\\b401\\b").containsMatchIn(lastErr) || low.contains("api key")
                val quota = low.contains("quota") || low.contains("billing") || low.contains("insufficient")
                val network = low.contains("unable to resolve") || low.contains("timeout") || low.contains("timed out") || low.contains("failed to connect")
                val forbidden = Regex("\\b403\\b").containsMatchIn(lastErr) && !low.contains("model")
                if (keyProblem || quota || network || forbidden) break
            }
            AutoResult.Failed(explain(lastErr))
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
