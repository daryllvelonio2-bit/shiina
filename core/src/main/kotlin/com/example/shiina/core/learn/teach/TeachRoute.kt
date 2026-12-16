package com.example.shiina.core.learn.teach

/** One step of the folded route. A null [kind] means a synthesised launch/switch step, not an operation from the demonstration. */
data class RouteStep(val app: String?, val text: String, val kind: TeachKind?)

/** Apps actually used in this demonstration. [browser] is judged by the caller against the system default browser, as a hint only. */
data class RouteApp(val packageName: String, val label: String, val browser: Boolean)

data class TeachRoute(
    val steps: List<RouteStep>,
    val apps: List<RouteApp>,
    val folded: List<String>,
) {
    /**
     * The deterministic first step of turning "human operations" into "Shiina's procedure":
     * returning to the desktop, finding an icon and opening an app exist only to get a human into the app; in a skill they are written "launch / switch to / return to <App>".
     *
     * When no launcher is recognised ([launcherPackages] empty) the whole stretch is kept verbatim, so no steps are wrongly deleted.
     * When no browser is recognised there is simply no role hint; folding is unaffected.
     */
    companion object {
        fun fold(
            steps: List<TeachStep>,
            launcherPackages: Set<String>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            if (launcherPackages.isEmpty()) return failOpen(steps, browserPackages, label)

            val apps = LinkedHashMap<String, RouteApp>()
            val out = ArrayList<RouteStep>(steps.size)
            val folded = ArrayList<String>()
            var lastApp: String? = null
            var viaLauncher = false

            steps.forEach { step ->
                val pkg = step.packageName
                if (pkg != null && pkg in launcherPackages) {
                    folded += foldLine(step)
                    viaLauncher = true
                    return@forEach
                }
                // A window by itself is not an operation: it may be a minus-one screen, an IME or a system overlay, so that package must not become this demonstration's app on that basis.
                if (step.kind == TeachKind.Window) return@forEach
                if (pkg == null) {
                    out += RouteStep(null, teachLine(step), step.kind)
                    return@forEach
                }
                val name = label(pkg).trim().ifEmpty { pkg }
                val previous = lastApp
                when {
                    previous == null && viaLauncher ->
                        out += RouteStep(pkg, "Launch $name", null)
                    viaLauncher && pkg == previous ->
                        out += RouteStep(pkg, "Return to $name", null)
                    previous != null && pkg != previous ->
                        out += RouteStep(pkg, (if (pkg in apps) "Return to " else "Switch to ") + name, null)
                }
                lastApp = pkg
                viaLauncher = false
                apps.getOrPut(pkg) { RouteApp(pkg, name, pkg in browserPackages) }
                // A window switch by itself is not an operation: it is the previous step's result, or already expressed by a synthesised step.
                if (step.kind != TeachKind.Window) out += RouteStep(pkg, teachLine(step), step.kind)
            }
            return TeachRoute(out, apps.values.toList(), folded)
        }

        private fun failOpen(
            steps: List<TeachStep>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            val apps = LinkedHashMap<String, RouteApp>()
            steps.forEach { step ->
                val pkg = step.packageName ?: return@forEach
                apps.getOrPut(pkg) { RouteApp(pkg, label(pkg).trim().ifEmpty { pkg }, pkg in browserPackages) }
            }
            return TeachRoute(
                steps = steps.map { RouteStep(it.packageName, teachLine(it), it.kind) },
                apps = apps.values.toList(),
                folded = emptyList(),
            )
        }

        /**
         * Used only to show the human "what was skipped" and to give the model a counterpart. No package names or window technicalities.
         */
        private fun foldLine(step: TeachStep): String {
            val target = step.nodeName ?: step.viewId
            return when (step.kind) {
                TeachKind.Window -> step.window?.let { "switched to \"$it\"" } ?: "switched screens"
                TeachKind.Click -> target?.let { "tapped \"$it\"" } ?: "tapped once"
                TeachKind.LongClick -> target?.let { "long-pressed \"$it\"" } ?: "long-pressed once"
                TeachKind.Type -> target?.let { "typed text in \"$it\"" } ?: "typed text"
                TeachKind.Scroll -> "scrolled"
            }
        }
    }
}
