package com.ky7ra.cpkeditor.xfbin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.Matrix
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pembaca .glb (glTF 2.0) untuk pratinjau saja: mesh segitiga dan tekstur warna dasar, tanpa animasi. */
object GlbLoader {
    fun load(bytes: ByteArray, name: String): XfbinLoadResult {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 20 && buf.getInt(0) == 0x46546C67) { "Bukan file GLB" }
        val jsonLength = buf.getInt(12)
        val json = JSONObject(String(bytes, 20, jsonLength, Charsets.UTF_8))
        val bin = 20 + jsonLength + 8
        val required = json.optJSONArray("extensionsRequired")?.toString().orEmpty()
        require("draco" !in required && "meshopt" !in required) { "GLB terkompresi belum didukung" }

        val accessors = json.getJSONArray("accessors")
        val views = json.getJSONArray("bufferViews")

        fun read(index: Int): Pair<FloatArray, Int> {
            val a = accessors.getJSONObject(index)
            require(!a.has("sparse")) { "Sparse accessor belum didukung" }
            val view = views.getJSONObject(a.getInt("bufferView"))
            val n = when (a.getString("type")) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; else -> 16 }
            val type = a.getInt("componentType")
            val size = when (type) { 5120, 5121 -> 1; 5122, 5123 -> 2; else -> 4 }
            val stride = view.optInt("byteStride", n * size)
            val start = bin + view.optInt("byteOffset") + a.optInt("byteOffset")
            val count = a.getInt("count")
            val normalized = a.optBoolean("normalized")
            val out = FloatArray(count * n)
            for (i in 0 until count) for (c in 0 until n) {
                val p = start + i * stride + c * size
                out[i * n + c] = when (type) {
                    5121 -> (buf.get(p).toInt() and 255).toFloat() / if (normalized) 255f else 1f
                    5123 -> (buf.getShort(p).toInt() and 65535).toFloat() / if (normalized) 65535f else 1f
                    5125 -> buf.getInt(p).toFloat()
                    5120 -> buf.get(p).toFloat() / if (normalized) 127f else 1f
                    5122 -> buf.getShort(p).toFloat() / if (normalized) 32767f else 1f
                    else -> buf.getFloat(p)
                }
            }
            return out to n
        }

        fun texture(image: Int): XfbinTexture? {
            val img = json.getJSONArray("images").getJSONObject(image)
            if (!img.has("bufferView")) return null
            val view = views.getJSONObject(img.getInt("bufferView"))
            val offset = bin + view.optInt("byteOffset")
            val length = view.getInt("byteLength")
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, offset, length, info)
            var sample = 1
            while (maxOf(info.outWidth, info.outHeight) / sample > 1024) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample; inPremultiplied = false }
            val bitmap = BitmapFactory.decodeByteArray(bytes, offset, length, options) ?: return null
            val argb = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val rgba = ByteBuffer.allocate(argb.width * argb.height * 4)
            argb.copyPixelsToBuffer(rgba)
            val label = img.optString("name", "image$image")
            return XfbinTexture(label, label, argb.width, argb.height, rgba.array(), info.outWidth, info.outHeight,
                img.optString("mimeType"), "embedded")
        }

        val textures = ArrayList<XfbinTexture>()
        val materials = ArrayList<XfbinMaterial>()
        val factors = ArrayList<FloatArray>()
        val cache = HashMap<Int, Int>()
        val list = json.optJSONArray("materials")
        for (i in 0 until (list?.length() ?: 0)) {
            val m = list!!.getJSONObject(i)
            val pbr = m.optJSONObject("pbrMetallicRoughness")
            var diffuse = -1
            val ref = pbr?.optJSONObject("baseColorTexture")
            if (ref != null) {
                val source = json.getJSONArray("textures").getJSONObject(ref.getInt("index")).optInt("source", -1)
                if (source >= 0) diffuse = cache.getOrPut(source) {
                    texture(source)?.let { textures.add(it); textures.lastIndex } ?: -1
                }
            }
            val f = pbr?.optJSONArray("baseColorFactor")
            factors.add(FloatArray(4) { f?.getDouble(it)?.toFloat() ?: 1f })
            val used = if (diffuse >= 0) listOf(textures[diffuse].name) else emptyList()
            materials.add(XfbinMaterial(m.optString("name", "material$i"), used, diffuse))
        }

        val nodes = json.getJSONArray("nodes")
        val world = arrayOfNulls<FloatArray>(nodes.length())
        fun local(i: Int): FloatArray {
            val n = nodes.getJSONObject(i)
            n.optJSONArray("matrix")?.let { a -> return FloatArray(16) { a.getDouble(it).toFloat() } }
            fun v(key: String, k: Int, d: Float) = n.optJSONArray(key)?.getDouble(k)?.toFloat() ?: d
            val x = v("rotation", 0, 0f)
            val y = v("rotation", 1, 0f)
            val z = v("rotation", 2, 0f)
            val w = v("rotation", 3, 1f)
            val sx = v("scale", 0, 1f)
            val sy = v("scale", 1, 1f)
            val sz = v("scale", 2, 1f)
            return floatArrayOf(
                (1 - 2 * (y * y + z * z)) * sx, 2 * (x * y + z * w) * sx, 2 * (x * z - y * w) * sx, 0f,
                2 * (x * y - z * w) * sy, (1 - 2 * (x * x + z * z)) * sy, 2 * (y * z + x * w) * sy, 0f,
                2 * (x * z + y * w) * sz, 2 * (y * z - x * w) * sz, (1 - 2 * (x * x + y * y)) * sz, 0f,
                v("translation", 0, 0f), v("translation", 1, 0f), v("translation", 2, 0f), 1f,
            )
        }
        fun multiply(a: FloatArray, b: FloatArray) = FloatArray(16).also { Matrix.multiplyMM(it, 0, a, 0, b, 0) }
        fun walk(i: Int, parent: FloatArray, depth: Int) {
            if (depth > 200 || world[i] != null) return
            val m = multiply(parent, local(i))
            world[i] = m
            val children = nodes.getJSONObject(i).optJSONArray("children") ?: return
            for (c in 0 until children.length()) walk(children.getInt(c), m, depth + 1)
        }
        val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        val isChild = HashSet<Int>()
        for (i in 0 until nodes.length()) {
            val c = nodes.getJSONObject(i).optJSONArray("children") ?: continue
            for (k in 0 until c.length()) isChild.add(c.getInt(k))
        }
        for (i in 0 until nodes.length()) if (i !in isChild) walk(i, identity, 0)

        val meshes = ArrayList<XfbinMesh>()
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            if (!node.has("mesh")) continue
            var transform = world[i] ?: identity
            val skinned = node.has("skin")
            if (skinned) {
                // pose ikat: matriks tulang pertama x inverse bind matrix pertama
                val skin = json.getJSONArray("skins").getJSONObject(node.getInt("skin"))
                val joint = world[skin.getJSONArray("joints").getInt(0)] ?: identity
                transform = if (skin.has("inverseBindMatrices"))
                    multiply(joint, read(skin.getInt("inverseBindMatrices")).first.copyOf(16)) else identity
            }
            val mesh = json.getJSONArray("meshes").getJSONObject(node.getInt("mesh"))
            val primitives = mesh.getJSONArray("primitives")
            for (p in 0 until primitives.length()) {
                val prim = primitives.getJSONObject(p)
                if (prim.optInt("mode", 4) != 4) continue
                val attributes = prim.getJSONObject("attributes")
                val pos = read(attributes.getInt("POSITION")).first
                val count = pos.size / 3
                val normals = if (attributes.has("NORMAL")) read(attributes.getInt("NORMAL")).first
                    else FloatArray(count * 3) { if (it % 3 == 1) 1f else 0f }
                val v = FloatArray(4)
                val r = FloatArray(4)
                for (k in 0 until count) {
                    for ((array, w) in listOf(pos to 1f, normals to 0f)) {
                        v[0] = array[k * 3]; v[1] = array[k * 3 + 1]; v[2] = array[k * 3 + 2]; v[3] = w
                        Matrix.multiplyMV(r, 0, transform, 0, v, 0)
                        array[k * 3] = r[0]; array[k * 3 + 1] = r[1]; array[k * 3 + 2] = r[2]
                    }
                }
                val uv = if (attributes.has("TEXCOORD_0")) read(attributes.getInt("TEXCOORD_0")).first else FloatArray(count * 2)
                val material = prim.optInt("material", -1)
                val factor = factors.getOrNull(material) ?: floatArrayOf(1f, 1f, 1f, 1f)
                val colors = ByteArray(count * 4) { (factor[it % 4].coerceIn(0f, 1f) * 255).toInt().toByte() }
                val indices = if (prim.has("indices")) {
                    val raw = read(prim.getInt("indices")).first
                    IntArray(raw.size) { raw[it].toInt() }
                } else IntArray(count) { it }
                val label = mesh.optString("name", "mesh$i") + "_$p"
                meshes.add(XfbinMesh(label, label, pos, normals, uv, colors, indices, material, skinned, "GLB", null, null))
            }
        }
        require(meshes.isNotEmpty()) { "Tidak ada mesh segitiga" }
        val bounds = MeshBuilder.bounds(meshes.map { it.positions }) ?: floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f)
        val fit = MeshBuilder.robustBounds(meshes.map { it.positions }) ?: bounds
        val model = XfbinModel(name, meshes, materials, textures, XfbinSkeleton(emptyList()), emptyList(),
            bounds, fit, FloatArray(0), IntArray(0))
        return XfbinLoadResult(name, bytes.size, model, null, XfbinReport(), null, listOf("format: GLB"))
    }
}
