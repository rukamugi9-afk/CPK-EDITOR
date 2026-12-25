package com.ky7ra.cpkeditor.toolbox

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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

private class MsgFile(val name: String, var data: ByteArray)

/** Teks yang tampil di game ada di pointer ke-3 (offset 24) tiap entri 48 byte. */
private class MsgTable(val texts: List<Pair<Int, String>>, val rebuild: (Int, String) -> ByteArray)

private fun readTable(b: ByteArray): MsgTable {
    require(b.size > 28 && String(b, 0, 4) == "NUCC") { "Bukan file XFBIN" }
    var o = 28 + ByteBuffer.wrap(b).getInt(16)
    o += (4 - o % 4) % 4
    while (o + 12 <= b.size) {
        val n = ByteBuffer.wrap(b).getInt(o)
        require(n >= 0 && n <= b.size - o - 12) { "File rusak" }
        val d = b.copyOfRange(o + 12, o + 12 + n)
        val le = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        if (n > 20 && le.getInt(4) == 1001) {
            val count = le.getInt(8)
            val table = 12 + le.getInt(12)
            val end = table + 48 * count
            fun read(p: Int): ByteArray? {
                val rel = le.getInt(p)
                if (rel == 0) return null
                var z = p + rel
                while (d[z] != 0.toByte()) z++
                return d.copyOfRange(p + rel, z)
            }
            val texts = (0 until count).mapNotNull { i -> read(table + 48 * i + 24)?.let { i to String(it) } }
            val start = o
            return MsgTable(texts) { index, value ->
                val head = d.copyOf(end)
                val out = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val pool = ByteArrayOutputStream()
                for (i in 0 until count) for (f in listOf(8, 16, 24)) {
                    val p = table + 48 * i + f
                    val old = read(p) ?: continue
                    out.putInt(p, end + pool.size() - p)
                    pool.write(if (i == index && f == 24) value.toByteArray() else old)
                    pool.write(0)
                }
                val chunk = head + pool.toByteArray()
                ByteBuffer.wrap(chunk).putInt(0, chunk.size - 4)
                val size = ByteBuffer.allocate(4).putInt(chunk.size).array()
                b.copyOfRange(0, start) + size + b.copyOfRange(start + 4, start + 12) + chunk +
                    b.copyOfRange(start + 12 + n, b.size)
            }
        }
        o += 12 + n
    }
    error("Tabel teks tidak ditemukan")
}

private fun isMessage(n: String) = n.endsWith("messageInfo.bin.xfbin", true)

@Composable
fun TextEditor() {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(listOf<MsgFile>()) }
    var zip by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf("") }
    var version by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("Buka .nsc atau messageInfo.bin.xfbin") }

    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) try {
            val b = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val isZip = b.size > 1 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()
            val list = mutableListOf<MsgFile>()
            if (isZip) {
                ZipInputStream(b.inputStream()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        list.add(MsgFile(e.name, z.readBytes()))
                    }
                }
            } else list.add(MsgFile("messageInfo.bin.xfbin", b))
            val first = list.indexOfFirst { isMessage(it.name) }
            require(first >= 0) { "messageInfo tidak ditemukan" }
            readTable(list[first].data)
            files = list; zip = isZip; current = first; status = "Ketuk teks untuk mengubah"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) try {
            ctx.contentResolver.openOutputStream(uri)!!.use { out ->
                if (zip) ZipOutputStream(out).use { z ->
                    for (f in files) {
                        z.putNextEntry(ZipEntry(f.name))
                        z.write(f.data)
                        z.closeEntry()
                    }
                } else out.write(files[0].data)
            }
            status = "Tersimpan"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }

    val table = remember(files, current, version) {
        files.getOrNull(current)?.let { runCatching { readTable(it.data) }.getOrNull() }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Button({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Buka file") }
        Text(status)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            files.forEachIndexed { i, f ->
                if (isMessage(f.name)) {
                    val lang = f.name.split('/').dropLast(1).lastOrNull() ?: "teks"
                    FilterChip(current == i, { current = i }, { Text(lang) })
                }
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(table?.texts.orEmpty()) { (index, value) ->
                Text(value, Modifier.fillMaxWidth().clickable { editing = index; draft = value }.padding(vertical = 10.dp))
                HorizontalDivider()
            }
        }
        Button({ save.launch(if (zip) "mod_teks.nsc" else "messageInfo.bin.xfbin") },
            Modifier.fillMaxWidth(), enabled = files.isNotEmpty()) { Text("Simpan sebagai file baru") }
    }

    editing?.let { index ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Ubah teks") },
            text = { OutlinedTextField(draft, { draft = it }) },
            confirmButton = {
                TextButton({
                    table?.let { files[current].data = it.rebuild(index, draft); version++ }
                    editing = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ editing = null }) { Text("Batal") } })
    }
}
