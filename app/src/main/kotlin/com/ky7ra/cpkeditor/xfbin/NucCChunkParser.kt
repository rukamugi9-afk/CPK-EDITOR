package com.ky7ra.cpkeditor.xfbin

import kotlin.math.cos
import kotlin.math.sin

/** nuccChunkCoord: 42 bytes = position(3f) rotation(3f, degrees) scale(3f) + 1 float + 1 u16 (the last two are unknown). */
class CoordData(val name: String, val position: FloatArray, val rotationDeg: FloatArray, val scale: FloatArray, val unknownFloat: Float, val unknownU16: Int)

/** One entry of the clump's model list: a "level" with the distance float stored next to it. */
class ClumpModelGroup(val distance: Float, val models: List<XfbinChunk>, val unresolved: Int)

class ClumpData(
    val name: String,
    val parents: IntArray,
    val coords: List<XfbinChunk?>,
    val groups: List<ClumpModelGroup>,
    val trailingBytes: Int,
)

/** A texture a material points at; [chunk] is null when the file only names it (e.g. shader textures kept in the game data). */
class TextureRef(val name: String, val path: String, val chunk: XfbinChunk?)

class MaterialData(val name: String, val textures: List<TextureRef>)

/** What the model chunk says about itself, before the NDP3 payload. */
class ModelHeader(val boneIndex: Int, val ndp3Offset: Int, val ndp3Size: Int, val prefixVersion: Int, val prefixFlags: Int)

/**
 * Decoders for individual chunk types. Each one checks its own bounds and throws [XfbinException]
 * so that a broken chunk only costs the part of the model that depends on it.
 */
object NucCChunkParser {

    fun coord(file: XfbinFile, c: XfbinChunk): CoordData {
        val b = file.bin
        if (c.size < 40) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "coord '${c.name}' is ${c.size} bytes, expected 42")
        val o = c.dataOffset
        fun f3(at: Int) = floatArrayOf(b.f32(at), b.f32(at + 4), b.f32(at + 8))
        return CoordData(
            name = c.name,
            position = f3(o), rotationDeg = f3(o + 12), scale = f3(o + 24),
            unknownFloat = if (c.size >= 40) b.f32(o + 36) else 0f,
            unknownU16 = if (c.size >= 42) b.u16(o + 40) else 0,
        )
    }

    /**
     * nuccChunkClump layout (proven on the samples, 191 coords):
     *  u32 ?(1)  u16 coordCount  u16 ?(0x0202)  u16 parent[coordCount] (0xFFFF = root)  u32 coordRef[coordCount]
     *  then repeated groups: u16 count, u16 0, f32 distance, u32 modelRef[count]; the data ends with a u16 0xFFFF.
     * Refs are page-local map numbers; see [XfbinFile.resolveRef].
     */
    fun clump(file: XfbinFile, c: XfbinChunk): ClumpData {
        val b = file.bin
        val o = c.dataOffset
        if (c.size < 8) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "clump '${c.name}' is too small (${c.size} bytes)")
        val n = b.u16(o + 4)
        val parentsAt = o + 8
        val refsAt = parentsAt + 2 * n
        val groupsAt = refsAt + 4 * n
        if (groupsAt > c.dataEnd) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "clump '${c.name}' claims $n coords but is only ${c.size} bytes")
        val parents = IntArray(n) { i ->
            val p = b.u16(parentsAt + 2 * i)
            if (p == 0xFFFF) -1 else if (p < n) p else throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "clump parent[$i] = $p is out of range")
        }
        val coords = List(n) { i -> file.resolveRef(c, b.u32(refsAt + 4 * i))?.takeIf { it.type == XfbinFile.TYPE_COORD } }
        val groups = ArrayList<ClumpModelGroup>()
        var g = groupsAt
        while (g + 8 <= c.dataEnd) {
            val count = b.u16(g)
            val zero = b.u16(g + 2)
            if (zero != 0 || g + 8 + 4 * count > c.dataEnd) break
            val distance = b.f32(g + 4)
            var unresolved = 0
            val models = ArrayList<XfbinChunk>()
            for (i in 0 until count) {
                val m = file.resolveRef(c, b.u32(g + 8 + 4 * i))?.takeIf { it.type == XfbinFile.TYPE_MODEL }
                if (m == null) unresolved++ else models.add(m)
            }
            groups.add(ClumpModelGroup(distance, models, unresolved))
            g += 8 + 4 * count
        }
        return ClumpData(c.name, parents, coords, groups, c.dataEnd - g)
    }

    /**
     * nuccChunkMaterial: the file ends with two identical blocks `u16 n, u16 0, u32 flag, u32 ref[n]` (n texture
     * references, page-local). The leading floats (colour/UV parameters) are not decoded.
     */
    fun material(file: XfbinFile, c: XfbinChunk): MaterialData {
        val b = file.bin
        for (n in 1..8) {
            val block = 8 + 4 * n
            if (c.size < 2 * block) break
            val second = c.dataEnd - block
            val first = second - block
            if (b.u16(second) != n || b.u16(second + 2) != 0 || b.u16(first) != n || b.u16(first + 2) != 0) continue
            var same = true
            for (i in 0 until n) if (b.u32(second + 8 + 4 * i) != b.u32(first + 8 + 4 * i)) same = false
            if (!same) continue
            val refs = ArrayList<TextureRef>()
            for (i in 0 until n) {
                val g = file.resolveMap(c, b.u32(second + 8 + 4 * i))
                if (g == null || file.mapType(g) != XfbinFile.TYPE_TEXTURE) {
                    throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "material '${c.name}': texture reference $i does not point at a texture map")
                }
                refs.add(TextureRef(file.mapName(g), file.mapPath(g), file.chunkForMap(g)))
            }
            return MaterialData(c.name, refs)
        }
        // Format satu blok (mis. Kurama): u16 n, u16 0, u32 flag, lalu n referensi texture di akhir chunk
        for (n in 1..8) {
            val at = c.dataEnd - (8 + 4 * n)
            if (at < c.dataOffset) break
            if (b.u16(at) != n || b.u16(at + 2) != 0) continue
            val refs = ArrayList<TextureRef>()
            for (i in 0 until n) {
                val g = file.resolveMap(c, b.u32(at + 8 + 4 * i))
                if (g == null || file.mapType(g) != XfbinFile.TYPE_TEXTURE) break
                refs.add(TextureRef(file.mapName(g), file.mapPath(g), file.chunkForMap(g)))
            }
            if (refs.size == n) return MaterialData(c.name, refs)
        }
        throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "material '${c.name}': texture reference block not recognised (${c.size} bytes)")
    }

    /**
     * nuccChunkModel: a prefix (28 or 52 bytes), then the NDP3 block, then `u16 meshCount, u32 materialRef[meshCount]`.
     * u32 at +0x14 is the index of the bone (coord) the model hangs on: verified by name for tongue, teeth and eyes.
     */
    fun modelHeader(file: XfbinFile, c: XfbinChunk): ModelHeader {
        val b = file.bin
        if (c.size < 0x30) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "model '${c.name}' is too small")
        val at = b.find("NDP3", c.dataOffset, minOf(c.size, 0x40))
        if (at < 0) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "model '${c.name}': no NDP3 block in the first 0x40 bytes")
        val ndpSize = b.int(at + 4)
        if (at + ndpSize > c.dataEnd) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "model '${c.name}': NDP3 size $ndpSize exceeds the chunk")
        return ModelHeader(b.int(c.dataOffset + 0x14), at, ndpSize, b.u16(c.dataOffset + 2), b.u16(c.dataOffset + 4))
    }

    /** The model's material references (one per mesh, in mesh order). */
    fun modelMaterialRefs(file: XfbinFile, c: XfbinChunk, h: ModelHeader): List<XfbinChunk?> {
        val b = file.bin
        val t = h.ndp3Offset + h.ndp3Size
        if (t + 2 > c.dataEnd) return emptyList()
        val n = b.u16(t)
        if (t + 2 + 4 * n > c.dataEnd) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "model '${c.name}': material reference list overruns the chunk")
        return List(n) { i -> file.resolveRef(c, b.u32(t + 2 + 4 * i))?.takeIf { it.type == XfbinFile.TYPE_MATERIAL } }
    }

    /** Local transform as a column-major 4x4: T * Rx * Ry * Rz * S. */
    fun localMatrix(pos: FloatArray, rotDeg: FloatArray, scale: FloatArray): FloatArray {
        val rx = Math.toRadians(rotDeg[0].toDouble()); val ry = Math.toRadians(rotDeg[1].toDouble()); val rz = Math.toRadians(rotDeg[2].toDouble())
        val cx = cos(rx); val sx = sin(rx); val cy = cos(ry); val sy = sin(ry); val cz = cos(rz); val sz = sin(rz)
        // R = Rx * Ry * Rz (row major, applied to column vectors)
        val r = arrayOf(
            doubleArrayOf(cy * cz, -cy * sz, sy),
            doubleArrayOf(sx * sy * cz + cx * sz, -sx * sy * sz + cx * cz, -sx * cy),
            doubleArrayOf(-cx * sy * cz + sx * sz, cx * sy * sz + sx * cz, cx * cy),
        )
        val m = FloatArray(16)
        for (row in 0 until 3) for (col in 0 until 3) m[col * 4 + row] = (r[row][col] * scale[col]).toFloat()
        m[12] = pos[0]; m[13] = pos[1]; m[14] = pos[2]; m[15] = 1f
        return m
    }
}
