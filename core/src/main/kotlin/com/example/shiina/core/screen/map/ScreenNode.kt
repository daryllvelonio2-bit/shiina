package com.example.shiina.core.screen.map

import com.example.shiina.core.ShiinaJson
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where one action took the graph: changed screen / same screen with changed state / unchanged / jumped to another app / unknown. */
enum class TransitionEffect { NAVIGATED, STATE_CHANGED, NONE, LEFT_APP, UNKNOWN }

/**
 * A tap-navigation edge: tap [action] on some screen (target element [target]) -> arrive at screen [to].
 * [count] how many times it was traversed successfully, [offTrack] how many times tapping it did not arrive as expected. The same edge is deduplicated by [key].
 */
@Serializable
data class Transition(
    val action: String,
    val target: String?,
    val effect: TransitionEffect,
    val to: String?,
    val count: Int = 0,
    val offTrack: Int = 0,
) {
    /** Dedup key: the same (action, target, effect, destination screen) is one edge; counts and off-track cases are tracked separately. */
    fun key(): String = "$action\u0000${target ?: ""}\u0000${effect.name}\u0000${to ?: ""}"
}

/**
 * One structural page (screen). Identity is self-described by skeleton anchors [anchors]; the name/level fields are left empty in this version, for later labeling.
 * [transitions] keys are [Transition.key], values are these edges.
 */
@Serializable
data class ScreenNode(
    val id: String,
    val app: String,
    val name: String = "",
    val anchors: Map<String, Int> = emptyMap(),
    val levels: Map<String, Int> = emptyMap(),
    val transitions: Map<String, Transition> = emptyMap(),
    val visits: Int = 0,
    val status: String = "provisional",
)

/** Deterministic screen id: the same (app, skeleton signature) always gets the same id, and the whole graph can be rebuilt byte-identically. */
object ScreenId {
    fun of(app: String, signature: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest((app + "\u0000" + signature).toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Skeleton-anchor signature: stable skeleton texts deduplicated, sorted, and joined. Graph building and self-checks share this definition. */
    fun signature(texts: List<String>): String = texts.distinct().sorted().joinToString("\u0000")
}

object ScreenNodeCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults
    fun encode(n: ScreenNode): String = json.encodeToString(ScreenNode.serializer(), n)
    fun decode(s: String): ScreenNode = json.decodeFromString(ScreenNode.serializer(), s)
}
