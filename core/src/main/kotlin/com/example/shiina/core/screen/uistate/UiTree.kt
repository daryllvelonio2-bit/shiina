package com.example.shiina.core.screen.uistate

/** One accessibility window on a screen. When its root node cannot be read, the window is still kept so the model knows an occluding or loading UI exists. */
data class UiWindowTree(
    val id: Int,
    val type: String,
    val layer: Int,
    val title: String?,
    val packageName: String?,
    val active: Boolean,
    val focused: Boolean,
    val nodes: List<UiTreeNode>,
)

/** A visible accessibility node; only nodes resolvable from this screen's element table carry a [ref]. */
data class UiTreeNode(
    val role: String,
    val bounds: List<Int>,
    val ref: String? = null,
    val text: String? = null,
    val description: String? = null,
    val hintText: String? = null,
    val resourceId: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val secret: Boolean = false,
    /** Looks like a wheel picker (time, date, region, turning one step at a time): use the wheel tool to turn straight to the value. */
    val wheel: Boolean = false,
    /** A long-press-only node (a list row whose menu appears on press-and-hold). */
    val longClickable: Boolean = false,
    val children: List<UiTreeNode> = emptyList(),
) {
    /** Stable refs only replace model-facing addresses; the nodes themselves and the Android-side reference table are untouched. */
    fun withRefs(refs: Map<String, String>): UiTreeNode = copy(
        ref = ref?.let { refs[it] ?: it },
        children = children.map { it.withRefs(refs) },
    )
}
