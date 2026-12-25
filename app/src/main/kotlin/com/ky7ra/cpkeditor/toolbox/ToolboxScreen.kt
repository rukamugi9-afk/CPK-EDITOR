package com.ky7ra.cpkeditor.toolbox

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ky7ra.cpkeditor.R
import com.ky7ra.cpkeditor.ui.CpkViewModel
import com.ky7ra.cpkeditor.ui.LocalExtras
import com.ky7ra.cpkeditor.ui.UiState

private enum class SectionUi(val section: ToolSection, @StringRes val label: Int, @StringRes val desc: Int, val icon: ImageVector) {
    Karakter(ToolSection.Karakter, R.string.tb_nav_karakter, R.string.tb_desc_karakter, Icons.Filled.Person),
    Skill(ToolSection.Skill, R.string.tb_nav_skill, R.string.tb_desc_skill, Icons.Filled.Star),
    Teks(ToolSection.Teks, R.string.tb_nav_teks, R.string.tb_desc_teks, Icons.Filled.Create),
    Moveset(ToolSection.Moveset, R.string.tb_nav_moveset, R.string.tb_desc_moveset, Icons.Filled.PlayArrow),
}

/** Files planned for the sections that have no editor yet; shown honestly as "coming next". */
private val Planned: Map<ToolSection, List<String>> = mapOf(
    ToolSection.Skill to listOf("skillCustomizeParam", "pairSpSkillCombinationParam", "skillIndexSettingParam", "spSkillCustomizeParam"),
    ToolSection.Teks to listOf("messageInfo", "StageInfo.bin"),
    ToolSection.Moveset to listOf("prm.bin (animasi, fungsi gerakan, projectile, collision)", "prm_load.bin", "damageprm / damageeff / effectprm"),
)

/**
 * The Toolbox: a second "mode" of the app with its own navigation bar. It reads param files from the open CPK
 * (or from a file picked from storage), edits them as tables and writes them back.
 */
@Composable
fun ToolboxHost(cpk: CpkViewModel, cpkState: UiState, vm: ToolboxViewModel, onExit: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var section by rememberSaveable { mutableStateOf(SectionUi.Karakter) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.openFromUri(uri, displayName(context, uri))
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) {
            vm.saveToUri(uri, context.getString(R.string.tb_saved_file)) { context.getString(R.string.tb_save_failed, it) }
        }
    }

    LaunchedEffect(state.notice) {
        state.notice?.let { snackbar.showSnackbar(it); vm.consumeNotice() }
    }
    val session = state.session
    val requestClose = { if (state.dirty) confirmClose = true else vm.close() }
    BackHandler(enabled = session != null) { requestClose() }

    Box(Modifier.fillMaxSize()) {
        if (session == null) {
            Column(Modifier.fillMaxSize()) {
                ToolboxHeader(onExit)
                if (section == SectionUi.Moveset) {
                    // Sisakan ruang untuk navbar di bawah
                    Box(Modifier.weight(1f).padding(bottom = 80.dp)) { MovesetEditor() }
                } else if (section == SectionUi.Skill) {
                    Box(Modifier.weight(1f).padding(bottom = 80.dp)) { SkillEditor() }
                } else if (section == SectionUi.Teks) {
                    Box(Modifier.weight(1f).padding(bottom = 80.dp)) { TextEditor() }
                } else {
                    SectionList(
                        section = section,
                        cpkState = cpkState,
                        onOpenCpk = { path -> cpk.previewSource()?.let { vm.openFromCpk(path, it) } },
                        onOpenFile = { openFile.launch(arrayOf("*/*")) },
                    )
                }
            }
            ToolboxNavBar(section, { section = it }, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
        } else {
            TableEditor(
                session = session,
                state = state,
                vm = vm,
                onBack = requestClose,
                onSaveCpk = {
                    val path = session.cpkPath
                    if (path != null) {
                        cpk.putBytes(path, vm.buildBytes())
                        vm.markSaved(context.getString(R.string.tb_saved_cpk, session.label))
                    }
                },
                onSaveAs = { saveFile.launch(session.label) },
            )
        }

        if (state.busy) {
            Surface(color = Color.Black.copy(alpha = 0.45f), modifier = Modifier.fillMaxSize()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.tb_loading), color = Color.White)
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (session == null) 90.dp else 16.dp)) {
            Snackbar(it)
        }
    }

    state.error?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::clearError,
            title = { Text(stringResource(R.string.tb_open_failed)) },
            text = { Text(msg, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = vm::clearError) { Text(stringResource(R.string.tb_close)) } },
        )
    }
    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text(stringResource(R.string.tb_unsaved_title)) },
            text = { Text(stringResource(R.string.tb_unsaved_body)) },
            confirmButton = { TextButton(onClick = { confirmClose = false; vm.close() }) { Text(stringResource(R.string.tb_discard)) } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text(stringResource(R.string.tb_keep)) } },
        )
    }
}

private fun displayName(context: android.content.Context, uri: Uri): String {
    val fallback = uri.lastPathSegment?.substringAfterLast('/') ?: "param.xfbin"
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: fallback
    } catch (e: Exception) {
        fallback
    }
}

// ---- header, navigation bar ---------------------------------------------------------------------------------

@Composable
private fun ToolboxHeader(onExit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onExit) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.tb_exit))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.tb_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.tb_subtitle), color = cs.onSurfaceVariant, fontSize = 12.sp)
        }
        Icon(Icons.Filled.Build, contentDescription = null, tint = cs.primary)
    }
}

/** The Toolbox's own pill navigation: the selected section expands to show its name. */
@Composable
private fun ToolboxNavBar(selected: SectionUi, onSelect: (SectionUi) -> Unit, modifier: Modifier = Modifier) {
    val ex = LocalExtras.current
    Surface(modifier = modifier, shape = CircleShape, color = ex.navBar, shadowElevation = 10.dp) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionUi.entries.forEach { s ->
                val active = s == selected
                val bg by animateColorAsState(if (active) ex.navActive else Color.Transparent, tween(220), label = "tbBg")
                val tint by animateColorAsState(if (active) ex.navActiveIcon else ex.navInactiveIcon, tween(220), label = "tbTint")
                val name = stringResource(s.label)
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(bg)
                        .clickable(onClickLabel = name) { onSelect(s) }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .animateContentSize(tween(240)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(s.icon, contentDescription = name, tint = tint, modifier = Modifier.size(22.dp))
                    if (active) {
                        Spacer(Modifier.width(8.dp))
                        Text(name, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

// ---- section page -------------------------------------------------------------------------------------------

@Composable
private fun SectionList(section: SectionUi, cpkState: UiState, onOpenCpk: (String) -> Unit, onOpenFile: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tools = ToolCatalog.forSection(section.section)
    val matches = remember(cpkState.entries) {
        val m = HashMap<ToolFile, MutableList<String>>()
        for (e in cpkState.entries) ToolCatalog.forFileName(e.name)?.let { m.getOrPut(it) { ArrayList() }.add(e.path) }
        m
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(section.desc), color = cs.onSurfaceVariant, fontSize = 14.sp)
            if (!cpkState.hasProject) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.tb_no_cpk), color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
        }
        items(tools, key = { it.schema.id }) { tool ->
            ToolCard(tool, matches[tool].orEmpty(), cpkState.hasProject, onOpenCpk, onOpenFile)
        }
        val planned = Planned[section.section]
        if (tools.isEmpty() && planned != null) {
            item {
                Surface(shape = RoundedCornerShape(22.dp), color = cs.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(stringResource(R.string.tb_soon_title), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.tb_soon_body), color = cs.onSurfaceVariant, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        planned.forEach { Text("•  $it", fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCard(tool: ToolFile, found: List<String>, hasProject: Boolean, onOpenCpk: (String) -> Unit, onOpenFile: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ex = LocalExtras.current
    var pick by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(22.dp), color = cs.surface, border = BorderStroke(1.dp, ex.cardBorder)) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Text(tool.schema.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(tool.schema.description, color = cs.onSurfaceVariant, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    found.isNotEmpty() -> stringResource(R.string.tb_found, found.first() + if (found.size > 1) "  (+${found.size - 1})" else "")
                    hasProject -> stringResource(R.string.tb_not_in_cpk)
                    else -> tool.fileNames.first()
                },
                fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                color = if (found.isNotEmpty()) cs.primary else cs.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { if (found.size == 1) onOpenCpk(found.first()) else pick = true },
                    enabled = found.isNotEmpty(),
                ) { Text(stringResource(R.string.tb_open_cpk)) }
                OutlinedButton(onClick = onOpenFile) { Text(stringResource(R.string.tb_open_file)) }
            }
        }
    }
    if (pick) {
        AlertDialog(
            onDismissRequest = { pick = false },
            title = { Text(stringResource(R.string.tb_pick_file)) },
            text = {
                Column {
                    found.forEach { p ->
                        Text(
                            p, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().clickable { pick = false; onOpenCpk(p) }.padding(vertical = 10.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pick = false }) { Text(stringResource(R.string.tb_close)) } },
        )
    }
}

// ---- table editor -------------------------------------------------------------------------------------------

@Composable
private fun TableEditor(
    session: ToolSession,
    state: ToolboxState,
    vm: ToolboxViewModel,
    onBack: () -> Unit,
    onSaveCpk: () -> Unit,
    onSaveAs: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val table = session.table
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(-1) }
    val indices = remember(state.revision, state.query, table.rows.size) {
        val q = state.query.trim()
        if (q.isEmpty()) table.rows.indices.toList() else table.rows.indices.filter { i ->
            table.title(i).contains(q, ignoreCase = true) ||
                table.rows[i].strings.any { it.contains(q, ignoreCase = true) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.tb_close)) }
            Column(Modifier.weight(1f)) {
                Text(session.tool.schema.title + if (state.dirty) "  •" else "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(session.label, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box {
                TextButton(onClick = { menu = true }) {
                    Text(stringResource(R.string.tb_save))
                    Icon(Icons.Filled.MoreVert, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (session.cpkPath != null) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.tb_save_cpk)) }, onClick = { menu = false; onSaveCpk() })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.tb_save_as)) }, onClick = { menu = false; onSaveAs() })
                }
            }
        }
        OutlinedTextField(
            value = state.query,
            onValueChange = vm::setQuery,
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            placeholder = { Text(stringResource(R.string.tb_search)) },
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Text(
            stringResource(R.string.tb_records, table.rows.size),
            color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 24.dp),
        )
        Box(Modifier.weight(1f)) {
            if (indices.isEmpty()) {
                Text(
                    stringResource(if (table.rows.isEmpty()) R.string.tb_empty else R.string.tb_no_match),
                    color = cs.onSurfaceVariant, modifier = Modifier.align(Alignment.Center),
                )
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 90.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(indices, key = { it }) { i ->
                    // `revision` is read so the title refreshes after edits
                    val title = remember(state.revision, i) { table.title(i) }
                    Surface(
                        onClick = { vm.startEdit(i) },
                        shape = RoundedCornerShape(16.dp),
                        color = cs.surface,
                        border = BorderStroke(1.dp, LocalExtras.current.cardBorder),
                    ) {
                        Text(title, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Button(
                onClick = { vm.addRow(null) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.tb_add))
            }
        }
    }

    if (state.editing in table.rows.indices) {
        RecordDialog(session, state, vm, onDelete = { confirmDelete = state.editing })
    }
    if (confirmDelete >= 0) {
        AlertDialog(
            onDismissRequest = { confirmDelete = -1 },
            title = { Text(stringResource(R.string.tb_delete_title)) },
            text = { Text(stringResource(R.string.tb_delete_body, confirmDelete + table.schema.indexBase)) },
            confirmButton = { TextButton(onClick = { vm.deleteRow(confirmDelete); confirmDelete = -1 }) { Text(stringResource(R.string.tb_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = -1 }) { Text(stringResource(R.string.tb_keep)) } },
        )
    }
}

@Composable
private fun RecordDialog(session: ToolSession, state: ToolboxState, vm: ToolboxViewModel, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val table = session.table
    val index = state.editing
    val groups = remember(session) { table.schema.fields.groupBy { it.group } }
    Dialog(onDismissRequest = vm::stopEdit, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = cs.background) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.tb_edit_title, index + table.schema.indexBase),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    )
                    Button(onClick = vm::stopEdit) { Text(stringResource(R.string.tb_done)) }
                }
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    groups.forEach { (group, fields) ->
                        if (group.isEmpty()) {
                            items(fields, key = { "$index/${it.key}" }) { f -> FieldEditor(table, index, f, state.revision, vm) }
                        } else {
                            item(key = "group/$group") { GroupBlock(group, fields, table, index, state.revision, vm) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { vm.addRow(index) }) { Text(stringResource(R.string.tb_duplicate)) }
                    OutlinedButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.tb_delete))
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupBlock(group: String, fields: List<Field>, table: ParamTable, index: Int, rev: Int, vm: ToolboxViewModel) {
    val cs = MaterialTheme.colorScheme
    var open by rememberSaveable(group) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant) {
        Column(Modifier.fillMaxWidth().animateContentSize(tween(200))) {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$group  (${fields.size})", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            if (open) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    fields.forEach { f -> FieldEditor(table, index, f, rev, vm) }
                }
            }
        }
    }
}

@Composable
private fun FieldEditor(table: ParamTable, rowIndex: Int, field: Field, rev: Int, vm: ToolboxViewModel) {
    val row = table.rows.getOrNull(rowIndex) ?: return
    if (field.type == FieldType.BOOL) {
        val on = remember(rev) { table.getInt(row, field) != 0 }
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { vm.setValue(rowIndex, field, if (it) "1" else "0") })
        }
        return
    }
    var text by remember(rowIndex, field.key) { mutableStateOf(table.valueText(row, field)) }
    var err by remember(rowIndex, field.key) { mutableStateOf<String?>(null) }
    val hint = err ?: field.note.takeIf { it.isNotEmpty() }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; err = vm.setValue(rowIndex, field, it) },
        label = { Text(field.label) },
        singleLine = true,
        isError = err != null,
        supportingText = if (hint != null) { { Text(hint) } } else null,
        // Ascii (not Number/Decimal) so that the minus sign is always available: ids such as -1 exist
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
