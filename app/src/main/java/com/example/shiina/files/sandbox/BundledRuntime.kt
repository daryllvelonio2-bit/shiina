package com.example.shiina.files.sandbox

// Generated constants describing assets/runtime/rootfs.tar.xz; do not edit by
// hand. The SHA-256/byte/entry limits are verified by RootfsInstaller on first
// install, so if Shiina ships a different rootfs build this file must be
// regenerated — a mismatch fails the install honestly (Broken) instead of
// unpacking a wrong archive.

/** Runtime bundled with the install package (assets/runtime/rootfs.tar.xz). */
object BundledRuntime {
    const val ASSET = "runtime/rootfs.tar.xz"
    const val VERSION = "3.22.7-485f51c600df"
    const val SHA256 = "485f51c600df7447c96f391979c75ecbb6f133f74bf516082a37b163e9c54f63"
    const val BYTES = 61789648L
    /** Total bytes and entry count of regular files extracted: extraction caps are derived from them, with a little headroom. */
    const val FILE_BYTES = 245156178L
    const val ENTRIES = 9346
}
