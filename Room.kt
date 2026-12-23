package com.studio.virtual

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Builds the room as an in-memory GLB: one cube, scaled and coloured per node.
object Room {
    // x, y, z, width, height, depth, r, g, b (linear)
    private val boxes = listOf(
        floatArrayOf(0f, -.05f, 0f, 10f, .1f, 8f, .25f, .13f, .07f),
        floatArrayOf(0f, 2f, -4f, 10f, 4f, .1f, .07f, .10f, .20f),
        floatArrayOf(-5f, 2f, 0f, .1f, 4f, 8f, .09f, .13f, .24f),
        floatArrayOf(5f, 2f, 0f, .1f, 4f, 8f, .09f, .13f, .24f),
        floatArrayOf(0f, .02f, -1.5f, 4f, .02f, 3f, .18f, .03f, .22f),
        floatArrayOf(0f, .8f, -1.6f, 1.8f, .08f, .8f, .15f, .07f, .03f),
        floatArrayOf(-.8f, .4f, -1.6f, .08f, .8f, .7f, .02f, .02f, .03f),
        floatArrayOf(.8f, .4f, -1.6f, .08f, .8f, .7f, .02f, .02f, .03f),
        floatArrayOf(-2.6f, 2f, -3.9f, 2f, 1.2f, .08f, .01f, .05f, .30f),
        floatArrayOf(2.8f, 1f, -3.7f, 1.2f, 2f, .35f, .20f, .11f, .05f)
    )

    fun glb(): ByteBuffer {
        val faces = arrayOf(
            intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0),
            intArrayOf(0, -1, 0), intArrayOf(0, 0, 1), intArrayOf(0, 0, -1))
        val bin = ByteBuffer.allocate(648).order(ByteOrder.LITTLE_ENDIAN)
        val normals = ByteBuffer.allocate(288).order(ByteOrder.LITTLE_ENDIAN)
        val indices = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN)
        faces.forEachIndexed { f, n ->
            val a = n.indexOfFirst { it != 0 }
            val u = (a + 1) % 3
            val v = (a + 2) % 3
            val corners = arrayOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1)
            for ((s, t) in if (n[a] > 0) corners else corners.reversedArray()) {
                val p = FloatArray(3)
                p[a] = n[a] * .5f; p[u] = s * .5f; p[v] = t * .5f
                p.forEach { bin.putFloat(it) }
                n.forEach { normals.putFloat(it.toFloat()) }
            }
            intArrayOf(0, 1, 2, 0, 2, 3).forEach { indices.putShort((f * 4 + it).toShort()) }
        }
        bin.put(normals.array()).put(indices.array())

        val mats = boxes.joinToString { """{"pbrMetallicRoughness":{"baseColorFactor":[${it[6]},${it[7]},${it[8]},1],"metallicFactor":0,"roughnessFactor":0.7}}""" }
        val meshes = boxes.indices.joinToString { """{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1},"indices":2,"material":$it}]}""" }
        val nodes = boxes.indices.joinToString { val b = boxes[it]; """{"mesh":$it,"translation":[${b[0]},${b[1]},${b[2]}],"scale":[${b[3]},${b[4]},${b[5]}]}""" }
        var json = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[${boxes.indices.joinToString()}]}],"nodes":[$nodes],"meshes":[$meshes],"materials":[$mats],"buffers":[{"byteLength":648}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":288},{"buffer":0,"byteOffset":288,"byteLength":288},{"buffer":0,"byteOffset":576,"byteLength":72}],"accessors":[{"bufferView":0,"componentType":5126,"count":24,"type":"VEC3","min":[-0.5,-0.5,-0.5],"max":[0.5,0.5,0.5]},{"bufferView":1,"componentType":5126,"count":24,"type":"VEC3"},{"bufferView":2,"componentType":5123,"count":36,"type":"SCALAR"}]}"""
        while (json.length % 4 != 0) json += " "
        val j = json.toByteArray()
        val out = ByteBuffer.allocateDirect(28 + j.size + 648).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(28 + j.size + 648)
        out.putInt(j.size).putInt(0x4E4F534A).put(j)
        out.putInt(648).putInt(0x004E4942).put(bin.array())
        out.flip()
        return out
    }
}
