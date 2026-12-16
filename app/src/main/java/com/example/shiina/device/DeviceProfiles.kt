package com.example.shiina.device

import android.os.Build
import com.example.shiina.core.device.DeviceProfile
import com.example.shiina.core.device.VendorFamily
import java.util.concurrent.TimeUnit

/** This device's [DeviceProfile]: Build fields and system properties are read once per process and handed to core for judgment. */
object DeviceProfiles {
    private const val PROPERTY_TIMEOUT_MS = 500L

    /** Looks only at manufacturer and brand, reads no system properties, and is safe on the main thread. */
    val family: VendorFamily by lazy { DeviceProfile.family(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT) }

    /** Full profile including the system skin and version; the first read spawns a getprop process, so fetch it on a background thread. */
    val current: DeviceProfile by lazy {
        DeviceProfile.resolve(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT, Build.DISPLAY, Build.VERSION.INCREMENTAL, ::readProperty)
    }

    /** M33 — manufacturer, model, Android release and ABIs: feedback, diagnostics and the self-check share this one read. */
    val identity: DeviceIdentity by lazy {
        DeviceIdentity(Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList())
    }

    private fun readProperty(name: String): String? = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", name).start()
        try {
            if (!process.waitFor(PROPERTY_TIMEOUT_MS, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return@runCatching null
            process.inputStream.bufferedReader().use { it.readLine() }
        } finally {
            process.destroy()
        }
    }.getOrNull()
}
