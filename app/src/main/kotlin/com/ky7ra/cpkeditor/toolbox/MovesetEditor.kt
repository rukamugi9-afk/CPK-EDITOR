package com.ky7ra.cpkeditor.toolbox

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private class Entry(val name: String, var data: ByteArray)
private data class Move(val file: Int, val group: Int, val pos: Int, val action: String)

private fun isZip(b: ByteArray) = b.size > 1 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()
private fun isPrm(n: String) = n.endsWith("prm.bin.xfbin", true)

private fun load(b: ByteArray): List<Entry> {
    if (!isZip(b)) return listOf(Entry("file.xfbin", b))
    val out = mutableListOf<Entry>()
    ZipInputStream(b.inputStream()).use { z ->
        while (true) {
            val e = z.nextEntry ?: break
            out.add(Entry(e.name, z.readBytes()))
        }
    }
    return out
}

private fun text(d: ByteArray, o: Int): String {
    var i = o
    while (i < d.size && i < o + 32 && d[i] in 32..126) i++
    return String(d, o, i - o)
}

private fun parse(d: ByteArray, file: Int): List<Move> {
    require(d.size > 28 && String(d, 0, 4) == "NUCC") { "Bukan file XFBIN" }
    val buf = ByteBuffer.wrap(d)
    var o = 28 + buf.getInt(16)
    o += (4 - o % 4) % 4
    var group = 0
    val out = mutableListOf<Move>()
    while (o + 12 <= d.size) {
        val n = buf.getInt(o)
        if (n < 0 || n > d.size - o - 12) break
        var found = false
        var i = o + 12
        while (i + 64 <= o + 12 + n) {
            if (d[i] == 'P'.code.toByte() && text(d, i).startsWith("PL_ANM_") &&
                text(d, i + 32).matches(Regex("\\d[a-z]{3}[a-z0-9_]*"))) {
                out.add(Move(file, group, i, text(d, i)))
                found = true
                i += 32
            } else i++
        }
        if (found) group++
        o += 12 + n
    }
    return out
}

private fun setAnim(d: ByteArray, pos: Int, name: String) {
    d.fill(0, pos + 32, pos + 64)
    name.toByteArray().copyInto(d, pos + 32, 0, minOf(name.length, 31))
}

private fun boost(src: ByteArray, k: Float): ByteArray {
    val d = src.copyOf()
    val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0..d.size - 80) {
        if (d[i] == 'D'.code.toByte() && text(d, i).startsWith("DAMAGE_ID_") &&
            buf.getShort(i + 68).toInt() == -1 && buf.getFloat(i + 76) == -1f) {
            val v = buf.getFloat(i + 72)
            if (v > 0f && v < 1000f) buf.putFloat(i + 72, v * k)
        }
    }
    return d
}

private fun save(entries: List<Entry>, zip: Boolean, k: Float): ByteArray {
    fun out(e: Entry) = if (k != 1f && (!zip || isPrm(e.name))) boost(e.data, k) else e.data
    if (!zip) return out(entries[0])
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { z ->
        for (e in entries) {
            z.putNextEntry(ZipEntry(e.name))
            z.write(out(e))
            z.closeEntry()
        }
    }
    return bytes.toByteArray()
}

private class MvField(val at: Int, val kind: Int, val label: String, val value: String)

private fun mvStr(d: ByteArray, o: Int, max: Int): String {
    var i = o
    while (i < d.size && i < o + max && d[i] in 32..126) i++
    return String(d, o, i - o)
}

// kind: 0 = nama (32), 1 = nama collision (64), 2 = frame, 3 = nomor fungsi, 4 = damage
private fun mvFields(d: ByteArray, start: Int, end: Int): List<MvField> {
    val le = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
    val out = mutableListOf<MvField>()
    var i = start + 116
    while (i + 80 < end) {
        val s = if (d[i - 1] == 0.toByte()) mvStr(d, i, 64) else ""
        if (s.length < 3 || s.startsWith("PL_ANM")) { i++; continue }
        if (s.contains("DAMAGE_ID")) {
            out.add(MvField(i, 1, "Collision", s))
            if (le.getShort(i + 68).toInt() == -1 && le.getFloat(i + 76) == -1f)
                out.add(MvField(i + 72, 4, "  Damage", le.getFloat(i + 72).toString()))
            i += 64
        } else {
            out.add(MvField(i, 0, "Tulang / efek", s))
            val frame = le.getShort(i + 32).toInt()
            val func = le.getShort(i + 34).toInt()
            if (s.length < 32 && frame in 0..9999 && func in 1..511) {
                out.add(MvField(i + 32, 2, "  Frame", frame.toString()))
                out.add(MvField(i + 34, 3, "  Fungsi no.", func.toString()))
            }
            i += 32
        }
    }
    return out
}

private fun mvSetField(d: ByteArray, f: MvField, v: String): Boolean {
    val le = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
    when (f.kind) {
        0, 1 -> {
            val size = if (f.kind == 0) 32 else 64
            if (v.isEmpty() || v.length >= size || v.any { it.code !in 32..126 }) return false
            d.fill(0, f.at, f.at + size)
            v.toByteArray().copyInto(d, f.at)
        }
        2, 3 -> le.putShort(f.at, v.toShortOrNull()?.takeIf { it >= 0 } ?: return false)
        else -> le.putFloat(f.at, v.toFloatOrNull()?.takeIf { it >= 0f && it < 1000f } ?: return false)
    }
    return true
}

@Composable
fun MovesetEditor() {
    val ctx = LocalContext.current
    var entries by remember { mutableStateOf(listOf<Entry>()) }
    var moves by remember { mutableStateOf(listOf<Move>()) }
    var zip by remember { mutableStateOf(false) }
    var mult by remember { mutableStateOf(1f) }
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<Move?>(null) }
    var status by remember { mutableStateOf("Buka file .nsc atau .xfbin") }
    var version by remember { mutableStateOf(0) }
    var detail by remember { mutableStateOf<Move?>(null) }
    var tag by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MvField?>(null) }
    var input by remember { mutableStateOf("") }

    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) try {
            val b = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val list = load(b)
            val found = list.indices.filter { !isZip(b) || isPrm(list[it].name) }
                .flatMap { parse(list[it].data, it) }
            require(found.isNotEmpty()) { "Moveset tidak ditemukan" }
            entries = list; moves = found; zip = isZip(b); mult = 1f
            status = "${found.size} gerakan terbaca"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }
    val create = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) try {
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(save(entries, zip, mult)) }
            status = "Tersimpan"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }

    val soft = RoundedCornerShape(20.dp)
    val colors = MaterialTheme.colorScheme
    val shown = moves.filter {
        (tag.isEmpty() || it.action.contains(tag)) &&
            (it.action.contains(query, true) || text(entries[it.file].data, it.pos + 32).contains(query, true))
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = soft, color = colors.surfaceVariant) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Moveset", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(status, fontSize = 13.sp, color = colors.onSurfaceVariant)
                }
                FilledTonalButton({ open.launch(arrayOf("*/*")) }) { Text("Buka") }
                Spacer(Modifier.width(8.dp))
                Button({ create.launch(if (zip) "mod_edit.nsc" else "moveset_edit.xfbin") },
                    enabled = entries.isNotEmpty()) { Text("Simpan") }
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            shape = RoundedCornerShape(50), placeholder = { Text("Cari gerakan atau animasi") })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, key) in listOf("Semua" to "", "Serangan" to "ATK", "Damage" to "DMG", "Dash" to "DSH", "Guard" to "GUARD", "Proyektil" to "PRJ"))
                FilterChip(tag == key, { tag = key }, { Text(label) }, shape = RoundedCornerShape(50))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Damage", fontSize = 13.sp, color = colors.onSurfaceVariant)
            for (k in listOf(1f, 1.5f, 2f, 3f)) FilterChip(mult == k, { mult = k }, { Text("${k}x") })
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown) { m ->
                val anim = if (version >= 0) text(entries[m.file].data, m.pos + 32) else ""
                Surface(Modifier.fillMaxWidth().clickable { picked = m }, shape = soft, color = colors.surfaceVariant) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(12.dp), color = colors.primary) {
                            Text("${m.group + 1}", Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                color = colors.onPrimary, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.action.removePrefix("PL_ANM_").replace('_', ' '), fontWeight = FontWeight.SemiBold)
                            Text(anim, fontSize = 13.sp, color = colors.primary)
                        }
                        Text("›", fontSize = 22.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }

    picked?.let { m ->
        val anims = moves.filter { it.file == m.file && it.group == m.group }
            .map { text(entries[it.file].data, it.pos + 32) }.distinct().sorted()
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(m.action) },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(anims) { a ->
                        Text(a, Modifier.fillMaxWidth().clickable {
                            setAnim(entries[m.file].data, m.pos, a); version++; picked = null
                        }.padding(10.dp))
                    }
                }
            },
            confirmButton = { TextButton({ picked = null }) { Text("Batal") } },
            dismissButton = { TextButton({ detail = m; picked = null }) { Text("Fungsi & collision") } })
    }

    detail?.let { m ->
        val d = entries[m.file].data
        val end = moves.filter { it.file == m.file && it.pos > m.pos }.minOfOrNull { it.pos }
            ?: minOf(d.size, m.pos + 30000)
        val list = remember(m, version) { mvFields(d, m.pos, end) }
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text(m.action) },
            text = {
                LazyColumn(Modifier.heightIn(max = 450.dp)) {
                    if (list.isEmpty()) item { Text("Tidak ada data yang terbaca") }
                    items(list) { f ->
                        Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable {
                            input = f.value; editing = f
                        }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Row(Modifier.padding(12.dp)) {
                                Text(f.label.trim(), Modifier.weight(1f), fontSize = 13.sp)
                                Text(f.value, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ detail = null }) { Text("Tutup") } })
    }

    editing?.let { f ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(f.label.trim()) },
            text = { OutlinedTextField(input, { input = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val m = detail
                    if (m != null && mvSetField(entries[m.file].data, f, input.trim())) {
                        version++; editing = null
                    } else status = "Nilai tidak valid"
                }) { Text("Ubah") }
            },
            dismissButton = { TextButton({ editing = null }) { Text("Batal") } })
    }
}
