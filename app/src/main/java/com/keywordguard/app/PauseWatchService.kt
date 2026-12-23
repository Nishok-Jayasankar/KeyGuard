package com.keywordguard.app

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings

/**
 * Runs during a pause for a chosen payment app (IRCTC, GPay…). Monitoring is off, so this watches which app is
 * on screen using Usage access. While the phone shows one of the owner's payment apps there's no time limit;
 * once it has shown something else for [GRACE_MS], monitoring switches back on.
 *
 * If it can't see what's on screen (Usage access switched off), the pause falls back to the 10-minute limit.
 */
class PauseWatchService : Service() {

    companion object {
        const val GRACE_MS = 15_000L
        private const val POLL_MS = 2_000L
        const val LONG_PAUSE_MINUTES = 30
        private const val NOTIFICATION_ID = 9
        private const val CHANNEL = "pause_watch"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PauseWatchService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PauseWatchService::class.java))
        }

        fun hasUsageAccess(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }

        fun usageAccessIntent(): Intent =
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** System screens that show up in the middle of paying (app chooser, permission prompts, Google sign-in). */
        /** System screens that pop up over an app without meaning you left it. */
        val NEUTRAL = setOf(
            "android",
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.google.android.gms",
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var current: String? = null
    private var lastQuery = 0L
    private var awaySince = 0L
    private var finishing = false
    private val tick = Runnable { check() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        prefs = Prefs(this)
        val label = appName()
        val n = notification("Paused for $label", "Monitoring comes back on when you leave $label.")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        if (!prefs.pauseWatching) {
            stopSelf()
            return START_NOT_STICKY
        }
        current = prefs.pauseApp
        lastQuery = System.currentTimeMillis() - POLL_MS
        main.removeCallbacks(tick)
        main.postDelayed(tick, POLL_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun appName() = Pause.appLabel(this, prefs.pauseApp)

    private fun check() {
        if (!prefs.pauseWatching || finishing) {
            stopSelf()
            return
        }
        if (!hasUsageAccess(this)) {
            // Can't see what's on screen any more: fall back to the usual time limit.
            Pause.toTimed(this, prefs, "Paused for ${appName()}")
            stopSelf()
            return
        }
        val now = System.currentTimeMillis()
        val events = getSystemService(UsageStatsManager::class.java).queryEvents(lastQuery, now)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) current = e.packageName
        }
        lastQuery = now

        // A locked or dark screen counts as still paying; what matters is what's shown once it's back on.
        val screenOn = getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val pkg = current
        val paying = !screenOn || pkg == null || pkg in prefs.paymentApps() || pkg in NEUTRAL || pkg == keyboardPackage()
        when {
            paying -> awaySince = 0
            awaySince == 0L -> awaySince = now
            now - awaySince >= GRACE_MS -> {
                finish()
                return
            }
        }
        maybeSendLongPauseAlert(now)
        main.postDelayed(tick, POLL_MS)
    }

    private fun keyboardPackage(): String? =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    /** Left the payment apps: switch monitoring back on, or ask the owner to. */
    private fun finish() {
        finishing = true
        val label = appName()
        MonitorSwitch.turnOn(
            this,
            settled = { !prefs.isPaused },
            failed = { Pause.toTimed(this, prefs, "You left $label") },
            done = { stopSelf() },
        )
    }

    private fun maybeSendLongPauseAlert(now: Long) {
        if (!prefs.longPauseAlert || prefs.longPauseAlerted) return
        val minutes = (now - prefs.pauseStartedAt) / 60_000L
        if (minutes < LONG_PAUSE_MINUTES) return
        prefs.longPauseAlerted = true
        val name = prefs.ownerName.ifBlank { "Your contact" }
        val msg = "⏸ Keyword Guard: $name has had monitoring paused for ${appName()} for $minutes minutes."
        Thread {
            val result = AlertSender.sendAll(applicationContext, prefs, msg)
            prefs.addLog("Paused for ${appName()} for $minutes min. Alert ${result.summary()}")
        }.start()
    }

    private fun notification(title: String, text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Paused for a payment app", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while monitoring is paused for a payment app you opened"
            }
        )
        val open = PendingIntent.getActivity(
            this, 4, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield_off)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
