package com.openjarvis.ui.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class StoredConversation(
    val id: String,
    var title: String,
    var updatedAt: Long,
    val messages: MutableList<ChatMessage>
)

object ChatStore {

    const val DEFAULT_TITLE = "Nueva conversación"
    const val ISLAND_TITLE = "Isla y voz"

    private fun file(ctx: Context) = File(ctx.filesDir, "chats.json")

    @Synchronized
    fun load(ctx: Context): MutableList<StoredConversation> {
        val out = mutableListOf<StoredConversation>()
        try {
            val f = file(ctx)
            if (!f.exists()) return out
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ms = mutableListOf<ChatMessage>()
                val ma = o.getJSONArray("messages")
                for (k in 0 until ma.length()) {
                    val m = ma.getJSONObject(k)
                    ms.add(ChatMessage(m.getString("t"), m.getBoolean("u")))
                }
                out.add(StoredConversation(o.getString("id"), o.getString("title"), o.getLong("updatedAt"), ms))
            }
        } catch (e: Exception) {
            // archivo dañado: empezar de cero
        }
        return out
    }

    @Synchronized
    private fun save(ctx: Context, list: List<StoredConversation>) {
        try {
            val arr = JSONArray()
            list.forEach { c ->
                val ma = JSONArray()
                c.messages.forEach { m -> ma.put(JSONObject().put("t", m.text).put("u", m.fromUser)) }
                arr.put(
                    JSONObject().put("id", c.id).put("title", c.title)
                        .put("updatedAt", c.updatedAt).put("messages", ma)
                )
            }
            file(ctx).writeText(arr.toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun create(ctx: Context, title: String = DEFAULT_TITLE): String {
        val list = load(ctx)
        val c = StoredConversation(UUID.randomUUID().toString(), title, System.currentTimeMillis(), mutableListOf())
        list.add(c)
        save(ctx, list)
        return c.id
    }

    /** Última conversación normal (no la de la isla); si no hay, crea una. */
    @Synchronized
    fun openLatest(ctx: Context): String {
        val last = load(ctx).filter { it.title != ISLAND_TITLE }.maxByOrNull { it.updatedAt }
        return last?.id ?: create(ctx)
    }

    @Synchronized
    fun islandId(ctx: Context): String {
        val ex = load(ctx).firstOrNull { it.title == ISLAND_TITLE }
        return ex?.id ?: create(ctx, ISLAND_TITLE)
    }

    @Synchronized
    fun messages(ctx: Context, id: String): List<ChatMessage> =
        load(ctx).firstOrNull { it.id == id }?.messages ?: emptyList()

    @Synchronized
    fun append(ctx: Context, id: String, m: ChatMessage) {
        val list = load(ctx)
        val c = list.firstOrNull { it.id == id } ?: return
        c.messages.add(m)
        c.updatedAt = System.currentTimeMillis()
        if (c.title == DEFAULT_TITLE && m.fromUser) c.title = m.text.take(40)
        save(ctx, list)
    }

    @Synchronized
    fun delete(ctx: Context, id: String) {
        val list = load(ctx)
        list.removeAll { it.id == id }
        save(ctx, list)
    }
}
