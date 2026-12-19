package com.openjarvis.agent

import android.content.Context
import android.content.Intent
import java.text.Normalizer

object AppFinder {

    data class Found(val label: String, val pkg: String)

    fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return n.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "").replace(Regex("[^a-z0-9]"), "")
    }

    private val aliases = mapOf(
        "reloj" to listOf("clock", "reloj"),
        "camara" to listOf("camera", "camara"),
        "galeria" to listOf("gallery", "galeria", "photos", "fotos"),
        "fotos" to listOf("photos", "fotos", "gallery"),
        "calculadora" to listOf("calculator", "calculadora"),
        "mensajes" to listOf("messages", "mensajes", "sms", "mms"),
        "telefono" to listOf("dialer", "phone", "telefono"),
        "contactos" to listOf("contacts", "contactos"),
        "calendario" to listOf("calendar", "calendario"),
        "mapas" to listOf("maps", "mapas"),
        "navegador" to listOf("chrome", "browser", "navegador", "firefox"),
        "internet" to listOf("chrome", "browser", "internet"),
        "correo" to listOf("gmail", "mail", "correo"),
        "tienda" to listOf("vending", "playstore"),
        "playstore" to listOf("vending", "playstore"),
        "ajustes" to listOf("settings", "ajustes"),
        "configuracion" to listOf("settings", "ajustes", "configuracion"),
        "notas" to listOf("notes", "keep", "notas"),
        "musica" to listOf("music", "spotify", "musica"),
        "archivos" to listOf("files", "filemanager", "archivos", "documents"),
        "linterna" to listOf("flashlight", "torch", "linterna")
    )

    private fun lev(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    fun find(ctx: Context, query: String): Found? {
        val q = norm(query)
        if (q.isEmpty()) return null
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val tokens = aliases[q] ?: emptyList()
        var best: Found? = null
        var bestScore = 0
        for (ri in pm.queryIntentActivities(intent, 0)) {
            val label = ri.loadLabel(pm).toString()
            val pkg = ri.activityInfo.packageName
            val nl = norm(label)
            val np = pkg.lowercase()
            val score = when {
                nl == q -> 100
                nl.startsWith(q) -> 80
                nl.contains(q) -> 70
                nl.length >= 4 && q.contains(nl) -> 60
                tokens.any { nl.contains(it) || np.contains(it) } -> 50
                q.length >= 4 && np.contains(q) -> 45
                else -> {
                    val d = lev(nl, q)
                    if (d <= maxOf(1, q.length / 4)) 40 - d else 0
                }
            }
            if (score > bestScore) {
                bestScore = score
                best = Found(label, pkg)
            }
        }
        return best
    }
}
