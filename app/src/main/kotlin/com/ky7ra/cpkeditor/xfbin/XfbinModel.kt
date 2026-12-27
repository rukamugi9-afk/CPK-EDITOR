package com.ky7ra.cpkeditor.xfbin

/** One bone (nuccChunkCoord). Transform values are relative to the parent, exactly as stored. */
class XfbinBone(
    val index: Int,
    val name: String,
    val parent: Int,
    val position: FloatArray,
    /** Euler angles in degrees, applied as Rx * Ry * Rz (verified against skin weights of the sample files). */
    val rotationDeg: FloatArray,
    val scale: FloatArray,
    /** Column-major 4x4 world matrix in the file's own (Z-up) space. */
    val world: FloatArray,
)

class XfbinSkeleton(val bones: List<XfbinBone>) {
    val isEmpty: Boolean get() = bones.isEmpty()
}

/** A decoded texture, RGBA8888, possibly down-scaled for preview. */
class XfbinTexture(
    val name: String,
    val path: String,
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val format: String,
    /** "embedded" (inside the XFBIN) or "cpk:<path>" for a file found in the same CPK. */
    val origin: String,
)

class XfbinMaterial(
    val name: String,
    /** Names of the referenced texture chunks, in file order. The first one is used as the diffuse map. */
    val textureNames: List<String>,
    /** Index into [XfbinModel.textures] of the diffuse texture, or -1 when it could not be loaded. */
    val diffuseTexture: Int,
)

/**
 * A drawable mesh in viewer space (Y up). [positions] are already in world space, so rigid
 * pieces have been moved by their bone and skinned pieces are shown in bind pose.
 */
class XfbinMesh(
    val name: String,
    val chunkName: String,
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    /** RGBA bytes, 4 per vertex. */
    val colors: ByteArray,
    val indices: IntArray,
    val materialIndex: Int,
    val skinned: Boolean,
    val formatDescription: String,
    /** Bone indices (4 per vertex) and weights (4 per vertex); null for rigid meshes. */
    val boneIndices: IntArray?,
    val boneWeights: FloatArray?,
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
}

/** Placeholder for the animation interface; the sample files contain no animation data. */
class XfbinAnimation(val name: String, val durationSeconds: Float, val frames: Int = 0, val boneTracks: Int = 0, val tracks: Map<String, Track> = emptyMap())

class XfbinModel(
    val name: String,
    val meshes: List<XfbinMesh>,
    val materials: List<XfbinMaterial>,
    val textures: List<XfbinTexture>,
    val skeleton: XfbinSkeleton,
    val animations: List<XfbinAnimation>,
    /** Axis aligned bounds of all meshes: minX, minY, minZ, maxX, maxY, maxZ. */
    val bounds: FloatArray,
    /** Same layout, but ignoring the outermost 0.5% of vertices per axis, so a stray dummy mesh cannot ruin "fit to view". */
    val fitBounds: FloatArray,
    /** Skeleton joints in viewer space, 3 floats each, and (parent,child) pairs for lines. */
    val boneJoints: FloatArray,
    val boneLines: IntArray,
) {
    val vertexCount: Int get() = meshes.sumOf { it.vertexCount }
    val triangleCount: Int get() = meshes.sumOf { it.triangleCount }
}
