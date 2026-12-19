package com.openjarvis.agent

import java.util.Calendar

object TimeParser {

    private val units = mapOf(
        "cero" to 0, "un" to 1, "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4,
        "cinco" to 5, "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9, "diez" to 10,
        "once" to 11, "doce" to 12, "trece" to 13, "catorce" to 14, "quince" to 15,
        "dieciseis" to 16, "diecisiete" to 17, "dieciocho" to 18, "diecinueve" to 19,
        "veinte" to 20, "veintiuno" to 21, "veintiun" to 21, "veintidos" to 22, "veintitres" to 23,
        "veinticuatro" to 24, "veinticinco" to 25, "veintiseis" to 26, "veintisiete" to 27,
        "veintiocho" to 28, "veintinueve" to 29, "treinta" to 30, "cuarenta" to 40, "cincuenta" to 50
    )

    /** Convierte números escritos con letras («siete y media», «cuarenta y cinco») a dígitos. */
    fun numberize(s: String): String {
        var r = Regex("\\b(treinta|cuarenta|cincuenta)\\s+y\\s+(uno|un|dos|tres|cuatro|cinco|seis|siete|ocho|nueve)\\b")
            .replace(s) { m -> (units[m.groupValues[1]]!! + units[m.groupValues[2]]!!).toString() }
        r = Regex("\\b[a-z]+\\b").replace(r) { m -> units[m.value]?.toString() ?: m.value }
        return r
    }

    data class Clock(val hour: Int, val minute: Int)

    /** Recibe texto ya sin acentos y con números en dígitos. */
    fun parseClock(s: String): Clock? {
        Regex("(?:en|dentro de)\\s+(\\d+)\\s*(minutos?|min|horas?|h)\\b").find(s)?.let { m ->
            val n = m.groupValues[1].toInt()
            val cal = Calendar.getInstance()
            if (m.groupValues[2].startsWith("h")) cal.add(Calendar.HOUR_OF_DAY, n) else cal.add(Calendar.MINUTE, n)
            return Clock(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        }
        val m = Regex(
            "\\b(?:a\\s+las?|para\\s+las?|las?)\\s+(\\d{1,2})(?:\\s*[:.h]\\s*(\\d{2})|\\s+(\\d{2})\\b)?" +
                "(?:\\s+y\\s+(media|cuarto|\\d{1,2}))?(?:\\s+menos\\s+(cuarto|\\d{1,2}))?" +
                "\\s*(am|pm|a\\.m\\.|p\\.m\\.|de la manana|de la tarde|de la noche|de la madrugada|del mediodia)?"
        ).find(s) ?: return null

        var h = m.groupValues[1].toInt()
        var min = (m.groupValues[2].ifBlank { m.groupValues[3] }).ifBlank { "0" }.toInt()
        when (val y = m.groupValues[4]) {
            "" -> {}
            "media" -> min = 30
            "cuarto" -> min = 15
            else -> min = y.toInt()
        }
        when (val menos = m.groupValues[5]) {
            "" -> {}
            "cuarto" -> { h -= 1; min = 45 }
            else -> { h -= 1; min = 60 - menos.toInt() }
        }
        if (h < 0) h = 23
        val period = m.groupValues[6]
        val pm = period == "pm" || period == "p.m." || period == "de la tarde" || period == "de la noche"
        val am = period == "am" || period == "a.m." || period == "de la manana" || period == "de la madrugada"
        when {
            pm && h < 12 -> h += 12
            am && h == 12 -> h = 0
            period == "del mediodia" -> h = 12
            period.isEmpty() && h in 1..11 -> {
                // sin AM/PM: elegir la próxima ocurrencia entre h y h+12
                val now = Calendar.getInstance()
                val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                val c1 = h * 60 + min
                val c2 = (h + 12) * 60 + min
                h = if (c1 > nowMin) h else if (c2 > nowMin) h + 12 else h
            }
        }
        if (h > 23 || min > 59) return null
        return Clock(h, min)
    }
}
