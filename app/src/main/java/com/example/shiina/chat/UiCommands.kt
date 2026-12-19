package com.example.shiina.chat

import com.example.shiina.Route
import com.example.shiina.settings.Feature
import com.example.shiina.settings2.SETTINGS_DESTINATION_INDEX

/**
 * Direct UI commands for external agents driving Shiina through the Luna
 * prompt bridge. A prompt whose whole text is one of these commands navigates
 * instead of becoming a chat turn, so an agent can test any screen in one step.
 *
 * Tokens are generated from the real route/feature/settings tables — never
 * hand-guessed:
 *  - `open_<route>` for every [Route] (e.g. `open_models`, `open_mini-apps`),
 *    with `open_mini-app` / `open_miniapp` as aliases;
 *  - `open_feature_<key>` and `open_<key>` for every mounted [Feature] key;
 *  - `open_setting_<page>` and `open_<page>` for every settings destination;
 *    unmounted pages land on the settings shell filtered by that page;
 *  - `open_file <path>` opens the real file viewer (workspace-relative paths
 *    resolve under filesDir/workspace, as the self-file contract does).
 *
 * Prefixed forms always win over a plain form, so an agent can disambiguate
 * a name that exists in more than one table. This is a pure resolver: the App
 * owns the actual navigation.
 */
object UiCommands {
    sealed interface Target {
        data class RouteTarget(val route: Route, val param: String = "") : Target
        data class FileTarget(val path: String) : Target
    }

    /** Lowercase kebab-case slug, shared by the resolver and the command list. */
    fun slug(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun routeTarget(target: String): Target.RouteTarget? {
        if (target.startsWith("Route.Feature:")) {
            return Target.RouteTarget(Route.Feature, target.removePrefix("Route.Feature:"))
        }
        if (target.startsWith("Route.")) {
            val route = runCatching { Route.valueOf(target.removePrefix("Route.")) }.getOrNull()
                ?: return null
            return Target.RouteTarget(route)
        }
        return null
    }

    // Plain names first win on collisions; prefixed forms are always exact.
    private val plain: Map<String, Target> = buildMap {
        Route.entries.forEach { route ->
            if (route == Route.Feature) return@forEach // feature keys cover it
            put("open_${slug(route.name)}", Target.RouteTarget(route))
        }
        put("open_mini-app", Target.RouteTarget(Route.MiniApps))
        put("open_miniapp", Target.RouteTarget(Route.MiniApps))
        Feature.all.forEach { key ->
            putIfAbsent("open_${slug(key)}", Target.RouteTarget(Route.Feature, key))
        }
        SETTINGS_DESTINATION_INDEX.forEach { entry ->
            val target = if (entry.mounted) {
                routeTarget(entry.hostTarget)
            } else {
                Target.RouteTarget(Route.SettingsShell, entry.page.name)
            }
            if (target != null) {
                putIfAbsent("open_${slug(entry.page.name)}", target)
                putIfAbsent("open_${slug(entry.label)}", target)
            }
        }
    }

    private val commands: Map<String, Target> = buildMap {
        putAll(plain)
        Feature.all.forEach { key ->
            put("open_feature_${slug(key)}", Target.RouteTarget(Route.Feature, key))
        }
        SETTINGS_DESTINATION_INDEX.forEach { entry ->
            val target = if (entry.mounted) {
                routeTarget(entry.hostTarget)
            } else {
                Target.RouteTarget(Route.SettingsShell, entry.page.name)
            }
            if (target != null) {
                put("open_setting_${slug(entry.page.name)}", target)
                put("open_setting_${slug(entry.label)}", target)
            }
        }
    }

    /** The command list agents can discover, sorted; `open_file <path>` is the one parameterized form. */
    fun allCommands(): List<String> =
        (commands.keys + "open_file <path>").sorted()

    /**
     * Resolve a whole prompt to a UI target, or null when it is an ordinary
     * prompt. `open_file <path>` is the only form with an argument.
     */
    fun resolve(prompt: String?): Target? {
        val text = prompt?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        if (text.startsWith("open_file ", ignoreCase = true)) {
            var path = text.substring("open_file ".length).trim()
            if (path.length >= 2 && path.first() == '"' && path.last() == '"') {
                path = path.removePrefix("\"").removeSuffix("\"")
            }
            if (path.isNotEmpty()) return Target.FileTarget(path)
        }
        return commands[text.lowercase()]
    }
}
