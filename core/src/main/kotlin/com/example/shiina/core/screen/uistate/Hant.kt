package com.example.shiina.core.screen.uistate

/**
 * Formerly folded traditional Chinese characters to simplified ones before
 * matching the (Chinese) word lists. Shiina is English-only now, so folding
 * is the identity: callers keep the same call shape, text passes through.
 */
object Hant {
    fun fold(text: String): String = text
}
