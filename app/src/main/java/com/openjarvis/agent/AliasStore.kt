package com.openjarvis.agent

import android.content.Context
import org.json.JSONObject
import java.text.Normalizer

/** Apodos y atajos: «el vengador más fuerte» → «mamá». */
object AliasStore {

    data class Processed(val text: String, val reply: String?)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("aliases", Context.MODE_PRIVATE)

    fun strip(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

    private fun clean(s: String): String = s.trim().trim('«', '»', '"', '\'', '“', '”', '.', ',', '!', '¡', '?', '¿', ' ')

    fun all(ctx: Context): List<Pair<String, String>> {
        val raw = prefs(ctx).getString("map", "{}") ?: "{}"
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().map { it to o.getString(it) }.sortedBy { it.first }.toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(ctx: Context, phrase: String, meaning: String) {
        val k = strip(clean(phrase))
        val v = clean(meaning)
        if (k.isEmpty() || v.isEmpty()) return
        val o = try { JSONObject(prefs(ctx).getString("map", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        o.put(k, v)
        prefs(ctx).edit().putString("map", o.toString()).apply()
    }

    fun remove(ctx: Context, phrase: String) {
        val k = strip(clean(phrase))
        val o = try { JSONObject(prefs(ctx).getString("map", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        o.remove(k)
        prefs(ctx).edit().putString("map", o.toString()).apply()
    }

    fun apply(ctx: Context, text: String): String {
        var out = text
        for ((k, v) in all(ctx).sortedByDescending { it.first.length }) {
            val s = strip(out)
            val re = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(k) + "(?![\\p{L}\\p{N}])")
            val m = re.find(s) ?: continue
            out = if (s.length == out.length) {
                out.substring(0, m.range.first) + v + out.substring(m.range.last + 1)
            } else {
                s.substring(0, m.range.first) + v + s.substring(m.range.last + 1)
            }
        }
        return out
    }

    private val learnA = Regex("^(?:aprende|recuerda|memoriza|anota|ten en cuenta)\\s+que\\s+(.+?)\\s+(?:significa|quiere decir|se refiere a|equivale a)\\s+(.+)$")
    private val learnB = Regex("^cuando\\s+(?:te\\s+)?(?:diga|digo)\\s+(.+?)\\s+(?:me refiero a|quiero decir|significa|es|haz|hace|ejecuta)\\s+(.+)$")
    private val learnC = Regex("^para mi\\s+(.+?)\\s+(?:es|son|significa)\\s+(.+)$")
    private val forget = Regex("^(?:olvida|borra|elimina|quita)\\s+(?:el\\s+)?(?:apodo|atajo|alias)\\s+(.+)$")

    fun process(ctx: Context, raw: String): Processed {
        val original = raw.trim().trim('.', '!', '¡', '?', '¿', ',', ' ')
        val t = strip(original)
        forget.find(t)?.let { m ->
            remove(ctx, m.groupValues[1])
            return Processed(raw, "Listo, olvidé el apodo «${clean(m.groupValues[1])}».")
        }
        for (re in listOf(learnA, learnB, learnC)) {
            val m = re.find(t) ?: continue
            val phrase = clean(m.groupValues[1])
            val g2 = m.groupValues[2]
            val value = clean(original.substring(maxOf(0, original.length - g2.length)))
            if (phrase.isNotEmpty() && value.isNotEmpty()) {
                add(ctx, phrase, value)
                return Processed(raw, "Anotado: cuando digas «$phrase», entenderé «$value».")
            }
        }
        return Processed(apply(ctx, raw), null)
    }
}
