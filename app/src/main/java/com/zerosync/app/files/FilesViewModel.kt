package com.zerosync.app.files

import android.app.Application
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DocKind(val label: String, val exts: List<String>) {
    /** Every other file on the phone (types without their own tab, e.g. .zip, .apk, .mp3), A–Z. */
    All("Other", emptyList()),
    Pdf("PDF", listOf("pdf")),
    /** PDFs added as books (reading position remembered). Shown inside the PDF tab, not a tab of its own. */
    Books("Books", emptyList()),
    Word("Word", listOf("docx", "doc")),
    Ppt("PPT", listOf("pptx", "ppt")),
    Excel("Excel", listOf("xlsx", "xls")),
    Text("Text", listOf("txt", "csv")),
    Images("Images", listOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")),
    Videos("Videos", listOf("mp4", "mkv", "webm", "3gp", "mov", "avi")),
    /** Music / sound files: listed here (rename, delete); they play in the Music section. */
    Audio("Audio", listOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr")),
    /** Web pages: open in an offline viewer (buttons + JavaScript work; nothing online loads). */
    Html("HTML", listOf("html", "htm")),
}

data class DocFile(val uri: Uri, val name: String, val size: Long, val modified: Long, val kind: DocKind, val added: Long = 0) {
    val ext: String get() = name.substringAfterLast('.', "").lowercase()
    /** Old binary Office formats (.doc/.ppt/.xls) can't be read without a big library. */
    val canPreview: Boolean get() = kind != DocKind.All && ext !in setOf("doc", "ppt", "xls")
}

/** What the viewer shows for the opened file. */
sealed interface DocContent {
    data object Loading : DocContent
    data class Failed(val message: String) : DocContent
    /** [startPage] 0-based; [book] = opened from Books (double tap saves the page). */
    data class Pdf(val uri: Uri, val startPage: Int = 0, val book: Boolean = false) : DocContent
    data class Word(val blocks: List<DocBlock>) : DocContent
    data class Slides(val presentation: Presentation) : DocContent
    data class Excel(val sheets: List<Sheet>) : DocContent
    data class Text(val lines: List<String>) : DocContent
    data class Picture(val uri: Uri) : DocContent
    data class Video(val uri: Uri) : DocContent
    /** [path] = the file on the phone, so pictures/styles next to it load too. */
    data class Html(val path: String) : DocContent
    /** A .zip: its path and the files inside. */
    data class Zip(val path: String, val entries: List<ZipEntryInfo>) : DocContent
}

/** Biggest text file we show (bigger ones are cut). */
private const val MAX_TEXT_CHARS = 2_000_000

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    private val resolver = app.contentResolver

    var kind by mutableStateOf(DocKind.Pdf)

    /** Search / Bin / Storage open instead of a file type (null = the type's list). */
    var panel by mutableStateOf<FilesPanel?>(null)

    /** Last scroll spot (tab, first item, offset) so Back from a file returns to it. */
    var savedScroll: Triple<DocKind, Int, Int>? = null
    var docs by mutableStateOf(emptyList<DocFile>())
        private set
    var loading by mutableStateOf(false)
        private set

    var opened by mutableStateOf<DocFile?>(null)
        private set
    var content by mutableStateOf<DocContent>(DocContent.Loading)
        private set
    private var openJob: Job? = null

    /** Find every document on the phone (needs "All files access"). */
    fun load() {
        if (loading) return
        loading = true
        viewModelScope.launch {
            docs = withContext(Dispatchers.IO) { query() }
            allFiles = withContext(Dispatchers.IO) { runCatching { queryAll() }.getOrDefault(emptyList()) }
            loading = false
        }
    }

    /** "All files": every file on the phone (no folders), oldest added first (newest at the bottom). */
    var allFiles by mutableStateOf(emptyList<DocFile>())
        private set

    private fun queryAll(): List<DocFile> {
        val byExt = DocKind.entries.flatMap { k -> k.exts.map { it to k } }.toMap()
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
        )
        val out = ArrayList<DocFile>()
        resolver.query(
            collection, projection,
            // Folders have no type; files in the Bin are hidden.
            "${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL AND ${MediaStore.Files.FileColumns.DATA} NOT LIKE ?",
            arrayOf("%/ZeroSync/.bin/%"),
            "${MediaStore.Files.FileColumns.DATE_ADDED} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < 20000) {
                val name = c.getString(1) ?: continue
                // Known types open in their viewer; anything else is listed only.
                val kind = byExt[name.substringAfterLast('.', "").lowercase()] ?: DocKind.All
                val base = when (kind) {
                    DocKind.Images -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    DocKind.Videos -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> collection
                }
                out.add(DocFile(ContentUris.withAppendedId(base, c.getLong(0)), name, c.getLong(2), c.getLong(3) * 1000, kind, c.getLong(4) * 1000))
            }
        }
        return out
    }

    private fun query(): List<DocFile> {
        val byExt = DocKind.entries.flatMap { k -> k.exts.map { it to k } }.toMap()
        val nameCol = MediaStore.Files.FileColumns.DISPLAY_NAME
        // Files in the Bin are hidden.
        val selection = "(" + byExt.keys.joinToString(" OR ") { "$nameCol LIKE ?" } + ") AND ${MediaStore.Files.FileColumns.DATA} NOT LIKE ?"
        val args = (byExt.keys.map { "%.$it" } + "%/ZeroSync/.bin/%").toTypedArray()
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            nameCol,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
        )
        val out = ArrayList<DocFile>()
        resolver.query(collection, projection, selection, args, "${MediaStore.Files.FileColumns.DATE_ADDED} ASC")?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nCol = c.getColumnIndexOrThrow(nameCol)
            val sCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val dCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            while (c.moveToNext()) {
                val name = c.getString(nCol) ?: continue
                val kind = byExt[name.substringAfterLast('.', "").lowercase()] ?: continue
                // Images/videos use their own media address so thumbnails work.
                val base = when (kind) {
                    DocKind.Images -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    DocKind.Videos -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> collection
                }
                out.add(
                    DocFile(
                        ContentUris.withAppendedId(base, c.getLong(idCol)),
                        name,
                        c.getLong(sCol),
                        c.getLong(dCol) * 1000,
                        kind,
                        c.getLong(c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)) * 1000,
                    ),
                )
            }
        }
        return out
    }

    /** Open a file: read it in the background, then show it. */
    fun open(doc: DocFile) {
        // APK: straight to Android's install screen (no viewer).
        if (doc.ext == "apk") {
            viewModelScope.launch { ApkInstaller.install(getApplication(), doc.uri) }
            return
        }
        opened = doc
        content = DocContent.Loading
        openJob?.cancel()
        openJob = viewModelScope.launch {
            content = withContext(Dispatchers.IO) {
                runCatching { read(doc) }.getOrElse { DocContent.Failed(it.message ?: "Can't open this file") }
            }
        }
    }

    private fun read(doc: DocFile): DocContent {
        if (doc.ext == "zip") {
            val path = RecycleBin.pathOf(getApplication(), doc.uri) ?: error("Can't open this file")
            return DocContent.Zip(path, ZipTools.list(path))
        }
        if (doc.kind == DocKind.All) return DocContent.Failed("No preview for .${doc.ext} files. ZeroSync only lists them.")
        if (!doc.canPreview) {
            return DocContent.Failed("Old .${doc.ext} format can't be previewed. Save it as .${doc.ext}x to view it.")
        }
        if (doc.kind == DocKind.Pdf || doc.kind == DocKind.Books) {
            // A PDF that is a book opens at its saved page (double tap saves); others at page 1.
            val book = Books.find(getApplication(), doc.uri) ?: return DocContent.Pdf(doc.uri)
            return DocContent.Pdf(book.uri, Books.page(getApplication(), book.uri).coerceAtLeast(0), book = true)
        }
        if (doc.kind == DocKind.Images) return DocContent.Picture(doc.uri)
        if (doc.kind == DocKind.Videos) return DocContent.Video(doc.uri)
        if (doc.kind == DocKind.Html) {
            val path = resolver.query(doc.uri, arrayOf(MediaStore.Files.FileColumns.DATA), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                ?: error("Can't open this file")
            return DocContent.Html(path)
        }
        if (doc.kind == DocKind.Audio) return DocContent.Failed("Audio files play in the Music section.")
        val input = resolver.openInputStream(doc.uri) ?: error("Can't open this file")
        return input.use {
            when (doc.kind) {
                DocKind.Word -> DocContent.Word(parseDocx(it))
                DocKind.Ppt -> DocContent.Slides(parsePptx(it))
                DocKind.Excel -> DocContent.Excel(parseXlsx(it))
                else -> DocContent.Text(readCapped(it).lines())
            }
        }
    }

    /** Read at most [MAX_TEXT_CHARS] characters, so a huge file can't fill the memory. */
    private fun readCapped(input: java.io.InputStream): String {
        val reader = input.bufferedReader()
        val buf = CharArray(MAX_TEXT_CHARS)
        var n = 0
        while (n < buf.size) {
            val read = reader.read(buf, n, buf.size - n)
            if (read < 0) break
            n += read
        }
        return String(buf, 0, n)
    }

    /** Delete a file from the phone (allowed by "All files access"). */
    fun delete(doc: DocFile) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { deleteFile(doc) }
            if (ok) {
                // Remove it from every list (same file can be in "All files" and its type tab).
                val id = doc.uri.lastPathSegment
                docs = docs.filter { it.uri.lastPathSegment != id }
                allFiles = allFiles.filter { it.uri.lastPathSegment != id }
            }
        }
    }

    /** Delete several files at once (All files select mode). */
    fun deleteMany(list: List<DocFile>) {
        viewModelScope.launch {
            val gone = withContext(Dispatchers.IO) { list.filter { deleteFile(it) }.map { it.uri.lastPathSegment }.toSet() }
            docs = docs.filter { it.uri.lastPathSegment !in gone }
            allFiles = allFiles.filter { it.uri.lastPathSegment !in gone }
        }
    }

    /** "Delete" = move into the Bin (restore or delete for good from there). */
    private fun deleteFile(doc: DocFile): Boolean {
        val path = RecycleBin.pathOf(getApplication(), doc.uri) ?: return false
        return RecycleBin.moveToBin(getApplication(), path)
    }

    /**
     * Rename a file on the phone; [newName] without the extension (the extension is kept).
     * [onDone] gets false when the name is empty/invalid or Android refused.
     */
    fun rename(doc: DocFile, newName: String, onDone: (Boolean) -> Unit) {
        val base = newName.trim()
        if (base.isEmpty() || base.any { it in "/\\:*?\"<>|" }) { onDone(false); return }
        val full = if (doc.ext.isEmpty()) base else "$base.${doc.ext}"
        if (full == doc.name) { onDone(true); return }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { renameFile(doc, full) }
            if (ok) {
                // Same file id, new name: update every list and the Books entry in place.
                val id = doc.uri.lastPathSegment
                docs = docs.map { if (it.uri.lastPathSegment == id) it.copy(name = full) else it }
                allFiles = allFiles.map { if (it.uri.lastPathSegment == id) it.copy(name = full) else it }
                Books.rename(getApplication(), doc.uri, full)
            }
            onDone(ok)
        }
    }

    /**
     * Rename through Android's media list (keeps the same id). If that refuses, rename the real
     * file by its path ("All files access" allows this) and tell the media list about the new path.
     */
    private fun renameFile(doc: DocFile, full: String): Boolean {
        val values = android.content.ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, full) }
        if (runCatching { resolver.update(doc.uri, values, null, null) > 0 }.getOrDefault(false)) return true
        val path = runCatching {
            resolver.query(doc.uri, arrayOf(MediaStore.Files.FileColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: return false
        val file = java.io.File(path)
        val target = java.io.File(file.parentFile, full)
        if (!file.exists() || target.exists() || !file.renameTo(target)) return false
        val values2 = android.content.ContentValues().apply {
            put(MediaStore.Files.FileColumns.DATA, target.path)
            put(MediaStore.MediaColumns.DISPLAY_NAME, full)
        }
        runCatching { resolver.update(doc.uri, values2, null, null) } // point the same entry at the new path
        return true
    }

    fun close() {
        openJob?.cancel()
        opened = null
        content = DocContent.Loading
    }
}
