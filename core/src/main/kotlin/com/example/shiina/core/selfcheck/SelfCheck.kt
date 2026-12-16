package com.example.shiina.core.selfcheck

import com.example.shiina.core.run.record.Redactor

/**
 * One item of the compatibility self-check. The order of the values is the run order; if any entry in [needs] did not pass (failed or was skipped) this item is skipped, and the report says which one was missing.
 * [key] is the English name in the report, [timeoutMs] is how long this item may run at most (the whole self-check has its own total limit, see [SelfCheckRunner.TOTAL_BUDGET_MS]).
 */
enum class SelfCheck(val key: String, val timeoutMs: Long) {
    /** Device model, OS version, CPU architecture, memory, screen, whether wireless debugging is available, and the Shiina version. */
    DEVICE("device", 5_000),
    /** Accessibility is on and bound, notifications are allowed, battery is unrestricted. */
    PERMISSIONS("permissions", 5_000),
    /** The built-in helper is running, how it was started, how long a simple round trip takes. */
    HELPER("helper", 15_000),
    /** Shiina's virtual display can be created; from Android 14 on, whether it has its own focus. */
    VIRTUAL_DISPLAY("virtual display", 10_000),
    /** Open Shiina's own self-check page on the virtual display, then open system settings (look only, no taps), and confirm it opens on Shiina's display and not on the main screen. */
    APP_LAUNCH("app launch", 20_000),
    /** The self-check page's node tree can be read and the wanted nodes are all there; virtual display frames are neither all black nor blank. */
    SCREEN_READING("screen reading", 10_000),
    /** Tap, type English and Chinese, scroll and go back on the self-check page, reading each back to check it. */
    ACTIONS("actions", 20_000),
    /** Through the dozen or so seconds the self-check page keeps moving, the virtual display frames keep changing and the node tree stays readable. */
    STAYS_ALIVE("stays alive", 25_000),
    /** The top task on the main screen does not change from start to finish. */
    MAIN_SCREEN("main screen", 5_000),
    /** The built-in browser opens a local page (no network), reads the text, taps a button and checks it. */
    BROWSER("browser", 15_000),
    /** Runs `echo ok` and one line of Python in the sandbox (arm64 only; an unprepared runtime counts as partial, nothing is installed on the spot). */
    SANDBOX("sandbox", 20_000),
    /** How many other users that can open the apps inside (clones, work profile) there are; count only, no app list, private space excluded. */
    APP_COPIES("app copies", 10_000),
    ;

    /** The number in the report, starting at 1. */
    val number: Int get() = ordinal + 1

    /** The items that must pass first. */
    val needs: List<SelfCheck>
        get() = when (this) {
            DEVICE, PERMISSIONS, BROWSER, SANDBOX -> emptyList()
            HELPER -> listOf(DEVICE)
            VIRTUAL_DISPLAY -> listOf(HELPER)
            APP_LAUNCH -> listOf(PERMISSIONS, VIRTUAL_DISPLAY)
            SCREEN_READING -> listOf(APP_LAUNCH)
            ACTIONS -> listOf(SCREEN_READING)
            STAYS_ALIVE -> listOf(SCREEN_READING)
            MAIN_SCREEN -> listOf(VIRTUAL_DISPLAY)
            APP_COPIES -> listOf(HELPER)
        }
}

enum class CheckStatus {
    Pending, Running, Pass, Partial, Fail, Skipped;

    /** Passed: usable, or partly usable. Items depending on it still run. */
    val passed: Boolean get() = this == Pass || this == Partial

    /** A conclusion has been reached (it no longer changes). */
    val final: Boolean get() = this != Pending && this != Running
}

/**
 * Which situation the one-liner shown to the user describes (the UI picks localized text by it; it is not written into the report). All are generic: the cause plus the next step that can be taken.
 */
enum class Advice {
    /** The OS version is below Android 12, so phone control is unavailable. */
    PhoneTooOld,
    /** No wireless debugging in the OS: start over USB from a computer instead. */
    NoWirelessDebugging,
    /** This environment has neither developer options nor wireless debugging, so apps on the phone cannot be controlled; chat, web, files and calculation still work. */
    PhoneControlUnavailable,
    /** Accessibility is off. */
    TurnOnAccessibility,
    /** Accessibility is on but not running: turn it off and on again. */
    RestartAccessibility,
    /** Notifications are not allowed: progress and "needs you" alerts are not seen. */
    AllowNotifications,
    /** The battery is restricted: the background process may be stopped. */
    AllowBattery,
    /** The built-in helper is not running: finish phone control setup first. */
    SetUpPhoneControl,
    /** The virtual display cannot be created. */
    DisplayFailed,
    /** The helper runs as root (uid 0): Android does not let root create a virtual display, start the helper as shell. */
    RootHelper,
    /** Below Android 14 the virtual display has no focus of its own, so the main screen's input focus may briefly be lost during background operation. */
    FocusShared,
    /** The page did not open on Shiina's display. */
    LaunchFailed,
    /** System settings opened on the main screen. */
    OpenedOnMainScreen,
    /** System settings are in use on your main screen, so this step did not open it. */
    SettingsInUse,
    /** The node tree cannot be read or nodes are missing. */
    ReadFailed,
    /** Frames are all black or blank. */
    BlankFrames,
    /** Tap, typing, scroll or back did not take effect. */
    ActionFailed,
    /** Key presses such as back were refused by the system: the built-in helper lacks the permission to inject keys (the debugging security switch in developer options is off, #1107). The UI attaches the per-vendor fix. */
    KeyInjectDenied,
    /** The virtual display's frames stop moving after a while. */
    FramesStopped,
    /** The top task on the main screen changed. */
    MainScreenChanged,
    /** No usable WebView in the OS. */
    NoWebView,
    /** The built-in browser did not read or tap successfully. */
    WebFailed,
    /** The sandbox exists only on arm64 phones. */
    SandboxUnsupported,
    /** The runtime is not prepared yet. */
    SandboxNotPrepared,
    /** The command did not produce the expected result. */
    SandboxFailed,
    /** This item timed out. */
    TimedOut,
    /** This item errored. */
    Error,
    /** The whole self-check ran out of time. */
    OutOfTime,
    /** The user cancelled. */
    Cancelled,
}

/**
 * The conclusion of one finished item. [detail] is the one line of fact written into the report (English, no personal data: no account, no app list, no user content, no serial number);
 * [advice] lets the UI show one plain localized sentence; usually empty when the item passes.
 */
data class CheckOutcome(val status: CheckStatus, val detail: String, val advice: Advice? = null) {
    companion object {
        fun pass(detail: String) = CheckOutcome(CheckStatus.Pass, detail)
        fun partial(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Partial, detail, advice)
        fun fail(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Fail, detail, advice)
        fun skipped(detail: String, advice: Advice? = null) = CheckOutcome(CheckStatus.Skipped, detail, advice)
    }
}

/**
 * Output attached when a command fails: an exit code alone does not show the cause. Used only for the output of the fixed commands the self-check runs itself;
 * an exception's message still does not go into the report (it may carry personal data), only the class name is recorded.
 * First redacted by the run-record rules (API keys, Bearer and so on), whitespace squeezed into one line, keeping at most the last [MAX_TAIL] characters (errors are usually at the end).
 */
object SelfCheckDiagnostics {
    const val MAX_TAIL = 200
    private val SPACES = Regex("\\s+")

    fun tail(text: String?, max: Int = MAX_TAIL): String? {
        val line = text?.let(Redactor::text)?.replace(SPACES, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (line.length <= max) return line
        var start = line.length - max
        // when the start falls inside a surrogate pair, step one further so no half character is left
        if (line[start].isLowSurrogate() && line[start - 1].isHighSurrogate()) start++
        return "…" + line.substring(start)
    }
}

/** The current state of one item: not run yet, running, or a conclusion; [blockedBy] is the item that failed and made this one skip. */
data class CheckResult(
    val check: SelfCheck,
    val status: CheckStatus = CheckStatus.Pending,
    val detail: String = "",
    val advice: Advice? = null,
    val blockedBy: SelfCheck? = null,
    val durationMs: Long = 0,
)

/**
 * Device facts in the report header, all from public system interfaces; no serial number, account or anything else that identifies a person.
 * [wirelessDebugging] whether the OS has wireless debugging, null when it cannot be read reliably; [developerOptionsPage] whether the OS can open the developer options page, null when unknown.
 * [phoneControlUnavailable] is whether this environment has no way to start the helper (the same decision as the onboarding page).
 */
data class DeviceFacts(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val abis: List<String>,
    val ramBytes: Long,
    val screenWidth: Int,
    val screenHeight: Int,
    val wirelessDebugging: Boolean?,
    val appVersion: String,
    val appBuild: String,
    val developerOptionsPage: Boolean? = null,
    val phoneControlUnavailable: Boolean = false,
    /** OS skin and version ([com.example.shiina.core.device.DeviceProfile.rom]); omitted when not given. */
    val rom: String? = null,
) {
    /** Model: written without the manufacturer when the model already contains the manufacturer name. */
    val modelName: String get() = if (model.startsWith(manufacturer, ignoreCase = true)) model.trim() else "$manufacturer $model".trim()

    val arm64: Boolean get() = ARM64 in abis

    companion object {
        const val ARM64 = "arm64-v8a"
        /** Minimum OS version for phone control (Android 12). */
        const val MIN_PHONE_SDK = 31
        /** From Android 14 on the virtual display can have its own focus. */
        const val OWN_FOCUS_SDK = 34
    }
}

/**
 * The Android capabilities the self-check needs. The UI-side implementation lives in the app; unit tests substitute a fake.
 * Every item may be interrupted by a timeout or a user cancellation and must stop promptly; errors may be thrown directly, and the running side records a failure.
 */
interface SelfCheckPort {
    /** The facts of the first item "device" (read-only system interfaces, fast). */
    suspend fun facts(): DeviceFacts

    /** Run one item (other than [SelfCheck.DEVICE]; that one is judged by [facts]). */
    suspend fun check(check: SelfCheck): CheckOutcome

    /** Release everything held during the run (virtual display, self-check page, web tab, helper connection). Called after finishing, on cancellation and on error, possibly more than once. */
    suspend fun release()
}
