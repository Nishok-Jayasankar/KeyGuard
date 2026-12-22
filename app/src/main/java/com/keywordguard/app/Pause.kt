package com.keywordguard.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import java.text.DateFormat
import java.util.Date

/**
 * Pause for payment. GPay and other UPI apps refuse to work while an accessibility service is on,
 * so monitoring switches itself off for up to 10 minutes. Turning it back on is up to the owner
 * (Android doesn't let an app do that itself). If it isn't back on in time, contacts get a text.
 */
object Pause {

    const val PAUSE_MS = 10 * 60_000L
    const val PAUSE_MINUTES = 10
    private const val CHANNEL = "pause"
    private const val NOTIFICATION_ID = 7

    /**
     * Starts a pause: records it, sets the time limit and shows the reminder.
     * The caller then switches the service off. Returns the time monitoring should be back on by.
     */
    fun start(context: Context, prefs: Prefs): Long {
        val now = System.currentTimeMillis()
        val deadline = now + PAUSE_MS
        prefs.pauseStartedAt = now
        prefs.pauseDeadline = deadline

        val alarm = context.getSystemService(AlarmManager::class.java)
        // Exact, so contacts hear at 10 minutes, not 15. Without exact alarms Android may run it minutes late.
        if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        } else {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        }
        notify(
            context,
            "Paused for a payment",
            "Turn monitoring back on by ${time(deadline)}, or your contacts get a text. Tap to turn it on.",
            ongoing = true,
        )
        return deadline
    }

    /** Monitoring is back on: log how long the pause lasted and tidy up. */
    fun end(context: Context, prefs: Prefs) {
        val minutes = ((System.currentTimeMillis() - prefs.pauseStartedAt) / 60_000L).coerceAtLeast(1)
        prefs.addLog("Paused for a payment for $minutes min")
        prefs.clearPause()
        context.getSystemService(AlarmManager::class.java).cancel(timeoutIntent(context))
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    /**
     * Accessibility settings, where monitoring is switched back on. (Android has a page for one service,
     * but only system apps may open it, so this is the main list.)
     */
    fun accessibilityIntent(context: Context): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun timeoutIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, PauseTimeoutReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun notify(context: Context, title: String, text: String, ongoing: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && !nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Payment pause", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminds you to turn monitoring back on after a payment"
            }
        )
        val open = PendingIntent.getActivity(
            context, 1, accessibilityIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield_off)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }

    fun time(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))
}

/** Fires when the pause time is up. If monitoring still isn't back on, contacts get a text. */
class PauseTimeoutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (!prefs.isPaused) return
        if (KeywordMonitorService.instance != null) {
            Pause.end(context, prefs)
            return
        }
        val started = Pause.time(prefs.pauseStartedAt)
        prefs.clearPause()
        val name = prefs.ownerName.ifBlank { "Your contact" }
        val msg = "⚠️ Keyword Guard: $name paused monitoring for a payment at $started " +
            "and hasn’t turned it back on."
        Pause.notify(
            context,
            "Monitoring is still off",
            "Your contacts were sent a text. Tap to turn monitoring back on.",
            ongoing = false,
        )
        val pending = goAsync()
        Thread {
            try {
                val result = AlertSender.sendAll(context.applicationContext, prefs, msg)
                prefs.addLog("Paused for a payment at $started and not turned back on in ${Pause.PAUSE_MINUTES} min. Alert ${result.summary()}")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
