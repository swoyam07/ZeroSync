package com.zerosync.app.files

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One file in the Bin: where it sits now, where it came from, when it was deleted. */
data class BinItem(val binPath: String, val originalPath: String, val deletedAt: Long, val size: Long) {
    val name: String get() = File(originalPath).name
    val ext: String get() = name.substringAfterLast('.', "").lowercase()
}

/**
 * Recycle bin (user-approved 2026-12-08). Deleting in Files, the Gallery feed or Camera MOVES
 * the file here instead of erasing it; it stays until you Restore it or delete it from the Bin
 * (no time limit). Deleting inside the Bin is final.
 *
 * - Phone storage files: renamed into `ZeroSync/.bin` on the same storage (instant, even for big
 *   videos). A `.nomedia` file keeps them out of photo/video lists.
 * - ZeroSync's private files (Camera): moved into the app's private `bin` folder, so they stay private.
 * The list of what came from where is kept in ZeroSync's private storage.
 * Call from a background thread.
 */
object RecycleBin {
    /** Bumped when the Bin changes, so screens reload. */
    var version by mutableIntStateOf(0)
        private set

    /** Shared-storage bin folder (Files / Gallery deletes). */
    fun sharedDir(): File = File(Environment.getExternalStorageDirectory(), "ZeroSync/.bin").apply {
        if (!exists()) mkdirs()
        File(this, ".nomedia").let { if (!it.exists()) runCatching { it.createNewFile() } }
    }

    private fun privateDir(context: Context) = File(context.filesDir, "bin").apply { mkdirs() }
    private fun indexFile(context: Context) = File(context.filesDir, "bin.json")

    /** True for a path inside the shared bin (hidden from every list). */
    fun isInBin(path: String?) = path != null && path.contains("/ZeroSync/.bin/")

    @Synchronized
    fun items(context: Context): List<BinItem> {
        val file = indexFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                BinItem(o.getString("bin"), o.getString("orig"), o.getLong("at"), o.optLong("size"))
            }.filter { File(it.binPath).exists() } // gone from outside = drop it
        }.getOrDefault(emptyList()).sortedByDescending { it.deletedAt }
    }

    @Synchronized
    private fun save(context: Context, list: List<BinItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("bin", it.binPath).put("orig", it.originalPath).put("at", it.deletedAt).put("size", it.size)) }
        indexFile(context).writeText(arr.toString())
        version++
    }

    /** Real file path of a MediaStore entry (needs "All files access"). */
    fun pathOf(context: Context, uri: android.net.Uri): String? =
        if (uri.scheme == "file") uri.path
        else runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()

    /** Move a file into the Bin. False = couldn't (file missing or not allowed). */
    fun moveToBin(context: Context, path: String): Boolean {
        val src = File(path)
        if (!src.exists() || src.isDirectory) return false
        val private = path.startsWith(context.filesDir.absolutePath)
        val dir = if (private) privateDir(context) else sharedDir()
        val dest = File(dir, "${System.currentTimeMillis()}_${src.name}")
        val size = src.length()
        val moved = src.renameTo(dest) || runCatching { src.copyTo(dest); src.delete() }.getOrDefault(false)
        if (!moved) return false
        if (!private) MediaScannerConnection.scanFile(context, arrayOf(path, dest.absolutePath), null, null) // drop from photo/file lists
        save(context, items(context) + BinItem(dest.absolutePath, path, System.currentTimeMillis(), size))
        return true
    }

    /** Put a file back where it was (same name; " (1)" added if that name is taken now). */
    fun restore(context: Context, item: BinItem): Boolean {
        val src = File(item.binPath)
        if (!src.exists()) { save(context, items(context).filter { it.binPath != item.binPath }); return false }
        var target = File(item.originalPath)
        target.parentFile?.mkdirs()
        var n = 1
        val base = target.nameWithoutExtension
        val ext = target.extension.let { if (it.isEmpty()) "" else ".$it" }
        while (target.exists()) target = File(target.parentFile, "$base ($n)$ext").also { n++ }
        val moved = src.renameTo(target) || runCatching { src.copyTo(target); src.delete() }.getOrDefault(false)
        if (!moved) return false
        if (!target.absolutePath.startsWith(context.filesDir.absolutePath)) {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath, item.binPath), null, null)
        }
        save(context, items(context).filter { it.binPath != item.binPath })
        return true
    }

    /** Delete for good (from inside the Bin). */
    fun deleteForever(context: Context, item: BinItem): Boolean {
        val f = File(item.binPath)
        val ok = !f.exists() || f.delete()
        if (ok) save(context, items(context).filter { it.binPath != item.binPath })
        return ok
    }

    /** Empty the Bin: every file in it deleted for good. */
    fun empty(context: Context) {
        val left = items(context).filter { !File(it.binPath).let { f -> !f.exists() || f.delete() } }
        save(context, left)
    }
}
