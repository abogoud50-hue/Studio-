package com.studio.virtual

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Builds the room as an in-memory GLB: one cube, scaled and coloured per node.
object Room {
    // x, y, z, width, height, depth, r, g, b (linear)
    // Shared with the web preview: x, y, z, width, height, depth, r, g, b
    private val boxes by lazy {
        val a = org.json.JSONArray(Room::class.java.getResource("/room.json")!!.readText())
        List(a.length()) { i -> FloatArray(9) { a.getJSONArray(i).getDouble(it).toFloat() } }
    }

    val floor get() = boxes.take(1)
    val defaultWalls get() = boxes.drop(1)

    // A flat floor with the outline of the measured room. Corners are (x, z) in the scene, convex.
    fun floorGlb(corners: List<FloatArray>): ByteBuffer {
        val n = corners.size
        // the triangles must face upwards whichever way round the corners go
        var area = 0f
        for (i in 0 until n) {
            val a = corners[i]
            val b = corners[(i + 1) % n]
            area += a[0] * b[1] - b[0] * a[1]
        }
        val ring = if (area > 0f) corners.asReversed() else corners
        val triangles = (n - 2) * 3
        val length = n * 24 + triangles * 2
        val padded = (length + 3) / 4 * 4
        val bin = ByteBuffer.allocate(padded).order(ByteOrder.LITTLE_ENDIAN)
        ring.forEach { bin.putFloat(it[0]).putFloat(0f).putFloat(it[1]) }
        repeat(n) { bin.putFloat(0f).putFloat(1f).putFloat(0f) }
        for (i in 1 until n - 1) bin.putShort(0).putShort(i.toShort()).putShort((i + 1).toShort())

        val c = floor[0]
        val min = "${ring.minOf { it[0] }},0,${ring.minOf { it[1] }}"
        val max = "${ring.maxOf { it[0] }},0,${ring.maxOf { it[1] }}"
        var json = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1},"indices":2,"material":0}]}],"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[${c[6]},${c[7]},${c[8]},1],"metallicFactor":0,"roughnessFactor":0.7}}],"buffers":[{"byteLength":$padded}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":${n * 12}},{"buffer":0,"byteOffset":${n * 12},"byteLength":${n * 12}},{"buffer":0,"byteOffset":${n * 24},"byteLength":${triangles * 2}}],"accessors":[{"bufferView":0,"componentType":5126,"count":$n,"type":"VEC3","min":[$min],"max":[$max]},{"bufferView":1,"componentType":5126,"count":$n,"type":"VEC3"},{"bufferView":2,"componentType":5123,"count":$triangles,"type":"SCALAR"}]}"""
        while (json.length % 4 != 0) json += " "
        val j = json.toByteArray()
        val out = ByteBuffer.allocateDirect(28 + j.size + padded).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(28 + j.size + padded)
        out.putInt(j.size).putInt(0x4E4F534A).put(j)
        out.putInt(padded).putInt(0x004E4942).put(bin.array())
        out.flip()
        return out
    }

    fun glb(boxes: List<FloatArray>): ByteBuffer {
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
