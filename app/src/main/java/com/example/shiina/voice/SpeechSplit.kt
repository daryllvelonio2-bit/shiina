package com.example.shiina.voice

/**
 * M22 shim: the sentence splitter and whole-reply cutter live in core
 * (`core/voice/SpeechSplit.kt`, pure Kotlin, JVM-testable). This file only
 * re-exports them so existing app callers (`ReadAloudController`,
 * `ReadAloudPlayer`) keep compiling unchanged.
 */
typealias SentenceSplitter = com.example.shiina.core.voice.SentenceSplitter

/** M22 shim: delegates to core `splitForSpeech`. */
internal fun splitForSpeech(text: String): List<String> =
    com.example.shiina.core.voice.splitForSpeech(text)
