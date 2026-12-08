package com.zerosync.app.gallery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.zerosync.app.ui.PillSwitch
import com.zerosync.app.ui.ZsIcons
import com.zerosync.app.ui.theme.ZsColors
import kotlin.math.abs

// Leaves room so the last grid row isn't hidden behind the floating nav bar.
private val NavBarClearance = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp)

@Composable
fun GalleryScreen(vm: GalleryViewModel) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasVideoAccess(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        granted = hasVideoAccess(context)
        if (granted) vm.load()
    }

    // Re-check on every return to the app: new videos, or access changed in Settings.
    LifecycleResumeEffect(Unit) {
        granted = hasVideoAccess(context)
        if (granted) vm.load()
        onPauseOrDispose { }
    }

    if (!granted) {
        PermissionPrompt { permissionLauncher.launch(videoPermissions()) }
        return
    }
    // Had video access from before photos were supported: ask for photos when they're wanted.
    androidx.compose.runtime.LaunchedEffect(vm.filter) {
        if (vm.filter != MediaFilter.Videos && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED
        ) permissionLauncher.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
    }

    // Swipe sideways anywhere on Gallery: left = Folders, right = Shuffle.
    // Vertical swipes still go to the video feed / lists.
    val swipeThreshold = with(LocalDensity.current) { 64.dp.toPx() }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            var dragX = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragX = 0f },
                onDragEnd = { if (abs(dragX) > swipeThreshold) vm.swipeMode(if (dragX > 0) 1 else -1) },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    dragX += amount
                },
            )
        },
    ) {
        when (vm.mode) {
            GalleryMode.Shuffle -> ShuffleMode(vm)
            GalleryMode.Folders -> FoldersMode(vm)
        }
    }
}

/** Shuffle: opens straight into a random video; swipe for more (random order). */
@Composable
private fun ShuffleMode(vm: GalleryViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    if (vm.shuffleFeed.isEmpty()) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                ModeSwitch(vm, Modifier.align(Alignment.CenterHorizontally).padding(top = ModeSwitchTop, bottom = 8.dp))
                // Always visible (above the message, which fills the rest), so an empty filter can be changed back.
                FilterButton(vm, Modifier.align(Alignment.CenterHorizontally))
                CenterMessage(if (vm.loading) "Loading…" else "Nothing found (${vm.filter.label.lowercase()})")
            }
            // Same right-side rail as in the feed, so the videos/photos bead is where the user expects it.
            FeedToggles(
                autoScroll = vm.autoScroll,
                inOrder = vm.inOrder,
                onToggleAutoScroll = vm::toggleAutoScroll,
                onToggleOrder = vm::toggleOrder,
                filter = vm.filter,
                onCycleFilter = vm::cycleFilter,
                modifier = Modifier
                    .align(androidx.compose.ui.BiasAlignment(horizontalBias = 1f, verticalBias = 0.3f))
                    .padding(end = 16.dp),
            )
        }
        return
    }
    // key: rebuild the feed (back to its first page) when the play order is toggled.
    key(vm.feedVersion) {
        VideoFeed(
            items = vm.shuffleFeed,
            startIndex = 0,
            autoScroll = vm.autoScroll,
            onToggleAutoScroll = vm::toggleAutoScroll,
            inOrder = vm.inOrder,
            onToggleOrder = vm::toggleOrder,
            onPageSettled = vm::onShufflePage,
            onClose = null,
            onNearEnd = vm::extendShuffleFeed,
            topCenter = { ModeSwitch(vm) },
            filter = vm.filter,
            onCycleFilter = vm::cycleFilter,
            playStarted = vm.playStarted,
            onStartPlaying = vm::startPlaying,
            rotated = vm.rotated,
            onToggleRotate = vm::toggleRotate,
            onDelete = { item -> vm.delete(item) { ok -> if (!ok) android.widget.Toast.makeText(context, "Couldn't delete", android.widget.Toast.LENGTH_SHORT).show() } },
        )
    }
}

/** Folders: folders → videos in that folder → vertical feed. */
@Composable
private fun FoldersMode(vm: GalleryViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    vm.feed?.let { feed ->
        BackHandler { vm.closeFeed() }
        key(vm.feedVersion) {
            VideoFeed(
                items = feed.items,
                startIndex = feed.startIndex,
                autoScroll = vm.autoScroll,
                onToggleAutoScroll = vm::toggleAutoScroll,
                inOrder = vm.inOrder,
                onToggleOrder = vm::toggleOrder,
                onPageSettled = vm::onFeedPage,
                onClose = vm::closeFeed,
                filter = vm.folderFilter, // the folder's own filter (opens on Both)
                onCycleFilter = vm::cycleFolderFilter,
                playStarted = vm.playStarted,
                onStartPlaying = vm::startPlaying,
                rotated = vm.rotated,
                onToggleRotate = vm::toggleRotate,
                onDelete = { item -> vm.delete(item) { ok -> if (!ok) android.widget.Toast.makeText(context, "Couldn't delete", android.widget.Toast.LENGTH_SHORT).show() } },
            )
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        ModeSwitch(vm, Modifier.align(Alignment.CenterHorizontally).padding(top = ModeSwitchTop, bottom = 8.dp))

        val folder = vm.currentFolder
        when {
            folder != null -> {
                BackHandler { vm.closeFolder() }
                FolderHeader(folder.name, onBack = vm::closeFolder)
                FolderGrid(folder.videos) { vm.openVideo(it, folder.videos) }
            }
            vm.loading && vm.folders.isEmpty() -> CenterMessage("Loading…")
            vm.folders.isEmpty() -> CenterMessage("No folders with videos or photos found")
            else -> FolderList(vm.folders, onOpen = vm::openFolder)
        }
    }
}

@Composable
private fun ModeSwitch(vm: GalleryViewModel, modifier: Modifier = Modifier) {
    PillSwitch(
        options = GalleryMode.entries,
        selected = vm.mode,
        label = { it.name },
        onSelect = vm::selectMode,
        modifier = modifier,
    )
}

/** Text pill: "Videos only" / "Photos only" / "Videos and photos". Tap = next choice. */
@Composable
private fun FilterButton(vm: GalleryViewModel, modifier: Modifier = Modifier) {
    Text(
        vm.filter.label,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        modifier = modifier.clip(RoundedCornerShape(50)).background(ZsColors.Surface)
            .clickable(onClick = vm::cycleFilter).padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

/**
 * A folder's overview, laid out like Files → Images/Videos: 3 squares per row, month headings,
 * oldest at the top and newest in the bottom-right corner; opens scrolled to the bottom.
 * Only still thumbnails (nothing plays here). Tap = play from that item.
 */
@Composable
private fun FolderGrid(items: List<MediaItem>, onClick: (MediaItem) -> Unit) {
    val fmt = remember { java.text.SimpleDateFormat("yyyy MMM", java.util.Locale.getDefault()) }
    val months = remember(items) {
        val cal = java.util.Calendar.getInstance()
        items.sortedBy { it.dateAdded }
            .groupBy { cal.timeInMillis = it.dateAdded * 1000; cal.get(java.util.Calendar.YEAR) * 12 + cal.get(java.util.Calendar.MONTH) }
            .toSortedMap()
            .map { (_, list) -> fmt.format(java.util.Date(list.first().dateAdded * 1000)) to list }
    }
    val pads = months.map { (3 - it.second.size % 3) % 3 } // empty cells so the top row is the short one
    val total = items.size + months.size + pads.sum()
    val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState(initialFirstVisibleItemIndex = (total - 1).coerceAtLeast(0))
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = state,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
        modifier = Modifier.fillMaxSize(),
    ) {
        months.forEachIndexed { m, (title, list) ->
            item(key = "m:$title", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp, start = 4.dp))
            }
            repeat(pads[m]) { i -> item(key = "pad:$title:$i") { Box(Modifier.aspectRatio(1f)) } }
            items(list, key = { it.uri.toString() }) { item ->
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).clickable { onClick(item) }) {
                    Thumbnail(item.uri, Modifier.fillMaxSize(), sizePx = 360)
                    if (item.isVideo) Icon(ZsIcons.Play, contentDescription = "Video", tint = Color.White,
                        modifier = Modifier.align(Alignment.Center).size(18.dp))
                }
            }
        }
    }
}

/** Two folders per row: big square cover, name below. */
@Composable
private fun FolderList(folders: List<VideoFolder>, onOpen: (VideoFolder) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        // Wide side margins keep the covers away from the screen edges and a bit smaller.
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 4.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(folders, key = { it.bucketId }) { folder ->
            Column(Modifier.clickable { onOpen(folder) }) {
                Thumbnail(
                    folder.videos.first().uri,
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                    sizePx = 512,
                )
                Text(
                    folder.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = ZsColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderHeader(name: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(ZsIcons.Back, contentDescription = "Back to folders", tint = ZsColors.Primary)
        }
        Icon(ZsIcons.Folder, contentDescription = null, tint = ZsColors.Secondary)
        Text(
            name,
            style = MaterialTheme.typography.titleMedium,
            color = ZsColors.OnSurface,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun PermissionPrompt(onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "ZeroSync needs access to your videos and photos to show them.\n" +
                "Nothing leaves your phone: this app has no internet access.",
            color = ZsColors.OnSurface,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onRequest,
            colors = ButtonDefaults.buttonColors(containerColor = ZsColors.PrimaryContainer),
            modifier = Modifier.padding(top = 24.dp),
        ) {
            Text("Allow access", color = ZsColors.Tertiary)
        }
    }
}

@Composable
private fun CenterMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = ZsColors.OnSurface.copy(alpha = 0.6f))
    }
}

private fun videoPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** Full or partial ("selected videos only") access both count. */
private fun hasVideoAccess(context: Context): Boolean =
    videoPermissions().any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
