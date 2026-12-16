package com.example.shiina.core.screen.uistate

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One item listed when the system asks "open with which one". [clone]: whether it is the copy in another user (clone, work profile); null when it cannot be told. */
data class ChoiceOption(val label: String, val clone: Boolean?)

/** The system's "open with which one" popup after opening an app: [packageName] is the package of the window asking, [options] are the options mentioning this app. */
data class LaunchChoice(val packageName: String, val options: List<ChoiceOption>) {
    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        put("options", buildJsonArray {
            for (o in options) add(buildJsonObject { put("label", o.label); o.clone?.let { put("clone", it) } })
        })
    }
}

/**
 * Recognizing "open with which one": after opening an app, the topmost window became a window of another system package, and options in that window mention this app's name.
 * When the same app is installed in two users (clone, work profile), some systems ask which copy to use first; without recognizing this, it looks like nothing opened, and the model reopen and gets asked again and again.
 */
object LaunchChooser {
    /**
     * Tappable options among the window's elements that mention the app name [appLabel]; null when there are none (not asking which one to open). Only tappable ones count:
     * explanatory text like permission dialogs also mentions the app name, but their buttons do not carry the app name.
     * [profiles] are this phone's other users' names: an option carrying one of them is the other copy, and one whose name is exactly the app name is the main copy.
     */
    fun options(appLabel: String, elements: List<UiElement>, profiles: List<String>): List<ChoiceOption>? {
        val label = key(appLabel)
        val picked = optionIndices(appLabel, elements)?.map { elements[it] } ?: return null
        val others = profiles.map(::key).filter { it.isNotEmpty() }
        val counts = picked.groupingBy { key(it.name) }.eachCount()
        return picked.map { e ->
            val name = key(e.name)
            val clone = when {
                others.any { name.contains(it) } -> true
                // Two items with identical names (distinguished only by a badge): text alone cannot tell which is the main copy
                counts.getValue(name) > 1 -> null
                name == label -> false
                else -> null
            }
            ChoiceOption(e.name.replace('\n', ' ').trim(), clone)
        }
    }

    /** Indices in [elements] of the recognized [options] (order unchanged); null when not asking which one to open. Used when tapping an option. */
    fun optionIndices(appLabel: String, elements: List<UiElement>): List<Int>? {
        val label = key(appLabel)
        if (label.isEmpty()) return null
        return elements.indices.filter { elements[it].let { e -> e.clickable && e.name.isNotBlank() && key(e.name).contains(label) } }.ifEmpty { null }
    }

    private fun key(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}

/** One user of this phone (one line of `pm list users`): [id] is the user id, [name] the name (such as clone or work profile), [running] whether it is running. */
data class UserProfile(val id: Int, val name: String, val running: Boolean)

/** Read the output of `pm list users` and `pm list packages`. */
object AppProfiles {
    private val USER = Regex("""UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}(\s+running)?""")
    private val PACKAGE = Regex("""^package:([A-Za-z0-9_.]+)\s*$""")

    fun parseUsers(output: String): List<UserProfile> = output.lineSequence().mapNotNull { line ->
        val m = USER.find(line) ?: return@mapNotNull null
        UserProfile(m.groupValues[1].toInt(), m.groupValues[2].trim(), m.groupValues[3].isNotEmpty())
    }.toList()

    fun parsePackages(output: String): Set<String> =
        output.lineSequence().mapNotNull { PACKAGE.find(it.trim())?.groupValues?.get(1) }.toSet()

    /** Which other users each package is also installed in: [others] maps user -> that user's installed packages. */
    fun alsoIn(others: Map<UserProfile, Set<String>>): Map<String, List<String>> {
        val out = linkedMapOf<String, MutableList<String>>()
        for ((user, packages) in others) for (p in packages) out.getOrPut(p) { mutableListOf() } += user.name.ifEmpty { "user ${user.id}" }
        return out
    }
}
