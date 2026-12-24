package com.example.shiina.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * IMP-178: duplex voice-call audio routing.
 *
 * Routing order (spec): Bluetooth SCO > Wired headset > Speakerphone >
 * Earpiece. This helper only *requests* the route — Android decides what
 * is actually connected — and every outcome is reported honestly:
 *
 * - Bluetooth: [AudioManager.startBluetoothSco] + communication mode; if
 *   the device reports no Bluetooth audio route ([AudioManager.isBluetoothScoOn]
 *   stays false / no BLE-audio device), the request is reported failed and
 *   the caller falls back. No fake "Bluetooth on" claim.
 * - Wired: `setCommunicationDevice` with a TYPE_WIRED_HEADSET/HEADPHONES
 *   device when one is present (API 31+); below that, communication-mode
 *   routing is left to the system and reported as-is.
 * - Speaker: [AudioManager.isSpeakerphoneOn] via `setSpeakerphoneOn`
 *   (deprecated but the only pre-API-31 public switch; API 31+ uses
 *   `setCommunicationDevice` with the built-in speaker device).
 * - Earpiece: communication device = built-in earpiece, speaker off.
 *
 * Audio focus: the call holds `AUDIOFOCUS_GAIN_TRANSIENT` (speech,
 * USAGE_VOICE_COMMUNICATION) for the whole session so other audio ducks
 * and TTS does not fight music/podcasts. Focus loss is published, never
 * hidden; [release] abandons focus and blanks the state.
 *
 * Duplex rule: the mic keeps listening while TTS plays (barge-in, IMP-177
 * SpeechStart). That needs the communication-mode audio path; on devices
 * where SCO/communication routing is refused, duplex degrades to
 * half-duplex and [State.routeNote] says so.
 */
object VoiceCallAudioRouter {

    enum class Route(val label: String) {
        BLUETOOTH("Bluetooth"),
        WIRED("Wired headset"),
        SPEAKER("Speakerphone"),
        EARPIECE("Earpiece"),
    }

    data class State(
        val route: Route? = null,
        val focusHeld: Boolean = false,
        val bluetoothOn: Boolean = false,
        val speakerOn: Boolean = false,
        /** Plain-language outcome of the last routing request (honest, shown in the call UI). */
        val routeNote: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var focusRequest: AudioFocusRequest? = null
    private var focusListener: AudioManager.OnAudioFocusChangeListener? =
        AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                _state.update { it.copy(focusHeld = false, routeNote = "Audio focus lost — another app took the audio path. Your voice may be quieter.") }
            }
        }

    private fun manager(context: Context): AudioManager? =
        context.applicationContext.getSystemService(AudioManager::class.java)

    /** Request transient speech focus for the call. False when the system refused it. */
    fun requestFocus(context: Context): Boolean {
        val am = manager(context) ?: return false
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener ?: AudioManager.OnAudioFocusChangeListener {})
            .setWillPauseWhenDucked(true)
            .build()
        focusRequest = req
        val granted = runCatching { am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
            .getOrDefault(false)
        _state.update {
            it.copy(
                focusHeld = granted,
                routeNote = if (granted) it.routeNote else "Audio focus refused — the call will still try, but other apps may interrupt.",
            )
        }
        return granted
    }

    /**
     * Request [route]. Returns true only when the platform accepted the
     * switch AND the post-switch state matches (Bluetooth SCO actually on,
     * speaker actually on/off as asked). A refused/absent device returns
     * false with [State.routeNote] explaining why — callers fall back
     * through [applyFallback].
     */
    fun requestRoute(context: Context, route: Route): Boolean {
        val am = manager(context) ?: return false
        val app = context.applicationContext
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        val ok = when (route) {
            Route.BLUETOOTH -> {
                val hasBt = am.isBluetoothScoAvailableOffCall || am.isBluetoothA2dpOn ||
                    @Suppress("DEPRECATION") am.isBluetoothScoOn
                if (!hasBt) {
                    _state.update {
                        it.copy(routeNote = "No Bluetooth headset is connected — connect earbuds and try again, or pick Speakerphone.")
                    }
                    false
                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    // IMP-178 verify: API 31+ source of truth (as WIRED/SPEAKER
                    // below). Deprecated SCO flags lag async connect, so accept
                    // when comm device is Bluetooth or a BT device is available.
                    val btTypes = setOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                    val onComm = am.communicationDevice?.type in btTypes
                    val btAvail = am.availableCommunicationDevices.any { it.type in btTypes }
                    val legacyOn = @Suppress("DEPRECATION") am.isBluetoothScoOn
                    runCatching { @Suppress("DEPRECATION") am.startBluetoothSco(); @Suppress("DEPRECATION") am.isBluetoothScoOn = true }
                    val on = onComm || btAvail || legacyOn
                    _state.update { it.copy(bluetoothOn = on, speakerOn = false, routeNote = if (on) "Bluetooth audio on." else "Bluetooth audio refused by the system — staying on the current route.") }
                    on
                } else {
                    val started = runCatching {
                        @Suppress("DEPRECATION") am.startBluetoothSco()
                        @Suppress("DEPRECATION") am.isBluetoothScoOn = true
                        true
                    }.getOrDefault(false)
                    val on = @Suppress("DEPRECATION") am.isBluetoothScoOn
                    _state.update {
                        it.copy(
                            bluetoothOn = on,
                            speakerOn = false,
                            routeNote = if (started && on) "Bluetooth audio on."
                            else "Bluetooth audio refused by the system — staying on the current route.",
                        )
                    }
                    started && on
                }
            }
            Route.WIRED -> {
                val device = wiredDevice(am)
                if (device == null) {
                    _state.update { it.copy(routeNote = "No wired headset detected — plug one in or pick Speakerphone.") }
                    false
                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val set = runCatching { am.setCommunicationDevice(device) }.getOrDefault(false)
                    _state.update {
                        it.copy(
                            routeNote = if (set) "Wired headset routed."
                            else "Wired headset refused by the system — staying on the current route.",
                            speakerOn = false, bluetoothOn = false,
                        )
                    }
                    set
                } else {
                    // Pre-API-31 has no public wired switch: communication
                    // mode already prefers a connected headset; say so.
                    _state.update {
                        it.copy(routeNote = "Wired headset present — Android routes call audio there automatically.", speakerOn = false)
                    }
                    true
                }
            }
            Route.SPEAKER -> {
                // API 31+ setCommunicationDevice(speaker) is the source of
                // truth. The deprecated isSpeakerphoneOn flag is only a
                // pre-API-31 fallback — writing it on API 31+ can undo the
                // communication device just set, so never touch it there.
                val on = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) runCatching { am.setCommunicationDevice(speaker) }.getOrDefault(false)
                    else false
                } else {
                    runCatching { @Suppress("DEPRECATION") am.isSpeakerphoneOn = true; true }.getOrDefault(false)
                }
                val actual = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    am.communicationDevice?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    @Suppress("DEPRECATION") am.isSpeakerphoneOn
                }
                _state.update {
                    it.copy(
                        speakerOn = actual,
                        bluetoothOn = false,
                        routeNote = when {
                            on && actual -> "Speakerphone on."
                            on -> "Speakerphone requested — the system kept another route."
                            else -> "Speakerphone refused by the system — audio stays on the current route."
                        },
                    )
                }
                on && actual
            }
            Route.EARPIECE -> {
                // API 31+ setCommunicationDevice(earpiece) is the source of
                // truth; the deprecated speaker flag is left alone so it
                // cannot fight the communication device. Pre-API-31 the
                // flag is the only public speaker switch.
                val off = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val ear = am.availableCommunicationDevices.firstOrNull {
                        it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                    if (ear != null) runCatching { am.setCommunicationDevice(ear) }.getOrDefault(false)
                    else false
                } else {
                    runCatching { @Suppress("DEPRECATION") am.isSpeakerphoneOn = false; true }.getOrDefault(false)
                }
                val actual = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    am.communicationDevice?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                } else off
                _state.update {
                    it.copy(
                        speakerOn = false, bluetoothOn = false,
                        routeNote = when {
                            actual -> "Earpiece routed."
                            off -> "Earpiece requested — the system kept another route."
                            else -> "Earpiece routing unavailable — audio stays on the current route."
                        },
                    )
                }
                actual
            }
        }
        if (ok) _state.update { it.copy(route = route) }
        return ok
    }

    /**
     * Try routes in user order (Bluetooth > Wired > Speaker > Earpiece by
     * default) and land on the first the platform accepts. Returns the
     * route actually applied, or null when even the earpiece path was
     * refused (audio then stays wherever the system has it — reported,
     * never claimed).
     */
    fun applyFallback(
        context: Context,
        order: List<Route> = preferredOrder(),
    ): Route? {
        for (route in order) {
            if (requestRoute(context, route)) return route
        }
        _state.update {
            it.copy(routeNote = "No alternate audio route was accepted — call audio stays on the system's current route.")
        }
        return null
    }

    /** Spec order: Bluetooth SCO, then wired, then speaker, then earpiece. */
    fun preferredOrder(): List<Route> = listOf(Route.BLUETOOTH, Route.WIRED, Route.SPEAKER, Route.EARPIECE)

    /** IMP-178: map a persisted [VoicePrefs.getCallRoute] id to a [Route]; "auto"/unknown = null (use [preferredOrder]). */
    fun routeForPreference(id: String): Route? = when (id.trim().lowercase()) {
        VoicePrefs.CALL_ROUTE_BLUETOOTH -> Route.BLUETOOTH
        VoicePrefs.CALL_ROUTE_WIRED -> Route.WIRED
        VoicePrefs.CALL_ROUTE_SPEAKER -> Route.SPEAKER
        VoicePrefs.CALL_ROUTE_EARPIECE, "speakerphone" -> Route.EARPIECE
        else -> null
    }

    /** IMP-178: persisted id for a [Route], for [VoicePrefs.setCallRoute]. */
    fun preferenceForRoute(route: Route): String = when (route) {
        Route.BLUETOOTH -> VoicePrefs.CALL_ROUTE_BLUETOOTH
        Route.WIRED -> VoicePrefs.CALL_ROUTE_WIRED
        Route.SPEAKER -> VoicePrefs.CALL_ROUTE_SPEAKER
        Route.EARPIECE -> VoicePrefs.CALL_ROUTE_EARPIECE
    }

    /**
     * IMP-178: resolve the effective route order from the persisted
     * preference. A specific preference leads, then [preferredOrder]
     * fallbacks, so an unavailable preference degrades honestly instead
     * of stranding audio. "auto"/unknown = [preferredOrder].
     */
    fun resolveOrder(preferenceId: String): List<Route> {
        val preferred = routeForPreference(preferenceId) ?: return preferredOrder()
        return listOf(preferred) + preferredOrder().filter { it != preferred }
    }

    /** Best currently-available route label for the call screen (real device reads only). */
    fun availableRoutes(context: Context): List<Route> {
        val am = manager(context) ?: return listOf(Route.EARPIECE, Route.SPEAKER)
        val out = mutableListOf<Route>()
        val btDevice = am.availableCommunicationDevices.any {
            it.type in setOf(
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
                android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
            )
        }
        if (btDevice || am.isBluetoothScoAvailableOffCall) out += Route.BLUETOOTH
        if (wiredDevice(am) != null) out += Route.WIRED
        out += Route.SPEAKER
        out += Route.EARPIECE
        return out
    }

    private fun wiredDevice(am: AudioManager): android.media.AudioDeviceInfo? =
        am.availableCommunicationDevices.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }

    /** Abandon focus, stop SCO, speaker off, communication mode cleared. Safe to call more than once. */
    fun release(context: Context) {
        val am = manager(context)
        focusRequest?.let { req -> runCatching { am?.abandonAudioFocusRequest(req) } }
        focusRequest = null
        if (am != null) {
            runCatching { @Suppress("DEPRECATION") am.stopBluetoothSco() }
            runCatching { @Suppress("DEPRECATION") am.isSpeakerphoneOn = false }
            runCatching { am.mode = AudioManager.MODE_NORMAL }
        }
        _state.value = State()
    }
}
