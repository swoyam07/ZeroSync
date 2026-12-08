package com.zerosync.app.phone

import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Shared state of the current phone call, filled by [CallService] (Android's call bridge)
 * and shown by [CallActivity]. Only one call is shown: the newest one still going.
 */
object CallManager {
    var call by mutableStateOf<Call?>(null)
        private set
    /** Call.STATE_RINGING, STATE_ACTIVE, STATE_HOLDING, STATE_DIALING, STATE_DISCONNECTED ... */
    var state by mutableIntStateOf(Call.STATE_DISCONNECTED)
        private set
    /** When the call was answered (ms since boot), for the timer. 0 = not connected yet. */
    var connectedAt by mutableStateOf(0L)
        private set
    var muted by mutableStateOf(false)
        private set
    var speaker by mutableStateOf(false)
        private set
    /** Where call sound can go now (CallAudioState.ROUTE_* bits) and where it goes. */
    var routes by mutableIntStateOf(CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)
        private set
    var route by mutableIntStateOf(CallAudioState.ROUTE_EARPIECE)
        private set
    /** Connected Bluetooth headsets (names need BLUETOOTH_CONNECT). */
    var btDevices by mutableStateOf(emptyList<android.bluetooth.BluetoothDevice>())
        private set
    var btActive by mutableStateOf<android.bluetooth.BluetoothDevice?>(null)
        private set

    /** Sound goes to the phone's ear speaker (not loudspeaker, Bluetooth or wired earphones). */
    private var earpiece = true

    internal var service: CallService? = null

    private val callback = object : Call.Callback() {
        override fun onStateChanged(c: Call, newState: Int) { refocus(); update(c) }
        override fun onConferenceableCallsChanged(c: Call, list: MutableList<Call>) { refocus() }
    }

    // ---- Call waiting: up to 2 calls. [call] = the one on screen (ringing > active > held);
    // [other] = the second call (e.g. on hold), shown in a small row with Swap / Merge.
    private val calls = ArrayList<Call>()
    var other by mutableStateOf<Call?>(null)
        private set
    var otherState by mutableIntStateOf(Call.STATE_DISCONNECTED)
        private set
    /** The network allows joining the two calls into one. */
    var canMerge by mutableStateOf(false)
        private set

    private fun refocus() {
        val live = calls.filter { it.details.state != Call.STATE_DISCONNECTED }
        val focus = live.firstOrNull { it.details.state == Call.STATE_RINGING }
            ?: live.firstOrNull { it.details.state == Call.STATE_ACTIVE }
            ?: live.firstOrNull { it.details.state != Call.STATE_HOLDING }
            ?: live.firstOrNull()
        if (focus != call) {
            call = focus
            // Timer of the call now on screen (Android keeps its own connect time).
            connectedAt = focus?.details?.connectTimeMillis?.takeIf { it > 0 }?.let {
                android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - it)
            } ?: 0L
        }
        state = focus?.details?.state ?: Call.STATE_DISCONNECTED
        val second = live.firstOrNull { it != focus }
        other = second
        otherState = second?.details?.state ?: Call.STATE_DISCONNECTED
        canMerge = focus != null && second != null && (
            focus.conferenceableCalls.contains(second) ||
                focus.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)
            )
    }

    /** Second call: put this one on hold and answer the new one. */
    fun holdAndAnswer() { other?.hold(); answer() }

    /** Second call: end this one and answer the new one. */
    fun endAndAnswer() { other?.disconnect(); answer() }

    /** Two calls: the held one comes back, the one on screen goes on hold. */
    fun swap() {
        val o = other ?: return
        call?.hold()
        o.unhold()
    }

    /** Two calls: join them into one (only when the network allows it). */
    fun merge() {
        val c = call ?: return
        val o = other ?: return
        if (c.conferenceableCalls.contains(o)) c.conference(o) else c.mergeConference()
    }

    /**
     * Set the moment you swipe, before the network confirms: the screen switches right away
     * (in-call screen on answer, closes on decline) instead of waiting ~1 s.
     */
    var answering by mutableStateOf(false)
        private set
    var declining by mutableStateOf(false)
        private set

    internal fun added(c: Call) {
        answering = false
        declining = false
        calls.add(c)
        c.registerCallback(callback)
        refocus()
        update(c)
    }

    internal fun removed(c: Call) {
        c.unregisterCallback(callback)
        calls.remove(c)
        answering = false
        declining = false
        refocus()
        updateEarScreen()
    }

    /**
     * Phone at the ear = screen off (proximity sensor), for EVERY call: full call screen, the
     * pop-up banner, or only the call bar. On while the call is answered / dialing and the sound
     * is on the ear speaker; off on speaker / Bluetooth / earphones, while still ringing, and
     * when the call ends. Released only once the phone is away from the ear (no flash).
     */
    private var earLock: android.os.PowerManager.WakeLock? = null

    private fun updateEarScreen() {
        val s = service ?: return releaseEarLock()
        val inCall = call != null && state != Call.STATE_DISCONNECTED &&
            state != Call.STATE_SELECT_PHONE_ACCOUNT && (state != Call.STATE_RINGING || answering)
        if (inCall && earpiece) {
            if (earLock == null) {
                val pm = s.getSystemService(android.os.PowerManager::class.java)
                if (pm.isWakeLockLevelSupported(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                    earLock = pm.newWakeLock(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "ZeroSync:ear")
                        .apply { setReferenceCounted(false); acquire() }
                }
            }
        } else releaseEarLock()
    }

    private fun releaseEarLock() {
        earLock?.let { if (it.isHeld) it.release(android.os.PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
        earLock = null
    }

    private fun update(c: Call) {
        if (c != call) return
        state = c.details.state
        if (state == Call.STATE_ACTIVE && connectedAt == 0L) connectedAt = android.os.SystemClock.elapsedRealtime()
        // Answered with "speaker": switch the sound to the speaker once the call is connected.
        if (state == Call.STATE_ACTIVE && speakerOnAnswer) {
            speakerOnAnswer = false
            service?.setAudioRoute(CallAudioState.ROUTE_SPEAKER)
        }
        updateEarScreen()
    }

    private var speakerOnAnswer = false

    /** Answer straight onto the loudspeaker. */
    fun answerOnSpeaker() {
        speakerOnAnswer = true
        answer()
    }

    internal fun audioChanged(audio: CallAudioState) {
        muted = audio.isMuted
        speaker = audio.route == CallAudioState.ROUTE_SPEAKER
        earpiece = audio.route == CallAudioState.ROUTE_EARPIECE
        routes = audio.supportedRouteMask
        route = audio.route
        btDevices = runCatching { audio.supportedBluetoothDevices.toList() }.getOrDefault(emptyList())
        btActive = runCatching { audio.activeBluetoothDevice }.getOrNull()
        updateEarScreen()
    }

    /** Number shown on screen ("Unknown" if hidden). */
    val number: String
        get() = call?.details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"

    /** Two SIMs: the user picked which SIM to call from. */
    fun chooseSim(handle: android.telecom.PhoneAccountHandle) = call?.phoneAccountSelected(handle, false)

    fun answer() { answering = true; call?.answer(VideoProfile.STATE_AUDIO_ONLY); updateEarScreen() }
    fun decline() { declining = true; call?.reject(false, null) }
    fun declineWithMessage(text: String) = call?.reject(true, text)
    fun hangUp() = call?.disconnect()
    fun toggleHold() = call?.let { if (state == Call.STATE_HOLDING) it.unhold() else it.hold() }
    fun toggleMute() = service?.setMuted(!muted)
    fun toggleSpeaker() = service?.setAudioRoute(
        if (speaker) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER,
    )

    /** Audio picker: Phone (earpiece) / Speaker / Wired / Bluetooth ([device] = which headset). */
    fun setRoute(r: Int, device: android.bluetooth.BluetoothDevice? = null) {
        val s = service ?: return
        if (r == CallAudioState.ROUTE_BLUETOOTH && device != null) s.requestBluetoothAudio(device)
        else s.setAudioRoute(r)
    }

    /** Keypad during a call (e.g. "press 1"): sends the tone to the other side. */
    fun pressKey(c: Char) {
        call?.playDtmfTone(c)
        call?.stopDtmfTone()
    }
}
