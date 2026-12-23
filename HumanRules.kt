package com.studio.virtual

import com.google.android.filament.TransformManager
import kotlin.math.*

// Final gate for every joint, whatever the camera claims: range of motion, top speed and weight.
class HumanRules(private val tm: TransformManager) {
    // max degrees away from the rest pose, max radians per second
    private class Limit(val range: Float, val speed: Float)
    private val limits = mapOf(
        "Hips" to Limit(180f, 2.5f), "Spine" to Limit(25f, 2f), "Spine1" to Limit(25f, 2f), "Spine2" to Limit(25f, 2f),
        "Neck" to Limit(35f, 2.5f), "Head" to Limit(45f, 3f),
        "Arm" to Limit(165f, 5f), "ForeArm" to Limit(145f, 6f), "Hand" to Limit(55f, 5f),
        "UpLeg" to Limit(120f, 4f), "Leg" to Limit(150f, 5f), "Foot" to Limit(40f, 4f))
    private val shown = HashMap<Int, FloatArray>()

    fun constrain(joints: Map<String, Int>, rest: Map<Int, FloatArray>, dt: Float) {
        for ((name, e) in joints) {
            val limit = limits[name.removePrefix("Left").removePrefix("Right")] ?: continue
            val base = rest[e] ?: continue
            val i = tm.getInstance(e)
            val local = tm.getTransform(i, FloatArray(16))
            var target = quat(local)
            val r = quat(base)
            val max = Math.toRadians(limit.range.toDouble()).toFloat()
            val away = angle(r, target)
            if (away > max) target = slerp(r, target, max / away)
            val old = shown[e] ?: target
            val gap = angle(old, target)
            // ease in like a limb with mass, never faster than a person; ignore tiny tremors
            val step = if (gap < .012f) 0f else min(gap * min(1f, dt * 14f), limit.speed * dt)
            val q = if (gap < 1e-4f) old else slerp(old, target, step / gap)
            shown[e] = q
            write(i, local, q)
        }
    }

    // keeps a collision correction, so the next frame starts from the corrected joint
    fun remember(e: Int) { shown[e] = quat(tm.getTransform(tm.getInstance(e), FloatArray(16))) }

    private fun length(m: FloatArray, c: Int) = sqrt(m[c] * m[c] + m[c + 1] * m[c + 1] + m[c + 2] * m[c + 2])

    private fun quat(m: FloatArray): FloatArray {
        val a = length(m, 0); val b = length(m, 4); val c = length(m, 8)
        val m00 = m[0] / a; val m10 = m[1] / a; val m20 = m[2] / a
        val m01 = m[4] / b; val m11 = m[5] / b; val m21 = m[6] / b
        val m02 = m[8] / c; val m12 = m[9] / c; val m22 = m[10] / c
        val t = m00 + m11 + m22
        val q = when {
            t > 0 -> { val s = sqrt(t + 1f) * 2; floatArrayOf((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, s / 4) }
            m00 > m11 && m00 > m22 -> { val s = sqrt(1f + m00 - m11 - m22) * 2; floatArrayOf(s / 4, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s) }
            m11 > m22 -> { val s = sqrt(1f + m11 - m00 - m22) * 2; floatArrayOf((m01 + m10) / s, s / 4, (m12 + m21) / s, (m02 - m20) / s) }
            else -> { val s = sqrt(1f + m22 - m00 - m11) * 2; floatArrayOf((m02 + m20) / s, (m12 + m21) / s, s / 4, (m10 - m01) / s) }
        }
        return q
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
    private fun angle(a: FloatArray, b: FloatArray) = 2f * acos(abs(dot(a, b)).coerceAtMost(1f))

    private fun slerp(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        var d = dot(a, b)
        val sign = if (d < 0) -1f else 1f
        d = abs(d).coerceAtMost(1f)
        val o = acos(d)
        val wa = if (o < 1e-3f) 1f - t else sin((1f - t) * o) / sin(o)
        val wb = (if (o < 1e-3f) t else sin(t * o) / sin(o)) * sign
        val q = FloatArray(4) { a[it] * wa + b[it] * wb }
        val l = sqrt(dot(q, q))
        return FloatArray(4) { q[it] / l }
    }

    private fun write(i: Int, old: FloatArray, q: FloatArray) {
        val (x, y, z, w) = q
        val a = length(old, 0); val b = length(old, 4); val c = length(old, 8)
        tm.setTransform(i, floatArrayOf(
            (1 - 2 * (y * y + z * z)) * a, 2 * (x * y + z * w) * a, 2 * (x * z - y * w) * a, 0f,
            2 * (x * y - z * w) * b, (1 - 2 * (x * x + z * z)) * b, 2 * (y * z + x * w) * b, 0f,
            2 * (x * z + y * w) * c, 2 * (y * z - x * w) * c, (1 - 2 * (x * x + y * y)) * c, 0f,
            old[12], old[13], old[14], 1f))
    }

}
