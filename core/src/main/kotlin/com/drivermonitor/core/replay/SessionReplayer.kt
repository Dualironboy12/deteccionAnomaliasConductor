package com.drivermonitor.core.replay

import com.drivermonitor.core.drowsiness.EyeClosureConfig
import com.drivermonitor.core.drowsiness.EyeClosureDetector
import com.drivermonitor.core.drowsiness.HeadNodConfig
import com.drivermonitor.core.drowsiness.HeadNodDetector
import com.drivermonitor.core.drowsiness.YawnConfig
import com.drivermonitor.core.drowsiness.YawnDetector
import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.FaceObservation
import com.drivermonitor.core.model.GnssSample
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.SourceHealthSnapshot
import com.drivermonitor.core.motion.MotionConfig
import com.drivermonitor.core.motion.MotionDetector
import com.drivermonitor.core.motion.OrientationCalibrator

data class ReplayResult(
    val events: List<DrivingEvent>,
    val healthTransitions: List<SourceHealthSnapshot>,
    val observableEyeCoverageRatio: Float,
    val maxFaceGapMs: Long,
    val maxImuGapMs: Long
)

/**
 * Replays recorded face, IMU, and GNSS streams deterministically through the exact same
 * pure-Kotlin detectors used at runtime.
 */
object SessionReplayer {
    fun replay(
        faceObservations: List<FaceObservation>,
        imuSamples: List<ImuSample>,
        gnssSamples: List<GnssSample> = emptyList(),
        eyeConfig: EyeClosureConfig = EyeClosureConfig(),
        yawnConfig: YawnConfig = YawnConfig(),
        nodConfig: HeadNodConfig = HeadNodConfig(),
        motionConfig: MotionConfig = MotionConfig(),
        calibrationSampleCount: Int = 25
    ): ReplayResult {
        val eyeDetector = EyeClosureDetector(eyeConfig)
        val yawnDetector = YawnDetector(yawnConfig)
        val nodDetector = HeadNodDetector(nodConfig)
        val calibrator = OrientationCalibrator(minSamplesForCalibration = calibrationSampleCount)
        val motionDetector = MotionDetector(calibrator, motionConfig)

        val events = mutableListOf<DrivingEvent>()
        val health = mutableListOf<SourceHealthSnapshot>()

        // Replay face stream
        for (obs in faceObservations.sortedBy { it.timestampMs }) {
            val out = eyeDetector.onObservation(obs)
            out.healthTransition?.let { health.add(it) }
            out.event?.let { events.add(it) }
            yawnDetector.onObservation(obs).event?.let { events.add(it) }
            nodDetector.onObservation(obs).event?.let { events.add(it) }
        }

        // Replay IMU + GNSS in chronological order
        val sortedGnss = gnssSamples.sortedBy { it.timestampMs }
        var gnssIdx = 0
        val sortedImu = imuSamples.sortedBy { it.timestampNs }
        for ((idx, sample) in sortedImu.withIndex()) {
            while (gnssIdx < sortedGnss.size && sortedGnss[gnssIdx].timestampMs <= sample.timestampMs) {
                motionDetector.onGnssSample(sortedGnss[gnssIdx])
                gnssIdx++
            }
            if (idx < calibrationSampleCount) {
                calibrator.addCalibrationSample(sample)
            }
            val out = motionDetector.onImuSample(sample)
            out.imuHealthTransition?.let { health.add(it) }
            events.addAll(out.events)
        }

        return ReplayResult(
            events = events.sortedBy { it.timestampMs },
            healthTransitions = health.sortedBy { it.timestampMs },
            observableEyeCoverageRatio = eyeDetector.observableCoverageRatio(),
            maxFaceGapMs = eyeDetector.maxGapMs,
            maxImuGapMs = motionDetector.maxGapMs
        )
    }
}
