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

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Button({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Buka file") }
        Text(status)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Cari, mis. ATK") })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in listOf(1f, 1.5f, 2f, 3f)) FilterChip(mult == k, { mult = k }, { Text("${k}x") })
        }
        LazyColumn(Modifier.weight(1f)) {
            items(moves.filter { it.action.contains(query, true) }) { m ->
                val anim = if (version >= 0) text(entries[m.file].data, m.pos + 32) else ""
                Column(Modifier.fillMaxWidth().clickable { picked = m }.padding(vertical = 8.dp)) {
                    Text("[${m.group + 1}] ${m.action}")
                    Text(anim, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Button({ create.launch(if (zip) "mod_edit.nsc" else "moveset_edit.xfbin") },
            Modifier.fillMaxWidth(), enabled = entries.isNotEmpty()) { Text("Simpan sebagai file baru") }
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
            confirmButton = { TextButton({ picked = null }) { Text("Batal") } })
    }
}
