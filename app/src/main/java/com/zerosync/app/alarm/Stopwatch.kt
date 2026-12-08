package com.zerosync.app.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zerosync.app.R
import com.zerosync.app.ui.theme.ZsColors
import kotlinx.coroutines.delay

/**
 * Stopwatch: Start / Pause, Lap, Reset. Works from the clock time (saved), so it keeps counting
 * when you leave the screen or the app closes, with NO background service. While it runs or is
 * paused, a notification shows it (pops up once when started, stays in the bar and on the lock
 * screen) with Pause/Resume · Lap · Reset; Android itself ticks the time in the notification.
 */
object Stopwatch {
    private fun prefs(c: Context) = c.getSharedPreferences("stopwatch", Context.MODE_PRIVATE)

    /** Bumped on every change so the screen redraws. */
    var version by mutableIntStateOf(0)
        private set

    fun running(c: Context) = prefs(c).getLong("startedAt", 0L) > 0
    /** Time on the stopwatch now, in ms. */
    fun elapsed(c: Context): Long {
        val p = prefs(c)
        val startedAt = p.getLong("startedAt", 0L)
        return p.getLong("acc", 0L) + if (startedAt > 0) System.currentTimeMillis() - startedAt else 0L
    }
    fun laps(c: Context): List<Long> =
        prefs(c).getString("laps", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    fun startPause(c: Context) {
        val p = prefs(c)
        if (running(c)) p.edit().putLong("acc", elapsed(c)).putLong("startedAt", 0L).apply()
        else p.edit().putLong("startedAt", System.currentTimeMillis()).apply()
        changed(c, popUp = running(c) && laps(c).isEmpty() && p.getLong("acc", 0L) == 0L)
    }

    fun lap(c: Context) {
        if (!running(c)) return
        prefs(c).edit().putString("laps", (laps(c) + elapsed(c)).joinToString(",")).apply()
        changed(c)
    }

    fun reset(c: Context) {
        prefs(c).edit().clear().apply()
        changed(c)
    }

    private fun changed(c: Context, popUp: Boolean = false) {
        version++
        notify(c, popUp)
    }

    /** Show / update / remove the stopwatch notification. */
    fun notify(c: Context, popUp: Boolean = false) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val total = elapsed(c)
        if (!running(c) && total == 0L) { nm.cancel(ID); return }
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Stopwatch", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        fun action(act: String, code: Int) = PendingIntent.getBroadcast(
            c, code, Intent(c, StopwatchReceiver::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            c, 40, Intent(c, TimeActivity::class.java).putExtra(TimeActivity.EXTRA_TAB, TimeActivity.TAB_STOPWATCH)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val run = running(c)
        val laps = laps(c)
        val b = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (run) "Stopwatch" else "Stopwatch · paused ${format(total)}")
            .setContentText(if (laps.isEmpty()) "" else "Lap ${laps.size} · ${format(laps.last())}")
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(!popUp)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (run) "Pause" else "Resume", action(ACT_TOGGLE, 41)).build())
            .apply { if (run) addAction(Notification.Action.Builder(null, "Lap", action(ACT_LAP, 42)).build()) }
            .addAction(Notification.Action.Builder(null, "Reset", action(ACT_RESET, 43)).build())
        if (run) b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - total)
        runCatching { nm.notify(ID, b.build()) }
    }

    fun format(ms: Long, hundredths: Boolean = false): String {
        val s = ms / 1000
        val base = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
        return if (hundredths) base + ".%02d".format(ms % 1000 / 10) else base
    }

    const val ACT_TOGGLE = "sw.toggle"
    const val ACT_LAP = "sw.lap"
    const val ACT_RESET = "sw.reset"
    private const val CHANNEL = "stopwatch"
    private const val ID = 4101 // 4001 is the ringing alarm
}

/** Stopwatch + Timer notification buttons. Not exported. */
class StopwatchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Stopwatch.ACT_TOGGLE -> Stopwatch.startPause(context)
            Stopwatch.ACT_LAP -> Stopwatch.lap(context)
            Stopwatch.ACT_RESET -> Stopwatch.reset(context)
            Timer.ACT_TOGGLE -> Timer.pauseResume(context)
            Timer.ACT_ADD -> Timer.addMinute(context)
            Timer.ACT_CANCEL -> Timer.cancel(context)
        }
    }
}

@Composable
internal fun StopwatchTab() {
    val context = LocalContext.current
    val v = Stopwatch.version
    var now by androidx.compose.runtime.remember { mutableLongStateOf(Stopwatch.elapsed(context)) }
    val running = androidx.compose.runtime.remember(v) { Stopwatch.running(context) }
    val laps = androidx.compose.runtime.remember(v) { Stopwatch.laps(context) }
    // Redraw the numbers only while this screen is open and it's running.
    LaunchedEffect(v, running) {
        now = Stopwatch.elapsed(context)
        while (running) { now = Stopwatch.elapsed(context); delay(47) }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            Stopwatch.format(now, hundredths = true),
            color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Light,
            modifier = Modifier.padding(top = 48.dp, bottom = 32.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundKey(if (now == 0L && !running) "" else "Reset", enabled = now > 0 || running, filled = false) { Stopwatch.reset(context) }
            RoundKey(if (running) "Pause" else if (now > 0) "Resume" else "Start", enabled = true, filled = true) { Stopwatch.startPause(context) }
            RoundKey("Lap", enabled = running, filled = false) { Stopwatch.lap(context) }
        }
        LazyColumn(Modifier.fillMaxWidth().padding(top = 24.dp, start = 32.dp, end = 32.dp)) {
            items(laps.size) { j ->
                val i = laps.lastIndex - j // newest lap on top
                val split = laps[i] - (if (i > 0) laps[i - 1] else 0L)
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text("Lap ${i + 1}", color = ZsColors.Secondary, modifier = Modifier.weight(1f))
                    Text("+" + Stopwatch.format(split, true), color = ZsColors.Secondary, modifier = Modifier.padding(end = 20.dp))
                    Text(Stopwatch.format(laps[i], true), color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun RoundKey(label: String, enabled: Boolean, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(88.dp).clip(CircleShape)
            .background(if (filled) Color.White else Color.Black)
            .border(1.dp, ZsColors.Secondary, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (filled) Color.Black else if (enabled) Color.White else ZsColors.Secondary, style = MaterialTheme.typography.titleMedium)
    }
}
