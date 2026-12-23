package com.studio.virtual

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.concurrent.Executors
import kotlin.math.*

class Face(val scores: Map<String, Float>, val yaw: Float, val pitch: Float, val roll: Float, val time: Long)

class FaceTracker(private val activity: ComponentActivity, private var rotation: Int, private val onError: (String) -> Unit) {
    @Volatile var latest: Face? = null
        private set
    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: FaceLandmarker? = null
    private var analysis: ImageAnalysis? = null

    init {
        executor.execute {
            runCatching {
                val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumFaces(1)
                    .setOutputFaceBlendshapes(true)
                    .setOutputFacialTransformationMatrixes(true)
                    .setResultListener { r, _ -> onResult(r) }
                    .setErrorListener { e -> report(e) }
                    .build()
                landmarker = FaceLandmarker.createFromOptions(activity, options)
            }.onFailure { report(it) }
        }
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            runCatching {
                val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(
                    Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val a = ImageAnalysis.Builder()
                    .setResolutionSelector(size)
                    .setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.setAnalyzer(executor) { analyze(it) }
                analysis = a
                future.get().bindToLifecycle(activity, CameraSelector.DEFAULT_FRONT_CAMERA, a)
            }.onFailure { report(it) }
        }, activity.mainExecutor)
    }

    fun setRotation(r: Int) {
        if (r != rotation) { rotation = r; analysis?.targetRotation = r }
    }

    private fun report(e: Throwable) = activity.runOnUiThread { onError(e.message ?: e.toString()) }

    private fun analyze(image: ImageProxy) = image.use {
        val lm = landmarker ?: return@use
        val bitmap = it.toBitmap()
        val m = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        lm.detectAsync(BitmapImageBuilder(upright).build(), SystemClock.uptimeMillis())
    }

    private fun onResult(r: FaceLandmarkerResult) {
        val shapes = r.faceBlendshapes().orElse(null)?.firstOrNull() ?: return
        val t = r.facialTransformationMatrixes().orElse(null)?.firstOrNull() ?: return
        // column-major 4x4
        latest = Face(
            shapes.associate { it.categoryName() to it.score() },
            atan2(t[8], t[10]),
            asin((-t[9]).coerceIn(-1f, 1f)),
            atan2(t[1], t[5]),
            SystemClock.uptimeMillis())
    }

    fun close() {
        executor.execute { landmarker?.close(); landmarker = null }
        executor.shutdown()
    }
}
