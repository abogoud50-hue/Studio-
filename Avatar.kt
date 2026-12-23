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

    private val body = listOf("Hips", "Spine", "LeftArm", "LeftForeArm", "LeftHand", "RightArm", "RightForeArm", "RightHand",
        "LeftUpLeg", "LeftLeg", "RightUpLeg", "RightLeg")
    private val joints = HashMap<String, Int>()
    private val restLocal = HashMap<Int, FloatArray>()
    private val smooth = HashMap<String, FloatArray>()
    private var floor = 0f
    private var side = 0f
    private var depth = 0f
    private var bodyYaw = 0f // kept when tracking drops, so the body never snaps back
    private var headAngle = 0f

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
        val all = body + listOf("Neck", "Head", "LeftForeArm", "LeftHandMiddle1", "RightHandMiddle1", "LeftFoot", "RightFoot")
        for (n in all) {
            val e = asset.getFirstEntityByName(n)
            if (e != 0) {
                joints[n] = e
                restLocal[e] = tm.getTransform(tm.getInstance(e), FloatArray(16))
            }
        }
        floor = footHeight()
        asset.instance.animator.updateBoneMatrices()
    }

    private fun position(name: String) = joints[name]?.let { world(it).copyOfRange(12, 15) }
    private fun footHeight() = min(position("LeftFoot")?.get(1) ?: 0f, position("RightFoot")?.get(1) ?: 0f)

    private fun shortest(a: Float) = atan2(sin(a), cos(a)) // handles the +-180 degree seam

    private fun minus(a: FloatArray, b: FloatArray) = FloatArray(3) { a[it] - b[it] }
    private fun mid(a: FloatArray, b: FloatArray) = FloatArray(3) { (a[it] + b[it]) / 2 }
    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun unit(a: FloatArray): FloatArray {
        val l = sqrt(dot(a, a)).coerceAtLeast(1e-5f)
        return FloatArray(3) { a[it] / l }
    }
    private fun blend(key: String, from: FloatArray, to: FloatArray, k: Float): FloatArray {
        val old = smooth[key] ?: from
        return unit(FloatArray(3) { old[it] + (to[it] - old[it]) * k }).also { smooth[key] = it }
    }

    // Rotates a joint in world space around its current position (parents must be posed first).
    private fun turn(entity: Int, rotation: FloatArray, base: FloatArray = world(entity)) {
        val tm = engine.transformManager
        val i = tm.getInstance(entity)
        val at = world(entity)
        val w = FloatArray(16)
        Matrix.multiplyMM(w, 0, rotation, 0, base, 0)
        w[12] = at[12]; w[13] = at[13]; w[14] = at[14]
        val inverse = FloatArray(16)
        Matrix.invertM(inverse, 0, world(tm.getParent(i)), 0)
        val local = FloatArray(16)
        Matrix.multiplyMM(local, 0, inverse, 0, w, 0)
        tm.setTransform(i, local)
    }

    // Points the segment joint->child along the target; unseen limbs ease back to rest.
    private fun aim(joint: String, child: String, target: FloatArray?, k: Float) {
        val e = joints[joint] ?: return
        val from = position(joint) ?: return
        val to = position(child) ?: return
        val current = unit(minus(to, from))
        val wanted = blend(joint, current, target?.let { unit(it) } ?: current, k)
        val axis = cross(current, wanted)
        val sine = sqrt(dot(axis, axis))
        if (sine < 1e-4f) return
        val r = FloatArray(16)
        Matrix.setRotateM(r, 0, Math.toDegrees(atan2(sine, dot(current, wanted)).toDouble()).toFloat(),
            axis[0], axis[1], axis[2])
        turn(e, r)
    }

    private fun place(x: Float, y: Float, z: Float) {
        val tm = engine.transformManager
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        Matrix.translateM(m, 0, x, y, z)
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    private fun poseBody(pose: Pose?, sideways: Float, forward: Float, k: Float) {
        val tm = engine.transformManager
        restLocal.forEach { (e, m) -> tm.setTransform(tm.getInstance(e), m) }
        side += (sideways - side) * k * .6f
        depth += (forward - depth) * k * .4f // depth is the noisiest estimate
        place(side, 0f, depth)
        fun seen(vararg i: Int) = pose != null && i.all { pose.visible[it] }
        fun p(i: Int) = pose!!.points[i]

        // torso: user's left shoulder (11) drives the character's right.
        // The shoulders are used even when one is hidden (side view), else the body would face front again.
        var up = floatArrayOf(0f, 1f, 0f)
        var tilt = 0f
        if (pose != null) {
            val across = unit(minus(p(12), p(11)))
            tilt = across[1]
            // z was damped by .7 in the tracker; undo that for the turning angle
            bodyYaw += shortest(atan2(-across[2] / .7f, across[0]) - bodyYaw) * k
            if (seen(23, 24)) up = minus(mid(p(11), p(12)), mid(p(23), p(24)))
        }
        val y = blend("up", floatArrayOf(0f, 1f, 0f), unit(up), k)
        val a = unit(floatArrayOf(cos(bodyYaw), tilt, -sin(bodyYaw)))
        val x = unit(FloatArray(3) { a[it] - y[it] * dot(a, y) })
        val n = cross(x, y)
        // turn the whole body from the hips, then give the spine only what is left
        val turned = bodyYaw
        joints["Hips"]?.let { turn(it, rotation(turned, 0f, 0f)) }
        val torso = floatArrayOf(x[0], x[1], x[2], 0f, y[0], y[1], y[2], 0f, n[0], n[1], n[2], 0f, 0f, 0f, 0f, 1f)
        val rest = FloatArray(16)
        Matrix.multiplyMM(rest, 0, torso, 0, rotation(-turned, 0f, 0f), 0)
        joints["Spine"]?.let { turn(it, rest) }

        fun segment(joint: String, child: String, from: Int, to: Int) =
            aim(joint, child, if (seen(from, to)) minus(p(to), p(from)) else null, k)
        fun arm(s: String, i: Int) {
            segment("${s}Arm", "${s}ForeArm", 11 + i, 13 + i)
            segment("${s}ForeArm", "${s}Hand", 13 + i, 15 + i)
            aim("${s}Hand", "${s}HandMiddle1",
                if (seen(15 + i)) minus(mid(p(17 + i), p(19 + i)), p(15 + i)) else null, k)
        }
        fun leg(s: String, i: Int) {
            segment("${s}UpLeg", "${s}Leg", 23 + i, 25 + i)
            segment("${s}Leg", "${s}Foot", 25 + i, 27 + i)
        }
        arm("Right", 0); arm("Left", 1)
        leg("Right", 0); leg("Left", 1)
        place(side, floor - footHeight(), depth) // feet stay on the floor, so crouching works
    }

    private fun headRest(name: String) = (if (name == "Head") head else neck)!!.rest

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

    fun apply(weights: Map<String, Float>, yaw: Float, pitch: Float, roll: Float,
              pose: Pose?, sideways: Float, z: Float, k: Float, faceSeen: Boolean) {
        poseBody(pose, sideways, z, k)
        val rm = engine.renderableManager
        for (m in meshes) {
            for (i in m.names.indices) m.weights[i] = weights[m.names[i]] ?: 0f
            rm.setMorphWeights(m.instance, m.weights, 0)
        }
        // the face gives the head's absolute direction; without it the head follows the body
        headAngle += shortest((if (faceSeen) yaw else bodyYaw) - headAngle) * k
        joints["Neck"]?.let { turn(it, rotation(bodyYaw + shortest(headAngle - bodyYaw) * .35f, pitch * .35f, roll * .35f), headRest("Neck")) }
        joints["Head"]?.let { turn(it, rotation(headAngle, pitch, roll), headRest("Head")) }
        asset.instance.animator.updateBoneMatrices()
    }
}
