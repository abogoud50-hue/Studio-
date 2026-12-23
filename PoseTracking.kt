package com.studio.virtual

// 33 points in character space (mirrored, meters, hip-centred). x and depth are the estimated room position in meters.
class Pose(val points: Array<FloatArray>, val visible: BooleanArray, val x: Float, val depth: Float, val walking: Boolean,
    val height: Float, val jump: Float, val reach: Float, // hip height (1 = standing) and jump = take-off speed in m/s, 0 if not jumping
    val time: Long)

// One Euro filter: strong smoothing when still, little lag when moving fast.
class OneEuro(private val minCutoff: Float, private val beta: Float) {
    private var value = Float.NaN
    private var speed = 0f
    private fun alpha(cutoff: Float, dt: Float) = 1f / (1f + 1f / (6.2832f * cutoff * dt))
    fun filter(x: Float, dt: Float): Float {
        if (value.isNaN() || dt > .5f) { value = x; speed = 0f; return x }
        speed += ((x - value) / dt - speed) * alpha(1f, dt)
        value += (x - value) * alpha(minCutoff + beta * kotlin.math.abs(speed), dt)
        return value
    }
}
