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

    private val body = listOf("Hips", "Spine", "Spine1", "Spine2", "LeftArm", "LeftForeArm", "LeftHand", "RightArm", "RightForeArm", "RightHand",
        "LeftUpLeg", "LeftLeg", "RightUpLeg", "RightLeg")
    private val joints = HashMap<String, Int>()
    private val restLocal = HashMap<Int, FloatArray>()
    private val smooth = HashMap<String, FloatArray>()
    private var floor = 0f
    private var side = 0f
    private var depth = 0f
    private var bodyYaw = 0f // kept when tracking drops, so the body never snaps back
    private var headAngle = 0f
    private var walking = false
    private var walk = 0f
    private var phase = 0f
    private var crouch = 1f
    private var takeoff = 0f
    private var rootY = 0f
    private var fall = 0f // vertical speed
    private var shiftX = 0f
    private var shiftZ = 0f
    private var sit = 0f  // 1 = sitting on the floor
    private var lie = 0f  // 1 = lying on the belly
    private var lieYaw = 0f
    private var lieSide = 1f // 1 on the belly, -1 on the back
    private var tip = 0f // how far the body is tipped over
    private var posture = 0 // 0 standing, 1 sitting on the floor, 2 lying
    private var wanted = 0
    private var waited = 0f
    private var sitTime = 0f
    private var lieTime = 0f
    private val rules = HumanRules(engine.transformManager)
    private var doubt = 0f // how long the camera has claimed an impossible turn
    private var crossed = false
    private val restWorld = HashMap<Int, FloatArray>()
    private var velX = 0f // walking velocity: a body can't start or stop instantly
    private var velZ = 0f
    private var dip = 0f // pelvis spring: the knees absorb a landing
    private var dipSpeed = 0f
    private var stride = .7f // metres per step, measured from the rig's legs
    private val locks = HashMap<String, FloatArray>() // x, z, strength of each planted foot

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
        restLocal.keys.forEach { restWorld[it] = world(it) }
        floor = footHeight()
        position("LeftUpLeg")?.let { hip -> position("LeftFoot")?.let { foot ->
            stride = 2f * length(minus(hip, foot)) * sin(.45f) // matches the leg swing, so feet don't skate
        } }
        asset.instance.animator.updateBoneMatrices()
    }

    private fun position(name: String) = joints[name]?.let { world(it).copyOfRange(12, 15) }
    private fun footHeight() = min(position("LeftFoot")?.get(1) ?: 0f, position("RightFoot")?.get(1) ?: 0f)

    private fun shortest(a: Float) = atan2(sin(a), cos(a)) // handles the +-180 degree seam

    private fun minus(a: FloatArray, b: FloatArray) = FloatArray(3) { a[it] - b[it] }
    private fun mid(a: FloatArray, b: FloatArray) = FloatArray(3) { (a[it] + b[it]) / 2 }
    private fun length(a: FloatArray) = sqrt(dot(a, a))
    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun unit(a: FloatArray): FloatArray {
        val l = sqrt(dot(a, a)).coerceAtLeast(1e-5f)
        return FloatArray(3) { a[it] / l }
    }
    private fun blend(key: String, from: FloatArray, to: FloatArray, k: Float): FloatArray {
        val old = smooth[key] ?: from
        val jumpAngle = acos(dot(old, to).coerceIn(-1f, 1f))
        @Suppress("NAME_SHADOWING")
        val k = if (jumpAngle * k > .15f) .15f / jumpAngle else k
        return unit(FloatArray(3) { old[it] + (to[it] - old[it]) * k }).also { smooth[key] = it }
    }

    // Rotates a joint in world space around its current position (parents must be posed first).
    // keeps a bone within a human angle of another direction
    private fun limit(base: FloatArray, v: FloatArray, degrees: Float): FloatArray {
        val a = unit(base); val b = unit(v)
        val max = Math.toRadians(degrees.toDouble()).toFloat()
        val c = dot(a, b).coerceIn(-1f, 1f)
        if (acos(c) <= max) return b
        val side = unit(FloatArray(3) { b[it] - a[it] * c })
        return FloatArray(3) { a[it] * cos(max) + side[it] * sin(max) }
    }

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

    private fun poseBody(pose: Pose?, sideways: Float, forward: Float, k: Float, faceSeen: Boolean) {
        val tm = engine.transformManager
        restLocal.forEach { (e, m) -> tm.setTransform(tm.getInstance(e), m) }
        // The body only changes place by walking there, at human speed.
        val dt = -ln((1f - k).coerceAtLeast(.001f)) / 14f
        val dx = sideways - side; val dz = forward - depth
        val distance = sqrt(dx * dx + dz * dz)
        if (posture != 0 || sit > .05f || lie > .05f) walking = false
        else if (distance > .22f) walking = true else if (distance < .05f) walking = false
        var move = floatArrayOf(0f, 0f, 0f)
        val goal = if (walking && distance > 0f) min(.9f, distance * 1.8f) else 0f
        var ax = (if (distance > 1e-4f) dx / distance * goal else 0f) - velX
        var az = (if (distance > 1e-4f) dz / distance * goal else 0f) - velZ
        val change = sqrt(ax * ax + az * az)
        val most = 1.8f * dt // acceleration limit, m/s²
        if (change > most) { ax *= most / change; az *= most / change }
        velX += ax; velZ += az
        val speed = sqrt(velX * velX + velZ * velZ)
        if (speed > .02f) {
            move = floatArrayOf(velX / speed, 0f, velZ / speed)
            side += velX * dt; depth += velZ * dt
            phase += speed * dt / stride * PI.toFloat()
        }
        walk += (min(1f, speed / .35f) - walk) * k * .6f
        place(side, 0f, depth)
        fun seen(vararg i: Int) = pose != null && i.all { pose.visible[it] }
        // A posture must be held half a second, then a fixed-length animation plays. No half-collapsed blends.
        var seenPosture = posture
        if (pose != null && seen(11, 12, 23, 24)) {
            val q = pose.points
            val trunk = unit(minus(mid(q[11], q[12]), mid(q[23], q[24])))
            seenPosture = when {
                trunk[1] < .45f && pose.height < .6f -> 2
                pose.height < .2f || (pose.height < .45f && pose.reach > .5f) -> 1
                else -> 0
            }
            if (seenPosture == 2) {
                if (lieTime == 0f) lieSide = if (cross(minus(q[12], q[11]), trunk)[1] > 0f) -1f else 1f
                lieYaw += shortest(atan2(trunk[0] * lieSide, trunk[2] * lieSide) - lieYaw) * k
            }
            if (seenPosture == 1) crossed = pose.reach < .4f
        }
        if (seenPosture != wanted) { wanted = seenPosture; waited = 0f } else waited += dt
        if (waited > .5f) posture = wanted
        fun toward(now: Float, on: Boolean, seconds: Float) =
            if (on) min(1f, now + dt / seconds) else max(0f, now - dt / seconds)
        fun ease(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        sitTime = toward(sitTime, posture == 1, 1.4f)
        lieTime = toward(lieTime, posture == 2, 1.8f)
        sit = ease(sitTime)
        lie = ease(lieTime)
        tip = ease((lieTime - .35f) / .65f)
        // while lying, read the limbs as if the person were upright; settle() tips the whole body over
        val upright = FloatArray(16)
        Matrix.setIdentityM(upright, 0)
        Matrix.rotateM(upright, 0, Math.toDegrees(lieYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(upright, 0, -90f * tip * lieSide, 1f, 0f, 0f)
        Matrix.rotateM(upright, 0, -Math.toDegrees(lieYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        val points = pose?.points?.map { q ->
            val out = FloatArray(4)
            Matrix.multiplyMV(out, 0, upright, 0, floatArrayOf(q[0], q[1], q[2], 0f), 0)
            out
        }
        fun p(i: Int) = points!![i]

        // torso: user's left shoulder (11) drives the character's right.
        // The shoulders are used even when one is hidden (side view), else the body would face front again.
        var up = floatArrayOf(0f, 1f, 0f)
        var tilt = 0f
        if (pose != null) {
            val across = unit(minus(p(12), p(11)))
            tilt = across[1]
            // z was damped by .7 in the tracker; undo that for the turning angle
            val heading = if (tip > .05f) lieYaw else atan2(-across[2] / .7f, across[0])
            var turn = shortest(heading - bodyYaw)
            // nobody flips around in an instant: such a reading must persist before it is believed
            if (abs(turn) > 1.6f && tip < .05f) { doubt += dt; if (doubt < .7f) turn = 0f } else doubt = 0f
            bodyYaw += (turn * k).coerceIn(-3f * dt, 3f * dt)
            // a visible face means the chest cannot be facing away
            if (faceSeen && tip < .05f) bodyYaw = shortest(bodyYaw).coerceIn(-1.3f, 1.3f)
            if (seen(23, 24)) up = minus(mid(p(11), p(12)), mid(p(23), p(24)))
        }
        val y = blend("up", floatArrayOf(0f, 1f, 0f), unit(up), k)
        val a = unit(floatArrayOf(cos(bodyYaw), tilt, -sin(bodyYaw)))
        val x = unit(FloatArray(3) { a[it] - y[it] * dot(a, y) })
        val n = cross(x, y)
        // spine: the bend is shared by three vertebrae and stays within human range
        joints["Hips"]?.let { turn(it, rotation(bodyYaw, 0f, 0f), restWorld[it]!!) }
        val facing = floatArrayOf(sin(bodyYaw), 0f, cos(bodyYaw))
        var lean = limit(floatArrayOf(0f, 1f, 0f), y, 60f)
        if (dot(lean, facing) < -.3f) lean = limit(floatArrayOf(0f, 1f, 0f), lean, 18f) // backwards
        listOf("Spine", "Spine1", "Spine2").forEachIndexed { index, name ->
            val e = joints[name] ?: return@forEachIndexed
            val part = (index + 1) / 3f
            val uy = unit(floatArrayOf(lean[0] * part, 1f + (lean[1] - 1f) * part, lean[2] * part))
            val ux = unit(FloatArray(3) { a[it] - uy[it] * dot(a, uy) })
            val uz = cross(ux, uy)
            turn(e, floatArrayOf(ux[0], ux[1], ux[2], 0f, uy[0], uy[1], uy[2], 0f, uz[0], uz[1], uz[2], 0f, 0f, 0f, 0f, 1f),
                restWorld[e]!!)
        }

        crouch += ((pose?.height ?: 1f) - crouch) * k
        takeoff = pose?.jump ?: 0f
        fun segment(joint: String, child: String, from: Int, to: Int) =
            aim(joint, child, if (seen(from, to)) minus(p(to), p(from)) else null, k)
        // pushes the end of a limb out of the torso
        fun keepOut(joint: String, child: String, rx: Float, rz: Float, outward: Float) {
            val to = position(child) ?: return
            val from = position(joint) ?: return
            val hips = position("Hips") ?: return
            val neck = position("Neck") ?: return
            if (to[1] < hips[1] - .25f || to[1] > neck[1]) return
            val rel = minus(to, hips)
            var lx = dot(rel, x) / rx
            val lz = dot(rel, n) / rz
            val inside = lx * lx + lz * lz
            if (inside >= 1f) return
            if (inside < .1f) lx = outward
            val grow = 1f / sqrt(lx * lx + lz * lz)
            val safe = FloatArray(3) { hips[it] + x[it] * lx * grow * rx + n[it] * lz * grow * rz }
            safe[1] = to[1]
            aim(joint, child, minus(safe, from), 1f)
        }
        fun arm(s: String, i: Int) {
            val outward = if (s == "Right") -1f else 1f
            val tracked = if (seen(11 + i, 13 + i)) unit(minus(p(13 + i), p(11 + i)))
                else floatArrayOf(x[0] * outward * .2f, -1f, x[2] * outward * .2f)
            val swing = sin(phase + if (s == "Right") PI.toFloat() else 0f) * .4f
            val swung = floatArrayOf(move[0] * swing + x[0] * outward * .15f, -1f, move[2] * swing + x[2] * outward * .15f)
            // a raised hand keeps following the person even while walking
            val blend = if (seen(15 + i, 13 + i) && p(15 + i)[1] > p(13 + i)[1]) 0f else walk * .8f
            aim("${s}Arm", "${s}ForeArm", FloatArray(3) { tracked[it] + (swung[it] - tracked[it]) * blend }, k)
            keepOut("${s}Arm", "${s}ForeArm", .19f, .14f, outward)
            val upper = position("${s}ForeArm")?.let { e -> position("${s}Arm")?.let { minus(e, it) } }
            aim("${s}ForeArm", "${s}Hand", if (upper != null && seen(13 + i, 15 + i))
                limit(upper, minus(p(15 + i), p(13 + i)), 145f) else null, k)
            keepOut("${s}ForeArm", "${s}Hand", .23f, .18f, outward)
            aim("${s}Hand", "${s}HandMiddle1",
                if (seen(15 + i)) minus(mid(p(17 + i), p(19 + i)), p(15 + i)) else null, k)
        }
        // Leg spread is measured from the other hip, so a mirrored or swapped camera image can't reverse it.
        fun leg(s: String, i: Int, beat: Float) {
            val outward = if (s == "Right") -1f else 1f
            val swing = sin(beat) * .45f
            val bend = max(0f, cos(beat)) * 1.1f + .08f
            fun part(joint: String, child: String, from: Int, to: Int, knee: Float) {
                var target = floatArrayOf(x[0] * outward * .04f, -1f, x[2] * outward * .04f)
                if (seen(from, to)) {
                    val v = unit(minus(p(to), p(from)))
                    val out = unit(minus(p(23 + i), p(24 - i)))
                    val spread = dot(v, out).coerceIn(-.03f, .7f) * outward
                    val ahead = dot(v, n)
                    target = floatArrayOf(x[0] * spread + n[0] * ahead, v[1], x[2] * spread + n[2] * ahead)
                }
                val step = floatArrayOf(move[0] * swing - n[0] * knee, -1f, move[2] * swing - n[2] * knee)
                // squatting and sitting come from how low the hips are, which one camera measures reliably
                val bent = ((.86f - crouch) / .15f).coerceIn(0f, 1f) * (1f - walk) * (1f - lie) * (1f - sit)
                if (bent > 0f && seen(23, 24)) {
                    val thigh = acos((2f * crouch - 1f).coerceIn(0f, 1f))
                    val shin = -acos((2f * crouch).coerceIn(.3f, 1f))
                    val angle = if (joint.endsWith("UpLeg")) thigh else shin
                    val low = floatArrayOf(x[0] * outward * .15f + n[0] * sin(angle), -cos(angle),
                        x[2] * outward * .15f + n[2] * sin(angle))
                    target = FloatArray(3) { target[it] + (low[it] - target[it]) * bent }
                }
                val thighBone = joint.endsWith("UpLeg")
                // leg direction in the forward/down plane: 0 = straight down, 90 = forward
                fun at(degrees: Float): FloatArray {
                    val r = Math.toRadians(degrees.toDouble()).toFloat()
                    return floatArrayOf(x[0] * outward * .1f + n[0] * sin(r), -cos(r), x[2] * outward * .1f + n[2] * sin(r))
                }
                if (sitTime > 0f) { // squat down first, then sit and stretch the legs
                    val down = ease(sitTime * 2f)
                    val out = ease(sitTime * 2f - 1f)
                    var key = at(if (thighBone) 92f * down else -50f * down + 135f * out)
                    if (crossed && !thighBone) {
                        val folded = floatArrayOf(-x[0] * outward - n[0] * .4f, -.05f, -x[2] * outward - n[2] * .4f)
                        key = FloatArray(3) { key[it] + (folded[it] - key[it]) * out }
                    } else if (crossed) key = FloatArray(3) { key[it] + x[it] * outward * .7f * out }
                    val w = ease(sitTime * 4f)
                    target = FloatArray(3) { target[it] + (key[it] - target[it]) * w }
                }
                if (lieTime > 0f) { // kneel, then lower the body and straighten out
                    val kneel = sin(PI.toFloat() * lieTime)
                    val key = at(if (thighBone) 10f * kneel else -85f * kneel)
                    val w = ease(lieTime * 4f)
                    target = FloatArray(3) { target[it] + (key[it] - target[it]) * w }
                }
                var wanted = FloatArray(3) { target[it] + (step[it] - target[it]) * walk }
                val down = floatArrayOf(0f, -1f, 0f)
                if (joint.endsWith("UpLeg")) {
                    wanted = limit(down, wanted, if (dot(wanted, n) < 0f) 30f else 115f)
                } else position(joint)?.let { knee -> position(joint.dropLast(3) + "UpLeg")?.let { hip ->
                    val upper = unit(minus(knee, hip))
                    wanted = limit(upper, wanted, 150f)
                    // a knee never bends forwards
                    val forward = dot(wanted, n) - dot(upper, n)
                    if (forward > 0f) wanted = unit(FloatArray(3) { wanted[it] - n[it] * forward })
                    Unit
                } }
                aim(joint, child, wanted, k)
            }
            part("${s}UpLeg", "${s}Leg", 23 + i, 25 + i, 0f)
            part("${s}Leg", "${s}Foot", 25 + i, 27 + i, bend)
        }
        arm("Right", 0); arm("Left", 1)
        leg("Right", 0, phase); leg("Left", 1, phase + PI.toFloat())
        // feet stay parallel to the floor and turn with the body
        for (name in listOf("LeftFoot", "RightFoot")) joints[name]?.let { foot ->
            restWorld[foot]?.let { if (sit < .5f && lie < .3f) turn(foot, rotation(bodyYaw, 0f, 0f), it) }
        }
    }

    private fun headRest(name: String) = (if (name == "Head") head else neck)!!.rest

    // Tips the body over when lying, then rests its lowest part on the floor.
    private fun settle(k: Float) {
        val tm = engine.transformManager
        val yaw = Math.toDegrees(lieYaw.toDouble()).toFloat()
        val m = FloatArray(16)
        fun set(x: Float, y: Float, z: Float) {
            Matrix.setIdentityM(m, 0)
            Matrix.translateM(m, 0, x, y, z)
            Matrix.rotateM(m, 0, yaw, 0f, 1f, 0f)
            Matrix.translateM(m, 0, 0f, 1f, 0f)
            Matrix.rotateM(m, 0, 90f * tip * lieSide, 1f, 0f, 0f)
            Matrix.translateM(m, 0, 0f, -1f, 0f)
            Matrix.rotateM(m, 0, -yaw, 0f, 1f, 0f)
            tm.setTransform(tm.getInstance(asset.root), m)
        }
        set(side, 0f, depth)
        // Hands never carry the body (one low hand used to hold the whole character in the air).
        // Standing rests on the feet, sitting on the pelvis, lying on the trunk; blended smoothly.
        fun height(vararg parts: Pair<String, Float>) =
            -(parts.mapNotNull { (name, t) -> position(name)?.let { it[1] - t } }.minOrNull() ?: 0f)
        val standing = height("LeftFoot" to floor, "RightFoot" to floor, "LeftLeg" to .07f, "RightLeg" to .07f)
        val seated = height("Hips" to .12f)
        val lying = height("Hips" to .12f, "Spine2" to .13f, "Head" to .11f)
        var rest = standing + (seated - standing) * sit
        rest += (lying - rest) * tip

        // weight: the body balances over whichever feet are on the floor
        val feet = listOfNotNull(position("LeftFoot"), position("RightFoot"))
        val low = feet.minOfOrNull { it[1] } ?: 0f
        val support = feet.filter { it[1] < low + .06f }
        val planted = !walking && sit < .3f && lie < .3f && support.isNotEmpty()
        val wantX = if (planted) (side - support.map { it[0] }.average().toFloat()).coerceIn(-.25f, .25f) else 0f
        val wantZ = if (planted) (depth - support.map { it[2] }.average().toFloat()).coerceIn(-.25f, .25f) else 0f
        shiftX += (wantX - shiftX) * k * .5f
        shiftZ += (wantZ - shiftZ) * k * .5f

        // gravity: falls at 9.8 m/s², never sinks into the floor
        val dt = -ln((1f - k).coerceAtLeast(.001f)) / 14f
        if (takeoff > 0f && rootY <= rest + .02f && fall <= 0f && sit < .3f && lie < .3f) fall = takeoff
        fall -= 9.8f * dt
        rootY += fall * dt
        if (rootY <= rest) {
            if (fall < -.5f) dipSpeed += fall * .45f // landing impact
            rootY = rest; fall = 0f
        }
        val step = min(dt, .033f)
        dipSpeed += (-110f * dip - 15f * dipSpeed) * step
        dip = (dip + dipSpeed * step).coerceIn(-.2f, .04f)
        val onFeet = (1f - sit) * (1f - lie)
        set(side + shiftX, rootY + dip * onFeet, depth + shiftZ)
        plantFeet(dt, rootY > rest + .02f)
    }

    // A foot on the floor stays where it landed; the knee and hip bend to make up the difference.
    private fun plantFeet(dt: Float, airborne: Boolean) {
        for ((s, beat) in listOf("Right" to phase, "Left" to phase + PI.toFloat())) {
            val foot = joints["${s}Foot"] ?: continue
            val at = position("${s}Foot") ?: continue
            val swinging = walk > .15f && cos(beat) > 0f
            val grounded = !airborne && !swinging && lie < .3f && sit < .3f && at[1] < floor + .07f - min(dip, 0f)
            val lock = locks.getOrPut(s) { floatArrayOf(at[0], at[2], 0f) }
            if (lock[2] <= 0f) { lock[0] = at[0]; lock[1] = at[2] }
            lock[2] = if (grounded) min(1f, lock[2] + dt / .08f) else max(0f, lock[2] - dt / .12f)
            // never drag a foot more than 20 cm behind the pose
            val ox = lock[0] - at[0]; val oz = lock[1] - at[2]
            val off = sqrt(ox * ox + oz * oz)
            if (off > .2f) { lock[0] = at[0] + ox * .2f / off; lock[1] = at[2] + oz * .2f / off }
            val target = floatArrayOf(at[0] + (lock[0] - at[0]) * lock[2],
                if (lie < .3f) max(at[1], floor) else at[1],
                at[2] + (lock[1] - at[2]) * lock[2])
            if (length(minus(target, at)) < .002f) continue
            val flat = world(foot)
            reach(s, target)
            val same = FloatArray(16); Matrix.setIdentityM(same, 0)
            turn(foot, same, flat) // keep the sole's direction
        }
    }

    // Two-bone inverse kinematics for one leg.
    private fun reach(s: String, target: FloatArray) {
        val upper = joints["${s}UpLeg"] ?: return
        val lower = joints["${s}Leg"] ?: return
        val hip = position("${s}UpLeg") ?: return
        val knee = position("${s}Leg") ?: return
        val foot = position("${s}Foot") ?: return
        val a = length(minus(knee, hip)); val b = length(minus(foot, knee))
        if (a < .05f || b < .05f) return
        fun inner(c: Float) = acos(((a * a + b * b - c * c) / (2f * a * b)).coerceIn(-1f, 1f))
        val wantedLength = length(minus(target, hip)).coerceIn(abs(a - b) + .01f, a + b - .002f)
        var axis = cross(unit(minus(knee, hip)), unit(minus(foot, knee)))
        if (length(axis) < .05f) axis = floatArrayOf(cos(bodyYaw), 0f, -sin(bodyYaw))
        rotate(lower, axis, inner(length(minus(foot, hip))) - inner(wantedLength))
        val from = unit(minus(position("${s}Foot") ?: return, hip))
        val to = unit(minus(target, hip))
        val swing = cross(from, to)
        if (length(swing) > 1e-4f) rotate(upper, swing, atan2(length(swing), dot(from, to)))
    }

    private fun rotate(entity: Int, axis: FloatArray, radians: Float) {
        val u = unit(axis)
        val r = FloatArray(16)
        Matrix.setRotateM(r, 0, Math.toDegrees(radians.toDouble()).toFloat(), u[0], u[1], u[2])
        turn(entity, r)
    }

    // Nothing passes through anything: hands against torso, head and each other, and leg against leg.
    private fun separate() {
        val x = floatArrayOf(cos(bodyYaw), 0f, -sin(bodyYaw))
        val n = floatArrayOf(sin(bodyYaw), 0f, cos(bodyYaw))
        fun move(joint: String, child: String, to: FloatArray) {
            val e = joints[joint] ?: return
            val from = position(joint) ?: return
            val now = position(child) ?: return
            val a = unit(minus(now, from)); val b = unit(minus(to, from))
            val axis = cross(a, b)
            val sine = sqrt(dot(axis, axis))
            if (sine < 1e-4f) return
            val r = FloatArray(16)
            Matrix.setRotateM(r, 0, Math.toDegrees(atan2(sine, dot(a, b)).toDouble()).toFloat(), axis[0], axis[1], axis[2])
            turn(e, r)
            rules.remember(e)
        }
        fun outOfBall(joint: String, child: String, centre: FloatArray, radius: Float) {
            val at = position(child) ?: return
            val d = minus(at, centre)
            if (sqrt(dot(d, d)) >= radius) return
            val u = unit(d)
            move(joint, child, FloatArray(3) { centre[it] + u[it] * radius })
        }
        fun outOfTorso(joint: String, child: String, rx: Float, rz: Float, side: Float) {
            val at = position(child) ?: return
            val hips = position("Hips") ?: return
            val neck = position("Neck") ?: return
            if (at[1] < hips[1] - .25f || at[1] > neck[1]) return
            val d = minus(at, hips)
            var u = dot(d, x) / rx
            val v = dot(d, n) / rz
            if (u * u + v * v >= 1f) return
            if (u * u + v * v < .1f) u = side
            val grow = 1f / sqrt(u * u + v * v)
            val safe = FloatArray(3) { hips[it] + x[it] * u * grow * rx + n[it] * v * grow * rz }
            safe[1] = at[1]
            move(joint, child, safe)
        }
        for ((s, side) in listOf("Right" to -1f, "Left" to 1f)) {
            outOfTorso("${s}Arm", "${s}ForeArm", .19f, .14f, side)
            outOfTorso("${s}ForeArm", "${s}Hand", .23f, .18f, side)
            outOfTorso("${s}ForeArm", "${s}HandMiddle1", .22f, .17f, side)
            position("Head")?.let { h ->
                outOfBall("${s}ForeArm", "${s}Hand", floatArrayOf(h[0], h[1] + .08f, h[2]), .17f)
            }
        }
        position("LeftHand")?.let { outOfBall("RightForeArm", "RightHand", it, .11f) }
        for ((joint, child) in listOf("UpLeg" to "Leg", "Leg" to "Foot")) {
            position("Left$child")?.let { outOfBall("Right$joint", "Right$child", it, .13f) }
        }
    }

    fun headPosition() = position("Head")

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
        poseBody(pose, sideways, z, k, faceSeen)
        val rm = engine.renderableManager
        for (m in meshes) {
            for (i in m.names.indices) m.weights[i] = weights[m.names[i]] ?: 0f
            rm.setMorphWeights(m.instance, m.weights, 0)
        }
        // the face gives the head's absolute direction; without it the head follows the body
        headAngle += shortest((if (faceSeen) yaw else bodyYaw) - headAngle) * k
        val neckTurn = shortest(headAngle - bodyYaw).coerceIn(-1.2f, 1.2f) // about 70 degrees each way
        joints["Neck"]?.let { turn(it, rotation(bodyYaw + neckTurn * .4f, pitch * .35f, roll * .35f), headRest("Neck")) }
        joints["Head"]?.let { turn(it, rotation(bodyYaw + neckTurn, pitch - (if (lieSide > 0f) .6f * tip else 0f), roll), headRest("Head")) }
        val dt = -ln((1f - k).coerceAtLeast(.001f)) / 14f
        rules.constrain(joints, restLocal, dt)
        separate()
        settle(k)
        asset.instance.animator.updateBoneMatrices()
    }
}
