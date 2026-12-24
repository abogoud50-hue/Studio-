package com.studio.virtual

// Holds the live camera. Both hands above the head for one second opens or closes the hand menu.
class Director {
    var shot = Shot.FRONT
    private var since = 0L
    private var fired = false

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
