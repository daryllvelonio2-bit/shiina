package com.example.shiina.core.device.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Run one command under a shell identity over the paired wireless-debugging connection and return its output. Throw when the connection drops. */
fun interface ShellCommandRunner {
    suspend fun exec(command: String): String
}

/**
 * Phone-operation capabilities: on by default (Shiina restores them itself when a connection is available), each switchable off in Settings, all withdrawn together on unpairing.
 * [RestoreAfterReboot] and [AutoWirelessDebugging] share the same modify-system-settings permission (used only to turn on wireless debugging),
 * so both must be off before it is withdrawn.
 */
enum class RecoveryCapability {
    Accessibility, BatteryWhitelist, RestoreAfterReboot,
    /** Turn on wireless debugging for the user when the built-in helper must restart but wireless debugging is off (see [WirelessDebuggingAutoOn]). */
    AutoWirelessDebugging;

    /** Needs the modify-system-settings permission. */
    val writesSecureSettings: Boolean get() = this == RestoreAfterReboot || this == AutoWirelessDebugging
}

/**
 * Each capability's two facts are recorded separately: [applied] is what Shiina has already turned on for the user in the system and is currently in effect;
 * [declined] is what the user turned off by hand and is never auto-turned-on again. Neither side means "never touched", which counts as on by default.
 */
data class RecoveryConsent(
    val applied: Set<RecoveryCapability> = emptySet(),
    val declined: Set<RecoveryCapability> = emptySet(),
) {
    /** Whether the user wants this item: yes unless turned off by hand (the switch shows exactly this). */
    fun wants(c: RecoveryCapability): Boolean = c !in declined

    fun isApplied(c: RecoveryCapability): Boolean = c in applied

    /** Items the user wants but not yet in effect: restore them as soon as a connection is available. */
    val pending: List<RecoveryCapability> get() = RecoveryCapability.entries.filter { wants(it) && !isApplied(it) }

    fun chose(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(declined = if (on) declined - c else declined + c)

    fun withApplied(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(applied = if (on) applied + c else applied - c)
}

interface RecoveryConsentStore {
    val consent: StateFlow<RecoveryConsent>
    fun save(consent: RecoveryConsent)
}

sealed interface PermissionResult {
    data object Done : PermissionResult
    /** Phone operation is not set up yet; no usable connection. */
    data object NoRunner : PermissionResult
    /** [detail] is the system's reason (which command, what the system said), carried through to the settings page and diagnostics. */
    data class Failed(val detail: String) : PermissionResult
}

/** The shell commands for these capabilities (stock pm / cmd deviceidle / settings syntax). */
object PermissionCommands {
    const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
    const val READ_ACCESSIBILITY = "settings get secure enabled_accessibility_services"
    const val EXIT_MARK = "__shiina_exit="

    fun accessibilityService(pkg: String): String {
        // The package name (applicationId) may carry a suffix (a side-by-side install version) while the service class stays in the app's namespace: shorthand when the package name prefixes the class name, full class name otherwise
        val service = "com.example.shiina.a11y.AnyAppAccessibilityService"
        return "$pkg/${if (service.startsWith("$pkg.")) service.removePrefix(pkg) else service}"
    }
    fun grantWriteSecureSettings(pkg: String) = "pm grant $pkg $WRITE_SECURE_SETTINGS"
    fun revokeWriteSecureSettings(pkg: String) = "pm revoke $pkg $WRITE_SECURE_SETTINGS"
    fun whitelistAdd(pkg: String) = "cmd deviceidle whitelist +$pkg"
    fun whitelistRemove(pkg: String) = "cmd deviceidle whitelist -$pkg"

    /** Write back the whole accessibility-service list. When empty, delete the setting and turn the master switch off rather than leaving an empty string. */
    fun writeAccessibility(list: String): List<String> =
        if (list.isEmpty()) listOf("settings delete secure enabled_accessibility_services", "settings put secure accessibility_enabled 0")
        else listOf("settings put secure enabled_accessibility_services ${quote(list)}", "settings put secure accessibility_enabled 1")

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** exec service exposes no exit code: append a marker line at the end of the output. pm and cmd failures mostly say one line in the output, so output presence alone cannot be judged. */
    fun checked(command: String): String = "$command 2>&1; echo $EXIT_MARK\$?"

    fun exitCode(output: String): Int? =
        output.lineSequence().map { it.trim() }.lastOrNull { it.startsWith(EXIT_MARK) }?.removePrefix(EXIT_MARK)?.toIntOrNull()

    /**
     * Human-readable reason on command failure: strip the exit-code marker and Java stack traces (pm failures dump the whole trace), joining the remaining lines into one;
     * report the exit code when nothing was said at all.
     */
    fun reason(output: String): String =
        output.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith(EXIT_MARK) && !it.startsWith("at ") && !it.startsWith("... ") }
            .joinToString(" ")
            .ifEmpty { "exit ${exitCode(output)}" }
}

/** `enabled_accessibility_services` is a colon-separated list of component names; component names come in "package/.ClassName" and "package/fully.qualified.ClassName" forms. */
object AccessibilityList {
    fun entries(raw: String?): List<String> {
        val v = raw?.trim().orEmpty()
        if (v == "null") return emptyList() // `settings get` outputs null for a never-written setting
        return v.split(':').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun contains(raw: String?, component: String): Boolean = entries(raw).any { same(it, component) }

    fun with(raw: String?, component: String): String {
        val list = entries(raw)
        return (if (list.any { same(it, component) }) list else list + component).joinToString(":")
    }

    fun without(raw: String?, component: String): String = entries(raw).filterNot { same(it, component) }.joinToString(":")

    private fun same(a: String, b: String) = expand(a) == expand(b)

    private fun expand(c: String): String {
        if ('/' !in c) return c
        val pkg = c.substringBefore('/')
        val cls = c.substringAfter('/')
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else c
    }
}

/**
 * Turn these capabilities on or off per the user's choices. All rely on the paired connection (shell identity) to change system settings; [runner] null means no usable connection yet.
 * The user's choices ([RecoveryConsent.declined]) and what is in effect in the system ([RecoveryConsent.applied]) are recorded separately:
 * an on-choice is recorded even with no connection and restored by [applyPending]; on command failure both stay as they were and the UI shows truthfully.
 * Entry points run serially, so auto-restoration and user switch-toggling never interleave.
 */
class RecoveryPermissions(
    private val runner: () -> ShellCommandRunner?,
    private val store: RecoveryConsentStore,
    private val packageName: String,
) {
    private val lock = Mutex()
    private val _autoFailed = MutableStateFlow<Map<RecoveryCapability, String>>(emptyMap())

    /** Items that failed to auto-restore and the system's reason (not disturbing the user, one line under the item on the settings page); removed after a later success. */
    val autoFailed: StateFlow<Map<RecoveryCapability, String>> = _autoFailed.asStateFlow()

    /** The user toggles a switch: on executes directly with no confirmation; off withdraws at once and records "turned off by the user by hand". */
    suspend fun set(capability: RecoveryCapability, on: Boolean): PermissionResult = lock.withLock {
        val now = store.consent.value
        val shell = runner()
        if (shell == null) {
            return@withLock when {
                // Record the want first; auto-restore when a connection is available; the UI hint says finish setup first
                on -> PermissionResult.NoRunner.also { store.save(now.chose(capability, true)) }
                // Never was in effect, nothing to withdraw
                !now.isApplied(capability) -> PermissionResult.Done.also { store.save(now.chose(capability, false)) }
                else -> PermissionResult.NoRunner
            }
        }
        val result = run(shell, listOf(capability), on)
        if (result == PermissionResult.Done) {
            store.save(store.consent.value.chose(capability, on).withApplied(capability, on))
            _autoFailed.update { it - capability }
        }
        result
    }

    /**
     * Called when a connection just becomes available: turn on the items the user did not turn off and that are not yet in effect. Pops nothing up; failures go into [autoFailed],
     * retried next time a connection is available. Do nothing with no connection.
     */
    suspend fun applyPending(): PermissionResult = lock.withLock {
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        var failure: PermissionResult? = null
        for (c in store.consent.value.pending) {
            val r = run(shell, listOf(c), on = true)
            if (r == PermissionResult.Done) store.save(store.consent.value.withApplied(c, true))
            else if (failure == null) failure = r
            _autoFailed.update { if (r is PermissionResult.Failed) it + (c to r.detail) else it - c }
        }
        failure ?: PermissionResult.Done
    }

    /** Watch built-in-helper status continuously: every transition to Running (connection just available) triggers [applyPending]. */
    suspend fun applyWhenRunning(status: Flow<BuiltinShellStatus>) {
        status.collect { state ->
            if (state == BuiltinShellStatus.Running) applyPending()
        }
    }

    /**
     * Used on unpairing: withdraw everything Shiina turned on here, plus the modify-system-settings permission (withdrawn once regardless of record, which is harmless when absent).
     * Accessibility or whitelist entries the user enabled in the system themselves were not granted here and stay untouched. "In effect" is cleared regardless of outcome: with pairing gone these capabilities no longer take effect;
     * the user's choices are kept: on re-pairing, items not turned off auto-turn on again, and hand-turned-off items stay off.
     */
    suspend fun revokeAll(): PermissionResult = lock.withLock {
        val now = store.consent.value
        // The modify-system-settings permission is shared by two items; withdraw once: keep only the RestoreAfterReboot entry
        val granted = now.applied.filterNot { it.writesSecureSettings }.toSet() + RecoveryCapability.RestoreAfterReboot
        store.save(now.copy(applied = emptySet()))
        _autoFailed.value = emptyMap()
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        run(shell, granted.toList(), on = false)
    }

    /**
     * Restart Shiina's accessibility service (used when the service is not running; see [AccessibilityRepair]), touching no other service:
     * add Shiina directly when absent from the list; when listed but unbound, remove it first, wait [gapMs] for the system to process, then re-read the list and add it back.
     * Removal is always followed by re-adding, even when cancelled midway, lest the service be left off; on re-add failure write back the original list and still report failure. Does not change [RecoveryConsent]: this is neither enabling nor withdrawing a capability.
     */
    suspend fun restartAccessibility(gapMs: Long): PermissionResult = lock.withLock {
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        val me = PermissionCommands.accessibilityService(packageName)
        try {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            // Absent from the list (removed by a force-stop): add directly; listed but unbound: remove and re-add so the system rebinds
            if (!AccessibilityList.contains(current, me)) return@withLock runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me)))
            val removed = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.without(current, me)))
            if (removed != PermissionResult.Done) return@withLock removed
            withContext(NonCancellable) {
                delay(gapMs)
                val now = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
                val back = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(now, me)))
                // On re-add failure write back the original list (with the master switch): better "listed but unbound" than Shiina vanishing from the list;
                // writing back is only a fallback; this run still reports re-add failure
                // (the verbatim read value carries newlines; it already had Shiina, and `with` merely tidies it into a clean list without changing content)
                if (back != PermissionResult.Done) runCatching { runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me))) }
                back
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Each item executes independently; one failure does not block the rest; return the first failure. */
    private suspend fun run(shell: ShellCommandRunner, capabilities: List<RecoveryCapability>, on: Boolean): PermissionResult {
        var failure: PermissionResult? = null
        for (c in capabilities) {
            val r = try {
                runAll(shell, commands(shell, c, on))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            if (r != PermissionResult.Done && failure == null) failure = r
        }
        return failure ?: PermissionResult.Done
    }

    private suspend fun commands(shell: ShellCommandRunner, c: RecoveryCapability, on: Boolean): List<String> = when (c) {
        RecoveryCapability.RestoreAfterReboot, RecoveryCapability.AutoWirelessDebugging -> when {
            on -> listOf(PermissionCommands.grantWriteSecureSettings(packageName))
            // The other item still needs this permission: record off only, do not withdraw
            RecoveryCapability.entries.any { it != c && it.writesSecureSettings && store.consent.value.isApplied(it) } -> emptyList()
            else -> listOf(PermissionCommands.revokeWriteSecureSettings(packageName))
        }
        RecoveryCapability.BatteryWhitelist ->
            listOf(if (on) PermissionCommands.whitelistAdd(packageName) else PermissionCommands.whitelistRemove(packageName))
        RecoveryCapability.Accessibility -> {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            val me = PermissionCommands.accessibilityService(packageName)
            PermissionCommands.writeAccessibility(if (on) AccessibilityList.with(current, me) else AccessibilityList.without(current, me))
        }
    }

    private suspend fun runAll(shell: ShellCommandRunner, commands: List<String>): PermissionResult {
        for (cmd in commands) {
            val out = shell.exec(PermissionCommands.checked(cmd))
            if (PermissionCommands.exitCode(out) != 0) return PermissionResult.Failed("$cmd: ${PermissionCommands.reason(out)}")
        }
        return PermissionResult.Done
    }
}
