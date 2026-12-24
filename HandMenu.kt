package com.studio.virtual

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.View

// Big buttons floating over the room, pressed by holding a hand on them. Nothing here is recorded.
class HandMenu(context: Context) : View(context) {
    class Item(val title: () -> String, val action: () -> Unit)
    class Tile(val box: RectF, val title: String, val live: Boolean)

    var items = emptyList<Item>()
    var tiles = emptyList<Tile>()
    var countdown = 0
    var status = ""
    var note = ""
    var screenItems = emptyList<Item>() // what the studio screen offers
    var onScreen = false // opened by the studio button: drawn there, not over the phone
        private set
    var silent: () -> Boolean = { false } // no sounds while the microphone is recording
    private val active get() = if (onScreen) screenItems else items
    val progress get() = if (hover >= 0 && !fired) ((android.os.SystemClock.uptimeMillis() - since) / 1200f).coerceIn(0f, 1f) else 0f
    var open = false
        private set
    var cursorX = 0f
        private set
    var cursorY = 0f
        private set
    var hand = false
        private set
    var hover = -1
        private set
    private var since = 0L
    private var fired = false
    private var armed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()

    fun toggle(show: Boolean = !open, screen: Boolean = false) {
        open = show
        onScreen = show && screen
        hover = -1
        // wait for the hands to come down before anything can be pressed
        armed = false
        beep(ToneGenerator.TONE_PROP_BEEP)
        invalidate()
    }

    fun beep(kind: Int) { if (!silent()) tone?.startTone(kind, 150) }

    // three columns in the middle of the screen; all positions are fractions of the screen
    fun box(i: Int): RectF {
        val rows = ((active.size + 2) / 3).coerceAtLeast(1)
        val w = .9f / 3
        val h = .6f / rows
        val left = .05f + (i % 3) * w
        val top = .15f + (i / 3) * h
        return RectF(left, top, left + w, top + h)
    }

    // the cursor follows the higher hand, measured from the shoulders, so it works from anywhere in the room
    fun update(pose: Pose?, now: Long) {
        invalidate()
        if (!open) return
        hand = false
        if (pose != null && pose.visible[11] && pose.visible[12]) {
            val shoulderX = (pose.points[11][0] + pose.points[12][0]) / 2
            val shoulderY = (pose.points[11][1] + pose.points[12][1]) / 2
            val wrist = listOf(15, 16).filter { pose.visible[it] }.maxByOrNull { pose.points[it][1] }
            if (!armed) armed = wrist == null || pose.points[wrist][1] < pose.points[0][1]
            if (armed && wrist != null && pose.points[wrist][1] > shoulderY - .35f) {
                val x = (.5f + (pose.points[wrist][0] - shoulderX) / .55f * .45f)
                val y = (.45f - (pose.points[wrist][1] - shoulderY) / .4f * .3f)
                cursorX += (x - cursorX) * .35f
                cursorY += (y - cursorY) * .35f
                hand = true
            }
        }
        val at = if (hand) active.indices.firstOrNull { box(it).contains(cursorX, cursorY) } ?: -1 else -1
        if (at != hover) { hover = at; since = now; fired = false }
        if (at >= 0 && !fired && now - since > 1200) {
            fired = true
            beep(ToneGenerator.TONE_PROP_ACK)
            active[at].action()
        }
    }

    override fun onDraw(c: Canvas) {
        fun scaled(r: RectF) = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
        val unit = minOf(width, height) / 20f
        paint.textSize = unit
        for (t in tiles) {
            val r = scaled(t.box)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (t.live) 10f else 2f
            paint.color = if (t.live) 0xFFFF3030.toInt() else 0xFF808080.toInt()
            c.drawRect(r, paint)
            paint.style = Paint.Style.FILL
            paint.color = -1
            c.drawText(t.title, r.centerX(), r.bottom - unit / 2, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = -1
        paint.textSize = unit * 1.2f
        paint.setShadowLayer(6f, 0f, 0f, -16777216)
        c.drawText(status, width / 2f, height - unit * 2.4f, paint)
        c.drawText(note, width / 2f, height - unit * .8f, paint)
        paint.clearShadowLayer()
        if (countdown > 0) {
            paint.style = Paint.Style.FILL
            paint.color = -1
            paint.textSize = unit * 8
            c.drawText(countdown.toString(), width / 2f, height / 2f, paint)
        }
        if (!open || onScreen) return
        paint.style = Paint.Style.FILL
        paint.textSize = unit * 1.1f
        items.forEachIndexed { i, item ->
            val b = scaled(box(i))
            paint.color = if (i == hover) 0xDD2F6FED.toInt() else 0xAA101828.toInt()
            c.drawRoundRect(b, 24f, 24f, paint)
            if (i == hover && !fired) {
                paint.color = 0xFF40D080.toInt()
                val done = ((android.os.SystemClock.uptimeMillis() - since) / 1200f).coerceIn(0f, 1f)
                c.drawRect(b.left, b.bottom - 14, b.left + b.width() * done, b.bottom, paint)
            }
            paint.color = -1
            c.drawText(item.title(), b.centerX(), b.centerY() + unit / 3, paint)
        }
        if (hand) {
            paint.color = 0xFFFFD040.toInt()
            c.drawCircle(cursorX * width, cursorY * height, unit * .7f, paint)
        }
    }
}
