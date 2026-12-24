package com.example.shiina.core.device

import com.example.shiina.core.screen.uistate.KeyInjectDenied
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Main-screen state, unrelated to the Agent's virtual screen. When the state cannot be read the port errors; never assume unlocked. */
data class DeviceState(val interactive: Boolean, val keyguardShowing: Boolean, val deviceLocked: Boolean,
    val secure: Boolean, val helperAvailable: Boolean, val userUnlocked: Boolean) {
    val ready: Boolean get() = interactive && !keyguardShowing && !deviceLocked && userUnlocked
}

enum class CredentialKind { Pin, Password }

/** Result of one wake-and-scan. Diagnostics contain only restricted technical attributes, no on-screen text or credentials. */
data class CredentialProbe(val ready: Boolean, val detectedKind: CredentialKind? = null,
    val diagnostics: List<String> = emptyList())

/** Credentials exist only briefly inside deterministic on-device flows; no toString exposing the original. Wipe after use. */
class DeviceCredential(val kind: CredentialKind, val value: CharArray, val revision: String = "") : AutoCloseable {
    override fun close() { value.fill('\u0000') }
    override fun toString() = "DeviceCredential($kind, redacted)"

    companion object {
        fun valid(kind: CredentialKind, value: CharArray): Boolean = when (kind) {
            CredentialKind.Pin -> value.size in 4..16 && value.all { it in '0'..'9' }
            CredentialKind.Password -> value.size in 4..64 && value.all { it in ' '..'~' }
        }
    }
}

/** Platform adapter: wake, show the system credential page, confirm the input target, enter input. Never changes system lock-screen credentials. */
interface DeviceAccessPort {
    suspend fun state(): DeviceState
    /** Best-effort wake request. The return value only says whether the request was sent; whether the screen lit up is judged by the caller reading [state]. */
    suspend fun wake(): Boolean
    suspend fun dismiss(): Boolean
    /**
     * When the system lock-screen panel exposes an explicit credential-navigation action (the AOSP lock-screen panel's accessibility scroll-up = showPrimaryBouncer, without touch injection),
     * it may be tried once before dismiss changes the panel; when the credential page is not recognized, try again during polling (dismiss may have switched to a fingerprint-only page).
     * Returning true only means the action was sent; whether the credential page appeared is still judged by scanning.
     */
    suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean): Boolean = false
    /** While a secure lock screen is still on the notification/fingerprint page, try one generic system navigation to reveal the credential page; recognize no text, enter no credentials. */
    suspend fun revealCredential(): Boolean = false
    /** When still on a biometric-first page with no credential field after swiping up, make one generic fallback tap (tap the largest tappable target); do nothing when no target is found. */
    suspend fun revealCredentialFallback(): Boolean = false
    /** Read-only: a recognizable credential input area is already shown on the lock screen (the user brought up the password page themselves). Do no navigation then, lest it be switched away. */
    suspend fun credentialShowing(): Boolean = false
    /** Use the same scan to confirm the target, keeping the recognition result and diagnostics; return null when the screen or lock screen is no longer active. */
    suspend fun probeCredential(kind: CredentialKind): CredentialProbe?
    suspend fun enter(credential: DeviceCredential): Boolean
    /**
     * Asked right after [enter] just failed: did the system reject key injection for lack of permission (no key reached the lock screen at all)?
     * Some systems have a separate debug safety switch in developer options; with it off the shell has no permission to inject keys. That is not a wrong credential and must not leave a "may have mistyped" placeholder.
     */
    suspend fun keysRefused(): Boolean = false
}

/** Permissions and credentials come from phone Settings; the computer cannot change them. Persist a placeholder before entering, and never auto-retry after failure/cancellation/crash. */
interface DeviceAccessStore {
    val enabled: Boolean
    /** Independent switch for on-device tasks, not linked to [enabled] either way; off by default. */
    val localEnabled: Boolean get() = false
    val credentialConfigured: Boolean
    val attemptBlocked: Boolean
    fun credential(): DeviceCredential?
    fun beginAttempt(credential: DeviceCredential): Boolean
    /** Persist this flow's own placeholder before entering credentials on device; return false when the switch is off or paused. */
    fun beginLocalAttempt(): Boolean = false
    fun completeAttempt(credential: DeviceCredential)
    /** Not one key was delivered to the lock screen after the placeholder (keys rejected by the system): withdraw this placeholder; the credential was never tried. */
    fun releaseAttempt(local: Boolean) {}
}

data class DeviceAccessResult(val status: String, val state: DeviceState?, val enabled: Boolean,
    val credentialConfigured: Boolean, val attemptBlocked: Boolean,
    val storedKind: CredentialKind? = null, val detectedKind: CredentialKind? = null,
    val keyguardDiagnostics: List<String> = emptyList(),
    /** This flow really brought the phone from off/locked to usable (woke, swiped up or injected credentials); the user unlocking mid-flow themselves does not count. */
    val performedUnlock: Boolean = false)

/** One shared instance for the whole process. Concurrent calls are serialised; success is judged by system state, not by key or command return codes. */
class DeviceAccess(private val port: DeviceAccessPort, private val store: DeviceAccessStore,
    private val pollMs: Long = 150, private val waitMs: Long = 5_000,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val mutex = Mutex()

    suspend fun state(): DeviceAccessResult {
        val s = read()
        return result(if (s == null) "device_unavailable" else "state", s)
    }

    suspend fun wake(): DeviceAccessResult = mutex.withLock {
        prepare(local = false) { true }?.let { return@withLock it }
        val before = read() ?: return@withLock result("device_unavailable")
        if (before.interactive) return@withLock result("awake", before)
        // wake()'s return only says whether the wake request was sent, not whether the screen lit up: whatever it returns, wait for lit-up per system state before judging.
        port.wake()
        val after = await { it.interactive }
        result(if (after?.interactive == true) "awake" else "wake_failed", after)
    }

    /** Unlock from a remote source (connected computer): honours only the remote switch. */
    suspend fun unlock(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = false, authorized)

    /** Unlock for an on-device task (launched from the UI / scheduled): honours only the local switch, unaffected by the remote switch. */
    suspend fun unlockLocal(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = true, authorized)

    /** Source authorization can only narrow the corresponding switch further; re-check after the wake lock and system UI, and before every operation. */
    private suspend fun unlockUsing(local: Boolean, authorized: () -> Boolean): DeviceAccessResult = mutex.withLock {
        fun allowed() = (if (local) store.localEnabled else store.enabled) && authorized()
        prepare(local, authorized)?.let { return@withLock it }
        var now = read() ?: return@withLock result("device_unavailable")
        if (now.ready) return@withLock result("unlocked", now)
        var woke = false
        if (!now.interactive) {
            if (!allowed()) return@withLock result("disabled", now)
            port.wake() // as above: do not treat the return value as screen state; wait via interactive below
            woke = true
            now = await { !allowed() || it.interactive } ?: return@withLock result("device_unavailable")
            if (!allowed()) return@withLock result("disabled", now)
            if (!now.interactive) return@withLock result("wake_failed", now)
        }
        if (!allowed()) return@withLock result("disabled", now)
        val wasSecure = now.secure
        // One budget shared from dismiss onward. Synchronous system calls already issued may return late, but after expiry no new scans or navigation are started.
        val budget = WaitBudget()
        val steps = linkedMapOf<String, NavigationStep>()
        suspend fun navigate(name: String, action: suspend () -> Boolean): Boolean {
            val started = budget.elapsedMillis()
            val sent = action()
            steps[name] = NavigationStep(sent, budget.elapsedMillis() - started, (steps[name]?.attempts ?: 0) + 1)
            return sent
        }
        fun navigationDiagnostics() = steps.map { (name, step) ->
            "$name[sent=${step.sent},elapsed_ms=${step.elapsedMillis},attempts=${step.attempts}]"
        }
        // The credential page is already shown (brought up by the user): on some systems the panel action and dismiss would switch it back to a biometric-only page, so do not move at all.
        val alreadyShowing = wasSecure && budget.hasTime() && allowed() &&
            navigate("credential_showing", port::credentialShowing)
        // A panel action "sent" does not mean the credential page appeared: the dismiss skipped here is made up below when the credential page is not recognized.
        val panelRevealed = wasSecure && !alreadyShowing && budget.hasTime() && allowed() &&
            navigate("reveal_credential_from_lockscreen") {
                port.revealCredentialFromLockscreen(woke) { budget.hasTime() && allowed() }
            }
        if (!alreadyShowing && !panelRevealed && !retrying(budget, enabled = woke, ::allowed) { navigate("dismiss", port::dismiss) }) {
            if (!allowed()) return@withLock result("disabled", now)
            return@withLock result("dismiss_failed", read() ?: now, keyguardDiagnostics = navigationDiagnostics())
        }
        now = await(budget, now) { !allowed() || it.ready || it.secure && it.keyguardShowing }
            ?: return@withLock result("device_unavailable")
        if (!allowed()) return@withLock result("disabled", now)
        // A non-secure lock screen unlocked by this flow's swipe, or this flow woke a dark screen: counts as unlocked by this flow; a secure lock screen opening without credential entry means the user unlocked it concurrently
        if (now.ready) return@withLock result("unlocked", now, performedUnlock = woke || !wasSecure)
        if (!now.secure) return@withLock result("unlock_failed", now)
        // The remote branch checks the placeholder before loading credentials, saving one decryption; the local branch's independent placeholder is checked atomically by beginLocalAttempt before entry
        if (!local && store.attemptBlocked) return@withLock result("attempt_blocked", now)
        val credential = store.credential() ?: return@withLock result("credential_required", now)
        credential.use {
            if (!DeviceCredential.valid(it.kind, it.value)) return@withLock result("credential_unavailable", now)
            var targetReady = false
            // When the credential page is not recognized, try each in order, giving one polling cycle after each step before re-scanning:
            // make up the dismiss skipped at the start -> panel action without touch injection (dismiss on AOSP under-display-fingerprint devices switches to a fingerprint-only page,
            // which pulls up the password page directly; when the lock screen syncs touches to the dynamic wallpaper a targeted touch would be rejected) -> generic swipe up -> fallback tap.
            // When a step was not sent (no target found, injection rejected), move to the next step immediately instead of waiting in vain.
            // When the credential page was recognized from the start, navigate not at all: when focus or type cannot be determined reliably, report the reason instead of switching away the page the user brought up.
            val navigation = ArrayDeque<Pair<String, suspend () -> Boolean>>()
            if (!alreadyShowing) navigation.apply {
                if (panelRevealed) add("dismiss" to port::dismiss)
                add("reveal_credential_from_lockscreen" to {
                    port.revealCredentialFromLockscreen(false) { budget.hasTime() && allowed() }
                })
                add("reveal_credential" to port::revealCredential)
                add("reveal_credential_fallback" to port::revealCredentialFallback)
            }
            var lastProbe: CredentialProbe? = null
            var nextNavigationAt = budget.elapsedMillis() + pollMs
            while (!targetReady && budget.hasTime()) {
                val current = read() ?: return@withLock result("device_unavailable")
                now = current
                if (current.ready) return@withLock result("unlocked", current)
                if (!allowed()) return@withLock result("disabled", current)
                if (!current.helperAvailable) return@withLock result("helper_unavailable", current)
                if (!current.interactive || !budget.hasTime()) break
                val probe = port.probeCredential(it.kind)
                if (probe != null) lastProbe = probe
                if (!budget.hasTime()) break
                targetReady = probe?.ready == true
                // After dismiss, give the system credential page one polling cycle first; navigate only once if still unrecognized, avoiding a gratuitous swipe on an already-usable PIN page.
                if (!targetReady) {
                    if (!allowed()) return@withLock result("disabled", current)
                    if (probe != null && budget.elapsedMillis() >= nextNavigationAt) {
                        while (navigation.isNotEmpty() && budget.hasTime() && allowed()) {
                            val (name, action) = navigation.removeFirst()
                            if (navigate(name, action)) break
                        }
                        nextNavigationAt = budget.elapsedMillis() + pollMs
                    }
                    budget.pause()
                }
            }
            if (!targetReady) {
                // During the final scan round the user may have unlocked it themselves: report by the state at wrap-up
                read()?.let { now = it }
                if (now.ready) return@withLock result("unlocked", now)
                if (!allowed()) return@withLock result("disabled", now)
                val active = now.interactive && now.keyguardShowing && now.deviceLocked
                val detected = lastProbe?.detectedKind?.takeIf { active }
                val diagnostics = navigationDiagnostics() +
                    (lastProbe?.diagnostics ?: if (active) emptyList() else listOf("keyguard_not_active"))
                if (detected != null && detected != it.kind) {
                    return@withLock result("credential_kind_mismatch", now, it.kind, detected, diagnostics)
                }
                return@withLock result("unsupported_keyguard", now, keyguardDiagnostics = diagnostics)
            }
            if (!allowed()) return@withLock result("disabled", read())
            val reserved = if (local) store.beginLocalAttempt() else store.beginAttempt(it)
            if (!reserved) return@withLock result("attempt_blocked", read())
            // From now on an interruption also keeps the placeholder, with no repeated entry. Clear it only when the system is already unlocked, or keys were rejected by the system (no key got in).
            if (!allowed()) return@withLock result("disabled", read())
            if (!port.enter(it)) {
                val after = read()
                if (after?.ready == true) { store.completeAttempt(it); return@withLock result("unlocked", after) }
                // Keys rejected by the system: no credential entered the lock screen, so it does not count as possibly mistyped; withdraw the placeholder; retry normally next time after fixing the developer-options switch
                if (port.keysRefused()) { store.releaseAttempt(local); return@withLock result(KEYS_REFUSED, after) }
                return@withLock result("input_failed", after)
            }
            now = await { s -> s.ready } ?: return@withLock result("device_unavailable")
            if (now.ready) { store.completeAttempt(it); result("unlocked", now, performedUnlock = true) }
            else result("unlock_failed", now)
        }
    }

    private suspend fun prepare(local: Boolean, authorized: () -> Boolean): DeviceAccessResult? {
        val on = if (local) store.localEnabled else store.enabled
        if (!on || !authorized()) return result("disabled", read())
        val s = read() ?: return result("device_unavailable")
        if (!s.userUnlocked) return result("first_unlock_required", s)
        if (!s.helperAvailable) return result("helper_unavailable", s)
        return null
    }

    private suspend fun read(): DeviceState? = try { port.state() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
    private suspend fun await(budget: WaitBudget = WaitBudget(), previous: DeviceState? = null,
        done: (DeviceState) -> Boolean): DeviceState? {
        var latest = previous
        while (budget.hasTime()) {
            latest = read() ?: return null
            if (done(latest)) break
            budget.pause()
        }
        return latest
    }
    private suspend fun retrying(budget: WaitBudget, enabled: Boolean, allowed: () -> Boolean, action: suspend () -> Boolean): Boolean {
        while (budget.hasTime() && allowed()) {
            if (action()) return true
            if (!enabled || !allowed()) break
            budget.pause()
        }
        return false
    }

    private data class NavigationStep(val sent: Boolean, val elapsedMillis: Long, val attempts: Int)

    private inner class WaitBudget {
        private val start = monotonicMillis()
        fun elapsedMillis() = monotonicMillis() - start
        fun hasTime() = elapsedMillis() < waitMs
        suspend fun pause() {
            val remaining = waitMs - elapsedMillis()
            if (remaining > 0) delay(minOf(pollMs, remaining))
        }
    }
    private fun result(status: String, s: DeviceState? = null, storedKind: CredentialKind? = null, detectedKind: CredentialKind? = null,
        keyguardDiagnostics: List<String> = emptyList(), performedUnlock: Boolean = false) =
        DeviceAccessResult(status, s, store.enabled, store.credentialConfigured, store.attemptBlocked, storedKind, detectedKind,
            keyguardDiagnostics, performedUnlock)

    companion object {
        /** The credential page is ready, but the system rejected keys for lack of permission (no key reached the lock screen); leave no placeholder and retry normally next time. */
        const val KEYS_REFUSED = KeyInjectDenied.REASON
    }
}
