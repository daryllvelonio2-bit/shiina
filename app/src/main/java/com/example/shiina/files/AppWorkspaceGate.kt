package com.example.shiina.files

import android.content.Context
import com.example.shiina.core.cap.sandbox.WorkspaceGate
import com.example.shiina.core.cap.sandbox.WorkspaceResolution
import com.example.shiina.core.tool.AskPort
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * App implementation of the cross-workspace branch gate:
 * - own workspace / same-project workspace: direct.
 * - foreign target: consult [WorkspaceLinkStore] (permanent → branch,
 *   temporary → branch for mutations / live for reads, denied → refuse);
 *   no standing decision → ask (3 choices) with a 15 s fuse: EXPLICIT
 *   answers only grant (see [askConsent]); timeout, drift, unattended or
 *   no ask port = Denied (fail-closed, AskPort contract).
 * - mutations always land in an isolated branch copy
 *   ([BranchStore.ensureBranch]); reads after branching read the branch,
 *   before that the live owner dir.
 */
class AppWorkspaceGate(
    private val context: Context,
    override val visitor: String,
    /** This conversation's own effective workspace wire (c-<id> or p:<project>). */
    private val ownWire: () -> String,
    /** Friendly name (session title / project name) → wire, plus exact wires. */
    private val resolveName: (String) -> String?,
    /** True when a user is present to answer; unattended runs fail closed. */
    private val present: () -> Boolean = { true },
) : WorkspaceGate {

    override suspend fun resolve(targetWire: String, mutating: Boolean, ask: AskPort?): WorkspaceResolution {
        val own = ownWire()
        val target = resolveName(targetWire) ?: targetWire
        if (target == own || target == visitor) return WorkspaceResolution.Allowed(own)
        // Same-project shared workspace is already `own` (runner resolves p:).
        val links = WorkspaceLinkStore.of(context)
        val decision = links.decision(visitor, target)
        if (decision?.kind == WorkspaceAccessKind.Denied) {
            return WorkspaceResolution.Refused(
                "Access to workspace '$target' was denied by the user (remembered 30 days). " +
                    "Do not retry; tell the user, or ask them to allow it in Settings > Memory > Auto-saved / workspace links."
            )
        }
        val granted = when (decision?.kind) {
            WorkspaceAccessKind.Permanent, WorkspaceAccessKind.Temporary -> true
            null -> askConsent(target, ask)
            else -> false
        }
        if (!granted) return WorkspaceResolution.Refused(
            "The user declined access to workspace '$target'. Nothing was read or changed there. " +
                "Tell the user what you wanted to do and let them decide."
        )
        return if (mutating) {
            val targetDir = SandboxWorkspaceDirs.dirFor(context, target)
            if (!targetDir.isDirectory) {
                return WorkspaceResolution.Refused("Workspace '$target' does not exist (no files yet). Nothing was changed.")
            }
            val branch = BranchStore.ensureBranch(context, target, targetDir, visitor)
            WorkspaceResolution.Allowed(BranchStore.branchWire(target, visitor))
        } else {
            // Consistent view: once branched, reads see the branch snapshot.
            val branch = BranchStore.branchDir(context, target, visitor)
            if (branch.isDirectory) WorkspaceResolution.Allowed(BranchStore.branchWire(target, visitor))
            else WorkspaceResolution.Allowed(target)
        }
    }

    /** 3-choice consent. IMP-122: timeout DENIES (fail-closed) — a silent
     *  15s must never grant access the user did not approve; unattended /
     *  no ask port also denies. Only an explicit present-user answer grants. */
    private suspend fun askConsent(target: String, ask: AskPort?): Boolean {
        if (ask == null || !present()) return false
        val prompt = "Work in another conversation's workspace '$target'? Your changes go to a branch copy for its owner to review and merge — the original files are not touched directly."
        val options = listOf("Allow for this session only", "Link permanently (branch)", "Deny")
        val answer = withTimeoutOrNull(15_000L) { ask.awaitAnswer(prompt, options) } ?: return false
        // IMP-122: a blank/dismissed answer is not consent - deny rather
        // than falling into the permissive branch below.
        if (answer.isBlank()) return false
        val links = WorkspaceLinkStore.of(context)
        return when {
            answer.contains("permanent", ignoreCase = true) || answer.contains("link", ignoreCase = true) -> {
                links.grantPermanent(visitor, target)
                true
            }
            answer.contains("deny", ignoreCase = true) || answer.contains("don't", ignoreCase = true) || answer == "no" -> {
                links.deny(visitor, target)
                false
            }
            else -> {
                // "Allow for this session only" and any other explicit answer.
                links.grantTemporary(visitor, target)
                true
            }
        }
    }

    override fun onBranchMutation(targetWire: String, event: String) {
        BranchStore.appendJournal(context, targetWire, visitor,
            JSONObject().put("event", "mutation").put("at", System.currentTimeMillis()).put("visitor", visitor).put("detail", event))
    }
}
