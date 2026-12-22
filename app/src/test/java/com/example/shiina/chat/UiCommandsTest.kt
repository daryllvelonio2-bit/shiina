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
        listOf("open_mini-app", "open_miniapp", "open_miniapps").forEach { command ->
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
        assertTrue("open_chat <id-or-title>" in all)
        assertTrue("switch_chat <id-or-title>" in all)
    }

    @Test
    fun openChatSwitchesByIdTitleSlugAndSubstring() {
        val chats = listOf(
            UiCommands.ChatRef("id-1", "Open Calculator", 100),
            UiCommands.ChatRef("id-2", "Open Calculator", 300),
            UiCommands.ChatRef("id-3", "Visit eight pages and get headlines", 200),
            UiCommands.ChatRef("id-4", "Facebook Lite check", 400),
        )
        fun chatId(prompt: String): String? =
            (UiCommands.resolve(prompt, chats) as UiCommands.Target.ChatTarget).conversationId
        assertEquals("id-1", chatId("open_chat id-1"))
        assertEquals("id-2", chatId("open_chat Open Calculator"))
        assertEquals("id-3", chatId("open_chat visit-eight-pages-and-get-headlines"))
        assertEquals("id-4", chatId("switch_chat facebook lite"))
        assertEquals("id-2", chatId("open_conversation calculator"))
        assertEquals("id-3", chatId("open_chat \"visit eight\""))
        assertNull(chatId("open_chat no such chat"))
        assertNull((UiCommands.resolve("open_chat anything") as UiCommands.Target.ChatTarget).conversationId)
        assertEquals(Route.Chat, (UiCommands.resolve("open_chat", chats) as UiCommands.Target.RouteTarget).route)
        assertNull(UiCommands.resolve("open_chatterbox", chats))
    }

    @Test
    fun actionCommandsResolveExactly() {
        assertTrue(UiCommands.resolve("new_chat") is UiCommands.Target.ActionTarget.NewChat)
        assertTrue(UiCommands.resolve("send") is UiCommands.Target.ActionTarget.SendDraft)
        assertTrue(UiCommands.resolve("stop") is UiCommands.Target.ActionTarget.StopWork)
        assertTrue(UiCommands.resolve("open_drawer") is UiCommands.Target.ActionTarget.OpenDrawer)
        assertTrue(UiCommands.resolve("close_drawer") is UiCommands.Target.ActionTarget.CloseDrawer)
        assertTrue(UiCommands.resolve("toggle_drawer") is UiCommands.Target.ActionTarget.ToggleDrawer)
        assertTrue(UiCommands.resolve("status") is UiCommands.Target.ActionTarget.StatusQuery)
        val fill = UiCommands.resolve("fill_draft hello there") as UiCommands.Target.ActionTarget.FillDraft
        assertEquals("hello there", fill.text)
        assertTrue(!fill.send)
        assertNull(UiCommands.resolve("fill_draft"))
        assertNull(UiCommands.resolve("send please"))
        assertTrue("new_chat" in UiCommands.allCommands())
        assertTrue("status" in UiCommands.allCommands())
    }

    @Test
    fun sendInResolvesTargetAndBody() {
        val chats = listOf(UiCommands.ChatRef("id-9", "Branch Test", 10))
        val target = UiCommands.resolve("send_in id-9 do the thing", chats) as UiCommands.Target.ActionTarget.SendIn
        assertEquals("id-9", target.conversationId)
        assertEquals("do the thing", target.text)
        val missing = UiCommands.resolve("send_in missing hello", chats) as UiCommands.Target.ActionTarget.SendIn
        assertNull(missing.conversationId)
        assertNull(UiCommands.resolve("send_in id-9", chats))
    }
}
