package com.example.shiina.core.screen.map

/**
 * Render the screen graph as compact map text for the model (design D8). Screens have no semantic name (D3), so names are self-describing skeleton anchors;
 * If the graph is too long, truncate only the screen list, never crowd out the element list.
 */
object ScreenMapRender {
    /** Which screen you are on now; returns an empty string when not recognized. */
    fun renderPosition(graph: ScreenGraph, currentId: String?): String {
        val node = currentId?.let { graph.nodes[it] } ?: return ""
        return "You are now on the \"${label(node)}\" screen"
    }

    /**
     * The screen graph given to the model when entering an app: only when a graph exists, and not when screens cannot be read ([skeletonTexts] is null);
     * when the current screen is recognized, include "where you are + how to go from here"; otherwise give only the screen list.
     */
    fun renderMapFor(graph: ScreenGraph?, skeletonTexts: Set<String>?): String? {
        if (graph == null || graph.nodes.isEmpty()) return null
        if (skeletonTexts == null) return null
        val currentId = ScreenRecognizer.identify(skeletonTexts, graph.nodes())?.id
        return renderMap(graph, currentId)
    }

    /**
     * Screen list + routes out of the current screen. Beyond [maxScreens] truncate the screen list; beyond [maxChars] truncate the whole text.
     * Returns an empty string when the graph is empty.
     */
    fun renderMap(graph: ScreenGraph, currentId: String?, maxScreens: Int = 12, maxChars: Int = 1200): String {
        if (graph.nodes.isEmpty()) return ""
        val lines = mutableListOf<String>()
        val all = graph.nodes.values.sortedBy { label(it) }
        lines.add("Screens (${all.size}):" + all.take(maxScreens).joinToString(" / ") { label(it) })
        val cur = currentId?.let { graph.nodes[it] }
        if (cur != null) {
            lines.add("Now on the \"${label(cur)}\" screen")
            val outs = cur.transitions.values.filter { it.to != null && it.to != currentId }
            if (outs.isNotEmpty()) {
                lines.add("From this screen you can go:")
                outs.forEach { t ->
                    val toLabel = t.to?.let { graph.nodes[it]?.let(::label) } ?: t.to.orEmpty()
                    val what = t.target ?: t.action
                    lines.add("  Tap \"$what\" -> $toLabel")
                }
            }
        }
        val out = lines.joinToString("\n")
        return if (out.length <= maxChars) out else out.take(maxChars)
    }

    private fun label(node: ScreenNode): String =
        node.anchors.keys.sorted().joinToString(", ").ifEmpty { node.id.take(8) }
}
