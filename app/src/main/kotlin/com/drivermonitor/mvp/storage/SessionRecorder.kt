package com.drivermonitor.mvp.storage

import android.content.Context
import android.net.Uri
import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.FaceObservation
import com.drivermonitor.core.model.GnssSample
import com.drivermonitor.core.model.ImuSample
import com.drivermonitor.core.model.ReferenceMark
import com.drivermonitor.core.model.SessionManifest
import com.drivermonitor.core.model.SourceHealthSnapshot
import com.drivermonitor.core.replay.SessionBundleCodec
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Local-only session recorder in app-private storage (excluded from auto-backup).
 * Write failures are surfaced to UI and never block live detection.
 */
class SessionRecorder(
    private val context: Context,
    private val maxSessionBytes: Long = 50L * 1024L * 1024L
) {
    private val sessionsRoot: File = File(context.filesDir, "sessions").apply { mkdirs() }

    private var currentDir: File? = null
    private var imuWriter: BufferedWriter? = null
    private var faceWriter: BufferedWriter? = null
    private var gnssWriter: BufferedWriter? = null
    private var eventsWriter: BufferedWriter? = null
    private var healthWriter: BufferedWriter? = null
    private var marksWriter: BufferedWriter? = null
    private var bytesWritten: Long = 0L

    var lastWriteError: String? = null
        private set

    fun startSession(manifest: SessionManifest, enabled: Boolean) {
        stopSession()
        lastWriteError = null
        bytesWritten = 0L
        if (!enabled) return

        try {
            val dir = File(sessionsRoot, manifest.sessionId).apply { mkdirs() }
            currentDir = dir
            File(dir, "manifest.json").writeText(SessionBundleCodec.encodeManifestJson(manifest))

            imuWriter = openCsv(dir, "imu.csv", SessionBundleCodec.IMU_CSV_HEADER)
            faceWriter = openCsv(dir, "face.csv", SessionBundleCodec.FACE_CSV_HEADER)
            gnssWriter = openCsv(dir, "gnss.csv", SessionBundleCodec.GNSS_CSV_HEADER)
            eventsWriter = openCsv(dir, "events.csv", SessionBundleCodec.EVENTS_CSV_HEADER)
            healthWriter = openCsv(dir, "health.csv", SessionBundleCodec.HEALTH_CSV_HEADER)
            marksWriter = openCsv(dir, "marks.csv", SessionBundleCodec.MARKS_CSV_HEADER)
        } catch (e: Exception) {
            lastWriteError = "recorder_start_failed:${e.message}"
            stopSession()
        }
    }

    fun recordImu(sample: ImuSample) = writeLine(imuWriter, SessionBundleCodec.encodeImuRow(sample))
    fun recordFace(obs: FaceObservation) = writeLine(faceWriter, SessionBundleCodec.encodeFaceRow(obs))
    fun recordGnss(sample: GnssSample) = writeLine(gnssWriter, SessionBundleCodec.encodeGnssRow(sample))
    fun recordEvent(event: DrivingEvent) = writeLine(eventsWriter, SessionBundleCodec.encodeEventRow(event))
    fun recordHealth(snapshot: SourceHealthSnapshot) = writeLine(healthWriter, SessionBundleCodec.encodeHealthRow(snapshot))
    fun recordMark(mark: ReferenceMark) = writeLine(marksWriter, SessionBundleCodec.encodeMarkRow(mark))

    fun stopSession(): String? {
        val sessionId = currentDir?.name
        listOf(imuWriter, faceWriter, gnssWriter, eventsWriter, healthWriter, marksWriter).forEach { w ->
            try {
                w?.flush()
                w?.close()
            } catch (_: Exception) {
            }
        }
        imuWriter = null
        faceWriter = null
        gnssWriter = null
        eventsWriter = null
        healthWriter = null
        marksWriter = null
        currentDir = null
        return sessionId
    }

    fun listSessionIds(): List<String> =
        sessionsRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.name }
            .orEmpty()

    fun deleteSession(sessionId: String): Boolean {
        val dir = File(sessionsRoot, sessionId)
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    fun exportSessionZip(sessionId: String, destinationUri: Uri): Result<Unit> = runCatching {
        val dir = File(sessionsRoot, sessionId)
        require(dir.exists() && dir.isDirectory) { "Sesión no encontrada: $sessionId" }
        val os = context.contentResolver.openOutputStream(destinationUri)
            ?: error("No se pudo abrir el destino de exportación")
        os.use { out ->
            ZipOutputStream(out).use { zos ->
                dir.listFiles()?.forEach { file ->
                    if (file.isFile) {
                        zos.putNextEntry(ZipEntry(file.name))
                        FileInputStream(file).use { fis -> fis.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    private fun openCsv(dir: File, name: String, header: String): BufferedWriter {
        val w = BufferedWriter(FileWriter(File(dir, name)))
        w.write(header)
        w.newLine()
        return w
    }

    private fun writeLine(writer: BufferedWriter?, line: String) {
        if (writer == null || lastWriteError != null) return
        if (bytesWritten >= maxSessionBytes) {
            lastWriteError = "storage_cap_reached"
            return
        }
        try {
            writer.write(line)
            writer.newLine()
            bytesWritten += line.length + 1
        } catch (e: Exception) {
            lastWriteError = "write_failed:${e.message}"
        }
    }
}
