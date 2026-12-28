package com.drivermonitor.core.model

enum class EventType {
    DROWSINESS_EYE_CLOSURE,
    DROWSINESS_YAWN,
    DROWSINESS_HEAD_NOD,
    HARSH_BRAKING,
    HARSH_SWERVE,
    UNCLASSIFIED_ABRUPT_MOTION,
    POSSIBLE_IMPACT_EXPERIMENTAL
}

enum class EventSeverity {
    INFO,
    WARNING,
    CRITICAL
}

enum class SourceType {
    CAMERA,
    IMU,
    GNSS
}

enum class SourceHealth {
    ACTIVE,
    DEGRADED,
    UNAVAILABLE,
    STOPPED
}

data class SourceHealthSnapshot(
    val source: SourceType,
    val health: SourceHealth,
    val timestampMs: Long,
    val reason: String = ""
)

data class DrivingEvent(
    val id: String,
    val type: EventType,
    val severity: EventSeverity,
    val timestampMs: Long,
    val durationMs: Long = 0L,
    val experimental: Boolean = false,
    val details: Map<String, String> = emptyMap()
)

/**
 * Derived facial observation from a single useful frame.
 * No raw pixels are stored or passed into the detector.
 */
data class FaceObservation(
    val timestampMs: Long,
    val faceDetected: Boolean,
    val leftBlinkScore: Float? = null,
    val rightBlinkScore: Float? = null,
    val leftEar: Float? = null,
    val rightEar: Float? = null,
    val headYawDeg: Float? = null,
    val headPitchDeg: Float? = null,
    val faceSizeRatio: Float? = null,
    val lumaMean: Float? = null,
    val inDriverZone: Boolean = true,
    val jawOpenScore: Float? = null,
    val mouthAspectRatio: Float? = null,
    val headRollDeg: Float? = null
) {
    val bothEyesObservable: Boolean
        get() = faceDetected &&
            inDriverZone &&
            ((leftBlinkScore != null && rightBlinkScore != null) || (leftEar != null && rightEar != null))
}

/**
 * Raw IMU sample in phone coordinate frame (m/s^2 for accel/gravity, rad/s for gyro).
 */
data class ImuSample(
    val timestampNs: Long,
    val accelX: Float,
    val accelY: Float,
    val accelZ: Float,
    val gyroX: Float? = null,
    val gyroY: Float? = null,
    val gyroZ: Float? = null,
    val gravityX: Float? = null,
    val gravityY: Float? = null,
    val gravityZ: Float? = null,
    val saturated: Boolean = false
) {
    val timestampMs: Long get() = timestampNs / 1_000_000L
}

/**
 * Optional GNSS speed sample (no route coordinates stored).
 */
data class GnssSample(
    val timestampMs: Long,
    val speedMps: Float?,
    val speedAccuracyMps: Float?,
    val fixAgeMs: Long
)

data class Vec3(val x: Float, val y: Float, val z: Float) {
    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z
    fun cross(other: Vec3): Vec3 = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x
    )
    fun norm(): Float = kotlin.math.sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val n = norm()
        return if (n > 1e-6f) Vec3(x / n, y / n, z / n) else Vec3(0f, 0f, 0f)
    }
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Float): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)
}

enum class CalibrationStatus {
    UNCALIBRATED,
    CALIBRATED,
    DOUBTFUL
}

data class CalibrationState(
    val status: CalibrationStatus = CalibrationStatus.UNCALIBRATED,
    val upAxis: Vec3 = Vec3(0f, 1f, 0f),
    val forwardAxis: Vec3 = Vec3(0f, 0f, -1f),
    val leftAxis: Vec3 = Vec3(-1f, 0f, 0f),
    val gravityMagnitude: Float = 9.81f,
    val calibratedAtMs: Long = 0L,
    val note: String = ""
)

data class ReferenceMark(
    val timestampMs: Long,
    val label: String,
    val note: String = ""
)

data class SessionManifest(
    val sessionId: String,
    val appVersion: String,
    val startedAtEpochMs: Long,
    val startedAtMonoMs: Long,
    val deviceModel: String,
    val androidVersion: String,
    val hasGyroscope: Boolean,
    val targetImuHz: Int,
    val useGpuDelegate: Boolean,
    val mountOrientation: String = "portrait_fixed_dashboard"
)

data class SessionSummary(
    val sessionId: String,
    val durationMs: Long,
    val eventCounts: Map<EventType, Int>,
    val observableEyeCoverageRatio: Float,
    val usefulFaceResultsPerSec: Float,
    val observedImuHz: Float,
    val maxFaceGapMs: Long,
    val maxImuGapMs: Long
)
