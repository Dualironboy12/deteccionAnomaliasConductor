package com.drivermonitor.core.drowsiness

import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventSeverity
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.FaceObservation
import kotlin.math.abs

data class HeadNodConfig(
    val sustainedNodMs: Long = 900L,
    val minCycleDropMs: Long = 250L,
    val maxCycleMs: Long = 1_800L,
    val maxSampleGapMs: Long = 450L,
    val cooldownMs: Long = 4_000L,
    val nodDropDeg: Float = 18f,
    val recoverBandDeg: Float = 8f,
    val baselineAlpha: Float = 0.08f,
    val baselineSeedSamples: Int = 8,
    val minFaceSizeRatio: Float = 0.08f
)

data class HeadNodDetectorOutput(
    val event: DrivingEvent? = null,
    val noddingNow: Boolean = false,
    val continuousNodMs: Long = 0L,
    val pitchDropDeg: Float = 0f,
    val baselinePitchDeg: Float? = null,
    val observableNow: Boolean = false
)

/**
 * Experimental head-nod detector.
 * Uses pitch relative to a slowly adapting forward-looking baseline.
 * Abstains when MediaPipe pose is missing.
 */
class HeadNodDetector(
    private val config: HeadNodConfig = HeadNodConfig()
) {
    private var lastValidObservationMs: Long? = null
    private var baselinePitchDeg: Float? = null
    private var seedCount: Int = 0
    private var dropStartMs: Long? = null
    private var peakDropDeg: Float = 0f
    private var lastAlertMs: Long? = null
    private var eventCounter: Int = 0

    fun reset() {
        lastValidObservationMs = null
        baselinePitchDeg = null
        seedCount = 0
        dropStartMs = null
        peakDropDeg = 0f
        lastAlertMs = null
        eventCounter = 0
    }

    fun onObservation(obs: FaceObservation): HeadNodDetectorOutput {
        val pitch = obs.headPitchDeg
        if (!isObservable(obs) || pitch == null) {
            dropStartMs = null
            peakDropDeg = 0f
            return HeadNodDetectorOutput(baselinePitchDeg = baselinePitchDeg)
        }

        val gapSinceLastValid = lastValidObservationMs?.let { obs.timestampMs - it } ?: 0L
        if (gapSinceLastValid > config.maxSampleGapMs) {
            dropStartMs = null
            peakDropDeg = 0f
        }
        lastValidObservationMs = obs.timestampMs

        val baseline = updateBaseline(pitch)
        val drop = baseline - pitch
        val noddingNow = drop >= config.nodDropDeg

        if (!noddingNow) {
            val cycleEvent = maybeEmitCycle(obs, drop)
            dropStartMs = null
            peakDropDeg = 0f
            return HeadNodDetectorOutput(
                event = cycleEvent,
                noddingNow = false,
                continuousNodMs = 0L,
                pitchDropDeg = drop,
                baselinePitchDeg = baseline,
                observableNow = true
            )
        }

        if (dropStartMs == null) dropStartMs = obs.timestampMs
        if (drop > peakDropDeg) peakDropDeg = drop
        val nodDuration = obs.timestampMs - (dropStartMs ?: obs.timestampMs)
        val event = if (nodDuration >= config.sustainedNodMs) {
            emitEvent(obs, nodDuration, drop, "sustained")
        } else {
            null
        }

        return HeadNodDetectorOutput(
            event = event,
            noddingNow = true,
            continuousNodMs = nodDuration,
            pitchDropDeg = drop,
            baselinePitchDeg = baseline,
            observableNow = true
        )
    }

    private fun isObservable(obs: FaceObservation): Boolean {
        if (!obs.faceDetected || !obs.inDriverZone) return false
        if (obs.faceSizeRatio != null && obs.faceSizeRatio < config.minFaceSizeRatio) return false
        return true
    }

    private fun updateBaseline(pitch: Float): Float {
        val current = baselinePitchDeg
        if (current == null || seedCount < config.baselineSeedSamples) {
            val next = if (current == null) pitch else current + (pitch - current) * 0.35f
            baselinePitchDeg = next
            seedCount++
            return next
        }
        if (abs(pitch - current) < config.recoverBandDeg) {
            baselinePitchDeg = current + (pitch - current) * config.baselineAlpha
        }
        return baselinePitchDeg ?: pitch
    }

    private fun maybeEmitCycle(obs: FaceObservation, drop: Float): DrivingEvent? {
        val start = dropStartMs ?: return null
        val heldMs = obs.timestampMs - start
        if (drop >= config.recoverBandDeg) return null
        if (peakDropDeg < config.nodDropDeg) return null
        if (heldMs < config.minCycleDropMs || heldMs > config.maxCycleMs) return null
        return emitEvent(obs, heldMs, peakDropDeg, "cycle")
    }

    private fun emitEvent(
        obs: FaceObservation,
        durationMs: Long,
        dropDeg: Float,
        pattern: String
    ): DrivingEvent? {
        val cooldownElapsed = lastAlertMs?.let { (obs.timestampMs - it) >= config.cooldownMs } ?: true
        if (!cooldownElapsed) return null
        lastAlertMs = obs.timestampMs
        eventCounter++
        return DrivingEvent(
            id = "nod_$eventCounter",
            type = EventType.DROWSINESS_HEAD_NOD,
            severity = EventSeverity.WARNING,
            timestampMs = obs.timestampMs,
            durationMs = durationMs,
            experimental = true,
            details = mapOf(
                "pattern" to pattern,
                "dropDeg" to "%.1f".format(dropDeg),
                "pitchDeg" to "%.1f".format(obs.headPitchDeg ?: 0f),
                "baselineDeg" to "%.1f".format(baselinePitchDeg ?: 0f)
            )
        )
    }
}
