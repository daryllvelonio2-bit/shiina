package com.example.shiina.core.screen.uistate

/**
 * Whether this screen's accessibility tree is adequate; when it is not, written as treeQuality in read results.
 * [Partial]: the tree is missing a piece (most controls unnamed, or much on-screen text absent from the tree); [Unusable]: almost nothing can be read from the tree;
 * [Protected]: a screenshot-protected page, with no frame either (handled as protected as before).
 */
internal enum class TreeQuality(val wire: String) {
    Adequate("adequate"), Partial("partial"), Unusable("unusable"), Protected("protected"),
}

/** One judgment. [quality] null: the tree alone is inconclusive and on-screen text must be read to decide (stays null when no text can be read); [reason] is why it is inadequate, which is imageReason when a frame is attached. */
internal data class TreeCheck(val quality: TreeQuality?, val reason: String? = null) {
    /** The tree is missing things or unusable: the model must rely on the frame or on-screen text. */
    val poor: Boolean get() = quality == TreeQuality.Partial || quality == TreeQuality.Unusable
}

/**
 * Judge cheaply from the tree first, and only when inconclusive read on-screen text (OCR) and compare. Text is skipped only when the tree is "clearly adequate": enough named elements, most controls named,
 * and no large text-free region in the app window (canvas, map, image, unreadable web page). Everything else uncertain reads text -- rather read once too often.
 */
internal object TreeAdequacy {
    /** Fewer named elements than this is inconclusive: a trivial page with only a few words looks the same as a tree missing a large piece. */
    private const val ENOUGH_NAMED = 6
    /** At this many named elements the tree text is clearly adequate: even with some tappable controls unnamed, do not judge "missing a piece" or fall back to OCR. */
    private const val RICH_NAMED = 20
    /** A text-free subtree node this large relative to the screen (0-1) is a blind spot. */
    private const val BLIND_AREA = 0.2
    /** With this many named elements inside it, it is merely backing (a background image or container), not a blind spot. */
    private const val NAMED_INSIDE = 3
    /** This many OCR lines of text missing from the tree means the tree is missing a piece. */
    private const val MISSING_LINES = 3
    private const val APPLICATION = "application"

    fun ofTree(s: ScreenSnapshot): TreeCheck {
        if (s.protected) return TreeCheck(TreeQuality.Protected)
        if (s.unreadableApp != null && s.elements.none { it.meaningful }) return TreeCheck(TreeQuality.Unusable, "unreadable_window")
        if (!s.hasWindow && s.web == null) return TreeCheck(TreeQuality.Adequate)
        if (s.elements.isEmpty()) return TreeCheck(TreeQuality.Unusable, "empty_elements")
        val named = s.elements.filter { it.name.isNotBlank() }
        val controls = s.elements.filter { it.clickable || it.editable }
        // resourceIds are usually developer-internal identifiers and cannot stand in for control names a user would recognize.
        val namedControls = controls.count { it.name.isNotBlank() || !it.placeholder.isNullOrBlank() }
        // The tree already has plenty of named elements: the page text is rich, the model can understand and operate by ref, and a few unnamed controls do not make it "missing a piece"
        val richNamed = named.size >= RICH_NAMED
        if (!richNamed && controls.isNotEmpty() && (namedControls == 0 || (controls.size >= 4 && namedControls * 3 <= controls.size)))
            return TreeCheck(if (named.isEmpty()) TreeQuality.Unusable else TreeQuality.Partial, "unlabeled_controls")
        if (named.isEmpty()) return TreeCheck(TreeQuality.Unusable, "no_text")
        if (named.size < ENOUGH_NAMED || blindArea(s, named)) return TreeCheck(null)
        return TreeCheck(TreeQuality.Adequate)
    }

    /** When the tree is inconclusive, decide by OCR-supplemented text missing from the tree ([missing], misrecognitions removed); when no text was read ([missing] null), stay inconclusive. */
    fun withText(tree: TreeCheck, missing: List<VisibleTextLine>?): TreeCheck {
        if (tree.quality != null || missing == null) return tree
        return if (missing.size >= MISSING_LINES) TreeCheck(TreeQuality.Partial, "text_outside_tree") else TreeCheck(TreeQuality.Adequate)
    }

    /** The app window has a blind spot: a text-free subtree, large enough, and not mere backing under named elements. */
    private fun blindArea(s: ScreenSnapshot, named: List<UiElement>): Boolean {
        var found = false
        // Whether this subtree contains any text; one pass over it, each node visited once
        fun visit(node: UiTreeNode): Boolean {
            var text = !node.text.isNullOrBlank() || !node.description.isNullOrBlank() || !node.hintText.isNullOrBlank()
            for (child in node.children) if (visit(child)) text = true
            if (!text && !found && area(node.bounds) >= BLIND_AREA && named.count { inside(it.bounds, node.bounds) } < NAMED_INSIDE) found = true
            return text
        }
        s.windows.filter { it.type == APPLICATION }.forEach { w -> w.nodes.forEach { visit(it) } }
        return found
    }

    private fun area(b: List<Int>): Double =
        if (b.size != 4) 0.0 else (b[2] - b[0]).coerceAtLeast(0).toDouble() * (b[3] - b[1]).coerceAtLeast(0) / (999.0 * 999.0)

    private fun inside(e: List<Int>, b: List<Int>): Boolean {
        if (e.size != 4 || b.size != 4) return false
        val x = (e[0] + e[2]) / 2; val y = (e[1] + e[3]) / 2
        return x in b[0]..b[2] && y in b[1]..b[3]
    }
}
