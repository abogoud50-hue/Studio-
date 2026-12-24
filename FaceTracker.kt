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
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.concurrent.Executors
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import kotlin.math.*

class Face(val scores: Map<String, Float>, val yaw: Float, val pitch: Float, val roll: Float, val time: Long)

class FaceTracker(private val activity: ComponentActivity, private var rotation: Int, private val onError: (String) -> Unit) {
    @Volatile var latest: Face? = null
        private set
    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: FaceLandmarker? = null
    @Volatile var pose: Pose? = null
        private set
    private var poseLandmarker: PoseLandmarker? = null
    @Volatile private var headBox: FloatArray? = null // nose x, nose y, size in pixels
    @Volatile private var headTime = 0L
    private val points = Array(99) { OneEuro(1.5f, 4f) }
    private val roomX = OneEuro(.6f, .5f)
    private val roomDepth = OneEuro(.4f, .3f)
    private var lastPose = 0L
    private var lastAnkles = 0f
    private var lastHips = 0f
    private var lastScale = 0f
    private var lastFeet = 0L
    private var lastHeight = 1f
    private var lastReach = 0f
    @Volatile var frame: Bitmap? = null
        private set
    @Volatile var marks: Marks? = null
        private set
    private var count = 0
    @Volatile var rate = 0 // body readings per second
        private set
    private var readings = 0
    private var rateStart = 0L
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
        executor.execute {
            runCatching {
                // the graphics chip is much faster; fall back to the processor if the phone refuses
                fun create(delegate: Delegate) = PoseLandmarker.createFromOptions(activity,
                    PoseLandmarker.PoseLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task")
                            .setDelegate(delegate).build())
                        .setRunningMode(RunningMode.LIVE_STREAM)
                        .setNumPoses(1)
                        .setResultListener { r, image -> onPose(r, image.width, image.height) }
                        .setErrorListener { e -> report(e) }
                        .build())
                poseLandmarker = runCatching { create(Delegate.GPU) }.getOrElse { create(Delegate.CPU) }
            }.onFailure { report(it) }
        }
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            runCatching {
                val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(
                    Size(960, 540), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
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
        val now = SystemClock.uptimeMillis()
        val small = 360f / maxOf(upright.width, upright.height)
        frame = Bitmap.createScaledBitmap(upright, (upright.width * small).toInt(), (upright.height * small).toInt(), true)
        poseLandmarker?.detectAsync(BitmapImageBuilder(upright).build(), now)
        // Standing far away the face is tiny: crop around the head found by the pose model.
        val box = headBox?.takeIf { now - headTime < 500 }
        val face = if (box == null) upright else {
            val side = box[2].toInt().coerceIn(1, min(upright.width, upright.height))
            val x = (box[0].toInt() - side / 2).coerceIn(0, upright.width - side)
            val y = (box[1].toInt() - side / 2).coerceIn(0, upright.height - side)
            Bitmap.createBitmap(upright, x, y, side, side)
        }
        // the face every other frame leaves more time for the body
        if (++count % 2 == 0) lm.detectAsync(BitmapImageBuilder(face).build(), now)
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

    private fun onPose(r: PoseLandmarkerResult, w: Int, h: Int) {
        val world = r.worldLandmarks().firstOrNull() ?: return
        val image = r.landmarks().firstOrNull() ?: return
        readings++
        val t = SystemClock.uptimeMillis()
        if (t - rateStart >= 1000) { rate = readings; readings = 0; rateStart = t }
        marks = Marks(FloatArray(66) { if (it % 2 == 0) image[it / 2].x() else image[it / 2].y() },
            BooleanArray(33) { world[it].visibility().orElse(0f) > .5f }, SystemClock.uptimeMillis())
        fun px(i: Int) = image[i].x() * w
        fun py(i: Int) = image[i].y() * h
        val shoulders = hypot(px(11) - px(12), py(11) - py(12))
        val ears = hypot(px(7) - px(8), py(7) - py(8))
        headBox = floatArrayOf(px(0), py(0), max(160f, max(ears * 3.5f, shoulders * .9f)))
        headTime = SystemClock.uptimeMillis()
        val torso = hypot((px(11) + px(12) - px(23) - px(24)) / 2, (py(11) + py(12) - py(23) - py(24)) / 2)
        // Position from apparent torso size: meters in the world model against pixels in the image.
        val meters = hypot((world[11].x() + world[12].x() - world[23].x() - world[24].x()) / 2,
            (world[11].y() + world[12].y() - world[23].y() - world[24].y()) / 2)
        val scale = meters / torso.coerceAtLeast(1f) // meters per pixel
        val located = intArrayOf(11, 12, 23, 24).all { world[it].visibility().orElse(0f) > .5f }
        val dt = ((headTime - lastPose) / 1000f).coerceAtLeast(.001f)
        lastPose = headTime
        val feet = world[27].visibility().orElse(0f) > .5f && world[28].visibility().orElse(0f) > .5f
        var height = 1f
        var jump = 0f
        var reach = 0f // how far the ankles are from under the hips, in leg lengths
        if (feet) {
            fun bone(a: Int, b: Int): Float {
                val x = world[a].x() - world[b].x(); val y = world[a].y() - world[b].y(); val z = world[a].z() - world[b].z()
                return kotlin.math.sqrt(x * x + y * y + z * z)
            }
            val leg = (bone(23, 25) + bone(25, 27) + bone(24, 26) + bone(26, 28)) / 2
            val ankles = (py(27) + py(28)) / 2
            val hips = (py(23) + py(24)) / 2
            height = ((ankles - hips) * scale / leg.coerceAtLeast(.3f) / .93f).coerceIn(0f, 1f)
            reach = hypot((world[27].x() + world[28].x()) / 2, (world[27].z() + world[28].z()) / 2) / leg.coerceAtLeast(.3f)
            // A jump is hips and ankles shooting up together while the distance stays the same.
            val now = SystemClock.uptimeMillis()
            val step = (now - lastFeet) / 1000f
            if (step in .01f..(.2f) && kotlin.math.abs(scale - lastScale) < scale * .08f && height > .75f) {
                val rise = min((lastAnkles - ankles) * scale / step, (lastHips - hips) * scale / step)
                if (rise > .7f) jump = min(rise * 1.3f, 2.4f)
            }
            lastAnkles = ankles; lastHips = hips; lastScale = scale; lastFeet = now
            // Picture height is fooled by a tilted or distant phone. The 3D knee angle is not:
            // straight knees mean standing, and a squat is as deep as the knees are bent.
            fun flex(h: Int, k: Int, a: Int): Float {
                val u = floatArrayOf(world[k].x() - world[h].x(), world[k].y() - world[h].y(), world[k].z() - world[h].z())
                val v = floatArrayOf(world[a].x() - world[k].x(), world[a].y() - world[k].y(), world[a].z() - world[k].z())
                val d = (u[0] * v[0] + u[1] * v[1] + u[2] * v[2]) / (hypot(hypot(u[0], u[1]), u[2]) * hypot(hypot(v[0], v[1]), v[2])).coerceAtLeast(1e-5f)
                return acos(d.coerceIn(-1f, 1f)) * 57.296f
            }
            // the straighter knee decides, so lifting one leg is not read as a squat
            val bend = min(flex(23, 25, 27), flex(24, 26, 28))
            if (height > .45f) height = if (bend < 35f) 1f else (1f - (bend - 15f) / 180f).coerceIn(.46f, 1f)
            lastHeight = height; lastReach = reach
        } else {
            // hidden ankles don't mean "standing": keep the last posture and relax it slowly
            lastHeight += (1f - lastHeight) * min(1f, dt * .25f)
            height = lastHeight; reach = lastReach
        }
        pose = Pose(
            Array(33) { floatArrayOf(points[it * 3].filter(-world[it].x(), dt), points[it * 3 + 1].filter(-world[it].y(), dt),
                points[it * 3 + 2].filter(-world[it].z() * .7f, dt)) },
            BooleanArray(33) { world[it].visibility().orElse(0f) > if (it >= 25) .3f else .5f },
            roomX.filter(-((px(23) + px(24)) / 2 - w / 2f) * scale, dt),
            roomDepth.filter(max(w, h) * .8f * scale, dt), // typical front camera focal length
            located,
            height, jump, reach,
            headTime)
    }

    fun close() {
        executor.execute { landmarker?.close(); landmarker = null; poseLandmarker?.close(); poseLandmarker = null }
        executor.shutdown()
    }
}
