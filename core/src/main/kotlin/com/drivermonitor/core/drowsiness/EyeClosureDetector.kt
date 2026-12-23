package com.drivermonitor.core.drowsiness

import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventSeverity
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.FaceObservation
import com.drivermonitor.core.model.SourceHealth
import com.drivermonitor.core.model.SourceHealthSnapshot
import com.drivermonitor.core.model.SourceType
import kotlin.math.abs

enum class EyeSignalMode {
    BLENDSHAPE_PREFERRED,
    EAR_ONLY,
    COMBINED
}

data class EyeClosureConfig(
    val closureThresholdMs: Long = 1_500L,
    val maxSampleGapMs: Long = 450L,
    val degradedTimeoutMs: Long = 3_000L,
    val cooldownMs: Long = 4_000L,
    val blinkCloseThreshold: Float = 0.55f,
    val blinkOpenThreshold: Float = 0.40f,
    val earCloseThreshold: Float = 0.21f,
    val earOpenThreshold: Float = 0.25f,
    val maxAbsYawDeg: Float = 32f,
    val maxAbsPitchDeg: Float = 28f,
    val minLumaMean: Float = 28f,
    val minFaceSizeRatio: Float = 0.08f,
    val signalMode: EyeSignalMode = EyeSignalMode.COMBINED
)

data class EyeDetectorOutput(
    val event: DrivingEvent? = null,
    val healthTransition: SourceHealthSnapshot? = null,
    val eyesClosedNow: Boolean = false,
    val continuousClosureMs: Long = 0L,
    val observableNow: Boolean = false
)

/**
 * Pure-Kotlin bilateral sustained eye-closure detector.
 * Uses monotonic timestamps (never frame counts) and never accumulates closure across gaps or invalid frames.
 */
class EyeClosureDetector(
    private val config: EyeClosureConfig = EyeClosureConfig()
) {
    private var lastObservationMs: Long? = null
    private var lastValidObservationMs: Long? = null
    private var closureStartMs: Long? = null
    private var eyesClosedState: Boolean = false
    private var lastAlertMs: Long? = null
    private var currentHealth: SourceHealth = SourceHealth.STOPPED
    private var currentHealthReason: String = "not_started"
    private var invalidSinceMs: Long? = null
    private var eventCounter: Int = 0

    // Coverage stats
    var totalObservations: Long = 0L
        private set
    var validObservations: Long = 0L
        private set
    var maxGapMs: Long = 0L
        private set

    fun reset() {
        lastObservationMs = null
        lastValidObservationMs = null
        closureStartMs = null
        eyesClosedState = false
        lastAlertMs = null
        currentHealth = SourceHealth.STOPPED
        currentHealthReason = "reset"
        invalidSinceMs = null
        eventCounter = 0
        totalObservations = 0L
        validObservations = 0L
        maxGapMs = 0L
    }

    fun observableCoverageRatio(): Float {
        return if (totalObservations == 0L) 0f else validObservations.toFloat() / totalObservations.toFloat()
    }

    fun onObservation(obs: FaceObservation): EyeDetectorOutput {
        totalObservations++
        val prevTs = lastObservationMs
        if (prevTs != null && obs.timestampMs > prevTs) {
            val gap = obs.timestampMs - prevTs
            if (gap > maxGapMs) maxGapMs = gap
        }
        lastObservationMs = obs.timestampMs

        val invalidReason = validateQuality(obs)
        if (invalidReason != null) {
            // Never accumulate closure across invalid observations
            closureStartMs = null
            eyesClosedState = false
            if (invalidSinceMs == null) {
                invalidSinceMs = obs.timestampMs
            }
            val invalidDuration = obs.timestampMs - (invalidSinceMs ?: obs.timestampMs)
            val transition = if (invalidDuration >= config.degradedTimeoutMs) {
                updateHealth(SourceHealth.DEGRADED, obs.timestampMs, invalidReason)
            } else if (currentHealth == SourceHealth.STOPPED) {
                updateHealth(SourceHealth.DEGRADED, obs.timestampMs, invalidReason)
            } else {
                null
            }
            return EyeDetectorOutput(
                healthTransition = transition,
                eyesClosedNow = false,
                continuousClosureMs = 0L,
                observableNow = false
            )
        }

        // Valid observation
        validObservations++
        invalidSinceMs = null

        val gapSinceLastValid = lastValidObservationMs?.let { obs.timestampMs - it } ?: 0L
        if (gapSinceLastValid > config.maxSampleGapMs) {
            // Gap too large to verify continuity: reset closure window
            closureStartMs = null
            eyesClosedState = false
        }
        lastValidObservationMs = obs.timestampMs

        val transition = updateHealth(SourceHealth.ACTIVE, obs.timestampMs, "eyes_observable")

        val closedNow = evaluateBilateralClosure(obs, eyesClosedState)
        eyesClosedState = closedNow

        if (!closedNow) {
            closureStartMs = null
            return EyeDetectorOutput(
                healthTransition = transition,
                eyesClosedNow = false,
                continuousClosureMs = 0L,
                observableNow = true
            )
        }

        if (closureStartMs == null) {
            closureStartMs = obs.timestampMs
        }
        val closureDuration = obs.timestampMs - (closureStartMs ?: obs.timestampMs)

        val cooldownElapsed = lastAlertMs?.let { (obs.timestampMs - it) >= config.cooldownMs } ?: true
        val event = if (closureDuration >= config.closureThresholdMs && cooldownElapsed) {
            lastAlertMs = obs.timestampMs
            eventCounter++
            DrivingEvent(
                id = "eye_$eventCounter",
                type = EventType.DROWSINESS_EYE_CLOSURE,
                severity = EventSeverity.CRITICAL,
                timestampMs = obs.timestampMs,
                durationMs = closureDuration,
                experimental = false,
                details = buildMap {
                    put("closureMs", closureDuration.toString())
                    obs.leftBlinkScore?.let { put("leftBlink", "%.2f".format(it)) }
                    obs.rightBlinkScore?.let { put("rightBlink", "%.2f".format(it)) }
                    obs.leftEar?.let { put("leftEar", "%.3f".format(it)) }
                    obs.rightEar?.let { put("rightEar", "%.3f".format(it)) }
                }
            )
        } else {
            null
        }

        return EyeDetectorOutput(
            event = event,
            healthTransition = transition,
            eyesClosedNow = true,
            continuousClosureMs = closureDuration,
            observableNow = true
        )
    }

    private fun validateQuality(obs: FaceObservation): String? {
        if (obs.lumaMean != null && obs.lumaMean < config.minLumaMean) return "low_light"
        if (!obs.faceDetected) return "no_face"
        if (!obs.inDriverZone) return "outside_driver_zone"
        if (obs.faceSizeRatio != null && obs.faceSizeRatio < config.minFaceSizeRatio) return "face_too_small"
        if (obs.headYawDeg != null && abs(obs.headYawDeg) > config.maxAbsYawDeg) return "head_turned_yaw"
        if (obs.headPitchDeg != null && abs(obs.headPitchDeg) > config.maxAbsPitchDeg) return "head_tilted_pitch"
        if (!obs.bothEyesObservable) return "eyes_not_observable"
        return null
    }

    private fun evaluateBilateralClosure(obs: FaceObservation, currentlyClosed: Boolean): Boolean {
        val blinkClosed: Boolean? = if (obs.leftBlinkScore != null && obs.rightBlinkScore != null) {
            val threshold = if (currentlyClosed) config.blinkOpenThreshold else config.blinkCloseThreshold
            obs.leftBlinkScore >= threshold && obs.rightBlinkScore >= threshold
        } else null

        val earClosed: Boolean? = if (obs.leftEar != null && obs.rightEar != null) {
            val threshold = if (currentlyClosed) config.earOpenThreshold else config.earCloseThreshold
            obs.leftEar <= threshold && obs.rightEar <= threshold
        } else null

        return when (config.signalMode) {
            EyeSignalMode.BLENDSHAPE_PREFERRED -> blinkClosed ?: earClosed ?: false
            EyeSignalMode.EAR_ONLY -> earClosed ?: blinkClosed ?: false
            EyeSignalMode.COMBINED -> when {
                blinkClosed != null && earClosed != null -> blinkClosed && earClosed
                else -> blinkClosed ?: earClosed ?: false
            }
        }
    }

    private fun updateHealth(newHealth: SourceHealth, timestampMs: Long, reason: String): SourceHealthSnapshot? {
        if (newHealth != currentHealth || reason != currentHealthReason) {
            currentHealth = newHealth
            currentHealthReason = reason
            return SourceHealthSnapshot(SourceType.CAMERA, newHealth, timestampMs, reason)
        }
        return null
    }
}
