package com.openjarvis.agent

import android.Manifest
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.openjarvis.messaging.MessageNotifListener
import com.openjarvis.settings.AppSettings

/** Música, llamadas por nombre, volumen, mapas y YouTube. */
object MediaCommands {

    data class MusicApp(val label: String, val pkg: String, val words: List<String>)

    private val known = listOf(
        MusicApp("Spotify", "com.spotify.music", listOf("spotify")),
        MusicApp("YouTube Music", "com.google.android.apps.youtube.music", listOf("youtube music", "yt music")),
        MusicApp("Deezer", "deezer.android.app", listOf("deezer")),
        MusicApp("Amazon Music", "com.amazon.mp3", listOf("amazon music")),
        MusicApp("Apple Music", "com.apple.android.music", listOf("apple music")),
        MusicApp("Tidal", "com.aspiro.tidal", listOf("tidal")),
        MusicApp("Samsung Music", "com.sec.android.app.music", listOf("samsung music"))
    )

    private val mediaServiceActions = listOf(
        "android.media.browse.MediaBrowserService",
        "androidx.media3.session.MediaSessionService",
        "androidx.media3.session.MediaLibraryService",
        "androidx.media.MediaBrowserServiceCompat"
    )

    /** Apps de música conocidas + cualquier app instalada que se comporte como reproductor (ej. Mochi). */
    fun installedMusicApps(ctx: Context): List<MusicApp> {
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, MusicApp>()
        known.filter { isInstalled(ctx, it.pkg) }.forEach { out[it.pkg] = it }
        val pkgs = linkedSetOf<String>()
        for (action in mediaServiceActions) {
            try { pm.queryIntentServices(Intent(action), 0).forEach { pkgs.add(it.serviceInfo.packageName) } } catch (e: Exception) {}
        }
        try {
            pm.queryIntentActivities(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH), 0)
                .forEach { pkgs.add(it.activityInfo.packageName) }
        } catch (e: Exception) {}
        try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC), 0)
                .forEach { pkgs.add(it.activityInfo.packageName) }
        } catch (e: Exception) {}
        val skip = setOf(
            ctx.packageName, "com.google.android.gms", "com.google.android.googlequicksearchbox",
            "com.android.systemui", "com.google.android.projection.gearhead", "com.android.bluetooth"
        )
        for (p in pkgs) {
            if (p in out || p in skip) continue
            if (pm.getLaunchIntentForPackage(p) == null) continue
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p }
            out[p] = MusicApp(label, p, listOf(label.lowercase()))
        }
        return out.values.toList()
    }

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
    private val mapsRegex = Regex("^(?:navega|navegar|llevame|ruta|indicaciones|como llego|como ir|como voy)\\s+(?:a|hasta|hacia|al|a la)\\s+(.+)$")
    private val youtubeRegex = Regex("^(?:busca|buscar|pon|poner|reproduce)\\s+(?:en\\s+)?(?:youtube|video(?:s)?\\s+(?:de|en youtube))\\s+(.+)$")
    private val preps = setOf("en", "con", "por", "usando", "desde", "mediante")

    private fun key(ctx: Context, code: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun tryHandle(ctx: Context, original: String, t: String): CommandRouter.Outcome? {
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

        youtubeRegex.find(t)?.let { m ->
            val q = original.substring(maxOf(0, original.length - m.groupValues[1].length))
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
            if (isInstalled(ctx, "com.google.android.youtube")) i.setPackage("com.google.android.youtube")
            go(ctx, i)
            return CommandRouter.Outcome("Buscando «$q» en YouTube.", true)
        }

        musicRegex.find(t)?.let { m ->
            if (Regex("alarma|evento|reunion|cita|recordatorio|temporizador|calendario|agenda").containsMatchIn(t)) return null
            val verb = t.substringBefore(' ')
            var target = m.groupValues[1].trim()
            val targetStart = original.length - target.length
            var chosen: MusicApp? = null
            val words = target.split(" ")
            for (k in 1..3) {
                if (words.size > k && words[words.size - k - 1] in preps) {
                    val cand = words.takeLast(k).joinToString(" ")
                    val app = resolveHint(ctx, cand)
                    if (app != null) {
                        chosen = app
                        target = words.dropLast(k + 1).joinToString(" ").trim()
                        break
                    }
                }
            }
            if (target.isEmpty()) return null
            if (verb.startsWith("pon") && chosen == null) {
                val app = AppFinder.find(ctx, target)
                if (app != null && AppFinder.norm(app.label) == AppFinder.norm(target)) return null // «pon whatsapp»
            }
            val s = maxOf(0, targetStart)
            val q = original.substring(s, minOf(original.length, s + target.length)).trim()
            return playMusic(ctx, q, chosen)
        }
        return null
    }

    /** «mochi», «spotify», «youtube»... → app instalada. */
    fun resolveHint(ctx: Context, hint: String): MusicApp? {
        val q = AppFinder.norm(hint)
        if (q.length < 3) return null
        val installed = installedMusicApps(ctx)
        installed.firstOrNull { a -> a.words.any { AppFinder.norm(it) == q } || AppFinder.norm(a.label) == q }?.let { return it }
        installed.firstOrNull { a ->
            val nl = AppFinder.norm(a.label)
            nl.contains(q) || (nl.length >= 4 && q.contains(nl))
        }?.let { return it }
        val found = AppFinder.find(ctx, hint) ?: return null
        val nl = AppFinder.norm(found.label)
        return if (nl == q || (q.length >= 4 && nl.contains(q)) || (nl.length >= 4 && q.contains(nl))) {
            MusicApp(found.label, found.pkg, listOf(found.label.lowercase()))
        } else null
    }

    fun pickApp(ctx: Context): MusicApp? {
        val installed = installedMusicApps(ctx)
        val pref = try { AppSettings(ctx).musicApp } catch (e: Exception) { "" }
        if (pref.isNotBlank()) installed.firstOrNull { it.pkg == pref }?.let { return it }
        return installed.firstOrNull()
    }

    private fun playViaSession(ctx: Context, pkg: String, query: String) {
        Thread {
            try {
                val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val cn = ComponentName(ctx, MessageNotifListener::class.java)
                repeat(14) {
                    val c = msm.getActiveSessions(cn).firstOrNull { it.packageName == pkg }
                    if (c != null) {
                        c.transportControls.playFromSearch(query, Bundle())
                        return@Thread
                    }
                    Thread.sleep(500)
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun playMusic(ctx: Context, query: String, app: MusicApp?): CommandRouter.Outcome {
        val generic = AppFinder.norm(query) in setOf("musica", "algo", "algodemusica", "unacancion", "canciones", "mimusica")
        val a = app ?: pickApp(ctx)
            ?: return CommandRouter.Outcome("No encontré ninguna app de música instalada. Dime «pon X en <nombre de tu app>» o elige una en Ajustes.", false)
        val launch = ctx.packageManager.getLaunchIntentForPackage(a.pkg)
        if (generic) {
            if (launch != null) go(ctx, launch)
            Thread { Thread.sleep(1500); key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY) }.start()
            return CommandRouter.Outcome("Abriendo ${a.label} y reproduciendo música.", true)
        }
        val search = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(a.pkg)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, query)
        }
        val handles = try { ctx.packageManager.queryIntentActivities(search, 0).isNotEmpty() } catch (e: Exception) { false }
        if (handles) {
            try {
                go(ctx, search)
                return CommandRouter.Outcome("Reproduciendo «$query» en ${a.label}.", true)
            } catch (e: Exception) {
            }
        }
        if (a.pkg == "com.spotify.music" || a.pkg == "com.google.android.apps.youtube.music") {
            try {
                val uri = if (a.pkg == "com.spotify.music") Uri.parse("spotify:search:" + Uri.encode(query))
                else Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(query))
                go(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage(a.pkg))
                return CommandRouter.Outcome("Abrí la búsqueda de «$query» en ${a.label}. Toca la canción para reproducirla.", true)
            } catch (e: Exception) {
            }
        }
        // App sin soporte de búsqueda por intent (ej. apps descargadas de GitHub): control por sesión de medios
        if (launch == null) return CommandRouter.Outcome("⚠ No puedo abrir ${a.label}.", false)
        go(ctx, launch)
        return if (MessageNotifListener.isEnabled(ctx)) {
            playViaSession(ctx, a.pkg, query)
            CommandRouter.Outcome(
                "Abrí ${a.label} e intento reproducir «$query». Si no suena, esa app no permite reproducir por voz: busca la canción dentro de la app.",
                true
            )
        } else {
            CommandRouter.Outcome(
                "Abrí ${a.label}. Para que pueda reproducir canciones dentro de apps como esta, activa el acceso a notificaciones en Ajustes → Permisos.",
                true
            )
        }
    }
}
