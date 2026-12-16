package com.example.shiina.core.prompt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The part of the persona decided by UI options. Each option that is not its default corresponds to one fixed line of text in `prompts/persona/style.md`,
 * spliced into the persona block, before the instructions the user wrote themselves; when everything is default, no line is added.
 *
 * Options are intentionally few: one base style sets the tone, three three-level options govern the three things most often asked to be changed (emoji, answer length, how detailed progress notes are),
 * the rest goes into instructions. They fall only within the range the fixed head allows the persona to change: tone, answer length, how progress notes are written, format preferences.
 * Things like "ask me less" or "skip verification" belong to authorization and evidence rules and are not made into options.
 */
@Serializable
data class PersonaStyle(
    /** Base style and tone. */
    val base: Base = Base.Default,
    /** Emoji. */
    val emoji: Level = Level.Default,
    /** Answer length. */
    val length: Level = Level.Default,
    /** How detailed progress notes are while working. */
    val progress: Level = Level.Default,
) {
    /** [wire] is the spelling on disk and in configuration files, and also the second half of keys in style.md. */
    @Serializable
    enum class Base(val wire: String) {
        @SerialName("default") Default("default"),
        @SerialName("crisp") Crisp("crisp"),
        @SerialName("warm") Warm("warm"),
        @SerialName("playful") Playful("playful"),
    }

    @Serializable
    enum class Level(val wire: String) {
        @SerialName("less") Less("less"),
        @SerialName("default") Default("default"),
        @SerialName("more") More("more"),
    }

    val isDefault: Boolean get() = this == DEFAULT

    /** Keys of the selected options in style.md, in fixed order (text spliced from the same set of options is byte-for-byte identical). */
    internal fun keys(): List<String> = buildList {
        if (base != Base.Default) add("base.${base.wire}")
        for ((name, level) in levels()) if (level != Level.Default) add("$name.${level.wire}")
    }

    /** Three-level options: name -> value, in UI order. */
    fun levels(): List<Pair<String, Level>> = listOf("emoji" to emoji, "length" to length, "progress" to progress)

    companion object {
        val DEFAULT = PersonaStyle()
    }
}
