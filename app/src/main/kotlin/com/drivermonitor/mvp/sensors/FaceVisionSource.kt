package com.drivermonitor.mvp.sensors

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.drivermonitor.core.model.FaceObservation
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * CameraX ImageAnalysis (STRATEGY_KEEP_ONLY_LATEST) + bundled MediaPipe FaceLandmarker (LIVE_STREAM).
 * Computes both blendshape blink scores and geometric EAR from eye landmarks.
 */
class FaceVisionSource(private val context: Context) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var landmarker: FaceLandmarker? = null
    private var analysisExecutor: ExecutorService? = null
    private var preview: Preview? = null
    private var usefulResultCount = 0L
    private var startMonoMs = 0L

    fun usefulResultsPerSec(): Float {
        val elapsedMs = SystemClock.elapsedRealtime() - startMonoMs
        return if (usefulResultCount == 0L || elapsedMs <= 0L) 0f
        else usefulResultCount * 1000f / elapsedMs.toFloat()
    }

    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView?,
        useGpuDelegate: Boolean,
        onObservation: (FaceObservation) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        usefulResultCount = 0L
        startMonoMs = SystemClock.elapsedRealtime()

        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .setDelegate(if (useGpuDelegate) Delegate.GPU else Delegate.CPU)
                .build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setOutputFaceBlendshapes(true)
                .setOutputFacialTransformationMatrixes(true)
                .setResultListener { result, _ ->
                    usefulResultCount++
                    onObservation(toFaceObservation(result, SystemClock.elapsedRealtime()))
                }
                .setErrorListener { err ->
                    onError(err.message ?: "mediapipe_error")
                }
                .build()

            landmarker = FaceLandmarker.createFromOptions(context, options)
        } catch (e: Exception) {
            onError("landmarker_init_failed:${e.message}")
            return
        }

        val executor = Executors.newSingleThreadExecutor()
        analysisExecutor = executor
        val sessionPreview = Preview.Builder().build()
        preview = sessionPreview
        attachPreview(previewView)

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                provider.unbindAll()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                imageAnalysis.setAnalyzer(executor) { imageProxy ->
                    analyzeFrame(imageProxy)
                }

                val selector = CameraSelector.DEFAULT_FRONT_CAMERA
                provider.bindToLifecycle(lifecycleOwner, selector, sessionPreview, imageAnalysis)
            } catch (e: Exception) {
                onError("camera_bind_failed:${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            val lm = landmarker ?: return
            val bitmap = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val rotated = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } else {
                bitmap
            }
            val mpImage = BitmapImageBuilder(rotated).build()
            lm.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (_: Exception) {
        } finally {
            imageProxy.close()
        }
    }

    /** Must be called on the main thread; a null view detaches the surface without stopping analysis. */
    fun attachPreview(previewView: PreviewView?) {
        val p = preview ?: return
        p.surfaceProvider = previewView?.surfaceProvider
    }

    fun stop() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        cameraProvider = null
        preview = null
        try {
            landmarker?.close()
        } catch (_: Exception) {
        }
        landmarker = null
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
    }

    private fun toFaceObservation(result: FaceLandmarkerResult, tsMs: Long): FaceObservation {
        val landmarksList = result.faceLandmarks()
        if (landmarksList.isEmpty()) {
            return FaceObservation(timestampMs = tsMs, faceDetected = false)
        }
        val pts = landmarksList[0]
        val blendshapes = result.faceBlendshapes().orElse(emptyList()).firstOrNull().orEmpty()
        val leftBlink = blendshapes.firstOrNull { it.categoryName() == "eyeBlinkLeft" }?.score()
        val rightBlink = blendshapes.firstOrNull { it.categoryName() == "eyeBlinkRight" }?.score()
        val jawOpen = blendshapes.firstOrNull { it.categoryName() == "jawOpen" }?.score()

        // Geometric EAR using standard MediaPipe 478-point eye contour indices
        val leftEar = computeEar(pts, 33, 160, 158, 133, 153, 144)
        val rightEar = computeEar(pts, 362, 385, 387, 263, 373, 380)
        val mouthAspect = computeMouthAspectRatio(pts)
        val pose = result.facialTransformationMatrixes().orElse(emptyList()).firstOrNull()?.let { poseFromMatrix(it) }

        // Approximate face bounding box ratio
        var minX = 1f
        var maxX = 0f
        var minY = 1f
        var maxY = 0f
        for (p in pts) {
            if (p.x() < minX) minX = p.x()
            if (p.x() > maxX) maxX = p.x()
            if (p.y() < minY) minY = p.y()
            if (p.y() > maxY) maxY = p.y()
        }
        val faceSize = ((maxX - minX) * (maxY - minY)).coerceIn(0f, 1f)
        val centerX = (minX + maxX) / 2f
        val inDriverZone = centerX in 0.15f..0.85f

        return FaceObservation(
            timestampMs = tsMs,
            faceDetected = true,
            leftBlinkScore = leftBlink,
            rightBlinkScore = rightBlink,
            leftEar = leftEar,
            rightEar = rightEar,
            headYawDeg = pose?.first,
            headPitchDeg = pose?.second,
            faceSizeRatio = faceSize,
            inDriverZone = inDriverZone,
            jawOpenScore = jawOpen,
            mouthAspectRatio = mouthAspect,
            headRollDeg = pose?.third
        )
    }

    private fun computeEar(
        pts: List<NormalizedLandmark>,
        p1: Int, p2: Int, p3: Int, p4: Int, p5: Int, p6: Int
    ): Float? {
        if (pts.size <= maxOf(p1, p2, p3, p4, p5, p6)) return null
        val v1 = dist(pts[p2], pts[p6])
        val v2 = dist(pts[p3], pts[p5])
        val h = dist(pts[p1], pts[p4])
        return if (h > 1e-5f) (v1 + v2) / (2f * h) else null
    }

    private fun computeMouthAspectRatio(pts: List<NormalizedLandmark>): Float? {
        // Inner lips: vertical 13-14, horizontal 78-308.
        if (pts.size <= 308) return null
        val vertical = dist(pts[13], pts[14])
        val horizontal = dist(pts[78], pts[308])
        return if (horizontal > 1e-5f) vertical / horizontal else null
    }

    /**
     * Converts MediaPipe's column-major 4x4 facial transform into yaw/pitch/roll degrees.
     * Pitch sign is consumed relatively by HeadNodDetector against a session baseline.
     */
    private fun poseFromMatrix(m: FloatArray): Triple<Float, Float, Float>? {
        if (m.size < 16) return null
        val r00 = m[0]
        val r10 = m[1]
        val r20 = m[2]
        val r21 = m[6]
        val r22 = m[10]
        val r01 = m[4]
        val r11 = m[5]
        val pitch = Math.toDegrees(asin((-r21).coerceIn(-1f, 1f).toDouble())).toFloat()
        val yaw = Math.toDegrees(atan2(r20.toDouble(), r22.toDouble())).toFloat()
        val roll = Math.toDegrees(atan2(r01.toDouble(), r11.toDouble())).toFloat()
        // Guard against a degenerate matrix without dropping the rest of the observation.
        if (!pitch.isFinite() || !yaw.isFinite() || !roll.isFinite()) return null
        val scale = sqrt(r00 * r00 + r10 * r10 + r20 * r20)
        if (scale < 1e-4f) return null
        return Triple(yaw, pitch, roll)
    }

    private fun dist(a: NormalizedLandmark, b: NormalizedLandmark): Float =
        hypot(a.x() - b.x(), a.y() - b.y())
}
