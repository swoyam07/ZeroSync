package com.zerosync.app.files

import android.media.MediaScannerConnection
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zerosync.app.ui.ZsIcons
import com.zerosync.app.ui.theme.ZsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/** One file inside a .zip. */
data class ZipEntryInfo(val name: String, val size: Long)

/**
 * .zip files with Java's built-in zip reader (no library). Extracts next to the zip, in the same
 * folder; a name that's taken gets " (1)". Entries trying to escape the folder ("../") are skipped.
 * Password-protected zips are not supported.
 */
object ZipTools {
    fun list(path: String): List<ZipEntryInfo> = ZipFile(path).use { z ->
        z.entries().asSequence().filter { !it.isDirectory }.map { ZipEntryInfo(it.name, it.size) }.toList()
    }

    /** Extract [only] (or everything when null). Returns how many files were written. */
    fun extract(context: android.content.Context, path: String, only: String? = null): Int {
        val dir = File(path).parentFile ?: return 0
        val root = dir.canonicalPath + File.separator
        val written = ArrayList<String>()
        ZipFile(path).use { z ->
            z.entries().asSequence().filter { !it.isDirectory && (only == null || it.name == only) }.forEach { e ->
                var out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(root)) return@forEach // "zip slip" guard
                out.parentFile?.mkdirs()
                val base = out.nameWithoutExtension
                val ext = out.extension.let { if (it.isEmpty()) "" else ".$it" }
                var n = 1
                while (out.exists()) out = File(out.parentFile, "$base ($n)$ext").also { n++ }
                z.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                written.add(out.absolutePath)
            }
        }
        // Tell Android's file list about the new files (so they show up in Files / Gallery).
        if (written.isNotEmpty()) MediaScannerConnection.scanFile(context, written.toTypedArray(), null, null)
        return written.size
    }
}

/** What's inside the zip; "Extract all", or tap one file to extract just that one. */
@Composable
internal fun ZipView(path: String, entries: List<ZipEntryInfo>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun extract(only: String?) {
        if (busy) return
        busy = true
        scope.launch {
            val n = withContext(Dispatchers.IO) { runCatching { ZipTools.extract(context, path, only) }.getOrDefault(-1) }
            busy = false
            android.widget.Toast.makeText(
                context,
                if (n < 0) "Couldn't extract (damaged or password zip?)" else "Extracted $n file${if (n == 1) "" else "s"} to ${File(path).parent?.substringAfterLast('/')}",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 60.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${entries.size} files inside", color = ZsColors.Secondary, modifier = Modifier.weight(1f))
            Text(
                if (busy) "Extracting…" else "Extract all", color = Color.Black,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White).clickable(enabled = !busy) { extract(null) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(entries, key = { it.name }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = !busy) { extract(e.name) }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(ZsColors.Surface), contentAlignment = Alignment.Center) {
                        Icon(kindIcon(kindOf(e.name)), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(e.name.substringAfterLast('/'), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            (e.name.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/ · " }) + sizeText(e.size.coerceAtLeast(0)) + " · tap to extract",
                            color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
