package com.ky7ra.cpkeditor.ui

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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private class ZipItem(val name: String, val data: ByteArray)

private fun unzipAll(bytes: ByteArray): List<ZipItem> {
    val out = mutableListOf<ZipItem>()
    ZipInputStream(bytes.inputStream()).use { z ->
        while (true) {
            val e = z.nextEntry ?: break
            out.add(ZipItem(e.name, z.readBytes()))
        }
    }
    return out
}

private fun zipAll(items: List<ZipItem>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { z ->
        for (i in items) {
            z.putNextEntry(ZipEntry(i.name))
            z.write(i.data)
            z.closeEntry()
        }
    }
    return bytes.toByteArray()
}

/** Tombol di Beranda untuk membuka arsip .nsc / .zip. */
@Composable
fun ZipButton() {
    var show by remember { mutableStateOf(false) }
    Button({ show = true }, Modifier.fillMaxWidth()) { Text("Buka NSC/ZIP") }
    if (show) {
        Dialog({ show = false }, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Surface(Modifier.fillMaxSize()) { ZipScreen { show = false } }
        }
    }
}

@Composable
private fun ZipScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(listOf<ZipItem>()) }
    var picked by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf("") }
    var ext by remember { mutableStateOf("zip") }
    var status by remember { mutableStateOf("Buka file .nsc atau .zip") }

    fun attempt(ok: String, action: () -> Unit) {
        status = try { action(); ok } catch (e: Exception) { "Gagal: ${e.message}" }
    }
    fun read(uri: android.net.Uri) = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    fun write(uri: android.net.Uri, b: ByteArray) = ctx.contentResolver.openOutputStream(uri)!!.use { it.write(b) }

    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) attempt("Arsip terbuka") {
            val b = read(uri)
            val list = unzipAll(b)
            require(list.isNotEmpty()) { "Bukan arsip ZIP/NSC" }
            files = list
            val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow("_display_name")) else null
            } ?: ""
            ext = if (name.endsWith(".nsc", true)) "nsc" else "zip"
        }
    }
    val extract = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) attempt("Diekstrak") { write(uri, files.first { it.name == target }.data) }
    }
    val replace = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) attempt("Diganti. Jangan lupa simpan.") {
            val b = read(uri)
            files = files.map { if (it.name == target) ZipItem(it.name, b) else it }
        }
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) attempt("Tersimpan") { write(uri, zipAll(files)) }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClose) { Text("Tutup") }
            Button({ open.launch(arrayOf("*/*")) }) { Text("Buka file") }
        }
        Text(status)
        LazyColumn(Modifier.weight(1f)) {
            items(files.filter { !it.name.endsWith("/") }) { f ->
                Column(Modifier.fillMaxWidth().clickable { picked = f.name }.padding(vertical = 8.dp)) {
                    Text(f.name)
                    Text("${f.data.size} byte", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Button({ save.launch("arsip_edit.$ext") }, Modifier.fillMaxWidth(), enabled = files.isNotEmpty()) {
            Text("Simpan sebagai file baru")
        }
    }

    picked?.let { name ->
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(name.substringAfterLast('/')) },
            confirmButton = {
                TextButton({ target = name; picked = null; extract.launch(name.substringAfterLast('/')) }) { Text("Ekstrak") }
            },
            dismissButton = {
                TextButton({ target = name; picked = null; replace.launch(arrayOf("*/*")) }) { Text("Ganti") }
            })
    }
}
