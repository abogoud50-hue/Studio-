package com.studio.virtual

import android.content.Context
import android.opengl.Matrix
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Ready Player Me rig driven by recorded human motion (anim.bin, Mixamo bone names).
// The camera chooses what the body does; the clips decide how. Arms and head follow the person.
class Avatar(context: Context, private val engine: Engine, scene: Scene, loader: AssetLoader) {
    private class Mesh(val instance: Int, val names: Array<String>, val weights: FloatArray)
    private class Clip(val frames: Array<FloatArray>) { // hips xyz, then one quaternion per bone
        val seconds = (frames.size - 1) / 30f
    }

    private val asset: FilamentAsset
    private val meshes: List<Mesh>
    private val names: Set<String>
    private val bones = listOf("Hips", "Spine", "Spine1", "Spine2", "Neck", "Head") +
        listOf("Left", "Right").flatMap { s -> listOf("Shoulder", "Arm", "ForeArm", "Hand").map { s + it } } +
        listOf("Left", "Right").flatMap { s -> listOf("UpLeg", "Leg", "Foot", "ToeBase").map { s + it } }
    private val joints = HashMap<String, Int>()
    private val restLocal = HashMap<Int, FloatArray>()
    private val restWorld = HashMap<Int, FloatArray>()
    private val align = HashMap<String, FloatArray>() // avatar rest bone direction -> clip rest direction
    private val clips: List<Clip>
    private val restHip: FloatArray
    private val restHeight = HashMap<String, Float>()
    val hasHead get() = "Head" in joints

    private var side = 0f
    private var depth = -2.3f
    private var velX = 0f
    private var velZ = 0f
    private var bodyYaw = 0f
    private var headAngle = 0f
    private var walking = false
    private var walk = 0f
    private var cycle = 0f // walk cycle position, 0..1
    private var breath = 0f
    private var crouch = 0f
    private var posture = 0 // 0 standing, 1 sitting on the floor, 2 lying
    private var wanted = 0
    private var waited = 0f
    private var lost = 0f
    private var doubt = 0f
    private var mode = 0 // what the body is doing now: 0 on its feet, 1 floor sit, 2 lying
    private var at = 0f // time inside the sit or lie clip; 0 = fully down
    private var jumpAt = -1f
    private var last: FloatArray? = null // the pose shown last frame
    private var from: FloatArray? = null // the pose being faded out after a change
    private var fade = 1f
    private var source = 0
    private var gait = 0 // 0 forward, 1 backwards, 2 to the right, 3 to the left
    private var turnWeight = 0f
    private var turnAt = 0f
    private var turnClip = 8
    private val armAim = HashMap<String, FloatArray>()
    private val armWeight = HashMap<String, Float>()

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

        val data = ByteBuffer.wrap(context.assets.open("anim.bin").use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        val count = data.int
        check(count == bones.size) { "anim.bin لا يطابق الهيكل" }
        val directions = Array(count) { floatArrayOf(data.float, data.float, data.float) }
        clips = List(data.int) { Clip(Array(data.int) { FloatArray(3 + count * 4) { data.float } }) }

        val tm = engine.transformManager
        for (n in bones + listOf("LeftHandMiddle1", "RightHandMiddle1")) {
            val e = asset.getFirstEntityByName(n)
            if (e == 0) continue
            joints[n] = e
            restLocal[e] = tm.getTransform(tm.getInstance(e), FloatArray(16))
        }
        place(0f, 0f, 0f)
        joints.values.forEach { restWorld[it] = world(it) }
        restHip = position("Hips") ?: floatArrayOf(0f, 1f, 0f)
        for (n in bones) position(n)?.let { restHeight[n] = it[1] }
        // the avatar's limbs may rest in an A pose while the clips rest in a T pose
        bones.forEachIndexed { i, n ->
            val child = when {
                n.endsWith("Shoulder") -> n.replace("Shoulder", "Arm")
                n.endsWith("ForeArm") -> n.replace("ForeArm", "Hand")
                n.endsWith("Arm") -> n.replace("Arm", "ForeArm")
                n.endsWith("Hand") -> n + "Middle1"
                n.endsWith("UpLeg") -> n.replace("UpLeg", "Leg")
                n.endsWith("Leg") -> n.replace("Leg", "Foot")
                else -> null
            } ?: return@forEachIndexed
            val a = position(n) ?: return@forEachIndexed
            val b = position(child) ?: return@forEachIndexed
            if (length(directions[i]) > .5f) align[n] = between(unit(minus(b, a)), directions[i])
        }
        asset.instance.animator.updateBoneMatrices()
    }

    // ---- vectors ----
    private fun minus(a: FloatArray, b: FloatArray) = FloatArray(3) { a[it] - b[it] }
    private fun mid(a: FloatArray, b: FloatArray) = FloatArray(3) { (a[it] + b[it]) / 2 }
    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun length(a: FloatArray) = sqrt(dot(a, a))
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun unit(a: FloatArray): FloatArray {
        val l = length(a).coerceAtLeast(1e-5f)
        return FloatArray(3) { a[it] / l }
    }
    private fun shortest(a: Float) = atan2(sin(a), cos(a))
    private fun identity() = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    // rotation matrix that turns direction a into direction b
    private fun between(a: FloatArray, b: FloatArray): FloatArray {
        val axis = cross(a, b)
        val sine = length(axis)
        val r = identity()
        if (sine > 1e-4f) Matrix.setRotateM(r, 0, Math.toDegrees(atan2(sine, dot(a, b)).toDouble()).toFloat(),
            axis[0] / sine, axis[1] / sine, axis[2] / sine)
        return r
    }

    private fun matrix(q: FloatArray, o: Int): FloatArray {
        val x = q[o]; val y = q[o + 1]; val z = q[o + 2]; val w = q[o + 3]
        return floatArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w), 0f,
            2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w), 0f,
            2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y), 0f,
            0f, 0f, 0f, 1f)
    }

    // ---- poses ----
    private fun blend(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        val out = FloatArray(a.size)
        for (i in 0 until 3) out[i] = a[i] + (b[i] - a[i]) * t
        var o = 3
        while (o < a.size) {
            val d = a[o] * b[o] + a[o + 1] * b[o + 1] + a[o + 2] * b[o + 2] + a[o + 3] * b[o + 3]
            val s = if (d < 0f) -1f else 1f
            var sum = 0f
            for (i in o until o + 4) { out[i] = a[i] + (s * b[i] - a[i]) * t; sum += out[i] * out[i] }
            val l = sqrt(sum).coerceAtLeast(1e-5f)
            for (i in o until o + 4) out[i] /= l
            o += 4
        }
        return out
    }

    private fun sample(clip: Int, seconds: Float): FloatArray {
        val frames = clips[clip].frames
        val f = (seconds * 30f).coerceIn(0f, frames.size - 1f)
        val i = f.toInt()
        return blend(frames[i], frames[min(i + 1, frames.size - 1)], f - i)
    }

    // ---- skeleton ----
    private fun world(entity: Int): FloatArray {
        val tm = engine.transformManager
        return tm.getWorldTransform(tm.getInstance(entity), FloatArray(16))
    }
    fun position(name: String) = joints[name]?.let { world(it).copyOfRange(12, 15) }
    fun headPosition() = position("Head")
    val facing get() = bodyYaw
    val gaze get() = headAngle

    // first person: the camera sits where the head is, so the head is not drawn (apply() restores it)
    fun scaleHead(size: Float) {
        val tm = engine.transformManager
        val i = tm.getInstance(joints["Head"] ?: return)
        val m = tm.getTransform(i, FloatArray(16))
        Matrix.scaleM(m, 0, size, size, size)
        tm.setTransform(i, m)
        asset.instance.animator.updateBoneMatrices()
    }
    fun missing(wanted: Collection<String>) = wanted.filter { it != "_neutral" && it !in names }

    private fun place(x: Float, y: Float, z: Float) {
        val tm = engine.transformManager
        val m = identity()
        Matrix.translateM(m, 0, x, y, z)
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    // Sets a joint's world orientation to rotation * base, at its current or a given position.
    private fun turn(entity: Int, rotation: FloatArray, base: FloatArray = world(entity), to: FloatArray? = null) {
        val tm = engine.transformManager
        val i = tm.getInstance(entity)
        val now = world(entity)
        val w = FloatArray(16)
        Matrix.multiplyMM(w, 0, rotation, 0, base, 0)
        for (n in 0 until 3) w[12 + n] = to?.get(n) ?: now[12 + n]
        w[15] = 1f
        val inverse = FloatArray(16)
        Matrix.invertM(inverse, 0, world(tm.getParent(i)), 0)
        val local = FloatArray(16)
        Matrix.multiplyMM(local, 0, inverse, 0, w, 0)
        tm.setTransform(i, local)
    }

    private fun aim(joint: String, child: String, target: FloatArray) {
        val e = joints[joint] ?: return
        val a = position(joint) ?: return
        val b = position(child) ?: return
        turn(e, between(unit(minus(b, a)), unit(target)))
    }

    private fun show(p: FloatArray) {
        val tm = engine.transformManager
        restLocal.forEach { (e, m) -> tm.setTransform(tm.getInstance(e), m) }
        place(side, 0f, depth)
        val yaw = identity()
        Matrix.rotateM(yaw, 0, Math.toDegrees(bodyYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        val offset = FloatArray(4)
        Matrix.multiplyMV(offset, 0, yaw, 0, floatArrayOf(p[0] * restHip[1], 0f, p[2] * restHip[1], 0f), 0)
        val hips = floatArrayOf(side + restHip[0] + offset[0], p[1] * restHip[1], depth + restHip[2] + offset[2])
        bones.forEachIndexed { i, name ->
            val e = joints[name] ?: return@forEachIndexed
            val delta = matrix(p, 3 + i * 4)
            val a = FloatArray(16); val r = FloatArray(16)
            Matrix.multiplyMM(a, 0, delta, 0, align[name] ?: identity(), 0)
            Matrix.multiplyMM(r, 0, yaw, 0, a, 0)
            turn(e, r, restWorld[e]!!, if (i == 0) hips else null)
        }
    }

    // nothing may sink through the floor
    private fun ground() {
        var lift = 0f
        for ((name, least) in listOf("LeftFoot" to null, "RightFoot" to null, "LeftToeBase" to null,
                "RightToeBase" to null, "Hips" to .1f, "Head" to .1f, "LeftHand" to .03f, "RightHand" to .03f)) {
            val y = position(name)?.get(1) ?: continue
            lift = max(lift, (least ?: restHeight[name] ?: 0f) - y)
        }
        if (lift > 0f) place(side, lift, depth)
    }

    fun apply(weights: Map<String, Float>, yaw: Float, pitch: Float, roll: Float,
              pose: Pose?, sideways: Float, z: Float, k: Float, faceSeen: Boolean) {
        val dt = (-ln((1f - k).coerceAtLeast(.001f)) / 14f).coerceAtMost(.1f)
        fun seen(vararg i: Int) = pose != null && i.all { pose.visible[it] }

        // ---- what does the person want to do? held half a second before it is believed ----
        lost = if (pose == null) lost + dt else 0f
        var now = if (lost > 2f) 0 else posture
        if (pose != null && seen(11, 12, 23, 24)) {
            val q = pose.points
            val trunk = unit(minus(mid(q[11], q[12]), mid(q[23], q[24])))
            now = when {
                trunk[1] < .45f && pose.height < .6f -> 2
                pose.height < .2f || (pose.height < .45f && pose.reach > .5f) -> 1
                else -> 0
            }
        }
        if (now != wanted) { wanted = now; waited = 0f } else waited += dt
        if (waited > .5f) posture = wanted

        // ---- body clips for getting down and up ----
        val sitClip = 4; val lieClip = 5
        when (mode) {
            0 -> if (jumpAt < 0f) {
                if (posture == 1) { mode = 1; at = clips[sitClip].seconds }
                if (posture == 2) { mode = 2; at = clips[lieClip].seconds }
            }
            1 -> {
                at += dt * if (posture == 1) -1.3f else 1.3f
                if (posture == 2) { mode = 2; at = 1.6f } // from the floor straight to lying
                else if (at >= clips[sitClip].seconds) mode = 0
                at = at.coerceIn(0f, clips[sitClip].seconds)
            }
            else -> {
                at += dt * if (posture == 2) -1.5f else 1.5f
                if (posture == 1 && at >= 1.6f) { mode = 1; at = 0f }
                else if (at >= clips[lieClip].seconds) mode = 0
                at = at.coerceIn(0f, clips[lieClip].seconds)
            }
        }

        // lie across the view, so the body stays visible and doesn't reach into the wall behind
        if (mode == 2) bodyYaw += shortest(1.5f - bodyYaw) * min(1f, dt * 3f)

        // ---- walking: real acceleration, and the step cycle tied to the distance covered ----
        val dx = sideways - side; val dz = z - depth
        val distance = sqrt(dx * dx + dz * dz)
        if (mode != 0 || jumpAt >= 0f || crouch > .2f) walking = false
        else if (distance > .25f) walking = true else if (distance < .06f) walking = false
        val goal = if (walking) min(.9f, distance * 1.8f) else 0f
        var ax = (if (distance > 1e-4f) dx / distance * goal else 0f) - velX
        var az = (if (distance > 1e-4f) dz / distance * goal else 0f) - velZ
        val change = sqrt(ax * ax + az * az)
        val most = 1.8f * dt
        if (change > most) { ax *= most / change; az *= most / change }
        velX += ax; velZ += az
        if (mode != 0) { velX = 0f; velZ = 0f }
        val speed = sqrt(velX * velX + velZ * velZ)
        side += velX * dt; depth += velZ * dt
        // the body keeps facing the way the person faces, so it can walk backwards or step sideways
        val ahead = velX * sin(bodyYaw) + velZ * cos(bodyYaw)
        val across = velX * cos(bodyYaw) - velZ * sin(bodyYaw)
        if (speed > .1f) {
            val sideways2 = abs(across) > abs(ahead) * if (gait >= 2) .8f else 1.25f
            gait = if (sideways2) { if (across > 0f) 3 else 2 } else if (ahead >= 0f) 0 else 1
        }
        // side steps are a jog clip at half size, so they cover half its distance
        val stride = if (gait >= 2) .85f else if (gait == 1) 1.68f else 1.77f
        cycle = (cycle + speed * dt / (stride * restHip[1])) % 1f
        walk += (min(1f, speed / .4f) - walk) * min(1f, dt * 8f)

        // ---- which way the body faces ----
        if (mode == 0) {
            var turnBy = 0f
            if (pose != null && seen(11, 12)) {
                val across = unit(minus(pose.points[12], pose.points[11]))
                turnBy = shortest(atan2(-across[2] / .7f, across[0]) - bodyYaw)
                if (abs(turnBy) < .15f) turnBy = 0f
                if (abs(turnBy) > 1.6f) { doubt += dt; if (doubt < .7f) turnBy = 0f } else doubt = 0f
            }
            val step = (turnBy * min(1f, dt * 6f)).coerceIn(-2.4f * dt, 2.4f * dt)
            bodyYaw = shortest(bodyYaw + step)
            // turning on the spot moves the feet instead of spinning on them
            val turning = speed < .1f && abs(step) > .7f * dt && dt > 0f
            if (turning) {
                if (turnWeight < .05f) { turnClip = if (step > 0f) 8 else 9; turnAt = 0f }
                turnAt = (turnAt + abs(step) / PI.toFloat() * clips[turnClip].seconds) % clips[turnClip].seconds
            }
            turnWeight += ((if (turning) 1f else 0f) - turnWeight) * min(1f, dt * 7f)
            if (faceSeen) bodyYaw = bodyYaw.coerceIn(-1.3f, 1.3f)
        }

        // ---- the body pose ----
        val height = pose?.height ?: 1f
        val deep = if (mode == 0 && height < .9f) ((.95f - height) / .45f).coerceIn(0f, 1f) else 0f
        crouch += (deep - crouch).coerceIn(-1.6f * dt, 1.6f * dt)
        if (pose != null && pose.jump > 0f && mode == 0 && jumpAt < 0f && crouch < .2f) jumpAt = 0f
        if (jumpAt >= 0f) { jumpAt += dt * 1.2f; if (jumpAt >= clips[3].seconds) jumpAt = -1f }

        val kind: Int
        var body: FloatArray
        if (mode == 1) { kind = 1; body = sample(sitClip, at) }
        else if (mode == 2 && at <= .01f && posture == 2) {
            kind = 4
            val length = clips[10].seconds
            val t = (breath * .35f) % (2f * length) // there and back, so the loop has no seam
            body = sample(10, if (t > length) 2f * length - t else t)
        }
        else if (mode == 2) { kind = 2; body = sample(lieClip, at) }
        else if (jumpAt >= 0f) { kind = 3; body = sample(3, jumpAt) }
        else {
            kind = 0
            body = sample(0, breath % clips[0].seconds)
            if (turnWeight > .01f) {
                val steps = sample(turnClip, turnAt)
                val mixed = blend(body, steps, turnWeight)
                // legs only: the upper body stays as it was
                val first = 3 + bones.indexOf("LeftUpLeg") * 4
                mixed.copyInto(body, first, first, body.size)
            }
            if (walk > .01f) {
                val clip = when (gait) { 1 -> 11; 2 -> 6; 3 -> 7; else -> 1 }
                body = blend(body, sample(clip, cycle * clips[clip].seconds), if (gait >= 2) walk * .5f else walk)
            }
            if (crouch > .001f) body = blend(body, sample(2, crouch * clips[2].seconds), min(1f, crouch * 4f))
        }
        // changing from one clip to another is always a short fade, never a snap
        val shown = if (kind == 0 && walk > .1f) 10 + gait else kind
        if (shown != source) { source = shown; from = last; fade = 0f }
        fade = min(1f, fade + dt / .35f)
        from?.let { if (fade < 1f) body = blend(it, body, fade * fade * (3f - 2f * fade)) }
        last = body
        show(body)

        breath += dt // clock of the idle loop

        // ---- arms follow the person while standing ----
        val x = floatArrayOf(cos(bodyYaw), 0f, -sin(bodyYaw))
        val n = floatArrayOf(sin(bodyYaw), 0f, cos(bodyYaw))
        for ((s, i) in listOf("Right" to 0, "Left" to 1)) {
            val tracked = mode == 0 && jumpAt < 0f && seen(11 + i, 13 + i)
            val raised = tracked && seen(15 + i) && pose!!.points[15 + i][1] > pose.points[13 + i][1]
            val goalWeight = if (!tracked) 0f else if (raised) 1f else 1f - walk
            val w = (armWeight[s] ?: 0f) + (goalWeight - (armWeight[s] ?: 0f)) * min(1f, dt * 5f)
            armWeight[s] = w
            if (w < .02f) continue
            // shoulder to elbow, then elbow to wrist
            for ((joint, child, ends) in listOf(Triple("${s}Arm", "${s}ForeArm", (11 + i) to (13 + i)),
                    Triple("${s}ForeArm", "${s}Hand", (13 + i) to (15 + i)))) {
                val a = position(joint) ?: continue
                val b = position(child) ?: continue
                val clipDirection = unit(minus(b, a))
                if (pose != null && seen(ends.first, ends.second)) {
                    val read = unit(minus(pose.points[ends.second], pose.points[ends.first]))
                    val old = armAim[joint] ?: read
                    armAim[joint] = unit(FloatArray(3) { old[it] + (read[it] - old[it]) * min(1f, dt * 12f) })
                }
                val read = armAim[joint] ?: continue
                aim(joint, child, FloatArray(3) { clipDirection[it] + (read[it] - clipDirection[it]) * w })
                // keep the end of the limb outside the torso
                val end = position(child) ?: continue
                val hips = position("Hips") ?: continue
                val neck = position("Neck") ?: continue
                if (end[1] < hips[1] - .25f || end[1] > neck[1]) continue
                val rel = minus(end, hips)
                var u = dot(rel, x) / .22f
                val v = dot(rel, n) / .17f
                if (u * u + v * v >= 1f) continue
                if (u * u + v * v < .1f) u = if (s == "Right") -1f else 1f
                val grow = 1f / sqrt(u * u + v * v)
                val safe = FloatArray(3) { hips[it] + x[it] * u * grow * .22f + n[it] * v * grow * .17f }
                safe[1] = end[1]
                aim(joint, child, minus(safe, position(joint)!!))
            }
        }

        // ---- head follows the face while on the feet ----
        headAngle += shortest((if (faceSeen) yaw else bodyYaw) - headAngle) * k
        if (mode == 0) {
            val neckTurn = shortest(headAngle - bodyYaw).coerceIn(-1.2f, 1.2f)
            for ((name, part, tilt) in listOf(Triple("Neck", .4f, .35f), Triple("Head", 1f, 1f))) {
                val e = joints[name] ?: continue
                turn(e, rotation(bodyYaw + neckTurn * part, pitch * tilt, roll * tilt), restWorld[e]!!)
            }
        }
        ground()

        val rm = engine.renderableManager
        for (m in meshes) {
            for (i in m.names.indices) m.weights[i] = weights[m.names[i]] ?: 0f
            rm.setMorphWeights(m.instance, m.weights, 0)
        }
        asset.instance.animator.updateBoneMatrices()
    }

    private fun rotation(yaw: Float, pitch: Float, roll: Float) = identity().also {
        Matrix.rotateM(it, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(it, 0, Math.toDegrees(pitch.toDouble()).toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(it, 0, Math.toDegrees(roll.toDouble()).toFloat(), 0f, 0f, 1f)
    }
}
