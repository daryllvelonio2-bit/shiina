package com.example.shiina.chat

import com.example.shiina.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for external-agent UI command resolution (no Android needed). */
class UiCommandsTest {

    @Test
    fun opensEveryRouteByName() {
        Route.entries.filter { it != Route.Feature }.forEach { route ->
            val target = UiCommands.resolve("open_${UiCommands.slug(route.name)}")
            assertTrue("missing command for $route", target is UiCommands.Target.RouteTarget)
            assertEquals(route, (target as UiCommands.Target.RouteTarget).route)
        }
    }

    @Test
    fun miniAppAliasesAndChatWork() {
        listOf("open_mini-app", "open_miniapp", "open_mini-apps").forEach { command ->
            val target = UiCommands.resolve(command)
            assertEquals(command, Route.MiniApps, (target as UiCommands.Target.RouteTarget).route)
        }
        assertEquals(Route.Chat, (UiCommands.resolve("open_chat") as UiCommands.Target.RouteTarget).route)
    }

    @Test
    fun opensFeaturesByPlainAndPrefixedName() {
        listOf("open_memory", "open_feature_memory", "open_token-usage", "open_feature_token-usage").forEach { command ->
            val target = UiCommands.resolve(command)
            assertTrue(command, target is UiCommands.Target.RouteTarget)
            val route = target as UiCommands.Target.RouteTarget
            assertEquals(Route.Feature, route.route)
            assertTrue(route.param.isNotBlank())
        }
    }

    @Test
    fun opensSettingsPages() {
        val mounted = UiCommands.resolve("open_setting_plugins")
        assertEquals(Route.Feature, (mounted as UiCommands.Target.RouteTarget).route)
        val home = UiCommands.resolve("open_setting_home")
        assertEquals(Route.Settings, (home as UiCommands.Target.RouteTarget).route)
        // Unmounted pages are routed to the filtered settings shell by design;
        // the current index has every page mounted, so that branch is not hit.
    }

    @Test
    fun openFileKeepsPathsWithSpacesAndStripsQuotes() {
        val target = UiCommands.resolve("open_file files/runs/my run/events.jsonl")
        assertEquals("files/runs/my run/events.jsonl", (target as UiCommands.Target.FileTarget).path)
        val quoted = UiCommands.resolve("open_file \"files/a b.txt\"")
        assertEquals("files/a b.txt", (quoted as UiCommands.Target.FileTarget).path)
    }

    @Test
    fun ordinaryPromptsAreNotCommands() {
        assertNull(UiCommands.resolve("tell me a joke"))
        assertNull(UiCommands.resolve("open_not-a-real-screen"))
        assertNull(UiCommands.resolve("open_file"))
        assertNull(UiCommands.resolve(null))
    }

    @Test
    fun commandListIsSortedAndUnique() {
        val all = UiCommands.allCommands()
        assertEquals(all.sorted(), all)
        assertEquals(all.toSet().size, all.size)
        assertTrue("open_mini-app" in all)
        assertTrue("open_file <path>" in all)
    }
}
