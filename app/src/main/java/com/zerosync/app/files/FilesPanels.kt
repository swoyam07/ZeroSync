package com.zerosync.app.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zerosync.app.ui.ZsIcons
import com.zerosync.app.ui.theme.ZsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Extra Files screens opened from the right-side panel (instead of a file type). */
enum class FilesPanel { Search, Bin, Storage }

private val Red = Color(0xFFD32F2F) // destructive buttons only

/** "1.4 GB", "820 MB", "12 KB". */
internal fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "%.0f KB".format(bytes / 1024.0)
}

/** Type of a file name, by extension (Other when it has no tab). */
internal fun kindOf(name: String): DocKind {
    val ext = name.substringAfterLast('.', "").lowercase()
    return DocKind.entries.firstOrNull { ext in it.exts } ?: DocKind.All
}

// ---------------- Search ----------------

/** One search box over every file on the phone, by name. Tap a result = open it. */
@Composable
fun SearchPanel(vm: FilesViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Every file once (a PDF is both in its tab and in "all files").
    val everything = remember(vm.docs, vm.allFiles) { (vm.docs + vm.allFiles).distinctBy { it.uri.lastPathSegment } }
    val results = remember(query, everything) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) emptyList() else everything.filter { it.name.lowercase().contains(q) }.take(300)
    }
    Column(Modifier.fillMaxSize()) {
        PanelTitle("Search files", onClose)
        Box(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(50))
                .background(ZsColors.Surface).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (query.isEmpty()) Text("File name", color = ZsColors.Secondary)
            BasicTextField(
                query, { query = it }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        if (query.isNotBlank() && results.isEmpty()) {
            Text("No files named like that", color = ZsColors.Secondary, modifier = Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
            items(results, key = { it.uri.toString() }) { doc ->
                FileRow(doc.name, "${doc.kind.label} · ${sizeText(doc.size)}", kindOf(doc.name), onClick = { vm.open(doc) })
            }
        }
    }
}

// ---------------- Bin ----------------

/**
 * Deleted files. Tap = select (tick); with a selection: Restore / Delete for the selected.
 * Hold one file = Restore / Delete for that file. "Empty" deletes everything in the Bin for good.
 */
@Composable
fun BinPanel(onClose: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by produceState(emptyList<BinItem>(), RecycleBin.version) {
        value = withContext(Dispatchers.IO) { RecycleBin.items(context) }
    }
    var selected by remember { mutableStateOf(emptySet<String>()) } // bin paths
    var holding by remember { mutableStateOf<BinItem?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) } // text + action
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else onClose() }

    fun run(work: () -> Unit) = scope.launch {
        withContext(Dispatchers.IO) { work() }
        selected = emptySet()
        onChanged() // restored files show up in the lists again
    }

    confirm?.let { (text, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = ZsColors.Surface,
            title = { Text(text, color = Color.White) },
            text = { Text("Deleted for good. This can't be undone.", color = ZsColors.OnSurface) },
            confirmButton = { TextButton(onClick = { confirm = null; action() }) { Text("Delete", color = Red) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", color = Color.White) } },
        )
    }
    holding?.let { item ->
        AlertDialog(
            onDismissRequest = { holding = null },
            containerColor = ZsColors.Surface,
            title = { Text(item.name, color = Color.White, maxLines = 2) },
            text = { Text("From: ${item.originalPath.substringBeforeLast('/')}", color = ZsColors.Secondary) },
            confirmButton = {
                TextButton(onClick = { holding = null; run { RecycleBin.restore(context, item) } }) { Text("Restore", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = {
                    holding = null
                    confirm = "Delete ${item.name}?" to { run { RecycleBin.deleteForever(context, item) } }
                }) { Text("Delete", color = Red) }
            },
        )
    }

    Column(Modifier.fillMaxSize()) {
        PanelTitle("Bin", onClose) {
            if (items.isNotEmpty() && selected.isEmpty()) Text(
                "Empty", color = Red,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                    confirm = "Empty the Bin (${items.size} files)?" to { run { RecycleBin.empty(context) } }
                }.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
        if (selected.isNotEmpty()) {
            val chosen = items.filter { it.binPath in selected }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", color = Color.White, modifier = Modifier.weight(1f))
                Text(
                    "Restore", color = Color.Black,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White)
                        .clickable { run { chosen.forEach { RecycleBin.restore(context, it) } } }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Text(
                    "Delete", color = Color.White,
                    modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(50)).background(Red)
                        .clickable { confirm = "Delete ${chosen.size} files?" to { run { chosen.forEach { RecycleBin.deleteForever(context, it) } } } }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (items.isEmpty()) {
            Text("The Bin is empty", color = ZsColors.Secondary, modifier = Modifier.padding(24.dp))
            return@Column
        }
        val fmt = remember { java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
            items(items, key = { it.binPath }) { item ->
                val on = item.binPath in selected
                FileRow(
                    item.name,
                    "${sizeText(item.size)} · deleted ${fmt.format(java.util.Date(item.deletedAt))}",
                    kindOf(item.name),
                    ticked = on,
                    onClick = { selected = if (on) selected - item.binPath else selected + item.binPath },
                    onLongClick = { holding = item },
                )
            }
        }
    }
}

// ---------------- Storage ----------------

/** What fills the phone: one bar (grays) + a line per type, and free space. View only. */
@Composable
fun StoragePanel(vm: FilesViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)
    val everything = remember(vm.docs, vm.allFiles) { (vm.docs + vm.allFiles).distinctBy { it.uri.lastPathSegment } }
    val binSize by produceState(0L, RecycleBin.version) {
        value = withContext(Dispatchers.IO) { RecycleBin.items(context).sumOf { it.size } }
    }
    val stat = remember { android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path) }
    val total = stat.totalBytes
    val free = stat.availableBytes
    val docsKinds = setOf(DocKind.Pdf, DocKind.Word, DocKind.Ppt, DocKind.Excel, DocKind.Text, DocKind.Html)
    fun sum(pred: (DocKind) -> Boolean) = everything.filter { pred(it.kind) }.sumOf { it.size }
    val videos = sum { it == DocKind.Videos }
    val images = sum { it == DocKind.Images }
    val audio = sum { it == DocKind.Audio }
    val docs = sum { it in docsKinds }
    val other = sum { it == DocKind.All }
    val system = (total - free - videos - images - audio - docs - other - binSize).coerceAtLeast(0)
    // Gray shades only (theme rule): lighter = bigger category first.
    val parts = listOf(
        Triple("Videos", videos, Color(0xFFFFFFFF)),
        Triple("Images", images, Color(0xFFD0D0D0)),
        Triple("Audio", audio, Color(0xFFA8A8A8)),
        Triple("Docs", docs, Color(0xFF8A8A8A)),
        Triple("Other files", other, Color(0xFF6A6A6A)),
        Triple("Bin", binSize, Color(0xFF555555)),
        Triple("Apps & system", system, Color(0xFF3A3A3A)),
    )
    Column(Modifier.fillMaxSize()) {
        PanelTitle("Storage", onClose)
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 120.dp)) {
            Text("${sizeText(total - free)} used of ${sizeText(total)}", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text("${sizeText(free)} free", color = ZsColors.Secondary, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
            Row(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF141414))) {
                parts.forEach { (_, bytes, color) ->
                    val w = bytes.toFloat() / total.coerceAtLeast(1)
                    if (w > 0.002f) Box(Modifier.weight(w).fillMaxSize().background(color))
                }
                val freeW = free.toFloat() / total.coerceAtLeast(1)
                if (freeW > 0.002f) Box(Modifier.weight(freeW).fillMaxSize())
            }
            if (vm.loading) Text("Counting files…", color = ZsColors.Secondary, modifier = Modifier.padding(top = 8.dp))
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                parts.forEach { (label, bytes, color) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(color).border(1.dp, ZsColors.Secondary, RoundedCornerShape(4.dp)))
                        Text(label, color = Color.White, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Text(sizeText(bytes), color = ZsColors.Secondary)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, ZsColors.Secondary, RoundedCornerShape(4.dp)))
                    Text("Free", color = Color.White, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    Text(sizeText(free), color = ZsColors.Secondary)
                }
            }
            // Manual backup / restore of ZeroSync's own data (password file, you pick where).
            com.zerosync.app.backup.BackupButtons(Modifier.padding(top = 28.dp))
        }
    }
}

// ---------------- shared bits ----------------

@Composable
private fun PanelTitle(title: String, onClose: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            ZsIcons.Back, contentDescription = "Back", tint = Color.White,
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClose).padding(10.dp),
        )
        Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
        action()
    }
}

@Composable
private fun FileRow(
    name: String,
    detail: String,
    kind: DocKind,
    ticked: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
            .background(if (ticked) ZsColors.PrimaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(ZsColors.Surface), contentAlignment = Alignment.Center) {
            Icon(if (ticked) ZsIcons.Check else kindIcon(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall)
        }
    }
}
