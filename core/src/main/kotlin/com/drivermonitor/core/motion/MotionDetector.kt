package com.drivermonitor.core.motion

import com.drivermonitor.core.model.CalibrationStatus
import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventSeverity
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.GnssSample
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.SourceHealth
import com.drivermonitor.core.model.SourceHealthSnapshot
import com.drivermonitor.core.model.SourceType
import kotlin.math.abs
import kotlin.math.sqrt

data class MotionConfig(
    val lpfAlpha: Float = 0.25f,
    val harshBrakingThresholdMps2: Float = -3.9f,     // ~ -0.4 g hypothesis
    val harshBrakingMinDurationMs: Long = 350L,
    val harshSwerveLatThresholdMps2: Float = 3.9f,    // ~ 0.4 g lateral hypothesis
    val harshSwerveYawRateRadS: Float = 0.45f,
    val harshSwerveMinDurationMs: Long = 250L,
    val unclassifiedThresholdMps2: Float = 4.5f,
    val impactPeakThresholdMps2: Float = 29.4f,       // ~ 3.0 g hypothesis (experimental)
    val maxVerticalRatioForBraking: Float = 1.2f,
    val cooldownMs: Long = 3_000L,
    val gnssStaleMs: Long = 5_000L,
    val maxImuGapMs: Long = 250L
)

data class MotionDetectorOutput(
    val events: List<DrivingEvent> = emptyList(),
    val imuHealthTransition: SourceHealthSnapshot? = null
)

/**
 * Pure-Kotlin motion detector with two parallel paths:
 * 1. Slow low-pass filtered path for harsh braking, harsh swerve (requires gyro), and unclassified abrupt motion.
 * 2. Fast minimally-filtered path for experimental possible-impact candidates.
 *
 * GNSS speed is optional context with staleness TTL; missing GNSS is never treated as zero speed.
 */
class MotionDetector(
    private val calibrator: OrientationCalibrator = OrientationCalibrator(),
    private val config: MotionConfig = MotionConfig()
) {
    private var lastSampleTsMs: Long? = null
    private var filteredX = 0f
    private var filteredY = 0f
    private var filteredZ = 0f
    private var brakingStartMs: Long? = null
    private var swerveStartMs: Long? = null
    private var lastEventByType = mutableMapOf<EventType, Long>()
    private var lastGnss: GnssSample? = null
    private var eventCounter = 0
    private var currentImuHealth = SourceHealth.STOPPED
    private var currentImuReason = "not_started"

    var totalSamples: Long = 0L
        private set
    var maxGapMs: Long = 0L
        private set
    var hasGyroscopeObserved: Boolean = false
        private set

    fun reset() {
        lastSampleTsMs = null
        filteredX = 0f
        filteredY = 0f
        filteredZ = 0f
        brakingStartMs = null
        swerveStartMs = null
        lastEventByType.clear()
        lastGnss = null
        eventCounter = 0
        currentImuHealth = SourceHealth.STOPPED
        currentImuReason = "reset"
        totalSamples = 0L
        maxGapMs = 0L
        hasGyroscopeObserved = false
    }

    fun onGnssSample(sample: GnssSample) {
        lastGnss = sample
    }

    fun onImuSample(sample: ImuSample): MotionDetectorOutput {
        totalSamples++
        val ts = sample.timestampMs
        if (sample.gyroX != null && sample.gyroY != null && sample.gyroZ != null) {
            hasGyroscopeObserved = true
        }

        val prevTs = lastSampleTsMs
        if (prevTs != null && ts > prevTs) {
            val gap = ts - prevTs
            if (gap > maxGapMs) maxGapMs = gap
            if (gap > config.maxImuGapMs) {
                brakingStartMs = null
                swerveStartMs = null
            }
        }
        lastSampleTsMs = ts

        val emitted = mutableListOf<DrivingEvent>()

        // Fast path: experimental possible impact (minimally filtered)
        val rawLinear = calibrator.toVehicleLinearAccel(sample)
        val planarMag = sqrt(rawLinear.x * rawLinear.x + rawLinear.y * rawLinear.y)
        val totalMag = rawLinear.norm()
        if ((planarMag >= config.impactPeakThresholdMps2 || sample.saturated) &&
            cooldownReady(EventType.POSSIBLE_IMPACT_EXPERIMENTAL, ts)
        ) {
            lastEventByType[EventType.POSSIBLE_IMPACT_EXPERIMENTAL] = ts
            eventCounter++
            emitted.add(
                DrivingEvent(
                    id = "mot_$eventCounter",
                    type = EventType.POSSIBLE_IMPACT_EXPERIMENTAL,
                    severity = EventSeverity.CRITICAL,
                    timestampMs = ts,
                    experimental = true,
                    details = buildContextDetails(ts, mapOf(
                        "planarMps2" to "%.2f".format(planarMag),
                        "totalMps2" to "%.2f".format(totalMag),
                        "saturated" to sample.saturated.toString(),
                        "calibration" to calibrator.state.status.name
                    ))
                )
            )
        }

        // Check orientation drift
        val calState = calibrator.checkDrift(sample)
        val healthTransition = when (calState.status) {
            CalibrationStatus.CALIBRATED -> updateImuHealth(SourceHealth.ACTIVE, ts, "calibrated")
            CalibrationStatus.UNCALIBRATED -> updateImuHealth(SourceHealth.DEGRADED, ts, "uncalibrated")
            CalibrationStatus.DOUBTFUL -> updateImuHealth(SourceHealth.DEGRADED, ts, calState.note)
        }

        // Slow path: low-pass filter
        val a = config.lpfAlpha
        filteredX = a * rawLinear.x + (1f - a) * filteredX
        filteredY = a * rawLinear.y + (1f - a) * filteredY
        filteredZ = a * rawLinear.z + (1f - a) * filteredZ

        if (calState.status != CalibrationStatus.CALIBRATED) {
            // Orientation doubtful or uncalibrated: abstain from specific braking/swerve labels,
            // only emit unclassified abrupt motion if strong planar transient occurs.
            brakingStartMs = null
            swerveStartMs = null
            val filtPlanar = sqrt(filteredX * filteredX + filteredY * filteredY)
            if (filtPlanar >= config.unclassifiedThresholdMps2 &&
                cooldownReady(EventType.UNCLASSIFIED_ABRUPT_MOTION, ts)
            ) {
                lastEventByType[EventType.UNCLASSIFIED_ABRUPT_MOTION] = ts
                eventCounter++
                emitted.add(
                    DrivingEvent(
                        id = "mot_$eventCounter",
                        type = EventType.UNCLASSIFIED_ABRUPT_MOTION,
                        severity = EventSeverity.WARNING,
                        timestampMs = ts,
                        details = buildContextDetails(ts, mapOf(
                            "planarMps2" to "%.2f".format(filtPlanar),
                            "reason" to calState.status.name
                        ))
                    )
                )
            }
            return MotionDetectorOutput(emitted, healthTransition)
        }

        // 1. Harsh braking: sustained negative longitudinal acceleration, not dominated by vertical bump
        val isVerticalBump = abs(filteredZ) > abs(filteredX) * config.maxVerticalRatioForBraking
        if (filteredX <= config.harshBrakingThresholdMps2 && !isVerticalBump) {
            if (brakingStartMs == null) brakingStartMs = ts
            val dur = ts - (brakingStartMs ?: ts)
            if (dur >= config.harshBrakingMinDurationMs && cooldownReady(EventType.HARSH_BRAKING, ts)) {
                lastEventByType[EventType.HARSH_BRAKING] = ts
                eventCounter++
                emitted.add(
                    DrivingEvent(
                        id = "mot_$eventCounter",
                        type = EventType.HARSH_BRAKING,
                        severity = EventSeverity.WARNING,
                        timestampMs = ts,
                        durationMs = dur,
                        details = buildContextDetails(ts, mapOf(
                            "longitudinalMps2" to "%.2f".format(filteredX),
                            "verticalMps2" to "%.2f".format(filteredZ)
                        ))
                    )
                )
            }
        } else {
            brakingStartMs = null
        }

        // 2. Harsh swerve: requires gyroscope yaw rate + lateral acceleration
        val yawRate = calibrator.toVehicleYawRate(sample)
        if (yawRate != null &&
            abs(filteredY) >= config.harshSwerveLatThresholdMps2 &&
            abs(yawRate) >= config.harshSwerveYawRateRadS
        ) {
            if (swerveStartMs == null) swerveStartMs = ts
            val dur = ts - (swerveStartMs ?: ts)
            if (dur >= config.harshSwerveMinDurationMs && cooldownReady(EventType.HARSH_SWERVE, ts)) {
                lastEventByType[EventType.HARSH_SWERVE] = ts
                eventCounter++
                emitted.add(
                    DrivingEvent(
                        id = "mot_$eventCounter",
                        type = EventType.HARSH_SWERVE,
                        severity = EventSeverity.WARNING,
                        timestampMs = ts,
                        durationMs = dur,
                        details = buildContextDetails(ts, mapOf(
                            "lateralMps2" to "%.2f".format(filteredY),
                            "yawRateRadS" to "%.2f".format(yawRate)
                        ))
                    )
                )
            }
        } else {
            swerveStartMs = null
            // Without gyroscope, abstain from HARSH_SWERVE and emit UNCLASSIFIED if lateral is strong
            if (yawRate == null &&
                abs(filteredY) >= config.unclassifiedThresholdMps2 &&
                cooldownReady(EventType.UNCLASSIFIED_ABRUPT_MOTION, ts)
            ) {
                lastEventByType[EventType.UNCLASSIFIED_ABRUPT_MOTION] = ts
                eventCounter++
                emitted.add(
                    DrivingEvent(
                        id = "mot_$eventCounter",
                        type = EventType.UNCLASSIFIED_ABRUPT_MOTION,
                        severity = EventSeverity.WARNING,
                        timestampMs = ts,
                        details = buildContextDetails(ts, mapOf(
                            "lateralMps2" to "%.2f".format(filteredY),
                            "reason" to "no_gyroscope"
                        ))
                    )
                )
            }
        }

        return MotionDetectorOutput(emitted, healthTransition)
    }

    private fun cooldownReady(type: EventType, ts: Long): Boolean {
        val prev = lastEventByType[type] ?: return true
        return (ts - prev) >= config.cooldownMs
    }

    private fun buildContextDetails(ts: Long, base: Map<String, String>): Map<String, String> {
        val gnss = lastGnss
        val gnssFresh = gnss != null && (ts - gnss.timestampMs) <= config.gnssStaleMs && gnss.speedMps != null
        return base + mapOf(
            "gnssSpeedMps" to if (gnssFresh) "%.2f".format(gnss!!.speedMps) else "unavailable"
        )
    }

    private fun updateImuHealth(newHealth: SourceHealth, ts: Long, reason: String): SourceHealthSnapshot? {
        if (newHealth != currentImuHealth || reason != currentImuReason) {
            currentImuHealth = newHealth
            currentImuReason = reason
            return SourceHealthSnapshot(SourceType.IMU, newHealth, ts, reason)
        }
        return null
    }
}
