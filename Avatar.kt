package com.studio.virtual

import android.content.Context
import android.opengl.Matrix
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer
import kotlin.math.*

// Ready Player Me rig: morph targets with ARKit names, Mixamo-style bone names.
class Avatar(context: Context, private val engine: Engine, scene: Scene, loader: AssetLoader) {
    private class Mesh(val instance: Int, val names: Array<String>, val weights: FloatArray)
    private class Bone(val instance: Int, val parentInverse: FloatArray, val rest: FloatArray)

    private val asset: FilamentAsset
    private val meshes: List<Mesh>
    private val head: Bone?
    private val neck: Bone?
    private val names: Set<String>
    val hasHead get() = head != null

    init {
        val bytes = context.assets.open("avatar.glb").use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes)
        buffer.flip()
        asset = loader.createAsset(buffer) ?: error("avatar.glb غير صالح")
        ResourceLoader(engine).loadResources(asset)

        val rm = engine.renderableManager
        meshes = asset.entities.filter { rm.hasComponent(it) }.mapNotNull {
            val n = asset.getMorphTargetNames(it)
            if (n.isEmpty()) null else Mesh(rm.getInstance(it), n, FloatArray(n.size))
        }
        names = meshes.flatMap { it.names.asList() }.toSet()
        asset.releaseSourceData()
        scene.addEntities(asset.entities)

        val tm = engine.transformManager
        val place = FloatArray(16)
        Matrix.setIdentityM(place, 0)
        Matrix.translateM(place, 0, 0f, 0f, -2.3f) // behind the table
        tm.setTransform(tm.getInstance(asset.root), place)

        lowerArm("LeftArm", "LeftForeArm")
        lowerArm("RightArm", "RightForeArm")
        head = bone("Head")
        neck = bone("Neck")
        asset.instance.animator.updateBoneMatrices()
    }

    fun missing(wanted: Collection<String>) = wanted.filter { it != "_neutral" && it !in names }

    private fun world(entity: Int): FloatArray {
        val tm = engine.transformManager
        return tm.getWorldTransform(tm.getInstance(entity), FloatArray(16))
    }

    private fun bone(name: String): Bone? {
        val e = asset.getFirstEntityByName(name)
        if (e == 0) return null
        val tm = engine.transformManager
        val i = tm.getInstance(e)
        val inverse = FloatArray(16)
        Matrix.invertM(inverse, 0, world(tm.getParent(i)), 0)
        return Bone(i, inverse, world(e))
    }

    // Rotates a bone in world space around its own joint.
    private fun pose(b: Bone, rotation: FloatArray) {
        val x = b.rest[12]; val y = b.rest[13]; val z = b.rest[14]
        val around = FloatArray(16)
        Matrix.setIdentityM(around, 0)
        Matrix.translateM(around, 0, x, y, z)
        val a = FloatArray(16)
        Matrix.multiplyMM(a, 0, around, 0, rotation, 0)
        Matrix.translateM(a, 0, -x, -y, -z)
        val w = FloatArray(16)
        Matrix.multiplyMM(w, 0, a, 0, b.rest, 0)
        val local = FloatArray(16)
        Matrix.multiplyMM(local, 0, b.parentInverse, 0, w, 0)
        engine.transformManager.setTransform(b.instance, local)
    }

    // The file is in T/A pose: point the upper arm down.
    private fun lowerArm(arm: String, fore: String) {
        val b = bone(arm) ?: return
        val f = asset.getFirstEntityByName(fore)
        if (f == 0) return
        val p = world(f)
        var dx = p[12] - b.rest[12]; var dy = p[13] - b.rest[13]; var dz = p[14] - b.rest[14]
        val l = sqrt(dx * dx + dy * dy + dz * dz)
        dx /= l; dy /= l; dz /= l
        val s = sqrt(1.04f)
        val tx = .2f * sign(dx) / s; val ty = -1f / s
        val ax = -dz * ty; val ay = dz * tx; val az = dx * ty - dy * tx
        val angle = Math.toDegrees(acos((dx * tx + dy * ty).coerceIn(-1f, 1f)).toDouble()).toFloat()
        if (abs(ax) + abs(ay) + abs(az) < 1e-4f) return
        val r = FloatArray(16)
        Matrix.setRotateM(r, 0, angle, ax, ay, az)
        pose(b, r)
    }

    private fun rotation(yaw: Float, pitch: Float, roll: Float) = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        Matrix.rotateM(it, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(it, 0, Math.toDegrees(pitch.toDouble()).toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(it, 0, Math.toDegrees(roll.toDouble()).toFloat(), 0f, 0f, 1f)
    }

    fun apply(weights: Map<String, Float>, yaw: Float, pitch: Float, roll: Float) {
        val rm = engine.renderableManager
        for (m in meshes) {
            for (i in m.names.indices) m.weights[i] = weights[m.names[i]] ?: 0f
            rm.setMorphWeights(m.instance, m.weights, 0)
        }
        neck?.let { pose(it, rotation(yaw * .35f, pitch * .35f, roll * .35f)) }
        val share = if (neck == null) 1f else .65f
        head?.let { pose(it, rotation(yaw * share, pitch * share, roll * share)) }
        asset.instance.animator.updateBoneMatrices()
    }
}
