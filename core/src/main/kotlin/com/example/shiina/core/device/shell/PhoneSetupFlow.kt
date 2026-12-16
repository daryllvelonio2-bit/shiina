package com.example.shiina.core.device.shell

/** The six guidance steps in their usual order; when Shiina can tap settings for the user, accessibility moves to the front (see [SetupInputs.accessibilityFirst]). */
enum class SetupStep { DeveloperOptions, UsbDebugging, Accessibility, WirelessDebugging, PairingCode, Connect }

/** [Skipped]: the user skipped this step (only accessibility can be skipped). */
enum class StepMark { Done, Current, Todo, Failed, Skipped }

enum class SetupPhase {
    /** Waiting for the user to do a step. */
    Guide,
    /** Pairing, connecting or starting: show progress. */
    Working,
    Success,
    /** Failed: [SetupView.failure] gives the reason and fix, [SetupView.suspect] points at the step most likely needing a redo. */
    Failed,
    /** This environment has no route to start a helper (see [PhoneSetupFlow.unavailable]): say so up front; offer no dead-end steps. */
    Unavailable,
}

/** Shape of the pairing notification channel: [Off] turned off so notifications cannot be sent; [Lowered] lowered by the user so it does not pop at the top of the screen, but the notification shade can still be pulled down to fill in the code. */
enum class PairingChannelHealth { Ready, Lowered, Off }

/** Where the notification side is not ready for the pairing code, which must be entered in a notification. */
enum class PairingNotifyIssue {
    /** Shiina was not allowed to post notifications (permission, or the whole-app notification switch). */
    NotificationsOff,
    /** The "Pairing" category of notifications was turned off. */
    ChannelOff,
    /** "Pairing" notifications will not pop up: does not block, only reminds. */
    NotHeadsUp,
}

/**
 * Guidance-page inputs: switches read from system settings, the user's own confirmations, and helper status.
 * Read switches are used only for auto-checking and hints, never hard-blocking: some phones cannot read them accurately, and the user tapping "I have it on already, next" ([confirmed]) proceeds.
 * [wirelessDebugging] null means this phone's switch cannot be read (do not write the setting per stock Android): do not block; treat as on and proceed.
 * [confirmed] is the steps the user said are already done; [revisit] is an earlier step the user tapped in the checklist to redo.
 * [repair] is the user tapping "Re-pair" on the settings page: even while running, return to the pairing step until the new pairing starts.
 * While [usbDebugging] is on, the helper does not stop even when Wi-Fi disconnects and the system turns wireless debugging off.
 * [accessibility] is whether Shiina's accessibility service is running: at pairing it reads the pairing code; the user may skip it ([accessibilitySkipped]) and fall back to entering the code in the notification.
 * [accessibilityFirst]: on this phone Shiina can tap system settings for the user (open developer options, open the pairing window), so accessibility moves to step one;
 * otherwise the original developer-options, USB-debugging, accessibility order, with accessibility recommended to skip.
 * [accessibilityConfirmationPending] is useful only with [accessibilityFirst]: after accessibility is on the user must still return to Shiina to confirm, after which Shiina taps onward.
 * [restrictedSettings] is whether the system may block enabling accessibility (apps not installed from a store must first allow restricted settings in app info).
 * [notificationsAllowed] and [pairingChannel] decide whether the pairing code can be entered in a notification.
 * The next three decide whether to offer "Switch to computer start" (see [SetupView.usbFallback]):
 * [wirelessMissing] is whether wireless debugging does not exist in the system at all (stock always writes this setting at boot, so unreadable means the feature is absent);
 * [stallMs] is how long without progress at wireless debugging, pairing (pairing window not found yet), or auto-connect (see [PhoneSetupFlow.stallPoint]);
 * [usbAsked] is whether the user tapped "Cannot find wireless debugging?", or the card has already appeared (once shown it is never withdrawn, lest it flicker in and out).
 * [restart] is what the helper relies on to come back after stopping (see [HelperRestart]): started only ever by the USB start command, wireless debugging and pairing count as skipped,
 * and when the helper stops it stays at the connect step saying it stopped and giving the command, without falling back to the wireless-debugging step.
 * [developerSettingsMissing] is whether the Developer options page cannot be opened in the system (the skipped-to Intent has no page): together with [wirelessMissing]
 * the user can turn on neither USB debugging nor wireless debugging; see [PhoneSetupFlow.unavailable].
 */
data class SetupInputs(
    val developerOptions: Boolean,
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
    val discovery: PairingDiscovery = PairingDiscovery.Idle,
    val notificationsAllowed: Boolean = true,
    val pairingChannel: PairingChannelHealth = PairingChannelHealth.Ready,
    val repair: Boolean = false,
    val usbDebugging: Boolean = true,
    val accessibility: Boolean = true,
    val accessibilitySkipped: Boolean = false,
    val restrictedSettings: Boolean = false,
    val confirmed: Set<SetupStep> = emptySet(),
    val revisit: SetupStep? = null,
    val wirelessMissing: Boolean = false,
    val stalledMs: Long = 0L,
    val usbAsked: Boolean = false,
    val restart: HelperRestart = HelperRestart.None,
    val developerSettingsMissing: Boolean = false,
    val accessibilityFirst: Boolean = false,
    val accessibilityConfirmationPending: Boolean = false,
)

/** Most likely reason pairing or connection did not succeed: [step] read as off at this step; [unreadable] true means this phone simply cannot read it. */
data class SetupSuspect(val step: SetupStep, val unreadable: Boolean)

data class SetupView(
    val phase: SetupPhase,
    val marks: Map<SetupStep, StepMark>,
    /** The step to do right now (Guide and Failed); null for Working/Success. */
    val current: SetupStep?,
    val failure: BuiltinShellStatus.Failed? = null,
    /** The pairing window was found: prompt the user to enter the code in the notification. */
    val portFound: Boolean = false,
    /** Notification-side problem while at the pairing step; when [needsNotifications] is true, fix it before the code can be entered in a notification. */
    val notifyIssue: PairingNotifyIssue? = null,
    /** At the pairing step with accessibility on: Shiina reads the pairing code itself, no notification entry needed. */
    val autoRead: Boolean = false,
    /** At the accessibility step, give the entry to "allow restricted settings in app info". */
    val showAppInfo: Boolean = false,
    /** On failure, the earlier step most likely needing a redo; the UI offers a back button. */
    val suspect: SetupSuspect? = null,
    /** The current step is one the user came back to redo: the UI offers "Back to the original step". */
    val revisiting: Boolean = false,
    /** Offer the "Switch to computer start" card at the current step: wireless debugging most likely will not work, or it has stalled. Not offered on the normal path. */
    val usbFallback: Boolean = false,
    /** What the helper relies on to come back after stopping (copied from [SetupInputs.restart]): the success page's reminder and the "Switch to computer start" card wording follow it. */
    val restart: HelperRestart = HelperRestart.None,
    val canConfirmAccessibility: Boolean = false,
    /** The order of the steps in the checklist; see [PhoneSetupFlow.order]. */
    val order: List<SetupStep> = SetupStep.entries,
) {
    /** Notifications cannot be sent (not allowed, or "Pairing" notifications off): the pairing code goes in a notification, fix that first. */
    val needsNotifications: Boolean
        get() = notifyIssue == PairingNotifyIssue.NotificationsOff || notifyIssue == PairingNotifyIssue.ChannelOff
}

/**
 * The guidance page's state machine: recomputed on every input change (system-setting switches, user confirmation, helper status, pairing-window search progress); no intermediate state stored.
 * Success looks only at the helper: connected counts as set up, whatever was read earlier. Earlier steps read as done auto-check; read as not done and unconfirmed, stay at that step,
 * but the user can always tap "I have it on already, next" to proceed, so no step can deadlock.
 * When a switch reads off and was never confirmed, return to that step regardless of how the helper was before.
 */
object PhoneSetupFlow {
    /** The failure kinds that may stem from an earlier switch being off (a wrong pairing code means the pairing window is open, so it does not count). */
    private val SWITCH_RELATED = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.Unknown)

    /** Steps the user can tap back to redo: the auto-connect step has nothing for the user to do. */
    val REVISITABLE: Set<SetupStep> = SetupStep.entries.toSet() - SetupStep.Connect

    /** Steps with "I have it on already, next": these read a system switch (accessibility can also be skipped). */
    val CONFIRMABLE: Set<SetupStep> = setOf(SetupStep.DeveloperOptions, SetupStep.UsbDebugging, SetupStep.WirelessDebugging)

    /** No progress at [stallPoint] for this long, then offer "Switch to computer start". */
    const val STALL_MS = 45_000L

    /** These failure kinds mean the wireless-debugging route will not work, so offer "Switch to computer start": pairing window not found, cannot connect, a computer-started helper stopped. */
    private val USB_FAILURES = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.UsbHelperStopped)

    fun view(i: SetupInputs): SetupView {
        if (unavailable(i)) return SetupView(SetupPhase.Unavailable, SetupStep.entries.associateWith { StepMark.Todo }, null, restart = i.restart, order = order(i))
        return steps(i).let { it.copy(usbFallback = usbFallback(it, i), restart = i.restart, order = order(i)) }
    }

    /** Checklist order: with [SetupInputs.accessibilityFirst] accessibility comes first, the rest as usual. */
    fun order(i: SetupInputs): List<SetupStep> =
        if (i.accessibilityFirst) listOf(SetupStep.Accessibility) + (SetupStep.entries - SetupStep.Accessibility) else SetupStep.entries

    private fun rank(step: SetupStep, i: SetupInputs): Int = order(i).indexOf(step)

    /**
     * Whether this environment can set up phone operation: when neither the Developer options page opens nor wireless debugging exists, there is no route to start a helper
     * (USB debugging and wireless debugging both live in developer options, and a computer start also needs USB debugging). A helper already running, starting, or previously started
     * proves another route exists, so it does not count.
     */
    fun unavailable(developerSettingsMissing: Boolean, wirelessMissing: Boolean, status: BuiltinShellStatus, restart: HelperRestart): Boolean =
        developerSettingsMissing && wirelessMissing && restart == HelperRestart.None &&
            status != BuiltinShellStatus.Running && status != BuiltinShellStatus.Connecting

    fun unavailable(i: SetupInputs): Boolean =
        unavailable(i.developerSettingsMissing, i.wirelessMissing, i.status, i.restart)

    /**
     * Where stall timing counts: stuck at the wireless-debugging step, stuck at the pairing step without finding the pairing window (the system keeps having no pairing service), or auto-connecting.
     * Earlier steps are for the user to find in system settings themselves, taking however long is normal and does not count; changing place restarts the count.
     */
    fun stallPoint(v: SetupView): SetupStep? = when {
        v.phase == SetupPhase.Working -> SetupStep.Connect
        v.phase != SetupPhase.Guide -> null
        v.current == SetupStep.WirelessDebugging -> SetupStep.WirelessDebugging
        v.current == SetupStep.PairingCode && !v.portFound -> SetupStep.PairingCode
        else -> null
    }

    /**
     * Whether to offer "Switch to computer start": missing wireless debugging and the user saying they cannot find it are offered only after reaching the wireless-debugging step (a computer start also needs the first two steps done);
     * pairing/connection failures among the kinds above, or the user saying it is on while the helper reads it off; stalled at [stallPoint] beyond [STALL_MS]. Not offered at other times.
     */
    private fun usbFallback(v: SetupView, i: SetupInputs): Boolean {
        if (v.phase == SetupPhase.Success) return false
        val reachedWireless = v.phase == SetupPhase.Working || (v.current != null && v.current >= SetupStep.WirelessDebugging)
        return (reachedWireless && (i.wirelessMissing || i.usbAsked)) ||
            v.failure?.reason in USB_FAILURES ||
            (v.phase == SetupPhase.Failed && v.suspect?.step == SetupStep.WirelessDebugging) ||
            (stallPoint(v) != null && i.stalledMs >= STALL_MS)
    }

    private fun steps(i: SetupInputs): SetupView {
        val status = effectiveStatus(i.status, i.repair)
        if (status == BuiltinShellStatus.Running) return SetupView(SetupPhase.Success, marks(SetupStep.entries.size, i), null)
        val natural = natural(i, status)
        // While connecting, progress governs; when an earlier step reads off, return to that step first
        val back = i.revisit?.takeIf { it in REVISITABLE && status != BuiltinShellStatus.Connecting } ?: return natural
        val earlier = natural.phase == SetupPhase.Guide && natural.current != null && rank(natural.current, i) < rank(back, i)
        if (earlier) return natural
        // Other steps check or fail as usual; the step we were stopped at reverts to pending
        val marks = natural.marks.mapValues { (_, m) -> if (m == StepMark.Current) StepMark.Todo else m } + (back to StepMark.Current)
        return guide(back, i).copy(marks = marks, revisiting = true)
    }

    /**
     * Appearance with no redo. While connecting (including helper handover swaps and just-started waiting for handoff), progress governs and wireless debugging reading off does not fall back:
     * helpers started by a computer, and wireless debugging the user need not open when it can be turned on for them. A stopped USB-command-started helper likewise does not route to wireless debugging.
     */
    private fun natural(i: SetupInputs, status: BuiltinShellStatus): SetupView {
        if (i.accessibilityFirst && (i.accessibilityConfirmationPending || blocks(SetupStep.Accessibility, i))) return guide(SetupStep.Accessibility, i)
        if (blocks(SetupStep.DeveloperOptions, i)) return guide(SetupStep.DeveloperOptions, i)
        if (blocks(SetupStep.UsbDebugging, i)) return guide(SetupStep.UsbDebugging, i)
        if (blocks(SetupStep.Accessibility, i)) return guide(SetupStep.Accessibility, i)
        if (status == BuiltinShellStatus.Connecting) return working(i)
        if (status is BuiltinShellStatus.Failed && status.reason == BuiltinShellFailure.UsbHelperStopped) {
            return SetupView(
                SetupPhase.Failed, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                failure = status,
            )
        }
        // When a switch cannot be read, the helper's word governs; once the user confirmed, do not block
        val wirelessConfirmed = SetupStep.WirelessDebugging in i.confirmed
        val wirelessOff = !wirelessConfirmed &&
            (i.wirelessDebugging == false || (i.wirelessDebugging == null && status == BuiltinShellStatus.WirelessDebuggingOff))
        if (wirelessOff) return guide(SetupStep.WirelessDebugging, i)
        // The user says it is on, but the helper reads it off and does not connect: do not spin forever; point at which step and offer a back button
        if (status == BuiltinShellStatus.WirelessDebuggingOff && wirelessConfirmed && i.wirelessDebugging != true) {
            return SetupView(
                SetupPhase.Failed, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                suspect = SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null),
            )
        }
        return when (status) {
            BuiltinShellStatus.Running -> error("handled above")
            BuiltinShellStatus.Connecting -> error("handled above")
            // Paired with wireless debugging on but status not caught up yet: the implementation auto-connects immediately; show "Connecting" first
            BuiltinShellStatus.WirelessDebuggingOff -> working(i)
            BuiltinShellStatus.NotPaired -> guide(SetupStep.PairingCode, i)
            is BuiltinShellStatus.Failed -> {
                val step = if (status.reason.duringPairing || status.fix == BuiltinShellFix.RePair) SetupStep.PairingCode else SetupStep.Connect
                SetupView(
                    SetupPhase.Failed, marks(rank(step, i), i, current = step, mark = StepMark.Failed), step, failure = status,
                    portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
                    notifyIssue = notifyIssue(step, i),
                    autoRead = step == SetupStep.PairingCode && i.accessibility,
                    suspect = if (status.reason in SWITCH_RELATED) suspect(i) else null,
                )
            }
        }
    }

    private fun working(i: SetupInputs) = SetupView(SetupPhase.Working, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect), null)

    /** This step read as not done and the user did not confirm (accessibility may also be skipped): stop at this step. */
    private fun blocks(step: SetupStep, i: SetupInputs): Boolean =
        detected(step, i) == false && step !in i.confirmed && !(step == SetupStep.Accessibility && i.accessibilitySkipped)

    /** Whether this step, read from system settings, is done; null when unreadable or this step is not a switch. */
    fun detected(step: SetupStep, i: SetupInputs): Boolean? = when (step) {
        SetupStep.DeveloperOptions -> i.developerOptions
        SetupStep.UsbDebugging -> i.usbDebugging
        SetupStep.Accessibility -> i.accessibility
        SetupStep.WirelessDebugging -> i.wirelessDebugging
        SetupStep.PairingCode, SetupStep.Connect -> null
    }

    /** Pairing and connecting rely on developer options and wireless debugging: in order, find the first step reading off (reached here only after user confirmation) or unreadable. */
    private fun suspect(i: SetupInputs): SetupSuspect? = when {
        !i.developerOptions -> SetupSuspect(SetupStep.DeveloperOptions, unreadable = false)
        i.wirelessDebugging != true -> SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null)
        else -> null
    }

    private fun guide(step: SetupStep, i: SetupInputs) = SetupView(
        SetupPhase.Guide, marks(rank(step, i), i, current = step), step,
        portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
        notifyIssue = notifyIssue(step, i),
        autoRead = step == SetupStep.PairingCode && i.accessibility,
        showAppInfo = step == SetupStep.Accessibility && i.restrictedSettings,
        canConfirmAccessibility = step == SetupStep.Accessibility && i.accessibilityFirst && i.accessibilityConfirmationPending && i.accessibility,
    )

    private fun notifyIssue(step: SetupStep, i: SetupInputs): PairingNotifyIssue? = when {
        step != SetupStep.PairingCode -> null
        !i.notificationsAllowed -> PairingNotifyIssue.NotificationsOff
        i.pairingChannel == PairingChannelHealth.Off -> PairingNotifyIssue.ChannelOff
        i.pairingChannel == PairingChannelHealth.Lowered -> PairingNotifyIssue.NotHeadsUp
        else -> null
    }

    /** The two steps never taken when the helper was started only by the USB start command. */
    private val WIRELESS_STEPS = setOf(SetupStep.WirelessDebugging, SetupStep.PairingCode)

    /** After the first [done] steps are done (skipped accessibility, and wireless debugging and pairing untaken under a USB start count as skipped), mark [current] with [mark], the rest pending. */
    private fun marks(done: Int, i: SetupInputs, current: SetupStep? = null, mark: StepMark = StepMark.Current): Map<SetupStep, StepMark> =
        SetupStep.entries.associateWith { s ->
            val before = rank(s, i) < done
            when {
                before && s == SetupStep.Accessibility && !i.accessibility && s !in i.confirmed -> StepMark.Skipped
                before && s in WIRELESS_STEPS && (i.restart == HelperRestart.UsbCommand || i.restart == HelperRestart.LocalPort) -> StepMark.Skipped
                before -> StepMark.Done
                s == current -> mark
                else -> StepMark.Todo
            }
        }

    /** At "Re-pair", before pairing starts ([BuiltinShellStatus.Connecting]) the helper counts as not yet paired whether or not it is running. */
    fun effectiveStatus(status: BuiltinShellStatus, repair: Boolean): BuiltinShellStatus =
        if (repair && status !is BuiltinShellStatus.Connecting) BuiltinShellStatus.NotPaired else status
}
