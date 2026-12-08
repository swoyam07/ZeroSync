package com.zerosync.app.files

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.zerosync.app.ui.theme.ZsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Longest side we edit at: keeps memory safe on any phone (bigger photos are saved this size). */
private const val EDIT_MAX = 4096

/** Crop for a copy (free shape) or for the wallpaper (screen shape). */
enum class CropMode { Copy, Wallpaper }

/**
 * Photo tools (all offline, built-in Android only): info, rotate / crop saved as a COPY next to
 * the original (the original is never changed), and set as wallpaper (user-approved 2026-12-08).
 * Call the non-UI functions from a background thread.
 */
object PhotoTools {
    /** Lines for the Info box: date, size, resolution, camera date, place (if stored). */
    fun info(context: Context, doc: DocFile): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val fmt = java.text.SimpleDateFormat("d MMM yyyy, HH:mm", java.util.Locale.getDefault())
        out += "Name" to doc.name
        out += "Size" to sizeText(doc.size)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(doc.uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth > 0) out += "Resolution" to "${opts.outWidth} × ${opts.outHeight} (${"%.1f".format(opts.outWidth * opts.outHeight / 1_000_000.0)} MP)"
        if (doc.added > 0) out += "Added" to fmt.format(java.util.Date(doc.added))
        runCatching {
            context.contentResolver.openInputStream(doc.uri)?.use { input ->
                val exif = android.media.ExifInterface(input)
                exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)?.let { out += "Taken" to it }
                val model = listOfNotNull(
                    exif.getAttribute(android.media.ExifInterface.TAG_MAKE),
                    exif.getAttribute(android.media.ExifInterface.TAG_MODEL),
                ).joinToString(" ")
                if (model.isNotBlank()) out += "Camera" to model
                val ll = FloatArray(2)
                if (exif.getLatLong(ll)) out += "Place" to "%.5f, %.5f".format(ll[0], ll[1])
            }
        }
        RecycleBin.pathOf(context, doc.uri)?.let { out += "Folder" to it.substringBeforeLast('/') }
        return out
    }

    /** Decode at most [EDIT_MAX] px on the long side, turned upright (EXIF rotation applied). */
    fun load(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > EDIT_MAX) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val degrees = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }
        }.getOrNull() ?: 0
        return if (degrees == 0) bmp else rotated(bmp, degrees)
    }

    fun rotated(bmp: Bitmap, degrees: Int): Bitmap =
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

    /** Save [bmp] as a new JPEG next to [doc] ("name_edit.jpg", "(1)" if taken). Returns the path. */
    fun saveCopy(context: Context, doc: DocFile, bmp: Bitmap, suffix: String): String? {
        val orig = RecycleBin.pathOf(context, doc.uri) ?: return null
        val dir = File(orig).parentFile ?: return null
        val base = doc.name.substringBeforeLast('.') + "_" + suffix
        var out = File(dir, "$base.jpg")
        var n = 1
        while (out.exists()) out = File(dir, "$base ($n).jpg").also { n++ }
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf("image/jpeg"), null)
        return out.absolutePath
    }

    /** [which] = WallpaperManager.FLAG_SYSTEM (home), FLAG_LOCK, or both. */
    fun setWallpaper(context: Context, bmp: Bitmap, which: Int): Boolean = runCatching {
        WallpaperManager.getInstance(context).setBitmap(bmp, null, true, which)
    }.isSuccess
}

/** Info box for a photo. */
@Composable
fun PhotoInfoDialog(doc: DocFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lines by produceState(emptyList<Pair<String, String>>(), doc) {
        value = withContext(Dispatchers.IO) { runCatching { PhotoTools.info(context, doc) }.getOrDefault(emptyList()) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZsColors.Surface,
        title = { Text("Info", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lines.forEach { (k, v) ->
                    Column {
                        Text(k, color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall)
                        Text(v, color = Color.White)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = Color.White) } },
    )
}

/**
 * Full-screen crop. Drag inside the frame = move it; drag a corner = resize it.
 * [CropMode.Copy]: any shape, "Save copy". [CropMode.Wallpaper]: screen shape, then
 * Home / Lock / Both. Nothing changes until you tap the button.
 */
@Composable
fun CropScreen(doc: DocFile, mode: CropMode, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onDone)
    val bmp by produceState<Bitmap?>(null, doc) { value = withContext(Dispatchers.IO) { runCatching { PhotoTools.load(context, doc.uri) }.getOrNull() } }
    var crop by remember { mutableStateOf<Rect?>(null) } // in screen (view) pixels
    var askWhere by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val metrics = context.resources.displayMetrics
    val screenAspect = metrics.widthPixels.toFloat() / metrics.heightPixels

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Text(
            if (mode == CropMode.Wallpaper) "Frame the wallpaper" else "Crop (saved as a copy)",
            color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp),
        )
        val image = bmp
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            if (image == null) { Text("Opening…", color = ZsColors.Secondary); return@BoxWithConstraints }
            val density = LocalDensity.current
            val boxW = with(density) { maxWidth.toPx() }
            val boxH = with(density) { maxHeight.toPx() }
            // Where the photo sits inside the box (fit, centered).
            val scale = minOf(boxW / image.width, boxH / image.height)
            val shown = Rect(
                Offset((boxW - image.width * scale) / 2, (boxH - image.height * scale) / 2),
                Size(image.width * scale, image.height * scale),
            )
            if (crop == null) crop = startFrame(shown, if (mode == CropMode.Wallpaper) screenAspect else null)
            Image(image.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            val minSide = with(density) { 60.dp.toPx() }
            val corner = with(density) { 36.dp.toPx() }
            Canvas(
                Modifier.fillMaxSize().pointerInput(shown, mode) {
                    var dragging = -1 // 0..3 = corner (TL, TR, BL, BR), 4 = move
                    detectDragGestures(
                        onDragStart = { p ->
                            val r = crop ?: return@detectDragGestures
                            val corners = listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight)
                            dragging = corners.indexOfFirst { (it - p).getDistance() < corner }
                                .takeIf { it >= 0 } ?: if (r.contains(p)) 4 else -1
                        },
                        onDragEnd = { dragging = -1 },
                    ) { change, d ->
                        val r = crop ?: return@detectDragGestures
                        change.consume()
                        crop = when (dragging) {
                            4 -> r.translate(
                                d.x.coerceIn(shown.left - r.left, shown.right - r.right),
                                d.y.coerceIn(shown.top - r.top, shown.bottom - r.bottom),
                            )
                            in 0..3 -> resize(r, dragging, d, shown, minSide, if (mode == CropMode.Wallpaper) screenAspect else null)
                            else -> r
                        }
                    }
                },
            ) {
                val r = crop ?: return@Canvas
                // Dim outside the frame, white frame + corner marks.
                val dim = Color.Black.copy(alpha = 0.6f)
                drawRect(dim, Offset(0f, 0f), Size(size.width, r.top))
                drawRect(dim, Offset(0f, r.bottom), Size(size.width, size.height - r.bottom))
                drawRect(dim, Offset(0f, r.top), Size(r.left, r.height))
                drawRect(dim, Offset(r.right, r.top), Size(size.width - r.right, r.height))
                drawRect(Color.White, r.topLeft, r.size, style = Stroke(2.dp.toPx()))
                listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight).forEach { drawCircle(Color.White, 8.dp.toPx(), it) }
            }
            // Map the frame back to photo pixels.
            fun cropped(): Bitmap? {
                val r = crop ?: return null
                val x = ((r.left - shown.left) / scale).toInt().coerceIn(0, image.width - 1)
                val y = ((r.top - shown.top) / scale).toInt().coerceIn(0, image.height - 1)
                val w = (r.width / scale).toInt().coerceIn(1, image.width - x)
                val h = (r.height / scale).toInt().coerceIn(1, image.height - y)
                return Bitmap.createBitmap(image, x, y, w, h)
            }
            if (askWhere) {
                AlertDialog(
                    onDismissRequest = { askWhere = false },
                    containerColor = ZsColors.Surface,
                    title = { Text("Set as wallpaper", color = Color.White) },
                    text = {
                        Column {
                            listOf(
                                "Home screen" to WallpaperManager.FLAG_SYSTEM,
                                "Lock screen" to WallpaperManager.FLAG_LOCK,
                                "Both" to (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK),
                            ).forEach { (label, flag) ->
                                Text(
                                    label, color = Color.White,
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                                        askWhere = false; busy = true
                                        scope.launch {
                                            val ok = withContext(Dispatchers.Default) { cropped()?.let { PhotoTools.setWallpaper(context, it, flag) } ?: false }
                                            busy = false
                                            android.widget.Toast.makeText(context, if (ok) "Wallpaper set" else "Couldn't set the wallpaper", android.widget.Toast.LENGTH_SHORT).show()
                                            if (ok) onDone()
                                        }
                                    }.padding(vertical = 12.dp, horizontal = 8.dp),
                                )
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { askWhere = false }) { Text("Cancel", color = ZsColors.Secondary) } },
                )
            }
            ActionRow(
                busy = busy,
                primary = if (mode == CropMode.Wallpaper) "Set wallpaper" else "Save copy",
                onCancel = onDone,
                onPrimary = {
                    if (mode == CropMode.Wallpaper) askWhere = true
                    else {
                        busy = true
                        scope.launch {
                            val path = withContext(Dispatchers.IO) { cropped()?.let { PhotoTools.saveCopy(context, doc, it, "crop") } }
                            busy = false
                            android.widget.Toast.makeText(context, if (path != null) "Saved as ${path.substringAfterLast('/')}" else "Couldn't save", android.widget.Toast.LENGTH_SHORT).show()
                            if (path != null) onDone()
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.ActionRow(busy: Boolean, primary: String, onCancel: () -> Unit, onPrimary: () -> Unit) {
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(50)).background(ZsColors.Surface).clickable(onClick = onCancel).padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Cancel", color = Color.White) }
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(50)).background(Color.White).clickable(enabled = !busy, onClick = onPrimary).padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text(if (busy) "Working…" else primary, color = Color.Black) }
    }
}

/** First frame: 80% of the photo; screen-shaped when [aspect] is given. */
private fun startFrame(shown: Rect, aspect: Float?): Rect {
    var w = shown.width * 0.8f
    var h = shown.height * 0.8f
    if (aspect != null) {
        if (w / h > aspect) w = h * aspect else h = w / aspect
    }
    return Rect(Offset(shown.center.x - w / 2, shown.center.y - h / 2), Size(w, h))
}

/** Drag corner [i] by [d], inside [bounds], at least [min] big, keeping [aspect] if given. */
private fun resize(r: Rect, i: Int, d: Offset, bounds: Rect, min: Float, aspect: Float?): Rect {
    var left = r.left; var top = r.top; var right = r.right; var bottom = r.bottom
    when (i) {
        0 -> { left += d.x; top += d.y }
        1 -> { right += d.x; top += d.y }
        2 -> { left += d.x; bottom += d.y }
        else -> { right += d.x; bottom += d.y }
    }
    left = left.coerceIn(bounds.left, right - min); right = right.coerceIn(left + min, bounds.right)
    top = top.coerceIn(bounds.top, bottom - min); bottom = bottom.coerceIn(top + min, bounds.bottom)
    if (aspect != null) {
        // Keep the screen shape: height follows width, anchored at the opposite corner.
        val w = right - left
        var h = w / aspect
        if (i <= 1) { top = bottom - h; if (top < bounds.top) { top = bounds.top; h = bottom - top; val nw = h * aspect; if (i == 0) left = right - nw else right = left + nw } }
        else { bottom = top + h; if (bottom > bounds.bottom) { bottom = bounds.bottom; h = bottom - top; val nw = h * aspect; if (i == 2) left = right - nw else right = left + nw } }
    }
    return Rect(left, top, right, bottom)
}
