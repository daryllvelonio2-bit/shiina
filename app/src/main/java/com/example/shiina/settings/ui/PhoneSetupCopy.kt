package com.example.shiina.settings.ui

import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellFix
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.HelperRestart
import com.example.shiina.core.device.shell.RootGrant
import com.example.shiina.core.device.shell.SetupStep
import com.example.shiina.core.device.shell.SetupSuspect
import com.example.shiina.ui.components.ValueTone

/**
 * Plain-English copy for the phone-control wizard, settings rows and pairing
 * notifications (pure functions, JVM-testable). Adapted from Shiina's
 * PhoneSetupCopy; Shiina has no i18n table for these strings yet, so they
 * live here as constants instead of `R.string` lookups.
 */
object PhoneSetupCopy {
    const val TITLE = "Set up phone control"
    const val INTRO_SHORT = "Pair once and Shiina connects by itself from then on — no computer needed."
    const val INTRO_USB = "No Wireless debugging on this phone: start once from a computer (USB), then Shiina continues on its own."

    /** Guide footer by transport: a USB-only phone must not be told “no computer needed”. */
    fun intro(wirelessMissing: Boolean): String = if (wirelessMissing) INTRO_USB else INTRO_SHORT

    /** Steps that only exist when Wireless debugging itself exists. */
    private val WIRELESS_ONLY_STEPS = setOf(SetupStep.WirelessDebugging, SetupStep.PairingCode, SetupStep.Connect)

    /**
     * “Step n of total” over only the steps this phone requires: wireless-only
     * steps are dropped on a USB-only phone, so the label never promises steps
     * it does not have. Null when [at] is not a required step.
     */
    fun requiredProgress(order: List<SetupStep>, wirelessMissing: Boolean, at: SetupStep): String? {
        val required = if (wirelessMissing) order.filter { it !in WIRELESS_ONLY_STEPS } else order
        val idx = required.indexOf(at)
        return if (idx < 0) null else progress(idx + 1, required.size)
    }
    const val BAR_TITLE = "Phone control"
    const val UNAVAILABLE = "This environment can't operate the apps on your phone; chat, web, files and calculations work as usual."
    const val UNAVAILABLE_REASON = "Phone control needs Android's Developer options and Wireless debugging, and neither is available here."
    fun progress(n: Int, total: Int): String = "Step $n of $total"
    const val LATER = "Not now"
    const val START_USING = "Start using Shiina"
    const val SUCCESS_DONE = "Done"
    const val SUCCESS_LINE = "Phone control is ready"
    const val SUCCESS_SUB = "Shiina can now use apps for you"

    data class StepCopy(val title: String, val body: String, val action: String?, val done: String, val brief: String)

    fun step(s: SetupStep): StepCopy = when (s) {
        SetupStep.DeveloperOptions -> StepCopy(
            "Turn on Developer options",
            "In Settings › About phone, tap “Build number” 7 times.",
            "Open About phone", "On", "Tap “Build number” 7 times in “About phone”",
        )
        SetupStep.UsbDebugging -> StepCopy(
            "Turn on USB debugging",
            "In Developer options, turn on “USB debugging”. Leave the other switches alone.",
            "Open Developer options", "On", "Keeps working without Wi-Fi",
        )
        SetupStep.Accessibility -> StepCopy(
            "Turn on accessibility",
            "You can skip this — Shiina turns it on after pairing.",
            "Turn on", "On", "Shiina reads the pairing code itself",
        )
        SetupStep.WirelessDebugging -> StepCopy(
            "Turn on Wireless debugging",
            "On Wi-Fi, turn on “Wireless debugging” in Developer options.",
            "Open Developer options", "On", "Just be on Wi-Fi; no internet needed",
        )
        SetupStep.PairingCode -> StepCopy(
            "Pair with a code",
            "In “Wireless debugging”, tap “Pair device with pairing code”.",
            "Open Wireless debugging", "Paired", "Enter the 6-digit code, only once",
        )
        SetupStep.Connect -> StepCopy(
            "Connect automatically",
            "Once paired, Shiina connects and gets ready by itself in a few seconds.",
            null, "Connected", "Connects by itself after pairing",
        )
    }

    const val ACCESSIBILITY_SKIP = "Skip"
    const val ACCESSIBILITY_SKIPPED = "Skipped"
    const val ACCESSIBILITY_SKIP_MANUAL = "Skip, set up myself"
    const val DEV_MANUAL = "I'll do it myself"
    const val TROUBLE = "Having trouble?"
    const val APP_INFO = "Can't turn it on? Allow restricted settings in App info first"
    const val AUTO_READ_HINT = "When the code appears, wait a few seconds — Shiina reads it itself."
    val AUTO_READ_FALLBACK: String get() = "Nothing after a few seconds? Swipe down and enter the code in “$NOTIFY_ENTER_TITLE”"
    val NOTIFY_GUIDE: List<String> get() = listOf(
        "Tap “Pair device with pairing code”",
        "Shiina's notification pops up at the top of the screen; if not, swipe down to open the notification shade",
        "Tap “$NOTIFY_ACTION” and type the 6 digits",
    )
    const val TURNED_ON_NEXT = "It's on, next"
    const val REVISIT_BACK = "Back to where I was"
    const val REVISIT_NOTE = "Tap any step above to go back and redo it."

    fun suspect(s: SetupSuspect): String = when {
        s.step == SetupStep.DeveloperOptions -> "Shiina reads “Developer options” as off (some phones report it wrong). Go back and make sure it's on."
        s.unreadable -> "This phone doesn't let Shiina read the “Wireless debugging” switch. Go back and make sure it's on and you're on Wi-Fi."
        else -> "“Wireless debugging” seems to be off: Shiina reads it as off. Go back and make sure it's on and you're on Wi-Fi."
    }

    fun goBackTo(s: SetupStep): String = "Back to “${step(s).title}”"
    const val PORT_FOUND = "Found the pairing window. Enter the code in the notification."
    const val NEED_NOTIFICATIONS = "The pairing code goes into a notification, so allow Shiina's notifications first."
    const val ALLOW_NOTIFICATIONS = "Allow notifications"
    val PAIRING_CHANNEL_OFF: String get() = "The pairing code goes into a notification, so turn on Shiina's “$CHANNEL_NAME” notifications first."
    val OPEN_PAIRING_CHANNEL: String get() = "Turn on “$CHANNEL_NAME” notifications"
    val PAIRING_LOWERED: String get() = "Shiina's “$CHANNEL_NAME” notifications won't pop up at the top of the screen now. Turn on “Pop on screen” so you can enter the code right over the pairing window; otherwise swipe down to the notification shade to enter it."
    const val HEADS_UP_LOWERED = "“Needs you” and “Task results” notifications won't pop up now, so you may miss when you're needed. You can continue, or turn them on now."
    const val OPEN_HEADS_UP = "Turn on pop-ups"
    const val MANUAL_TOGGLE = "Enter code manually"
    const val MANUAL_HINT = "The pairing window closes when you leave it. Use split screen to see the code and type here at the same time."
    const val CODE_LABEL = "6-digit pairing code"
    const val PORT_LABEL = "The number after the colon in “IP address & port” in the pairing window"
    const val PORT_HINT = "Only needed if Shiina can't find the pairing window"
    const val SUBMIT = "Pair"
    const val CODE_INVALID = "Enter 6 digits"
    const val PORT_INVALID = "That number isn't right"
    const val WORKING = "Pairing and connecting, just a few seconds"
    const val SCANNING_PORTS = "Looking for the Wireless debugging port on this phone…"
    const val CONNECT_PORT_LABEL = "Enter the Wireless debugging port"
    const val CONNECT_PORT_HINT = "On the “Wireless debugging” page, the number after the colon in “IP address & port”, e.g. 41235"
    const val CONNECT_PORT_SUBMIT = "Connect"

    fun successNote(restart: HelperRestart): String = when (restart) {
        HelperRestart.UsbCommand -> "Keep USB debugging on. The helper was started with the USB command. On most phones it keeps running after you unplug the cable; if it stops, plug in and run the command again. After a phone restart, open Shiina once and run the command again."
        HelperRestart.LocalPort -> "Keep USB debugging on. Until the phone restarts, Shiina restarts the helper by itself if it stops or after Shiina updates — no cable needed. After a phone restart, open Shiina once, plug in and run the command again."
        HelperRestart.Shizuku -> "Started via Shizuku. Works on mobile data without Wi-Fi; after a phone restart, start Shizuku again and Shiina reconnects automatically."
        HelperRestart.Wireless, HelperRestart.None -> "Keep USB debugging on. After a restart, turn on Wireless debugging and Shiina reconnects automatically."
    }

    const val USB_ASK = "Can't find Wireless debugging?"
    const val USB_TITLE = "Can't use Wireless debugging on this phone? Start from a computer instead"
    const val USB_BODY = "Plug the phone into a computer with a USB cable and run this command on the computer (any other way to run this adb command for the phone works too). Run it again after the phone restarts."
    const val USB_COPY = "Copy"
    const val USB_COPIED = "Command copied"

    fun usbCard(restart: HelperRestart): Pair<String, String> =
        if (restart == HelperRestart.UsbCommand || restart == HelperRestart.LocalPort) {
            "Run the start command again" to "Plug the phone into a computer with a USB cable and run this command on the computer (any other way to run this adb command for the phone works too). If the phone then asks “Allow USB debugging?”, tick “Always allow” and tap Allow: until the phone restarts, it keeps working after you unplug, and if the helper stops or Shiina updates, Shiina starts it again by itself. After a restart, plug in and run the command again. On the few phones where this doesn't work, plug in and run the command again whenever it stops."
        } else {
            USB_TITLE to USB_BODY
        }

    fun trouble(s: SetupStep, assistedDeveloper: Boolean, autoRead: Boolean): List<String> = when (s) {
        SetupStep.DeveloperOptions ->
            if (assistedDeveloper) listOf("If asked to verify your screen lock, enter it as usual")
            else listOf("Can't find “Build number”? Try About phone › Software information", "If asked to verify your screen lock, enter it as usual")
        SetupStep.UsbDebugging -> listOf("Tap “OK” when asked", "No cable needed; once on, Shiina keeps working without Wi-Fi")
        SetupStep.Accessibility -> listOf("“App is obscuring a permission request”? Close other apps' floating windows or bubbles")
        SetupStep.WirelessDebugging -> listOf("When asked, tap “Allow” and tick “Always allow on this network”", "No internet needed, just Wi-Fi")
        SetupStep.PairingCode -> if (autoRead) listOf(AUTO_READ_FALLBACK) else emptyList()
        SetupStep.Connect -> emptyList()
    }

    data class FailureCopy(val title: String, val body: String)

    fun failure(f: BuiltinShellFailure): FailureCopy = when (f) {
        BuiltinShellFailure.WrongCode -> FailureCopy(
            "Wrong or expired pairing code",
            "The code changes each time the pairing window opens. Tap “Pair device with pairing code” again and enter the new 6 digits.",
        )
        BuiltinShellFailure.PairingWindowClosed -> FailureCopy(
            "The pairing window closed",
            "Keep the window showing the code open while you enter it. Open it again and retry.",
        )
        BuiltinShellFailure.NoWifi -> FailureCopy(
            "Not connected to Wi-Fi",
            "Shiina needs Wi-Fi to start phone control (no internet needed). It resumes by itself once you join any Wi-Fi.",
        )
        BuiltinShellFailure.WifiNotAllowed -> FailureCopy(
            "Wireless debugging isn't allowed on this Wi-Fi yet",
            "Shiina turned on Wireless debugging, but the system didn't allow it on this Wi-Fi. Turn on “Wireless debugging” once yourself; when asked, tick “Always allow on this network” and tap Allow. After that Shiina can turn it on by itself on this Wi-Fi.",
        )
        BuiltinShellFailure.ConnectFailed -> FailureCopy(
            "Couldn't connect to Wireless debugging",
            "Couldn't find the Wireless debugging port. You can: turn “Wireless debugging” off and on again, then retry; switch to a phone hotspot or your home Wi-Fi; or enter the port below.",
        )
        BuiltinShellFailure.NotLocal -> FailureCopy(
            "Wireless debugging address isn't on this phone",
            "Shiina can only connect to an address on this phone. Retry; if this keeps happening, copy the diagnostics.",
        )
        BuiltinShellFailure.AuthorizationRevoked -> FailureCopy(
            "Pairing expired",
            "The system may have revoked it after a long time unused, or it was removed. Just pair again. Turn on “Disable adb authorization timeout” in Developer options so it won't expire again.",
        )
        BuiltinShellFailure.KeyUnreadable -> FailureCopy(
            "Pairing key can't be read",
            "Shiina can no longer read the key it used for pairing. Pair again once; Shiina will make a new key and the old “shiina@…” entry in Paired devices can be removed.",
        )
        BuiltinShellFailure.HelperStartFailed -> FailureCopy(
            "Connected, but couldn't get ready",
            "Retrying usually fixes it.",
        )
        BuiltinShellFailure.UsbHelperStopped -> FailureCopy(
            "Phone helper stopped",
            "It was started with the USB start command, so it doesn't come back by itself (for example after the phone restarts). Run the command below again and phone control is back.",
        )
        BuiltinShellFailure.RootDenied -> FailureCopy(
            "Root access was denied",
            "Shiina couldn't start the phone helper with root. Tap “Retry” and allow Shiina when the permission prompt appears, or use Wireless debugging instead.",
        )
        BuiltinShellFailure.RootNoAnswer -> FailureCopy(
            "Root didn't answer",
            "Nobody answered the root permission prompt. Tap “Retry” and allow Shiina when it appears.",
        )
        BuiltinShellFailure.RootUnavailable -> FailureCopy(
            "Root is no longer available",
            "Shiina can't find su on this phone anymore. Pair Wireless debugging or start the helper from a computer instead.",
        )
        BuiltinShellFailure.RootNoShellUid -> FailureCopy(
            "This root can't start the phone helper",
            "su allowed Shiina but couldn't switch to the limited user the helper runs as. Pair Wireless debugging or start it from a computer instead.",
        )
        BuiltinShellFailure.ShizukuNotInstalled -> FailureCopy(
            "Shizuku isn't installed",
            "Install and start Shizuku, grant permission to Shiina, or switch back to Wireless debugging in Phone control.",
        )
        BuiltinShellFailure.ShizukuNotRunning -> FailureCopy(
            "Shizuku is not running",
            "Shizuku is installed, but its service is not running (for example after a phone restart). Open Shizuku to start it and tap Retry, or pair Wireless debugging in Phone control.",
        )
        BuiltinShellFailure.ShizukuPermissionNeeded -> FailureCopy(
            "Shizuku permission needed",
            "Shizuku is running, but Shiina doesn't have permission yet. Open Phone control to grant Shizuku permission, or switch to Wireless debugging.",
        )
        BuiltinShellFailure.ShizukuBindFailed -> FailureCopy(
            "Couldn't start helper via Shizuku",
            "Shizuku is running and allowed, but the phone helper didn't connect. Tap Retry, or restart Shizuku and try again.",
        )
        BuiltinShellFailure.Unknown -> FailureCopy(
            "Something went wrong",
            "Retry first; if that doesn't work, pair again.",
        )
    }

    fun fixLabel(fix: BuiltinShellFix): String = when (fix) {
        BuiltinShellFix.Retry -> "Retry"
        BuiltinShellFix.RePair -> "Pair again"
        BuiltinShellFix.OpenWifi -> "Open Wi-Fi settings"
        BuiltinShellFix.OpenWirelessDebugging -> "Turn on Wireless debugging"
        BuiltinShellFix.RunUsbCommand -> USB_COPY
    }

    const val RECONNECT = "Reconnect"
    const val ROW_TITLE = "Phone control"
    const val ROW_SUBTITLE = "Uses wireless debugging to control apps"

    fun canReconnect(s: BuiltinShellStatus): Boolean =
        s is BuiltinShellStatus.Failed &&
            s.fix == BuiltinShellFix.Retry &&
            s.reason != BuiltinShellFailure.ShizukuNotInstalled &&
            s.reason != BuiltinShellFailure.ShizukuPermissionNeeded

    fun statusValue(s: BuiltinShellStatus): Pair<String, ValueTone> = when (s) {
        BuiltinShellStatus.Running -> "Ready" to ValueTone.Ok
        BuiltinShellStatus.NotPaired -> "Not set" to ValueTone.Bad
        BuiltinShellStatus.WirelessDebuggingOff -> "Wireless debugging off" to ValueTone.Bad
        BuiltinShellStatus.Connecting -> "Connecting" to ValueTone.Plain
        is BuiltinShellStatus.Failed -> "Error" to ValueTone.Bad
    }

    fun statusLine(
        s: BuiltinShellStatus,
        usbDebugging: Boolean = true,
        rootStart: Boolean = false,
        shizukuStart: Boolean = false,
    ): String = when (s) {
        BuiltinShellStatus.Running -> when {
            shizukuStart -> SHIZUKU_RUNNING_LINE
            usbDebugging || rootStart -> "Connected and able to use apps"
            else -> "Connected; stops if Wi-Fi drops unless “USB debugging” is on"
        }
        BuiltinShellStatus.NotPaired -> "Not paired yet; set it up once before using apps"
        BuiltinShellStatus.WirelessDebuggingOff -> "Paired; connects automatically once Wireless debugging is on"
        BuiltinShellStatus.Connecting -> when {
            shizukuStart -> SHIZUKU_STARTING_LINE
            rootStart -> ROOT_STARTING_LINE
            else -> "Connecting"
        }
        is BuiltinShellStatus.Failed -> when (s.reason) {
            BuiltinShellFailure.NoWifi -> NO_WIFI_LINE
            BuiltinShellFailure.WifiNotAllowed -> "${failure(s.reason).title}; $WIFI_NOT_ALLOWED_LINE"
            BuiltinShellFailure.UsbHelperStopped, BuiltinShellFailure.RootDenied, BuiltinShellFailure.RootNoAnswer,
            BuiltinShellFailure.RootUnavailable, BuiltinShellFailure.RootNoShellUid,
            BuiltinShellFailure.ShizukuNotInstalled, BuiltinShellFailure.ShizukuNotRunning,
            BuiltinShellFailure.ShizukuPermissionNeeded, BuiltinShellFailure.ShizukuBindFailed -> failure(s.reason).body
            else -> failure(s.reason).title
        }
    }

    const val NO_WIFI_LINE = "No Wi-Fi; resumes once you join any Wi-Fi"
    const val ROOT_STARTING_LINE = "Phone helper not running; starting it with root…"
    const val SHIZUKU_STARTING_LINE = "Phone helper not running; starting it via Shizuku…"
    const val SHIZUKU_RUNNING_LINE = "Connected via Shizuku; works on Wi-Fi or mobile data"
    const val WIFI_NOT_ALLOWED_LINE = "Turn on Wireless debugging once yourself and tick “Always allow on this network”"
    const val REPAIR = "Pair again"
    const val REPAIR_SUBTITLE = "If it won't connect, or after changing phone settings"
    const val DEGRADED_LINE = "Phone control isn't ready, so Shiina can't use apps this time; web and files work as usual."
    const val DEGRADED_ACTION = "Go to settings"

    // ---------- root ----------

    const val ROOT_GROUP = "Root"
    const val ROOT_AUTO = "Automatic"
    const val ROOT_START = "Start the phone helper with root"
    const val ROOT_COMMANDS_GROUP = "Root commands"
    const val ROOT_COMMANDS = "Allow Shiina to run root commands"
    const val ROOT_COMMANDS_TITLE = "Allow root commands?"
    const val ROOT_COMMANDS_WARNING = "Root commands can change or delete anything on the phone, including other apps' data, and can leave the phone unusable. Turning this on is your permission: Shiina runs root commands without asking each time. In tasks nobody is watching or that didn't start on the phone (scheduled, from a channel or a computer), root commands that change or delete something aren't run. Turn this on only if you understand the risk."
    const val ROOT_COMMANDS_CONFIRM = "Allow"
    const val ROOT_NOTE = "Shiina found su on this phone. A helper started with root still runs as the same limited user, with the same permissions as one started over Wireless debugging."
    const val ROOT_COMMANDS_NOTE = "This is separate from starting the helper. Turning it on does not let Shiina run the helper as root; it only adds root commands to tasks."
    const val ROOT_PENDING = "Waiting for root permission… Allow Shiina in the prompt."

    fun rootEntryLine(commands: Boolean): String =
        if (commands) "Automatic helper start; root commands on" else "Automatic helper start; root commands off"

    fun rootStartLine(grant: RootGrant): String = when (grant) {
        RootGrant.Pending -> ROOT_PENDING
        RootGrant.Denied -> "Root was denied. Tap to ask again."
        RootGrant.NoAnswer -> "Root didn't answer. Tap to ask again."
        RootGrant.NoShellUid -> "This root can't switch to the limited user the helper runs as."
        RootGrant.Unknown -> "Tap to authorize. After that, Shiina starts the helper automatically whenever needed."
        RootGrant.Granted -> "Authorized. No pairing or computer needed; Shiina restarts the helper after a phone restart."
    }

    fun rootCommandsLine(on: Boolean, grant: RootGrant): String = when {
        grant == RootGrant.Pending -> ROOT_PENDING
        !on && (grant == RootGrant.Denied || grant == RootGrant.NoAnswer) -> "Root was denied, so this stays off."
        on -> "On. Read-only commands can run directly; commands that change or delete something still follow the current confirmation mode."
        else -> "Off by default. Only for tasks that need it, such as other apps' data or system files."
    }

    const val SHIZUKU_GROUP = "Shizuku"
    const val SHIZUKU_NOT_INSTALLED = "Not installed"
    const val SHIZUKU_NOT_RUNNING = "Installed · Not running"
    const val SHIZUKU_PERM_NEEDED = "Running · Permission needed"
    const val SHIZUKU_READY = "Running · Permission granted"
    const val TRANSPORT_WIRELESS = "Wireless debugging"
    const val TRANSPORT_SHIZUKU = "Shizuku"

    // ---------- notifications ----------

    const val CHANNEL_NAME = "Pairing"
    const val NOTIFY_ENTER_TITLE = "Enter pairing code"
    const val NOTIFY_ENTER_TEXT = "Type the 6 digits shown on screen here — no need to leave the pairing window"
    const val NOTIFY_WINDOW_FOUND = "Pairing window found"
    const val NOTIFY_CODE_INVALID = "Enter 6 digits, then try again"
    const val NOTIFY_ACTION = "Enter code"
    const val NOTIFY_INPUT_LABEL = "6 digits"
    const val NOTIFY_WORKING = "Pairing…"
    const val NOTIFY_DONE_TITLE = "Paired"
    const val NOTIFY_DONE_TEXT = "Phone control is set up. You can go back to Shiina now"
    const val NOTIFY_PROBLEM_TEXT = "Go back to Shiina to see how to fix it"

    fun notifyRetry(f: BuiltinShellFailure): String = when (f) {
        BuiltinShellFailure.WrongCode -> "Wrong or expired code: in the pairing window, tap “Pair device with pairing code” again to get a new code, then enter it again"
        BuiltinShellFailure.PairingWindowClosed -> "The pairing window closed or the code expired: tap “Pair device with pairing code” again to get a new code, then enter it again"
        else -> failure(f).title
    }
}
