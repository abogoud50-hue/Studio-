package com.studio.virtual

// Holds the live camera. Both hands above the head for one second opens or closes the hand menu,
// and arms crossed on the chest for two seconds stops the recording.
class Director {
    var shot = Shot.FRONT
    private var since = 0L
    private var fired = false

    private var crossedSince = 0L
    private var stopped = false

    // how far the crossed-arms hold has got: 0 none, 1 done (returned once)
    fun stopGesture(pose: Pose?, now: Long): Float {
        val crossed = pose != null && intArrayOf(11, 12, 15, 16).all { pose.visible[it] } && run {
            val p = pose.points
            val shoulders = p[11][0] - p[12][0]
            val wrists = p[15][0] - p[16][0]
            val middle = (p[11][0] + p[12][0]) / 2
            val level = (p[11][1] + p[12][1]) / 2
            // the wrists have swapped sides and both rest at chest height
            kotlin.math.abs(shoulders) > .15f && shoulders * wrists < 0f && kotlin.math.abs(wrists) > .06f &&
                intArrayOf(15, 16).all {
                    p[it][1] > level - .35f && p[it][1] < level + .1f && kotlin.math.abs(p[it][0] - middle) < .3f
                }
        }
        if (!crossed) { crossedSince = 0L; stopped = false; return 0f }
        if (crossedSince == 0L) crossedSince = now
        if (stopped) return 0f
        val done = ((now - crossedSince) / 2000f).coerceIn(0f, 1f)
        if (done >= 1f) stopped = true
        return done
    }

    fun menuGesture(pose: Pose?, now: Long): Boolean {
        val up = pose != null && intArrayOf(0, 15, 16).all { pose.visible[it] } &&
            pose.points[15][1] > pose.points[0][1] + .1f && pose.points[16][1] > pose.points[0][1] + .1f
        if (!up) { since = 0L; fired = false; return false }
        if (since == 0L) since = now
        if (fired || now - since < 1000) return false
        fired = true
        return true
    }
}
