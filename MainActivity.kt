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

    private var panYaw = 0f
    private var panPitch = 0f
    private var zoom = 1f
    private var liveShot = Shot.FRONT
    private lateinit var cameras: Cameras
    private lateinit var tv: VirtualTv
    private var noteUntil = 0L
    private var recordStart = 0L
    private var lastShotFrame = 0L
    private lateinit var menu: HandMenu
    private var monitor = false
    private var recordAt = 0L
    private var avatar: Avatar? = null
    private var tracker: FaceTracker? = null
    private val weights = HashMap<String, Float>()
    private var headYaw = 0f
    private var headPitch = 0f
    private var headRoll = 0f
    private var neutral: Face? = null       // head zero
    private var baseline = emptyMap<String, Float>()
    private var zeroX = 0f
    private var zeroDepth = 0f
    private var walkX = 0f
    private var walkZ = 0f
    private val director = Director()
    private lateinit var skeleton: SkeletonView
    private lateinit var area: Area
    private var lastSkeleton = 0L
    private val avatarZ = .2f
    private lateinit var walls: Walls
    private var defaultFloor: FilamentAsset? = null
    private var defaultWalls: FilamentAsset? = null
    private var furniture: FilamentAsset? = null
    private lateinit var backdrops: Backdrops
    private var checked = false
    private var lastFrame = 0L
    private var lastRecorded = 0L
    private var lastPreview = 0L
    private var videoFrames = 0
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
                zoom = (zoom * d.scaleFactor).coerceIn(.7f, 3f)
                return true
            }
        })
        surface.setOnTouchListener { _, e ->
            pinch.onTouchEvent(e)
            if (e.pointerCount == 1 && e.actionMasked == MotionEvent.ACTION_MOVE && !pinch.isInProgress) {
                panYaw = (panYaw + (e.x - lastX) * .003f).coerceIn(-1f, 1f)
                panPitch = (panPitch - (e.y - lastY) * .003f).coerceIn(-.8f, .8f)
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
                calibrate()
            }
        })
        bar.addView(Button(this).apply {
            text = "الكاميرات"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("الكاميرا المباشرة")
                    .setItems(Shot.values().map { it.title }.toTypedArray()) { _, i -> director.shot = Shot.values()[i] }
                    .show()
            }
        })
        bar.addView(Button(this).apply {
            text = "امسك الكاميرا"
            setOnClickListener {
                useFree()
                text = if (cameras.held) "ارمِ الكاميرا" else "امسك الكاميرا"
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
        menu = HandMenu(this)
        menu.items = Shot.values().map { s -> HandMenu.Item({ s.title }) { director.shot = s; menu.toggle(false) } } + listOf(
            HandMenu.Item({ if (monitor) "كاميرا واحدة" else "شاشة المخرج" }) { monitor = !monitor; menu.toggle(false) },
            recordItem(),
            HandMenu.Item({ if (cameras.held) "ارمِ الكاميرا" else "امسك الكاميرا" }) { useFree(); menu.toggle(false) },
            HandMenu.Item({ "معايرة" }) { calibrate(); menu.toggle(false) })
        // the studio screen: the five cameras and recording; it stays on while switching cameras
        menu.screenItems = Shot.values().map { s -> HandMenu.Item({ s.title }) { director.shot = s } } + recordItem() +
            HandMenu.Item({ "خلفية: ${backdrops.title}" }) { backdrops.next(); applyDecor() }
        menu.silent = { recorder != null }
        root.addView(menu)
        bar.addView(Button(this).apply {
            text = "قائمة اليد"
            setOnClickListener { menu.toggle() }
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

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startTracking()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        // ask for the microphone now too: nobody can answer a dialog from across the room
        else requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 2)
    }

    // starts after 5 seconds, stops at once
    private fun recordItem() = HandMenu.Item({ if (recorder == null) "● تسجيل" else "■ إيقاف" }) {
        if (recorder == null) recordAt = SystemClock.uptimeMillis() + 5000 else stop()
        menu.toggle(false)
    }

    private fun calibrate() {
        message("قف في مكانك، المعايرة بعد 3 ثوان")
        button.postDelayed({
            tracker?.latest?.let { neutral = it; baseline = it.scores }
            tracker?.pose?.takeIf { it.walking }?.let { zeroX = it.x; zeroDepth = it.depth }
        }, 3000)
    }

    private fun useFree() {
        if (cameras.held) cameras.throwIt(avatar?.facing ?: 0f) else cameras.grab()
        director.shot = Shot.FREE
    }

    // the measured room replaces the decorative one
    private fun showRoom() {
        val ready = area.ready
        val corners = area.walls()
        val cx = if (ready) area.centerX else 0f
        val cd = if (ready) area.centerDepth else 0f
        walls.build(corners, cx, cd, .2f)
        cameras.setRoom(corners.map { floatArrayOf(it[0] - cx, .2f + cd - it[1]) })
        applyDecor()
    }

    // the decorative room shows only when no room is measured and no other set is chosen
    private fun applyDecor() {
        val original = !area.ready && !backdrops.custom
        listOfNotNull(defaultFloor, defaultWalls, furniture).forEach {
            if (original) scene.addEntities(it.entities) else scene.removeEntities(it.entities)
        }
        walls.hidden = backdrops.custom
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

    // shown on the phone, and on the TV for someone standing across the room
    private fun message(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        if (::menu.isInitialized) { menu.note = text; noteUntil = SystemClock.uptimeMillis() + 4000 }
    }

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
        val x = walkX
        val z = avatarZ + walkZ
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
        cameras = Cameras(engine, scene, loader)
        backdrops = Backdrops(engine, scene, loader)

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

        runCatching { tv = VirtualTv(engine, scene, loader) }
            .onFailure { message("تعذر بناء الشاشة: ${it.message}") }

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

    // points the lens of one camera into one rectangle of the surface and draws it
    private fun render(which: Shot, left: Int, bottom: Int, w: Int, h: Int) {
        val shot = cameras.view(which)
        val live = which == liveShot
        // first person shows the real left and right, not the mirror image of the other cameras
        val first = which == Shot.HEAD
        if (first) avatar?.scaleHead(.001f)
        view.viewport = Viewport(left, bottom, w, h)
        val near = .05
        val far = 100.0
        val f = 1.0 / tan(Math.toRadians((shot.fov / if (live) zoom else 1f).coerceIn(20f, 110f).toDouble()) / 2)
        val m = DoubleArray(16)
        m[0] = f * h / w * if (first) -1 else 1
        m[5] = f
        m[10] = (far + near) / (near - far)
        m[11] = -1.0
        m[14] = 2 * far * near / (near - far)
        camera.setCustomProjection(m, near, far)
        view.setFrontFaceWindingInverted(first)

        // drag turns the live camera on its mount
        val e = shot.eye
        val dx = shot.look[0] - e[0]
        val dy = shot.look[1] - e[1]
        val dz = shot.look[2] - e[2]
        val overhead = which == Shot.CEILING
        val around = atan2(dx, dz) + if (live) panYaw else 0f
        val up = atan2(dy, hypot(dx, dz)) + if (live) panPitch else 0f
        val tx = if (overhead) shot.look[0] else e[0] + sin(around) * cos(up)
        val ty = if (overhead) shot.look[1] else e[1] + sin(up)
        val tz = if (overhead) shot.look[2] else e[2] + cos(around) * cos(up)
        walls.cull(e[0], e[2])
        camera.lookAt(e[0].toDouble(), e[1].toDouble(), e[2].toDouble(), tx.toDouble(), ty.toDouble(), tz.toDouble(),
            shot.up[0].toDouble(), shot.up[1].toDouble(), shot.up[2].toDouble())
        renderer.render(view)
        if (first) avatar?.scaleHead(1000f)
    }

    // the director's monitor: every camera plus the live picture
    private fun cells(wide: Boolean): List<Pair<Shot, android.graphics.RectF>> {
        if (!monitor) return emptyList()
        val columns = if (wide) 3 else 2
        val w = 1f / columns
        val h = 1f / (6 / columns)
        return (Shot.values().toList() + liveShot).mapIndexed { i, s ->
            val left = (i % columns) * w
            val top = (i / columns) * h
            s to android.graphics.RectF(left, top, left + w, top + h)
        }
    }

    // force: a video frame is drawn even when Filament advises skipping it, otherwise the video stutters
    private fun draw(chain: SwapChain, w: Int, h: Int, time: Long, tiles: List<Pair<Shot, android.graphics.RectF>>,
                     force: Boolean = false) {
        if (!renderer.beginFrame(chain, time) && !force) return
        if (tiles.isEmpty()) render(liveShot, 0, 0, w, h)
        else tiles.forEach { (s, r) ->
            render(s, (r.left * w).toInt(), ((1f - r.bottom) * h).toInt(), (r.width() * w).toInt(), (r.height() * h).toInt())
        }
        renderer.setPresentationTime(time)
        renderer.endFrame()
    }

    override fun doFrame(time: Long) {
        Choreographer.getInstance().postFrameCallback(this)
        animate(time)
        val dt = if (lastShotFrame == 0L) .016f else ((time - lastShotFrame) / 1e9f).coerceIn(0f, .05f)
        lastShotFrame = time
        val now = SystemClock.uptimeMillis()
        if (now - lastSkeleton > 80) {
            lastSkeleton = now
            skeleton.rate = tracker?.rate ?: 0
            skeleton.show(tracker?.frame, tracker?.marks?.takeIf { now - it.time < 500 })
            val seconds = (now - recordStart) / 1000
            val rec = if (recorder != null) "● REC %02d:%02d  ".format(seconds / 60, seconds % 60) else ""
            menu.status = rec + director.shot.title
            if (now > noteUntil) menu.note = ""
        }
        val pose = tracker?.pose?.takeIf { now - it.time < 500 }
        if (director.menuGesture(pose, now)) menu.toggle()
        val hold = director.stopGesture(pose, now)
        if (hold > 0f && (recorder != null || recordAt > 0L)) {
            // shown over the phone picture only, not in the video
            menu.note = "استمر للإيقاف %d%%".format((hold * 100).toInt())
            noteUntil = now + 500
            if (hold >= 1f) {
                recordAt = 0L
                menu.countdown = 0
                if (recorder != null) stop()
            }
        }
        // a few seconds to get into place before the recording starts
        if (recordAt > 0L) {
            val left = ((recordAt - now + 999) / 1000).toInt()
            if (left != menu.countdown && left > 0) menu.beep(android.media.ToneGenerator.TONE_PROP_BEEP)
            menu.countdown = left.coerceAtLeast(0)
            if (now >= recordAt) { recordAt = 0L; if (recorder == null) start() }
        }
        if (::tv.isInitialized) {
            val hands = listOfNotNull(avatar?.position("LeftHand"), avatar?.position("RightHand"))
            if (pose != null && tv.pressed(hands, now)) {
                // the sound comes before recording starts, so it is not in the video
                menu.toggle(!(menu.open && menu.onScreen), screen = true)
            }
        }
        menu.update(pose, now)
        if (::tv.isInitialized) tv.update(menu, director.shot, recorder != null, now)
        // a cut to another camera resets the operator's adjustments
        if (director.shot != liveShot) { liveShot = director.shot; panYaw = 0f; panPitch = 0f; zoom = 1f }

        val person = floatArrayOf(walkX, 0f, avatarZ + walkZ)
        val head = avatar?.headPosition() ?: floatArrayOf(person[0], 1.6f, person[2])
        val hand = avatar?.position("LeftHand") ?: floatArrayOf(person[0], 1f, person[2])
        cameras.update(person, head, hand, avatar?.facing ?: 0f, avatar?.gaze ?: 0f, headPitch + .25f, dt)

        val tiles = cells(width > height)
        menu.tiles = tiles.mapIndexed { i, (s, r) ->
            HandMenu.Tile(r, if (i == tiles.lastIndex) "مباشر: ${s.title}" else s.title, s == liveShot)
        }
        // the video frame comes first; only the live camera is recorded
        var recorded = false
        recordChain?.let {
            if (time - lastRecorded >= 30_000_000L) {
                lastRecorded = time
                draw(it, recordWidth, recordHeight, time, emptyList(), force = true)
                videoFrames++
                recorded = true
            }
        }
        // while recording, the phone picture takes turns with the video to halve the load
        if (!recorded || time - lastPreview >= 50_000_000L) screen?.takeIf { ui.isReadyToRender }?.let {
            lastPreview = time
            draw(it, width, height, time, tiles)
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
            recordStart = SystemClock.uptimeMillis()
            videoFrames = 0
            lastRecorded = 0L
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
        else {
            // shows how smooth the video really is: 30 is the target
            val fps = videoFrames * 1000f / (SystemClock.uptimeMillis() - recordStart).coerceAtLeast(1)
            Toast.makeText(this, "حُفظ في المعرض — %.0f إطاراً في الثانية".format(fps), Toast.LENGTH_LONG).show()
        }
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
