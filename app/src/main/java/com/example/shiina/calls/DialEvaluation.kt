package com.example.shiina.calls

/**
 * One pure evaluation of "could this AI / plain call be placed right now?"
 * (checklist #43 follow-up). This is the single decision surface behind
 * three former, divergent checks:
 *
 * - the readiness page's "New outgoing AI call" row (checklist only),
 * - the outgoing form's Review card (checklist only, number length >= 3),
 * - [com.example.shiina.remoteapp.TelecomCallPort.dial] (emergency gate +
 *   number shape + AI-brief refusal + checklist + SIM selection).
 *
 * [evaluateDial] is pure: it takes the already-computed [Checklist], the
 * raw number / selected SIM, whether the call carries an AI brief, and the
 * ids of the SIMs the phone actually reported. It never touches Android,
 * Telecom, or the network, so an evaluator (human, test, or remote tool)
 * can answer "would this dial be refused, and why?" in one step without
 * placing a call — and every caller reads the same verdict.
 *
 * Guardrails are preserved exactly, in the port's original refusal order:
 * emergency numbers first (the region-aware check stays the caller's
 * first gate; the literal 911/112/999 line here is the pure fallback and
 * runs inside the number shape below), then USSD/MMI and malformed
 * numbers, AI briefs (this build has no host runtime that runs a briefed
 * conversation for phone-originated calls), phone readiness, and SIM
 * selection (unknown id, or any explicit choice when more than one SIM
 * is present — the port refuses instead of silently using the default SIM).
 */

/** Why a dial would be refused, in refusal order. [message] is user-facing. */
enum class DialBlocker(val message: String) {
    EMPTY_NUMBER("number is required"),
    TEXT_NUMBER("number must be a phone number, not text"),
    USSD_MMI("USSD/MMI codes cannot be dialled"),
    STRAY_HASH("number contains an unexpected '#'"),
    TOO_SHORT("number is too short"),
    EMERGENCY("Emergency numbers cannot be dialled from this tool"),
    AI_BRIEF_NOT_WIRED(
        "AI call briefs from remote calls are not wired yet (no host call runtime for " +
            "remote-originated calls); dial without a task from the phone's call screen instead."
    ),
    NOT_READY("Not ready to dial"),
    UNKNOWN_SIM("Unknown sim_id"),
    SIM_SELECTION_UNSUPPORTED("SIM selection is not supported by this build; omit sim_id when the default SIM is acceptable."),
}

/** The verdict of [evaluateDial]: ready to place, or the first refusal. */
sealed interface DialEvaluation {
    data object Ready : DialEvaluation

    data class Refused(val blocker: DialBlocker, val detail: String = blocker.message) : DialEvaluation
}

/**
 * Pure dial-number gate, kept byte-compatible with the port's former
 * `dialBlocker` (unit-tested in `TelecomCallPortTest`): rejects blanks,
 * letters, USSD/MMI codes (anything containing `*`, or a `#` that is not a
 * single trailing pause marker), short numbers, and the literal emergency
 * numbers. Returns the blocker, or null when the shape may be dialled.
 * The region-aware emergency check (`TelephonyManager.isEmergencyNumber`)
 * remains the caller's first gate; this is the pure fallback line.
 */
fun dialNumberBlocker(number: String): DialBlocker? {
    val trimmed = number.trim()
    if (trimmed.isEmpty()) return DialBlocker.EMPTY_NUMBER
    if (trimmed.any { it.isLetter() }) return DialBlocker.TEXT_NUMBER
    if ('*' in trimmed) return DialBlocker.USSD_MMI
    val withoutTrailingHash = trimmed.removeSuffix("#")
    if ('#' in withoutTrailingHash) return DialBlocker.STRAY_HASH
    val digits = withoutTrailingHash.filter { it.isDigit() }
    if (digits.length < 3) return DialBlocker.TOO_SHORT
    if (digits == "911" || digits == "112" || digits == "999") return DialBlocker.EMERGENCY
    return null
}

/**
 * Evaluate one dial attempt without placing it. Refusal order matches the
 * port exactly: number shape (incl. literal emergency), AI brief, phone
 * readiness, then SIM selection. [knownSimIds] are the subscription ids the
 * phone reported (empty when the SIM list is unavailable — then an explicit
 * [simId] is not refused for being "unknown", mirroring the port, which
 * only validates against a list of more than one).
 */
fun evaluateDial(
    number: String,
    simId: String?,
    hasAiBrief: Boolean,
    checklist: CallStateHolder.Checklist,
    knownSimIds: List<String>,
): DialEvaluation {
    dialNumberBlocker(number)?.let { return DialEvaluation.Refused(it) }
    if (hasAiBrief) return DialEvaluation.Refused(DialBlocker.AI_BRIEF_NOT_WIRED)
    checklist.firstBlocker?.let { blocker ->
        return DialEvaluation.Refused(DialBlocker.NOT_READY, "Not ready to dial: $blocker")
    }
    if (simId != null && knownSimIds.size > 1 && simId !in knownSimIds) {
        return DialEvaluation.Refused(DialBlocker.UNKNOWN_SIM, "Unknown sim_id $simId; pass one from shiina_call_state sims.")
    }
    if (simId != null && knownSimIds.size > 1) {
        return DialEvaluation.Refused(DialBlocker.SIM_SELECTION_UNSUPPORTED)
    }
    return DialEvaluation.Ready
}
