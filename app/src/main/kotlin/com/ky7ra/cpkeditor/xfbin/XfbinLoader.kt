package com.ky7ra.cpkeditor.xfbin

/** Lets the loader fetch textures that are stored next to the XFBIN (same CPK). */
fun interface ExternalTextures {
    /** [fileName] is a bare file name such as "3kksbody.nut"; returns its bytes or null when absent. */
    fun find(fileName: String): ByteArray?
}

class LoadOptions(
    val maxTextureSize: Int = 1024,
    val external: ExternalTextures? = null,
    val progress: (stage: String, fraction: Float) -> Unit = { _, _ -> },
    val isCancelled: () -> Boolean = { false },
)

class XfbinLoadResult(
    val displayName: String,
    val byteSize: Int,
    val model: XfbinModel?,
    val file: XfbinFile?,
    val report: XfbinReport,
    val fatal: XfbinIssue?,
    /** Facts for the debug report (counts, chosen level of detail, ...). */
    val facts: List<String>,
)

class LoadCancelled : Exception()

/**
 * Orchestrates the pipeline: container -> chunks -> intermediate model -> drawable meshes/materials/textures/skeleton.
 * Nothing here touches Android, so it is covered by plain JVM tests.
 */
object XfbinLoader {

    fun load(bytes: ByteArray, displayName: String, options: LoadOptions = LoadOptions()): XfbinLoadResult {
        val report = XfbinReport()
        val facts = ArrayList<String>()
        fun step(label: String, f: Float) {
            if (options.isCancelled()) throw LoadCancelled()
            options.progress(label, f)
        }
        var file: XfbinFile? = null
        try {
            step("Parsing XFBIN...", 0.02f)
            file = XfbinParser.parse(bytes, report)
            facts.add("container: version 0x${file.version.toString(16)}, ${file.chunks.size} chunks, ${file.pages.size} pages, ${file.maps.size} maps")
            facts.add("chunk types: " + file.typeHistogram().entries.joinToString { "${it.key.removePrefix("nuccChunk")}=${it.value}" })
            reportUnknownChunkTypes(file, report)

            step("Reading model...", 0.15f)
            val skeleton = buildSkeleton(file, report, facts)
            val modelChunks = selectModels(file, report, facts)
            if (modelChunks.isEmpty()) {
                val anims = file.chunks.filter { it.type == "nuccChunkAnm" }.mapNotNull { readAnimation(file, it) }
                if (anims.isNotEmpty()) {
                    val list = anims.take(12).joinToString("\n") { "${it.name}: ${it.frames} frame, ${it.boneTracks} tulang" }
                    throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "File animasi (tanpa model). ${anims.size} animasi terbaca:\n$list")
                }
                throw XfbinException(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "no nuccChunkModel found in this file, nothing to preview")
            }

            val materials = ArrayList<XfbinMaterial>()
            val materialByChunk = HashMap<Int, Int>()
            val textures = ArrayList<XfbinTexture>()
            val textureByChunk = HashMap<String, Int>()
            val meshes = ArrayList<XfbinMesh>()

            fun textureFor(ref: TextureRef, primary: Boolean): Int {
                val key = ref.path + "|" + ref.name
                textureByChunk[key]?.let { return it }
                val tex = loadTexture(file, ref, options, report, primary)
                val idx = if (tex == null) -1 else { textures.add(tex); textures.size - 1 }
                textureByChunk[key] = idx
                return idx
            }

            fun materialFor(chunk: XfbinChunk?): Int {
                if (chunk == null) return -1
                materialByChunk[chunk.index]?.let { return it }
                step("Reading materials...", 0.45f)
                val m = try {
                    val data = NucCChunkParser.material(file, chunk)
                    step("Reading textures...", 0.55f)
                    val diffuse = data.textures.firstOrNull()?.let { textureFor(it, true) } ?: -1
                    data.textures.drop(1).forEach { textureFor(it, false) }
                    XfbinMaterial(chunk.name, data.textures.map { it.name }, diffuse)
                } catch (e: XfbinException) {
                    report.issue(e.kind, "material ${chunk.name}", e.message ?: "")
                    XfbinMaterial(chunk.name, emptyList(), -1)
                }
                materials.add(m)
                materialByChunk[chunk.index] = materials.size - 1
                return materials.size - 1
            }

            for ((n, mc) in modelChunks.withIndex()) {
                step("Building mesh...", 0.3f + 0.4f * n / modelChunks.size)
                try {
                    val header = NucCChunkParser.modelHeader(file, mc)
                    val slots = Ndp3Parser.parse(file.bin, header.ndp3Offset, header.ndp3Size, mc.name)
                    val matRefs = try { NucCChunkParser.modelMaterialRefs(file, mc, header) } catch (e: XfbinException) {
                        report.issue(e.kind, "model ${mc.name}", e.message ?: ""); emptyList()
                    }
                    if (matRefs.size != slots.size) report.note("model '${mc.name}': ${slots.size} meshes but ${matRefs.size} material references")
                    val boneWorld = skeleton.bones.getOrNull(header.boneIndex)?.world
                    if (boneWorld == null) report.note("model '${mc.name}': bone index ${header.boneIndex} is outside the skeleton (${skeleton.bones.size} bones); rigid meshes are not moved")
                    for ((k, slot) in slots.withIndex()) {
                        val issue = slot.issue
                        if (issue != null) { report.issues.add(issue); continue }
                        val m = slot.mesh ?: continue
                        if (m.droppedTriangles > 0) report.issue(XfbinErrorKind.INVALID_INDEX_BUFFER, "${mc.name} g${m.groupIndex}/m${m.meshIndex}", "${m.droppedTriangles} triangles reference vertices outside the buffer and were dropped")
                        val mat = materialFor(matRefs.getOrNull(k))
                        meshes.add(toDrawable(mc, m, if (slots.size > 1) "${mc.name} #${k + 1}" else mc.name, mat, boneWorld, skeleton.bones.size, report, header.boneIndex))
                    }
                } catch (e: XfbinException) {
                    report.issue(e.kind, "model ${mc.name}", e.message ?: "")
                }
            }
            if (meshes.isEmpty()) {
                throw XfbinException(XfbinErrorKind.INVALID_VERTEX_BUFFER, "none of the ${modelChunks.size} model chunks could be read (see the issue list)")
            }

            step("Building mesh...", 0.85f)
            val bounds = MeshBuilder.bounds(meshes.map { it.positions }) ?: floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f)
            val fit = MeshBuilder.robustBounds(meshes.map { it.positions }) ?: bounds
            val joints = FloatArray(skeleton.bones.size * 3)
            val lines = ArrayList<Int>()
            for ((i, bone) in skeleton.bones.withIndex()) {
                joints[i * 3] = bone.world[12]; joints[i * 3 + 1] = bone.world[13]; joints[i * 3 + 2] = bone.world[14]
                if (bone.parent >= 0) { lines.add(bone.parent); lines.add(i) }
            }
            MeshBuilder.zUpToYUp(joints)

            val animChunks = file.chunks.filter { it.type.contains("Anm", true) || it.type.contains("Anim", true) }
            var animations = animChunks.mapNotNull { readAnimation(file, it) }
            // model tanpa animasi: ambil dari <kode>aws.xfbin di arsip yang sama
            if (animChunks.isEmpty() && displayName.length >= 4) animations = try {
                options.external?.find(displayName.take(4) + "aws.xfbin")?.let { bytes ->
                    val other = XfbinParser.parse(bytes)
                    other.chunks.filter { it.type == "nuccChunkAnm" }.mapNotNull { readAnimation(other, it) }
                } ?: emptyList()
            } catch (e: Exception) {
                report.note("animation file could not be read: ${e.message}")
                emptyList()
            }
            if (animations.size < animChunks.size) report.note("${animChunks.size - animations.size} animation chunk(s) could not be read")

            val model = XfbinModel(displayName, meshes, materials, textures, skeleton, animations, bounds, fit, joints, lines.toIntArray())
            facts.add("result: ${meshes.size} meshes, ${model.vertexCount} vertices, ${model.triangleCount} triangles, ${materials.size} materials, ${textures.size} textures, ${skeleton.bones.size} bones")
            step("Uploading GPU...", 0.95f)
            return XfbinLoadResult(displayName, bytes.size, model, file, report, null, facts)
        } catch (e: XfbinException) {
            val fatal = XfbinIssue(e.kind, "file", e.message ?: "", fatal = true)
            report.issues.add(fatal)
            return XfbinLoadResult(displayName, bytes.size, null, file, report, fatal, facts)
        } catch (e: LoadCancelled) {
            throw e
        } catch (e: OutOfMemoryError) {
            val fatal = XfbinIssue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "file", "out of memory while loading this model", fatal = true)
            report.issues.add(fatal)
            return XfbinLoadResult(displayName, bytes.size, null, file, report, fatal, facts)
        } catch (e: RuntimeException) {
            val fatal = XfbinIssue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "file", "internal error ${e.javaClass.simpleName}: ${e.message}", fatal = true)
            report.issues.add(fatal)
            return XfbinLoadResult(displayName, bytes.size, null, file, report, fatal, facts)
        }
    }

    private val knownTypes = setOf(
        XfbinFile.TYPE_NULL, XfbinFile.TYPE_PAGE, "nuccChunkIndex", XfbinFile.TYPE_MODEL, XfbinFile.TYPE_CLUMP,
        XfbinFile.TYPE_COORD, XfbinFile.TYPE_MATERIAL, XfbinFile.TYPE_TEXTURE, XfbinFile.TYPE_DYNAMICS,
    )

    private fun reportUnknownChunkTypes(file: XfbinFile, report: XfbinReport) {
        file.chunks.groupingBy { it.type }.eachCount().forEach { (t, n) ->
            if (t !in knownTypes) report.issue(XfbinErrorKind.UNKNOWN_CHUNK, t, "$n chunk(s) of a type this previewer does not decode; they are skipped")
        }
        val dyn = file.chunks.count { it.type == XfbinFile.TYPE_DYNAMICS }
        if (dyn > 0) report.note("$dyn nuccChunkDynamics chunk(s) are not decoded (structure not analysed)")
    }

    /** Skeleton from the clump (hierarchy + coord order); without a clump the coords are listed flat. */
    private fun buildSkeleton(file: XfbinFile, report: XfbinReport, facts: MutableList<String>): XfbinSkeleton {
        val clumps = file.chunksOfType(XfbinFile.TYPE_CLUMP)
        val coordChunks: List<XfbinChunk?>
        val parents: IntArray
        if (clumps.isNotEmpty()) {
            if (clumps.size > 1) report.note("${clumps.size} clump chunks; the first one is used")
            try {
                val clump = NucCChunkParser.clump(file, clumps[0])
                coordChunks = clump.coords
                parents = clump.parents
                facts.add("clump '${clump.name}': ${clump.coords.size} coords, ${clump.groups.size} model groups (distances ${clump.groups.joinToString { it.distance.toString() }}), ${clump.trailingBytes} trailing bytes")
            } catch (e: XfbinException) {
                report.issue(e.kind, "clump ${clumps[0].name}", e.message ?: "")
                return flatSkeleton(file, report)
            }
        } else {
            report.note("no clump chunk: bone hierarchy unknown, bones are shown unparented")
            return flatSkeleton(file, report)
        }
        return skeletonFrom(file, coordChunks, parents, report)
    }

    private fun flatSkeleton(file: XfbinFile, report: XfbinReport): XfbinSkeleton {
        val coords = file.chunksOfType(XfbinFile.TYPE_COORD)
        return skeletonFrom(file, coords, IntArray(coords.size) { -1 }, report)
    }

    private fun skeletonFrom(file: XfbinFile, chunks: List<XfbinChunk?>, parents: IntArray, report: XfbinReport): XfbinSkeleton {
        val n = chunks.size
        val local = arrayOfNulls<FloatArray>(n)
        val data = arrayOfNulls<CoordData>(n)
        for (i in 0 until n) {
            val c = chunks[i]
            if (c == null) { report.issue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "skeleton", "bone $i does not resolve to a coord chunk"); continue }
            try {
                val cd = NucCChunkParser.coord(file, c)
                data[i] = cd
                local[i] = NucCChunkParser.localMatrix(cd.position, cd.rotationDeg, cd.scale)
            } catch (e: XfbinException) {
                report.issue(e.kind, "coord ${c.name}", e.message ?: "")
            }
        }
        val world = arrayOfNulls<FloatArray>(n)
        val state = IntArray(n) // 0 new, 1 in progress, 2 done
        fun solve(i: Int): FloatArray {
            world[i]?.let { return it }
            val l = local[i] ?: identity()
            if (state[i] == 1) { report.issue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "skeleton", "parent cycle at bone $i"); return l }
            state[i] = 1
            val p = parents.getOrElse(i) { -1 }
            val w = if (p in 0 until n && p != i) multiply(solve(p), l) else l
            world[i] = w
            state[i] = 2
            return w
        }
        val bones = ArrayList<XfbinBone>(n)
        for (i in 0 until n) {
            val d = data[i]
            bones.add(
                XfbinBone(
                    i, d?.name ?: chunks[i]?.name ?: "bone$i", parents.getOrElse(i) { -1 },
                    d?.position ?: floatArrayOf(0f, 0f, 0f), d?.rotationDeg ?: floatArrayOf(0f, 0f, 0f), d?.scale ?: floatArrayOf(1f, 1f, 1f),
                    solve(i),
                ),
            )
        }
        return XfbinSkeleton(bones)
    }

    /** Level-of-detail choice: the clump group with the smallest distance; all models when there is no usable group. */
    private fun selectModels(file: XfbinFile, report: XfbinReport, facts: MutableList<String>): List<XfbinChunk> {
        val all = file.chunksOfType(XfbinFile.TYPE_MODEL)
        val clump = file.chunksOfType(XfbinFile.TYPE_CLUMP).firstOrNull()?.let {
            try { NucCChunkParser.clump(file, it) } catch (e: XfbinException) { null }
        }
        val group = clump?.groups?.filter { it.models.isNotEmpty() }?.minByOrNull { it.distance }
        if (group == null) {
            facts.add("models: no clump group, all ${all.size} model chunks are shown")
            return all
        }
        if (group.unresolved > 0) report.note("${group.unresolved} model reference(s) of the first clump group did not resolve")
        facts.add("models: ${group.models.size} of ${all.size} model chunks are in the nearest level of detail (distance ${group.distance}); the rest are other levels")
        return group.models.distinctBy { it.index }.sortedBy { it.index }
    }

    private fun toDrawable(
        chunk: XfbinChunk, m: Ndp3Mesh, name: String, materialIndex: Int,
        boneWorld: FloatArray?, boneCount: Int, report: XfbinReport, rigidBone: Int,
    ): XfbinMesh {
        val pos = m.positions.copyOf()
        val nrm = m.normals.copyOf()
        // rigid meshes are stored in the space of their bone; skinned vertices are already in model space
        if (!m.skinned && boneWorld != null) {
            MeshBuilder.transformPoints(pos, boneWorld)
            MeshBuilder.transformNormals(nrm, boneWorld)
        }
        MeshBuilder.zUpToYUp(pos)
        MeshBuilder.zUpToYUp(nrm)
        val bi = m.boneIndices
        if (bi != null && boneCount > 0) {
            val w = m.boneWeights!!
            var bad = 0
            for (i in bi.indices) if (w[i] > 0f && bi[i] >= boneCount) bad++
            if (bad > 0) report.issue(XfbinErrorKind.INVALID_VERTEX_BUFFER, name, "$bad weighted bone indices are outside the skeleton ($boneCount bones)")
        }
        var boneIds = bi
        var weights = m.boneWeights
        if (boneIds == null && !m.skinned && rigidBone in 0 until boneCount) {
            val n = pos.size / 3
            boneIds = IntArray(n * 4) { rigidBone }
            weights = FloatArray(n * 4) { if (it % 4 == 0) 1f else 0f }
        }
        return XfbinMesh(name, chunk.name, pos, nrm, m.uvs, m.colors, m.indices, materialIndex, m.skinned, m.description, boneIds, weights)
    }

    /** Embedded NUT first, then a file of the same name in the CPK. Missing diffuse textures are reported, others only noted. */
    private fun loadTexture(file: XfbinFile, ref: TextureRef, options: LoadOptions, report: XfbinReport, primary: Boolean): XfbinTexture? {
        val chunk = ref.chunk
        if (chunk != null && chunk.size >= 0x30) {
            try {
                val at = file.bin.find("NTP3", chunk.dataOffset, 0x20)
                if (at >= 0) {
                    val images = TextureDecoder.parseNut(file.bin, at)
                    if (images.size > 1) report.note("texture '${ref.name}' holds ${images.size} images; the first one is used (how the model picks one is not known)")
                    val img = TextureDecoder.decodeNut(file.bin, images[0], options.maxTextureSize)
                    return XfbinTexture(ref.name, ref.path, img.width, img.height, img.rgba, img.sourceWidth, img.sourceHeight, img.format, "embedded")
                }
            } catch (e: XfbinException) {
                report.issue(e.kind, "texture ${ref.name}", e.message ?: "")
            }
        }
        val ext = options.external
        if (ext != null) {
            val base = ref.path.replace('\\', '/').substringAfterLast('/')
            val stem = base.substringBeforeLast('.', base)
            val candidates = listOf(base, "$stem.nut", "$stem.dds").distinct()
            for (c in candidates) {
                val bytes = try { ext.find(c) } catch (e: Exception) { null } ?: continue
                try {
                    val img = if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "DDS ") {
                        TextureDecoder.decodeDds(bytes, options.maxTextureSize)
                    } else {
                        val b = Bin(bytes)
                        TextureDecoder.decodeNut(b, TextureDecoder.parseNut(b, 0)[0], options.maxTextureSize)
                    }
                    return XfbinTexture(ref.name, ref.path, img.width, img.height, img.rgba, img.sourceWidth, img.sourceHeight, img.format, "cpk:$c")
                } catch (e: XfbinException) {
                    report.issue(e.kind, "texture $c", e.message ?: "")
                }
            }
        }
        if (primary) report.issue(XfbinErrorKind.MISSING_TEXTURE, "texture ${ref.name}", "Texture tidak ditemukan (${ref.path})")
        else report.note("secondary texture '${ref.name}' (${ref.path}) not found; it is not used for drawing")
        return null
    }

    private fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /** a * b for column-major 4x4 matrices. */
    private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val r = FloatArray(16)
        for (col in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + row] * b[col * 4 + k]
            r[col * 4 + row] = s
        }
        return r
    }
}

/** Header animasi: panjang (x100), satuan frame, jumlah entry, loop, clump, entry lain, parent; lalu entry. */
private fun readAnimation(file: XfbinFile, chunk: XfbinChunk): XfbinAnimation? = try {
    val b = file.bin
    var p = chunk.dataOffset
    val frames = b.int(p) / 100
    val step = b.int(p + 4)
    val entries = b.u16(p + 8)
    val clumps = b.u16(p + 12)
    val others = b.u16(p + 14)
    val parents = b.int(p + 16)
    p += 20
    val names = ArrayList<List<String?>>()
    repeat(clumps) {
        val count = b.u16(p + 4)
        names.add(List(count) { i -> file.resolveMap(chunk, b.u32(p + 8 + 4 * i))?.let { file.mapName(it) } })
        p += 8 + 4 * (count + b.u16(p + 6))
    }
    p += 4 * others + 8 * parents
    val tracks = HashMap<String, Track>()
    val sizes = mapOf(5 to 12, 6 to 16, 8 to 12, 10 to 20, 11 to 4, 12 to 8, 15 to 2, 16 to 6, 17 to 8, 20 to 3, 21 to 12, 22 to 4, 24 to 4)
    var bones = 0
    var ok = step == 100
    var n = 0
    while (ok && n++ < entries) {
        var track: Track? = null
        if (b.u16(p + 4) == 1) {
            bones++
            // nomor tulang dihitung mulai dari "trall", bukan dari awal daftar referensi
            val list = names.getOrNull(b.u16(p))
            val shift = list?.indexOfFirst { it?.endsWith("trall") == true }?.coerceAtLeast(0) ?: 0
            val name = list?.getOrNull(b.u16(p + 2) + shift)
            if (name != null) track = tracks.getOrPut(name) { Track() }
        }
        val curves = b.u16(p + 6)
        val head = p + 8
        p = head + 8 * curves
        for (i in 0 until curves) {
            val size = sizes[b.u16(head + 8 * i + 2)]
            if (size == null) { ok = false; break }
            val format = b.u16(head + 8 * i + 2)
            val count = b.u16(head + 8 * i + 4)
            val channel = b.u16(head + 8 * i)
            if (track != null && channel < 3 && p + size * count <= chunk.dataEnd) readKeys(b, p, format, count)?.let { track.keys[channel] = it }
            p += (size * count + 3) and 3.inv()
        }
        if (p > chunk.dataEnd) ok = false
    }
    if (ok) XfbinAnimation(chunk.name, frames / 30f, frames, bones, tracks) else null
} catch (e: RuntimeException) {
    null
}

/** Format kurva: 5/8 = 3 float per frame, 6 = waktu + 3 float, 10 = waktu + quat, 16 = skala short, 17 = quat short. */
private fun readKeys(b: Bin, start: Int, format: Int, count: Int): MutableList<Pair<Float, FloatArray>>? {
    fun f(o: Int) = java.lang.Float.intBitsToFloat(b.u32(o).toInt())
    fun s(o: Int) = b.u16(o).toShort().toFloat()
    val out = ArrayList<Pair<Float, FloatArray>>(count)
    for (i in 0 until count) {
        when (format) {
            5, 8 -> out.add(i.toFloat() to FloatArray(3) { f(start + 12 * i + 4 * it) })
            6 -> { val o = start + 16 * i; val t = b.u32(o).toInt(); if (t >= 0) out.add(t / 100f to FloatArray(3) { f(o + 4 + 4 * it) }) }
            10 -> { val o = start + 20 * i; val t = b.u32(o).toInt(); if (t >= 0) out.add(t / 100f to FloatArray(4) { f(o + 4 + 4 * it) }) }
            16 -> out.add(i.toFloat() to FloatArray(3) { s(start + 6 * i + 2 * it) / 4096f })
            17 -> out.add(i.toFloat() to FloatArray(4) { s(start + 8 * i + 2 * it) / 16384f })
            else -> return null
        }
    }
    return out
}
