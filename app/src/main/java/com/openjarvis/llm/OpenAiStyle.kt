package com.openjarvis.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Cliente de chat estilo OpenAI con conversación completa y compatibilidad con modelos nuevos. */
object OpenAiStyle {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun chat(
        url: String,
        key: String,
        model: String,
        system: String,
        turns: List<Pair<String, String>>,
        extraHeaders: Map<String, String> = emptyMap()
    ): Result<String> = withContext(Dispatchers.IO) {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        turns.forEach { (r, c) ->
            msgs.put(JSONObject().put("role", if (r == "user") "user" else "assistant").put("content", c))
        }
        // Los modelos nuevos exigen max_completion_tokens y rechazan temperature/max_tokens.
        val variants = listOf("max_completion_tokens" to 4096, "max_tokens" to 2048, "" to 0)
        var firstErr: String? = null
        for ((param, n) in variants) {
            try {
                val body = JSONObject().put("model", model).put("messages", msgs)
                if (param.isNotEmpty()) body.put(param, n)
                val rb = Request.Builder().url(url)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                if (key.isNotBlank()) rb.header("Authorization", "Bearer $key")
                extraHeaders.forEach { (k, v) -> rb.header(k, v) }
                client.newCall(rb.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val j = JSONObject(raw)
                        val msg = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                        val c = msg?.opt("content")
                        val text = if (c == null || c == JSONObject.NULL) "" else c.toString()
                        return@withContext if (text.isNotBlank()) Result.success(text)
                        else Result.failure(Exception("La IA respondió vacío (modelo «$model»). Prueba con otro modelo."))
                    }
                    val m = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw
                    } catch (e: Exception) {
                        raw
                    }
                    val err = "HTTP ${resp.code}: ${m.take(300)}"
                    if (firstErr == null) firstErr = err
                    if (resp.code != 400 && resp.code != 422) {
                        return@withContext Result.failure(Exception(err))
                    }
                }
            } catch (e: Exception) {
                return@withContext Result.failure(Exception(e.message ?: e.javaClass.simpleName))
            }
        }
        Result.failure(Exception(firstErr ?: "Error desconocido"))
    }
}
