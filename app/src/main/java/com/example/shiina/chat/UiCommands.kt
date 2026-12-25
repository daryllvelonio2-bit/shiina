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
 *    resolve under filesDir/workspace, as the self-file contract does);
 *  - `open_chat <id-or-title>` (aliases `switch_chat`, `open_conversation`,
 *    `switch_conversation`) switches to an existing conversation — matched by
 *    exact id, then exact title, then slug, then title substring (most
 *    recently updated wins); an unknown chat resolves to ChatTarget(null) and
 *    does nothing, never a chat turn. Bare `open_chat` (no argument) still
 *    just goes to the chat screen.
 *
 * Prefixed forms always win over a plain form, so an agent can disambiguate
 * a name that exists in more than one table. This is a pure resolver: the App
 * owns the actual navigation.
 */
object UiCommands {
    sealed interface Target {
        data class RouteTarget(val route: Route, val param: String = "") : Target
        data class FileTarget(val path: String) : Target
        /** Switch to a conversation; null id = no chat matched (do nothing). */
        data class ChatTarget(val conversationId: String?) : Target
        /** Tap-free chat actions resolved by the host against live ChatState. */
        sealed interface ActionTarget : Target {
            data object NewChat : ActionTarget
            data object SendDraft : ActionTarget
            data object StopWork : ActionTarget
            data object OpenDrawer : ActionTarget
            data object CloseDrawer : ActionTarget
            data object ToggleDrawer : ActionTarget
            data class FillDraft(val text: String, val send: Boolean = false) : ActionTarget
            data class SendIn(val conversationId: String?, val text: String) : ActionTarget
            data object StatusQuery : ActionTarget
        }
    }

    /** One conversation for `open_chat` matching: id, drawer title, recency. */
    data class ChatRef(val id: String, val title: String = "", val updatedAtMs: Long = 0L)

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
        // KnowledgeRoot mounts via Feature.GUIDE; "knowledge" is the name
        // agents reach for, so alias it to the Guide feature.
        put("open_knowledge", Target.RouteTarget(Route.Feature, Feature.GUIDE))
        put("open_feature_knowledge", Target.RouteTarget(Route.Feature, Feature.GUIDE))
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

    /** The command list agents can discover, sorted; `open_file <path>` and `open_chat <id-or-title>` are the parameterized forms. */
    fun allCommands(): List<String> =
        (commands.keys + "open_file <path>" + "open_chat <id-or-title>" + "switch_chat <id-or-title>" +
            "new_chat" + "send" + "stop" + "open_drawer" + "close_drawer" + "toggle_drawer" +
            "fill_draft <text>" + "send_in <chat-id-or-title> <text>" + "status").sorted()

    private val CHAT_PREFIXES = listOf("open_chat ", "switch_chat ", "open_conversation ", "switch_conversation ")
    private val SEND_IN_PREFIXES = listOf("send_in ", "send_to ")
    private val FILL_PREFIXES = listOf("fill_draft ", "fill ", "draft ")

    private fun stripQuotes(arg: String): String =
        if (arg.length >= 2 && arg.first() == '"' && arg.last() == '"') arg.removePrefix("\"").removeSuffix("\"") else arg

    /** Exact id, then exact title, then slug, then substring — newest match wins. */
    private fun matchChat(arg: String, chats: List<ChatRef>): String? {
        val q = arg.trim()
        chats.firstOrNull { it.id.equals(q, ignoreCase = true) }?.let { return it.id }
        fun norm(s: String): String = s.lowercase().replace(Regex("\\s+"), " ").trim()
        val nq = norm(q)
        val exact = chats.filter { norm(it.title) == nq }
        if (exact.isNotEmpty()) return exact.maxByOrNull { it.updatedAtMs }!!.id
        val slugQ = slug(q)
        if (slugQ.isNotEmpty()) {
            val bySlug = chats.filter { slug(it.title) == slugQ }
            if (bySlug.isNotEmpty()) return bySlug.maxByOrNull { it.updatedAtMs }!!.id
        }
        if (nq.isNotEmpty()) {
            val sub = chats.filter { it.title.lowercase().contains(nq) }
            if (sub.isNotEmpty()) return sub.maxByOrNull { it.updatedAtMs }!!.id
        }
        return null
    }

    /**
     * Resolve a whole prompt to a UI target, or null when it is an ordinary
     * prompt. Parameterized forms: `open_file <path>` and chat switching
     * (`open_chat`/`switch_chat`/`open_conversation`/`switch_conversation`
     * + id-or-title, matched against [chats]).
     */
    fun resolve(prompt: String?, chats: List<ChatRef> = emptyList()): Target? {
        val text = prompt?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val lower = text.lowercase()
        when (lower) {
            "new_chat", "new conversation" -> return Target.ActionTarget.NewChat
            "send", "send_draft", "send_now" -> return Target.ActionTarget.SendDraft
            "stop", "stop_work", "stop_all" -> return Target.ActionTarget.StopWork
            "open_drawer", "drawer_open" -> return Target.ActionTarget.OpenDrawer
            "close_drawer", "drawer_close" -> return Target.ActionTarget.CloseDrawer
            "toggle_drawer", "drawer_toggle", "drawer" -> return Target.ActionTarget.ToggleDrawer
            "status", "status_query", "shiina_status" -> return Target.ActionTarget.StatusQuery
        }
        for (prefix in SEND_IN_PREFIXES) {
            if (lower.startsWith(prefix)) {
                val rest = text.substring(prefix.length).trim()
                val split = rest.indexOfFirst { it.isWhitespace() }
                if (split > 0) {
                    val targetArg = stripQuotes(rest.substring(0, split).trim())
                    val body = stripQuotes(rest.substring(split + 1).trim())
                    if (targetArg.isNotEmpty() && body.isNotEmpty()) {
                        return Target.ActionTarget.SendIn(matchChat(targetArg, chats), body)
                    }
                }
                return null
            }
        }
        for (prefix in FILL_PREFIXES) {
            if (lower.startsWith(prefix)) {
                val body = stripQuotes(text.substring(prefix.length).trim())
                return if (body.isNotEmpty()) Target.ActionTarget.FillDraft(body) else null
            }
        }
        if (text.startsWith("open_file ", ignoreCase = true)) {
            val path = stripQuotes(text.substring("open_file ".length).trim())
            if (path.isNotEmpty()) return Target.FileTarget(path)
        }
        for (prefix in CHAT_PREFIXES) {
            if (lower.startsWith(prefix)) {
                val arg = stripQuotes(text.substring(prefix.length).trim())
                if (arg.isNotEmpty()) return Target.ChatTarget(matchChat(arg, chats))
                break
            }
        }
        return commands[text.lowercase()]
    }
}
