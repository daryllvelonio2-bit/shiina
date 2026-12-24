package com.example.shiina.device

/**
 * M31 — package names of Android system components (fixed by AOSP, the same on every vendor).
 *
 * Before this existed the string "com.android.systemui" was written out in the accessibility service,
 * the unlock path, the developer-options guide and the pairing navigator, so a rename or a vendor
 * exception had to be found in four places; the framework package "android" was spelled out beside
 * it in the same five places. Both live here now — the one place to change either name.
 */
object SystemPackages {
    /** System UI: status bar, notification shade, lockscreen, system dialogs. */
    const val SYSTEM_UI = "com.android.systemui"

    /** The framework package ("android"): system prompts and consent dialogs report under it. */
    const val FRAMEWORK = "android"
}
