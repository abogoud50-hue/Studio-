package com.studio.virtual

import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader

// Studio sets built from boxes: x, y, z, width, height, depth, r, g, b (linear colours).
class Backdrops(private val engine: Engine, private val scene: Scene, private val loader: AssetLoader) {
    private val titles = arrayOf("الأصلية", "أخبار", "بودكاست", "ألعاب")
    private val sets = arrayOfNulls<FilamentAsset>(titles.size)
    private var index = 0

    val title get() = titles[index]
    val custom get() = index != 0 // the original room is hidden behind any other set

    fun next() {
        sets[index]?.let { scene.removeEntities(it.entities) }
        index = (index + 1) % titles.size
        if (index == 0) return
        val asset = sets[index] ?: build(index).also { sets[index] = it }
        scene.addEntities(asset.entities)
    }

    private fun build(which: Int): FilamentAsset {
        val boxes = when (which) {
            1 -> news()
            2 -> podcast()
            else -> games()
        }
        val asset = loader.createAsset(Room.glb(boxes))!!
        ResourceLoader(engine).loadResources(asset)
        asset.releaseSourceData()
        return asset
    }

    private fun box(x: Float, y: Float, z: Float, w: Float, h: Float, d: Float, r: Float, g: Float, b: Float) =
        floatArrayOf(x, y, z, w, h, d, r, g, b)

    // floor, far wall and two side walls, the same size as the original room
    private fun shell(floor: FloatArray, wall: FloatArray) = mutableListOf(
        box(0f, -.05f, 0f, 10f, .1f, 8f, floor[0], floor[1], floor[2]),
        box(0f, 2f, -4f, 10f, 4f, .1f, wall[0], wall[1], wall[2]),
        box(-5f, 2f, 0f, .1f, 4f, 8f, wall[0], wall[1], wall[2]),
        box(5f, 2f, 0f, .1f, 4f, 8f, wall[0], wall[1], wall[2]))

    private fun news() = shell(floatArrayOf(.02f, .025f, .04f), floatArrayOf(.01f, .03f, .12f)).apply {
        add(box(0f, 2.1f, -3.9f, 4.2f, 2f, .06f, .03f, .1f, .35f))
        add(box(0f, .9f, -3.85f, 4.4f, .14f, .06f, .6f, .02f, .02f))
        for (x in floatArrayOf(-2.5f, -1.7f, 1.7f, 2.5f)) add(box(x, 2f, -3.8f, .08f, 3.2f, .06f, .4f, .6f, .9f))
        // the desk stands behind the presenter
        add(box(0f, .45f, -1.5f, 2.4f, .9f, .6f, .05f, .06f, .09f))
        add(box(0f, .93f, -1.5f, 2.6f, .06f, .7f, .5f, .52f, .55f))
        add(box(0f, .55f, -1.18f, 2.2f, .1f, .03f, .6f, .02f, .02f))
    }

    private fun podcast() = shell(floatArrayOf(.12f, .06f, .025f), floatArrayOf(.05f, .03f, .025f)).apply {
        // acoustic foam tiles in two shades
        for (i in 0..6) for (j in 0..3) {
            val s = if ((i + j) % 2 == 0) .02f else .06f
            add(box(-1.8f + i * .6f, .9f + j * .6f, -3.9f, .56f, .56f, .1f, s, s, s))
        }
        for (x in floatArrayOf(-1.7f, 1.7f)) {
            add(box(x, .7f, -2.2f, .05f, 1.4f, .05f, .03f, .03f, .03f))
            add(box(x, 1.55f, -2.2f, .35f, .35f, .35f, .9f, .55f, .15f))
        }
        add(box(0f, 3.4f, -3.85f, 1f, .25f, .06f, .7f, .02f, .02f))
    }

    private fun games() = shell(floatArrayOf(.02f, .01f, .04f), floatArrayOf(.04f, .01f, .09f)).apply {
        // neon lines
        add(box(0f, 3.1f, -3.9f, 5f, .07f, .05f, .9f, .05f, .5f))
        add(box(0f, .25f, -3.9f, 5f, .07f, .05f, .02f, .8f, .9f))
        for (x in floatArrayOf(-2.5f, 2.5f)) add(box(x, 1.7f, -3.9f, .07f, 2.8f, .05f, .02f, .8f, .9f))
        // shelves with colourful boxes
        for (y in floatArrayOf(1f, 1.8f)) {
            add(box(-1.5f, y, -3.75f, 1.4f, .05f, .3f, .1f, .1f, .12f))
            add(box(-1.95f, y + .2f, -3.75f, .25f, .35f, .2f, .8f, .1f, .05f))
            add(box(-1.55f, y + .15f, -3.75f, .2f, .25f, .2f, .05f, .6f, .15f))
            add(box(-1.15f, y + .18f, -3.75f, .3f, .3f, .2f, .9f, .6f, .02f))
        }
        // arcade machine
        add(box(1.6f, .8f, -2.8f, .7f, 1.6f, .6f, .03f, .03f, .2f))
        add(box(1.6f, 1.2f, -2.48f, .55f, .45f, .04f, .1f, .8f, .7f))
        add(box(1.6f, .85f, -2.42f, .7f, .08f, .2f, .8f, .05f, .3f))
    }
}
