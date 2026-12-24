package com.keywordguard.app

import android.content.Context
import java.text.DateFormat
import java.util.Date

/** All settings, stored privately on the phone (SharedPreferences). */
class Prefs(context: Context) {
    private val sp = context.applicationContext
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    var ownerName: String
        get() = sp.getString("owner_name", "") ?: ""
        set(v) = sp.edit().putString("owner_name", v.trim()).apply()

    /** One keyword or phrase per line. Lines starting with # are comments. */
    var keywordsText: String
        get() = sp.getString("keywords", "") ?: ""
        set(v) = sp.edit().putString("keywords", v).apply()

    var aiEnabled: Boolean
        get() = sp.getBoolean("ai_enabled", true)
        set(v) = sp.edit().putBoolean("ai_enabled", v).apply()

    /** What the owner wants to be held accountable for, in their own words. Sent to the AI. */
    var concern: String
        get() = sp.getString("concern", "") ?: ""
        set(v) = sp.edit().putString("concern", v.trim()).apply()

    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) = sp.edit().putString("api_key", v.trim()).apply()

    var model: String
        get() = sp.getString("model", DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
        set(v) = sp.edit().putString("model", v.trim()).apply()

    /** If the AI check can't run (no internet, bad key...), still send the alert. */
    var alertWhenAiFails: Boolean
        get() = sp.getBoolean("alert_when_ai_fails", true)
        set(v) = sp.edit().putBoolean("alert_when_ai_fails", v).apply()

    var telegramToken: String
        get() = sp.getString("telegram_token", "") ?: ""
        set(v) = sp.edit().putString("telegram_token", v.trim()).apply()

    /** One approved chat per line: "<chat id>  # <name>". */
    var telegramChatsText: String
        get() = sp.getString("telegram_chats", "") ?: ""
        set(v) = sp.edit().putString("telegram_chats", v).apply()

    /** One approved phone number per line, optionally followed by "# name". */
    var smsNumbersText: String
        get() = sp.getString("sms_numbers", "") ?: ""
        set(v) = sp.edit().putString("sms_numbers", v).apply()

    var includeTextInAlert: Boolean
        get() = sp.getBoolean("include_text", true)
        set(v) = sp.edit().putBoolean("include_text", v).apply()

    var cooldownMinutes: Int
        get() = sp.getInt("cooldown_minutes", 10)
        set(v) = sp.edit().putInt("cooldown_minutes", v.coerceIn(0, 24 * 60)).apply()

    /** Seconds to wait after typing stops before checking, so typos can be fixed first. */
    var typingPauseSeconds: Int
        get() = sp.getInt("typing_pause_seconds", DEFAULT_TYPING_PAUSE).coerceIn(MIN_TYPING_PAUSE, MAX_TYPING_PAUSE)
        set(v) = sp.edit().putInt("typing_pause_seconds", v.coerceIn(MIN_TYPING_PAUSE, MAX_TYPING_PAUSE)).apply()

    var tamperAlert: Boolean
        get() = sp.getBoolean("tamper_alert", true)
        set(v) = sp.edit().putBoolean("tamper_alert", v).apply()

    /** The owner's alert message, with {placeholders}. Blank means the default. */
    var alertTemplate: String
        get() = sp.getString("alert_template", null)?.takeIf { it.isNotBlank() } ?: AlertTemplate.DEFAULT
        set(v) = sp.edit().putString("alert_template", v).apply()

    // ---- settings PIN (stored as a salted hash) ----

    val hasPin: Boolean get() = pinHash.isNotEmpty()

    var pinHash: String
        get() = sp.getString("pin_hash", "") ?: ""
        private set(v) = sp.edit().putString("pin_hash", v).apply()

    private var pinSalt: String
        get() = sp.getString("pin_salt", "") ?: ""
        set(v) = sp.edit().putString("pin_salt", v).apply()

    fun setPin(pin: String) {
        val salt = PinHasher.newSalt()
        pinSalt = salt
        pinHash = PinHasher.hash(pin, salt)
        pinFailures = 0
        pinLockoutUntil = 0
    }

    fun clearPin() {
        sp.edit().remove("pin_hash").remove("pin_salt").remove("pin_failures").remove("pin_lockout_until").apply()
    }

    fun checkPin(pin: String): Boolean = PinHasher.verify(pin, pinSalt, pinHash)

    var pinFailures: Int
        get() = sp.getInt("pin_failures", 0)
        set(v) = sp.edit().putInt("pin_failures", v).apply()

    var pinLockoutUntil: Long
        get() = sp.getLong("pin_lockout_until", 0L)
        set(v) = sp.edit().putLong("pin_lockout_until", v).apply()

    /** Text contacts after every 3 wrong PIN tries. */
    var pinFailAlert: Boolean
        get() = sp.getBoolean("pin_fail_alert", true)
        set(v) = sp.edit().putBoolean("pin_fail_alert", v).apply()

    /** Text contacts when a keyword, contact or the PIN is removed. */
    var changeAlert: Boolean
        get() = sp.getBoolean("change_alert", true)
        set(v) = sp.edit().putBoolean("change_alert", v).apply()

    // ---- pause for payment ----

    var pauseStartedAt: Long
        get() = sp.getLong("pause_started_at", 0L)
        set(v) = sp.edit().putLong("pause_started_at", v).apply()

    /** When contacts get told that monitoring wasn't turned back on. 0 when not paused. */
    var pauseDeadline: Long
        get() = sp.getLong("pause_deadline", 0L)
        set(v) = sp.edit().putLong("pause_deadline", v).apply()

    /** Paused, waiting for monitoring to come back on: for a payment (timed or watched) or after getting back. */
    val isPaused: Boolean get() = pauseDeadline != 0L || pauseWatching

    /** Package of the payment app the pause is for; blank for a plain 10-minute pause. */
    var pauseApp: String
        get() = sp.getString("pause_app", "") ?: ""
        set(v) = sp.edit().putString("pause_app", v).apply()

    /** The pause has no deadline: it lasts while a payment app is on screen ([PauseWatchService]). */
    var pauseWatching: Boolean
        get() = sp.getBoolean("pause_watching", false)
        set(v) = sp.edit().putBoolean("pause_watching", v).apply()

    /** Package names of the owner's payment apps (GPay, IRCTC…), one per line. */
    var paymentAppsText: String
        get() = sp.getString("payment_apps", "") ?: ""
        set(v) = sp.edit().putString("payment_apps", v).apply()

    fun paymentApps(): List<String> = linesOf(paymentAppsText)

    /** Text contacts once if a pause for a payment app lasts longer than 30 minutes. */
    /** Pop up "Pause monitoring?" when one of the payment apps opens while monitoring is on. */
    var askToPause: Boolean
        get() = sp.getBoolean("ask_to_pause", false)
        set(v) = sp.edit().putBoolean("ask_to_pause", v).apply()

    var longPauseAlert: Boolean
        get() = sp.getBoolean("long_pause_alert", false)
        set(v) = sp.edit().putBoolean("long_pause_alert", v).apply()

    var longPauseAlerted: Boolean
        get() = sp.getBoolean("long_pause_alerted", false)
        set(v) = sp.edit().putBoolean("long_pause_alerted", v).apply()

    /** Why monitoring is waiting to be turned back on: [Pause.REASON_PAYMENT] or [Pause.REASON_BACK]. */
    var pauseReason: String
        get() = sp.getString("pause_reason", Pause.REASON_PAYMENT) ?: Pause.REASON_PAYMENT
        set(v) = sp.edit().putString("pause_reason", v).apply()

    /** For [Pause.REASON_BACK]: the place the owner got back to. */
    var pausePlace: String
        get() = sp.getString("pause_place", "") ?: ""
        set(v) = sp.edit().putString("pause_place", v).apply()

    fun clearPause() {
        sp.edit().remove("pause_app").remove("pause_watching").remove("long_pause_alerted").remove("pause_reason").remove("pause_place").remove("pause_started_at").remove("pause_deadline").apply()
    }

    /** Text contacts every time monitoring is paused for a payment, not only when it isn't turned back on. */
    var pauseAlertEach: Boolean
        get() = sp.getBoolean("pause_alert_each", false)
        set(v) = sp.edit().putBoolean("pause_alert_each", v).apply()

    // ---- places ----

    /** Watch only while at one of the places below; pause when away from all of them. */
    var placesOnly: Boolean
        get() = sp.getBoolean("places_only", false)
        set(v) = sp.edit().putBoolean("places_only", v).apply()

    /** One place per line, see [Place.toLine]. */
    var placesText: String
        get() = sp.getString("places", "") ?: ""
        set(v) = sp.edit().putString("places", v).apply()

    fun places(): List<Place> = linesOf(placesText).mapNotNull { Place.fromLine(it) }

    fun savePlaces(list: List<Place>) { placesText = list.joinToString("\n") { it.toLine() } }

    /** Ids of the places the phone is inside, as last reported by Android. */
    var insidePlaces: Set<String>
        get() = sp.getStringSet("inside_places", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("inside_places", v.toSet()).apply()

    /** Whether Android has said where the phone is since the geofences were last set up. */
    var placesKnown: Boolean
        get() = sp.getBoolean("places_known", false)
        set(v) = sp.edit().putBoolean("places_known", v).apply()

    /** Monitoring was switched off because the phone left every place; it goes back on when the phone is back. */
    var offWhileAway: Boolean
        get() = sp.getBoolean("off_while_away", false)
        set(v) = sp.edit().putBoolean("off_while_away", v).apply()

    /** Whether the log last said monitoring was on, so restarts by Android don't fill the log. */
    var loggedMonitoringOn: Boolean
        get() = sp.getBoolean("logged_monitoring_on", false)
        set(v) = sp.edit().putBoolean("logged_monitoring_on", v).apply()

    fun keywordList(): List<String> = linesOf(keywordsText)

    fun telegramChatIds(): List<String> = linesOf(telegramChatsText)
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }

    fun smsNumbers(): List<String> = linesOf(smsNumbersText)
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }

    /** Short activity log shown in the app (keyword, app and decision only — never the typed text). */
    @Synchronized
    fun addLog(line: String) {
        val old = logText().lines().filter { it.isNotBlank() }
        // The same thing twice in a row adds nothing; keep the first one.
        if (old.firstOrNull()?.substringAfter("  ", "") == line) return
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val lines = (listOf("$stamp  $line") + old).take(MAX_LOG)
        sp.edit().putString("log", lines.joinToString("\n")).apply()
    }

    fun logText(): String = sp.getString("log", "") ?: ""

    private fun linesOf(text: String) = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val DEFAULT_TYPING_PAUSE = 5
        const val MIN_TYPING_PAUSE = 2
        const val MAX_TYPING_PAUSE = 15
        private const val MAX_LOG = 40
    }
}
