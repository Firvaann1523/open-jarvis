package com.openjarvis.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.CopyOnWriteArrayList

class MessageNotifListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        try {
            activeNotifications?.forEach { record(it) }
        } catch (e: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        record(sbn)
    }

    private fun record(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName == packageName) return
            val n = sbn.notification ?: return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val action = findReplyAction(n)
            val isMsgApp = sbn.packageName in messagingApps || sbn.packageName in EMAIL_PKGS ||
                n.category == Notification.CATEGORY_MESSAGE || n.category == Notification.CATEGORY_EMAIL
            if (action == null && !isMsgApp) return
            val extras = n.extras
            var sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            var text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
            val msgs = extras.getParcelableArray("android.messages")
            if (msgs != null && msgs.isNotEmpty()) {
                val last = msgs.last() as? Bundle
                last?.getCharSequence("text")?.toString()?.let { if (it.isNotBlank()) text = it }
            }
            if (sender.isBlank() || text.isBlank()) return
            sender = sender.trim()
            val list = recent
            list.removeAll { it.key == sbn.key && it.text == text }
            list.add(Msg(sbn.key, sbn.packageName, appLabel(sbn.packageName), sender, text.trim(), sbn.postTime, action))
            while (list.size > 80) list.removeAt(0)
        } catch (e: Exception) {
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun findReplyAction(n: Notification): Notification.Action? {
        val actions = n.actions ?: return null
        return actions.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
    }

    data class Msg(
        val key: String,
        val pkg: String,
        val app: String,
        val sender: String,
        val text: String,
        val time: Long,
        val action: Notification.Action?
    )

    companion object {
        val recent = CopyOnWriteArrayList<Msg>()

        @Volatile
        var instance: MessageNotifListener? = null

        val EMAIL_PKGS = setOf(
            "com.google.android.gm", "com.microsoft.office.outlook", "com.yahoo.mobile.client.android.mail",
            "ch.protonmail.android", "com.samsung.android.email.provider", "com.fsck.k9"
        )

        private val messagingApps = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "com.instagram.android", "org.telegram.messenger",
            "com.facebook.orca", "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.discord", "com.slack"
        )

        fun isEnabled(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

        private fun norm(s: String): String =
            java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

        fun isConnected(): Boolean = instance != null

        fun latest(pkgHint: String?): Msg? =
            recent.filter { it.action != null && it.pkg !in EMAIL_PKGS }
                .filter { pkgHint == null || it.pkg == pkgHint || (pkgHint == "com.whatsapp" && it.pkg == "com.whatsapp.w4b") }
                .maxByOrNull { it.time }

        fun find(name: String, pkgHint: String?): Msg? {
            val q = norm(name).trim()
            if (q.isEmpty()) return null
            return recent.filter { pkgHint == null || it.pkg == pkgHint || (pkgHint == "com.whatsapp" && it.pkg == "com.whatsapp.w4b") }
                .filter { norm(it.sender).contains(q) || q.contains(norm(it.sender)) }
                .filter { it.action != null }
                .maxByOrNull { it.time }
        }

        fun sendReply(ctx: Context, msg: Msg, text: String): Result<Unit> {
            val a = msg.action ?: return Result.failure(Exception("Esa notificación no permite respuesta rápida."))
            val inputs = a.remoteInputs ?: return Result.failure(Exception("La notificación no tiene campo de respuesta."))
            val ri = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.first()
            return try {
                val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                val bundle = Bundle()
                bundle.putCharSequence(ri.resultKey, text)
                RemoteInput.addResultsToIntent(inputs, intent, bundle)
                a.actionIntent.send(ctx, 0, intent)
                Result.success(Unit)
            } catch (e: PendingIntent.CanceledException) {
                Result.failure(Exception("La notificación ya no está disponible (expiró). Pídele a esa persona que escriba de nuevo o abre el chat."))
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: e.javaClass.simpleName))
            }
        }
    }
}
