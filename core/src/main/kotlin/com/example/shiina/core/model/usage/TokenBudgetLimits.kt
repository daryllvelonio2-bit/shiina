package com.example.shiina.core.model.usage

/**
 * The range of the daily token budgets a user may set; null means "no limit" in the settings layer.
 * The proactive budget's worth is still validated through it.
 */
object TokenBudgetLimits {
    const val MIN = 10_000L
    const val MAX = 100_000_000L

    fun valid(value: Long): Boolean = value in MIN..MAX
}
