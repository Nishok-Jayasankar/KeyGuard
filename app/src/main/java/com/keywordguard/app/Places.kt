package com.keywordguard.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import java.util.UUID

/** A familiar place, like home. Monitoring runs inside it. */
data class Place(val id: String, val name: String, val lat: Double, val lng: Double, val radius: Int) {
    fun toLine() = "$id|${name.replace('|', ' ')}|$lat|$lng|$radius"

    companion object {
        fun fromLine(line: String): Place? {
            val p = line.split('|')
            if (p.size != 5) return null
            return Place(
                p[0], p[1],
                p[2].toDoubleOrNull() ?: return null,
                p[3].toDoubleOrNull() ?: return null,
                p[4].toIntOrNull() ?: return null,
            )
        }

        fun new(name: String, lat: Double, lng: Double, radius: Int) =
            Place(UUID.randomUUID().toString().take(8), name.trim().ifBlank { "Place" }, lat, lng, radius)

        /** Reads "12.9716, 77.5946" (the way Google Maps copies a spot). */
        fun parseCoordinates(text: String): Pair<Double, Double>? {
            val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(text).map { it.value.toDouble() }.toList()
            if (nums.size != 2) return null
            val (lat, lng) = nums
            return if (lat in -90.0..90.0 && lng in -180.0..180.0) lat to lng else null
        }
    }
}

/**
 * "Only watch at my places": monitoring runs while the phone is inside one of the owner's places
 * and pauses outside all of them. Android's geofencing tells us when the phone crosses a boundary,
 * which costs very little battery.
 *
 * Fail-safe: whenever the phone can't tell where it is (location off, permission removed, just restarted),
 * monitoring keeps running. Only a confirmed "outside every place" pauses it.
 */
object Places {

    const val MIN_RADIUS = 100
    const val MAX_RADIUS = 1000
    const val DEFAULT_RADIUS = 200
    private const val TAG = "KeywordGuard"
    private const val CHANNEL = "places"
    private const val NOTIFICATION_ID = 8

    /** Set by the settings screen while it's open, so the status line updates the moment you arrive or leave. */
    var onChanged: (() -> Unit)? = null

    /** True only when the owner chose "only watch at my places" and the phone is confirmed outside all of them. */
    fun isAway(prefs: Prefs): Boolean {
        val ids = prefs.places().map { it.id }.toSet()
        return prefs.placesOnly && ids.isNotEmpty() && prefs.placesKnown && (prefs.insidePlaces intersect ids).isEmpty()
    }

    /**
     * Whether Keyword Guard may switch its own monitoring back on. Android only allows that with a permission
     * granted once over USB: adb shell pm grant com.keywordguard.app android.permission.WRITE_SECURE_SETTINGS
     */
    fun canTurnBackOn(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    const val GRANT_COMMAND = "adb shell pm grant com.keywordguard.app android.permission.WRITE_SECURE_SETTINGS"

    private val main = Handler(Looper.getMainLooper())

    /**
     * Switches monitoring off when the phone has left every place, and back on when it's back
     * (or when it can no longer tell where it is). [done] runs once any switching has been tried.
     */
    fun sync(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val service = KeywordMonitorService.instance
        if (isAway(prefs)) {
            if (prefs.isPaused) {
                // Off for a payment or waiting to be turned back on: now it's simply off while away.
                Pause.cancel(app, prefs)
                prefs.offWhileAway = true
            }
            if (service != null) {
                prefs.offWhileAway = true          // set first, so the service doesn't send a tamper alert
                service.disableSelf()
            }
            finish(app, prefs, done)
        } else if (prefs.offWhileAway && service == null) {
            if (canTurnBackOn(app)) turnBackOn(app, prefs, attempt = 1, done = done)
            else {
                askToTurnBackOn(app, prefs)
                finish(app, prefs, done)
            }
        } else {
            if (service != null) prefs.offWhileAway = false
            finish(app, prefs, done)
        }
    }

    private fun finish(app: Context, prefs: Prefs, done: () -> Unit) {
        updateNotification(app, prefs)
        onChanged?.invoke()
        done()
    }

    /** Adds Keyword Guard back to the enabled accessibility services. Tries twice, then asks the owner. */
    private fun turnBackOn(app: Context, prefs: Prefs, attempt: Int, done: () -> Unit) {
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
                KeywordMonitorService.instance != null || !prefs.offWhileAway -> finish(app, prefs, done)
                attempt < 2 && canTurnBackOn(app) -> turnBackOn(app, prefs, attempt + 1, done)
                else -> { askToTurnBackOn(app, prefs); finish(app, prefs, done) }
            }
        }, 4000)
    }

    /** Without the permission: remind the owner, and tell contacts if it stays off. */
    private fun askToTurnBackOn(app: Context, prefs: Prefs) {
        if (prefs.isPaused) return
        val here = prefs.places().filter { it.id in prefs.insidePlaces }.joinToString(", ") { it.name }
        Pause.start(app, prefs, Pause.REASON_BACK, here.ifBlank { "your places" })
    }

    fun hasForegroundPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Geofences need "Allow all the time". */
    fun hasPermission(context: Context) = hasForegroundPermission(context) &&
        (Build.VERSION.SDK_INT < 29 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    /** Where the phone is, in words, for the status line. Null when the feature is off. */
    fun describe(context: Context, prefs: Prefs): String? {
        if (!prefs.placesOnly) return null
        val places = prefs.places()
        return when {
            places.isEmpty() -> "Add a place, or Keyword Guard keeps watching everywhere."
            !hasPermission(context) -> "Location isn’t set to Allow all the time, so Keyword Guard watches everywhere."
            !prefs.placesKnown -> "Finding where you are. Watching until then."
            isAway(prefs) -> "Off: you’re away from your places."
            else -> "Watching at " + places.filter { it.id in prefs.insidePlaces }.joinToString(", ") { it.name } + "."
        }
    }

    /**
     * Replaces the phone's geofences with the current list. Called when places change, when monitoring starts,
     * after a restart and when location is switched back on. Until Android reports back, monitoring runs.
     */
    @SuppressLint("MissingPermission")
    fun register(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val client = LocationServices.getGeofencingClient(app)
        client.removeGeofences(pendingIntent(app))
        val places = prefs.places()
        if (!prefs.placesOnly || places.isEmpty() || !hasPermission(app)) {
            forget(app, prefs)
            return
        }
        // The last known state stays until Android reports again (right away, for each place).

        val fences = places.map {
            Geofence.Builder()
                .setRequestId(it.id)
                .setCircularRegion(it.lat, it.lng, it.radius.toFloat())
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                // Batching up to a minute is what keeps this cheap on battery.
                .setNotificationResponsiveness(60_000)
                .build()
        }
        val request = GeofencingRequest.Builder()
            // Report right away whether the phone is already inside or outside each place.
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_EXIT)
            .addGeofences(fences)
            .build()
        try {
            client.addGeofences(request, pendingIntent(app))
                .addOnFailureListener { Log.w(TAG, "Couldn't add geofences", it); forget(app, prefs) }
        } catch (e: SecurityException) {
            Log.w(TAG, "No location permission for geofences", e)
            forget(app, prefs)
        }
    }

    /** Can't tell where the phone is any more: count it as "not away", which turns monitoring back on. */
    private fun forget(app: Context, prefs: Prefs) {
        prefs.placesKnown = false
        prefs.insidePlaces = emptySet()
        sync(app)
    }

    /** Applies a report from Android: which places the phone just entered or left. */
    fun onEvent(context: Context, event: GeofencingEvent, done: () -> Unit = {}) {
        val prefs = Prefs(context)
        if (event.hasError()) {
            Log.w(TAG, "Geofence error ${GeofenceStatusCodes.getStatusCodeString(event.errorCode)}")
            // Usually location was switched off. Can't tell where we are, so keep watching.
            prefs.placesKnown = false
            prefs.insidePlaces = emptySet()
        } else {
            val ids = event.triggeringGeofences.orEmpty().map { it.requestId }.toSet()
            val known = prefs.places().map { it.id }.toSet()
            prefs.insidePlaces = when (event.geofenceTransition) {
                Geofence.GEOFENCE_TRANSITION_ENTER -> prefs.insidePlaces + ids
                Geofence.GEOFENCE_TRANSITION_EXIT -> prefs.insidePlaces - ids
                else -> prefs.insidePlaces
            } intersect known
            prefs.placesKnown = true
        }
        sync(context, done)
    }

    /** A quiet notification while monitoring is paused for being away, so it's never paused without you knowing. */
    fun updateNotification(context: Context, prefs: Prefs) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!isAway(prefs)) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Away from your places", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while monitoring is paused because you’re away from your places"
            }
        )
        val open = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield_off)
            .setContentTitle("Monitoring is off while you’re out")
            .setContentText(
                if (canTurnBackOn(context)) "It turns back on by itself when you’re back at one of your places."
                else "Turn it back on when you’re back at one of your places, or your contacts get a text."
            )
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 3, Intent(context, PlacesReceiver::class.java).setAction(ACTION_GEOFENCE),
        // Mutable: Google Play services adds the event details to it.
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
    )

    const val ACTION_GEOFENCE = "com.keywordguard.app.GEOFENCE"
}

/** Receives geofence reports, and re-adds the geofences after a restart or an app update (Android drops them). */
class PlacesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Places.ACTION_GEOFENCE -> GeofencingEvent.fromIntent(intent)?.let { event ->
                // Turning monitoring back on takes a few seconds; keep the app awake until then.
                val pending = goAsync()
                Places.onEvent(context, event) { pending.finish() }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Places.register(context)
        }
    }
}
