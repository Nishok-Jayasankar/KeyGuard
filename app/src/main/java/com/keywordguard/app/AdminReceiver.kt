package com.keywordguard.app

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.text.DateFormat
import java.util.Date

/**
 * Uninstall protection. While Keyword Guard is an active device admin, Android won't uninstall it,
 * and greys out "Clear storage" and "Force stop" for it. Turning protection off texts the contacts.
 */
class AdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Prefs(context).addLog("Uninstall protection turned on")
    }

    /** Shown by Android when someone tries to switch protection off. */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "If you turn this off, your Keyword Guard contacts get a text saying uninstall protection was switched off."

    override fun onDisabled(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        val name = prefs.ownerName.ifBlank { "The phone’s owner" }
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())
        val msg = "⚠️ Keyword Guard: $name switched off uninstall protection ($time). " +
            "The app can now be uninstalled or reset without warning."
        // Receivers get about 10 seconds; send in the background within that window.
        val pending = goAsync()
        Thread {
            try {
                val result = AlertSender.sendAll(context.applicationContext, prefs, msg)
                prefs.addLog("Uninstall protection turned off. Alert ${result.summary()}")
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        fun component(context: Context) = ComponentName(context, AdminReceiver::class.java)
    }
}
