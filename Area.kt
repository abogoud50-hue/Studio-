package com.studio.virtual

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioManager
import android.media.ToneGenerator
import kotlin.math.*

// The real floor space: the person stands in its 4 corners, and the character stays inside it.
// Points are (x, distance from the phone) in metres. Valid only while the phone does not move.
class Area(context: Context) : android.view.View(context) {
    private val store = context.getSharedPreferences("area", Context.MODE_PRIVATE)
    private var shape = emptyList<FloatArray>()
    private val corners = ArrayList<FloatArray>()
    private var anchor = floatArrayOf(0f, 0f)
    private var since = 0L
    private var person: FloatArray? = null
    private var tone: ToneGenerator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var capturing = false
        private set
    val ready get() = shape.size >= 3
    val centerX get() = (shape.minOf { it[0] } + shape.maxOf { it[0] }) / 2
    val centerDepth get() = (shape.minOf { it[1] } + shape.maxOf { it[1] }) / 2

    init {
        shape = store.getString("points", "").orEmpty().split(";").mapNotNull { text ->
            val n = text.split(",").mapNotNull { it.toFloatOrNull() }
            if (n.size == 2) floatArrayOf(n[0], n[1]) else null
        }
    }

    fun start() {
        capturing = true
        corners.clear()
        since = 0L
        invalidate()
    }

    fun cancel() {
        capturing = false
        corners.clear()
        invalidate()
    }

    fun clear() {
        shape = emptyList()
        store.edit().remove("points").apply()
        cancel()
    }

    private fun beep(kind: Int) {
        if (tone == null) tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()
        tone?.startTone(kind, 250)
    }

    private fun distance(a: FloatArray, b: FloatArray) = hypot(a[0] - b[0], a[1] - b[1])

    // Call with every body reading. Returns a message when something happened.
    fun feed(x: Float, depth: Float, now: Long): String? {
        val p = floatArrayOf(x, depth)
        person = p
        invalidate()
        if (!capturing) return null
        if (since == 0L || distance(p, anchor) > .25f) { anchor = p; since = now; return null }
        if (now - since < 2000 || corners.any { distance(it, p) < .6f }) return null
        corners.add(anchor)
        since = now
        if (corners.size < 4) {
            beep(ToneGenerator.TONE_PROP_BEEP)
            return "الزاوية ${corners.size} من 4، انتقل إلى التالية"
        }
        capturing = false
        val found = hull(corners)
        val wide = found.maxOf { it[0] } - found.minOf { it[0] }
        val deep = found.maxOf { it[1] } - found.minOf { it[1] }
        corners.clear()
        if (found.size < 3 || wide < .6f || deep < .6f) {
            beep(ToneGenerator.TONE_PROP_NACK)
            return "المساحة صغيرة جداً، أعد المحاولة"
        }
        shape = found
        store.edit().putString("points", shape.joinToString(";") { "${it[0]},${it[1]}" }).apply()
        beep(ToneGenerator.TONE_PROP_ACK)
        return "تم: العرض %.1f م × العمق %.1f م".format(wide, deep)
    }

    // convex outline of the corners (monotone chain)
    private fun hull(points: List<FloatArray>): List<FloatArray> {
        val sorted = points.sortedWith(compareBy<FloatArray> { it[0] }.thenBy { it[1] })
        fun turn(o: FloatArray, a: FloatArray, b: FloatArray) =
            (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        fun half(list: List<FloatArray>): List<FloatArray> {
            val out = ArrayList<FloatArray>()
            for (p in list) {
                while (out.size >= 2 && turn(out[out.size - 2], out[out.size - 1], p) <= 0f) out.removeAt(out.size - 1)
                out.add(p)
            }
            out.removeAt(out.size - 1)
            return out
        }
        return half(sorted) + half(sorted.asReversed())
    }

    // the nearest point inside the space
    fun clamp(x: Float, depth: Float): FloatArray {
        val p = floatArrayOf(x, depth)
        if (!ready) return p
        var inside = true
        var best = p
        var nearest = Float.MAX_VALUE
        for (i in shape.indices) {
            val a = shape[i]
            val b = shape[(i + 1) % shape.size]
            val ex = b[0] - a[0]
            val ey = b[1] - a[1]
            if (ex * (depth - a[1]) - ey * (x - a[0]) < 0f) inside = false
            val t = (((x - a[0]) * ex + (depth - a[1]) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
            val q = floatArrayOf(a[0] + ex * t, a[1] + ey * t)
            val d = distance(p, q)
            if (d < nearest) { nearest = d; best = q }
        }
        return if (inside) p else best
    }

    // small top view: the phone is at the bottom
    override fun onDraw(canvas: Canvas) {
        val points = if (capturing) corners else shape
        if (!capturing && !ready) return
        canvas.drawColor(Color.argb(150, 0, 0, 0))
        val scale = width / 5f // 5 m across
        fun px(p: FloatArray) = width / 2f + p[0] * scale
        fun py(p: FloatArray) = height - p[1] * scale
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f
        paint.color = Color.GREEN
        if (points.size > 1) {
            val path = Path()
            path.moveTo(px(points[0]), py(points[0]))
            points.drop(1).forEach { path.lineTo(px(it), py(it)) }
            if (!capturing) path.close()
            canvas.drawPath(path, paint)
        }
        paint.style = Paint.Style.FILL
        if (capturing) points.forEach { canvas.drawCircle(px(it), py(it), 9f, paint) }
        paint.color = Color.YELLOW
        person?.let { canvas.drawCircle(px(it), py(it).coerceIn(10f, height - 10f), 11f, paint) }
    }
}
