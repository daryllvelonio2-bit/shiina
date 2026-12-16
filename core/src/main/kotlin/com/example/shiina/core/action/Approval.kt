package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance

/**
 * An action's risk level (recorded in the approval record, so review knows the task did outward things). [Read] only looks or moves between screens; [Change] changes something on screen (tap, type);
 * [External] hands something to someone else (send, submit); [Irreversible] cannot be undone once done (pay, place order, delete); [Unknown] what was tapped is unclear.
 */
enum class ActionRisk { Read, Change, External, Irreversible, Unknown;

    /** Affects the world beyond the screen (or it is uncertain whether it does). */
    val outward: Boolean get() = this == External || this == Irreversible || this == Unknown
}

/**
 * [payment] is true when this step really spends money (payment, placing an order, or a confirmation when the screen shows an amount payable): ask the user first.
 * [ask] non-null means a step that is not on screen and that the tool declared, based on this call's parameters, must be asked about (dialing, reset/clear); when asking, also ask the user first;
 * what the user sees is that text; consent allows exactly this step and nothing else.
 */
data class Risk(val level: ActionRisk, val payment: Boolean = false, val ask: ConfirmationRequest? = null) {
    /**
     * Whether this kind of confirmation may offer "allow the same kind for the rest of this task": steps the tool declares must be asked about ([ask]) and steps that cost nothing can (such as dialing);
     * only money-spending steps are still asked every time. Allowance is per kind (action, app, object); a different object is still asked.
     */
    val taskWide: Boolean get() = ask != null && !payment
}

/**
 * The user's choice on the confirmation card: consent this once, or consent to the same kind for the rest of this task ([Task]; money-spending confirmations do not offer it, see [Risk.taskWide]);
 * same kind is defined in [com.example.shiina.core.safety.gate.ConfirmationGate.sameKind]), or decline.
 */
enum class ConfirmChoice { Once, Task, Deny;

    val approved: Boolean get() = this != Deny
}

/** Ask / autonomous: whether autonomous mode is on right now (if switched to autonomous mid-task, the running task follows it from the next step). Provided by settings; replaced with a fixed value in tests. */
fun interface ApprovalSettings {
    /** Autonomous mode: does not ask first even for payments. */
    fun autonomous(): Boolean

    companion object {
        /** Ask (default): payment and the steps the tool declares must be asked about (dialing, reset/clear, see [Risk.ask]) are asked first. */
        val ASK = ApprovalSettings { false }
    }
}

sealed interface Approval {
    /** No need to ask. */
    data object Allow : Approval
    /** Needs the user's consent this time (if a one-time consent exists, check and consume it). */
    data object Ask : Approval
    /** This run cannot ask the user for consent; the action must stop. */
    data object Deny : Approval
}

/**
 * Approval decision: a pure function. Only these kinds must be asked about: spending money (asked only on the phone), and steps the tool declares must be asked about (dialing, reset/clear, see [Risk.ask]).
 * In the owner's own tasks ([RunProvenance.ownerTask]: on the phone, the owner's private-chat channel, scheduled), an irreversible step (send a text, delete one item, hang up) is done as-is;
 * steps that must be asked about are asked on the phone, in a channel in that private chat, and for scheduled tasks via the channel bound to the owner (if unreachable, do nothing).
 * Group chats, tasks from a computer (MCP) and sub-tasks are unchanged: money-spending, must-ask and irreversible steps are not done.
 */
object ApprovalPolicy {
    fun decide(risk: Risk, run: RunProvenance = RunProvenance()): Approval = when {
        // Payment is asked about only on the phone, and only when someone is present
        risk.payment -> if (run.origin == RunOrigin.Ui && run.attendance != Attendance.Unattended) Approval.Ask else Approval.Deny
        // Group chats, computers, sub-tasks: must-ask and irreversible steps are not done; read-only, on-screen changes, and outward-but-reversible steps proceed
        !run.ownerTask -> if (risk.ask != null || risk.level == ActionRisk.Irreversible) Approval.Deny else Approval.Allow
        risk.ask == null -> Approval.Allow
        // Nobody is at the phone (an unattended phone task), so it cannot be asked; for scheduled tasks, whether it can be asked depends on whether the asking side has a bound channel
        run.origin == RunOrigin.Ui && run.attendance == Attendance.Unattended -> Approval.Deny
        else -> Approval.Ask
    }
}
