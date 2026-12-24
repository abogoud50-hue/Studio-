package com.studio.virtual

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioManager
import android.media.ToneGenerator
import kotlin.math.*

// The real floor space, taken from 4 corners or from tape measurements. The walls are drawn around it.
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

    // hips stay this far from a real wall, so the walls are drawn this far outside the space
    private val margin = .3f
    private var target = 0f // known distance while calibrating, 0 if not calibrating
    var depthScale = store.getFloat("depthScale", 1f) // corrects the phone's distance estimate
        private set
    var onChange: () -> Unit = {}

    var capturing = false
        private set
    val calibrating get() = target > 0f
    val ready get() = shape.size >= 3
    val centerX get() = (shape.minOf { it[0] } + shape.maxOf { it[0] }) / 2
    val centerDepth get() = (shape.minOf { it[1] } + shape.maxOf { it[1] }) / 2

    init {
        shape = load()
    }

    fun start() {
        capturing = true
        target = 0f
        depthScale = 1f // corners and movement use the same raw estimate
        shape = emptyList()
        onChange()
        corners.clear()
        since = 0L
        invalidate()
    }

    fun cancel() {
        capturing = false
        target = 0f
        corners.clear()
        // bring back the space that was saved before
        shape = load()
        depthScale = store.getFloat("depthScale", 1f)
        onChange()
        invalidate()
    }

    fun clear() {
        store.edit().clear().apply()
        cancel()
    }

    // A rectangular room in metres. The phone stands against one wall, looking straight at the opposite one.
    fun setRoom(wide: Float, deep: Float, right: Float) {
        capturing = false
        corners.clear()
        val r = right - margin
        val l = right - wide + margin
        shape = listOf(floatArrayOf(l, margin), floatArrayOf(r, margin),
            floatArrayOf(r, deep - margin), floatArrayOf(l, deep - margin))
        depthScale = 1f
        save()
        target = deep / 2
        since = 0L
        onChange()
        invalidate()
    }

    private fun load() = store.getString("points", "").orEmpty().split(";").mapNotNull { text ->
        val n = text.split(",").mapNotNull { it.toFloatOrNull() }
        if (n.size == 2) floatArrayOf(n[0], n[1]) else null
    }

    private fun save() = store.edit()
        .putString("points", shape.joinToString(";") { "${it[0]},${it[1]}" })
        .putFloat("depthScale", depthScale).apply()

    // where the walls stand: the space pushed outwards by the margin, (x, depth) per corner
    fun walls(): List<FloatArray> {
        if (!ready) return emptyList()
        fun outward(a: FloatArray, b: FloatArray): FloatArray {
            val length = distance(a, b).coerceAtLeast(1e-5f)
            return floatArrayOf((b[1] - a[1]) / length, -(b[0] - a[0]) / length)
        }
        return shape.indices.map { i ->
            val p = shape[i]
            val m = outward(shape[(i + shape.size - 1) % shape.size], p)
            val n = outward(p, shape[(i + 1) % shape.size])
            val k = margin / (1f + m[0] * n[0] + m[1] * n[1]).coerceAtLeast(.3f)
            floatArrayOf(p[0] + (m[0] + n[0]) * k, p[1] + (m[1] + n[1]) * k)
        }
    }

    private fun beep(kind: Int) {
        if (tone == null) tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()
        tone?.startTone(kind, 250)
    }

    private fun distance(a: FloatArray, b: FloatArray) = hypot(a[0] - b[0], a[1] - b[1])

    // Call with every body reading. Returns a message when something happened.
    fun feed(x: Float, depth: Float, now: Long): String? {
        val p = floatArrayOf(x, depth * depthScale)
        person = p
        invalidate()
        if (calibrating) {
            if (since == 0L || distance(p, anchor) > .25f) { anchor = p; since = now; return null }
            if (now - since < 3000) return null
            val factor = target / anchor[1].coerceAtLeast(.1f)
            since = now
            // far from the expected value means the person is not standing in the middle yet
            if (factor !in .6f..1.6f) return "قف في منتصف طول الغرفة، على بعد %.1f م من الهاتف".format(target)
            depthScale = factor
            target = 0f
            save()
            beep(ToneGenerator.TONE_PROP_ACK)
            return "تمت المعايرة، جدرانك جاهزة"
        }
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
            cancel() // keep the room that was saved before
            beep(ToneGenerator.TONE_PROP_NACK)
            return "المساحة صغيرة جداً، أعد المحاولة"
        }
        shape = found
        save()
        onChange()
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
        val outline = walls()
        // fit the whole room in the square
        val across = maxOf(5f, 2.2f * (outline.maxOfOrNull { abs(it[0]) } ?: 0f), 1.1f * (outline.maxOfOrNull { it[1] } ?: 0f))
        val scale = width / across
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
