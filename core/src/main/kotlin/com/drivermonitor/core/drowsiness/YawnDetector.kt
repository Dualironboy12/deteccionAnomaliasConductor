package com.drivermonitor.core.drowsiness

import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventSeverity
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.FaceObservation

data class YawnConfig(
    val yawnThresholdMs: Long = 1_500L,
    val maxSampleGapMs: Long = 450L,
    val cooldownMs: Long = 5_000L,
    val jawOpenThreshold: Float = 0.50f,
    val jawCloseThreshold: Float = 0.35f,
    val marOpenThreshold: Float = 0.50f,
    val marCloseThreshold: Float = 0.38f,
    val minFaceSizeRatio: Float = 0.08f
)

data class YawnDetectorOutput(
    val event: DrivingEvent? = null,
    val mouthOpenNow: Boolean = false,
    val continuousOpenMs: Long = 0L,
    val observableNow: Boolean = false
)

/**
 * Experimental sustained mouth-open detector used as a yawn proxy.
 * Short speech bursts stay below [YawnConfig.yawnThresholdMs].
 */
class YawnDetector(
    private val config: YawnConfig = YawnConfig()
) {
    private var lastValidObservationMs: Long? = null
    private var openStartMs: Long? = null
    private var mouthOpenState: Boolean = false
    private var lastAlertMs: Long? = null
    private var eventCounter: Int = 0

    fun reset() {
        lastValidObservationMs = null
        openStartMs = null
        mouthOpenState = false
        lastAlertMs = null
        eventCounter = 0
    }

    fun onObservation(obs: FaceObservation): YawnDetectorOutput {
        if (!isObservable(obs)) {
            openStartMs = null
            mouthOpenState = false
            return YawnDetectorOutput()
        }

        val gapSinceLastValid = lastValidObservationMs?.let { obs.timestampMs - it } ?: 0L
        if (gapSinceLastValid > config.maxSampleGapMs) {
            openStartMs = null
            mouthOpenState = false
        }
        lastValidObservationMs = obs.timestampMs

        val openNow = evaluateMouthOpen(obs, mouthOpenState)
        mouthOpenState = openNow
        if (!openNow) {
            openStartMs = null
            return YawnDetectorOutput(observableNow = true)
        }

        if (openStartMs == null) openStartMs = obs.timestampMs
        val openDuration = obs.timestampMs - (openStartMs ?: obs.timestampMs)
        val cooldownElapsed = lastAlertMs?.let { (obs.timestampMs - it) >= config.cooldownMs } ?: true
        val event = if (openDuration >= config.yawnThresholdMs && cooldownElapsed) {
            lastAlertMs = obs.timestampMs
            eventCounter++
            DrivingEvent(
                id = "yawn_$eventCounter",
                type = EventType.DROWSINESS_YAWN,
                severity = EventSeverity.WARNING,
                timestampMs = obs.timestampMs,
                durationMs = openDuration,
                experimental = true,
                details = buildMap {
                    put("openMs", openDuration.toString())
                    obs.jawOpenScore?.let { put("jawOpen", "%.2f".format(it)) }
                    obs.mouthAspectRatio?.let { put("mar", "%.2f".format(it)) }
                }
            )
        } else {
            null
        }

        return YawnDetectorOutput(
            event = event,
            mouthOpenNow = true,
            continuousOpenMs = openDuration,
            observableNow = true
        )
    }

    private fun isObservable(obs: FaceObservation): Boolean {
        if (!obs.faceDetected || !obs.inDriverZone) return false
        if (obs.faceSizeRatio != null && obs.faceSizeRatio < config.minFaceSizeRatio) return false
        return obs.jawOpenScore != null || obs.mouthAspectRatio != null
    }

    private fun evaluateMouthOpen(obs: FaceObservation, currentlyOpen: Boolean): Boolean {
        val jawOpen: Boolean? = obs.jawOpenScore?.let { score ->
            val threshold = if (currentlyOpen) config.jawCloseThreshold else config.jawOpenThreshold
            score >= threshold
        }
        val marOpen: Boolean? = obs.mouthAspectRatio?.let { mar ->
            val threshold = if (currentlyOpen) config.marCloseThreshold else config.marOpenThreshold
            mar >= threshold
        }
        return when {
            jawOpen != null && marOpen != null -> jawOpen && marOpen
            else -> jawOpen ?: marOpen ?: false
        }
    }
}
