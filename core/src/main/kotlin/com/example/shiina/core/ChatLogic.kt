package com.example.shiina.core

/** Pure logic for Shiina's chat copy rules. */
object ChatLogic {
    fun greetingForHour(hour: Int): String = when (hour) {
        in 5..10 -> "Good morning"
        in 11..12, in 13..17 -> "Good afternoon"
        in 18..22 -> "Good evening"
        else -> "Up late"
    }

    fun placeholder(hasHistory: Boolean, busy: Boolean, answered: Boolean, hasVoice: Boolean): String {
        if (answered) return if (hasVoice) "Type your answer, or hold to talk" else "Answer Shiina’s question"
        if (busy) return if (hasVoice) "Type to the task, or hold to talk" else "Add or change details…"
        if (hasVoice) return "Type, or hold to talk"
        return if (hasHistory) "Say something more…" else "What should Shiina do?"
    }

    /**
     * Centered time mark between exchanges: today shows only the time
     * ("12:33 am"), yesterday is prefixed, older adds the month/day.
     * [nowMs] is injectable so the rule is JVM-testable.
     */
    fun formatTimeMark(epochMs: Long, nowMs: Long = epochMs, use24Hour: Boolean = false): String {
        val at = java.util.Calendar.getInstance().apply { timeInMillis = epochMs }
        val now = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        fun timeOf(c: java.util.Calendar): String {
            val h24 = c.get(java.util.Calendar.HOUR_OF_DAY)
            val minute = c.get(java.util.Calendar.MINUTE)
            // IMP-040: honour the chosen clock format (default keeps the
            // long-standing 12-hour am/pm marks the tests pin).
            if (use24Hour) return "%02d:%02d".format(h24, minute)
            val h12 = when (val h = h24 % 12) { 0 -> 12; else -> h }
            val suffix = if (h24 < 12) "am" else "pm"
            return "%d:%02d %s".format(h12, minute, suffix)
        }
        fun midnight(c: java.util.Calendar): Long = (c.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val dayDiff = ((midnight(now) - midnight(at)) / 86_400_000L).toInt()
        return when {
            dayDiff <= 0 -> timeOf(at)
            dayDiff == 1 -> "Yesterday ${timeOf(at)}"
            else -> {
                val month = at.getDisplayName(
                    java.util.Calendar.MONTH, java.util.Calendar.SHORT, java.util.Locale.US,
                ) ?: ""
                "$month ${at.get(java.util.Calendar.DAY_OF_MONTH)} ${timeOf(at)}"
            }
        }
    }

    fun formatClock(totalSeconds: Int): String {
        val s = totalSeconds.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
