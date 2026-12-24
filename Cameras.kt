package com.studio.virtual

import android.opengl.Matrix
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import kotlin.math.*

enum class Shot(val title: String) {
    FRONT("الأمامية"), SIDE("الجانبية"), HEAD("الرأس (منظور أول)"), FREE("المتنقلة"), CEILING("السقف")
}

// where the live camera is, what it looks at, and its lens
class View3(val eye: FloatArray, val look: FloatArray, val up: FloatArray, var fov: Float)

// The five cameras of the studio: their models in the scene, and how each one is operated.
class Cameras(private val engine: Engine, private val scene: Scene, private val loader: AssetLoader) {
    private class Model(val asset: FilamentAsset) { var shown = true }
    // a fluid head: the operator speeds up and slows down smoothly, never snaps
    private class Head(var yaw: Float, var pitch: Float) {
        private var vy = 0f
        private var vp = 0f
        fun follow(y: Float, p: Float, dt: Float) {
            val turn = atan2(sin(y - yaw), cos(y - yaw))
            vy += (9f * turn - 6f * vy) * dt
            vp += (9f * (p - pitch) - 6f * vp) * dt
            yaw += vy * dt
            pitch += vp * dt
        }
    }

    private val bodies = Shot.values().map { body() }
    private val frontStand = stand()
    private val sideStand = stand()
    private val heads = arrayOf(Head(PI.toFloat(), .05f), Head(-PI.toFloat() / 2, .05f))

    // the room's limits: left, right, far, near
    private var room = floatArrayOf(-3.6f, 3.6f, -3f, 4.7f)

    // the camera without a stand
    var held = false
        private set
    private val free = floatArrayOf(-1f, .06f, 1.2f)
    private val velocity = FloatArray(3)
    private var flying = false
    private var freeYaw = 2.4f
    private var clock = 0f

    fun setRoom(corners: List<FloatArray>) {
        room = if (corners.size < 3) floatArrayOf(-3.6f, 3.6f, -3f, 4.7f) else floatArrayOf(
            corners.minOf { it[0] }, corners.maxOf { it[0] }, corners.minOf { it[1] }, corners.maxOf { it[1] })
        keepInside(free)
    }

    fun grab() { held = true; flying = false }

    fun throwIt(facing: Float) {
        if (!held) return
        held = false
        flying = true
        velocity[0] = sin(facing) * 2.2f
        velocity[1] = 1.8f
        velocity[2] = cos(facing) * 2.2f
    }

    private var head = floatArrayOf(0f, 1.6f, 0f)
    private var gaze = 0f
    private var tilt = 0f

    // once per frame: hand and head are the character's; facing is the body, gaze the head
    fun update(person: FloatArray, head: FloatArray, hand: FloatArray, facing: Float,
               gaze: Float, tilt: Float, dt: Float) {
        this.head = head
        this.gaze = gaze
        this.tilt = tilt
        clock += dt
        val frontAt = floatArrayOf((room[0] + room[1]) / 2, 1.45f, room[3] - .2f)
        val sideAt = floatArrayOf(room[1] - .2f, 1.45f, (room[2] + room[3]) / 2)
        val chest = floatArrayOf(person[0], max(.3f, head[1] - .55f), person[2])
        listOf(frontAt, sideAt).forEachIndexed { i, at ->
            val dx = chest[0] - at[0]
            val dz = chest[2] - at[2]
            heads[i].follow(atan2(dx, dz), atan2(at[1] - chest[1], hypot(dx, dz)), dt)
        }
        moveFree(person, hand, facing, dt)
    }

    // shows the models as this camera sees them, and returns its lens
    fun view(shot: Shot): View3 {
        val frontAt = floatArrayOf((room[0] + room[1]) / 2, 1.45f, room[3] - .2f)
        val sideAt = floatArrayOf(room[1] - .2f, 1.45f, (room[2] + room[3]) / 2)
        val eyes = floatArrayOf(head[0] + sin(gaze) * .12f, head[1] + .08f, head[2] + cos(gaze) * .12f)
        val ceiling = floatArrayOf((room[0] + room[1]) / 2, 2.65f, (room[2] + room[3]) / 2)

        place(bodies[0], frontAt, heads[0].yaw, heads[0].pitch, 1f, shot != Shot.FRONT)
        place(bodies[1], sideAt, heads[1].yaw, heads[1].pitch, 1f, shot != Shot.SIDE)
        place(bodies[2], floatArrayOf(eyes[0], eyes[1] + .08f, eyes[2]), gaze, tilt, .4f, shot != Shot.HEAD)
        place(bodies[3], free, freeYaw, if (flying) clock * 9f else 0f, .7f, shot != Shot.FREE)
        place(bodies[4], floatArrayOf(ceiling[0], ceiling[1] + .1f, ceiling[2]), 0f, PI.toFloat() / 2, 1f, shot != Shot.CEILING)
        place(frontStand, floatArrayOf(frontAt[0], 0f, frontAt[2]), 0f, 0f, 1f, shot != Shot.FRONT)
        place(sideStand, floatArrayOf(sideAt[0], 0f, sideAt[2]), 0f, 0f, 1f, shot != Shot.SIDE)

        // a human body is never perfectly still
        val shakeY = sin(clock * 2.3f) * .006f + sin(clock * 5.1f) * .003f
        val shakeP = sin(clock * 1.7f) * .005f + sin(clock * 4.3f) * .002f
        fun aim(at: FloatArray, yaw: Float, pitch: Float, fov: Float) = View3(at,
            floatArrayOf(at[0] + sin(yaw) * cos(pitch), at[1] - sin(pitch), at[2] + cos(yaw) * cos(pitch)),
            floatArrayOf(0f, 1f, 0f), fov)
        return when (shot) {
            Shot.FRONT -> aim(frontAt, heads[0].yaw, heads[0].pitch, 50f)
            Shot.SIDE -> aim(sideAt, heads[1].yaw, heads[1].pitch, 50f)
            Shot.HEAD -> aim(eyes, gaze + shakeY, tilt + shakeP, 75f)
            Shot.FREE -> aim(free.copyOf(), freeYaw + if (held) shakeY * 2 else 0f, if (held) shakeP * 2 else 0f, 60f)
            Shot.CEILING -> {
                val half = max(room[1] - room[0], room[3] - room[2]).coerceAtMost(7f) / 2
                View3(ceiling, floatArrayOf(ceiling[0], 0f, ceiling[2]), floatArrayOf(0f, 0f, -1f),
                    Math.toDegrees(2.0 * atan(half / 2.65f)).toFloat())
            }
        }
    }

    private fun moveFree(person: FloatArray, hand: FloatArray, facing: Float, dt: Float) {
        if (held) {
            free[0] = hand[0] + sin(facing) * .15f
            free[1] = hand[1] + .08f
            free[2] = hand[2] + cos(facing) * .15f
            freeYaw = facing
            keepInside(free)
            return
        }
        if (!flying) return // where it landed, it stays
        velocity[1] -= 9.8f * dt
        for (i in 0..2) free[i] += velocity[i] * dt
        if (keepInside(free)) { velocity[0] *= -.3f; velocity[2] *= -.3f }
        if (free[1] <= .06f) {
            free[1] = .06f
            velocity[0] *= .5f; velocity[2] *= .5f
            velocity[1] = -velocity[1] * .3f
            if (velocity[1] < .4f) {
                flying = false
                // it comes to rest looking back at the person
                freeYaw = atan2(person[0] - free[0], person[2] - free[2])
            }
        }
    }

    private fun keepInside(p: FloatArray): Boolean {
        val x = p[0].coerceIn(room[0] + .15f, room[1] - .15f)
        val z = p[2].coerceIn(room[2] + .15f, room[3] - .15f)
        val hit = x != p[0] || z != p[2]
        p[0] = x; p[2] = z
        return hit
    }

    private fun model(vararg boxes: FloatArray): Model {
        val asset = loader.createAsset(Room.glb(boxes.toList()))!!
        ResourceLoader(engine).loadResources(asset)
        asset.releaseSourceData()
        scene.addEntities(asset.entities)
        return Model(asset)
    }

    private fun box(x: Float, y: Float, z: Float, w: Float, h: Float, d: Float, r: Float, g: Float = r, b: Float = r) =
        floatArrayOf(x, y, z, w, h, d, r, g, b)

    // lens toward +z, with a viewfinder and a red power lamp
    private fun body() = model(box(0f, 0f, 0f, .16f, .13f, .22f, .18f), box(0f, 0f, .15f, .09f, .09f, .08f, .02f),
        box(0f, .09f, -.04f, .06f, .05f, .09f, .1f), box(.05f, .075f, .1f, .025f, .025f, .025f, 1f, 0f, 0f))

    private fun stand() = model(box(0f, .7f, 0f, .04f, 1.38f, .04f, .3f), box(0f, .02f, 0f, .6f, .03f, .05f, .2f),
        box(0f, .02f, 0f, .05f, .03f, .6f, .2f))

    private fun place(m: Model, at: FloatArray, yaw: Float, pitch: Float, size: Float, show: Boolean) {
        if (show != m.shown) {
            m.shown = show
            if (show) scene.addEntities(m.asset.entities) else scene.removeEntities(m.asset.entities)
        }
        val t = FloatArray(16)
        Matrix.setIdentityM(t, 0)
        Matrix.translateM(t, 0, at[0], at[1], at[2])
        Matrix.rotateM(t, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(t, 0, Math.toDegrees(pitch.toDouble()).toFloat(), 1f, 0f, 0f)
        Matrix.scaleM(t, 0, size, size, size)
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(m.asset.root), t)
    }
}
