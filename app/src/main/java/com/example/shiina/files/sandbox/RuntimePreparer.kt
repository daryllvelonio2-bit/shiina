package com.example.shiina.files.sandbox

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import com.example.shiina.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// Shiina's RuntimePreparer (Apache-2.0) with two adaptations:
//  - Foreground service (IMP-019): preparation is promoted into
//    [RuntimeInstallService] (specialUse FGS) so a long first-run unpack
//    survives backgrounding; when the platform rejects the background
//    start, the in-process IO path below runs instead (honest fallback,
//    logged). State still resumes from the last completed step.
//  - ensure() takes optional [dirs]/[state] so the wired SandboxPortImpl path
//    prepares under ITS tree (same exclusive lock as run/openProcess); the
//    context-only form uses the SandboxState.get singleton. Shiina got both
//    from SandboxOwner.

/**
 * Prepare the runtime in the background: at App start, after a Shiina upgrade, after a reset, when a task needs it but it is not ready yet; also finish reinstalling packages left unfinished by an upgrade.
 * Preparation runs in [RuntimeInstallService] (FGS + progress notification); falls back to in-process on IO only when the background start is rejected.
 */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    /** Preparation already failed in this process: App start no longer auto-retries; retry only when a task needs it ([ensure]'s retryFailed). */
    @Volatile private var failed = false

    /** Completed by the FGS path when its install finishes (success or failure). */
    @Volatile private var fgsDone: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Dirs/state the FGS-hosted install should use (set by [ensure] when a caller passes its own). */
    @Volatile internal var prepareDirs: SandboxDirs? = null
    @Volatile internal var prepareState: SandboxState? = null

    internal fun markPrepareSucceeded() { failed = false; fgsDone?.complete(Unit) }
    internal fun markPrepareFailed() { failed = true; fgsDone?.complete(Unit) }

    /** The preparation in progress; null when there is none. */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** Start preparing if needed and return that preparation (the in-progress one if already running); return null if not needed. When [dirs]/[state] are not given, use the singleton-state copy. */
    @Synchronized
    fun ensure(context: Context, retryFailed: Boolean = false, dirs: SandboxDirs? = null, state: SandboxState? = null): Job? {
        current?.let { return it }
        val app = context.applicationContext
        val st = state ?: SandboxState.get(app)
        val useDirs = dirs ?: st.dirs
        st.refresh()
        if (!needsWork(
                st.status.value, st.installedVersion, BundledRuntime.VERSION,
                skipBroken = failed && !retryFailed, pendingPackages = st.pendingPackageRestore.isFile,
            )
        ) return null
        // IMP-019: prefer the FGS-hosted install (survives backgrounding,
        // shows real progress); fall back to the in-process job when the
        // platform rejects the start. The service reports back through
        // markPrepareSucceeded/Failed so the failed-flag semantics match.
        if (RuntimeInstallService.start(app)) {
            prepareDirs = useDirs; prepareState = st
            val done = kotlinx.coroutines.CompletableDeferred<Unit>()
            fgsDone = done
            val j = scope.launch { done.await() }
            job = j
            return j
        }
        val j = scope.launch {
            try {
                RootfsInstaller.create(app, useDirs, st).install { _, _ -> }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                DiagLog.warn(TAG, "runtime preparation failed", e)
            }
        }
        job = j
        return j
    }

    /** Called when closing the app after importing a backup: cancel extraction; the progress file is still kept by the installer under its atomic-write rules, and preparation can restart next launch. */
    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        fgsDone?.cancel()
        fgsDone = null
    }

    /** Whether preparation is needed: not installed, version out of date, previously errored, or packages need reinstalling after networking came up. */
    internal fun needsWork(
        status: SandboxStatus, installed: String?, bundled: String, skipBroken: Boolean, pendingPackages: Boolean = false,
    ): Boolean = when (status) {
        is SandboxStatus.Unsupported, is SandboxStatus.Installing -> false
        is SandboxStatus.Ready -> installed != bundled || (status.network && pendingPackages)
        SandboxStatus.NotInstalled -> true
        is SandboxStatus.Broken -> !skipBroken
    }
}
