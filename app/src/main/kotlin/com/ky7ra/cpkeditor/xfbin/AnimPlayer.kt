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
        return out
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
