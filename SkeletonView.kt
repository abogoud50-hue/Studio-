package com.studio.virtual

import android.content.Context
import android.graphics.*
import android.view.View

class Marks(val xy: FloatArray, val seen: BooleanArray, val time: Long) // xy is 0..1 in the camera image

// Mirrored camera preview with the joints the model currently sees. Never appears in recordings.
class SkeletonView(context: Context) : View(context) {
    private var frame: Bitmap? = null
    private var marks: Marks? = null
    var rate = 0
    private val bones = intArrayOf(11, 12, 11, 13, 13, 15, 12, 14, 14, 16, 11, 23, 12, 24, 23, 24,
        23, 25, 25, 27, 24, 26, 26, 28, 27, 31, 28, 32)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 7f; textSize = 34f }

    fun show(f: Bitmap?, m: Marks?) { frame = f; marks = m; invalidate() }

    override fun onDraw(c: Canvas) {
        val b = frame ?: return
        val s = minOf(width / b.width.toFloat(), height / b.height.toFloat())
        val w = b.width * s
        val h = b.height * s
        c.save()
        c.scale(-1f, 1f, width / 2f, 0f)
        val left = (width - w) / 2
        c.drawBitmap(b, null, RectF(left, 0f, left + w, h), null)
        val m = marks
        if (m != null) {
            fun x(i: Int) = left + m.xy[i * 2] * w
            fun y(i: Int) = m.xy[i * 2 + 1] * h
            paint.color = Color.GREEN
            paint.setShadowLayer(12f, 0f, 0f, Color.GREEN)
            for (i in bones.indices step 2) {
                val a = bones[i]
                val d = bones[i + 1]
                if (m.seen[a] && m.seen[d]) c.drawLine(x(a), y(a), x(d), y(d), paint)
            }
            for (i in intArrayOf(0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28)) {
                paint.color = if (m.seen[i]) Color.WHITE else Color.RED
                c.drawCircle(x(i), y(i), 6f, paint)
            }
        }
        c.restore()

        var light = 0
        for (i in 0 until 100) {
            val p = b.getPixel((i % 10) * b.width / 10, (i / 10) * b.height / 10)
            light += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
        }
        val status = when {
            light / 100 < 55 -> "الإضاءة ضعيفة"
            m == null -> "لا أرى جسماً"
            !m.seen[27] || !m.seen[28] -> "القدمان غير واضحتين"
            !m.seen[15] || !m.seen[16] -> "اليدان غير واضحتين"
            else -> "الجسم كامل ✓"
        }
        paint.color = Color.YELLOW
        paint.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        c.drawText("$status  •  $rate/ث", 12f, height - 14f, paint)
    }
}
