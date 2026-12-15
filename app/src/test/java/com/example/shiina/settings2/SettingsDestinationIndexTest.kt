package com.example.shiina.settings2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure search index in [SettingsDestinationIndex] (P225/P227):
 * [filterDestinationIndex] matching rules and the composition/coverage of
 * [SETTINGS_DESTINATION_INDEX] against its three source systems
 * (SettingsRoute names, Feature keys, P227-only names).
 *
 * Every other file in this package is a Compose root over Context/prefs/
 * stores (Android-bound, harness-only). The EnvVars seal helpers are
 * private file functions over the real KeystoreKeyCipher; their fail-closed
 * contract is device-checked in the harness, not faked here.
 */
class SettingsDestinationIndexTest {

    private fun ids(results: List<SettingsDestination>) = results.map { it.id }

    @Test
    fun blankQueryReturnsTheWholeIndexUnchanged() {
        assertEquals(SETTINGS_DESTINATION_INDEX, filterDestinationIndex(SETTINGS_DESTINATION_INDEX, ""))
        assertEquals(SETTINGS_DESTINATION_INDEX, filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "   "))
    }

    @Test
    fun filterMatchesIdLabelAndKeywordsCaseInsensitively() {
        val byId = filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "backup")
        assertTrue(ids(byId).contains("Backup"))

        val byLabel = filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "language & appearance")
        assertTrue(ids(byLabel).contains("Appearance"))

        val byKeyword = filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "SHIZUKU")
        assertTrue(ids(byKeyword).contains("Shizuku"))

        val byKeywordOnly = filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "sealed")
        assertTrue(ids(byKeywordOnly).contains("EnvVars"))
    }

    @Test
    fun filterWithNoMatchIsEmptyButNotAnError() {
        assertTrue(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "zzqqxx-no-such-destination").isEmpty())
        assertTrue(filterDestinationIndex(emptyList(), "anything").isEmpty())
    }

    @Test
    fun filterTrimsTheQuery() {
        assertEquals(
            ids(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "backup")),
            ids(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "  backup  ")),
        )
    }

    @Test
    fun indexCoversEverySettingsRouteExceptPlaceholderOnce() {
        val routeIds = SETTINGS_DESTINATION_INDEX
            .filter { it.source == "SettingsRoute" }
            .map { it.id }
        assertEquals(
            listOf(
                "Advanced", "Models", "Permissions", "PhoneControl",
                "Appearance", "About", "Proactive", "Skills", "Backup",
            ),
            routeIds,
        )
        assertFalse(ids(SETTINGS_DESTINATION_INDEX).contains("Placeholder"))
    }

    @Test
    fun indexHasNoDuplicateIdsAcrossSources() {
        val allIds = ids(SETTINGS_DESTINATION_INDEX)
        assertEquals(allIds.size, allIds.toSet().size)
    }

    @Test
    fun indexLabelsUseHumanWordsForRouteIds() {
        val byId = SETTINGS_DESTINATION_INDEX.associateBy { it.id }
        assertEquals("Model", byId.getValue("Models").label)
        assertEquals("Phone control", byId.getValue("PhoneControl").label)
        assertEquals("Language & appearance", byId.getValue("Appearance").label)
        assertEquals("Backup & data", byId.getValue("Backup").label)
        assertEquals("About Shiina", byId.getValue("About").label)
        // Unlisted routes keep their enum name as the label.
        assertEquals("Advanced", byId.getValue("Advanced").label)
    }

    @Test
    fun indexIncludesFeatureKeysAndSettingsPageOnlyNames() {
        val byId = SETTINGS_DESTINATION_INDEX.associateBy { it.id }
        assertEquals("Feature", byId.getValue("MCP servers").source)
        assertEquals("Feature", byId.getValue("Shizuku").source)
        assertEquals("SettingsPage", byId.getValue("EnvVars").source)
        assertEquals("SettingsPage", byId.getValue("SelfCheck").source)
        assertEquals("SettingsPage", byId.getValue("RunStats").source)
        // "Skills" is both a route and a Feature key; the route wins once.
        assertEquals("SettingsRoute", byId.getValue("Skills").source)
    }
}
