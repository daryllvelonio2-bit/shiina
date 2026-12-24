package com.example.shiina.files.sandbox

import android.content.Context
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.workspace.SandboxTree
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

// Shiina's SandboxState (Apache-2.0) with Shiina adaptations:
//  - Shiina's tr(R.string...) status texts become the plain English strings from
//    Shiina's values/strings_sandbox.xml (Shiina has no i18n tr() here).
//  - networkAllowed: default ON (user decision, 2026-12-18: the Linux
//    sandbox is useless for fetch/download work with the network cut, and
//    it runs only the user's own scripts on their own device). The absent-
//    setting fallback is injected ([defaultNetworkAllowed], wired to
//    SandboxPortImpl's allowNetwork lambda, defaulting to true like here);
//    the sandbox-settings.json value, when ever written, still wins.
//  - Shiina read the process singleton from SandboxOwner (the Application).
//    Shiina has no SandboxOwner, so [get] keeps its own @Volatile singleton;
//    the first caller's [SandboxTree] (pass SandboxPortImpl.tree) is the one
//    [dirs] keeps, so installer/preparer exclusivity lines up with the executor.

enum class InstallStep { Check, Extract, Configure, Skills, Done }

/**
 * Sandbox state. Install progress is recorded in `files/sandbox/state.json` (deleted with the whole directory on reset);
 * the networking switch is a user setting, recorded in `files/sandbox-settings.json`, kept after reset.
 *
 * Ready only when the record says "reached Done" and the root filesystem has /bin/sh; anything mid-install (including the process being killed during install) is Broken,
 * resuming next time from after the recorded step.
 */
class SandboxState internal constructor(
    /** The state machine only reads its root/rootfs; [tree] only lets [get]'s first constructor fix the tree's ownership (see the file header). */
    internal val dirs: SandboxDirs,
    private val settingsFile: File,
    private val abis: () -> List<String>,
    private val defaultNetworkAllowed: () -> Boolean = { true },
) {
    constructor(context: Context, tree: SandboxTree = SandboxTree(), defaultNetworkAllowed: () -> Boolean = { true }) : this(
        SandboxDirs(context, tree), File(context.filesDir, "sandbox-settings.json"), { DeviceProfiles.identity.abis }, defaultNetworkAllowed,
    )

    private val recordFile get() = File(dirs.root, "state.json")
    /** Packages to reinstall after swapping in a new runtime (whitespace-separated), unreachable by commands inside the sandbox. */
    internal val pendingPackageRestore get() = File(dirs.root, "apk-restore")
    private var installing: SandboxStatus.Installing? = null
    private val _status = MutableStateFlow(read())
    val status: StateFlow<SandboxStatus> = _status.asStateFlow()

    /** "Allow sandbox networking"; when Settings has never stored it, use the wiring-injected default (on, see the file header). */
    var networkAllowed: Boolean
        get() = settings()["networkAllowed"]?.jsonPrimitive?.booleanOrNull ?: defaultNetworkAllowed()
        set(value) { putSetting("networkAllowed", JsonPrimitive(value)); refresh() }

    /** Reason the offline filter could not be installed (from the launcher self-test); does not block installation, but commands are rejected while offline. */
    val isolationIssue: String? get() = record()["isolationIssue"]?.jsonPrimitive?.contentOrNull

    val installedVersion: String? get() = record()["version"]?.jsonPrimitive?.contentOrNull

    @Synchronized
    fun completedStep(): InstallStep? =
        record()["completedStep"]?.jsonPrimitive?.contentOrNull?.let { n -> InstallStep.entries.firstOrNull { it.name == n } }

    /** Record "reached [s]" and clear the last failure reason; on Done, write the version and completion time. */
    @Synchronized
    fun markStep(s: InstallStep) = markStep(s, null)

    @Synchronized
    internal fun markStep(s: InstallStep, version: String?) {
        val r = record().toMutableMap()
        r["completedStep"] = JsonPrimitive(s.name)
        r.remove("broken")
        if (s == InstallStep.Done) {
            version?.let { r["version"] = JsonPrimitive(it) }
            r["doneAt"] = JsonPrimitive(System.currentTimeMillis())
            installing = null
        }
        writeJson(recordFile, JsonObject(r))
        refresh()
    }

    @Synchronized
    internal fun installing(step: String, percent: Int) {
        installing = SandboxStatus.Installing(percent, step)
        refresh()
    }

    @Synchronized
    internal fun markBroken(reason: String) {
        installing = null
        writeJson(recordFile, JsonObject(record() + ("broken" to JsonPrimitive(reason))))
        refresh()
    }

    @Synchronized
    internal fun recordIsolation(issue: String?) {
        val r = record().toMutableMap()
        if (issue == null) r.remove("isolationIssue") else r["isolationIssue"] = JsonPrimitive(issue)
        writeJson(recordFile, JsonObject(r))
    }

    /** Reset begins: delete the install record first and show "Resetting"; being killed midway through deletion will not show ready again. */
    @Synchronized
    internal fun resetting() {
        Files.deleteIfExists(recordFile.toPath())
        installing("Resetting", 0)
    }

    /** Install or reset finished (success or failure): drop the in-progress state and recompute from the record. */
    @Synchronized
    internal fun cleared() {
        installing = null
        refresh()
    }

    @Synchronized
    fun refresh() { _status.value = read() }

    private fun read(): SandboxStatus {
        if ("arm64-v8a" !in abis()) return SandboxStatus.Unsupported("Not supported on this device (needs arm64-v8a)")
        installing?.let { return it }
        val r = record()
        val step = r["completedStep"]?.jsonPrimitive?.contentOrNull
        val broken = r["broken"]?.jsonPrimitive?.contentOrNull
        // Alpine's /bin/sh is an absolute link to /bin/busybox, unresolvable on the host: look only at the link itself
        val hasShell = Files.exists(File(dirs.rootfs, "bin/sh").toPath(), LinkOption.NOFOLLOW_LINKS)
        return when {
            step == InstallStep.Done.name && hasShell -> SandboxStatus.Ready(network = networkAllowed)
            step == InstallStep.Done.name -> SandboxStatus.Broken("Environment files are incomplete; you can reset it in Settings")
            broken != null -> SandboxStatus.Broken(broken)
            step != null -> SandboxStatus.Broken("Setup did not finish; you can retry")
            else -> SandboxStatus.NotInstalled
        }
    }

    private fun record(): Map<String, JsonElement> = readJson(recordFile)
    private fun settings(): Map<String, JsonElement> = readJson(settingsFile)

    @Synchronized
    private fun putSetting(key: String, value: JsonPrimitive) = writeJson(settingsFile, JsonObject(settings() + (key to value)))

    companion object {
        @Volatile private var instance: SandboxState? = null

        /**
         * The copy in this process (call once at wiring time and pass in the shared tree): installer, preparer and runner see the same state.
         * Shiina takes it from SandboxOwner (the Application implementation); Shiina has no such interface, so keep the singleton here (lazy, first caller fixes the tree).
         */
        fun get(context: Context): SandboxState = get(context, tree = null, defaultNetworkAllowed = { true })

        /** The first constructor fixes [dirs]' tree and default networking switch; later arguments only take effect while the singleton does not yet exist. */
        @Synchronized
        fun get(context: Context, tree: SandboxTree?, defaultNetworkAllowed: () -> Boolean = { true }): SandboxState =
            instance ?: SandboxState(context.applicationContext, tree ?: SandboxTree(), defaultNetworkAllowed).also { instance = it }

        private fun readJson(f: File): Map<String, JsonElement> =
            runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull() ?: emptyMap()

        /** Write a temp file first, then rename; being killed mid-write leaves no corrupt file. */
        private fun writeJson(f: File, o: JsonObject) {
            f.parentFile?.mkdirs()
            // Rename only after writing to disk: on power loss or kill there is either the old record or the new one
            AtomicFiles.write(f, o.toString(), durable = true)
        }
    }
}
