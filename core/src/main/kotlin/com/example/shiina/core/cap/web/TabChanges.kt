package com.example.shiina.core.cap.web

/**
 * Around one web action, what changed in this task's tabs (the page opened a new window, the page closed itself, an old tab was closed to make room), written as one hint sentence for the model.
 * Web tools act only on the current tab: if the current tab changed without the model knowing, it thinks the click did nothing, or continues on the wrong page.
 */
object TabChanges {
    /** [actedOn] is the tab this action was on; [reason] gives why a closed tab was closed (see the tab pool). Null when nothing changed. */
    fun describe(before: List<TabInfo>, after: List<TabInfo>, actedOn: String, reason: (String) -> String?): String? {
        val was = before.mapTo(HashSet()) { it.tabId }
        val now = after.associateBy { it.tabId }
        val opened = after.filter { it.tabId !in was }
        val closed = before.filter { it.tabId !in now }
        if (opened.isEmpty() && closed.isEmpty()) return null
        val current = after.firstOrNull { it.current }
        val parts = ArrayList<String>()
        for (t in opened) {
            val where = t.url.takeIf { it.isNotEmpty() && it != "about:blank" }?.let { " (${it.take(URL_CHARS)})" }.orEmpty()
            parts += "This opened a new tab ${t.tabId}$where" +
                if (t.current) " and it is now the current tab: the web_ tools act on it." else "."
        }
        for (t in closed) {
            val which = if (t.tabId == actedOn) " (the page you acted on)" else ""
            val why = when (reason(t.tabId)) {
                "limit" -> " to stay within the tab limit"
                "page_closed" -> " by the page itself"
                "crashed" -> " because it crashed"
                else -> ""
            }
            parts += "Tab ${t.tabId}$which was closed$why."
        }
        when {
            actedOn in now && current != null && current.tabId != actedOn ->
                parts += "The page you acted on stays open as tab $actedOn; switch back with web_tabs when you need it."
            actedOn !in now && current != null && opened.none { it.current } ->
                parts += "The current tab is now ${current.tabId}."
        }
        return parts.joinToString(" ")
    }

    private const val URL_CHARS = 120
}
