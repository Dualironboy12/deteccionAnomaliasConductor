package com.drivermonitor.mvp.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.drivermonitor.core.model.GnssSample

/**
 * Native Android LocationManager (GPS_PROVIDER) source with zero Google Play Services dependency.
 * Reads speed, speed accuracy, and monotonic age only; does not persist route coordinates.
 */
class GnssSource(private val context: Context) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var listener: LocationListener? = null

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    fun start(
        onSample: (GnssSample) -> Unit,
        onStatus: (available: Boolean, reason: String) -> Unit
    ) {
        stop()
        if (!hasLocationPermission()) {
            onStatus(false, "permission_denied")
            return
        }
        if (!locationManager.allProviders.contains(LocationManager.GPS_PROVIDER) ||
            !locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        ) {
            onStatus(false, "gps_provider_disabled")
            return
        }

        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val nowMonoMs = SystemClock.elapsedRealtime()
                val fixMonoMs = location.elapsedRealtimeNanos / 1_000_000L
                val ageMs = (nowMonoMs - fixMonoMs).coerceAtLeast(0L)
                val speed = if (location.hasSpeed()) location.speed else null
                val speedAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
                    location.speedAccuracyMetersPerSecond
                } else null
                onStatus(true, "gnss_fix")
                onSample(
                    GnssSample(
                        timestampMs = nowMonoMs,
                        speedMps = speed,
                        speedAccuracyMps = speedAcc,
                        fixAgeMs = ageMs
                    )
                )
            }

            override fun onProviderDisabled(provider: String) {
                onStatus(false, "gps_provider_disabled")
            }

            override fun onProviderEnabled(provider: String) {
                onStatus(true, "gps_provider_enabled")
            }
        }
        listener = l
        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1_000L,
                0f,
                l,
                Looper.getMainLooper()
            )
            onStatus(true, "waiting_fix")
        } catch (e: SecurityException) {
            onStatus(false, "security_exception")
        } catch (e: IllegalArgumentException) {
            onStatus(false, "provider_unavailable")
        }
    }

    fun stop() {
        listener?.let {
            try {
                locationManager.removeUpdates(it)
            } catch (_: Exception) {
            }
        }
        listener = null
    }
}
