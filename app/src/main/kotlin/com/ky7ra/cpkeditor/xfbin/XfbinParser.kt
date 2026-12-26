package com.ky7ra.cpkeditor.xfbin

/** Entry of the file's chunk-map table: which type/path/name a chunk belongs to. */
class ChunkMap(val typeIndex: Int, val pathIndex: Int, val nameIndex: Int)

/** A page: a run of chunks sharing one slice of the extra index table. */
class XfbinPage(val index: Int, val indexStart: Int, val indexCount: Int, val firstChunk: Int, val lastChunk: Int)

class XfbinChunk(
    val index: Int,
    /** Offset of the 12 byte chunk header. */
    val offset: Int,
    val size: Int,
    /** Map index as written in the chunk header; only meaningful inside its page. */
    val localMap: Int,
    /** Resolved global map index. */
    val globalMap: Int,
    val version: Int,
    val flags: Int,
    val type: String,
    val path: String,
    val name: String,
    val page: Int,
) {
    val dataOffset: Int get() = offset + 12
    val dataEnd: Int get() = offset + 12 + size
}

class XfbinFile(
    val bin: Bin,
    val version: Long,
    val types: List<String>,
    val paths: List<String>,
    val names: List<String>,
    val maps: List<ChunkMap>,
    val extraIndices: IntArray,
    val pages: List<XfbinPage>,
    val chunks: List<XfbinChunk>,
) {
    private val byMap: Map<Int, XfbinChunk> by lazy {
        val m = HashMap<Int, XfbinChunk>()
        for (c in chunks) if (c.type != TYPE_PAGE && c.type != TYPE_NULL) m.putIfAbsent(c.globalMap, c)
        m
    }

    /** Like [resolveRef] but stops at the map entry, so names of chunks that are not stored in this file stay known. */
    fun resolveMap(from: XfbinChunk, localRef: Long): Int? {
        if (localRef < 0 || localRef > Int.MAX_VALUE) return null
        val page = pages.getOrNull(from.page) ?: return null
        val slot = page.indexStart + localRef.toInt()
        if (localRef.toInt() >= page.indexCount || slot >= extraIndices.size) return null
        return extraIndices[slot]
    }

    fun mapName(global: Int): String = names[maps[global].nameIndex]
    fun mapPath(global: Int): String = paths[maps[global].pathIndex]
    fun mapType(global: Int): String = types[maps[global].typeIndex]
    fun chunkForMap(global: Int): XfbinChunk? = byMap[global]

    fun chunksOfType(type: String): List<XfbinChunk> = chunks.filter { it.type == type }

    /**
     * Resolves a reference stored inside [from] (a page-local map index) to the chunk it names.
     * References may point at chunks that live on other pages (e.g. textures), so the lookup goes
     * through the global map table. Returns null when the reference is out of range or the chunk is absent.
     */
    fun resolveRef(from: XfbinChunk, localRef: Long): XfbinChunk? {
        if (localRef < 0 || localRef > Int.MAX_VALUE) return null
        val page = pages.getOrNull(from.page) ?: return null
        val slot = page.indexStart + localRef.toInt()
        if (localRef.toInt() >= page.indexCount || slot >= extraIndices.size) return null
        return byMap[extraIndices[slot]]
    }

    fun typeHistogram(): Map<String, Int> = chunks.groupingBy { it.type }.eachCount()

    companion object {
        const val TYPE_PAGE = "nuccChunkPage"
        const val TYPE_NULL = "nuccChunkNull"
        const val TYPE_MODEL = "nuccChunkModel"
        const val TYPE_CLUMP = "nuccChunkClump"
        const val TYPE_COORD = "nuccChunkCoord"
        const val TYPE_MATERIAL = "nuccChunkMaterial"
        const val TYPE_TEXTURE = "nuccChunkTexture"
        const val TYPE_DYNAMICS = "nuccChunkDynamics"
    }
}

/**
 * Reads the NUCC/XFBIN container. Layout (all big endian), proven against the two sample files:
 *
 *  0x00 "NUCC", 0x04 u32 version (0x79 seen)
 *  0x10 u32 table size (the chunk table spans 0x1c .. 0x1c+size)
 *  0x1c counts/sizes: types, paths, names, maps (count,size pairs), then extra-index count, then one unknown u32 (0 seen)
 *  0x44 type strings, path strings, names strings (NUL separated), align 4,
 *       maps (3 x u32: type, path, name), extra indices (u32 each)
 *  then chunks: u32 size, u32 localMap, u16 version, u16 flags, <size bytes>.
 *  A chunk whose resolved type is nuccChunkPage ends a page; its first u32 is the page's number of indices.
 *
 * The chunk header's map number is *page local*: it indexes the page's slice of the extra-index table, which
 * gives the global map entry. (Using it as a global index mislabels most chunks.)
 */
object XfbinParser {
    private const val HEADER_COUNTS = 0x1c
    private const val STRINGS_START = 0x44

    fun parse(bytes: ByteArray, report: XfbinReport = XfbinReport()): XfbinFile {
        val b = Bin(bytes)
        if (bytes.size < STRINGS_START || b.ascii(0, 4) != "NUCC") {
            throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "missing NUCC magic (this is not an XFBIN file)")
        }
        val version = b.u32(4)
        val tableSize = b.int(0x10)
        val tableEnd = HEADER_COUNTS + tableSize
        val typeCount = b.int(0x1c); val typeSize = b.int(0x20)
        val pathCount = b.int(0x24); val pathSize = b.int(0x28)
        val nameCount = b.int(0x2c); val nameSize = b.int(0x30)
        val mapCount = b.int(0x34); val mapSize = b.int(0x38)
        val indexCount = b.int(0x3c)
        val unknown40 = b.u32(0x40)
        if (unknown40 != 0L) report.note("header field 0x40 = $unknown40 (0 in the samples; meaning unknown)")
        if (mapSize != mapCount * 12) {
            throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "map table size $mapSize != $mapCount * 12")
        }
        if (tableEnd > bytes.size) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "chunk table runs past the end of the file")

        var o = STRINGS_START
        val types = strings(b, o, typeSize, typeCount, "type"); o += typeSize
        val paths = strings(b, o, pathSize, pathCount, "path"); o += pathSize
        val names = strings(b, o, nameSize, nameCount, "name"); o += nameSize
        o = (o + 3) and 3.inv()
        val maps = ArrayList<ChunkMap>(mapCount)
        for (i in 0 until mapCount) {
            val m = ChunkMap(b.int(o + i * 12), b.int(o + i * 12 + 4), b.int(o + i * 12 + 8))
            if (m.typeIndex >= types.size || m.pathIndex >= paths.size || m.nameIndex >= names.size) {
                throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "map entry $i points outside the string tables")
            }
            maps.add(m)
        }
        o += mapCount * 12
        // tabel referensi (unknown40 x 8 byte) ada di antara maps dan extra indices
        val refBytes = unknown40 * 8
        if (refBytes < 0 || o + refBytes > bytes.size) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "reference table runs past the end of the file")
        o += refBytes.toInt()
        val extra = IntArray(indexCount)
        for (i in 0 until indexCount) {
            val v = b.int(o + i * 4)
            if (v >= mapCount) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "extra index $i = $v is outside the map table ($mapCount)")
            extra[i] = v
        }
        o += indexCount * 4
        if (o - refBytes.toInt() != tableEnd) {
            throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "chunk table ends at 0x${o.toString(16)} but the header says 0x${tableEnd.toString(16)}")
        }

        val chunks = ArrayList<XfbinChunk>()
        val pages = ArrayList<XfbinPage>()
        var cursor = 0
        var pageStart = 0
        var pageFirst = 0
        while (o + 12 <= bytes.size) {
            val size = b.int(o)
            val local = b.int(o + 4)
            val slot = cursor + local
            if (slot >= extra.size) {
                throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "chunk #${chunks.size} at 0x${o.toString(16)} uses local map $local beyond the index table")
            }
            if (o.toLong() + 12 + size > bytes.size) {
                throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "chunk #${chunks.size} at 0x${o.toString(16)} (size $size) runs past the end of the file")
            }
            val global = extra[slot]
            val m = maps[global]
            val chunk = XfbinChunk(
                index = chunks.size, offset = o, size = size, localMap = local, globalMap = global,
                version = b.u16(o + 8), flags = b.u16(o + 10),
                type = types[m.typeIndex], path = paths[m.pathIndex], name = names[m.nameIndex], page = pages.size,
            )
            chunks.add(chunk)
            o += 12 + size
            if (chunk.type == XfbinFile.TYPE_PAGE) {
                val count = if (size >= 4) b.int(chunk.dataOffset) else extra.size - pageStart
                if (count < 0 || pageStart + count > extra.size) {
                    throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "page ${pages.size} claims $count indices but only ${extra.size - pageStart} remain")
                }
                pages.add(XfbinPage(pages.size, pageStart, count, pageFirst, chunk.index))
                pageStart += count
                cursor = pageStart
                pageFirst = chunk.index + 1
            }
        }
        if (o != bytes.size) report.note("${bytes.size - o} trailing bytes after the last chunk")
        if (pageFirst < chunks.size) {
            report.issue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "pages", "chunks ${pageFirst}..${chunks.size - 1} are not closed by a page chunk")
            pages.add(XfbinPage(pages.size, pageStart, extra.size - pageStart, pageFirst, chunks.size - 1))
        } else if (pageStart != extra.size) {
            report.note("index table has ${extra.size - pageStart} unused entries")
        }
        return XfbinFile(b, version, types, paths, names, maps, extra, pages, chunks)
    }

    private fun strings(b: Bin, start: Int, size: Int, count: Int, label: String): List<String> {
        if (!b.has(start, size)) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "$label string table is outside the file")
        val out = ArrayList<String>(count)
        var s = start
        val end = start + size
        // Entries are NUL terminated; the final entry may be an empty string, so read exactly `count` of them.
        while (out.size < count && s <= end) {
            var e = s
            while (e < end && b.data[e].toInt() != 0) e++
            out.add(String(b.data, s, e - s, Charsets.ISO_8859_1))
            s = e + 1
        }
        if (out.size != count) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "$label table has ${out.size} strings, header says $count")
        return out
    }
}
