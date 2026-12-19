package com.openjarvis.agent

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import java.text.Normalizer

/**
 * Ejecuta comandos frecuentes directamente con intents de Android.
 * No necesita IA ni el servicio de accesibilidad.
 */
object CommandRouter {

    data class Outcome(val message: String, val success: Boolean)

    private fun strip(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

    private fun launch(ctx: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }

    private val torchRegex = Regex("^(enciende|prende|activa|apaga|desactiva)\\s+(la\\s+)?(linterna|luz|flash)")
    private val alarmRegex = Regex(
        "(?:pon|ponme|pone|programa|crea|configura|despiertame)\\s+(?:una\\s+)?alarma\\s+(?:para\\s+|a\\s+)?(?:las?\\s+)?(\\d{1,2})(?:[:.\\s]+(?:y\\s+)?(\\d{2}))?\\s*(am|pm|de la manana|de la tarde|de la noche|de la madrugada)?"
    )
    private val timerRegex = Regex(
        "(?:pon|ponme|pone|programa|crea|inicia)\\s+(?:un\\s+)?(?:temporizador|timer|cuenta regresiva)\\s+(?:de\\s+|por\\s+)?(\\d+)\\s*(segundos?|minutos?|horas?|seg|min|h)\\b"
    )
    private val searchRegex = Regex("^(?:busca|buscar|googlea|investiga)\\s+(?:en\\s+(?:google|internet)\\s+)?(.+)$")
    private val dialRegex = Regex("^(?:llama|llamar)\\s+(?:al\\s+|a\\s+)?(\\+?[\\d\\s\\-]{5,})$")
    private val openRegex = Regex(
        "^(?:por favor\\s+)?(abre|abrir|abri|abrime|abreme|inicia|iniciar|lanza|lanzar|ejecuta|ejecutar|entra a|entra en|ve a|ir a|pon|poner)\\s+(?:la\\s+|el\\s+|mi\\s+|las\\s+|los\\s+)?(?:app\\s+(?:de\\s+)?|aplicacion\\s+(?:de\\s+)?)?(.+)$"
    )

    fun tryHandle(ctx: Context, raw: String): Outcome? {
        val original = raw.trim().trim('.', '!', '¡', '?', '¿', ',', ' ')
        val t = strip(original)
        if (t.isEmpty()) return null
        try {
            torchRegex.find(t)?.let { m ->
                val on = m.groupValues[1] in listOf("enciende", "prende", "activa")
                return torch(ctx, on)
            }

            val ns = TimeParser.numberize(t)

            if (Regex("\\b(cancela|cancelar|borra|borrar|elimina|eliminar|quita|quitar|apaga|desactiva)\\b.*\\balarma").containsMatchIn(t)) {
                launch(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS))
                return Outcome("Te abro las alarmas para que borres la que quieras.", true)
            }

            if (Regex("temporizador|\\btimer\\b|cuenta regresiva|(avisame|recuerdame) (en|dentro de)").containsMatchIn(ns)) {
                val tm = Regex("(\\d+)\\s*(segundos?|seg|minutos?|min|horas?|h)\\b").find(ns)
                if (tm != null) {
                    val n = tm.groupValues[1].toInt()
                    val unit = tm.groupValues[2]
                    val secs = when {
                        unit.startsWith("h") -> n * 3600
                        unit.startsWith("m") -> n * 60
                        else -> n
                    }
                    val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, secs)
                        putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    }
                    launch(ctx, i)
                    return Outcome("Temporizador de $n $unit iniciado.", true)
                }
            }

            if (Regex("alarma|despiert|levantame").containsMatchIn(t)) {
                val a = TimeParser.parseClock(ns)
                    ?: return Outcome("Entendí «$original», pero no pude sacar la hora. Prueba: «pon una alarma a las 7:30».", false)
                val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, a.hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, a.minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }
                launch(ctx, i)
                return Outcome("Alarma programada para las %02d:%02d.".format(a.hour, a.minute), true)
            }

            dialRegex.find(t)?.let { m ->
                launch(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + m.groupValues[1].replace(" ", ""))))
                return Outcome("Abriendo el marcador.", true)
            }

            MediaCommands.tryHandle(ctx, original, t)?.let { return it }

            searchRegex.find(t)?.let { m ->
                val q = original.substring(original.length - m.groupValues[1].length)
                try {
                    launch(ctx, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))
                } catch (e: Exception) {
                    launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
                }
                return Outcome("Buscando «$q».", true)
            }

            openRegex.find(t)?.let { m ->
                val verb = m.groupValues[1]
                val target = m.groupValues[2].trim()
                val strict = verb != "pon" && verb != "poner" && verb != "ve a" && verb != "ir a" && !verb.startsWith("entra")
                return openTarget(ctx, target, strict)
            }
        } catch (e: Exception) {
            return Outcome("No pude ejecutar eso: ${e.message ?: e.javaClass.simpleName}", false)
        }
        return null
    }

    private fun openTarget(ctx: Context, target: String, strict: Boolean): Outcome? {
        val q = AppFinder.norm(target)
        when (q) {
            "reloj", "alarma", "alarmas", "hora" -> {
                launch(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS))
                return Outcome("Abriendo el reloj.", true)
            }
            "temporizador", "timer" -> {
                launch(ctx, Intent(AlarmClock.ACTION_SHOW_TIMERS))
                return Outcome("Abriendo el temporizador.", true)
            }
            "ajustes", "configuracion", "settings" -> {
                launch(ctx, Intent(Settings.ACTION_SETTINGS))
                return Outcome("Abriendo los ajustes.", true)
            }
            "wifi" -> {
                launch(ctx, Intent(Settings.ACTION_WIFI_SETTINGS))
                return Outcome("Abriendo los ajustes de Wi-Fi.", true)
            }
            "bluetooth" -> {
                launch(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                return Outcome("Abriendo los ajustes de Bluetooth.", true)
            }
        }
        val app = AppFinder.find(ctx, target)
        if (app == null) {
            return if (strict) Outcome("No encontré ninguna app llamada «$target». Mira la pestaña Apps para ver las instaladas.", false) else null
        }
        val intent = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
            ?: return Outcome("La app ${app.label} no se puede abrir.", false)
        launch(ctx, intent)
        return Outcome("Abriendo ${app.label}.", true)
    }

    private fun torch(ctx: Context, on: Boolean): Outcome {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return Outcome("Este teléfono no tiene linterna disponible.", false)
        cm.setTorchMode(id, on)
        return Outcome(if (on) "Linterna encendida." else "Linterna apagada.", true)
    }
}
