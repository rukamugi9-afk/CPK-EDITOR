package com.ky7ra.cpkeditor.toolbox

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Susunan skillCustomizeParam (Connections) mengikuti NSC-Toolbox karya TheLeonX.
private const val ENTRY = 0x1C8

private class SkillFile(val data: ByteArray) {
    private val le = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val start: Int
    val count: Int

    init {
        require(data.size > 0x60 && String(data, 0, 4) == "NUCC") { "Bukan file XFBIN" }
        start = 0x44 + ByteBuffer.wrap(data).getInt(16)
        require(start + 16 <= data.size && le.getInt(start) == 1001) { "Bukan file parameter yang dikenal" }
        count = le.getInt(start + 4)
        require(count in 1..5000 && start + 16 + count * ENTRY <= data.size) { "Bukan skillCustomizeParam" }
    }

    private fun entry(i: Int) = start + 16 + i * ENTRY
    fun characode(i: Int) = le.getInt(entry(i))

    private fun target(p: Int): Int = le.getInt(p).let { if (it == 0) 0 else p + it }
    private fun point(p: Int, t: Int) { le.putInt(p, if (t == 0) 0 else t - p) }

    fun name(i: Int, awake: Boolean, slot: Int): String {
        val t = target(entry(i) + (if (awake) 0x168 else 0x48) + 0x30 * slot)
        if (t <= 0 || t >= data.size) return ""
        var z = t
        while (z < data.size && data[z] != 0.toByte()) z++
        return String(data, t, z - t)
    }

    private fun swapInt(a: Int, b: Int) {
        val x = le.getInt(a)
        le.putInt(a, le.getInt(b))
        le.putInt(b, x)
    }

    /** Menukar dua slot jutsu (biasa, ex, udara) beserta biaya chakranya. Ukuran file tidak berubah. */
    fun swap(i: Int, awake: Boolean, a: Int, b: Int) {
        val e = entry(i)
        for (v in 0 until 3) {
            val pa = e + (if (awake) 0x168 else 0x48) + 0x30 * a + 0x10 * v
            val pb = pa + 0x30 * (b - a)
            val ta = target(pa)
            val tb = target(pb)
            point(pa, tb)
            point(pb, ta)
            swapInt(pa + 8, pb + 8)
        }
        val cost = e + if (awake) 0x34 else 0x04
        swapInt(cost + 8 * a, cost + 8 * b)
        swapInt(cost + 8 * a + 4, cost + 8 * b + 4)
    }
}

@Composable
fun SkillEditor() {
    val ctx = LocalContext.current
    var file by remember { mutableStateOf<SkillFile?>(null) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var awake by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf<Int?>(null) }
    var version by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Buka skillCustomizeParam.xfbin") }

    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) try {
            file = SkillFile(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            selected = null; first = null
            status = "${file!!.count} karakter terbaca"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) try {
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(file!!.data) }
            status = "Tersimpan"
        } catch (e: Exception) { status = "Gagal: ${e.message}" }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Button({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Buka file") }
        Text(status)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Cari nama jutsu") })
        LazyColumn(Modifier.weight(1f)) {
            val f = file
            if (f != null) items(f.count) { i ->
                val label = if (version >= 0) f.name(i, false, 0) else ""
                if ((0 until 6).any { f.name(i, false, it).contains(query, true) }) {
                    Text("ID ${f.characode(i)}  •  $label",
                        Modifier.fillMaxWidth().clickable { selected = i; awake = false; first = null }.padding(vertical = 10.dp))
                }
            }
        }
        Button({ save.launch("skillCustomizeParam.xfbin") }, Modifier.fillMaxWidth(), enabled = file != null) {
            Text("Simpan sebagai file baru")
        }
    }

    val i = selected
    val f = file
    if (i != null && f != null) {
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("ID ${f.characode(i)}: ketuk 2 slot untuk menukar") },
            text = {
                Column {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(!awake, { awake = false; first = null }, { Text("Biasa") })
                        FilterChip(awake, { awake = true; first = null }, { Text("Awakening") })
                    }
                    for (slot in 0 until if (awake) 2 else 6) {
                        val name = if (version >= 0) f.name(i, awake, slot) else ""
                        Text("${if (first == slot) "▶ " else ""}Slot ${slot + 1}: ${name.ifEmpty { "(kosong)" }}",
                            Modifier.fillMaxWidth().clickable {
                                val a = first
                                if (a == null) first = slot
                                else {
                                    if (a != slot) { f.swap(i, awake, a, slot); version++ }
                                    first = null
                                }
                            }.padding(vertical = 9.dp))
                    }
                }
            },
            confirmButton = { TextButton({ selected = null }) { Text("Selesai") } })
    }
}
