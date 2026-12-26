package com.ky7ra.cpkeditor.xfbin

/** Raw decoded image, RGBA8888. */
class DecodedImage(val width: Int, val height: Int, val rgba: ByteArray, val sourceWidth: Int, val sourceHeight: Int, val format: String)

/** Pixel layout of one NUT sub-texture, as found in the header. */
class NutImage(val index: Int, val formatCode: Int, val width: Int, val height: Int, val mipCount: Int, val dataOffset: Int, val dataSize: Int)

/**
 * Texture decoding: NUT ("NTP3") containers, DDS files and the pixel formats seen so far. Memory-safe: a
 * [maxDimension] limit picks a smaller mip level when there is one and box-filters otherwise.
 *
 * NUT facts proven on the samples: header "NTP3", u16 version, u16 count; per texture at +0x10: u32 totalSize,
 * u32 0, u32 dataSize, u16 headerSize, u16 0, u8 ?, u8 mipCount, u8 ?, u8 format, u16 width, u16 height; the
 * pixel data follows the header. Formats: 0 = DXT1, 1 = DXT3, 2 = DXT5 (1 and 3 by convention, only 0 and 2 seen),
 * 8 = RGB565 big endian. Anything else is reported as unsupported.
 */
object TextureDecoder {

    fun parseNut(b: Bin, magicAt: Int): List<NutImage> {
        if (b.ascii(magicAt, 4) != "NTP3") throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT magic NTP3 missing")
        val count = b.u16(magicAt + 6)
        if (count == 0 || count > 256) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture count $count looks wrong")
        val out = ArrayList<NutImage>()
        var o = magicAt + 0x10
        for (i in 0 until count) {
            val total = b.int(o)
            val dataSize = b.int(o + 8)
            val headerSize = b.u16(o + 12)
            val mips = b.u8(o + 0x11)
            val fmt = b.u8(o + 0x13)
            val w = b.u16(o + 0x14)
            val h = b.u16(o + 0x16)
            if (w == 0 || h == 0 || total < headerSize || !b.has(o + headerSize, dataSize)) {
                throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture $i has an invalid header (size ${w}x$h, data $dataSize)")
            }
            out.add(NutImage(i, fmt, w, h, maxOf(mips, 1), o + headerSize, dataSize))
            o += total
        }
        return out
    }

    fun decodeNut(b: Bin, img: NutImage, maxDimension: Int): DecodedImage {
        val name = formatName(img.formatCode)
        return when (img.formatCode) {
            0, 1, 2 -> {
                val block = if (img.formatCode == 0) 8 else 16
                // pick the first mip level whose longest side fits, when more levels exist
                var level = 0
                var off = img.dataOffset
                var w = img.width
                var h = img.height
                while (level + 1 < img.mipCount && maxOf(w, h) > maxDimension) {
                    off += maxOf((w + 3) / 4, 1) * maxOf((h + 3) / 4, 1) * block
                    w = maxOf(w / 2, 1); h = maxOf(h / 2, 1); level++
                }
                val need = maxOf((w + 3) / 4, 1) * maxOf((h + 3) / 4, 1) * block
                if (off + need > img.dataOffset + img.dataSize) {
                    throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture ${img.index}: mip data is shorter than its header says")
                }
                val rgba = decodeDxt(b.data, off, w, h, img.formatCode)
                shrink(rgba, w, h, maxDimension, img.width, img.height, name)
            }
            6 -> {
                // A1R5G5B5 big endian (dipakai body Kurama)
                val need = img.width * img.height * 2
                if (need > img.dataSize) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture ${img.index}: RGB5A1 data is too short")
                val rgba = ByteArray(img.width * img.height * 4)
                for (i in 0 until img.width * img.height) {
                    val v = b.u16(img.dataOffset + 2 * i)
                    rgba[i * 4] = expand(v shr 10 and 31, 31).toByte()
                    rgba[i * 4 + 1] = expand(v shr 5 and 31, 31).toByte()
                    rgba[i * 4 + 2] = expand(v and 31, 31).toByte()
                    rgba[i * 4 + 3] = 255.toByte()
                }
                shrink(rgba, img.width, img.height, maxDimension, img.width, img.height, name)
            }
            17 -> {
                // 32-bit, urutan byte A R G B (body Kawaki)
                val need = img.width * img.height * 4
                if (need > img.dataSize) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture ${img.index}: ARGB data is too short")
                val rgba = ByteArray(need)
                for (i in 0 until img.width * img.height) {
                    val gb = b.u16(img.dataOffset + 4 * i + 2)
                    rgba[i * 4] = (b.u16(img.dataOffset + 4 * i) and 255).toByte()
                    rgba[i * 4 + 1] = (gb shr 8).toByte()
                    rgba[i * 4 + 2] = (gb and 255).toByte()
                    rgba[i * 4 + 3] = 255.toByte()
                }
                shrink(rgba, img.width, img.height, maxDimension, img.width, img.height, name)
            }
            8 -> {
                val need = img.width * img.height * 2
                if (need > img.dataSize) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "NUT texture ${img.index}: RGB565 data is too short")
                val rgba = ByteArray(img.width * img.height * 4)
                for (i in 0 until img.width * img.height) {
                    val v = b.u16(img.dataOffset + 2 * i)
                    rgba[i * 4] = expand(v shr 11 and 31, 31).toByte()
                    rgba[i * 4 + 1] = expand(v shr 5 and 63, 63).toByte()
                    rgba[i * 4 + 2] = expand(v and 31, 31).toByte()
                    rgba[i * 4 + 3] = 255.toByte()
                }
                shrink(rgba, img.width, img.height, maxDimension, img.width, img.height, name)
            }
            else -> throw XfbinException(XfbinErrorKind.UNSUPPORTED_FORMAT, "NUT pixel format 0x${img.formatCode.toString(16)} (${img.width}x${img.height}) is not supported")
        }
    }

    /** Reads a standalone DDS (DXT1/3/5 only). */
    fun decodeDds(data: ByteArray, maxDimension: Int): DecodedImage {
        val b = Bin(data)
        if (data.size < 128 || b.ascii(0, 4) != "DDS ") throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "not a DDS file")
        fun le32(o: Int) = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8) or ((data[o + 2].toInt() and 0xFF) shl 16) or ((data[o + 3].toInt() and 0xFF) shl 24)
        val h = le32(12); val w = le32(16)
        val mips = maxOf(le32(28), 1)
        val flags = le32(80)
        val four = b.ascii(84, 4)
        val code = when (four) { "DXT1" -> 0; "DXT3" -> 1; "DXT5" -> 2; else -> -1 }
        if (flags and 4 == 0 || code < 0) throw XfbinException(XfbinErrorKind.UNSUPPORTED_FORMAT, "DDS pixel format '${four.trim()}' is not supported (DXT1/3/5 only)")
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "DDS size ${w}x$h looks wrong")
        val block = if (code == 0) 8 else 16
        var off = 128; var cw = w; var ch = h; var level = 0
        while (level + 1 < mips && maxOf(cw, ch) > maxDimension) {
            off += maxOf((cw + 3) / 4, 1) * maxOf((ch + 3) / 4, 1) * block
            cw = maxOf(cw / 2, 1); ch = maxOf(ch / 2, 1); level++
        }
        if (off + maxOf((cw + 3) / 4, 1) * maxOf((ch + 3) / 4, 1) * block > data.size) throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "DDS data is truncated")
        return shrink(decodeDxt(data, off, cw, ch, code), cw, ch, maxDimension, w, h, formatName(code))
    }

    fun formatName(code: Int) = when (code) { 0 -> "DXT1"; 1 -> "DXT3"; 2 -> "DXT5"; 6 -> "RGB5A1"; 8 -> "RGB565"; 17 -> "ARGB8888"; else -> "0x${code.toString(16)}" }

    private fun expand(v: Int, max: Int) = (v * 255 + max / 2) / max

    /** Decodes DXT1 (code 0), DXT3 (1) or DXT5 (2) blocks at [off] into RGBA8888. */
    fun decodeDxt(d: ByteArray, off: Int, w: Int, h: Int, code: Int): ByteArray {
        val out = ByteArray(w * h * 4)
        val bw = (w + 3) / 4
        val bh = (h + 3) / 4
        val block = if (code == 0) 8 else 16
        val colors = IntArray(16) // r,g,b,a per entry, 4 ints each
        val alpha = IntArray(16)
        for (by in 0 until bh) for (bx in 0 until bw) {
            val p = off + (by * bw + bx) * block
            val c = if (code == 0) p else p + 8
            val c0 = u16le(d, c); val c1 = u16le(d, c + 2)
            fun rgb(v: Int, i: Int) {
                colors[i * 4] = expand(v shr 11 and 31, 31); colors[i * 4 + 1] = expand(v shr 5 and 63, 63); colors[i * 4 + 2] = expand(v and 31, 31); colors[i * 4 + 3] = 255
            }
            rgb(c0, 0); rgb(c1, 1)
            if (c0 > c1 || code != 0) {
                for (k in 0..2) {
                    colors[8 + k] = (2 * colors[k] + colors[4 + k]) / 3
                    colors[12 + k] = (colors[k] + 2 * colors[4 + k]) / 3
                }
                colors[11] = 255; colors[15] = 255
            } else {
                for (k in 0..2) { colors[8 + k] = (colors[k] + colors[4 + k]) / 2; colors[12 + k] = 0 }
                colors[11] = 255; colors[15] = 0
            }
            when (code) {
                1 -> for (i in 0 until 16) {
                    val byte = d[p + i / 2].toInt() and 0xFF
                    val a = if (i % 2 == 0) byte and 15 else byte shr 4
                    alpha[i] = a * 17
                }
                2 -> {
                    val a0 = d[p].toInt() and 0xFF; val a1 = d[p + 1].toInt() and 0xFF
                    val table = IntArray(8)
                    table[0] = a0; table[1] = a1
                    if (a0 > a1) for (k in 1..6) table[k + 1] = ((7 - k) * a0 + k * a1) / 7
                    else { for (k in 1..4) table[k + 1] = ((5 - k) * a0 + k * a1) / 5; table[6] = 0; table[7] = 255 }
                    var bits = 0L
                    for (k in 0 until 6) bits = bits or ((d[p + 2 + k].toLong() and 0xFF) shl (8 * k))
                    for (i in 0 until 16) alpha[i] = table[((bits shr (3 * i)) and 7).toInt()]
                }
            }
            val idx = (d[c + 4].toInt() and 0xFF) or ((d[c + 5].toInt() and 0xFF) shl 8) or ((d[c + 6].toInt() and 0xFF) shl 16) or ((d[c + 7].toInt() and 0xFF) shl 24)
            for (py in 0 until 4) for (px in 0 until 4) {
                val x = bx * 4 + px; val y = by * 4 + py
                if (x >= w || y >= h) continue
                val sel = (idx shr (2 * (py * 4 + px))) and 3
                val o = (y * w + x) * 4
                out[o] = colors[sel * 4].toByte(); out[o + 1] = colors[sel * 4 + 1].toByte(); out[o + 2] = colors[sel * 4 + 2].toByte()
                out[o + 3] = (if (code == 0) colors[sel * 4 + 3] else alpha[py * 4 + px]).toByte()
            }
        }
        return out
    }

    private fun u16le(d: ByteArray, o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    /** Box-filters an image down by integer factors until its longest side is within [max]. */
    private fun shrink(rgba: ByteArray, w: Int, h: Int, max: Int, srcW: Int, srcH: Int, format: String): DecodedImage {
        var f = 1
        while (maxOf(w, h) / f > max) f *= 2
        if (f == 1) return DecodedImage(w, h, rgba, srcW, srcH, format)
        val nw = maxOf(w / f, 1); val nh = maxOf(h / f, 1)
        val out = ByteArray(nw * nh * 4)
        for (y in 0 until nh) for (x in 0 until nw) {
            var r = 0; var g = 0; var bl = 0; var a = 0; var n = 0
            for (dy in 0 until f) for (dx in 0 until f) {
                val sx = minOf(x * f + dx, w - 1); val sy = minOf(y * f + dy, h - 1)
                val o = (sy * w + sx) * 4
                r += rgba[o].toInt() and 0xFF; g += rgba[o + 1].toInt() and 0xFF; bl += rgba[o + 2].toInt() and 0xFF; a += rgba[o + 3].toInt() and 0xFF; n++
            }
            val o = (y * nw + x) * 4
            out[o] = (r / n).toByte(); out[o + 1] = (g / n).toByte(); out[o + 2] = (bl / n).toByte(); out[o + 3] = (a / n).toByte()
        }
        return DecodedImage(nw, nh, out, srcW, srcH, format)
    }
}
