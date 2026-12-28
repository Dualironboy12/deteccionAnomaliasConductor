package com.drivermonitor.core

import com.drivermonitor.core.drowsiness.EyeClosureConfig
import com.drivermonitor.core.drowsiness.EyeClosureDetector
import com.drivermonitor.core.drowsiness.HeadNodDetector
import com.drivermonitor.core.drowsiness.YawnDetector
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.FaceObservation
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.SourceHealth
import com.drivermonitor.core.motion.MotionDetector
import com.drivermonitor.core.motion.OrientationCalibrator
import com.drivermonitor.core.replay.SessionBundleCodec
import com.drivermonitor.core.replay.SessionReplayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorsAndReplayTest {

    @Test
    fun eyeClosureTriggersAfterSustainedBilateralClosure() {
        val detector = EyeClosureDetector(EyeClosureConfig(closureThresholdMs = 1_500L))
        var triggered = false
        for (t in 0L..1_600L step 100L) {
            val out = detector.onObservation(
                FaceObservation(
                    timestampMs = t,
                    faceDetected = true,
                    leftBlinkScore = 0.85f,
                    rightBlinkScore = 0.82f,
                    leftEar = 0.14f,
                    rightEar = 0.15f,
                    lumaMean = 90f
                )
            )
            if (out.event?.type == EventType.DROWSINESS_EYE_CLOSURE) {
                triggered = true
                assertTrue(out.event!!.durationMs >= 1_500L)
            }
        }
        assertTrue("Expected drowsiness alert after 1.5s continuous closure", triggered)
    }

    @Test
    fun eyeClosureResetsAcrossSampleGapAndLowLight() {
        val detector = EyeClosureDetector(EyeClosureConfig(closureThresholdMs = 1_500L, maxSampleGapMs = 400L))
        // 1 second closed
        for (t in 0L..1_000L step 100L) {
            assertNull(
                detector.onObservation(
                    FaceObservation(t, true, 0.9f, 0.9f, 0.12f, 0.12f, lumaMean = 80f)
                ).event
            )
        }
        // Gap of 600ms (> maxSampleGapMs): must reset closure window
        val afterGap = detector.onObservation(
            FaceObservation(1_600L, true, 0.9f, 0.9f, 0.12f, 0.12f, lumaMean = 80f)
        )
        assertNull("Should not trigger across a 600ms gap", afterGap.event)
        assertEquals(0L, afterGap.continuousClosureMs)

        // Persistent low light transitions health to DEGRADED without firing drowsiness alert
        var sawDegraded = false
        for (t in 2_000L..5_500L step 500L) {
            val out = detector.onObservation(FaceObservation(t, false, lumaMean = 10f))
            assertNull(out.event)
            if (out.healthTransition?.health == SourceHealth.DEGRADED) {
                sawDegraded = true
            }
        }
        assertTrue("Expected DEGRADED health transition on persistent low light", sawDegraded)
    }

    @Test
    fun eyeClosureStillFiresWhenHeadPoseIsPresent() {
        val detector = EyeClosureDetector(EyeClosureConfig(closureThresholdMs = 1_500L))
        var triggered = false
        for (t in 0L..1_600L step 100L) {
            val out = detector.onObservation(
                FaceObservation(
                    timestampMs = t,
                    faceDetected = true,
                    leftBlinkScore = 0.85f,
                    rightBlinkScore = 0.82f,
                    leftEar = 0.14f,
                    rightEar = 0.15f,
                    headYawDeg = 40f,
                    headPitchDeg = -35f,
                    faceSizeRatio = 0.2f
                )
            )
            if (out.event?.type == EventType.DROWSINESS_EYE_CLOSURE) triggered = true
        }
        assertTrue("Pose fields must not silence the 1.5s eye-closure alert", triggered)
    }

    @Test
    fun yawnTriggersAfterSustainedMouthOpenAndIgnoresShortSpeech() {
        val detector = YawnDetector()
        var yawned = false
        for (t in 0L..1_600L step 100L) {
            val out = detector.onObservation(openMouth(t))
            if (out.event?.type == EventType.DROWSINESS_YAWN) {
                yawned = true
                assertTrue(out.event!!.experimental)
            }
        }
        assertTrue("Expected experimental yawn after sustained mouth open", yawned)

        val speech = YawnDetector()
        for (t in 0L..400L step 100L) {
            assertNull(speech.onObservation(openMouth(t)).event)
        }
        val afterClose = speech.onObservation(
            FaceObservation(500L, true, faceSizeRatio = 0.2f, jawOpenScore = 0.1f, mouthAspectRatio = 0.15f)
        )
        assertNull("Short speech burst must not count as a yawn", afterClose.event)
        assertEquals(0L, afterClose.continuousOpenMs)
    }

    @Test
    fun yawnResetsAcrossSampleGap() {
        val detector = YawnDetector()
        for (t in 0L..800L step 100L) {
            assertNull(detector.onObservation(openMouth(t)).event)
        }
        val afterGap = detector.onObservation(openMouth(1_400L))
        assertNull("Should not trigger a yawn across a gap", afterGap.event)
        assertEquals(0L, afterGap.continuousOpenMs)
    }

    @Test
    fun headNodTriggersAfterSustainedPitchDropAndResetsOnGap() {
        val detector = HeadNodDetector()
        for (t in 0L..900L step 100L) {
            detector.onObservation(lookingForward(t))
        }
        var nodded = false
        for (t in 1_000L..2_000L step 100L) {
            val out = detector.onObservation(lookingDown(t))
            if (out.event?.type == EventType.DROWSINESS_HEAD_NOD) {
                nodded = true
                assertTrue(out.event!!.experimental)
            }
        }
        assertTrue("Expected experimental head nod after sustained pitch drop", nodded)

        val gapped = HeadNodDetector()
        for (t in 0L..900L step 100L) {
            gapped.onObservation(lookingForward(t))
        }
        for (t in 1_000L..1_400L step 100L) {
            assertNull(gapped.onObservation(lookingDown(t)).event)
        }
        val afterGap = gapped.onObservation(lookingDown(2_000L))
        assertNull("Should not trigger a nod across a gap", afterGap.event)
        assertEquals(0L, afterGap.continuousNodMs)
    }

    @Test
    fun faceCodecKeepsLegacyRowsAndNewYawnNodColumns() {
        val legacy = SessionBundleCodec.decodeFaceRow("100,true,0.1,0.1,0.3,0.3,,,0.2,,true")
        assertNotNull(legacy)
        assertEquals(null, legacy!!.jawOpenScore)

        val current = FaceObservation(
            timestampMs = 200L,
            faceDetected = true,
            faceSizeRatio = 0.2f,
            jawOpenScore = 0.7f,
            mouthAspectRatio = 0.6f,
            headPitchDeg = -12f,
            headRollDeg = 3f
        )
        val decoded = SessionBundleCodec.decodeFaceRow(SessionBundleCodec.encodeFaceRow(current))
        assertNotNull(decoded)
        assertEquals(0.7f, decoded!!.jawOpenScore)
        assertEquals(0.6f, decoded.mouthAspectRatio)
        assertEquals(-12f, decoded.headPitchDeg)
        assertEquals(3f, decoded.headRollDeg)
    }

    private fun openMouth(t: Long) = FaceObservation(
        timestampMs = t,
        faceDetected = true,
        faceSizeRatio = 0.2f,
        jawOpenScore = 0.82f,
        mouthAspectRatio = 0.70f
    )

    private fun lookingForward(t: Long) = FaceObservation(
        timestampMs = t,
        faceDetected = true,
        faceSizeRatio = 0.2f,
        headPitchDeg = 0f
    )

    private fun lookingDown(t: Long) = FaceObservation(
        timestampMs = t,
        faceDetected = true,
        faceSizeRatio = 0.2f,
        headPitchDeg = -22f
    )

    @Test
    fun motionDetectsHarshBrakingAndAbstainsFromSwerveWithoutGyro() {
        val calibrator = OrientationCalibrator(minSamplesForCalibration = 10)
        val detector = MotionDetector(calibrator)

        // Calibrate stationary portrait mount (gravity along +Y = 9.81)
        for (i in 0 until 10) {
            val s = ImuSample(i * 20_000_000L, 0f, 9.81f, 0f, 0f, 0f, 0f, 0f, 9.81f, 0f)
            calibrator.addCalibrationSample(s)
            detector.onImuSample(s)
        }

        // Sustained harsh braking: forward is -Z, so negative forward accel = +Z in phone frame
        var brakingDetected = false
        for (i in 10..40) {
            val s = ImuSample(i * 20_000_000L, 0f, 9.81f, 6.0f, 0f, 0f, 0f, 0f, 9.81f, 0f)
            val out = detector.onImuSample(s)
            if (out.events.any { it.type == EventType.HARSH_BRAKING }) {
                brakingDetected = true
            }
        }
        assertTrue("Expected HARSH_BRAKING event", brakingDetected)

        // Strong lateral acceleration WITHOUT gyroscope -> must NOT emit HARSH_SWERVE
        var swerveDetected = false
        var unclassifiedDetected = false
        for (i in 200..230) {
            val s = ImuSample(i * 20_000_000L, 6.5f, 9.81f, 0f, null, null, null, 0f, 9.81f, 0f)
            val out = detector.onImuSample(s)
            if (out.events.any { it.type == EventType.HARSH_SWERVE }) swerveDetected = true
            if (out.events.any { it.type == EventType.UNCLASSIFIED_ABRUPT_MOTION }) unclassifiedDetected = true
        }
        assertTrue("Must abstain from HARSH_SWERVE without gyro", !swerveDetected)
        assertTrue("Should emit UNCLASSIFIED_ABRUPT_MOTION without gyro", unclassifiedDetected)
    }

    @Test
    fun codecRoundTripAndDeterministicReplay() {
        val imu = (0 until 30).map { i ->
            val zAccel = if (i == 25) 35.0f else 0f // experimental impact spike
            ImuSample(i * 20_000_000L, 0f, 9.81f, zAccel, 0f, 0f, 0f, 0f, 9.81f, 0f)
        }
        val encoded = imu.map { SessionBundleCodec.encodeImuRow(it) }
        val decoded = encoded.mapNotNull { SessionBundleCodec.decodeImuRow(it) }
        assertEquals(imu.size, decoded.size)

        val replay = SessionReplayer.replay(
            faceObservations = emptyList(),
            imuSamples = decoded,
            calibrationSampleCount = 10
        )
        val impact = replay.events.firstOrNull { it.type == EventType.POSSIBLE_IMPACT_EXPERIMENTAL }
        assertNotNull("Expected experimental impact candidate on 35 m/s^2 spike", impact)
        assertTrue(impact!!.experimental)
    }
}
