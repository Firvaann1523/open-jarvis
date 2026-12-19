package com.openjarvis.ui

import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date

object CrashHandler {
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                app.getSharedPreferences("crash", Context.MODE_PRIVATE).edit()
                    .putString("last", "${Date()}\n$sw".take(6000)).commit()
            } catch (x: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun take(ctx: Context): String? {
        val p = ctx.applicationContext.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val s = p.getString("last", null)
        if (s != null) p.edit().remove("last").apply()
        return s
    }
}

object UiNav {
    @Volatile
    var seeAllTasks: (() -> Unit)? = null
}
