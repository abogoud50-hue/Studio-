package com.studio.virtual

enum class Shot(val title: String) { MAIN("الرئيسية"), CLOSE("الوجه"), SIDE("الجانبية") }

// Turns held arm gestures into camera cuts.
class Director {
    var shot = Shot.MAIN
    var locked = false
        private set
    private var held: String? = null
    private var since = 0L
    private var fired = false

    private fun gesture(pose: Pose): String? {
        if (!intArrayOf(0, 11, 12, 15, 16).all { pose.visible[it] }) return null
        val p = pose.points
        val head = p[0][1] + .1f
        val left = p[15]   // the user's own left wrist
        val right = p[16]
        val chest = p[11][1] - .2f
        return when {
            // the image is mirrored, so uncrossed wrists have left.x < right.x
            left[0] > right[0] + .08f && left[1] > chest && right[1] > chest && left[1] < head && right[1] < head -> "cross"
            left[1] > head && right[1] > head -> "both"
            right[1] > head -> "right"
            left[1] > head -> "left"
            else -> null
        }
    }

    // Returns a message when something changed. A gesture must be held for one second.
    fun update(pose: Pose?, now: Long): String? {
        val g = pose?.let { gesture(it) }
        if (g != held) { held = g; since = now; fired = false }
        if (g == null || fired || now - since < 1000) return null
        fired = true
        if (g == "cross") {
            locked = !locked
            return if (locked) "التبديل بالحركة مقفل" else "التبديل بالحركة مفتوح"
        }
        if (locked) return null
        shot = when (g) { "right" -> Shot.CLOSE; "left" -> Shot.SIDE; else -> Shot.MAIN }
        return "الكاميرا: ${shot.title}"
    }
}
