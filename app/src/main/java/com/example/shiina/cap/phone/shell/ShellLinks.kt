package com.example.shiina.cap.phone.shell

import com.example.shiina.core.tool.LinkPolicy

/** Two checks before the shell service opens a link; no Android classes, unit-tested directly. */
internal object ShellLinks {
    /** Returns [ShellService.START_INVALID_LINK] when the link must not be opened, null when allowed. The dispatcher already checked; check again here. */
    fun refuse(action: String?, uri: String?, pkg: String?): Int? =
        if (LinkPolicy.check(action, uri, pkg) != null) ShellService.START_INVALID_LINK else null

    /** If any app that can open the link has a main-screen task it counts as in use; when none resolves and nothing can be told apart, count it as in use too. */
    fun inUse(candidates: List<String>, onMainScreen: Set<String>): Boolean =
        candidates.isEmpty() || candidates.any { it in onMainScreen }
}
