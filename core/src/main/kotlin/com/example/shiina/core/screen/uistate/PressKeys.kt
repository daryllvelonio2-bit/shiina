package com.example.shiina.core.screen.uistate

/**
 * Keys press_key can press: navigation and editing keys (delivered to the screen the task operates), plus volume and media keys ([DEVICE], acting on the whole phone:
 * adjust volume, pause/switch playing music; on Android handled by the system audio service, with no app needing to be open).
 * Power/sleep/wake, Home, recents, search/assistant, and camera are not in the table: each has its own tool or would surrender the screen.
 * The shell process checks this same table again before injecting keys.
 */
object PressKeys {
    /** Volume and media keys: device-wide, not delivered to any one screen. */
    val DEVICE: Map<String, Int> = linkedMapOf(
        "KEYCODE_VOLUME_UP" to 24, "KEYCODE_VOLUME_DOWN" to 25, "KEYCODE_VOLUME_MUTE" to 164,
        "KEYCODE_MEDIA_PLAY_PAUSE" to 85, "KEYCODE_MEDIA_PLAY" to 126, "KEYCODE_MEDIA_PAUSE" to 127,
        "KEYCODE_MEDIA_NEXT" to 87, "KEYCODE_MEDIA_PREVIOUS" to 88, "KEYCODE_MEDIA_STOP" to 86,
    )

    val BY_NAME: Map<String, Int> = linkedMapOf(
        "KEYCODE_DPAD_UP" to 19, "KEYCODE_DPAD_DOWN" to 20, "KEYCODE_DPAD_LEFT" to 21, "KEYCODE_DPAD_RIGHT" to 22,
        "KEYCODE_DPAD_CENTER" to 23, "KEYCODE_ENTER" to 66, "KEYCODE_NUMPAD_ENTER" to 160, "KEYCODE_DEL" to 67,
        "KEYCODE_FORWARD_DEL" to 112, "KEYCODE_TAB" to 61, "KEYCODE_SPACE" to 62, "KEYCODE_ESCAPE" to 111,
        "KEYCODE_PAGE_UP" to 92, "KEYCODE_PAGE_DOWN" to 93, "KEYCODE_MOVE_HOME" to 122, "KEYCODE_MOVE_END" to 123,
        "KEYCODE_BACK" to 4, "KEYCODE_MENU" to 82,
    ) + DEVICE
    private val CODES: Set<Int> = BY_NAME.values.toSet()
    private val DEVICE_CODES: Set<Int> = DEVICE.values.toSet()

    fun isAllowed(keyCode: Int): Boolean = keyCode in CODES

    /** Volume and media keys (device-wide). */
    fun isDeviceKey(keyCode: Int): Boolean = keyCode in DEVICE_CODES

    /** Name or number; null when not in the table. */
    fun resolve(key: String): Int? {
        val k = key.trim()
        val code = k.toIntOrNull() ?: BY_NAME[k] ?: return null
        return code.takeIf(::isAllowed)
    }
}
