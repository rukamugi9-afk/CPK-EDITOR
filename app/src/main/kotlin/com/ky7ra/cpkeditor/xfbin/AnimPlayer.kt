package com.ky7ra.cpkeditor.xfbin

import kotlin.math.sqrt

/** frame -> nilai. rot berisi 3 angka (euler derajat) atau 4 (quaternion x,y,z,w). */
class Track {
    val keys = arrayOfNulls<MutableList<Pair<Float, FloatArray>>>(3)

    fun at(channel: Int, frame: Float): FloatArray? {
        val k = keys[channel] ?: return null
        if (k.isEmpty()) return null
        var lo = 0; var hi = k.size - 1
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (k[m].first <= frame) lo = m else hi = m - 1 }
        val a = k[lo]
        val b = k.getOrNull(lo + 1) ?: return a.second
        val t = ((frame - a.first) / (b.first - a.first)).coerceIn(0f, 1f)
        val flip = a.second.size == 4 && (0..3).sumOf { (a.second[it] * b.second[it]).toDouble() } < 0
        return FloatArray(a.second.size) { a.second[it] + ((if (flip) -b.second[it] else b.second[it]) - a.second[it]) * t }
    }
}

object AnimPlayer {
    @Volatile var clip: XfbinAnimation? = null
    @Volatile var skeleton: XfbinSkeleton? = null
    private var start = 0L
    /** Posisi sendi dan matriks kulit (pose sekarang x kebalikan pose awal) untuk frame ini. */
    var current: FloatArray? = null
        private set
    var skins: Array<FloatArray>? = null
        private set

    fun play(s: XfbinSkeleton, a: XfbinAnimation?) { skeleton = s; clip = a; start = System.nanoTime() }

    /** Posisi sendi (Y ke atas) untuk saat ini. Tanpa animasi: pose awal. */
    fun joints(): FloatArray? {
        val s = skeleton ?: return null
        val a = clip
        val frame = if (a == null || a.frames <= 0) 0f else ((System.nanoTime() - start) / 1e9f * 30f) % a.frames
        val n = s.bones.size
        val world = arrayOfNulls<FloatArray>(n)
        fun solve(i: Int, depth: Int): FloatArray {
            world[i]?.let { return it }
            val b = s.bones[i]
            val t = a?.tracks?.get(b.name)
            val pos = t?.at(0, frame) ?: b.position
            val rot = t?.at(1, frame)
            val scale = t?.at(2, frame) ?: b.scale
            val local = if (rot != null && rot.size == 4) quatMatrix(pos, rot, scale)
                else NucCChunkParser.localMatrix(pos, rot ?: b.rotationDeg, scale)
            val w = if (b.parent in 0 until n && b.parent != i && depth < 200) mul(solve(b.parent, depth + 1), local) else local
            world[i] = w
            return w
        }
        val out = FloatArray(n * 3)
        for (i in 0 until n) { val w = solve(i, 0); out[i * 3] = w[12]; out[i * 3 + 1] = w[13]; out[i * 3 + 2] = w[14] }
        MeshBuilder.zUpToYUp(out)
        skins = Array(n) { mul(world[it]!!, inverse(s.bones[it].world)) }
        return out
    }

    fun update() { current = joints(); if (skeleton == null) skins = null }

    /** Tulis posisi dan normal hasil pose ke buffer vertex (stride byte per vertex). */
    fun skin(m: XfbinMesh, buf: java.nio.ByteBuffer, stride: Int) {
        val mats = skins ?: return
        val bi = m.boneIndices ?: return
        val bw = m.boneWeights ?: return
        val p = m.positions; val nr = m.normals
        for (v in 0 until m.vertexCount) {
            // kembali ke ruang Z-up milik file
            val x = p[v * 3]; val y = -p[v * 3 + 2]; val z = p[v * 3 + 1]
            val nx = nr[v * 3]; val ny = -nr[v * 3 + 2]; val nz = nr[v * 3 + 1]
            var ox = 0f; var oy = 0f; var oz = 0f; var mx = 0f; var my = 0f; var mz = 0f; var sum = 0f
            for (k in 0 until 4) {
                val w = bw[v * 4 + k]
                if (w <= 0f) continue
                val a = mats.getOrNull(bi[v * 4 + k]) ?: continue
                sum += w
                ox += w * (a[0] * x + a[4] * y + a[8] * z + a[12])
                oy += w * (a[1] * x + a[5] * y + a[9] * z + a[13])
                oz += w * (a[2] * x + a[6] * y + a[10] * z + a[14])
                mx += w * (a[0] * nx + a[4] * ny + a[8] * nz)
                my += w * (a[1] * nx + a[5] * ny + a[9] * nz)
                mz += w * (a[2] * nx + a[6] * ny + a[10] * nz)
            }
            if (sum <= 0f) continue
            val len = sqrt(mx * mx + my * my + mz * mz).coerceAtLeast(1e-6f)
            val o = v * stride
            buf.putFloat(o, ox / sum); buf.putFloat(o + 4, oz / sum); buf.putFloat(o + 8, -oy / sum)
            buf.putFloat(o + 12, mx / len); buf.putFloat(o + 16, mz / len); buf.putFloat(o + 20, -my / len)
        }
    }

    private fun inverse(m: FloatArray): FloatArray {
        val a = m[0]; val b = m[4]; val c = m[8]; val d = m[1]; val e = m[5]; val f = m[9]; val g = m[2]; val h = m[6]; val i = m[10]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        val k = if (det == 0f) 0f else 1f / det
        val r = floatArrayOf(
            (e * i - f * h) * k, (f * g - d * i) * k, (d * h - e * g) * k, 0f,
            (c * h - b * i) * k, (a * i - c * g) * k, (b * g - a * h) * k, 0f,
            (b * f - c * e) * k, (c * d - a * f) * k, (a * e - b * d) * k, 0f,
            0f, 0f, 0f, 1f,
        )
        for (row in 0 until 3) r[12 + row] = -(r[row] * m[12] + r[4 + row] * m[13] + r[8 + row] * m[14])
        return r
    }

    private fun quatMatrix(p: FloatArray, q: FloatArray, s: FloatArray): FloatArray {
        val len = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).coerceAtLeast(1e-6f)
        // quaternion di file dipakai terbalik (conjugate)
        val x = -q[0] / len; val y = -q[1] / len; val z = -q[2] / len; val w = q[3] / len
        return floatArrayOf(
            (1 - 2 * (y * y + z * z)) * s[0], 2 * (x * y + z * w) * s[0], 2 * (x * z - y * w) * s[0], 0f,
            2 * (x * y - z * w) * s[1], (1 - 2 * (x * x + z * z)) * s[1], 2 * (y * z + x * w) * s[1], 0f,
            2 * (x * z + y * w) * s[2], 2 * (y * z - x * w) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0f,
            p[0], p[1], p[2], 1f,
        )
    }

    private fun mul(a: FloatArray, b: FloatArray) = FloatArray(16) { i ->
        val c = i / 4; val r = i % 4
        a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3]
    }
}
