package com.keywordguard.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Home-screen shortcuts like "⏸ IRCTC": one tap pauses monitoring first and then opens the app,
 * so even apps that check for accessibility the moment they start never see it switched on.
 */
object PauseShortcuts {

    private const val EXTRA_PKG = "pkg"

    private fun id(pkg: String) = "pause_$pkg"

    fun canPin(context: Context): Boolean =
        context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

    /** Asks the launcher to add the shortcut. Most launchers show an "Add to home screen" card first. */
    fun pin(context: Context, pkg: String): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        val label = Pause.appLabel(context, pkg)
        val intent = Intent(context, PauseShortcutActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(EXTRA_PKG, pkg)
        val info = ShortcutInfo.Builder(context, id(pkg))
            .setShortLabel("⏸ $label")
            .setLongLabel("Pause monitoring and open $label")
            .setIcon(icon(context, pkg))
            .setIntent(intent)
            .build()
        // A shortcut removed earlier stays disabled until it's enabled again.
        runCatching { manager.enableShortcuts(listOf(id(pkg))) }
        return runCatching { manager.requestPinShortcut(info, null) }.getOrDefault(false)
    }

    /** Greys out the shortcuts of apps taken off the list, so they can't pause monitoring any more. */
    fun disable(context: Context, pkgs: List<String>) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            manager.disableShortcuts(pkgs.map(::id), "Not one of Keyword Guard’s payment apps any more")
        }
    }

    fun enable(context: Context, pkgs: List<String>) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching { manager.enableShortcuts(pkgs.map(::id)) }
    }

    /**
     * The app's own icon, full size like on the home screen, with an amber pause badge so it's easy to
     * tell apart from the normal one. Drawn as an adaptive icon: 108 units with the middle 72 always visible.
     */
    private fun icon(context: Context, pkg: String): Icon {
        val size = 216
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val appIcon = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
        if (appIcon is AdaptiveIconDrawable) {
            appIcon.background?.apply { setBounds(0, 0, size, size); draw(canvas) }
            appIcon.foreground?.apply { setBounds(0, 0, size, size); draw(canvas) }
        } else {
            canvas.drawColor(ContextCompat.getColor(context, R.color.paper))
            appIcon?.apply { setBounds(size / 6, size / 6, size * 5 / 6, size * 5 / 6); draw(canvas) }
        }
        // Bottom left, inside the always-visible middle (launchers often badge the bottom right).
        val r = size * 0.13f
        val cx = size * (1 / 6f) + r + size * 0.04f
        val cy = size * (5 / 6f) - r - size * 0.04f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = ContextCompat.getColor(context, R.color.ink)
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = ContextCompat.getColor(context, R.color.lamp)
        canvas.drawCircle(cx, cy, r * 0.82f, paint)
        ContextCompat.getDrawable(context, R.drawable.ic_pause)?.mutate()?.let {
            it.setTint(ContextCompat.getColor(context, R.color.ink))
            val half = (r * 0.62f).toInt()
            it.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
            it.draw(canvas)
        }
        return Icon.createWithAdaptiveBitmap(bmp)
    }

    /**
     * What a shortcut opens. Not exported: only the launcher, acting for Keyword Guard, can start it,
     * so no other app can use it to switch monitoring off.
     */
    class PauseShortcutActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val pkg = intent.getStringExtra(EXTRA_PKG)
            if (pkg == null) {
                finish()
                return
            }
            val prefs = Prefs(this)
            val label = Pause.appLabel(this, pkg)
            val service = KeywordMonitorService.instance
            when {
                // Monitoring already off (paused, away from your places, or switched off): just open it.
                service == null -> open(pkg)
                pkg !in prefs.paymentApps() -> {
                    Toast.makeText(this, "$label isn’t one of your payment apps any more, so monitoring stays on.", Toast.LENGTH_LONG).show()
                    open(pkg)
                }
                else -> {
                    if (PauseWatchService.hasUsageAccess(this)) {
                        Pause.startWatched(this, prefs, pkg)
                    } else {
                        val deadline = Pause.start(this, prefs, durationMs = Pause.JUST_PAUSE_MS)
                        prefs.pauseApp = pkg
                        Toast.makeText(this, "Paused. Turn monitoring back on by ${Pause.time(deadline)}.", Toast.LENGTH_LONG).show()
                    }
                    service.disableSelf()
                    // Give Android a moment to switch monitoring off, so the app starts without seeing it.
                    Handler(Looper.getMainLooper()).postDelayed({ open(pkg) }, 800)
                }
            }
        }

        private fun open(pkg: String) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch == null) {
                Toast.makeText(this, "Couldn’t open ${Pause.appLabel(this, pkg)}.", Toast.LENGTH_LONG).show()
            } else {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            finish()
        }
    }
}
