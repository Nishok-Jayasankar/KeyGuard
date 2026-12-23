package com.keywordguard.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Switches monitoring (the accessibility service) back on without the owner going to Settings.
 * Android only allows this after a one-time grant over USB:
 *   adb shell pm grant com.keywordguard.app android.permission.WRITE_SECURE_SETTINGS
 */
object MonitorSwitch {

    const val GRANT_COMMAND = "adb shell pm grant com.keywordguard.app android.permission.WRITE_SECURE_SETTINGS"
    private const val TAG = "KeywordGuard"
    private val main = Handler(Looper.getMainLooper())

    fun canTurnOn(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * Adds Keyword Guard back to the enabled accessibility services, checks a few seconds later, and tries once
     * more if Android didn't pick it up. [settled] says whether there's nothing left to do (it's on, or no longer
     * wanted). [failed] runs if it still isn't on; [done] runs at the end either way.
     */
    fun turnOn(context: Context, settled: () -> Boolean, failed: () -> Unit, done: () -> Unit = {}, attempt: Int = 1) {
        val app = context.applicationContext
        if (!canTurnOn(app)) {
            failed()
            done()
            return
        }
        try {
            val me = ComponentName(app, KeywordMonitorService::class.java)
            val cr = app.contentResolver
            val others = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != me }
            if (attempt > 1) {
                // Nudge Android: write the list without us first, then with us.
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + me.flattenToString()).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to turn monitoring back on", e)
        }
        main.postDelayed({
            when {
                KeywordMonitorService.instance != null || settled() -> done()
                attempt < 2 -> turnOn(app, settled, failed, done, attempt + 1)
                else -> { failed(); done() }
            }
        }, 4000)
    }
}
