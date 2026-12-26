package com.ky7ra.cpkeditor.preview

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ky7ra.cpkeditor.ui.Brand
import com.ky7ra.cpkeditor.xfbin.XfbinErrorKind
import com.ky7ra.cpkeditor.xfbin.XfbinModel
import com.ky7ra.cpkeditor.xfbin.XfbinTexture

private val Bg = Color(0xFF0B0B0E)
private val Panel = Color(0xFF16161B)
private val Chip = Color(0xFF23232A)
private val TextHi = Color(0xFFF2F2F5)
private val TextLow = Color(0xFF9B9BA6)

private val PreviewColors = darkColorScheme(
    primary = Brand.Orange,
    onPrimary = Color.White,
    background = Bg,
    onBackground = TextHi,
    surface = Panel,
    onSurface = TextHi,
    surfaceVariant = Chip,
    onSurfaceVariant = TextLow,
    outline = Color(0xFF3A3A44),
)

private val Stages = listOf("Parsing XFBIN...", "Reading model...", "Reading materials...", "Reading textures...", "Building mesh...", "Uploading GPU...")

/** Full-screen 3D preview of one XFBIN. Always dark, whatever the app theme is. */
@Composable
fun PreviewScreen(vm: PreviewViewModel, onClose: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler { onClose() }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(state.notice) {
        state.notice?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
            vm.consumeNotice()
        }
    }
    MaterialTheme(colorScheme = PreviewColors, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        Surface(color = Bg, contentColor = TextHi, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopBar(state, vm, onClose)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Viewport(state, vm)
                }
                BottomPanel(state, vm)
            }
        }
        if (state.showIssues) IssuesDialog(state, vm)
    }
}

// ---- top bar ----------------------------------------------------------------------------------

@Composable
private fun TopBar(state: PreviewState, vm: PreviewViewModel, onClose: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali") }
        Column(Modifier.weight(1f)) {
            Text("3D Preview", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Text(state.fileName, color = TextLow, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Reset kamera") }, onClick = { menu = false; vm.resetCamera() })
                DropdownMenuItem(text = { Text("Fit model") }, onClick = { menu = false; vm.fitModel() })
                DropdownMenuItem(text = { Text("Tampilkan semua mesh") }, onClick = { menu = false; vm.showAllMeshes() })
                DropdownMenuItem(text = { Text("COPY DEBUG INFO") }, onClick = { menu = false; vm.copyDebugInfo() })
            }
        }
    }
}

// ---- viewport ---------------------------------------------------------------------------------

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Viewport(state: PreviewState, vm: PreviewViewModel) {
    val model = state.result?.model
    val holder = remember { arrayOfNulls<ModelGlView>(1) }
    LaunchedEffect(state.resetNonce) { if (state.resetNonce > 0) holder[0]?.resetCamera() }
    LaunchedEffect(state.fitNonce) { if (state.fitNonce > 0) holder[0]?.fitModel() }

    if (model != null) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                ModelGlView(ctx).also { v ->
                    holder[0] = v
                    v.setOnUploaded { vm.gpuReady() }
                }
            },
            update = { v ->
                holder[0] = v
                if (v.tag !== model) { v.tag = model; v.setModel(model) }
                v.setSettings(state.settings)
                v.setHidden(state.hidden)
            },
            onRelease = { v -> v.dispose(); holder[0] = null },
        )
    }

    val result = state.result
    when {
        state.loading || (model != null && !state.gpuReady) -> LoadingOverlay(state)
        model == null && result != null -> ErrorOverlay(state, vm)
    }
    if (model != null && state.gpuReady) {
        val warnings = result?.report?.issues?.size ?: 0
        if (warnings > 0) {
            Surface(
                onClick = { vm.showIssues(true) },
                color = Chip, shape = RoundedCornerShape(50),
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            ) {
                Text("⚠ $warnings peringatan", color = Color(0xFFFFC857), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        Row(
            Modifier.align(Alignment.BottomEnd).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmallChip("Auto-rotate", state.settings.autoRotate) { vm.update { it.copy(autoRotate = !it.autoRotate) } }
            SmallChip("Fit", false) { vm.fitModel() }
            SmallChip("Reset", false) { vm.resetCamera() }
        }
        Text(
            "Geser: putar · Cubit: zoom · 2 jari: geser",
            color = TextLow, fontSize = 11.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = 18.dp),
        )
    }
}

@Composable
private fun SmallChip(text: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (active) Brand.Orange else Chip.copy(alpha = 0.92f),
        shape = RoundedCornerShape(50),
    ) {
        Text(text, fontSize = 12.sp, color = if (active) Color.White else TextHi, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
    }
}

@Composable
private fun LoadingOverlay(state: PreviewState) {
    val current = if (state.result?.model != null) Stages.lastIndex else Stages.indexOf(state.stage).coerceAtLeast(0)
    Surface(color = Bg.copy(alpha = 0.94f), modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Parsing XFBIN...", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { if (state.result?.model != null) 0.97f else state.fraction.coerceIn(0.02f, 0.97f) },
                modifier = Modifier.fillMaxWidth(0.7f).height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = Brand.Orange, trackColor = Chip,
            )
            Spacer(Modifier.height(16.dp))
            for ((i, s) in Stages.withIndex().drop(1)) {
                val done = i < current
                Text(
                    (if (done) "✓ " else if (i == current) "› " else "   ") + s,
                    color = if (i == current) TextHi else TextLow, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

private fun Modifier.fillMaxSize(): Modifier = this.fillMaxSize()

@Composable
private fun ErrorOverlay(state: PreviewState, vm: PreviewViewModel) {
    val fatal = state.result?.fatal
    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            Text(fatal?.kind?.title ?: XfbinErrorKind.UNSUPPORTED_STRUCTURE.title, color = Color(0xFFFF7A7A), fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Text(fatal?.detail ?: "Model tidak dapat dibaca.", color = TextHi, fontSize = 14.sp)
            val others = state.result?.report?.issues?.filter { it !== fatal }.orEmpty()
            if (others.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("Detail tambahan", color = TextLow, fontSize = 12.sp)
                others.take(8).forEach { Text("• ${it.kind.title}: ${it.where}: ${it.detail}", color = TextLow, fontSize = 12.sp) }
            }
            Spacer(Modifier.height(16.dp))
            Text("File tidak akan diubah. Bagian yang masih terbaca tetap ditampilkan jika ada; kali ini tidak ada yang bisa digambar.", color = TextLow, fontSize = 12.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = vm::copyDebugInfo, colors = ButtonDefaults.buttonColors(containerColor = Brand.Orange)) { Text("COPY DEBUG INFO") }
        }
    }
}

// ---- bottom panel -----------------------------------------------------------------------------

@Composable
private fun BottomPanel(state: PreviewState, vm: PreviewViewModel) {
    val model = state.result?.model
    Surface(color = Panel, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), modifier = Modifier.fillMaxWidth().fillMaxHeight(0.44f)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in PreviewTab.entries) {
                    val sel = state.tab == t
                    Surface(
                        onClick = { vm.setTab(t) },
                        color = if (sel) Brand.Orange else Chip, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            when (t) { PreviewTab.Model -> "Model"; PreviewTab.Texture -> "Texture"; PreviewTab.Skeleton -> "Skeleton" },
                            color = if (sel) Color.White else TextHi, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(vertical = 9.dp).fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                if (model == null) {
                    Text(if (state.loading) "Memuat model…" else "Tidak ada model yang bisa ditampilkan.", color = TextLow, fontSize = 13.sp)
                } else when (state.tab) {
                    PreviewTab.Model -> ModelTab(state, model, vm)
                    PreviewTab.Texture -> TextureTab(state, model)
                    PreviewTab.Skeleton -> SkeletonTab(state, model, vm)
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = TextLow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = TextLow, fontSize = 13.sp, modifier = Modifier.width(110.dp))
        Text(value, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun ModelTab(state: PreviewState, model: XfbinModel, vm: PreviewViewModel) {
    val s = state.settings
    SectionTitle("TAMPILAN")
    ToggleRow("Texture", s.textures) { v -> vm.update { it.copy(textures = v) } }
    ToggleRow("Wireframe", s.wireframe) { v -> vm.update { it.copy(wireframe = v) } }
    ToggleRow("Normals", s.normals) { v -> vm.update { it.copy(normals = v) } }
    ToggleRow("Skeleton", s.skeleton) { v -> vm.update { it.copy(skeleton = v) } }
    ToggleRow("Texture filtering (halus)", s.smoothTextures) { v -> vm.update { it.copy(smoothTextures = v) } }
    ToggleRow("Vertex color", s.vertexColors) { v -> vm.update { it.copy(vertexColors = v) } }
    ToggleRow("Auto rotate", s.autoRotate) { v -> vm.update { it.copy(autoRotate = v) } }

    SectionTitle("MODEL INFO")
    InfoRow("Name", model.name)
    InfoRow("Meshes", "${model.meshes.size}")
    InfoRow("Vertices", "${model.vertexCount}")
    InfoRow("Triangles", "${model.triangleCount}")
    InfoRow("Materials", "${model.materials.size}")
    InfoRow("Textures", "${model.textures.size}")
    InfoRow("Bones", "${model.skeleton.bones.size}")
    InfoRow("Animations", "${model.animations.size}")

    SectionTitle("MESH (${model.meshes.size - state.hidden.size} tampil)")
    model.meshes.forEachIndexed { i, m ->
        val visible = i !in state.hidden
        Row(Modifier.fillMaxWidth().clickable { vm.toggleMesh(i) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = visible, onCheckedChange = { vm.toggleMesh(i) })
            Column(Modifier.weight(1f)) {
                Text(m.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val mat = model.materials.getOrNull(m.materialIndex)
                Text(
                    "${m.vertexCount} v · ${m.triangleCount} t · ${mat?.name ?: "tanpa material"}" + if (m.skinned) " · skin" else "",
                    color = TextLow, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = vm::showAllMeshes) { Text("Tampilkan semua") }
        Button(onClick = vm::copyDebugInfo, colors = ButtonDefaults.buttonColors(containerColor = Brand.Orange)) { Text("COPY DEBUG INFO") }
    }
}

@Composable
private fun TextureTab(state: PreviewState, model: XfbinModel) {
    SectionTitle("TEXTURE (${model.textures.size})")
    if (model.textures.isEmpty()) Text("Tidak ada texture yang berhasil dimuat. Model memakai material default.", color = TextLow, fontSize = 13.sp)
    for (t in model.textures) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(t)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${t.sourceWidth}×${t.sourceHeight} · ${t.format}" + if (t.width != t.sourceWidth) " · preview ${t.width}×${t.height}" else "", color = TextLow, fontSize = 11.sp)
                Text(if (t.origin == "embedded") "di dalam XFBIN" else "dari CPK: ${t.origin.removePrefix("cpk:")}", color = TextLow, fontSize = 11.sp)
            }
        }
    }
    val missing = state.result?.report?.issues?.filter { it.kind == XfbinErrorKind.MISSING_TEXTURE }.orEmpty()
    if (missing.isNotEmpty()) {
        SectionTitle("PERINGATAN")
        missing.forEach { Text("⚠ ${it.detail}", color = Color(0xFFFFC857), fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp)) }
    }
    SectionTitle("MATERIAL (${model.materials.size})")
    for (m in model.materials) {
        Text(m.name, fontSize = 13.sp)
        Text(
            if (m.textureNames.isEmpty()) "tanpa referensi texture" else m.textureNames.joinToString(" + ") + (if (m.diffuseTexture >= 0) "" else "  (texture tidak ditemukan)"),
            color = TextLow, fontSize = 11.sp, modifier = Modifier.padding(bottom = 6.dp),
        )
    }
}

@Composable
private fun Thumb(t: XfbinTexture) {
    val bmp = remember(t) {
        val step = maxOf(1, maxOf(t.width, t.height) / 96)
        val w = maxOf(1, t.width / step); val h = maxOf(1, t.height / step)
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val o = ((y * step) * t.width + (x * step)) * 4
            val r = t.rgba[o].toInt() and 0xFF; val g = t.rgba[o + 1].toInt() and 0xFF; val b = t.rgba[o + 2].toInt() and 0xFF
            px[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(bmp, contentDescription = t.name, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)))
}

@Composable
private fun SkeletonTab(state: PreviewState, model: XfbinModel, vm: PreviewViewModel) {
    ToggleRow("SHOW SKELETON", state.settings.skeleton) { v -> vm.update { it.copy(skeleton = v) } }

    SectionTitle("ANIMATION")
    OutlinedButton(onClick = {}, enabled = false) { Text("None  ▾") }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {}, enabled = false) { Text("▶ Play") }
        OutlinedButton(onClick = {}, enabled = false) { Text("⏸ Pause") }
        OutlinedButton(onClick = {}, enabled = false) { Text("⏮ Restart") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("0.25x", color = TextLow, fontSize = 12.sp)
        Slider(value = 1f, onValueChange = {}, enabled = false, valueRange = 0.25f..2f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("2x", color = TextLow, fontSize = 12.sp)
    }
    if (model.animations.isEmpty()) {
        Text("File ini tidak berisi animasi.", color = Color(0xFFFFC857), fontSize = 13.sp)
    } else {
        Text("Tahap 1: daftar saja, belum bisa diputar.", color = Color(0xFFFFC857), fontSize = 13.sp)
        SectionTitle("DAFTAR ANIMASI (${model.animations.size})")
        for (a in model.animations) InfoRow(a.name, "${a.frames} frame · ${a.boneTracks} tulang")
    }

    val bones = model.skeleton.bones
    SectionTitle("BONE (${bones.size})")
    if (bones.isEmpty()) {
        Text("File ini tidak berisi skeleton.", color = TextLow, fontSize = 13.sp)
        return
    }
    val depth = IntArray(bones.size)
    for (b in bones) {
        var d = 0; var p = b.parent; var guard = 0
        while (p >= 0 && guard++ < 256) { d++; p = bones[p].parent }
        depth[b.index] = d
    }
    // children before siblings in file order is enough for a readable outline
    val order = ArrayList<Int>()
    val children = HashMap<Int, MutableList<Int>>()
    for (b in bones) children.getOrPut(b.parent) { ArrayList() }.add(b.index)
    fun walk(i: Int, guard: Int) {
        if (guard > 256 || order.size > MAX_BONE_ROWS) return
        order.add(i)
        children[i]?.forEach { walk(it, guard + 1) }
    }
    children[-1]?.forEach { walk(it, 0) }
    for (i in order) {
        Text(
            "${"  ".repeat(minOf(depth[i], 12))}${if (depth[i] > 0) "└ " else ""}${bones[i].name}",
            fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    if (bones.size > order.size) Text("… dan ${bones.size - order.size} bone lainnya", color = TextLow, fontSize = 12.sp)
}

private const val MAX_BONE_ROWS = 400

// ---- issues dialog ----------------------------------------------------------------------------

@Composable
private fun IssuesDialog(state: PreviewState, vm: PreviewViewModel) {
    val issues = state.result?.report?.issues.orEmpty()
    AlertDialog(
        onDismissRequest = { vm.showIssues(false) },
        title = { Text("Peringatan (${issues.size})") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                issues.forEach {
                    Text(it.kind.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("${it.where}: ${it.detail}", color = TextLow, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.showIssues(false) }) { Text("Tutup") } },
        dismissButton = { TextButton(onClick = { vm.copyDebugInfo() }) { Text("COPY DEBUG INFO") } },
    )
}
