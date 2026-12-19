package com.openjarvis.agent

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.openjarvis.accessibility.JarvisAccessibilityService
import com.openjarvis.messaging.MessageNotifListener
import com.openjarvis.settings.AppSettings
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Calendario y correo. */
object ProductivityAssistant {

    private fun strip(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private val dayNames = mapOf(
        "lunes" to Calendar.MONDAY, "martes" to Calendar.TUESDAY, "miercoles" to Calendar.WEDNESDAY,
        "jueves" to Calendar.THURSDAY, "viernes" to Calendar.FRIDAY, "sabado" to Calendar.SATURDAY,
        "domingo" to Calendar.SUNDAY
    )

    private fun midnight(c: Calendar): Calendar {
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c
    }

    /** Fecha explícita en el texto (sin hora), o null. */
    private fun resolveDate(t: String): Calendar? {
        val today = midnight(Calendar.getInstance())
        when {
            Regex("\\bpasado manana\\b").containsMatchIn(t) -> { today.add(Calendar.DAY_OF_YEAR, 2); return today }
            Regex("\\bmanana\\b").containsMatchIn(t) && !Regex("de la manana").containsMatchIn(t) -> { today.add(Calendar.DAY_OF_YEAR, 1); return today }
            Regex("\\bhoy\\b").containsMatchIn(t) -> return today
        }
        for ((name, dow) in dayNames) {
            if (Regex("\\b$name\\b").containsMatchIn(t)) {
                var add = (dow - today.get(Calendar.DAY_OF_WEEK) + 7) % 7
                if (add == 0) add = 7
                today.add(Calendar.DAY_OF_YEAR, add)
                return today
            }
        }
        Regex("\\bel\\s+(\\d{1,2})\\b(?!\\s*(?::|h|horas|de la))").find(t)?.let { m ->
            val d = m.groupValues[1].toInt()
            if (d in 1..31) {
                if (d < today.get(Calendar.DAY_OF_MONTH)) today.add(Calendar.MONTH, 1)
                today.set(Calendar.DAY_OF_MONTH, d.coerceAtMost(today.getActualMaximum(Calendar.DAY_OF_MONTH)))
                return today
            }
        }
        return null
    }

    suspend fun handle(ctx: Context, raw: String): CommandRouter.Outcome? {
        val original = raw.trim().trim('.', '!', '¡', '?', '¿', ',', ' ')
        val t = strip(original)
        if (t.isEmpty()) return null

        // ---- correo: leer
        if ((Regex("^(lee|leeme|revisa|muestrame|dime|cuentame)\\b").containsMatchIn(t) || Regex("\\b(tengo|hay)\\b").containsMatchIn(t) || t.startsWith("que correos")) &&
            Regex("\\b(correos?|emails?|e-mails?|mails?|gmail)\\b").containsMatchIn(t) &&
            !Regex("^(manda|envia|escribe|redacta|crea|prepara)").containsMatchIn(t)
        ) return readEmails(ctx)

        // ---- correo: redactar
        Regex("^(?:manda|envia|escribe|redacta|crea|prepara)(?:me)?\\s+(?:un\\s+)?(?:correo|email|e-mail|mail|gmail)\\s+(?:a\\s+|para\\s+)?(.+)$").find(t)?.let { m ->
            return composeEmail(ctx, original, m.groupValues[1])
        }

        // ---- calendario: consultar
        val calWord = Regex("\\b(agenda|calendario|eventos?|reuniones?|citas?|compromisos?)\\b").containsMatchIn(t)
        val askToday = Regex("\\bque (tengo|hay)\\b.*\\b(hoy|manana|esta semana|pasado manana|lunes|martes|miercoles|jueves|viernes|sabado|domingo)\\b").containsMatchIn(t)
        val isCreate = Regex("^(agenda|agendame|programa|crea|anade|agrega|apunta|pon|ponme|registra|recuerdame|avisame)\\b").containsMatchIn(t)
        if ((calWord || askToday) && !isCreate &&
            Regex("\\b(que|cuales|cuantos|tengo|hay|muestrame|dime|lee|leeme|proximos?|mi agenda|mis eventos|mi calendario)\\b").containsMatchIn(t)
        ) return readCalendar(ctx, t)

        // ---- calendario: crear
        Regex("^(?:agenda|agendame|programa|crea|anade|agrega|apunta|pon|ponme|registra)\\s+(?:en\\s+(?:mi\\s+)?calendario\\s+)?(?:un\\s+|una\\s+|el\\s+)?(evento|reunion|cita|recordatorio|compromiso)\\s*(.*)$").find(t)?.let { m ->
            return createEvent(ctx, original, t, m.groupValues[1], m.groupValues[2])
        }
        Regex("^(?:recuerdame|avisame)\\s+(.*)$").find(t)?.let { m ->
            val rest = m.groupValues[1]
            val hasWhen = Regex("\\b(manana|pasado manana|hoy|lunes|martes|miercoles|jueves|viernes|sabado|domingo|a las?)\\b").containsMatchIn(rest)
            val relative = Regex("\\b(en|dentro de)\\s+\\w+\\s*(minutos?|min|horas?|h)\\b").containsMatchIn(TimeParser.numberize(rest))
            if (hasWhen && !relative) return createEvent(ctx, original, t, "recordatorio", rest)
        }
        return null
    }

    // ------------------------------------------------------------------ calendario

    private fun readCalendar(ctx: Context, t: String): CommandRouter.Outcome {
        if (!granted(ctx, Manifest.permission.READ_CALENDAR)) {
            return CommandRouter.Outcome("⚠ Necesito el permiso de calendario (Ajustes → Permisos).", false)
        }
        val start = midnight(Calendar.getInstance())
        val end = midnight(Calendar.getInstance())
        val day = resolveDate(t)
        val label: String
        when {
            Regex("esta semana|semana").containsMatchIn(t) -> { end.add(Calendar.DAY_OF_YEAR, 7); label = "esta semana" }
            day != null -> {
                start.timeInMillis = day.timeInMillis
                end.timeInMillis = day.timeInMillis
                end.add(Calendar.DAY_OF_YEAR, 1)
                label = SimpleDateFormat("EEEE d", Locale("es")).format(day.time)
            }
            else -> { end.add(Calendar.DAY_OF_YEAR, 7); label = "en los próximos 7 días" }
        }
        val items = ArrayList<Triple<Long, String, Boolean>>()
        try {
            CalendarContract.Instances.query(
                ctx.contentResolver,
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
                start.timeInMillis, end.timeInMillis
            )?.use { c ->
                while (c.moveToNext()) items.add(Triple(c.getLong(1), c.getString(0) ?: "(sin título)", c.getInt(2) == 1))
            }
        } catch (e: Exception) {
            return CommandRouter.Outcome("⚠ No pude leer el calendario: ${e.message ?: e.javaClass.simpleName}", false)
        }
        if (items.isEmpty()) return CommandRouter.Outcome("No tienes eventos $label.", true)
        val dayFmt = SimpleDateFormat("EEEE d", Locale("es"))
        val timeFmt = SimpleDateFormat("HH:mm", Locale("es"))
        val body = items.sortedBy { it.first }.take(10).groupBy { dayFmt.format(it.first) }.entries.joinToString(" ") { (d, list) ->
            "$d: " + list.joinToString("; ") { (if (it.third) "todo el día" else timeFmt.format(it.first)) + " " + it.second } + "."
        }
        return CommandRouter.Outcome("Tienes ${items.size} evento(s) $label. $body", true)
    }

    private fun createEvent(ctx: Context, original: String, t: String, kind: String, rest: String): CommandRouter.Outcome {
        val restOrig = original.substring(maxOf(0, original.length - rest.length))
        val ns = TimeParser.numberize(rest)
        val clock = TimeParser.parseClock(ns)
        val dayExplicit = resolveDate(rest)
        val cal = (dayExplicit ?: midnight(Calendar.getInstance())).clone() as Calendar
        val h = clock?.hour ?: 9
        val mi = clock?.minute ?: 0
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, mi)
        if (dayExplicit == null && cal.timeInMillis < System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)

        // título: quitar fecha/hora del texto
        val removers = listOf(
            Regex("\\bpasado manana\\b"), Regex("\\bmanana\\b"), Regex("\\bhoy\\b"),
            Regex("\\b(el\\s+)?(lunes|martes|miercoles|jueves|viernes|sabado|domingo)\\b"),
            Regex("\\b(?:a\\s+las?|para\\s+las?)\\s+[0-9:. ]+(?:\\s*y\\s*(?:media|cuarto|\\w+))?(?:\\s*menos\\s*(?:cuarto|\\w+))?\\s*(?:am|pm|de la manana|de la tarde|de la noche)?"),
            Regex("^(?:de|para|llamado|llamada|que se llame|titulado|con titulo)\\s+")
        )
        val sr = strip(restOrig)
        val keep = BooleanArray(restOrig.length) { true }
        if (sr.length == restOrig.length) {
            for (re in removers) re.findAll(sr).forEach { r -> for (i in r.range) keep[i] = false }
        }
        var title = restOrig.filterIndexed { i, _ -> keep[i] }.replace(Regex("\\s+"), " ").trim().trim(',', '.', ' ')
        title = title.replace(Regex("^(de|para|llamado|llamada|titulado)\\s+", RegexOption.IGNORE_CASE), "")
        if (title.isBlank()) title = kind.replaceFirstChar { it.uppercase() }
        else title = title.replaceFirstChar { it.uppercase() }

        val begin = cal.timeInMillis
        val endMs = begin + 60 * 60 * 1000
        val whenText = SimpleDateFormat("EEEE d 'a las' HH:mm", Locale("es")).format(cal.time)

        if (granted(ctx, Manifest.permission.WRITE_CALENDAR) && granted(ctx, Manifest.permission.READ_CALENDAR)) {
            try {
                var calId: Long? = null
                ctx.contentResolver.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
                    "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= 500 AND ${CalendarContract.Calendars.VISIBLE} = 1",
                    null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        if (calId == null || c.getInt(1) == 1) calId = c.getLong(0)
                    }
                }
                if (calId != null) {
                    val v = ContentValues().apply {
                        put(CalendarContract.Events.CALENDAR_ID, calId)
                        put(CalendarContract.Events.TITLE, title)
                        put(CalendarContract.Events.DTSTART, begin)
                        put(CalendarContract.Events.DTEND, endMs)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    }
                    val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
                    if (uri != null) {
                        val note = if (clock == null) " (no dijiste hora, usé las 9:00)" else ""
                        return CommandRouter.Outcome("Agendé «$title» para el $whenText$note.", true)
                    }
                }
            } catch (e: Exception) {
                // se intenta con la pantalla de Calendario
            }
        }
        val i = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            ctx.startActivity(i)
            CommandRouter.Outcome("Abrí el calendario con «$title» para el $whenText. Toca guardar. (Activa el permiso de calendario para que lo guarde solo.)", true)
        } catch (e: Exception) {
            CommandRouter.Outcome("⚠ No pude crear el evento: ${e.message ?: e.javaClass.simpleName}", false)
        }
    }

    // ------------------------------------------------------------------ correo

    private fun readEmails(ctx: Context): CommandRouter.Outcome {
        if (!MessageNotifListener.isEnabled(ctx)) {
            return CommandRouter.Outcome("⚠ Activa el acceso a notificaciones en Ajustes → Permisos para que pueda leer tus correos.", false)
        }
        val list = MessageNotifListener.recent
            .filter { it.pkg in MessageNotifListener.EMAIL_PKGS }
            .sortedByDescending { it.time }.distinctBy { it.sender + it.text }.take(6)
        if (list.isEmpty()) return CommandRouter.Outcome("No tienes correos nuevos en las notificaciones.", true)
        val body = list.joinToString(" ") { "De ${it.sender}: «${it.text.take(100)}»." }
        return CommandRouter.Outcome("Tienes ${list.size} correo(s) nuevo(s). $body", true)
    }

    private suspend fun composeEmail(ctx: Context, original: String, rest: String): CommandRouter.Outcome {
        val restOrig = original.substring(maxOf(0, original.length - rest.length))
        val split = Regex("\\s+(?:diciendo|que diga|que|sobre|con el mensaje)\\s+").find(rest)
            ?: return CommandRouter.Outcome("¿Qué quieres decirle? Por ejemplo: «manda un correo a Juan diciendo que llego tarde».", false)
        val who = restOrig.substring(0, split.range.first).trim()
        val body = restOrig.substring(split.range.last + 1).trim()
        if (who.isEmpty() || body.isEmpty()) return CommandRouter.Outcome("Me faltó a quién o qué decir en el correo.", false)

        var address: String? = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+").find(restOrig)?.value
        var displayName = who
        if (address == null) {
            if (!ContactsHelper.hasPermission(ctx)) {
                return CommandRouter.Outcome("⚠ Necesito el permiso de contactos para buscar el correo de «$who» (Ajustes → Permisos).", false)
            }
            val c = ContactsHelper.findEmail(ctx, who)
                ?: return CommandRouter.Outcome("No encontré un correo de «$who» en tus contactos.", false)
            address = c.value
            displayName = c.name
        }
        val subject = body.split(" ").take(6).joinToString(" ").replaceFirstChar { it.uppercase() }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$address")).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.packageManager.getPackageInfo("com.google.android.gm", 0)
                setPackage("com.google.android.gm")
            } catch (e: Exception) {
            }
        }
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            return CommandRouter.Outcome("⚠ No pude abrir tu app de correo: ${e.message ?: e.javaClass.simpleName}", false)
        }
        if (AppSettings.isAccessibilityOn(ctx)) {
            repeat(10) {
                delay(800)
                if (JarvisAccessibilityService.instance?.tapSend() == true) {
                    return CommandRouter.Outcome("Correo enviado a $displayName: «$body».", true)
                }
            }
        }
        return CommandRouter.Outcome("Dejé el correo para $displayName listo. Toca «Enviar» para mandarlo.", true)
    }
}
