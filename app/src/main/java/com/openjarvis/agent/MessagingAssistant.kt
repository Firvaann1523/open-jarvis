package com.openjarvis.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.openjarvis.accessibility.JarvisAccessibilityService
import com.openjarvis.llm.UniversalAdapter
import com.openjarvis.messaging.MessageNotifListener
import com.openjarvis.messaging.MessageNotifListener.Msg
import com.openjarvis.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.Normalizer

/** Lee y responde mensajes de WhatsApp, Instagram, Telegram, etc. usando las notificaciones. */
object MessagingAssistant {

    private data class Pending(val msg: Msg?, val name: String, val text: String, val createdAt: Long)

    private var pending: Pending? = null

    private fun strip(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

    private val appWords = mapOf(
        "whatsapp" to "com.whatsapp", "wasap" to "com.whatsapp", "guasap" to "com.whatsapp",
        "instagram" to "com.instagram.android", "insta" to "com.instagram.android",
        "telegram" to "org.telegram.messenger", "messenger" to "com.facebook.orca"
    )

    private val verbRegex = Regex(
        "^(?:por favor\\s+)?(responde|respondele|contesta|contestale|dile|manda|mandale|envia|enviale|escribe|escribele)\\s*" +
            "(?:un\\s+(?:mensaje|whatsapp|wasap)\\s+|el\\s+mensaje\\s+|mensaje\\s+|la\\s+respuesta\\s+)?(?:a\\s+|de\\s+)?(.*)$"
    )
    private val confirmYes = Regex("^(si|sii|claro|dale|ok|okay|envialo|mandalo|enviala|mandala|de acuerdo|adelante|hazlo|confirma|confirmo)\\b")
    private val confirmNo = Regex("^(no|cancela|cancelar|olvidalo|mejor no|no lo envies|no lo mandes)\\b")
    private val readRegex = Regex("lee(me)? (mis )?(mensajes|notificaciones)|que mensajes tengo|tengo mensajes|mensajes nuevos|mensajes sin leer")
    private val genericTarget = Regex("^(?:el\\s+|al\\s+)?(?:ultimo|ultima|ese|esa|este|esta)?\\s*(?:mensaje|chat|conversacion|contacto)?$")

    private fun diagnostics(ctx: Context): String {
        if (!MessageNotifListener.isEnabled(ctx)) {
            return "El acceso a notificaciones está desactivado (Ajustes → Permisos). Si el interruptor aparece gris, abre Info de la app → ⋮ → «Permitir ajustes restringidos»."
        }
        if (!MessageNotifListener.isConnected()) {
            return "El permiso está activo pero el servicio no está conectado. Desactívalo y vuelve a activarlo en Ajustes → Permisos."
        }
        val seen = MessageNotifListener.recent
        if (seen.isEmpty()) return "Aún no he visto ninguna notificación de mensajes. Pide que te escriban de nuevo y vuelve a intentarlo."
        val names = seen.sortedByDescending { it.time }.map { it.sender }.distinct().take(5).joinToString(", ")
        return "He visto ${seen.size} notificaciones. Las últimas son de: $names."
    }

    suspend fun handle(ctx: Context, raw: String): CommandRouter.Outcome? {
        val original = raw.trim().trim('.', '!', '¡', '?', '¿', ',', ' ')
        val t = strip(original)
        if (t.isEmpty()) return null

        pending?.let { p ->
            if (System.currentTimeMillis() - p.createdAt > 120_000) {
                pending = null
            } else {
                if (confirmYes.containsMatchIn(t)) {
                    pending = null
                    return deliver(ctx, p.msg, p.name, p.text)
                }
                if (confirmNo.containsMatchIn(t)) {
                    pending = null
                    return CommandRouter.Outcome("Listo, no lo envié.", true)
                }
            }
        }

        if (readRegex.containsMatchIn(t)) return readMessages(ctx)

        val m = verbRegex.find(t) ?: return null
        val verb = m.groupValues[1]
        var rest = m.groupValues[2].trim()
        val canDraft = verb.startsWith("responde") || verb.startsWith("contesta")

        var pkgHint: String? = null
        Regex("\\b(?:por|en|via|de)\\s+(whatsapp|wasap|guasap|instagram|insta|telegram|messenger)\\b").find(rest)?.let { am ->
            pkgHint = appWords[am.groupValues[1]]
            rest = rest.removeRange(am.range).replace(Regex("\\s+"), " ").trim()
        }
        val tailOffset = original.length - rest.length
        // se antepone un espacio para poder separar «dile que ya voy» (sin nombre)
        val padded = " $rest"
        val splits = Regex("\\s+(?:que|diciendo|dice)\\s+").findAll(padded).toList()
        var name = rest
        var text: String? = null
        if (splits.isNotEmpty()) {
            val chosen = splits.firstOrNull { s ->
                val n = padded.substring(0, s.range.first).trim()
                n.isNotEmpty() && MessageNotifListener.find(n, pkgHint) != null
            } ?: splits.first()
            name = padded.substring(0, chosen.range.first).trim()
            val textStart = chosen.range.last + 1 - 1 // -1 por el espacio antepuesto
            text = original.substring(maxOf(0, tailOffset + textStart)).trim()
            if (text.isEmpty()) text = null
        }
        name = name.trim()
        val latestRequested = name.isEmpty() || genericTarget.matches(name)
        if (text == null && !canDraft) return null
        if (!latestRequested && name.length < 2) return null

        val listenerOn = MessageNotifListener.isEnabled(ctx)
        val found = if (latestRequested) MessageNotifListener.latest(pkgHint) else MessageNotifListener.find(name, pkgHint)

        if (found != null) {
            if (text != null) return deliver(ctx, found, found.sender, text)
            val draft = draftReply(ctx, found)
                ?: return CommandRouter.Outcome("⚠ No pude redactar la respuesta (revisa tu clave de IA en Ajustes).", false)
            pending = Pending(found, found.sender, draft, System.currentTimeMillis())
            return CommandRouter.Outcome(
                "${found.sender} te escribió por ${found.app}: «${found.text}». Propongo responder: «$draft». ¿Lo envío? Di «sí» o «no».",
                true
            )
        }

        if (latestRequested) {
            return CommandRouter.Outcome("⚠ No encuentro ningún mensaje reciente para responder. ${diagnostics(ctx)}", false)
        }
        if (text == null) {
            return CommandRouter.Outcome("⚠ No encuentro ningún mensaje reciente de «$name». ${diagnostics(ctx)}", false)
        }
        if (!listenerOn || MessageNotifListener.recent.isEmpty()) {
            // sin notificación de esa persona: se intenta por WhatsApp con la agenda de contactos
            val r = sendViaWhatsAppLink(ctx, name, text)
            return if (r.success) r else CommandRouter.Outcome(r.message + " " + diagnostics(ctx), false)
        }
        val r = sendViaWhatsAppLink(ctx, name, text)
        return if (r.success) r else CommandRouter.Outcome(r.message + " " + diagnostics(ctx), false)
    }

    private suspend fun draftReply(ctx: Context, msg: Msg): String? = withContext(Dispatchers.IO) {
        try {
            UniversalAdapter(ctx).complete(
                "Redactas respuestas cortas de chat. Escribe SOLO el texto de la respuesta, en primera persona, natural, en el mismo idioma del mensaje recibido, máximo 2 frases, sin comillas.",
                "Mensaje recibido de ${msg.sender}: ${msg.text}\nRedacta mi respuesta."
            ).getOrNull()?.trim()?.trim('"', '«', '»')
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun deliver(ctx: Context, msg: Msg?, name: String, text: String): CommandRouter.Outcome {
        if (msg != null) {
            val r = MessageNotifListener.sendReply(ctx, msg, text)
            return if (r.isSuccess) {
                CommandRouter.Outcome("Respondí a ${msg.sender} por ${msg.app}: «$text».", true)
            } else {
                CommandRouter.Outcome("⚠ No pude responder a ${msg.sender}: ${r.exceptionOrNull()?.message}", false)
            }
        }
        return sendViaWhatsAppLink(ctx, name, text)
    }

    private suspend fun sendViaWhatsAppLink(ctx: Context, name: String, text: String): CommandRouter.Outcome {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return CommandRouter.Outcome("⚠ Para escribirle a «$name» necesito el permiso de contactos (Ajustes → Permisos).", false)
        }
        val contact = withContext(Dispatchers.IO) { ContactsHelper.findPhone(ctx, name) }
            ?: return CommandRouter.Outcome("⚠ No encontré a «$name» en tus contactos.", false)
        val digits = contact.value.filter { it.isDigit() }
        if (digits.length < 6) return CommandRouter.Outcome("⚠ El número de ${contact.name} no es válido.", false)
        val pm = ctx.packageManager
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try { pm.getPackageInfo(it, 0); true } catch (e: Exception) { false }
        } ?: return CommandRouter.Outcome("⚠ No tienes WhatsApp instalado.", false)
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=${Uri.encode(text)}"))
            .setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        if (AppSettings.isAccessibilityOn(ctx)) {
            repeat(10) {
                delay(700)
                if (JarvisAccessibilityService.instance?.tapSend() == true) {
                    return CommandRouter.Outcome("Mensaje enviado a ${contact.name} por WhatsApp: «$text».", true)
                }
            }
        }
        return CommandRouter.Outcome("Dejé el mensaje para ${contact.name} listo en WhatsApp. Toca «Enviar» para mandarlo.", true)
    }

    private fun readMessages(ctx: Context): CommandRouter.Outcome {
        if (!MessageNotifListener.isEnabled(ctx) || !MessageNotifListener.isConnected()) {
            return CommandRouter.Outcome("⚠ No puedo leer tus mensajes. ${diagnostics(ctx)}", false)
        }
        val list = MessageNotifListener.recent.filter { it.pkg !in MessageNotifListener.EMAIL_PKGS }
            .sortedByDescending { it.time }.distinctBy { it.sender + it.pkg }.take(5)
        if (list.isEmpty()) return CommandRouter.Outcome("No tienes mensajes nuevos en las notificaciones.", true)
        val body = list.joinToString(" ") { "${it.sender} (${it.app}): «${it.text.take(120)}»." }
        return CommandRouter.Outcome("Tienes ${list.size} conversaciones con mensajes. $body", true)
    }
}
