package com.studio.virtual

import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import kotlin.math.*

// The virtual floor and walls of the measured room. The room's middle sits at (0, centerZ) in the scene.
class Walls(private val engine: Engine, private val scene: Scene, private val loader: AssetLoader) {
    private class Wall(val asset: FilamentAsset, val x: Float, val z: Float, val inX: Float, val inZ: Float) {
        var shown = true
    }
    private val walls = ArrayList<Wall>()
    private var ground: FilamentAsset? = null
    private val height = 2.7f

    // another studio set covers the measured walls
    var hidden = false
        set(value) {
            field = value
            ground?.let { if (value) scene.removeEntities(it.entities) else scene.addEntities(it.entities) }
        }

    // corners are (x, distance from the phone), in the order Area.walls() gives them
    fun build(corners: List<FloatArray>, centerX: Float, centerDepth: Float, centerZ: Float) {
        walls.forEach { scene.removeEntities(it.asset.entities); loader.destroyAsset(it.asset) }
        walls.clear()
        ground?.let { scene.removeEntities(it.entities); loader.destroyAsset(it) }
        ground = null
        val floor = corners.map { floatArrayOf(it[0] - centerX, centerZ + centerDepth - it[1]) }
        if (floor.size >= 3) ground = loader.createAsset(Room.floorGlb(floor))!!.also {
            ResourceLoader(engine).loadResources(it)
            it.releaseSourceData()
            if (!hidden) scene.addEntities(it.entities)
        }
        floor.indices.forEach { i ->
            val a = floor[i]
            val b = floor[(i + 1) % floor.size]
            val length = hypot(b[0] - a[0], b[1] - a[1])
            if (length < .05f) return@forEach
            val dx = (b[0] - a[0]) / length
            val dz = (b[1] - a[1]) / length
            // two shades, so the corners are easy to see
            val shade = if (i % 2 == 0) 1f else 1.5f
            val asset = loader.createAsset(Room.glb(listOf(floatArrayOf(
                0f, 0f, 0f, length + .1f, height, .1f, .07f * shade, .1f * shade, .2f * shade))))!!
            ResourceLoader(engine).loadResources(asset)
            asset.releaseSourceData()
            // (dz, -dx) points into the room; push the slab outwards by half its thickness
            val x = (a[0] + b[0]) / 2 - dz * .05f
            val z = (a[1] + b[1]) / 2 + dx * .05f
            val tm = engine.transformManager
            tm.setTransform(tm.getInstance(asset.root), floatArrayOf(
                dx, 0f, dz, 0f, 0f, 1f, 0f, 0f, -dz, 0f, dx, 0f, x, height / 2, z, 1f))
            scene.addEntities(asset.entities)
            walls.add(Wall(asset, (a[0] + b[0]) / 2, (a[1] + b[1]) / 2, dz, -dx))
        }
    }

    // a wall between the camera and the room is hidden, like a doll's house
    fun cull(cameraX: Float, cameraZ: Float) {
        walls.forEach {
            val show = !hidden && (cameraX - it.x) * it.inX + (cameraZ - it.z) * it.inZ > 0f
            if (show != it.shown) {
                it.shown = show
                if (show) scene.addEntities(it.asset.entities) else scene.removeEntities(it.asset.entities)
            }
        }
    }
}
