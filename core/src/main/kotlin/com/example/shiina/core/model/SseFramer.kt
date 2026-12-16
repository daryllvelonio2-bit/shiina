package com.example.shiina.core.model

/**
 * SSE framing: feed lines in one by one, buffer the `data:` lines, and emit one event per blank line; other fields (event:, id:, comments) are ignored.
 * Shared by streamed reading and by "the whole reply is actually SSE".
 * Events whose data is blank (some gateways keep-alive with empty `data:` lines) are not emitted: they carry no content, no provider protocol has empty-payload events,
 * and downstream they would only be taken as bad JSON breaking the whole reply.
 */
internal class SseFramer {
    private val data = mutableListOf<String>()

    /** Feed one line; returns the event when this line ends one, otherwise null. */
    fun feed(line: String): String? = when {
        line.isEmpty() -> flush()
        isData(line) -> { data += payload(line); null }
        else -> null
    }

    /** Emit the event that has not met its blank line yet (called at stream end); null when there is none or its data is blank. */
    fun flush(): String? {
        if (data.isEmpty()) return null
        val event = data.joinToString("\n")
        data.clear()
        return event.takeIf { it.isNotBlank() }
    }

    companion object {
        /** This line delivers data (the `data:` field); comments, event / id / retry, and blank lines are stream framing only and carry no content. */
        fun isData(line: String): Boolean = line.startsWith("data:")

        /**
         * This line carries content: a `data:` line that is non-empty after the prefix and one space are removed. Events with blank data are keep-alive only (see the class comment),
         * and the streaming stall watchdog ignores them like comment lines.
         */
        fun carriesData(line: String): Boolean = isData(line) && payload(line).isNotBlank()

        private fun payload(line: String) = line.removePrefix("data:").removePrefix(" ")
    }
}
