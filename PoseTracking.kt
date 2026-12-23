package com.studio.virtual

// 33 points in character space (mirrored, meters, hip-centred). x and depth are the estimated room position in meters.
class Pose(val points: Array<FloatArray>, val visible: BooleanArray, val x: Float, val depth: Float, val walking: Boolean, val time: Long)
