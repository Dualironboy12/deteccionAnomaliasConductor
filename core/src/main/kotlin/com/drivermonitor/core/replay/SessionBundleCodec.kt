package com.drivermonitor.core.replay

import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.FaceObservation
import com.drivermonitor.core.model.GnssSample
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.ReferenceMark
import com.drivermonitor.core.model.SessionManifest
import com.drivermonitor.core.model.SourceHealthSnapshot

/**
 * Simple, dependency-free CSV/JSON serializer for reproducible pilot logs.
 * Designed so future iOS capture can emit the exact same schema for offline replay.
 */
object SessionBundleCodec {
    const val IMU_CSV_HEADER = "timestamp_ns,ax,ay,az,gx,gy,gz,grav_x,grav_y,grav_z,saturated"
    const val FACE_CSV_HEADER = "timestamp_ms,face_detected,left_blink,right_blink,left_ear,right_ear,yaw_deg,pitch_deg,face_size,luma_mean,in_driver_zone,jaw_open,mouth_aspect,head_roll"
    const val GNSS_CSV_HEADER = "timestamp_ms,speed_mps,speed_acc_mps,fix_age_ms"
    const val EVENTS_CSV_HEADER = "timestamp_ms,id,type,severity,duration_ms,experimental,details"
    const val HEALTH_CSV_HEADER = "timestamp_ms,source,health,reason"
    const val MARKS_CSV_HEADER = "timestamp_ms,label,note"

    fun encodeManifestJson(m: SessionManifest): String = buildString {
        append("{\n")
        append("  \"sessionId\": \"${esc(m.sessionId)}\",\n")
        append("  \"appVersion\": \"${esc(m.appVersion)}\",\n")
        append("  \"startedAtEpochMs\": ${m.startedAtEpochMs},\n")
        append("  \"startedAtMonoMs\": ${m.startedAtMonoMs},\n")
        append("  \"deviceModel\": \"${esc(m.deviceModel)}\",\n")
        append("  \"androidVersion\": \"${esc(m.androidVersion)}\",\n")
        append("  \"hasGyroscope\": ${m.hasGyroscope},\n")
        append("  \"targetImuHz\": ${m.targetImuHz},\n")
        append("  \"useGpuDelegate\": ${m.useGpuDelegate},\n")
        append("  \"mountOrientation\": \"${esc(m.mountOrientation)}\"\n")
        append("}")
    }

    fun encodeImuRow(s: ImuSample): String =
        "${s.timestampNs},${s.accelX},${s.accelY},${s.accelZ}," +
            "${s.gyroX ?: ""},${s.gyroY ?: ""},${s.gyroZ ?: ""}," +
            "${s.gravityX ?: ""},${s.gravityY ?: ""},${s.gravityZ ?: ""},${s.saturated}"

    fun decodeImuRow(line: String): ImuSample? {
        val p = line.split(",")
        if (p.size < 11) return null
        return ImuSample(
            timestampNs = p[0].toLongOrNull() ?: return null,
            accelX = p[1].toFloatOrNull() ?: return null,
            accelY = p[2].toFloatOrNull() ?: return null,
            accelZ = p[3].toFloatOrNull() ?: return null,
            gyroX = p[4].toFloatOrNull(),
            gyroY = p[5].toFloatOrNull(),
            gyroZ = p[6].toFloatOrNull(),
            gravityX = p[7].toFloatOrNull(),
            gravityY = p[8].toFloatOrNull(),
            gravityZ = p[9].toFloatOrNull(),
            saturated = p[10].toBooleanStrictOrNull() ?: false
        )
    }

    fun encodeFaceRow(f: FaceObservation): String =
        "${f.timestampMs},${f.faceDetected}," +
            "${f.leftBlinkScore ?: ""},${f.rightBlinkScore ?: ""}," +
            "${f.leftEar ?: ""},${f.rightEar ?: ""}," +
            "${f.headYawDeg ?: ""},${f.headPitchDeg ?: ""}," +
            "${f.faceSizeRatio ?: ""},${f.lumaMean ?: ""},${f.inDriverZone}," +
            "${f.jawOpenScore ?: ""},${f.mouthAspectRatio ?: ""},${f.headRollDeg ?: ""}"

    fun decodeFaceRow(line: String): FaceObservation? {
        val p = line.split(",")
        if (p.size < 11) return null
        return FaceObservation(
            timestampMs = p[0].toLongOrNull() ?: return null,
            faceDetected = p[1].toBooleanStrictOrNull() ?: false,
            leftBlinkScore = p[2].toFloatOrNull(),
            rightBlinkScore = p[3].toFloatOrNull(),
            leftEar = p[4].toFloatOrNull(),
            rightEar = p[5].toFloatOrNull(),
            headYawDeg = p[6].toFloatOrNull(),
            headPitchDeg = p[7].toFloatOrNull(),
            faceSizeRatio = p[8].toFloatOrNull(),
            lumaMean = p[9].toFloatOrNull(),
            inDriverZone = p[10].toBooleanStrictOrNull() ?: true,
            jawOpenScore = p.getOrNull(11)?.toFloatOrNull(),
            mouthAspectRatio = p.getOrNull(12)?.toFloatOrNull(),
            headRollDeg = p.getOrNull(13)?.toFloatOrNull()
        )
    }

    fun encodeGnssRow(g: GnssSample): String =
        "${g.timestampMs},${g.speedMps ?: ""},${g.speedAccuracyMps ?: ""},${g.fixAgeMs}"

    fun decodeGnssRow(line: String): GnssSample? {
        val p = line.split(",")
        if (p.size < 4) return null
        return GnssSample(
            timestampMs = p[0].toLongOrNull() ?: return null,
            speedMps = p[1].toFloatOrNull(),
            speedAccuracyMps = p[2].toFloatOrNull(),
            fixAgeMs = p[3].toLongOrNull() ?: 0L
        )
    }

    fun encodeEventRow(e: DrivingEvent): String {
        val detailsStr = e.details.entries.joinToString(";") { "${it.key}=${it.value}" }
            .replace(",", "_")
        return "${e.timestampMs},${e.id},${e.type.name},${e.severity.name},${e.durationMs},${e.experimental},$detailsStr"
    }

    fun encodeHealthRow(h: SourceHealthSnapshot): String =
        "${h.timestampMs},${h.source.name},${h.health.name},${h.reason.replace(",", "_")}"

    fun encodeMarkRow(m: ReferenceMark): String =
        "${m.timestampMs},${m.label.replace(",", "_")},${m.note.replace(",", "_")}"

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
