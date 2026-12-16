package com.example.shiina.cap.phone.setup

import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * The system switches the guide inspects, and the Intents that jump to the corresponding settings pages.
 * "USB debugging" and "wireless debugging" have no public jump entry: enter Developer options and highlight that row as stock Settings does; phones that ignore the parameter simply stop at the top of Developer options.
 */
object DeveloperSettings {
    /** A stock global setting; an unpublished constant, read by name. */
    const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    /** Key of the 'wireless debugging' row in stock Developer options, used for highlighting. */
    private const val WIRELESS_DEBUGGING_KEY = "toggle_adb_wireless"
    /** Key of the 'USB debugging' row in stock Developer options. */
    private const val USB_DEBUGGING_KEY = "enable_adb"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    val developerOptionsUri: Uri = Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    val wirelessDebuggingUri: Uri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)
    val usbDebuggingUri: Uri = Settings.Global.getUriFor(Settings.Global.ADB_ENABLED)

    fun developerOptions(cr: ContentResolver): Boolean =
        Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** A setting never written (never turned on) counts as off; phones that read unreliably are covered by the guide's 'I already turned it on'. */
    fun wirelessDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, ADB_WIFI_ENABLED, 0) == 1

    /**
     * The system has no wireless debugging setting. Stock Android (from Android 11) always writes this setting as 0 or 1 at boot, so it reads either way;
     * its persistent absence means the system lacks wireless debugging. A read error (the system denies reading) draws no conclusion and counts as present.
     */
    fun wirelessDebuggingMissing(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getString(cr, ADB_WIFI_ENABLED) == null }.getOrDefault(false)

    /**
     * The system cannot open the "Developer options" page: no activity handles the jump Intent (some runtimes ship without Android system Settings).
     * If that cannot be asked (the system denies it), draw no conclusion and count it as present.
     */
    fun developerOptionsPageMissing(pm: PackageManager): Boolean =
        runCatching { pm.resolveActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), 0) == null }.getOrDefault(false)

    /**
     * Write the wireless debugging switch on (requires permission to modify system settings). A refused write (exception or false) returns false;
     * the system may flip it straight back after writing (see [com.example.shiina.core.device.shell.WirelessDebuggingAutoOn]), so the caller re-reads.
     */
    fun turnOnWirelessDebugging(cr: ContentResolver): Boolean = runCatching { writeWirelessDebuggingOn(cr) }.getOrDefault(false)

    /** Like [turnOnWirelessDebugging], except a refused write rethrows the exception so the system's reason can reach the UI. */
    fun writeWirelessDebuggingOn(cr: ContentResolver): Boolean = Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 1)

    fun usbDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1

    /** 'About phone': the build number lives here (on some phones under 'Software information' beneath it). */
    fun aboutPhone(): List<Intent> = listOf(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun developerOptionsPage(): List<Intent> = listOf(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun usbDebuggingPage(): List<Intent> = highlighted(USB_DEBUGGING_KEY)

    fun wirelessDebuggingPage(): List<Intent> = highlighted(WIRELESS_DEBUGGING_KEY)

    private fun highlighted(key: String): List<Intent> {
        val highlight = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
        return listOf(highlight) + developerOptionsPage()
    }

    fun wifiPage(): List<Intent> = listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
}
