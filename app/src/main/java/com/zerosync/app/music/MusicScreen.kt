package com.zerosync.app.music

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.atan2
import kotlin.math.cos
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerInputScope
import kotlin.math.sin
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import com.zerosync.app.gallery.Thumbnail
import com.zerosync.app.ui.ZsIcons
import com.zerosync.app.ui.theme.ZsColors

// Room at the bottom so the wheels sit above the floating nav bar.
private val NavBarClearance = 104.dp

@Composable
fun MusicScreen(vm: MusicViewModel) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasAudioAccess(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        granted = hasAudioAccess(context)
        if (granted) vm.load()
    }

    // Re-check on every return: new songs, access changed, volume changed with side keys.
    LifecycleResumeEffect(Unit) {
        granted = hasAudioAccess(context)
        if (granted) vm.load()
        vm.refreshVolume()
        onPauseOrDispose { }
    }

    when {
        !granted -> PermissionPrompt { permissionLauncher.launch(musicPermissions()) }
        vm.folders.isEmpty() -> CenterMessage(if (vm.loading) "Loading…" else "No music found")
        else -> Player(vm)
    }
}

@Composable
private fun Player(vm: MusicViewModel) {
    val songs = vm.songs
    val shown = vm.shownIndex.coerceIn(0, songs.lastIndex)
    val song = songs[shown]

    // Opening animation (user-approved): the time ring and numbers count up from 0:00 to the
    // real spot in ~1.2 s, easing out. Display only: the music itself is never moved or delayed.
    val intro = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        intro.animateTo(1f, androidx.compose.animation.core.tween(1200, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }

    // Folder picker (hold, drag down). The list is turned so the current folder sits in the
    // middle (same number of folders above and below). picked = highlighted row, null = closed.
    var order by remember { mutableStateOf(emptyList<MusicFolder>()) }
    var picked by remember { mutableStateOf<Int?>(null) }
    // Sleep timer picker (volume button: hold, drag left). Index into SleepChoices, null = closed.
    var timerPick by remember { mutableStateOf<Int?>(null) }
    var timerStart by remember { mutableStateOf(0) }
    val folders = vm.folders

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp, bottom = NavBarClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Small top row: Search songs (left) · Equalizer (right).
        var searching by remember { mutableStateOf(false) }
        var eqOpen by remember { mutableStateOf(false) }
        // Zero height: the buttons float in the corners and push nothing down.
        Row(Modifier.fillMaxWidth().height(0.dp).wrapContentHeight(Alignment.Top, unbounded = true).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = { searching = true }) { Icon(ZsIcons.Search, contentDescription = "Search songs", tint = Color.White) }
            if (vm.eq.available) IconButton(onClick = { eqOpen = true }) { Icon(ZsIcons.Lines, contentDescription = "Equalizer", tint = Color.White) }
        }
        if (searching) SongSearch(vm, onClose = { searching = false })
        if (eqOpen) EqDialog(vm.eq, onClose = { eqOpen = false })

        // Big round cover with the time bar wrapped around it as a ring of bars (sound wave).
        // Tapping the cover pauses / resumes the song you HEAR, even while another song or folder
        // is shown (browsing). The play button is what starts a picked song.
        Box(Modifier.fillMaxWidth(0.86f).aspectRatio(1f), contentAlignment = Alignment.Center) {
            // Ring first, cover on top, so taps on the cover reach the cover.
            WaveformRing(vm, seed = song.id, Modifier.fillMaxSize(), intro = intro.value)
            Cover(song, Modifier.fillMaxSize(0.74f).clickable(onClick = vm::pauseResumeCurrent))
        }

        // Numbers under the cover: elapsed | total.
        Text(
            "${formatTime(((vm.scrubMs ?: vm.positionMs) * intro.value).toLong())}  |  ${formatTime(vm.durationMs)}",
            style = MaterialTheme.typography.labelMedium,
            color = ZsColors.OnSurface.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = 10.dp),
        )

        Text(
            song.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp),
        )
        Text(
            song.artist,
            style = MaterialTheme.typography.bodyMedium,
            color = ZsColors.OnSurface.copy(alpha = 0.6f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        )

        // Shuffle · Previous · Play/Pause · Next · Loop
        Row(
            Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = vm::toggleShuffle, modifier = Modifier.size(48.dp)) {
                Icon(
                    ZsIcons.Shuffle,
                    contentDescription = if (vm.shuffle) "Shuffle on" else "Shuffle off",
                    // Lilac = on, dim = off.
                    tint = if (vm.shuffle) ZsColors.Primary else Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(26.dp),
                )
            }
            IconButton(onClick = vm::previous, modifier = Modifier.size(56.dp)) {
                Icon(ZsIcons.SkipPrevious, contentDescription = "Previous song", tint = Color.White, modifier = Modifier.size(32.dp))
            }
            Box(
                Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(ZsColors.Primary)
                    .clickable(onClick = vm::playPause),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (vm.isPlaying && !vm.startPending) ZsIcons.Pause else ZsIcons.Play,
                    contentDescription = if (vm.isPlaying && !vm.startPending) "Pause" else "Play",
                    tint = Color.Black,
                    modifier = Modifier.size(34.dp),
                )
            }
            IconButton(onClick = vm::next, modifier = Modifier.size(56.dp)) {
                Icon(ZsIcons.SkipNext, contentDescription = "Next song", tint = Color.White, modifier = Modifier.size(32.dp))
            }
            IconButton(onClick = vm::toggleRepeatOne, modifier = Modifier.size(48.dp)) {
                Icon(
                    ZsIcons.RepeatOne,
                    contentDescription = if (vm.repeatOne) "Loop song on" else "Loop song off",
                    // Lilac = on, dim = off.
                    tint = if (vm.repeatOne) ZsColors.Primary else Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        Spacer(Modifier.weight(1f))

        // Two dials: volume (left, raised) and song (right, lower) for thumb reach.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            val wheel = min(maxWidth * 0.42f, 170.dp)
            Box(Modifier.fillMaxWidth().height(wheel * 1.35f)) {
                Column(Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Hold, drag right, then move up/down = volume. Left does nothing yet.
                    VolumeButton(
                        description = "Volume button: hold, drag right, then move up for louder or down for quieter",
                        volume = vm.volume,
                        maxVolume = vm.maxVolume,
                        onVolumeStep = vm::turnVolumeWheel,
                        // Left + move up/down: pick a sleep timer; applied on lift.
                        onLeftStart = {
                            timerPick = SleepChoices.indexOf(vm.sleepMinutes).coerceAtLeast(0)
                            timerStart = timerPick!!
                        },
                        onLeftMove = { steps -> timerPick = (timerStart + steps).coerceIn(0, SleepChoices.lastIndex) },
                        onLeftRelease = {
                            timerPick?.let { if (SleepChoices[it] != vm.sleepMinutes) vm.setSleepTimer(SleepChoices[it]) }
                            timerPick = null
                        },
                        size = min(wheel * 0.45f, 72.dp),
                    )
                }
                Column(
                    Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Hold, then: up + circle = pick a song; down + move = pick a folder.
                    // Left / right do nothing yet.
                    JoystickButton(
                        description = "Song button: hold, drag up and circle to pick a song, or drag down to pick a folder",
                        onUpTick = vm::turnSongWheel,
                        onUpRelease = vm::releaseSongWheel,
                        onDownStart = {
                            val current = folders.indexOfFirst { it.id == vm.selectedFolderId }.coerceAtLeast(0)
                            val middle = folders.size / 2
                            order = List(folders.size) { i -> folders[Math.floorMod(current - middle + i, folders.size)] }
                            picked = middle
                        },
                        onDownMove = { steps ->
                            // The folder changes right away while moving, like the song dial.
                            val i = (folders.size / 2 + steps).coerceIn(0, order.lastIndex)
                            picked = i
                            order.getOrNull(i)?.let { if (it.id != vm.selectedFolderId) vm.selectFolder(it.id, autoPlay = false) }
                        },
                        // Right + circle: pick a song without playing it; the play button starts it.
                        onRightTick = vm::turnSongWheel,
                        // No autoplay after a folder change; the user presses play.
                        onDownRelease = { picked = null },
                        // Left + move up/down: scrub the time; music keeps playing, jumps on lift.
                        onLeftStart = vm::startScrub,
                        onLeftMove = vm::moveScrub,
                        onLeftRelease = vm::endScrub,
                        size = min(wheel * 0.45f, 72.dp),
                    )
                }
            }
        }
    }
    picked?.let { FolderPicker(order.map { it.name }, it) }
    timerPick?.let { FolderPicker(SleepChoices.map(::sleepLabel), it) }
    }
}

/** Folder boxes shown while holding the button and dragging down. Highlighted = picked on lift. */
/** Search every song by title or artist; tap = play it (its folder becomes the current one). */
@Composable
private fun SongSearch(vm: MusicViewModel, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val all = remember(vm.folders) { vm.folders.flatMap { f -> f.songs.map { f to it } } }
    val results = remember(query, all) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) emptyList() else all.filter { (_, s) -> s.title.lowercase().contains(q) || s.artist.lowercase().contains(q) }.take(200)
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().padding(top = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(ZsIcons.Back, contentDescription = "Back", tint = Color.White) }
                Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(ZsColors.Surface).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    if (query.isEmpty()) Text("Song or artist", color = ZsColors.Secondary)
                    androidx.compose.foundation.text.BasicTextField(
                        query, { query = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(results.size) { i ->
                    val (folder, s) = results[i]
                    Column(Modifier.fillMaxWidth().clickable { vm.playSong(folder, s); onClose() }.padding(horizontal = 24.dp, vertical = 10.dp)) {
                        Text(s.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${s.artist} · ${folder.name}", color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** EQ preset + bass boost for the output in use now (speaker / wired / Bluetooth). */
@Composable
private fun EqDialog(eq: MusicEq, onClose: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        containerColor = ZsColors.Surface,
        title = { Text("Equalizer · ${eq.output.label}", color = Color.White) },
        text = {
            Column {
                Text("Sound", color = ZsColors.Secondary, style = MaterialTheme.typography.labelMedium)
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EqPreset.entries.forEach { p -> EqChip(p.label, eq.preset == p, Modifier.weight(1f)) { eq.choose(p) } }
                }
                Text("Bass boost", color = ZsColors.Secondary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BassLevel.entries.forEach { b -> EqChip(b.label, eq.bassLevel == b, Modifier.weight(1f)) { eq.chooseBass(b) } }
                }
                Text("Saved for ${eq.output.label.lowercase()}; switches by itself when you plug in or connect.", color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onClose) { Text("Done", color = Color.White) } },
    )
}

@Composable
private fun EqChip(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(if (on) Color.White else Color.Black)
            .border(1.dp, ZsColors.Secondary, RoundedCornerShape(50)).clickable(onClick = onClick).padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (on) Color.Black else Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
}

/** Sleep timer choices in minutes; null = off. */
private val SleepChoices = listOf(null, 30, 60, 120, 300)

private fun sleepLabel(minutes: Int?) = when {
    minutes == null -> "Timer off"
    minutes < 60 -> "$minutes minutes"
    minutes == 60 -> "1 hour"
    else -> "${minutes / 60} hours"
}

@Composable
private fun FolderPicker(names: List<String>, highlighted: Int) {
    // One tall capsule (like the iOS brightness slider when held), split into equal sections
    // with thin lines; the highlighted section is filled white with black text.
    // Same logic as before: moving the finger up/down changes the highlighted section.
    val shape = RoundedCornerShape(36.dp)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.62f)
                .clip(shape)
                .background(ZsColors.Surface)
                .border(1.dp, Color.White.copy(alpha = 0.15f), shape),
        ) {
            names.forEachIndexed { i, name ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Color.Black)) // partition line
                val active = i == highlighted
                Box(
                    Modifier.fillMaxWidth().height(56.dp).background(if (active) Color.White else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name,
                        color = if (active) Color.Black else Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

/** Seek bar with current time and total time. Drag to jump within the song. */
/**
 * Time bar drawn as bars pointing outward all around the cover (like a sound wave).
 * Starts at the top, goes clockwise. Played part = lilac, rest = dim.
 * Bar heights are made up from the song id, so each song has its own fixed pattern.
 * Tap or drag along the ring to jump; the song jumps when the finger lifts.
 */
@Composable
private fun WaveformRing(vm: MusicViewModel, seed: Long, modifier: Modifier, intro: Float = 1f) {
    // Move the bar about twice a second, only while playing and the app is on screen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm.isPlaying) {
        if (!vm.isPlaying) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refreshPosition()
                delay(500)
            }
        }
    }
    var dragMs by remember { mutableStateOf<Float?>(null) }
    val duration = vm.durationMs.coerceAtLeast(1L).toFloat()
    // While the opening animation runs, show a growing share of the real position.
    val shownMs = dragMs ?: ((vm.scrubMs ?: vm.positionMs).toFloat() * intro).coerceAtMost(duration)
    val heights = remember(seed) { val rnd = java.util.Random(seed); List(90) { 0.25f + rnd.nextFloat() * 0.75f } }
    // Latest values for the touch handlers (they are set up once).
    val currentDuration by rememberUpdatedState(duration)
    val currentEnabled by rememberUpdatedState(vm.durationMs > 0)
    val currentSeek by rememberUpdatedState<(Long) -> Unit>(vm::seekTo)

    // Only touches on the ring count (not on the cover in the middle).
    fun PointerInputScope.onRing(p: Offset) = (p - Offset(size.width / 2f, size.height / 2f)).getDistance() > size.width * 0.37f
    // Angle from the top, clockwise, as a share of the song.
    fun PointerInputScope.msAt(p: Offset): Float {
        val deg = Math.toDegrees(atan2((p.x - size.width / 2f).toDouble(), -(p.y - size.height / 2f).toDouble()))
        return (((deg + 360) % 360) / 360f).toFloat() * currentDuration
    }

    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { if (currentEnabled && onRing(it)) currentSeek(msAt(it).toLong()) }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!currentEnabled || !onRing(down.position)) return@awaitEachGesture
                    while (true) {
                        val change = awaitPointerEvent().changes.first()
                        if (!change.pressed) break
                        if (change.position != down.position) {
                            change.consume()
                            dragMs = msAt(change.position)
                        }
                    }
                    dragMs?.let { currentSeek(it.toLong()) }
                    dragMs = null
                }
            },
    ) {
        val n = heights.size
        val inner = size.minDimension * 0.39f // just outside the cover
        val maxLen = size.minDimension * 0.10f
        val w = 2.5.dp.toPx()
        val played = shownMs / duration
        heights.forEachIndexed { i, h ->
            val a = Math.toRadians(i * 360.0 / n - 90.0)
            val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
            val color = if ((i + 0.5f) / n <= played) ZsColors.Primary else Color.White.copy(alpha = 0.2f)
            drawLine(color, center + dir * inner, center + dir * (inner + maxLen * h), w, StrokeCap.Round)
        }
    }
}

/** 83000 ms -> "1:23". */
private fun formatTime(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

/** Album cover, or a music-note placeholder when the song has none. */
@Composable
private fun Cover(song: Song, modifier: Modifier, dim: Boolean = false) {
    val shape = CircleShape
    Box(
        modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(Brush.linearGradient(listOf(ZsColors.PrimaryContainer, Color(0xFF1A1A1A))))
            .border(1.dp, ZsColors.Primary.copy(alpha = if (dim) 0.3f else 0.7f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(ZsIcons.Music, contentDescription = null, tint = ZsColors.Tertiary.copy(alpha = 0.6f), modifier = Modifier.fillMaxSize(0.35f))
        Thumbnail(song.uri, Modifier.fillMaxSize(), sizePx = if (dim) 256 else 640, placeholder = Color.Transparent)
        if (dim) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
    }
}

@Composable
private fun WheelLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = ZsColors.OnSurface.copy(alpha = 0.7f),
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun PermissionPrompt(onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "ZeroSync needs access to your music to play it.\n" +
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

private fun musicPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasAudioAccess(context: Context): Boolean {
    val read = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    return ContextCompat.checkSelfPermission(context, read) == PackageManager.PERMISSION_GRANTED
}
