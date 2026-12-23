package com.keywordguard.app

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * Watches text typed, pasted or selected in any app (via Android's Accessibility API),
 * looks for the owner's keywords, asks the AI whether a hit is a real concern,
 * and alerts the approved contacts.
 *
 * Nothing typed is stored: text is checked in memory and dropped.
 */
class KeywordMonitorService : AccessibilityService() {

    private data class Pending(val appPackage: String, val text: String, val how: String)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs

    private var matcher = KeywordMatcher(emptyList())
    private var matcherSource: String? = null

    /** Latest text containing a keyword, per text field, waiting for typing to pause. */
    private val pending = HashMap<String, Pending>()
    private val flushers = HashMap<String, Runnable>()

    /** "package|keyword" -> time of the last alert, so one search doesn't send ten alerts. */
    private val lastAlert = HashMap<String, Long>()

    private var clipboard: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { checkClipboard() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        instance = this
        when {
            prefs.isPaused -> Pause.end(this, prefs)        // back on after a payment, or after getting back
            prefs.offWhileAway -> {}                        // switched itself back on at one of your places
            !prefs.loggedMonitoringOn -> prefs.addLog("Monitoring turned on")
        }
        prefs.offWhileAway = false
        // Android also restarts the service by itself now and then; that isn't worth a log line.
        prefs.loggedMonitoringOn = true
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.addPrimaryClipChangedListener(clipListener)
        if (prefs.placesOnly) Places.register(this)
        // Android drops geofences when location is switched off, so set them up again when it's back.
        registerReceiver(locationSwitch, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
    }

    private val locationSwitch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val on = getSystemService(LocationManager::class.java).isLocationEnabled
            if (prefs.placesOnly && on != locationWasOn) Places.register(this@KeywordMonitorService)
            locationWasOn = on
        }
    }
    private var locationWasOn = true

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return          // never react to our own settings screen
        if (event.isPassword) return            // never look at password fields
        if (Places.isAway(prefs)) return        // "only watch at my places", and away from all of them

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            onAppOpened(pkg)
            return
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                // Fires on every keystroke and on paste; event.text holds the field's full text.
                // An emptied box (message sent) may report its grey placeholder instead, so check for that.
                val text = event.text.joinToString("")
                val showingHint = event.source?.isShowingHintText == true ||
                    (event.addedCount == 0 && event.removedCount > 0 && event.removedCount >= (event.beforeText?.length ?: Int.MAX_VALUE))
                onText(fieldKey(event), pkg, if (showingHint) "" else text, "typed or pasted")
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> {
                // Fires when you select text (e.g. to copy it). Only real selections, not cursor moves.
                val from = minOf(event.fromIndex, event.toIndex)
                val to = maxOf(event.fromIndex, event.toIndex)
                val full = event.text.joinToString("")
                if (from in 0 until to && to <= full.length) {
                    onText(fieldKey(event) + "#selection", pkg, full.substring(from, to), "selected (possibly copied)")
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                // Some apps (Chrome's address bar, for one) never send text-changed events.
                // They do report screen changes, so read the text box being typed in instead.
                scheduleFocusCheck()
            }
        }
    }

    private var focusCheckQueued = false

    /** Reads the focused text box at most every [FOCUS_CHECK_MS], however many screen changes arrive. */
    private fun scheduleFocusCheck() {
        if (focusCheckQueued) return
        focusCheckQueued = true
        main.postDelayed({
            focusCheckQueued = false
            checkFocusedField()
        }, FOCUS_CHECK_MS)
    }

    private fun checkFocusedField() {
        val node = try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (e: RuntimeException) {
            null
        } ?: return
        val pkg = node.packageName?.toString() ?: return
        if (pkg == packageName || node.isPassword || !node.isEditable) return
        // A grey placeholder like "Search or type URL" means the box is empty.
        val text = if (node.isShowingHintText) "" else node.text?.toString() ?: return
        // Same key as text-changed events for this box, so both routes share one pending alert.
        onText("$pkg|${node.windowId}|${node.className}", pkg, text, "typed or pasted")
    }

    // ---- "Pause monitoring?" pop-up over payment apps ------------------------------------------

    /** The payment app we last asked about. Not asked again until you've been in another app. */
    private var askedFor: String? = null
    private var askView: View? = null

    /**
     * A new screen came up. Opening one of your payment apps while monitoring is on (this service
     * only runs then) pops up "Pause monitoring?", so you don't have to start from Keyword Guard.
     */
    private fun onAppOpened(pkg: String) {
        if (pkg in PauseWatchService.NEUTRAL || pkg == keyboardPackage()) return
        if (pkg !in prefs.paymentApps()) {
            askedFor = null
            hideAsk()
            return
        }
        if (!prefs.askToPause || prefs.isPaused || pkg == askedFor) return
        askedFor = pkg
        showAsk(pkg)
    }

    private fun keyboardPackage(): String? =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    private fun showAsk(pkg: String) {
        hideAsk()
        val label = Pause.appLabel(this, pkg)
        val usage = PauseWatchService.hasUsageAccess(this)
        val view = LayoutInflater.from(ContextThemeWrapper(this, R.style.Theme_KeywordGuard))
            .inflate(R.layout.overlay_pause, null)
        view.findViewById<ImageView>(R.id.askIcon).setImageDrawable(
            runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
        )
        view.findViewById<TextView>(R.id.askTitle).text = "Pause monitoring for $label?"
        view.findViewById<TextView>(R.id.askText).text =
            if (usage) "Monitoring stays off while you’re in your payment apps, with no time limit, and comes back on when you leave."
            else "Monitoring stays off for ${Pause.JUST_PAUSE_MINUTES} minutes. Turn on Usage access in Keyword Guard to pause until you leave instead."
        view.findViewById<View>(R.id.askPause).setOnClickListener { pauseFor(pkg, usage) }
        view.findViewById<View>(R.id.askNotNow).setOnClickListener { hideAsk() }
        view.findViewById<View>(R.id.askScrim).setOnClickListener { hideAsk() }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching {
            getSystemService(WindowManager::class.java).addView(view, params)
            askView = view
        }.onFailure { Log.w(TAG, "Couldn't show the pause pop-up", it) }
    }

    private fun hideAsk() {
        val view = askView ?: return
        askView = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    /** Same as picking [pkg] under Pause for payment, except you're already in it. */
    private fun pauseFor(pkg: String, usage: Boolean) {
        hideAsk()
        if (usage) {
            Pause.startWatched(this, prefs, pkg)
        } else {
            val deadline = Pause.start(this, prefs, durationMs = Pause.JUST_PAUSE_MS)
            prefs.pauseApp = pkg
            Toast.makeText(this, "Paused. Turn monitoring back on by ${Pause.time(deadline)}.", Toast.LENGTH_LONG).show()
        }
        disableSelf()
    }

    override fun onInterrupt() {}

    /** Called when the owner turns the service off in Accessibility settings. */
    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        if (::prefs.isInitialized) {
            // Switched off by Places.sync because you left all your places: expected, nothing to report.
            if (prefs.offWhileAway) return super.onUnbind(intent)
            prefs.loggedMonitoringOn = false
            if (prefs.isPaused) {
                // Turned off on purpose for a payment. Pause.kt handles the reminder and the time limit.
                if (prefs.pauseAlertEach) {
                    val name = prefs.ownerName.ifBlank { "Your contact" }
                    val msg = "⏸ Keyword Guard: $name paused monitoring for ${Pause.what(this, prefs)} at ${now()}. " +
                        if (prefs.pauseWatching) "It comes back on when they leave the app."
                        else "It should be back on within ${(prefs.pauseDeadline - prefs.pauseStartedAt + 59_999) / 60_000} minutes."
                    val t = Thread { runCatching { AlertSender.sendAll(this, prefs, msg) } }
                    t.start()
                    runCatching { t.join(4000) }
                }
                return super.onUnbind(intent)
            }
            prefs.addLog("Monitoring turned off")
            if (prefs.tamperAlert) {
                val name = prefs.ownerName.ifBlank { "Your contact" }
                val msg = "⚠️ Keyword Guard: $name turned off keyword monitoring on their phone at ${now()}."
                // Best effort: give the alert a few seconds to go out before Android stops the app.
                val t = Thread { runCatching { AlertSender.sendAll(this, prefs, msg) } }
                t.start()
                runCatching { t.join(4000) }
            }
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        hideAsk()
        if (instance === this) instance = null
        clipboard?.removePrimaryClipChangedListener(clipListener)
        runCatching { unregisterReceiver(locationSwitch) }
        main.removeCallbacksAndMessages(null)
        worker.shutdown()
        super.onDestroy()
    }

    // ---- matching ---------------------------------------------------------------------------

    private fun currentMatcher(): KeywordMatcher {
        val source = prefs.keywordsText
        if (source != matcherSource) {
            matcher = KeywordMatcher(prefs.keywordList())
            matcherSource = source
        }
        return matcher
    }

    private fun fieldKey(e: AccessibilityEvent) = "${e.packageName}|${e.windowId}|${e.className}"

    /**
     * Remember the latest version of a field's text that contains a keyword, and check it once
     * typing pauses (Settings: "Check after I stop typing"). Waiting lets typos be fixed and lets
     * the AI see the whole sentence, not just the first word.
     *
     * - Edited so the keyword is gone before the wait ends: nothing is sent. It was a correction.
     * - Box cleared (message sent, search submitted, or everything deleted): check right away,
     *   using the last version that had the keyword.
     */
    private fun onText(key: String, pkg: String, rawText: String, how: String) {
        val m = currentMatcher()
        if (m.isEmpty) return
        val text = if (rawText.length > MAX_TEXT) rawText.takeLast(MAX_TEXT) else rawText

        if (m.find(text).isNotEmpty()) {
            pending[key] = Pending(pkg, text, how)
        } else if (text.isNotBlank() && pending.remove(key) != null) {
            flushers.remove(key)?.let { main.removeCallbacks(it) }
            return
        }
        if (!pending.containsKey(key)) return

        flushers[key]?.let { main.removeCallbacks(it) }
        if (text.isBlank()) {
            flush(key)
        } else {
            val r = Runnable { flush(key) }
            flushers[key] = r
            main.postDelayed(r, prefs.typingPauseSeconds * 1000L)
        }
    }

    private fun flush(key: String) {
        flushers.remove(key)
        val p = pending.remove(key) ?: return
        if (Places.isAway(prefs)) return
        val m = currentMatcher()
        val hits = m.find(p.text)
        if (hits.isEmpty()) return

        val cooldownMs = prefs.cooldownMinutes * 60_000L
        val nowMs = System.currentTimeMillis()
        val fresh = hits.filter { h ->
            val last = lastAlert["${p.appPackage}|${h.keyword}"] ?: 0L
            nowMs - last >= cooldownMs
        }
        if (fresh.isEmpty()) return
        fresh.forEach { lastAlert["${p.appPackage}|${it.keyword}"] = nowMs }

        val snippet = m.snippet(p.text, fresh.first())
        val appName = appLabel(p.appPackage)
        worker.execute { handleHit(appName, p.how, fresh.map { it.keyword }, snippet) }
    }

    private fun checkClipboard() {
        // Android 10+ only lets the focused app or keyboard read the clipboard, so this usually
        // returns nothing. Pasted text is still caught by TYPE_VIEW_TEXT_CHANGED above.
        val text = try {
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (e: SecurityException) {
            null
        } ?: return
        onText("clipboard", "clipboard", text, "copied")
        flushers["clipboard"]?.let { main.removeCallbacks(it) }
        flush("clipboard")
    }

    // ---- AI check + alert (worker thread) ----------------------------------------------------

    private fun handleHit(appName: String, how: String, keywords: List<String>, snippet: String) {
        val kwList = keywords.joinToString(", ")
        var reason = ""

        if (prefs.aiEnabled && prefs.apiKey.isNotBlank()) {
            val v = AiChecker.check(prefs.apiKey, prefs.model, prefs.concern, appName, how, keywords, snippet)
            when {
                v.ok && !v.alert -> {
                    prefs.addLog("Skipped “$kwList” in $appName. AI: ${v.reason}")
                    return
                }
                v.ok -> reason = v.reason
                prefs.alertWhenAiFails -> reason = "Couldn’t check (${v.reason}), so this alert was sent anyway."
                else -> {
                    prefs.addLog("Didn’t alert about “$kwList” in $appName because the AI check failed: ${v.reason}")
                    return
                }
            }
        }

        val msg = AlertTemplate.render(
            prefs.alertTemplate,
            mapOf(
                "name" to prefs.ownerName.ifBlank { "Your contact" },
                "keyword" to kwList,
                "app" to appName,
                "how" to how,
                "time" to now(),
                "reason" to reason,
                "text" to if (prefs.includeTextInAlert) snippet else "",
            ),
        )

        val result = AlertSender.sendAll(this, prefs, msg)
        prefs.addLog("Alert about “$kwList” in $appName ${result.summary()}")
    }

    private fun appLabel(pkg: String): String {
        if (pkg == "clipboard") return "Clipboard"
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION") packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            Log.w(TAG, "No label for $pkg", e)
            pkg
        }
    }

    private fun now(): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())

    companion object {
        /** The running service, so the app can switch it off for a payment pause. */
        @Volatile
        var instance: KeywordMonitorService? = null
            private set

        private const val TAG = "KeywordGuard"
        private const val FOCUS_CHECK_MS = 500L
        private const val MAX_TEXT = 5000
    }
}
