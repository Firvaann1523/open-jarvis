package com.openjarvis.agent

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.openjarvis.settings.AppSettings

/** Música, llamadas por nombre, volumen, mapas y YouTube. */
object MediaCommands {

    data class MusicApp(val label: String, val pkg: String, val words: List<String>)

    val musicApps = listOf(
        MusicApp("Spotify", "com.spotify.music", listOf("spotify")),
        MusicApp("YouTube Music", "com.google.android.apps.youtube.music", listOf("youtube music", "yt music")),
        MusicApp("Deezer", "deezer.android.app", listOf("deezer")),
        MusicApp("Amazon Music", "com.amazon.mp3", listOf("amazon music")),
        MusicApp("Apple Music", "com.apple.android.music", listOf("apple music")),
        MusicApp("Tidal", "com.aspiro.tidal", listOf("tidal")),
        MusicApp("Samsung Music", "com.sec.android.app.music", listOf("samsung music"))
    )

    fun installedMusicApps(ctx: Context): List<MusicApp> = musicApps.filter { isInstalled(ctx, it.pkg) }

    private fun isInstalled(ctx: Context, pkg: String): Boolean =
        try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    private fun go(ctx: Context, i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }

    private val callRegex = Regex("^(?:llama|llamar|llamale|marca|telefonea)\\s+(?:al\\s+|a\\s+la\\s+|a\\s+mi\\s+|a\\s+)?(.+)$")
    private val musicRegex = Regex(
        "^(?:pon|poner|ponme|pone|reproduce|reproducir|reproduceme|toca|tocame|escuchar|quiero escuchar|quiero oir)\\s+" +
            "(?:la\\s+cancion\\s+|el\\s+tema\\s+|el\\s+disco\\s+|el\\s+album\\s+|la\\s+musica\\s+de\\s+|musica\\s+de\\s+|algo\\s+de\\s+|la\\s+playlist\\s+)?(.+)$"
    )
    private val appMention = Regex("\\s+(?:en|con|por)\\s+(spotify|youtube music|yt music|youtube|deezer|amazon music|apple music|tidal)$")
    private val mapsRegex = Regex("^(?:navega|navegar|llevame|ruta|indicaciones|como llego|como ir|como voy)\\s+(?:a|hasta|hacia|al|a la)\\s+(.+)$")
    private val youtubeRegex = Regex("^(?:busca|buscar|pon|poner|reproduce)\\s+(?:en\\s+)?(?:youtube|video(?:s)?\\s+(?:de|en youtube))\\s+(.+)$")

    private fun key(ctx: Context, code: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun tryHandle(ctx: Context, original: String, t: String): CommandRouter.Outcome? {
        // ---- controles de reproducción y volumen
        if (Regex("^(pausa|pausar|pausa la musica|para la musica|detene la musica|deten la musica|detener la musica|silencia la musica)$").matches(t)) {
            key(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
            return CommandRouter.Outcome("Música en pausa.", true)
        }
        if (Regex("^(reanuda|reanudar|continua|continuar|sigue|dale play|play|reproduce|reproducir)( la musica)?$").matches(t)) {
            key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
            return CommandRouter.Outcome("Reanudando la música.", true)
        }
        if (Regex("^(siguiente|proxima|salta|pasa|cambia)( a la siguiente| la)?( cancion| tema| musica)?$|^siguiente cancion|^proxima cancion|^salta la cancion").containsMatchIn(t)) {
            key(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
            return CommandRouter.Outcome("Siguiente canción.", true)
        }
        if (Regex("^(anterior|previa|vuelve|atras)( a la anterior)?( cancion| tema)?$|^cancion anterior|^vuelve a la anterior").containsMatchIn(t)) {
            key(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return CommandRouter.Outcome("Canción anterior.", true)
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Regex("^(sube|subir|aumenta|aumentar)( el)? volumen").containsMatchIn(t)) {
            repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
            return CommandRouter.Outcome("Volumen subido.", true)
        }
        if (Regex("^(baja|bajar|disminuye|reduce)( el)? volumen").containsMatchIn(t)) {
            repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
            return CommandRouter.Outcome("Volumen bajado.", true)
        }

        // ---- llamadas por nombre
        callRegex.find(t)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty() && !name.first().isDigit() && !name.startsWith("+")) {
                if (!ContactsHelper.hasPermission(ctx)) {
                    return CommandRouter.Outcome("Necesito el permiso de contactos para llamar a «$name» (Ajustes → Permisos).", false)
                }
                val c = ContactsHelper.findPhone(ctx, name)
                    ?: return CommandRouter.Outcome("No encontré a «$name» en tus contactos. Puedes enseñarme un apodo en Ajustes → Apodos y atajos.", false)
                val canCall = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                val uri = Uri.parse("tel:" + c.value.filter { it.isDigit() || it == '+' })
                go(ctx, Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri))
                return CommandRouter.Outcome(
                    if (canCall) "Llamando a ${c.name}." else "Abrí el marcador con el número de ${c.name}. Toca llamar (o activa el permiso de llamadas en Ajustes para que marque solo).",
                    true
                )
            }
        }

        // ---- mapas
        mapsRegex.find(t)?.let { m ->
            val dest = original.substring(maxOf(0, original.length - m.groupValues[1].length))
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest)))
            if (isInstalled(ctx, "com.google.android.apps.maps")) i.setPackage("com.google.android.apps.maps")
            return try {
                go(ctx, i)
                CommandRouter.Outcome("Iniciando la ruta a $dest.", true)
            } catch (e: Exception) {
                go(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(dest))))
                CommandRouter.Outcome("Buscando $dest en el mapa.", true)
            }
        }

        // ---- YouTube
        youtubeRegex.find(t)?.let { m ->
            val q = original.substring(maxOf(0, original.length - m.groupValues[1].length))
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
            if (isInstalled(ctx, "com.google.android.youtube")) i.setPackage("com.google.android.youtube")
            go(ctx, i)
            return CommandRouter.Outcome("Buscando «$q» en YouTube.", true)
        }

        // ---- música
        musicRegex.find(t)?.let { m ->
            if (Regex("alarma|evento|reunion|cita|recordatorio|temporizador|calendario|agenda").containsMatchIn(t)) return null
            val verb = t.substringBefore(' ')
            var target = m.groupValues[1].trim()
            val targetOriginalStart = original.length - target.length
            var hint: String? = null
            appMention.find(target)?.let { am2 ->
                hint = am2.groupValues[1]
                target = target.removeRange(am2.range).trim()
            }
            if (target.isEmpty()) return null
            if (verb.startsWith("pon")) {
                val app = AppFinder.find(ctx, target)
                if (app != null && AppFinder.norm(app.label) == AppFinder.norm(target)) return null // «pon whatsapp»
            }
            val q = original.substring(maxOf(0, targetOriginalStart), maxOf(0, targetOriginalStart) + target.length).trim()
            return playMusic(ctx, q, hint)
        }
        return null
    }

    fun pickApp(ctx: Context, hint: String?): MusicApp? {
        val installed = installedMusicApps(ctx)
        if (hint != null) {
            val h = hint.lowercase()
            if (h == "youtube") return installed.firstOrNull { it.pkg == "com.google.android.apps.youtube.music" }
            installed.firstOrNull { a -> a.words.any { it == h } }?.let { return it }
        }
        val pref = try { AppSettings(ctx).musicApp } catch (e: Exception) { "" }
        if (pref.isNotBlank()) installed.firstOrNull { it.pkg == pref }?.let { return it }
        return installed.firstOrNull()
    }

    private fun playMusic(ctx: Context, query: String, hint: String?): CommandRouter.Outcome {
        val generic = AppFinder.norm(query) in setOf("musica", "algo", "algodemusica", "unacancion", "canciones", "mimusica")
        val app = pickApp(ctx, hint)
            ?: return CommandRouter.Outcome("No encontré ninguna app de música instalada (Spotify, YouTube Music...).", false)
        if (generic) {
            val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
            if (launch != null) go(ctx, launch)
            Thread { Thread.sleep(1500); key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY) }.start()
            return CommandRouter.Outcome("Abriendo ${app.label} y reproduciendo música.", true)
        }
        return try {
            val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(app.pkg)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, query)
            }
            go(ctx, i)
            CommandRouter.Outcome("Reproduciendo «$query» en ${app.label}.", true)
        } catch (e: Exception) {
            try {
                val uri = when (app.pkg) {
                    "com.spotify.music" -> Uri.parse("spotify:search:" + Uri.encode(query))
                    "com.google.android.apps.youtube.music" -> Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(query))
                    else -> null
                }
                if (uri != null) {
                    go(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage(app.pkg))
                    CommandRouter.Outcome("Abrí la búsqueda de «$query» en ${app.label}. Toca la canción para reproducirla.", true)
                } else {
                    ctx.packageManager.getLaunchIntentForPackage(app.pkg)?.let { go(ctx, it) }
                    CommandRouter.Outcome("Abrí ${app.label}, pero esa app no permite reproducir por voz. Busca «$query» manualmente.", false)
                }
            } catch (e2: Exception) {
                CommandRouter.Outcome("No pude reproducir «$query»: ${e2.message ?: e2.javaClass.simpleName}", false)
            }
        }
    }
}
