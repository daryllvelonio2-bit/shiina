package com.example.shiina.files.sandbox

import com.example.shiina.core.workspace.WorkspaceFileGate
import java.io.File

// Shiina's ProotDevices (Apache-2.0); package swap only.

/**
 * Devices under /dev visible inside PRoot. The whole /dev is not bound: `/dev/socket/` (e.g. dnsproxyd, through which the system would resolve names for the sandbox)
 * and binder devices (`/dev/binder`, `/dev/hwbinder`, `/dev/vndbinder`, through which system services could carry data out)
 * can all bypass the network cut-off, so only the character devices below are bound; `/dev/fd`, `/dev/stdin`, etc. are symlinks to /proc in the root filesystem.
 */
object ProotDevices {
    /** Bind only if it exists on the host; bind the same path to the same location in the sandbox. */
    val DEVICE_BINDS = listOf(
        "/dev/null",
        "/dev/zero",
        "/dev/random",
        "/dev/urandom",
        "/dev/tty",
        "/dev/ptmx",
        "/dev/pts",
    )

    /** Symlinks in the root filesystem's /dev: name -> target. */
    val DEV_SYMLINKS = linkedMapOf(
        "fd" to "/proc/self/fd",
        "stdin" to "/proc/self/fd/0",
        "stdout" to "/proc/self/fd/1",
        "stderr" to "/proc/self/fd/2",
    )

    /** PRoot `-b` arguments (only devices that exist on the host). */
    fun bindArgs(exists: (String) -> Boolean = { File(it).exists() }): List<String> =
        DEVICE_BINDS.filter(exists).flatMap { listOf("-b", it) }

    /** Create the /dev directory and [DEV_SYMLINKS] in the root filesystem; leave correct entries alone. Via the gate: if dev was swapped for a link, nothing is created outside. */
    fun prepareRootfsDev(rootfs: File, gate: WorkspaceFileGate) {
        for ((name, target) in DEV_SYMLINKS) gate.symlink(rootfs, "dev/$name", target)
    }
}
