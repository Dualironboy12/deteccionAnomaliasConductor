package com.drivermonitor.mvp.session

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.drivermonitor.core.drowsiness.EyeClosureDetector
import com.drivermonitor.core.drowsiness.HeadNodDetector
import com.drivermonitor.core.drowsiness.YawnDetector
import com.drivermonitor.core.model.CalibrationStatus
import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventType
import com.drivermonitor.core.model.ReferenceMark
import com.drivermonitor.core.model.SessionManifest
import com.drivermonitor.core.model.SessionSummary
import com.drivermonitor.core.model.SourceHealth
import com.drivermonitor.core.model.SourceHealthSnapshot
import com.drivermonitor.core.model.SourceType
import com.drivermonitor.core.motion.MotionDetector
import com.drivermonitor.core.motion.OrientationCalibrator
import com.drivermonitor.mvp.BuildConfig
import com.drivermonitor.mvp.alerts.CabinAlertManager
import com.drivermonitor.mvp.sensors.FaceVisionSource
import com.drivermonitor.mvp.sensors.GnssSource
import com.drivermonitor.mvp.sensors.ImuInventory
import com.drivermonitor.mvp.sensors.ImuSource
import com.drivermonitor.mvp.storage.SessionRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SessionUiState(
    val running: Boolean = false,
    val sessionId: String? = null,
    val cameraHealth: SourceHealth = SourceHealth.STOPPED,
    val cameraReason: String = "sin iniciar",
    val imuHealth: SourceHealth = SourceHealth.STOPPED,
    val imuReason: String = "sin iniciar",
    val gnssHealth: SourceHealth = SourceHealth.STOPPED,
    val gnssReason: String = "sin iniciar",
    val calibrationStatus: CalibrationStatus = CalibrationStatus.UNCALIBRATED,
    val usefulFaceFps: Float = 0f,
    val observedImuHz: Float = 0f,
    val lastSpeedMps: Float? = null,
    val thermalStatus: String = "N/A",
    val batteryPercent: Int = -1,
    val recentEvents: List<DrivingEvent> = emptyList(),
    val activeBannerEvent: DrivingEvent? = null,
    val recorderError: String? = null,
    val recordingEnabled: Boolean = true,
    val useGpuDelegate: Boolean = false,
    val targetImuHz: Int = 50,
    val debugSoundAllEvents: Boolean = true,
    val lastSummary: SessionSummary? = null,
    val savedSessions: List<String> = emptyList(),
    val imuInventory: ImuInventory? = null,
    val faceDetected: Boolean = false,
    val observableNow: Boolean = false,
    val eyesClosedNow: Boolean = false,
    val continuousClosureMs: Long = 0L,
    val leftBlinkScore: Float? = null,
    val rightBlinkScore: Float? = null,
    val leftEar: Float? = null,
    val rightEar: Float? = null,
    val faceSizeRatio: Float? = null,
    val inDriverZone: Boolean = false,
    val jawOpenScore: Float? = null,
    val mouthAspectRatio: Float? = null,
    val headPitchDeg: Float? = null,
    val mouthOpenNow: Boolean = false,
    val continuousYawnMs: Long = 0L,
    val noddingNow: Boolean = false,
    val continuousNodMs: Long = 0L,
    val pitchDropDeg: Float = 0f
)

class MonitoringSessionController(private val context: Context) {
    private val imuSource = ImuSource(context)
    private val gnssSource = GnssSource(context)
    private val faceSource = FaceVisionSource(context)
    private val alertManager = CabinAlertManager(context)
    private val recorder = SessionRecorder(context)

    private val eyeDetector = EyeClosureDetector()
    private val yawnDetector = YawnDetector()
    private val nodDetector = HeadNodDetector()
    private val calibrator = OrientationCalibrator()
    private val motionDetector = MotionDetector(calibrator)

    private val _state = MutableStateFlow(
        SessionUiState(
            savedSessions = recorder.listSessionIds(),
            imuInventory = imuSource.inventory(),
            thermalStatus = readThermalStatus(),
            batteryPercent = readBatteryPercent()
        )
    )
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private var sessionStartMonoMs = 0L
    private var eventCounts = mutableMapOf<EventType, Int>()
    private var calibrationRemaining = 25

    fun setRecordingEnabled(enabled: Boolean) {
        _state.update { it.copy(recordingEnabled = enabled) }
    }

    fun setUseGpuDelegate(enabled: Boolean) {
        _state.update { it.copy(useGpuDelegate = enabled) }
    }

    fun setTargetImuHz(hz: Int) {
        _state.update { it.copy(targetImuHz = hz) }
    }

    fun setDebugSoundAllEvents(enabled: Boolean) {
        alertManager.debugSoundForAllEvents = enabled
        _state.update { it.copy(debugSoundAllEvents = enabled) }
    }

    fun playTestAlert() {
        alertManager.playTestAlert()
    }

    fun attachPreview(previewView: PreviewView?) {
        faceSource.attachPreview(previewView)
    }

    fun requestRecalibration() {
        calibrator.reset()
        calibrationRemaining = 25
        _state.update { it.copy(calibrationStatus = CalibrationStatus.UNCALIBRATED) }
    }

    fun addReferenceMark(label: String, note: String = "") {
        val mark = ReferenceMark(SystemClock.elapsedRealtime(), label, note)
        recorder.recordMark(mark)
    }

    fun startSession(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView?,
        hasCameraPermission: Boolean
    ) {
        stopSession(reason = "restart")
        val nowEpoch = System.currentTimeMillis()
        val nowMono = SystemClock.elapsedRealtime()
        sessionStartMonoMs = nowMono
        eventCounts.clear()
        eyeDetector.reset()
        yawnDetector.reset()
        nodDetector.reset()
        calibrator.reset()
        motionDetector.reset()
        calibrationRemaining = 25

        val sessionId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowEpoch))
        val cur = _state.value
        val inv = imuSource.inventory()
        val manifest = SessionManifest(
            sessionId = sessionId,
            appVersion = BuildConfig.VERSION_NAME,
            startedAtEpochMs = nowEpoch,
            startedAtMonoMs = nowMono,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            hasGyroscope = inv.hasGyroscope,
            targetImuHz = cur.targetImuHz,
            useGpuDelegate = cur.useGpuDelegate
        )
        recorder.startSession(manifest, enabled = cur.recordingEnabled)

        _state.update {
            it.copy(
                running = true,
                sessionId = sessionId,
                recentEvents = emptyList(),
                activeBannerEvent = null,
                recorderError = recorder.lastWriteError,
                calibrationStatus = CalibrationStatus.UNCALIBRATED,
                thermalStatus = readThermalStatus(),
                batteryPercent = readBatteryPercent()
            )
        }

        // 1. Independent IMU branch
        imuSource.start(
            targetHz = cur.targetImuHz,
            onSample = { sample ->
                recorder.recordImu(sample)
                if (calibrationRemaining > 0) {
                    val cal = calibrator.addCalibrationSample(sample)
                    calibrationRemaining--
                    if (cal.status == CalibrationStatus.CALIBRATED) {
                        _state.update { it.copy(calibrationStatus = cal.status) }
                    }
                }
                val out = motionDetector.onImuSample(sample)
                out.imuHealthTransition?.let { onHealthTransition(it) }
                out.events.forEach { onDrivingEvent(it) }
                if (motionDetector.totalSamples % 25L == 0L) {
                    _state.update {
                        it.copy(
                            observedImuHz = imuSource.observedHz(),
                            calibrationStatus = calibrator.state.status,
                            recorderError = recorder.lastWriteError,
                            thermalStatus = readThermalStatus(),
                            batteryPercent = readBatteryPercent()
                        )
                    }
                }
            },
            onUnavailable = { reason ->
                onHealthTransition(SourceHealthSnapshot(SourceType.IMU, SourceHealth.UNAVAILABLE, SystemClock.elapsedRealtime(), reason))
            }
        )

        // 2. Independent optional GNSS branch (no Google Play Services)
        gnssSource.start(
            onSample = { sample ->
                recorder.recordGnss(sample)
                motionDetector.onGnssSample(sample)
                _state.update { it.copy(lastSpeedMps = sample.speedMps) }
            },
            onStatus = { available, reason ->
                val h = if (available) SourceHealth.ACTIVE else SourceHealth.DEGRADED
                onHealthTransition(SourceHealthSnapshot(SourceType.GNSS, h, SystemClock.elapsedRealtime(), reason))
            }
        )

        // 3. Independent Camera + FaceLandmarker branch
        if (hasCameraPermission) {
            faceSource.start(
                lifecycleOwner = lifecycleOwner,
                previewView = previewView,
                useGpuDelegate = cur.useGpuDelegate,
                onObservation = { obs ->
                    recorder.recordFace(obs)
                    val out = eyeDetector.onObservation(obs)
                    val yawnOut = yawnDetector.onObservation(obs)
                    val nodOut = nodDetector.onObservation(obs)
                    out.healthTransition?.let { onHealthTransition(it) }
                    out.event?.let { onDrivingEvent(it) }
                    yawnOut.event?.let { onDrivingEvent(it) }
                    nodOut.event?.let { onDrivingEvent(it) }
                    _state.update {
                        it.copy(
                            usefulFaceFps = faceSource.usefulResultsPerSec(),
                            recorderError = recorder.lastWriteError,
                            faceDetected = obs.faceDetected,
                            observableNow = out.observableNow,
                            eyesClosedNow = out.eyesClosedNow,
                            continuousClosureMs = out.continuousClosureMs,
                            leftBlinkScore = obs.leftBlinkScore,
                            rightBlinkScore = obs.rightBlinkScore,
                            leftEar = obs.leftEar,
                            rightEar = obs.rightEar,
                            faceSizeRatio = obs.faceSizeRatio,
                            inDriverZone = obs.inDriverZone,
                            jawOpenScore = obs.jawOpenScore,
                            mouthAspectRatio = obs.mouthAspectRatio,
                            headPitchDeg = obs.headPitchDeg,
                            mouthOpenNow = yawnOut.mouthOpenNow,
                            continuousYawnMs = yawnOut.continuousOpenMs,
                            noddingNow = nodOut.noddingNow,
                            continuousNodMs = nodOut.continuousNodMs,
                            pitchDropDeg = nodOut.pitchDropDeg
                        )
                    }
                },
                onError = { err ->
                    onHealthTransition(SourceHealthSnapshot(SourceType.CAMERA, SourceHealth.UNAVAILABLE, SystemClock.elapsedRealtime(), err))
                }
            )
        } else {
            onHealthTransition(SourceHealthSnapshot(SourceType.CAMERA, SourceHealth.UNAVAILABLE, nowMono, "camera_permission_denied"))
        }
    }

    fun stopSession(reason: String = "manual_stop") {
        if (!_state.value.running && reason == "manual_stop") return
        faceSource.stop()
        imuSource.stop()
        gnssSource.stop()

        val finishedId = recorder.stopSession() ?: _state.value.sessionId
        val durationMs = if (sessionStartMonoMs > 0L) {
            (SystemClock.elapsedRealtime() - sessionStartMonoMs).coerceAtLeast(0L)
        } else 0L

        val summary = if (finishedId != null && _state.value.running) {
            SessionSummary(
                sessionId = finishedId,
                durationMs = durationMs,
                eventCounts = eventCounts.toMap(),
                observableEyeCoverageRatio = eyeDetector.observableCoverageRatio(),
                usefulFaceResultsPerSec = faceSource.usefulResultsPerSec(),
                observedImuHz = imuSource.observedHz(),
                maxFaceGapMs = eyeDetector.maxGapMs,
                maxImuGapMs = motionDetector.maxGapMs
            )
        } else _state.value.lastSummary

        _state.update {
            it.copy(
                running = false,
                cameraHealth = SourceHealth.STOPPED,
                cameraReason = reason,
                imuHealth = SourceHealth.STOPPED,
                imuReason = reason,
                gnssHealth = SourceHealth.STOPPED,
                gnssReason = reason,
                lastSummary = summary,
                savedSessions = recorder.listSessionIds()
            )
        }
    }

    fun exportSessionZip(sessionId: String, uri: Uri): Result<Unit> =
        recorder.exportSessionZip(sessionId, uri)

    fun deleteSession(sessionId: String) {
        recorder.deleteSession(sessionId)
        _state.update { it.copy(savedSessions = recorder.listSessionIds()) }
    }

    fun release() {
        stopSession("activity_destroyed")
        alertManager.release()
    }

    private fun onDrivingEvent(event: DrivingEvent) {
        eventCounts[event.type] = (eventCounts[event.type] ?: 0) + 1
        recorder.recordEvent(event)
        alertManager.onEvent(event)
        _state.update {
            it.copy(
                activeBannerEvent = event,
                recentEvents = (listOf(event) + it.recentEvents).take(25)
            )
        }
    }

    private fun onHealthTransition(snapshot: SourceHealthSnapshot) {
        recorder.recordHealth(snapshot)
        _state.update {
            when (snapshot.source) {
                SourceType.CAMERA -> it.copy(cameraHealth = snapshot.health, cameraReason = snapshot.reason)
                SourceType.IMU -> it.copy(imuHealth = snapshot.health, imuReason = snapshot.reason)
                SourceType.GNSS -> it.copy(gnssHealth = snapshot.health, gnssReason = snapshot.reason)
            }
        }
    }

    private fun readThermalStatus(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "N/A"
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "NORMAL"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGERO"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERADO"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERO"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRÍTICO"
            else -> "ALTO"
        }
    }

    private fun readBatteryPercent(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }
}
