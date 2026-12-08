package com.zerosync.app.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import com.zerosync.app.ui.ZsIcons
import com.zerosync.app.ui.theme.ZsColors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp

/** Finger travel (up/down) from silent to max volume. One step = this / maxVolume. */
private val VOLUME_TRAVEL = 120.dp

/** Half of the arc's sweep, in degrees (the arc runs from -ARC_HALF to +ARC_HALF). */
private const val ARC_HALF = 60f

private enum class VolMode { Idle, Menu, Volume, Timer }

/** Finger travel (up/down) that moves the timer choice by one. */
private val TIMER_STEP = 22.dp // same quick step as the folder picker (was 48)

/**
 * Small round button with no icon (left side). A tap does nothing.
 * 1. Hold still (long-press): a menu opens with 2 halves, top and bottom.
 * 2. Still holding, drag into a half:
 *    - Up: a curved bar appears on the right (shows the volume). Move the finger up for
 *      louder, down for quieter: about [VOLUME_TRAVEL] covers the full range; each step = [onVolumeStep] (+1 / -1) + vibration.
 *    - Down: sleep timer choices. [onLeftStart] once, then [onLeftMove] with how many
 *      steps the finger moved (each [TIMER_STEP]; down = positive). Lift = [onLeftRelease].
 * 3. Lift your finger: everything closes.
 */
@Composable
fun VolumeButton(
    description: String,
    volume: Int,
    maxVolume: Int,
    onVolumeStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    onLeftStart: () -> Unit = {},
    onLeftMove: (Int) -> Unit = {},
    onLeftRelease: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    val currentOnVolumeStep by rememberUpdatedState(onVolumeStep)
    val currentOnLeftStart by rememberUpdatedState(onLeftStart)
    val currentOnLeftMove by rememberUpdatedState(onLeftMove)
    val currentOnLeftRelease by rememberUpdatedState(onLeftRelease)
    val currentMax by rememberUpdatedState(maxVolume)
    var mode by remember { mutableStateOf(VolMode.Idle) }
    var volShift by remember { mutableFloatStateOf(0f) } // volume drag: finger travel in px (down = +)
    val pop = rememberMenuPop(mode == VolMode.Menu)
    // Same order as TwoParts: up = volume, down = sleep timer.
    val menuIcons = listOf(rememberVectorPainter(ZsIcons.Volume), rememberVectorPainter(ZsIcons.Clock))
    val texts = rememberTextMeasurer()

    Canvas(
        modifier
            .size(size)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val innerRadius = this.size.width / 2f // finger must leave the button to pick a half

                awaitEachGesture {
                    val down = awaitFirstDown()
                    // Hold: the menu opens only after the finger stays still for [HOLD_MILLIS].
                    // A tap, or moving before that, does nothing.
                    val held = withTimeoutOrNull(HOLD_MILLIS) {
                        while (true) {
                            val change = awaitPointerEvent().changes.first()
                            if (!change.pressed) return@withTimeoutOrNull false
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull false
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    } == null // timed out = finger held still long enough
                    if (!held) return@awaitEachGesture

                    mode = VolMode.Menu
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    var startY = 0f
                    var steps = 0

                    while (true) {
                        val change = awaitPointerEvent().changes.first()
                        if (!change.pressed) break
                        change.consume()
                        val p = change.position
                        val d = p - center
                        when (mode) {
                            VolMode.Menu -> {
                                if (abs(d.y) < innerRadius) continue
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (d.y < 0) { // up = volume
                                    mode = VolMode.Volume
                                    startY = p.y
                                    volShift = 0f
                                    steps = 0
                                } else {
                                    mode = VolMode.Timer
                                    startY = p.y
                                    steps = 0
                                    currentOnLeftStart()
                                }
                            }
                            VolMode.Volume -> {
                                volShift = p.y - startY // ruler slides with the finger
                                // Up = louder, so flip the sign of the downward travel.
                                val now = ((startY - p.y) / (VOLUME_TRAVEL.toPx() / currentMax.coerceAtLeast(1))).toInt()
                                while (steps < now) { steps++; currentOnVolumeStep(1); haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                                while (steps > now) { steps--; currentOnVolumeStep(-1); haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                            }
                            VolMode.Timer -> {
                                val now = ((p.y - startY) / TIMER_STEP.toPx()).toInt()
                                if (now != steps) {
                                    steps = now
                                    currentOnLeftMove(now)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            VolMode.Idle -> Unit
                        }
                    }
                    if (mode == VolMode.Timer) currentOnLeftRelease()
                    mode = VolMode.Idle
                }
            },
    ) {
        val radius = this.size.minDimension / 2f
        val outline = Brush.verticalGradient(listOf(ZsColors.Primary, ZsColors.Secondary))
        val line = Color.White.copy(alpha = 0.35f)
        // Menu and arc are drawn bigger than the button (no clip, so they spill outside).
        val bigRadius = radius * 2.6f

        when (mode) {
            VolMode.Menu -> {
                drawHoldMenu(radius, TwoParts, menuIcons, pop)
            }
            VolMode.Volume -> {
                // Tick ruler in place of the button (same as the time scrub), plus a curved
                // bar on its right that shows the volume level.
                drawTickRuler(radius, volShift)
                val arcRadius = radius * 2.2f
                val box = Size(arcRadius * 2, arcRadius * 2)
                val topLeft = center - Offset(arcRadius, arcRadius)
                val band = 14.dp.toPx()
                // Empty track, bottom (+60°) up to top (-60°).
                drawArc(Color.White.copy(alpha = 0.15f), -ARC_HALF, ARC_HALF * 2, false, topLeft, box, style = Stroke(band, cap = StrokeCap.Round))
                // Filled part grows from the bottom with the volume.
                val level = if (maxVolume > 0) volume.toFloat() / maxVolume else 0f
                if (level > 0f) {
                    drawArc(ZsColors.Primary, ARC_HALF, -ARC_HALF * 2 * level, false, topLeft, box, style = Stroke(band, cap = StrokeCap.Round))
                }
                drawVolumeScale(texts, arcRadius, band, level)
            }
            // Timer: the choices are drawn by the screen; the button stays plain.
            VolMode.Idle, VolMode.Timer -> {
                drawCircle(Brush.radialGradient(listOf(Color(0xFF1A1A1A), Color.Black)), radius)
                drawCircle(outline, radius - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                // Hint: up = volume, down = sleep timer.
                if (mode == VolMode.Idle) drawMenuHints(radius, TwoParts, menuIcons)
            }
        }
    }
}

/**
 * Thermometer-style numbering on the volume arc: small ticks every 2 %, long ticks with the
 * number every 10 % on the outside, and a thin line from the current level across to a big
 * "NN %" readout on the left.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVolumeScale(
    texts: TextMeasurer, arcRadius: Float, band: Float, level: Float,
) {
    fun at(l: Float, r: Float): Offset {
        val a = Math.toRadians((ARC_HALF - 2 * ARC_HALF * l).toDouble())
        return center + Offset((r * cos(a)).toFloat(), (r * sin(a)).toFloat())
    }
    val outer = arcRadius + band / 2 + 4.dp.toPx()
    val small = TextStyle(color = ZsColors.Secondary, fontSize = 10.sp)
    for (i in 0..50) {
        val l = i / 50f
        val major = i % 5 == 0
        val len = if (major) 10.dp.toPx() else 5.dp.toPx()
        val passed = l <= level
        drawLine(
            if (passed) Color.White else Color.White.copy(alpha = 0.35f),
            at(l, outer), at(l, outer + len), strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx(),
        )
        if (major) {
            val t = texts.measure("${i * 2}", small)
            val c = at(l, outer + len + 12.dp.toPx())
            drawText(t, topLeft = c - Offset(t.size.width / 2f, t.size.height / 2f))
        }
    }
    // Level line + big readout (number left of the button, like a thermometer reading).
    val p = at(level, arcRadius)
    val left = center.x - arcRadius * 0.95f
    drawLine(Color.White, Offset(left, p.y), p, strokeWidth = 1.dp.toPx())
    val big = texts.measure("${(level * 100).roundToInt()}", TextStyle(color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Light))
    val unit = texts.measure("%", TextStyle(color = ZsColors.Secondary, fontSize = 14.sp))
    val y = p.y - big.size.height - 2.dp.toPx()
    drawText(big, topLeft = Offset(left, y))
    drawText(unit, topLeft = Offset(left + big.size.width + 4.dp.toPx(), p.y - unit.size.height - 8.dp.toPx()))
    drawText(texts.measure("Volume", small), topLeft = Offset(left, p.y + 4.dp.toPx()))
}
