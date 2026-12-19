package com.openjarvis.llm

interface LLMProvider {
    val name: String
    val baseUrl: String
    
    suspend fun complete(
        systemPrompt: String,
        userMessage: String
    ): Result<String>
    
    suspend fun testConnection(): Result<Long>

    /** Conversación completa. Por defecto se aplana en un solo mensaje. */
    suspend fun chat(systemPrompt: String, turns: List<Pair<String, String>>): Result<String> {
        val flat = turns.joinToString("\n") { (if (it.first == "user") "Usuario: " else "Jarvis: ") + it.second } + "\nJarvis:"
        return complete(systemPrompt, flat)
    }
}

sealed class ConnectionResult {
    data class Success(val latencyMs: Long) : ConnectionResult()
    data class Error(val message: String) : ConnectionResult()
}