package com.zerosync.app.music

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where the music is heard; each has its own EQ setting. */
enum class EqOutput(val label: String) { Speaker("Phone speaker"), Wired("Wired earphones"), Bluetooth("Bluetooth") }

/** EQ presets: gain (millibels) by band position, low → high. */
enum class EqPreset(val label: String) { Normal("Normal"), Bass("Bass"), Vocal("Vocal"), Treble("Treble") }

/** Bass boost strengths (0–1000). */
enum class BassLevel(val label: String, val strength: Short) { Off("Off", 0), Low("Low", 400), High("High", 800) }

/**
 * Equalizer + bass boost with Android's built-in audio effects (no library), attached to the
 * music player. Saved separately for the phone speaker, wired earphones and Bluetooth, and
 * switched automatically when you plug in / connect (Android tells us; no polling).
 */
class MusicEq(private val context: Context, sessionId: Int) {
    private val prefs = context.getSharedPreferences("music_eq", Context.MODE_PRIVATE)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val eq = runCatching { Equalizer(0, sessionId).apply { enabled = true } }.getOrNull()
    private val bass = runCatching { BassBoost(0, sessionId).apply { enabled = true } }.getOrNull()

    var output by mutableStateOf(currentOutput())
        private set
    var preset by mutableStateOf(EqPreset.Normal)
        private set
    var bassLevel by mutableStateOf(BassLevel.Off)
        private set
    val available: Boolean get() = eq != null

    private val deviceWatcher = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        audio.registerAudioDeviceCallback(deviceWatcher, null)
        refresh()
    }

    private fun currentOutput(): EqOutput {
        val types = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
        return when {
            types.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == AudioDeviceInfo.TYPE_BLE_HEADSET || it == AudioDeviceInfo.TYPE_BLE_SPEAKER } -> EqOutput.Bluetooth
            types.any { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == AudioDeviceInfo.TYPE_USB_HEADSET } -> EqOutput.Wired
            else -> EqOutput.Speaker
        }
    }

    /** Output changed (or startup): load and apply that output's saved setting. */
    private fun refresh() {
        output = currentOutput()
        preset = runCatching { EqPreset.valueOf(prefs.getString("preset_${output.name}", null) ?: "Normal") }.getOrDefault(EqPreset.Normal)
        bassLevel = runCatching { BassLevel.valueOf(prefs.getString("bass_${output.name}", null) ?: "Off") }.getOrDefault(BassLevel.Off)
        apply()
    }

    fun choose(p: EqPreset) {
        preset = p
        prefs.edit().putString("preset_${output.name}", p.name).apply()
        apply()
    }

    fun chooseBass(b: BassLevel) {
        bassLevel = b
        prefs.edit().putString("bass_${output.name}", b.name).apply()
        apply()
    }

    private fun apply() {
        eq?.let { e ->
            runCatching {
                val bands = e.numberOfBands.toInt()
                val (min, max) = e.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
                for (i in 0 until bands) {
                    val pos = if (bands <= 1) 0f else i.toFloat() / (bands - 1) // 0 = lowest, 1 = highest
                    val gain = when (preset) {
                        EqPreset.Normal -> 0f
                        EqPreset.Bass -> 600f * (1f - pos) - 100f * pos
                        EqPreset.Vocal -> 500f * (1f - kotlin.math.abs(pos - 0.5f) * 2f) - 100f
                        EqPreset.Treble -> 600f * pos - 100f * (1f - pos)
                    }
                    e.setBandLevel(i.toShort(), gain.toInt().coerceIn(min, max).toShort())
                }
            }
        }
        bass?.let { b -> runCatching { if (b.strengthSupported) b.setStrength(bassLevel.strength) } }
    }

    fun release() {
        audio.unregisterAudioDeviceCallback(deviceWatcher)
        runCatching { eq?.release() }
        runCatching { bass?.release() }
    }
}
