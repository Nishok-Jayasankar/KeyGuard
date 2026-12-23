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
 * Monitoring is off and the owner has 10 minutes to turn it back on, or contacts get a text.
 *
 * - [REASON_PAYMENT]: Pause for payment. GPay and other UPI apps refuse to work while an accessibility
 *   service is on, so monitoring switches itself off.
 * - [REASON_BACK]: the owner got back to one of their places, and Keyword Guard isn't allowed to switch
 *   itself back on (see [Places.canTurnBackOn]).
 */
object Pause {

    const val PAUSE_MS = 10 * 60_000L
    const val PAUSE_MINUTES = 10
    /** "Just pause for 5 minutes", without picking an app. */
    const val JUST_PAUSE_MS = 5 * 60_000L
    const val JUST_PAUSE_MINUTES = 5
    const val REASON_PAYMENT = "payment"
    const val REASON_BACK = "back"
    private const val CHANNEL = "pause"
    private const val NOTIFICATION_ID = 7

    /** Well-known UPI, wallet, bank and ticket apps, listed first when picking payment apps. */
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
        "cris.org.in.prs.ima",                      // IRCTC Rail Connect
    )
    private val PAYMENT_WORDS = Regex("pay|bank|upi|wallet|money|irctc|rail", RegexOption.IGNORE_CASE)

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

    /** "a payment" or the app's name, for messages. */
    fun what(context: Context, prefs: Prefs) =
        if (prefs.pauseApp.isBlank()) "a payment" else appLabel(context, prefs.pauseApp)

    /**
     * Pause for a chosen payment app: no time limit while it (or another of the owner's payment apps) is on screen.
     * [PauseWatchService] switches monitoring back on once you leave. The caller then switches the service off.
     */
    fun startWatched(context: Context, prefs: Prefs, pkg: String) {
        prefs.pauseStartedAt = System.currentTimeMillis()
        prefs.pauseDeadline = 0L
        prefs.pauseReason = REASON_PAYMENT
        prefs.pauseApp = pkg
        prefs.pauseWatching = true
        PauseWatchService.start(context)
    }

    /**
     * A watched pause can't carry on by itself (left the app without the USB permission, or Usage access was
     * switched off): from now on it's the usual 10 minutes, then contacts get a text.
     */
    fun toTimed(context: Context, prefs: Prefs, title: String) {
        prefs.pauseWatching = false
        val deadline = System.currentTimeMillis() + PAUSE_MS
        prefs.pauseDeadline = deadline
        scheduleDeadline(context, deadline)
        notify(context, title, "Turn monitoring back on by ${time(deadline)}, or your contacts get a text. Tap to turn it on.", ongoing = true)
    }

    private fun scheduleDeadline(context: Context, deadline: Long) {
        val alarm = context.getSystemService(AlarmManager::class.java)
        // Exact, so contacts hear at 10 minutes, not 15. Without exact alarms Android may run it minutes late.
        if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        } else {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, timeoutIntent(context))
        }
    }

    /**
     * Starts a pause: records it, sets the time limit and shows the reminder.
     * For a payment the caller then switches the service off. Returns the time monitoring should be back on by.
     */
    fun start(
        context: Context,
        prefs: Prefs,
        reason: String = REASON_PAYMENT,
        place: String = "",
        durationMs: Long = PAUSE_MS,
    ): Long {
        val now = System.currentTimeMillis()
        val deadline = now + durationMs
        prefs.pauseStartedAt = now
        prefs.pauseDeadline = deadline
        prefs.pauseReason = reason
        prefs.pausePlace = place
        prefs.pauseApp = ""
        prefs.pauseWatching = false
        scheduleDeadline(context, deadline)
        notify(
            context,
            if (reason == REASON_BACK) "You’re back at $place" else "Paused for a payment",
            "Turn monitoring back on by ${time(deadline)}, or your contacts get a text. Tap to turn it on.",
            ongoing = true,
        )
        return deadline
    }

    /** Monitoring is back on: log how long the pause lasted and tidy up. */
    fun end(context: Context, prefs: Prefs) {
        val minutes = ((System.currentTimeMillis() - prefs.pauseStartedAt) / 60_000L).coerceAtLeast(1)
        prefs.addLog(
            if (prefs.pauseReason == REASON_BACK) "Monitoring turned back on $minutes min after getting back to ${prefs.pausePlace}"
            else "Paused for ${what(context, prefs)} for $minutes min"
        )
        cancel(context, prefs)
    }

    /** Drops the pause without a log line (e.g. you left your places, so monitoring simply stays off). */
    fun cancel(context: Context, prefs: Prefs) {
        prefs.clearPause()
        PauseWatchService.stop(context)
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
            NotificationChannel(CHANNEL, "Turn monitoring back on", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminds you to turn monitoring back on after a payment, or when you’re back at your places"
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
        if (Places.isAway(prefs)) {
            // Left the places again: monitoring is meant to be off now. It comes back on at the next arrival.
            Pause.cancel(context, prefs)
            prefs.offWhileAway = true
            Places.updateNotification(context, prefs)
            return
        }
        val back = prefs.pauseReason == Pause.REASON_BACK
        val forWhat = Pause.what(context, prefs)
        val place = prefs.pausePlace
        val started = Pause.time(prefs.pauseStartedAt)
        prefs.clearPause()
        val name = prefs.ownerName.ifBlank { "Your contact" }
        val msg = if (back) {
            "⚠️ Keyword Guard: $name got back to $place at $started but hasn’t turned monitoring back on."
        } else {
            "⚠️ Keyword Guard: $name paused monitoring for ${if (forWhat == "a payment") forWhat else "a payment in $forWhat"} at $started and hasn’t turned it back on."
        }
        val log = if (back) "Back at $place at $started and monitoring not turned back on in ${Pause.PAUSE_MINUTES} min."
        else "Paused for $forWhat at $started and not turned back on in time."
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
                prefs.addLog("$log Alert ${result.summary()}")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
