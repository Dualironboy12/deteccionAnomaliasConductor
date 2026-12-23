package com.drivermonitor.core.motion

import com.drivermonitor.core.model.CalibrationState
import com.drivermonitor.core.model.CalibrationStatus
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.Vec3
import kotlin.math.acos
import kotlin.math.min

/**
 * Estimates vehicle vertical axis from gravity at rest, derives a reproducible forward axis
 * for a fixed portrait dashboard mount (screen facing driver, phone back facing road),
 * and monitors persistent orientation drift.
 */
class OrientationCalibrator(
    private val minSamplesForCalibration: Int = 25,
    private val driftAngleDegThreshold: Float = 20f,
    private val driftPersistenceMs: Long = 3_000L
) {
    private val gravitySamples = mutableListOf<Vec3>()
    private var driftStartMs: Long? = null

    var state: CalibrationState = CalibrationState()
        private set

    fun reset() {
        gravitySamples.clear()
        driftStartMs = null
        state = CalibrationState()
    }

    /**
     * Feed samples while vehicle is stationary to calibrate vertical and vehicle axes.
     * Assumes portrait mount with screen facing the driver (phone -Z points roughly toward road/forward).
     */
    fun addCalibrationSample(sample: ImuSample): CalibrationState {
        val g = extractGravity(sample)
        gravitySamples.add(g)
        if (gravitySamples.size >= minSamplesForCalibration) {
            val avg = average(gravitySamples)
            val mag = avg.norm()
            if (mag in 7.5f..12.5f) {
                val up = avg.normalized()
                // Reference forward for screen-facing-driver mount is phone -Z projected onto horizontal plane
                val rawForward = Vec3(0f, 0f, -1f)
                val projForward = (rawForward - up * rawForward.dot(up)).normalized()
                val forward = if (projForward.norm() > 0.1f) {
                    projForward
                } else {
                    // Fallback if phone lies flat
                    val alt = Vec3(0f, 1f, 0f)
                    (alt - up * alt.dot(up)).normalized()
                }
                val left = up.cross(forward).normalized()
                state = CalibrationState(
                    status = CalibrationStatus.CALIBRATED,
                    upAxis = up,
                    forwardAxis = forward,
                    leftAxis = left,
                    gravityMagnitude = mag,
                    calibratedAtMs = sample.timestampMs,
                    note = "gravity_portrait_mount"
                )
            }
        }
        return state
    }

    /**
     * Checks whether gravity direction has shifted persistently (e.g., mount slipped).
     */
    fun checkDrift(sample: ImuSample): CalibrationState {
        if (state.status != CalibrationStatus.CALIBRATED) return state
        val g = extractGravity(sample)
        val norm = g.norm()
        // Only check drift when total acceleration is close to 1g (quasi-static)
        if (norm !in 8.5f..11.2f) {
            driftStartMs = null
            return state
        }
        val currentUp = g.normalized()
        val cosAngle = min(1f, kotlin.math.max(-1f, currentUp.dot(state.upAxis)))
        val angleDeg = Math.toDegrees(acos(cosAngle.toDouble())).toFloat()
        if (angleDeg > driftAngleDegThreshold) {
            if (driftStartMs == null) {
                driftStartMs = sample.timestampMs
            } else if (sample.timestampMs - (driftStartMs ?: sample.timestampMs) >= driftPersistenceMs) {
                state = state.copy(
                    status = CalibrationStatus.DOUBTFUL,
                    note = "persistent_tilt_${"%.1f".format(angleDeg)}deg"
                )
            }
        } else {
            driftStartMs = null
        }
        return state
    }

    /**
     * Projects linear acceleration (gravity removed) into vehicle frame:
     * x = forward (+accel, -braking), y = left (+left turn), z = up (+vertical bump).
     */
    fun toVehicleLinearAccel(sample: ImuSample): Vec3 {
        val raw = Vec3(sample.accelX, sample.accelY, sample.accelZ)
        val gravity = if (sample.gravityX != null && sample.gravityY != null && sample.gravityZ != null) {
            Vec3(sample.gravityX, sample.gravityY, sample.gravityZ)
        } else {
            state.upAxis * state.gravityMagnitude
        }
        val linear = raw - gravity
        return Vec3(
            x = linear.dot(state.forwardAxis),
            y = linear.dot(state.leftAxis),
            z = linear.dot(state.upAxis)
        )
    }

    /**
     * Projects gyroscope angular rate onto vehicle vertical (yaw) axis in rad/s.
     */
    fun toVehicleYawRate(sample: ImuSample): Float? {
        if (sample.gyroX == null || sample.gyroY == null || sample.gyroZ == null) return null
        val gyro = Vec3(sample.gyroX, sample.gyroY, sample.gyroZ)
        return gyro.dot(state.upAxis)
    }

    private fun extractGravity(sample: ImuSample): Vec3 {
        return if (sample.gravityX != null && sample.gravityY != null && sample.gravityZ != null) {
            Vec3(sample.gravityX, sample.gravityY, sample.gravityZ)
        } else {
            Vec3(sample.accelX, sample.accelY, sample.accelZ)
        }
    }

    private fun average(list: List<Vec3>): Vec3 {
        var sx = 0f
        var sy = 0f
        var sz = 0f
        for (v in list) {
            sx += v.x
            sy += v.y
            sz += v.z
        }
        val n = list.size.toFloat()
        return Vec3(sx / n, sy / n, sz / n)
    }
}
