package com.ky7ra.cpkeditor.preview

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.ky7ra.cpkeditor.xfbin.XfbinModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL ES 3.0 renderer for an [XfbinModel]. It only draws: the model, settings and hidden-mesh set are handed
 * in from the UI thread and picked up on the GL thread. GPU objects are created lazily on the GL thread and
 * released by [release] (queued onto the GL thread by the view) or lost with the context.
 */
class ModelRenderer(val camera: OrbitCamera) : GLSurfaceView.Renderer {

    @Volatile private var pendingModel: XfbinModel? = null
    @Volatile private var modelChanged = false
    @Volatile var settings: ViewSettings = ViewSettings()
    @Volatile var hiddenMeshes: Set<Int> = emptySet()
    @Volatile var onUploaded: (() -> Unit)? = null
    @Volatile var userTouching = false

    private var gpu: GpuModel? = null
    private var meshProgram = 0
    private var lineProgram = 0
    private var width = 1
    private var height = 1
    private var lastFrameNanos = 0L
    private var appliedSmooth: Boolean? = null
    private var anisotropySupported = false

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val eye = FloatArray(3)

    fun setModel(model: XfbinModel?) {
        pendingModel = model
        modelChanged = true
    }

    // ---- GLSurfaceView.Renderer -------------------------------------------------------------

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        // A new context: everything created before is gone, so forget it instead of deleting it.
        gpu = null
        appliedSmooth = null
        modelChanged = true
        GLES30.glClearColor(0.055f, 0.055f, 0.07f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        meshProgram = link(MESH_VS, MESH_FS)
        lineProgram = link(LINE_VS, LINE_FS)
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        anisotropySupported = ext.contains("GL_EXT_texture_filter_anisotropic")
    }

    override fun onSurfaceChanged(unused: GL10?, w: Int, h: Int) {
        width = maxOf(w, 1); height = maxOf(h, 1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(unused: GL10?) {
        if (modelChanged) {
            modelChanged = false
            com.ky7ra.cpkeditor.xfbin.AnimPlayer.skeleton = null
            com.ky7ra.cpkeditor.xfbin.AnimPlayer.clip = null
            gpu?.release()
            gpu = null
            val m = pendingModel
            if (m != null) {
                gpu = try { GpuModel.upload(m) } catch (e: RuntimeException) { null }
                camera.fit(m.fitBounds, width.toFloat() / height)
                onUploaded?.invoke()
            }
        }
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0f else ((now - lastFrameNanos) / 1e9f).coerceAtMost(0.1f)
        lastFrameNanos = now
        val s = settings
        if (s.autoRotate && !userTouching) camera.yawDeg = (camera.yawDeg + dt * 24f) % 360f

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val g = gpu ?: return
        val player = com.ky7ra.cpkeditor.xfbin.AnimPlayer
        player.update()
        val playing = player.clip != null
        for (m in g.meshes) {
            if (!playing && !m.posed) continue
            player.skin(m.source, m.vertices, STRIDE)
            m.vertices.position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, m.vertices.capacity(), m.vertices)
            m.posed = playing
        }
        applyFiltering(g, s.smoothTextures)

        camera.eye(eye)
        Matrix.perspectiveM(proj, 0, camera.fovDeg, width.toFloat() / height, camera.near, camera.far)
        Matrix.setLookAtM(view, 0, eye[0], eye[1], eye[2], camera.targetX, camera.targetY, camera.targetZ, 0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        if (s.wireframe) drawWireframe(g) else drawSolid(g, s)
        if (s.normals) drawNormals(g)
        if (s.skeleton) drawSkeleton(g)
    }

    // ---- drawing ----------------------------------------------------------------------------

    private fun drawSolid(g: GpuModel, s: ViewSettings) {
        GLES30.glUseProgram(meshProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(meshProgram, "uMvp"), 1, false, vp, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(meshProgram, "uView"), 1, false, view, 0)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(meshProgram, "uLight"), -0.4f, 0.5f, 0.77f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(meshProgram, "uTex"), 0)
        val useTex = GLES30.glGetUniformLocation(meshProgram, "uUseTex")
        val base = GLES30.glGetUniformLocation(meshProgram, "uBase")
        val useCol = GLES30.glGetUniformLocation(meshProgram, "uUseColor")
        GLES30.glUniform1i(useCol, if (s.vertexColors) 1 else 0)
        val hidden = hiddenMeshes
        for ((i, m) in g.meshes.withIndex()) {
            if (i in hidden) continue
            val tex = if (s.textures) m.texture else 0
            GLES30.glUniform1i(useTex, if (tex != 0) 1 else 0)
            GLES30.glUniform3f(base, 0.72f, 0.72f, 0.75f)
            if (tex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            }
            GLES30.glBindVertexArray(m.vao)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun drawWireframe(g: GpuModel) {
        GLES30.glUseProgram(lineProgram)
        setLineUniforms(0.85f, 0.88f, 0.95f, 1f)
        val hidden = hiddenMeshes
        for ((i, m) in g.meshes.withIndex()) {
            if (i in hidden) continue
            GLES30.glBindVertexArray(m.wireVao)
            GLES30.glDrawElements(GLES30.GL_LINES, m.wireCount, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun drawNormals(g: GpuModel) {
        if (g.normalCount == 0) return
        GLES30.glUseProgram(lineProgram)
        setLineUniforms(0.25f, 0.85f, 1f, 1f)
        GLES30.glBindVertexArray(g.normalVao)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, g.normalCount)
        GLES30.glBindVertexArray(0)
    }

    private fun drawSkeleton(g: GpuModel) {
        if (g.boneJointCount == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST) // bones are inside the body: draw them on top
        GLES30.glUseProgram(lineProgram)
        setLineUniforms(1f, 0.42f, 0.2f, 1f)
        com.ky7ra.cpkeditor.xfbin.AnimPlayer.current?.let { j ->
            if (j.size == g.boneJointCount * 3) {
                val buf = ByteBuffer.allocateDirect(j.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                buf.put(j).position(0)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, g.boneVbo)
                GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, j.size * 4, buf)
            }
        }
        GLES30.glBindVertexArray(g.boneVao)
        if (g.boneLineCount > 0) GLES30.glDrawElements(GLES30.GL_LINES, g.boneLineCount, GLES30.GL_UNSIGNED_INT, 0)
        setLineUniforms(1f, 0.85f, 0.3f, 1f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(lineProgram, "uPointSize"), 9f)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, g.boneJointCount)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(lineProgram, "uPointSize"), 1f)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun setLineUniforms(r: Float, gr: Float, b: Float, a: Float) {
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(lineProgram, "uMvp"), 1, false, vp, 0)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(lineProgram, "uColor"), r, gr, b, a)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(lineProgram, "uPointSize"), 1f)
    }

    private fun applyFiltering(g: GpuModel, smooth: Boolean) {
        if (appliedSmooth == smooth) return
        appliedSmooth = smooth
        for (t in g.textures) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (smooth) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, if (smooth) GLES30.GL_LINEAR else GLES30.GL_NEAREST)
            if (anisotropySupported) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, TEXTURE_MAX_ANISOTROPY_EXT, if (smooth) 4f else 1f)
        }
    }

    /** Must run on the GL thread (the view queues it). */
    fun release() {
        gpu?.release()
        gpu = null
        modelChanged = false
        com.ky7ra.cpkeditor.xfbin.AnimPlayer.skeleton = null
        com.ky7ra.cpkeditor.xfbin.AnimPlayer.clip = null
        pendingModel = null
    }

    // ---- GPU objects ------------------------------------------------------------------------

    private class GpuMesh(
        val vao: Int, val vbo: Int, val ibo: Int, val indexCount: Int,
        val wireVao: Int, val wireIbo: Int, val wireCount: Int, val texture: Int,
        val source: com.ky7ra.cpkeditor.xfbin.XfbinMesh, val vertices: ByteBuffer,
    ) {
        var posed = false
    }

    private class GpuModel(
        val meshes: List<GpuMesh>,
        val textures: IntArray,
        val normalVao: Int, val normalVbo: Int, val normalCount: Int,
        val boneVao: Int, val boneVbo: Int, val boneIbo: Int, val boneJointCount: Int, val boneLineCount: Int,
    ) {
        fun release() {
            val vaos = ArrayList<Int>(); val bufs = ArrayList<Int>()
            for (m in meshes) { vaos.add(m.vao); vaos.add(m.wireVao); bufs.add(m.vbo); bufs.add(m.ibo); bufs.add(m.wireIbo) }
            vaos.add(normalVao); vaos.add(boneVao)
            bufs.add(normalVbo); bufs.add(boneVbo); bufs.add(boneIbo)
            delete(vaos.filter { it != 0 }.toIntArray(), true)
            delete(bufs.filter { it != 0 }.toIntArray(), false)
            if (textures.isNotEmpty()) GLES30.glDeleteTextures(textures.size, textures, 0)
        }

        private fun delete(ids: IntArray, vao: Boolean) {
            if (ids.isEmpty()) return
            if (vao) GLES30.glDeleteVertexArrays(ids.size, ids, 0) else GLES30.glDeleteBuffers(ids.size, ids, 0)
        }

        companion object {
            fun upload(model: XfbinModel): GpuModel {
                val texIds = IntArray(model.textures.size)
                if (texIds.isNotEmpty()) GLES30.glGenTextures(texIds.size, texIds, 0)
                for ((i, t) in model.textures.withIndex()) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[i])
                    val buf = ByteBuffer.allocateDirect(t.rgba.size).order(ByteOrder.nativeOrder())
                    buf.put(t.rgba).position(0)
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, t.width, t.height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
                }
                val size = model.fitBounds.let { maxOf(it[3] - it[0], it[4] - it[1], it[5] - it[2]) }

                val meshes = ArrayList<GpuMesh>()
                val normalVerts = ArrayList<FloatArray>()
                for (m in model.meshes) {
                    val n = m.vertexCount
                    val vb = ByteBuffer.allocateDirect(n * STRIDE).order(ByteOrder.nativeOrder())
                    for (i in 0 until n) {
                        vb.putFloat(m.positions[i * 3]).putFloat(m.positions[i * 3 + 1]).putFloat(m.positions[i * 3 + 2])
                        vb.putFloat(m.normals[i * 3]).putFloat(m.normals[i * 3 + 1]).putFloat(m.normals[i * 3 + 2])
                        vb.putFloat(m.uvs[i * 2]).putFloat(m.uvs[i * 2 + 1])
                        vb.put(m.colors[i * 4]).put(m.colors[i * 4 + 1]).put(m.colors[i * 4 + 2]).put(m.colors[i * 4 + 3])
                    }
                    vb.position(0)
                    val ib = intBuffer(m.indices)
                    val wire = wireIndices(m.indices)
                    val wb = intBuffer(wire)

                    val ids = IntArray(3); GLES30.glGenBuffers(3, ids, 0)
                    val vaos = IntArray(2); GLES30.glGenVertexArrays(2, vaos, 0)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
                    GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * STRIDE, vb, GLES30.GL_STATIC_DRAW)
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
                    GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[2])
                    GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, wire.size * 4, wb, GLES30.GL_STATIC_DRAW)

                    // solid VAO
                    GLES30.glBindVertexArray(vaos[0])
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
                    attribs()
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
                    // wireframe VAO (positions only matter to the line shader)
                    GLES30.glBindVertexArray(vaos[1])
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
                    attribs()
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[2])
                    GLES30.glBindVertexArray(0)

                    val mat = model.materials.getOrNull(m.materialIndex)
                    val tex = mat?.diffuseTexture?.takeIf { it >= 0 && it < texIds.size }?.let { texIds[it] } ?: 0
                    meshes.add(GpuMesh(vaos[0], ids[0], ids[1], m.indices.size, vaos[1], ids[2], wire.size, tex, m, vb))

                    // a normal line for at most ~1500 vertices per mesh
                    val step = maxOf(1, n / 1500)
                    val lines = FloatArray(((n + step - 1) / step) * 6)
                    var k = 0
                    var i = 0
                    while (i < n) {
                        for (c in 0..2) {
                            lines[k + c] = m.positions[i * 3 + c]
                            lines[k + 3 + c] = m.positions[i * 3 + c] + m.normals[i * 3 + c] * size * 0.02f
                        }
                        k += 6; i += step
                    }
                    normalVerts.add(lines)
                }
                // normals: one shared buffer
                val totalNormalFloats = normalVerts.sumOf { it.size }
                val nb = ByteBuffer.allocateDirect(totalNormalFloats * 4).order(ByteOrder.nativeOrder())
                for (a in normalVerts) for (f in a) nb.putFloat(f)
                nb.position(0)
                val nIds = IntArray(1); GLES30.glGenBuffers(1, nIds, 0)
                val nVao = IntArray(1); GLES30.glGenVertexArrays(1, nVao, 0)
                GLES30.glBindVertexArray(nVao[0])
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, nIds[0])
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, totalNormalFloats * 4, nb, GLES30.GL_STATIC_DRAW)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)

                // skeleton
                val jb = ByteBuffer.allocateDirect(model.boneJoints.size * 4).order(ByteOrder.nativeOrder())
                for (f in model.boneJoints) jb.putFloat(f)
                jb.position(0)
                val bIds = IntArray(2); GLES30.glGenBuffers(2, bIds, 0)
                val bVao = IntArray(1); GLES30.glGenVertexArrays(1, bVao, 0)
                GLES30.glBindVertexArray(bVao[0])
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bIds[0])
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, model.boneJoints.size * 4, jb, GLES30.GL_STATIC_DRAW)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bIds[1])
                GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, model.boneLines.size * 4, intBuffer(model.boneLines), GLES30.GL_STATIC_DRAW)
                GLES30.glBindVertexArray(0)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

                return GpuModel(
                    meshes, texIds, nVao[0], nIds[0], totalNormalFloats / 3,
                    bVao[0], bIds[0], bIds[1], model.boneJoints.size / 3, model.boneLines.size,
                )
            }

            private fun attribs() {
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, STRIDE, 0)
                GLES30.glEnableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, STRIDE, 12)
                GLES30.glEnableVertexAttribArray(2)
                GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, STRIDE, 24)
                GLES30.glEnableVertexAttribArray(3)
                GLES30.glVertexAttribPointer(3, 4, GLES30.GL_UNSIGNED_BYTE, true, STRIDE, 32)
            }

            private fun intBuffer(a: IntArray): IntBuffer {
                val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
                b.put(a).position(0)
                return b
            }

            private fun wireIndices(tri: IntArray): IntArray {
                val out = IntArray(tri.size * 2)
                var k = 0
                var i = 0
                while (i + 2 < tri.size) {
                    out[k++] = tri[i]; out[k++] = tri[i + 1]
                    out[k++] = tri[i + 1]; out[k++] = tri[i + 2]
                    out[k++] = tri[i + 2]; out[k++] = tri[i]
                    i += 3
                }
                return out
            }
        }
    }

    // ---- shaders ----------------------------------------------------------------------------

    private fun link(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            GLES30.glDeleteProgram(p)
            throw IllegalStateException("shader link failed: $log")
        }
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            GLES30.glDeleteShader(s)
            throw IllegalStateException("shader compile failed: $log")
        }
        return s
    }

    companion object {
        private const val STRIDE = 36
        private const val TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE

        private const val MESH_VS = """#version 300 es
uniform mat4 uMvp;
uniform mat4 uView;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNrm;
layout(location = 2) in vec2 aUv;
layout(location = 3) in vec4 aCol;
out vec3 vN;
out vec2 vUv;
out vec4 vCol;
void main() {
    vN = mat3(uView) * aNrm;
    vUv = aUv;
    vCol = aCol;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""
        private const val MESH_FS = """#version 300 es
precision mediump float;
uniform sampler2D uTex;
uniform int uUseTex;
uniform int uUseColor;
uniform vec3 uBase;
uniform vec3 uLight;
in vec3 vN;
in vec2 vUv;
in vec4 vCol;
out vec4 oColor;
void main() {
    vec3 n = normalize(vN);
    if (!gl_FrontFacing) n = -n;
    float d = max(dot(n, normalize(uLight)), 0.0);
    float hemi = 0.5 + 0.5 * n.y;
    float light = 0.30 + 0.20 * hemi + 0.60 * d;
    vec3 base = uUseTex == 1 ? texture(uTex, vUv).rgb : uBase;
    if (uUseColor == 1) base *= vCol.rgb;
    oColor = vec4(base * light, 1.0);
}
"""
        private const val LINE_VS = """#version 300 es
uniform mat4 uMvp;
uniform float uPointSize;
layout(location = 0) in vec3 aPos;
void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
    gl_PointSize = uPointSize;
}
"""
        private const val LINE_FS = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 oColor;
void main() { oColor = uColor; }
"""
    }
}
