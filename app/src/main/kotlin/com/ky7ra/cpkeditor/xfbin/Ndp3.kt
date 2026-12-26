package com.ky7ra.cpkeditor.xfbin

/** A mesh as stored in an NDP3 block, positions still in the file's space (rigid meshes: local to their bone). */
class Ndp3Mesh(
    val groupIndex: Int,
    val meshIndex: Int,
    val vertexCount: Int,
    val vertexSizeByte: Int,
    val uvSizeByte: Int,
    val faceFlags: Int,
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val colors: ByteArray,
    val boneIndices: IntArray?,
    val boneWeights: FloatArray?,
    /** Triangle list decoded from the stored strips. */
    val indices: IntArray,
    val droppedTriangles: Int,
    val description: String,
) {
    val skinned: Boolean get() = boneIndices != null
}

/** Result for one mesh slot; exactly one of [mesh] / [issue] is set so slots stay aligned with the material refs. */
class Ndp3Slot(val mesh: Ndp3Mesh?, val issue: XfbinIssue?)

/**
 * NDP3 reader. Facts proven on the sample files (see the analysis notes in the repository README):
 *
 *  header 0x30: "NDP3", u32 size, u16 version(0x200), u16 groupCount, ..., u32 polyStart(+0x30), u32 polySize,
 *               u32 vertSize, u32 vertAddSize, 4 floats bounding sphere.
 *  buffers in order: [mesh headers & material blocks] [index buffer] [vertex buffer] [vertex-add buffer] [names]
 *  group (0x30 each, at +0x30): ..., u16 singleBind(+0x28), u16 meshCount(+0x2a), u32 firstMeshOffset(+0x2c)
 *  mesh header (0x30): u32 indexOffset, u32 vertexOffset, u32 vertexAddOffset, u16 vertexCount, u8 vertexType,
 *               u8 uvType, 4 x u32 material block offsets, u16 indexCount(+0x20), u8 flags(+0x22), u8 flags(+0x23)
 *  indices: u16 triangle strips with 0xFFFF as restart (true for every mesh in the samples)
 *  vertexType 0x06 + uvType 0x12/0x22: everything in the vertex buffer: pos f32x3, normal f16x3 (+f16 pad),
 *               RGBA u8x4, uv f16x2 (one pair per uv set)
 *  vertexType 0x11 + uvType 0x12: vertex buffer has RGBA u8x4 + uv f16x2; the add buffer (64 bytes per vertex)
 *               has pos f32x3 + 1.0, normal f32x3 + 0, bone index u32x4, bone weight f32x4
 * Other vertex/uv type codes are reported as unsupported rather than guessed.
 */
object Ndp3Parser {

    fun parse(b: Bin, base: Int, size: Int, label: String): List<Ndp3Slot> {
        if (b.ascii(base, 4) != "NDP3") throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "$label: NDP3 magic missing")
        val groups = b.u16(base + 0x0A)
        val polySize = b.int(base + 0x14)
        val vertSize = b.int(base + 0x18)
        val addSize = b.int(base + 0x1C)
        val polyBase = base + 0x30 + b.int(base + 0x10)
        val vertBase = polyBase + polySize
        val addBase = vertBase + vertSize
        val end = base + size
        if (groups > 4096 || polyBase < base || addBase.toLong() + addSize > end) {
            throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: buffer layout poly=$polySize vert=$vertSize add=$addSize does not fit the NDP3 block ($size bytes)")
        }
        val slots = ArrayList<Ndp3Slot>()
        for (g in 0 until groups) {
            val gb = base + 0x30 + 0x30 * g
            val meshCount = b.u16(gb + 0x2A)
            val first = base + b.int(gb + 0x2C)
            for (k in 0 until meshCount) {
                val at = first + 0x30 * k
                slots.add(
                    try {
                        Ndp3Slot(readMesh(b, at, g, k, polyBase, polySize, vertBase, vertSize, addBase, addSize, "$label g$g/m$k"), null)
                    } catch (e: XfbinException) {
                        Ndp3Slot(null, XfbinIssue(e.kind, "$label g$g/m$k", e.message ?: ""))
                    },
                )
            }
        }
        return slots
    }

    private fun readMesh(
        b: Bin, at: Int, group: Int, mesh: Int,
        polyBase: Int, polySize: Int, vertBase: Int, vertSize: Int, addBase: Int, addSize: Int, label: String,
    ): Ndp3Mesh {
        val indexOffset = b.int(at)
        val vertOffset = b.int(at + 4)
        val addOffset = b.int(at + 8)
        val vc = b.u16(at + 0x0C)
        val vsz = b.u8(at + 0x0E)
        val uvsz = b.u8(at + 0x0F)
        val fc = b.u16(at + 0x20)
        val flags = (b.u8(at + 0x22) shl 8) or b.u8(at + 0x23)

        val boneType = vsz shr 4
        val normalType = vsz and 0xF
        val uvCount = uvsz shr 4
        val colorType = uvsz and 0xF
        if (colorType != 2 || uvCount !in 1..4) {
            throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: uv/colour type 0x${uvsz.toString(16)} is not understood (colour type 2 with 1..4 uv sets is supported)")
        }
        val skinned = boneType == 1 && normalType == 1
        val rigid = boneType == 0 && normalType == 6
        if (!skinned && !rigid) {
            throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: vertex type 0x${vsz.toString(16)} is not understood (only 0x06 and 0x11 were seen)")
        }
        if (vc == 0) throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: no vertices")

        val positions = FloatArray(vc * 3)
        val normals = FloatArray(vc * 3)
        val uvs = FloatArray(vc * 2)
        val colors = ByteArray(vc * 4)
        var boneIdx: IntArray? = null
        var weights: FloatArray? = null

        if (rigid) {
            val stride = 12 + 8 + 4 + 4 * uvCount
            if (vertOffset.toLong() + vc.toLong() * stride > vertSize) {
                throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: $vc vertices of $stride bytes at 0x${vertOffset.toString(16)} overrun the vertex buffer (0x${vertSize.toString(16)})")
            }
            for (i in 0 until vc) {
                val o = vertBase + vertOffset + i * stride
                positions[i * 3] = b.f32(o); positions[i * 3 + 1] = b.f32(o + 4); positions[i * 3 + 2] = b.f32(o + 8)
                normals[i * 3] = b.half(o + 12); normals[i * 3 + 1] = b.half(o + 14); normals[i * 3 + 2] = b.half(o + 16)
                for (c in 0 until 4) colors[i * 4 + c] = b.data[o + 20 + c]
                uvs[i * 2] = b.half(o + 24); uvs[i * 2 + 1] = b.half(o + 26)
            }
        } else {
            val stride = 4 + 4 * uvCount
            if (vertOffset.toLong() + vc.toLong() * stride > vertSize) {
                throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: $vc vertices of $stride bytes at 0x${vertOffset.toString(16)} overrun the vertex buffer (0x${vertSize.toString(16)})")
            }
            if (addOffset.toLong() + vc.toLong() * 64 > addSize) {
                throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: $vc skin vertices at 0x${addOffset.toString(16)} overrun the vertex-add buffer (0x${addSize.toString(16)})")
            }
            boneIdx = IntArray(vc * 4)
            weights = FloatArray(vc * 4)
            for (i in 0 until vc) {
                val o = vertBase + vertOffset + i * stride
                for (c in 0 until 4) colors[i * 4 + c] = b.data[o + c]
                uvs[i * 2] = b.half(o + 4); uvs[i * 2 + 1] = b.half(o + 6)
                val a = addBase + addOffset + i * 64
                positions[i * 3] = b.f32(a); positions[i * 3 + 1] = b.f32(a + 4); positions[i * 3 + 2] = b.f32(a + 8)
                normals[i * 3] = b.f32(a + 16); normals[i * 3 + 1] = b.f32(a + 20); normals[i * 3 + 2] = b.f32(a + 24)
                for (k in 0 until 4) {
                    boneIdx[i * 4 + k] = b.int(a + 32 + 4 * k)
                    weights[i * 4 + k] = b.f32(a + 48 + 4 * k)
                }
            }
        }
        for (v in positions) if (v.isNaN() || v.isInfinite()) throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "$label: non-finite vertex position")

        if (fc == 0) throw XfbinException(XfbinErrorKind.INVALID_INDEX_BUFFER, "$label: no indices")
        if (indexOffset.toLong() + fc.toLong() * 2 > polySize) {
            throw XfbinException(XfbinErrorKind.INVALID_INDEX_BUFFER, "$label: $fc indices at 0x${indexOffset.toString(16)} overrun the index buffer (0x${polySize.toString(16)})")
        }
        val raw = IntArray(fc) { b.u16(polyBase + indexOffset + 2 * it) }
        val (tris, dropped) = MeshBuilder.stripToTriangles(raw, vc)
        if (tris.isEmpty()) throw XfbinException(XfbinErrorKind.INVALID_INDEX_BUFFER, "$label: no valid triangles in $fc indices")
        val desc = "vertexType=0x${vsz.toString(16)} uvType=0x${uvsz.toString(16)} faceFlags=0x${flags.toString(16)} vertices=$vc indices=$fc"
        return Ndp3Mesh(group, mesh, vc, vsz, uvsz, flags, positions, normals, uvs, colors, boneIdx, weights, tris, dropped, desc)
    }
}
