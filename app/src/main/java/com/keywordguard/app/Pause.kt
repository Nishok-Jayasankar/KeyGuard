package com.keywordguard.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.text.DateFormat
import java.util.Date

/**
 * Pause for payment. GPay and other UPI apps refuse to work while an accessibility service is on,
 * so monitoring switches itself off for a few minutes. Turning it back on is up to the owner
 * (Android doesn't let an app do that itself). If it isn't back on in time, contacts get a text.
 */
object Pause {

    const val PAUSE_MS = 5 * 60_000L
    private const val CHANNEL = "pause"
    private const val NOTIFICATION_ID = 7

    /** Well-known UPI, wallet and bank apps, listed first when picking payment apps. */
    val KNOWN_PAYMENT_APPS = setOf(
        "com.google.android.apps.nbu.paisa.user",   // Google Pay (India)
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",                       // BHIM
        "in.amazon.mShop.android.shopping",
        "com.dreamplug.androidapp",                 // CRED
        "com.mobikwik_new",
        "com.sbi.lotusintouch",                     // YONO SBI
        "com.sbi.SBIFreedomPlus",                   // YONO Lite
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.msf.kbank.mobile",                     // Kotak
        "com.bankofbaroda.mconnect",
        "com.infrasoft.uboi",                       // Union Bank
        "com.fss.pnbpsp",                           // PNB
    )
    private val PAYMENT_WORDS = Regex("pay|bank|upi|wallet|money", RegexOption.IGNORE_CASE)

    fun looksLikePayment(pkg: String, label: String) = pkg in KNOWN_PAYMENT_APPS || PAYMENT_WORDS.containsMatchIn(label)

    fun appLabel(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
        }
        pm.getApplicationLabel(info).toString()
    } catch (e: Exception) {
        pkg
    }

    /**
     * Starts a pause for [pkg]: records it, sets the time limit and shows the reminder.
     * The caller then switches the service off. Returns the time monitoring should be back on by.
     */
    fun start(context: Context, prefs: Prefs, pkg: String): Long {
        val now = System.currentTimeMillis()
        val deadline = now + PAUSE_MS
        prefs.pauseApp = pkg
        prefs.pauseStartedAt = now
        prefs.pauseDeadline = deadline

        val alarm = context.getSystemService(AlarmManager::class.java)
        // Exact, so contacts hear at 5 minutes, not 9. Without exact alarms Android may run it minutes late.
        if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        } else {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        }
        notify(
            context,
            "Paused for ${appLabel(context, pkg)}",
            "Turn monitoring back on by ${time(deadline)}, or your contacts get a text. Tap to turn it on.",
            ongoing = true,
        )
        return deadline
    }

    /** Monitoring is back on: log how long the pause lasted and tidy up. */
    fun end(context: Context, prefs: Prefs) {
        val minutes = ((System.currentTimeMillis() - prefs.pauseStartedAt) / 60_000L).coerceAtLeast(1)
        prefs.addLog("Paused for ${appLabel(context, prefs.pauseApp)} for $minutes min")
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
        val app = Pause.appLabel(context, prefs.pauseApp)
        val started = Pause.time(prefs.pauseStartedAt)
        prefs.clearPause()
        val name = prefs.ownerName.ifBlank { "Your contact" }
        val msg = "⚠️ Keyword Guard: $name paused monitoring for a payment in $app at $started " +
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
                prefs.addLog("Paused for $app at $started and not turned back on in 5 min. Alert ${result.summary()}")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
