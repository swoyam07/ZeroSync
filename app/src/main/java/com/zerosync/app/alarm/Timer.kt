package com.zerosync.app.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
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
 * Countdown timer. The end is scheduled with Android's alarm clock (same as alarms, nothing runs
 * meanwhile) and rings like an alarm (AlarmService). While running or paused a notification
 * shows the countdown (pops up once on start, stays in the bar + lock screen) with
 * Pause/Resume · +1 min · Cancel; Android ticks the countdown itself.
 */
object Timer {
    /** Id the ringing screens use for "this is the timer". */
    const val RING_ID = -900_000

    private fun prefs(c: Context) = c.getSharedPreferences("timer", Context.MODE_PRIVATE)

    var version by mutableIntStateOf(0)
        private set

    /** Clock time it ends (0 = not running). */
    fun endsAt(c: Context) = prefs(c).getLong("endsAt", 0L)
    /** Paused: time left (0 = not paused). */
    fun pausedLeft(c: Context) = prefs(c).getLong("left", 0L)
    fun running(c: Context) = endsAt(c) > 0
    fun active(c: Context) = running(c) || pausedLeft(c) > 0
    fun left(c: Context): Long = if (running(c)) (endsAt(c) - System.currentTimeMillis()).coerceAtLeast(0) else pausedLeft(c)
    /** Last time you set (shown again next time). */
    fun lastSet(c: Context) = prefs(c).getLong("last", 5 * 60_000L)

    fun start(c: Context, ms: Long) {
        if (ms <= 0) return
        prefs(c).edit().putLong("last", ms).apply()
        run(c, ms, popUp = true)
    }

    private fun run(c: Context, ms: Long, popUp: Boolean = false) {
        val end = System.currentTimeMillis() + ms
        prefs(c).edit().putLong("endsAt", end).putLong("left", 0L).apply()
        val am = c.getSystemService(AlarmManager::class.java)
        runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(end, openIntent(c)), ringIntent(c)) }
        changed(c, popUp)
    }

    fun pauseResume(c: Context) {
        if (running(c)) {
            val left = left(c)
            cancelAlarm(c)
            prefs(c).edit().putLong("endsAt", 0L).putLong("left", left.coerceAtLeast(1)).apply()
            changed(c)
        } else if (pausedLeft(c) > 0) run(c, pausedLeft(c))
    }

    fun addMinute(c: Context) {
        when {
            running(c) -> run(c, left(c) + 60_000L)
            pausedLeft(c) > 0 -> { prefs(c).edit().putLong("left", pausedLeft(c) + 60_000L).apply(); changed(c) }
        }
    }

    fun cancel(c: Context) {
        cancelAlarm(c)
        prefs(c).edit().putLong("endsAt", 0L).putLong("left", 0L).apply()
        changed(c)
    }

    /** It rang: clear the countdown (the ringing screen takes over). */
    fun rang(c: Context) {
        prefs(c).edit().putLong("endsAt", 0L).putLong("left", 0L).apply()
        changed(c)
    }

    /** "+1 min" on the ringing screen. */
    fun snooze(c: Context) = run(c, 60_000L, popUp = false)

    private fun cancelAlarm(c: Context) = c.getSystemService(AlarmManager::class.java).cancel(ringIntent(c))

    private fun ringIntent(c: Context) = PendingIntent.getForegroundService(
        c, 900, Intent(c, AlarmService::class.java).setAction(AlarmService.ACTION_RING).putExtra(AlarmService.EXTRA_TIMER, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openIntent(c: Context) = PendingIntent.getActivity(
        c, 50, Intent(c, TimeActivity::class.java).putExtra(TimeActivity.EXTRA_TAB, TimeActivity.TAB_TIMER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun changed(c: Context, popUp: Boolean = false) {
        version++
        notify(c, popUp)
    }

    fun notify(c: Context, popUp: Boolean = false) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!active(c)) { nm.cancel(ID); return }
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Timer", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        fun action(act: String, code: Int) = PendingIntent.getBroadcast(
            c, code, Intent(c, StopwatchReceiver::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE,
        )
        val run = running(c)
        val b = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (run) "Timer" else "Timer · paused, ${Stopwatch.format(pausedLeft(c))} left")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(!popUp)
            .setContentIntent(openIntent(c))
            .addAction(Notification.Action.Builder(null, if (run) "Pause" else "Resume", action(ACT_TOGGLE, 51)).build())
            .addAction(Notification.Action.Builder(null, "+1 min", action(ACT_ADD, 52)).build())
            .addAction(Notification.Action.Builder(null, "Cancel", action(ACT_CANCEL, 53)).build())
        if (run) b.setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true).setWhen(endsAt(c))
        runCatching { nm.notify(ID, b.build()) }
    }

    fun clearNotification(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID)

    const val ACT_TOGGLE = "timer.toggle"
    const val ACT_ADD = "timer.add"
    const val ACT_CANCEL = "timer.cancel"
    private const val CHANNEL = "timer"
    private const val ID = 4102
}

/** Timer tab: set H / M / S (tap ▲ ▼ or a quick choice), Start; then Pause · +1 min · Cancel. */
@Composable
internal fun TimerTab() {
    val context = LocalContext.current
    val v = Timer.version
    val active = remember(v) { Timer.active(context) }
    val running = remember(v) { Timer.running(context) }
    var left by remember { mutableLongStateOf(Timer.left(context)) }
    var set by remember { mutableLongStateOf(Timer.lastSet(context)) }
    LaunchedEffect(v, running) {
        left = Timer.left(context)
        while (running) { left = Timer.left(context); delay(200) }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (active) {
            Text(Stopwatch.format(left + 999), color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(top = 64.dp, bottom = 40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Key("Cancel", filled = false) { Timer.cancel(context) }
                Key(if (running) "Pause" else "Resume", filled = true) { Timer.pauseResume(context) }
                Key("+1 min", filled = false) { Timer.addMinute(context) }
            }
            return@Column
        }
        val h = (set / 3_600_000).toInt()
        val m = (set / 60_000 % 60).toInt()
        val s = (set / 1000 % 60).toInt()
        Row(Modifier.padding(top = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Spin("%02d".format(h), "h", { set += 3_600_000 }, { if (h > 0) set -= 3_600_000 })
            Text(":", color = Color.White, fontSize = 48.sp, modifier = Modifier.padding(horizontal = 6.dp))
            Spin("%02d".format(m), "min", { set = if (m == 59) set - 59 * 60_000L else set + 60_000 }, { set = if (m == 0) set + 59 * 60_000L else set - 60_000 })
            Text(":", color = Color.White, fontSize = 48.sp, modifier = Modifier.padding(horizontal = 6.dp))
            Spin("%02d".format(s), "sec", { set = if (s >= 55) set - 55_000L else set + 5_000 }, { set = if (s < 5) set + 55_000L else set - 5_000 })
        }
        // Quick choices.
        Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 3, 5, 10, 15, 30).forEach { min ->
                Text(
                    "$min m", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, ZsColors.Secondary, RoundedCornerShape(50))
                        .clickable { set = min * 60_000L }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.padding(top = 40.dp)) { Key("Start", filled = true, enabled = set > 0) { Timer.start(context, set) } }
    }
}

@Composable
private fun Spin(value: String, unit: String, up: () -> Unit, down: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("▲", color = Color.White, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).clickable(onClick = up).padding(12.dp))
        Text(value, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Light)
        Text(unit, color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall)
        Text("▼", color = Color.White, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).clickable(onClick = down).padding(12.dp))
    }
}

@Composable
private fun Key(label: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(88.dp).clip(CircleShape)
            .background(if (filled) Color.White else Color.Black)
            .border(1.dp, ZsColors.Secondary, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (filled) Color.Black else Color.White, style = MaterialTheme.typography.titleMedium) }
}
