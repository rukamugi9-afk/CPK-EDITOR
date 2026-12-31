package com.ky7ra.cpkeditor.xfbin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Pratinjau .glb (glTF 2.0 biner): mesh, texture warna dasar. Tanpa animasi. */
object GlbLoader {
    fun load(bytes: ByteArray, name: String): XfbinLoadResult {
        val report = XfbinReport()
        val facts = ArrayList<String>()
        return try {
            val model = parse(bytes, name, report, facts)
            XfbinLoadResult(name, bytes.size, model, null, report, null, facts)
        } catch (e: Exception) {
            val issue = XfbinIssue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "glb", "GLB tidak bisa dibaca: ${e.message}", true)
            XfbinLoadResult(name, bytes.size, null, null, report, issue, facts)
        }
    }

    private fun parse(bytes: ByteArray, name: String, report: XfbinReport, facts: MutableList<String>): XfbinModel {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 20 && b.getInt(0) == 0x46546C67) { "bukan file GLB" }
        val jsonLength = b.getInt(12)
        val json = JSONObject(String(bytes, 20, jsonLength, Charsets.UTF_8))
        val bin = 20 + jsonLength + 8
        val required = json.optJSONArray("extensionsRequired")?.toString().orEmpty()
        require("draco" !in required && "meshopt" !in required) { "mesh terkompresi (Draco/Meshopt). Ekspor ulang tanpa kompresi" }

        val accessors = json.getJSONArray("accessors")
        val views = json.getJSONArray("bufferViews")
        fun read(index: Int): Pair<Int, FloatArray> {
            val a = accessors.getJSONObject(index)
            require(!a.has("sparse")) { "sparse accessor belum didukung" }
            val view = views.getJSONObject(a.getInt("bufferView"))
            val parts = when (a.getString("type")) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; else -> 4 }
            val type = a.getInt("componentType")
            val size = when (type) { 5120, 5121 -> 1; 5122, 5123 -> 2; else -> 4 }
            val stride = view.optInt("byteStride", size * parts)
            val start = bin + view.optInt("byteOffset") + a.optInt("byteOffset")
            val norm = a.optBoolean("normalized")
            return parts to FloatArray(a.getInt("count") * parts) {
                val o = start + it / parts * stride + it % parts * size
                when (type) {
                    5121 -> (bytes[o].toInt() and 255).toFloat() / if (norm) 255f else 1f
                    5123 -> (b.getShort(o).toInt() and 65535).toFloat() / if (norm) 65535f else 1f
                    5125 -> b.getInt(o).toFloat()
                    5126 -> b.getFloat(o)
                    else -> error("tipe data $type belum didukung")
                }
            }
        }

        val textures = ArrayList<XfbinTexture>()
        val materials = ArrayList<XfbinMaterial>()
        fun addMaterial(m: JSONObject?) {
            val label = m?.optString("name").orEmpty().ifEmpty { "material ${materials.size}" }
            val pbr = m?.optJSONObject("pbrMetallicRoughness")
            var tex = -1
            try {
                val t = pbr?.optJSONObject("baseColorTexture")
                if (t != null) {
                    val source = json.getJSONArray("textures").getJSONObject(t.getInt("index")).getInt("source")
                    val view = views.getJSONObject(json.getJSONArray("images").getJSONObject(source).getInt("bufferView"))
                    val off = bin + view.optInt("byteOffset")
                    val len = view.getInt("byteLength")
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, off, len, size)
                    val opts = BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inPremultiplied = false
                        inSampleSize = 1
                        while (maxOf(size.outWidth, size.outHeight) / inSampleSize > 1024) inSampleSize *= 2
                    }
                    val bmp = BitmapFactory.decodeByteArray(bytes, off, len, opts) ?: error("gambar tidak terbaca")
                    val buf = ByteBuffer.allocate(bmp.width * bmp.height * 4)
                    bmp.copyPixelsToBuffer(buf)
                    tex = textures.size
                    textures.add(XfbinTexture(label, "glb", bmp.width, bmp.height, buf.array(), size.outWidth, size.outHeight, "GLB", "embedded"))
                    bmp.recycle()
                } else {
                    // warna polos dijadikan texture 1x1
                    val f: JSONArray? = pbr?.optJSONArray("baseColorFactor")
                    val rgba = ByteArray(4) { i ->
                        val v = f?.optDouble(i, 1.0) ?: 1.0
                        (if (i < 3) Math.pow(v, 1 / 2.2) * 255 else 255.0).toInt().toByte()
                    }
                    tex = textures.size
                    textures.add(XfbinTexture(label, "glb", 1, 1, rgba, 1, 1, "warna", "embedded"))
                }
            } catch (e: Exception) {
                report.note("texture $label: ${e.message}")
            }
            materials.add(XfbinMaterial(label, if (tex >= 0) listOf(label) else emptyList(), tex))
        }
        val list = json.optJSONArray("materials")
        for (i in 0 until (list?.length() ?: 0)) addMaterial(list!!.getJSONObject(i))
        val fallback = materials.size
        addMaterial(null)

        val meshes = ArrayList<XfbinMesh>()
        val nodes = json.getJSONArray("nodes")
        fun local(n: JSONObject): FloatArray {
            val out = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
            n.optJSONArray("matrix")?.let { m -> return FloatArray(16) { m.getDouble(it).toFloat() } }
            fun v(key: String, i: Int, d: Double) = n.optJSONArray(key)?.getDouble(i)?.toFloat() ?: d.toFloat()
            val x = v("rotation", 0, 0.0); val y = v("rotation", 1, 0.0); val z = v("rotation", 2, 0.0); val w = v("rotation", 3, 1.0)
            val s = FloatArray(3) { v("scale", it, 1.0) }
            floatArrayOf(1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w)).forEachIndexed { r, e -> out[r] = e * s[0] }
            floatArrayOf(2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w)).forEachIndexed { r, e -> out[4 + r] = e * s[1] }
            floatArrayOf(2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y)).forEachIndexed { r, e -> out[8 + r] = e * s[2] }
            for (i in 0..2) out[12 + i] = v("translation", i, 0.0)
            return out
        }
        fun visit(index: Int, parent: FloatArray, depth: Int) {
            if (depth > 100) return
            val n = nodes.getJSONObject(index)
            val world = FloatArray(16)
            android.opengl.Matrix.multiplyMM(world, 0, parent, 0, local(n), 0)
            if (n.has("mesh")) {
                val mesh = json.getJSONArray("meshes").getJSONObject(n.getInt("mesh"))
                // mesh ber-skin sudah berada di ruang bind, transform node diabaikan
                val m = if (n.has("skin")) FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) } else world
                val prims = mesh.getJSONArray("primitives")
                for (k in 0 until prims.length()) {
                    val p = prims.getJSONObject(k)
                    if (p.optInt("mode", 4) != 4) continue
                    val att = p.getJSONObject("attributes")
                    val raw = read(att.getInt("POSITION")).second
                    val count = raw.size / 3
                    val pos = FloatArray(raw.size) { val v = it / 3 * 3; val r = it % 3; m[r] * raw[v] + m[4 + r] * raw[v + 1] + m[8 + r] * raw[v + 2] + m[12 + r] }
                    val idx = if (p.has("indices")) read(p.getInt("indices")).second.let { f -> IntArray(f.size) { f[it].toInt() } } else IntArray(count) { it }
                    val nrm = FloatArray(raw.size)
                    for (t in 0 until idx.size / 3) {
                        val i0 = idx[t * 3] * 3; val i1 = idx[t * 3 + 1] * 3; val i2 = idx[t * 3 + 2] * 3
                        val ax = pos[i1] - pos[i0]; val ay = pos[i1 + 1] - pos[i0 + 1]; val az = pos[i1 + 2] - pos[i0 + 2]
                        val cx = pos[i2] - pos[i0]; val cy = pos[i2 + 1] - pos[i0 + 1]; val cz = pos[i2 + 2] - pos[i0 + 2]
                        for (i in intArrayOf(i0, i1, i2)) { nrm[i] += ay * cz - az * cy; nrm[i + 1] += az * cx - ax * cz; nrm[i + 2] += ax * cy - ay * cx }
                    }
                    for (v in 0 until count) {
                        val len = sqrt(nrm[v * 3] * nrm[v * 3] + nrm[v * 3 + 1] * nrm[v * 3 + 1] + nrm[v * 3 + 2] * nrm[v * 3 + 2]).coerceAtLeast(1e-12f)
                        for (r in 0..2) nrm[v * 3 + r] /= len
                    }
                    val uv = if (att.has("TEXCOORD_0")) read(att.getInt("TEXCOORD_0")).second else FloatArray(count * 2)
                    val label = mesh.optString("name").ifEmpty { "mesh" } + " #${meshes.size}"
                    meshes.add(XfbinMesh(label, label, pos, nrm, uv, ByteArray(count * 4) { -1 }, idx, p.optInt("material", fallback), false, "glb", null, null))
                }
            }
            val kids = n.optJSONArray("children")
            for (i in 0 until (kids?.length() ?: 0)) visit(kids!!.getInt(i), world, depth + 1)
        }
        val roots = json.getJSONArray("scenes").getJSONObject(json.optInt("scene")).getJSONArray("nodes")
        val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        for (i in 0 until roots.length()) visit(roots.getInt(i), identity, 0)
        require(meshes.isNotEmpty()) { "tidak ada mesh" }

        val min = FloatArray(3) { Float.MAX_VALUE }
        val max = FloatArray(3) { -Float.MAX_VALUE }
        for (m in meshes) for (i in m.positions.indices) { min[i % 3] = minOf(min[i % 3], m.positions[i]); max[i % 3] = maxOf(max[i % 3], m.positions[i]) }
        // diskalakan supaya seukuran model XFBIN di layar
        val largest = maxOf(max[0] - min[0], max[1] - min[1], max[2] - min[2]).coerceAtLeast(1e-6f)
        val scale = 180f / largest
        for (m in meshes) for (i in m.positions.indices) m.positions[i] *= scale
        val bounds = FloatArray(6) { if (it < 3) min[it] * scale else max[it - 3] * scale }
        facts.add("ukuran asli (X Y Z): ${max[0] - min[0]} ${max[1] - min[1]} ${max[2] - min[2]}")
        facts.add("tulang/skin: ${json.optJSONArray("skins")?.length() ?: 0}, animasi: ${json.optJSONArray("animations")?.length() ?: 0}")
        return XfbinModel(name, meshes, materials, textures, XfbinSkeleton(emptyList()), emptyList(), bounds, bounds.copyOf(), FloatArray(0), IntArray(0))
    }
}
