package com.studio.virtual

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.android.TextureHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot

// The studio's own screen and its button: part of the set, so they show in the recording.
class VirtualTv(private val engine: Engine, private val scene: Scene, private val loader: AssetLoader) {
    private val buttonAt = floatArrayOf(.65f, 1.12f, .15f)
    private val image = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(image)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val texture: Texture = Texture.Builder().width(W).height(H).levels(1)
        .sampler(Texture.Sampler.SAMPLER_2D).format(Texture.InternalFormat.SRGB8_A8).build(engine)
    private val buttonOff: FilamentAsset
    private val buttonOn: FilamentAsset
    private var lit = false
    private var near = 0L
    private var fired = false
    private var lastDraw = 0L
    private var drawn: List<Any>? = null // what the screen shows now

    init {
        // frame and two legs of the screen, then the post that carries the button
        show(load(Room.glb(listOf(
            box(0f, 2.2f, -.6f, 1.5f, 1f, .06f, .02f),
            box(-.62f, .85f, -.62f, .05f, 1.7f, .05f, .08f),
            box(.62f, .85f, -.62f, .05f, 1.7f, .05f, .08f),
            box(buttonAt[0], .52f, buttonAt[2], .05f, 1.04f, .05f, .08f),
            box(buttonAt[0], 1.05f, buttonAt[2], .18f, .04f, .18f, .25f)
        ))))
        buttonOff = load(Room.glb(listOf(box(buttonAt[0], buttonAt[1], buttonAt[2], .12f, .1f, .12f, .7f, .02f, .02f))))
        buttonOn = load(Room.glb(listOf(box(buttonAt[0], buttonAt[1] - .02f, buttonAt[2], .12f, .06f, .12f, .03f, .7f, .1f))))
        show(buttonOff)

        val panel = load(panelGlb())
        show(panel)
        val renderables = engine.renderableManager
        val entity = panel.entities.first { renderables.hasComponent(it) }
        val material: MaterialInstance = renderables.getMaterialInstanceAt(renderables.getInstance(entity), 0)
        material.setParameter("baseColorMap", texture, TextureSampler(
            TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE))
    }

    // true once each time a hand rests on the button
    fun pressed(hands: List<FloatArray>, now: Long): Boolean {
        val touching = hands.any {
            hypot(it[0] - buttonAt[0], it[1] - buttonAt[1]) < .22f && abs(it[2] - buttonAt[2]) < .4f
        }
        if (!touching) { near = 0L; fired = false; return false }
        if (near == 0L) near = now
        if (fired || now - near < 500) return false
        fired = true
        return true
    }

    fun update(menu: HandMenu, live: Shot, recording: Boolean, now: Long) {
        if (now - lastDraw < 80) return
        lastDraw = now
        val on = menu.open && menu.onScreen
        if (on != lit) {
            lit = on
            scene.removeEntities((if (on) buttonOff else buttonOn).entities)
            show(if (on) buttonOn else buttonOff)
        }
        // uploading a picture is costly: only when something on it changed
        val state = listOf(on, recording, menu.countdown) + if (on) listOf(
            menu.status, live, menu.hover, menu.progress, menu.hand, menu.cursorX, menu.cursorY) + menu.screenItems.map { it.title() } else emptyList()
        if (state == drawn) return
        drawn = state
        draw(menu, on, live, recording)
        // the upload happens later, so hand Filament its own copy
        TextureHelper.setBitmap(engine, texture, 0, image.copy(Bitmap.Config.ARGB_8888, false))
    }

    private fun draw(menu: HandMenu, on: Boolean, live: Shot, recording: Boolean) {
        canvas.drawColor(if (on) 0xFF101828.toInt() else 0xFF05070C.toInt())
        paint.style = Paint.Style.FILL
        paint.color = if (recording) 0xFFFF4040.toInt() else -1
        if (menu.countdown > 0) {
            text(menu.countdown.toString(), W / 2f, H * .65f, H * .5f, W.toFloat())
            return
        }
        if (!on) {
            text(if (recording) "● REC" else "الاستوديو", W / 2f, H * .48f, H * .18f, W.toFloat())
            paint.color = 0xFFB0B8C8.toInt()
            text("اضغط الزر الأحمر", W / 2f, H * .72f, H * .09f, W.toFloat())
            return
        }
        text(menu.status, W / 2f, H * .1f, H * .07f, W.toFloat())
        menu.screenItems.forEachIndexed { i, item ->
            val f = menu.box(i)
            val b = RectF(f.left * W + 8, f.top * H + 8, f.right * W - 8, f.bottom * H - 8)
            paint.color = when {
                i == menu.hover -> 0xFF2F6FED.toInt()
                i == live.ordinal -> 0xFF8A2030.toInt()
                else -> 0xFF263248.toInt()
            }
            canvas.drawRoundRect(b, 24f, 24f, paint)
            if (i == menu.hover) {
                paint.color = 0xFF40D080.toInt()
                canvas.drawRect(b.left, b.bottom - 14, b.left + b.width() * menu.progress, b.bottom, paint)
            }
            paint.color = -1
            text(item.title(), b.centerX(), b.centerY() + 14, H * .08f, b.width() - 16)
        }
        paint.color = 0xFFB0B8C8.toInt()
        text("أنزل يدك ثم ثبّتها على الخيار", W / 2f, H * .9f, H * .06f, W.toFloat())
        if (menu.hand) {
            paint.color = 0xFFFFD040.toInt()
            canvas.drawCircle(menu.cursorX * W, menu.cursorY * H, 18f, paint)
        }
    }

    private fun text(s: String, x: Float, y: Float, size: Float, room: Float) {
        paint.textSize = size
        val w = paint.measureText(s)
        if (w > room) paint.textSize = size * room / w
        canvas.drawText(s, x, y, paint)
    }

    private fun show(a: FilamentAsset) = scene.addEntities(a.entities)

    private fun load(glb: ByteBuffer): FilamentAsset {
        val asset = loader.createAsset(glb)!!
        ResourceLoader(engine).loadResources(asset)
        asset.releaseSourceData()
        return asset
    }

    private fun box(x: Float, y: Float, z: Float, w: Float, h: Float, d: Float, r: Float, g: Float = r, b: Float = r) =
        floatArrayOf(x, y, z, w, h, d, r, g, b)

    // one unlit rectangle facing the front camera, with a placeholder picture that is replaced after loading
    private fun panelGlb(): ByteBuffer {
        val png = ByteArrayOutputStream().also {
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val left = -.7f; val right = .7f; val bottom = 1.75f; val top = 2.65f; val z = -.565f
        // 48 bytes of positions, 32 of texture coordinates, 12 of indices, then the png
        val length = 92 + png.size
        val padded = (length + 3) / 4 * 4
        val bin = ByteBuffer.allocate(padded).order(ByteOrder.LITTLE_ENDIAN)
        floatArrayOf(left, bottom, z, right, bottom, z, right, top, z, left, top, z).forEach { bin.putFloat(it) }
        floatArrayOf(0f, 1f, 1f, 1f, 1f, 0f, 0f, 0f).forEach { bin.putFloat(it) }
        shortArrayOf(0, 1, 2, 0, 2, 3).forEach { bin.putShort(it) }
        bin.put(png)
        var json = """{"asset":{"version":"2.0"},"extensionsUsed":["KHR_materials_unlit"],"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2,"material":0}]}],"materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0}},"extensions":{"KHR_materials_unlit":{}}}],"textures":[{"source":0}],"images":[{"bufferView":3,"mimeType":"image/png"}],"buffers":[{"byteLength":$padded}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":48},{"buffer":0,"byteOffset":48,"byteLength":32},{"buffer":0,"byteOffset":80,"byteLength":12},{"buffer":0,"byteOffset":92,"byteLength":${png.size}}],"accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3","min":[$left,$bottom,$z],"max":[$right,$top,$z]},{"bufferView":1,"componentType":5126,"count":4,"type":"VEC2"},{"bufferView":2,"componentType":5123,"count":6,"type":"SCALAR"}]}"""
        while (json.length % 4 != 0) json += " "
        val j = json.toByteArray()
        val out = ByteBuffer.allocateDirect(28 + j.size + padded).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(28 + j.size + padded)
        out.putInt(j.size).putInt(0x4E4F534A).put(j)
        out.putInt(padded).putInt(0x004E4942).put(bin.array())
        out.flip()
        return out
    }

    private companion object {
        const val W = 896
        const val H = 576
    }
}
