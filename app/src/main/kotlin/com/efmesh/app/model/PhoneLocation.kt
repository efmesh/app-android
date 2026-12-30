// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's own location, foreground only, from the platform LocationManager (no Google Play Services).
 * Used for the blue dot and, for radios without GPS, sent to the radio (PRODUCT flow 5).
 */
class PhoneLocation(private val context: Context) {
    private val lm get() = context.getSystemService(LocationManager::class.java)
    private val _fix = MutableStateFlow<Location?>(null)
    val fix: StateFlow<Location?> = _fix
    private val listener = LocationListener { _fix.value = it }
    private var running = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        val m = lm ?: return
        try {
            for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (!m.isProviderEnabled(prov)) continue
                m.getLastKnownLocation(prov)?.let { if (_fix.value == null) _fix.value = it }
                // Every 30 s or 10 m: enough for a festival map, light on battery.
                m.requestLocationUpdates(prov, 30_000L, 10f, listener, Looper.getMainLooper())
            }
            running = true
        } catch (_: SecurityException) { }
    }

    fun stop() { if (running) { lm?.removeUpdates(listener); running = false } }
}

/**
 * Which phone fixes go to the radio (spec/PROTOCOL.md section 6, PARITY-REVIEW B21/B22, the iPhone app's rule):
 * only to a radio whose own GPS isn't on, only precise fixes (accuracy known and under 100 m: an "approximate"
 * location or a network fix is never sent), and at most one per 30 s unless the phone moved 50 m.
 */
class PhoneFixGate(private val minGapMs: Long = 30_000L, private val minMoveM: Double = 50.0, private val maxAccuracyM: Float = 100f) {
    private var last: Triple<Double, Double, Long>? = null

    /** True = send this fix (and remember it as the last one sent). */
    fun take(lat: Double, lon: Double, accuracyM: Float?, timeMs: Long): Boolean {
        if (accuracyM == null || accuracyM < 0f || accuracyM >= maxAccuracyM) return false
        val l = last
        if (l != null && timeMs - l.third < minGapMs && metres(l.first, l.second, lat, lon) < minMoveM) return false
        last = Triple(lat, lon, timeMs)
        return true
    }

    companion object {
        /** The radio has no GPS of its own switched on (gps_mode not ENABLED): it takes the phone's position. */
        fun radioWantsPhoneFix(snap: com.efmesh.core.rules.Snapshot): Boolean =
            snap.position.gpsMode != org.meshtastic.proto.ConfigProtos.Config.PositionConfig.GpsMode.ENABLED

        fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0; val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
            val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
            val a = Math.sin(dp / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2).let { it * it }
            return 2 * r * Math.asin(Math.sqrt(a))
        }
    }
}
