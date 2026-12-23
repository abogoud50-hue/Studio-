package com.studio.virtual

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.filament.*
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.*
import kotlin.math.*

class MainActivity : Activity(), Choreographer.FrameCallback {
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
    private var pitch = .2f
    private var dist = 7f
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
                dist = (dist / d.scaleFactor).coerceIn(2f, 9f)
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
        root.addView(button, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        setContentView(root)
    }

    private fun buildScene() {
        val loader = AssetLoader(engine, UbershaderProvider(engine), EntityManager.get())
        val asset = loader.createAsset(Room.glb())!!
        ResourceLoader(engine).loadResources(asset)
        asset.releaseSourceData()
        scene.addEntities(asset.entities)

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
        camera.lookAt(
            (sin(yaw) * cos(pitch) * dist).toDouble(), 1.2 + sin(pitch) * dist,
            -1.0 + cos(yaw) * cos(pitch) * dist,
            0.0, 1.2, -1.0, 0.0, 1.0, 0.0)
        val s = screen ?: return
        if (!ui.isReadyToRender) return
        draw(s, width, height, time)
        recordChain?.let { draw(it, 1920, 1080, time) }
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
            r.setVideoSize(1920, 1080)
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(16_000_000)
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
