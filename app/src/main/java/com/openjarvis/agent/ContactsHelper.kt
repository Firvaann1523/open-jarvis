package com.openjarvis.agent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

object ContactsHelper {

    data class Contact(val name: String, val value: String)

    fun hasPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun score(name: String, q: String): Int {
        val nd = AppFinder.norm(name)
        val nq = AppFinder.norm(q)
        if (nq.isEmpty()) return 0
        return when {
            nd == nq -> 100
            nd.startsWith(nq) -> 80
            nd.contains(nq) -> 60
            nq.contains(nd) && nd.length >= 3 -> 40
            else -> 0
        }
    }

    fun findPhone(ctx: Context, query: String): Contact? {
        var best: Contact? = null
        var bestScore = 0
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val dn = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                var sc = score(dn, query)
                if (sc > 0 && c.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) sc += 1
                if (sc > bestScore) {
                    bestScore = sc
                    best = Contact(dn, num)
                }
            }
        }
        return best
    }

    fun findEmail(ctx: Context, query: String): Contact? {
        var best: Contact? = null
        var bestScore = 0
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Email.ADDRESS
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val dn = c.getString(0) ?: continue
                val addr = c.getString(1) ?: continue
                val sc = score(dn, query)
                if (sc > bestScore) {
                    bestScore = sc
                    best = Contact(dn, addr)
                }
            }
        }
        return best
    }
}
