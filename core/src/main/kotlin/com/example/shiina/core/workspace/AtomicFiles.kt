package com.example.shiina.core.workspace

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Small files: "write a temp file first, then move it onto the target", and "preserve corrupt files in place" when unreadable.
 *
 * Call sites originally used differing persistence strategies; only the mechanics are unified here, **callers pass the strategy through unchanged**:
 * - [durable]: fsync before renaming (so a power loss cannot leave a renamed-but-empty file). No fsync when not requested.
 * - [Move]: how the temp file is moved onto the target. `renameTo` failure only returns false; `Files.move` failure throws.
 * - [Fallback]: what to do when the move fails (report to caller / overwrite the target directly / delete the target and rename once more).
 *
 * Parent directories are not created: callers that need them create them themselves (callers that never did still fail when the parent is missing).
 */
object AtomicFiles {
    enum class Move {
        /** `File.renameTo`; returns false on failure. */
        Rename,
        /** `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; throws on failure. */
        Atomic,
        /** First `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; on exception, retry once with `renameTo`. */
        AtomicThenRename,
    }

    enum class Fallback {
        /** No rescue: return false and leave the temp file for the caller to handle. */
        None,
        /** Overwrite the target directly (falling back to a non-atomic write), then delete the temp file. */
        WriteDirect,
        /** Delete the target and rename once more; that attempt's result is the return value. */
        DeleteAndRetry,
    }

    /** Default temp file: `<name>.tmp` next to the target. */
    fun tempFor(target: File): File = File(target.parentFile, target.name + ".tmp")

    /**
     * Write [bytes] to [temp], then move it onto [target] per [move]; when the move fails, follow [fallback].
     * Returns whether the content is now at [target]. Temp-write errors and [Move.Atomic] failures still throw.
     */
    fun write(
        target: File,
        bytes: ByteArray,
        durable: Boolean,
        move: Move = Move.Atomic,
        fallback: Fallback = Fallback.None,
        temp: File = tempFor(target),
    ): Boolean {
        if (durable) FileOutputStream(temp).use { out -> out.write(bytes); out.fd.sync() }
        else temp.writeBytes(bytes)
        if (replace(temp, target, move)) return true
        return when (fallback) {
            Fallback.None -> false
            Fallback.WriteDirect -> { target.writeBytes(bytes); temp.delete(); true }
            Fallback.DeleteAndRetry -> { target.delete(); temp.renameTo(target) }
        }
    }

    /** Text is written as UTF-8; otherwise same as [write]. */
    fun write(
        target: File,
        text: String,
        durable: Boolean,
        move: Move = Move.Atomic,
        fallback: Fallback = Fallback.None,
        temp: File = tempFor(target),
    ): Boolean = write(target, text.toByteArray(Charsets.UTF_8), durable, move, fallback, temp)

    private fun replace(temp: File, target: File, move: Move): Boolean = when (move) {
        Move.Rename -> temp.renameTo(target)
        Move.Atomic -> {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        }
        Move.AtomicThenRename -> try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            temp.renameTo(target)
        }
    }

    /** How a corrupt file is preserved. Names are `<original>.<label>-<time>`; with [dedupe], an existing same name gets `-1`, `-2`, ... */
    enum class Quarantine(internal val tag: String) {
        /** Copy to `.corrupt-<millis>`; the original stays in place (it will be rewritten as usual afterwards). Copy failure throws. */
        CopyCorrupt("corrupt"),
        /** Rename to `.corrupt-<millis>`. Rename failure returns null. */
        RenameCorrupt("corrupt"),
        /** Rename to `.bad-<millis>`. Rename failure returns null. */
        RenameBad("bad"),
        /** `Files.move(ATOMIC_MOVE)` to `.broken-<yyyyMMddHHmmss>` (local time zone). Failure to move throws. */
        MoveBroken("broken"),
    }

    /**
     * Preserve [file] per [style] and return the preserved copy; null when [Quarantine.RenameCorrupt] / [Quarantine.RenameBad] renaming fails.
     * With [dedupe] false, names are not deduped (an existing same name is handled by `renameTo`'s system behavior), for call sites that never deduped.
     */
    fun quarantine(file: File, style: Quarantine, now: Long = System.currentTimeMillis(), dedupe: Boolean = true): File? {
        val stamp = if (style == Quarantine.MoveBroken) SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now) else now.toString()
        val base = "${file.name}.${style.tag}-$stamp"
        var backup = File(file.parentFile, base)
        var n = 1
        if (dedupe) while (backup.exists()) backup = File(file.parentFile, "$base-${n++}")
        return when (style) {
            Quarantine.CopyCorrupt -> { file.copyTo(backup); backup }
            Quarantine.RenameCorrupt, Quarantine.RenameBad -> backup.takeIf { file.renameTo(it) }
            Quarantine.MoveBroken -> { Files.move(file.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE); backup }
        }
    }
}
