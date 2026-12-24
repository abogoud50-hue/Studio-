package com.studio.virtual

import android.Manifest
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import androidx.activity.ComponentActivity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.filament.*
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.*
import kotlin.math.*

class MainActivity : ComponentActivity(), Choreographer.FrameCallback {
    private lateinit var engine: Engine
    private lateinit var renderer: Renderer
    private lateinit var scene: Scene
    private lateinit var view: View
    private lateinit var camera: Camera
    private lateinit var button: Button
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private var screen: SwapChain? = null
    private var width = 1
    private var height = 1

    private var recorder: MediaRecorder? = null
    private var recordChain: SwapChain? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null

    private var yaw = 0f
    private var pitch = .05f
    private var dist = 4.3f

    private var avatar: Avatar? = null
    private var tracker: FaceTracker? = null
    private val weights = HashMap<String, Float>()
    private var headYaw = 0f
    private var headPitch = 0f
    private var headRoll = 0f
    private var neutral: Face? = null       // head zero
    private var baseline = emptyMap<String, Float>()
    private var headCamera = false
    private var fullBody = true
    private var zeroX = 0f
    private var zeroDepth = 0f
    private var walkX = 0f
    private var walkZ = 0f
    private val director = Director()
    private lateinit var skeleton: SkeletonView
    private lateinit var area: Area
    private var lastSkeleton = 0L
    private val eye = DoubleArray(3)
    private val look = DoubleArray(3)
    private var placed = false
    private var camYaw = 0f
    private var camPitch = 0f
    private val avatarZ get() = if (fullBody || area.ready) .2f else -2.3f
    private lateinit var walls: Walls
    private var defaultFloor: FilamentAsset? = null
    private var defaultWalls: FilamentAsset? = null
    private var furniture: FilamentAsset? = null
    private var decorated = true
    private var checked = false
    private var lastFrame = 0L
    private var lastRecorded = 0L
    private var recordWidth = 1280
    private var recordHeight = 720
    private var voice = 0f
    private var lastX = 0f
    private var lastY = 0f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Filament.init()
        Gltfio.init()
        engine = Engine.create()
        renderer = engine.createRenderer()
        scene = engine.createScene()
        view = engine.createView()
        camera = engine.createCamera(EntityManager.get().create())
        view.scene = scene
        view.camera = camera
        buildScene()

        val surface = SurfaceView(this)
        ui.renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(s: Surface) {
                screen?.let { engine.destroySwapChain(it) }
                screen = engine.createSwapChain(s)
            }
            override fun onDetachedFromSurface() {
                screen?.let { engine.destroySwapChain(it); engine.flushAndWait() }
                screen = null
            }
            override fun onResized(w: Int, h: Int) { width = w; height = h }
        }
        ui.attachTo(surface)

        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                dist = (dist / d.scaleFactor).coerceIn(.8f, 6f)
                return true
            }
        })
        surface.setOnTouchListener { _, e ->
            pinch.onTouchEvent(e)
            if (e.pointerCount == 1 && e.actionMasked == MotionEvent.ACTION_MOVE && !pinch.isInProgress) {
                yaw = (yaw - (e.x - lastX) * .004f).coerceIn(-.6f, .6f)
                pitch = (pitch + (e.y - lastY) * .003f).coerceIn(.02f, .8f)
            }
            val i = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0
            lastX = e.getX(i); lastY = e.getY(i)
            true
        }

        button = Button(this)
        button.text = "● تسجيل"
        button.setOnClickListener { if (recorder == null) start() else stop() }
        val root = FrameLayout(this)
        root.addView(surface)
        val bar = LinearLayout(this)
        bar.addView(button)
        bar.addView(Button(this).apply {
            text = "معايرة"
            setOnClickListener {
                message("قف في مكانك، المعايرة بعد 3 ثوان")
                postDelayed({
                    tracker?.latest?.let { neutral = it; this@MainActivity.baseline = it.scores }
                    tracker?.pose?.takeIf { it.walking }?.let { zeroX = it.x; zeroDepth = it.depth }
                }, 3000)
            }
        })
        bar.addView(Button(this).apply {
            text = "كاميرا الرأس: لا"
            setOnClickListener {
                headCamera = !headCamera
                text = if (headCamera) "كاميرا الرأس: نعم" else "كاميرا الرأس: لا"
            }
        })
        bar.addView(Button(this).apply {
            text = "العرض: كامل"
            setOnClickListener {
                fullBody = !fullBody
                dist = if (fullBody) 4.3f else 2.6f
                text = if (fullBody) "العرض: كامل" else "العرض: قريب"
            }
        })
        bar.addView(Button(this).apply {
            text = "تبديل الكاميرا"
            setOnClickListener {
                director.shot = Shot.values()[(director.shot.ordinal + 1) % Shot.values().size]
                message("الكاميرا: ${director.shot.title}")
            }
        })
        root.addView(android.widget.HorizontalScrollView(this).apply { addView(bar) }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        skeleton = SkeletonView(this)
        val size = (200 * resources.displayMetrics.density).toInt()
        root.addView(skeleton, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END))
        bar.addView(Button(this).apply {
            text = "الهيكل"
            setOnClickListener {
                skeleton.visibility = if (skeleton.visibility == android.view.View.VISIBLE)
                    android.view.View.GONE else android.view.View.VISIBLE
            }
        })
        area = Area(this)
        area.onChange = { showRoom() }
        showRoom()
        root.addView(area, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.START))
        bar.addView(Button(this).apply {
            text = "حدد المساحة"
            setOnClickListener { chooseArea() }
        }, 1)
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startTracking()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
    }

    // the measured room replaces the decorative one
    private fun showRoom() {
        val ready = area.ready
        walls.build(area.walls(), if (ready) area.centerX else 0f, if (ready) area.centerDepth else 0f, .2f)
        if (ready == decorated) {
            decorated = !ready
            listOfNotNull(defaultFloor, defaultWalls, furniture).forEach {
                if (decorated) scene.addEntities(it.entities) else scene.removeEntities(it.entities)
            }
        }
    }

    private fun chooseArea() {
        if (area.capturing || area.calibrating) {
            area.cancel()
            message("أُلغي التحديد")
            return
        }
        AlertDialog.Builder(this).setTitle("حدد غرفتك")
            .setItems(arrayOf("أقف في الزوايا الأربع", "أدخل قياسات الغرفة", "مسح الغرفة")) { _, choice ->
                when (choice) {
                    0 -> { area.start(); message("قف ثانيتين قرب كل زاوية يراك فيها الهاتف حتى تسمع النغمة") }
                    1 -> askRoom()
                    else -> { area.clear(); message("مُسحت الغرفة") }
                }
            }.show()
    }

    private fun askRoom() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        fun field(label: String) = EditText(this).apply {
            hint = label
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            box.addView(this)
        }
        val wide = field("عرض الغرفة بالمتر")
        val deep = field("طول الغرفة من جدار الهاتف إلى المقابل")
        val right = field("من الهاتف إلى الجدار الذي على يمينك")
        AlertDialog.Builder(this).setTitle("ضع الهاتف عند جدار، مستقيماً")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("ابنِ الجدران") { _, _ ->
                fun read(e: EditText) = e.text.toString().replace(',', '.').toFloatOrNull()
                val w = read(wide)
                val d = read(deep)
                val r = read(right) ?: w?.div(2)
                if (w == null || d == null || r == null || w !in 1.2f..12f || d !in 1.2f..12f || r !in 0f..w)
                    message("القياسات غير صحيحة")
                else {
                    area.setRoom(w, d, r)
                    message("قف ثابتاً 3 ثوان في منتصف طول الغرفة، على بعد %.1f م من الهاتف".format(d / 2))
                }
            }
            .setNegativeButton("إلغاء", null).show()
    }

    @Suppress("DEPRECATION")
    private fun displayRotation() = windowManager.defaultDisplay.rotation

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun startTracking() {
        tracker = FaceTracker(this, displayRotation()) { message("خطأ التتبع: $it") }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 2 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startTracking()
    }

    override fun onDestroy() {
        tracker?.close()
        super.onDestroy()
    }

    private fun animate(time: Long) {
        val a = avatar ?: return
        val dt = if (lastFrame == 0L) .016f else ((time - lastFrame) / 1e9f).coerceIn(0f, .1f)
        lastFrame = time
        tracker?.setRotation(displayRotation())
        val face = tracker?.latest?.takeIf { SystemClock.uptimeMillis() - it.time < 500 }
        if (face != null && neutral == null) neutral = face
        if (face != null && !checked) {
            checked = true
            val missing = a.missing(face.scores.keys)
            if (missing.isNotEmpty()) message("تعابير ناقصة (${missing.size}): ${missing.joinToString()}")
            if (!a.hasHead) message("عظم الرأس غير موجود")
        }
        val k = 1f - exp(-dt * 25f)
        face?.scores?.forEach { (name, score) ->
            val base = (baseline[name] ?: 0f).coerceAtMost(.8f)
            val target = ((score - base) / (1f - base)).coerceIn(0f, 1f)
            // MediaPipe rarely reports a blink above ~0.6
            val boosted = if (name.startsWith("eyeBlink")) ((target - .05f) / .45f).coerceIn(0f, 1f) else target
            // mirror: the user's left drives the character's right
            val key = when {
                name.endsWith("Left") -> name.dropLast(4) + "Right"
                name.endsWith("Right") -> name.dropLast(5) + "Left"
                else -> name
            }
            val old = weights[key] ?: 0f
            weights[key] = old + (boosted - old) * k
        }
        if (face == null) weights.keys.forEach { weights[it] = weights[it]!! * (1f - k * .3f) }

        val zero = neutral
        val yaw = if (face != null && zero != null) -(face.yaw - zero.yaw) else 0f
        val pitch = if (face != null && zero != null) face.pitch - zero.pitch else 0f
        val roll = if (face != null && zero != null) -(face.roll - zero.roll) else 0f
        headYaw += (yaw.coerceIn(-.8f, .8f) - headYaw) * k
        headPitch += (pitch.coerceIn(-.5f, .5f) - headPitch) * k
        headRoll += (roll.coerceIn(-.5f, .5f) - headRoll) * k

        // microphone level (only while recording) as a lip-sync boost
        val level = recorder?.let { runCatching { it.maxAmplitude }.getOrDefault(0) / 32767f } ?: 0f
        voice += (((level - .05f) * 2f).coerceIn(0f, .5f) - voice) * k
        val jaw = weights["jawOpen"] ?: 0f
        val shown = if (voice > jaw) HashMap(weights).apply { put("jawOpen", voice) } else weights
        val body = tracker?.pose?.takeIf { SystemClock.uptimeMillis() - it.time < 500 }
        if (body != null && body.walking) {
            area.feed(body.x, body.depth, SystemClock.uptimeMillis())?.let { message(it) }
        }
        if (body != null && body.walking && area.ready && !area.capturing && !area.calibrating) {
            // the character stays inside the measured floor space
            val p = area.clamp(body.x, body.depth * area.depthScale)
            walkX = p[0] - area.centerX
            walkZ = area.centerDepth - p[1]
        } else if (body != null && body.walking) {
            if (zeroDepth == 0f) { zeroX = body.x; zeroDepth = body.depth }
            // stepping toward the phone brings the character toward the viewer
            walkX = (body.x - zeroX).coerceIn(if (width < height) -.7f else -2f, if (width < height) .7f else 2f)
            walkZ = (zeroDepth - body.depth).coerceIn(-.5f, .7f)
        }
        // in a measured room the character keeps its real place in every view
        val moves = fullBody || area.ready
        val x = if (moves) walkX else 0f
        val z = avatarZ + if (moves) walkZ else 0f
        a.apply(shown, headYaw, headPitch, headRoll, body, x, z, 1f - exp(-dt * 14f), face != null)
    }

    private fun buildScene() {
        val loader = AssetLoader(engine, UbershaderProvider(engine), EntityManager.get())
        fun load(boxes: List<FloatArray>) = loader.createAsset(Room.glb(boxes))!!.also {
            ResourceLoader(engine).loadResources(it)
            it.releaseSourceData()
            scene.addEntities(it.entities)
        }
        defaultFloor = load(Room.floor)
        defaultWalls = load(Room.defaultWalls)
        walls = Walls(engine, scene, loader)

        // furniture: the model is in its own units, so scale it to meters and push it behind the character
        runCatching {
            val bytes = assets.open("room.glb").use { it.readBytes() }
            val buffer = java.nio.ByteBuffer.allocateDirect(bytes.size).put(bytes)
            buffer.flip()
            val model = loader.createAsset(buffer)!!
            ResourceLoader(engine).loadResources(model)
            model.releaseSourceData()
            val tm = engine.transformManager
            tm.setTransform(tm.getInstance(model.root), floatArrayOf(
                .27f, 0f, 0f, 0f, 0f, .27f, 0f, 0f, 0f, 0f, .27f, 0f, 0f, 0f, -2f, 1f))
            scene.addEntities(model.entities)
            furniture = model
        }.onFailure { message("تعذر تحميل الغرفة: ${it.message}") }

        runCatching { avatar = Avatar(this, engine, scene, loader) }
            .onFailure { message("تعذر تحميل الشخصية: ${it.message}") }

        val sun = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.SUN)
            .color(1f, .95f, .88f).intensity(80000f)
            .direction(-.4f, -.8f, -.45f).castShadows(true)
            .build(engine, sun)
        scene.addEntity(sun)
        scene.indirectLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(.8f, .85f, 1f)).intensity(25000f).build(engine)
        scene.skybox = Skybox.Builder().color(.01f, .012f, .02f, 1f).build(engine)
    }

    private fun draw(chain: SwapChain, w: Int, h: Int, time: Long) {
        view.viewport = Viewport(0, 0, w, h)
        camera.setProjection(45.0, w.toDouble() / h, .1, 100.0, Camera.Fov.VERTICAL)
        if (renderer.beginFrame(chain, time)) {
            renderer.render(view)
            renderer.setPresentationTime(time)
            renderer.endFrame()
        }
    }

    override fun doFrame(time: Long) {
        Choreographer.getInstance().postFrameCallback(this)
        animate(time)
        // small tremors are ignored, larger turns are followed gently
        fun settle(now: Float, goal: Float): Float {
            val gap = goal - now
            return if (abs(gap) < .04f) now else now + (gap - sign(gap) * .04f) * .05f
        }
        camYaw = settle(camYaw, headYaw)
        camPitch = settle(camPitch, headPitch)
        val cy = if (headCamera) yaw - camYaw * .8f else yaw
        val cp = if (headCamera) pitch + camPitch * .5f else pitch
        val now = SystemClock.uptimeMillis()
        if (now - lastSkeleton > 80) {
            lastSkeleton = now
            skeleton.rate = tracker?.rate ?: 0
            skeleton.show(tracker?.frame, tracker?.marks?.takeIf { now - it.time < 500 })
        }
        director.update(tracker?.pose?.takeIf { SystemClock.uptimeMillis() - it.time < 500 },
            SystemClock.uptimeMillis())?.let { message(it) }

        // where the chosen virtual camera wants to be
        val head = avatar?.headPosition() ?: floatArrayOf(0f, 1.6f, avatarZ)
        var tx = 0.0
        var ty = if (fullBody) 1.0 else 1.5
        var tz = avatarZ.toDouble()
        // with a measured space the character walks further, so the camera follows
        if (area.ready) {
            tx = walkX * .7
            tz += walkZ * .5
        }
        var around = cy
        var up = cp
        var far = dist
        when (director.shot) {
            Shot.MAIN -> {}
            Shot.CLOSE -> {
                tx = head[0].toDouble(); ty = head[1] - .05; tz = head[2].toDouble()
                far = 1.2f; up = cp - pitch
            }
            Shot.SIDE -> {
                tx = head[0].toDouble(); tz = head[2].toDouble()
                around = cy + 1.1f; far = 3.6f
            }
        }
        val goal = doubleArrayOf(tx + sin(around) * cos(up) * far, ty + sin(up) * far, tz + cos(around) * cos(up) * far)
        val target = doubleArrayOf(tx, ty, tz)
        // glide between cameras instead of jumping
        val glide = if (placed) .12 else 1.0
        placed = true
        for (n in 0..2) {
            eye[n] += (goal[n] - eye[n]) * glide
            look[n] += (target[n] - look[n]) * glide
        }
        walls.cull(eye[0].toFloat(), eye[2].toFloat())
        camera.lookAt(eye[0], eye[1], eye[2], look[0], look[1], look[2], 0.0, 1.0, 0.0)
        val s = screen ?: return
        if (!ui.isReadyToRender) return
        draw(s, width, height, time)
        recordChain?.let {
            if (time - lastRecorded >= 32_000_000L) { lastRecorded = time; draw(it, recordWidth, recordHeight, time) }
        }
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "studio_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/VirtualStudio")
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            file = contentResolver.openFileDescriptor(uri!!, "rw")
            @Suppress("DEPRECATION")
            val r = MediaRecorder()
            recorder = r
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recordWidth = if (height > width) 720 else 1280
            recordHeight = if (height > width) 1280 else 720
            r.setVideoSize(recordWidth, recordHeight)
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(8_000_000)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(192_000)
            r.setOutputFile(file!!.fileDescriptor)
            r.prepare()
            recordChain = engine.createSwapChain(r.surface)
            r.start()
            button.text = "■ إيقاف"
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر التسجيل: ${e.message}", Toast.LENGTH_LONG).show()
            stop()
        }
    }

    private fun stop() {
        val r = recorder ?: return
        recordChain?.let { engine.destroySwapChain(it); engine.flushAndWait() }
        recordChain = null
        val saved = runCatching { r.stop() }.isSuccess
        r.release()
        recorder = null
        file?.close()
        if (!saved) uri?.let { contentResolver.delete(it, null, null) }
        else Toast.makeText(this, "حُفظ في المعرض", Toast.LENGTH_SHORT).show()
        button.text = "● تسجيل"
    }

    override fun onResume() {
        super.onResume()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onPause() {
        super.onPause()
        Choreographer.getInstance().removeFrameCallback(this)
        stop()
    }
}
