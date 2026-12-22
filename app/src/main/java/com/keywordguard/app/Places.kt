package com.keywordguard.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
    fun isAway(prefs: Prefs): Boolean =
        prefs.placesOnly && prefs.places().isNotEmpty() && prefs.placesKnown && prefs.insidePlaces.isEmpty()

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
            prefs.insidePlaces.isEmpty() -> "Paused: you’re away from your places."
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
        prefs.placesKnown = false
        prefs.insidePlaces = emptySet()
        updateNotification(app, prefs)
        client.removeGeofences(pendingIntent(app))
        val places = prefs.places()
        if (!prefs.placesOnly || places.isEmpty() || !hasPermission(app)) return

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
                .addOnFailureListener { Log.w(TAG, "Couldn't add geofences", it) }
        } catch (e: SecurityException) {
            Log.w(TAG, "No location permission for geofences", e)
        }
    }

    /** Applies a report from Android: which places the phone just entered or left. */
    fun onEvent(context: Context, event: GeofencingEvent) {
        val prefs = Prefs(context)
        val wasAway = isAway(prefs)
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
        if (wasAway != isAway(prefs)) updateNotification(context, prefs)
        onChanged?.invoke()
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
            .setContentTitle("Paused while you’re out")
            .setContentText("Keyword Guard starts watching again when you’re back at one of your places.")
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
            Places.ACTION_GEOFENCE -> GeofencingEvent.fromIntent(intent)?.let { Places.onEvent(context, it) }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Places.register(context)
        }
    }
}
