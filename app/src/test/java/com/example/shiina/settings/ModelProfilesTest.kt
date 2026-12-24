package com.example.shiina.settings

import com.example.shiina.core.model.ModelRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of IMP-162 model profiles: seeding the
 * shipped presets from saved picks (never inventing ids), the alternate
 * light model, and the persisted JSON round-trip. The SharedPreferences
 * halves need Android; everything tested here does not.
 */
class ModelProfilesTest {

    private fun provider(name: String, models: List<String>) = StoredProvider(
        name = name,
        baseUrl = "https://example.invalid/v1",
        apiKey = "",
        models = models,
    )

    private val stored = listOf(
        provider("OpenAI", listOf("gpt-5", "gpt-5-mini")),
        provider("Gemini", listOf("gemini-2.5-flash")),
    )

    @Test
    fun savedModelsDedupesInStoredOrder() {
        val saved = ModelProfiles.savedModels(stored + provider("Dup", listOf("gpt-5", "  ")))
        assertEquals(
            listOf("gpt-5", "gpt-5-mini", "gemini-2.5-flash"),
            saved.map { it.model },
        )
        assertEquals("OpenAI", saved[0].providerName)
    }

    @Test
    fun alternateIsFirstSavedModelThatIsNotMain() {
        val saved = ModelProfiles.savedModels(stored)
        assertEquals("gpt-5-mini", ModelProfiles.alternateModel(saved, "gpt-5"))
        assertNull(ModelProfiles.alternateModel(saved.take(1), "gpt-5"))
        assertNull(ModelProfiles.alternateModel(emptyList(), null))
    }

    @Test
    fun builtinsSeededFromSavedMainAndNeverInventIds() {
        val saved = ModelProfiles.savedModels(stored)
        val list = ModelProfiles.builtins("gpt-5", saved)
        assertEquals(listOf("Coding", "Fast", "Deep", "Privacy"), list.map { it.name })
        assertTrue(list.all { it.builtin })
        val coding = list[0]
        assertEquals("gpt-5", coding.mainModel)
        assertEquals("gpt-5", coding.lightModel)
        assertEquals("Use main model", coding.visionModel)
        assertEquals(mapOf(ModelRole.Main to "high"), coding.efforts)
        // Fast prefers a different saved model for the light tier.
        assertEquals("gpt-5-mini", list[1].lightModel)
        assertEquals("low", list[1].efforts[ModelRole.Main])
        assertEquals("xhigh", list[2].efforts[ModelRole.Main])
        // Privacy clears the decision pick and keeps manual confirmations.
        assertNull(list[3].decisionModel)
        assertEquals("gpt-5-mini", list[3].lightModel)
    }

    @Test
    fun builtinsFallbackWhenMainPickNoLongerSaved() {
        val saved = ModelProfiles.savedModels(stored)
        val list = ModelProfiles.builtins("gone-model", saved)
        assertEquals("gpt-5", list[0].mainModel)
        assertEquals(
            listOf("gpt-5", "gpt-5-mini", "gemini-2.5-flash"),
            saved.map { it.model },
        )
    }

    @Test
    fun builtinsStayEmptyPicksWhenNothingSaved() {
        val list = ModelProfiles.builtins(null, emptyList())
        assertEquals(4, list.size)
        assertTrue(list.all { it.mainModel == null && it.lightModel == null })
    }

    @Test
    fun jsonRoundTripPreservesPicksEffortsAndPersona() {
        val profile = ModelProfile(
            name = "Mine",
            mainModel = "gpt-5",
            visionModel = "gemini-2.5-flash",
            lightModel = "gpt-5-mini",
            decisionModel = "gpt-5-mini",
            efforts = mapOf(ModelRole.Main to "high", ModelRole.Light to null),
            personaName = "Calm",
        )
        val raw = ModelProfiles.profilesToJson(listOf(profile))
        assertTrue(raw.contains("\"decision\""))
        val parsed = ModelProfiles.profilesFromJson(raw)
        assertEquals(1, parsed.size)
        assertEquals(profile.mainModel, parsed[0].mainModel)
        assertEquals(profile.visionModel, parsed[0].visionModel)
        assertEquals(profile.lightModel, parsed[0].lightModel)
        assertEquals(profile.decisionModel, parsed[0].decisionModel)
        assertEquals("high", parsed[0].efforts[ModelRole.Main])
        assertEquals("Calm", parsed[0].personaName)
    }

    @Test
    fun jsonGarbageAndBlankNamesFallBackHonestly() {
        assertEquals(emptyList<ModelProfile>(), ModelProfiles.profilesFromJson(null))
        assertEquals(emptyList<ModelProfile>(), ModelProfiles.profilesFromJson(""))
        assertEquals(emptyList<ModelProfile>(), ModelProfiles.profilesFromJson("not json"))
        assertEquals(
            emptyList<ModelProfile>(),
            ModelProfiles.profilesFromJson("""[{"main":"gpt-5"}]"""),
        )
    }

    @Test
    fun jsonUnknownEffortRolesAreDropped() {
        val parsed = ModelProfiles.profilesFromJson(
            """[{"name":"X","main":"gpt-5","efforts":{"Nope":"high","Main":"bogus","Light":"low"}}]""",
        )
        assertEquals(1, parsed.size)
        assertEquals(mapOf(ModelRole.Light to "low"), parsed[0].efforts)
    }

    @Test
    fun effortWritesReplaceEveryRoleAndClearUnspecified() {
        // Replacement semantics: a role the preset does not name is
        // cleared, so a previously applied preset's effort never leaks.
        val coding = ModelProfile(name = "Coding", efforts = mapOf(ModelRole.Main to "high"))
        assertEquals(
            mapOf<ModelRole, String?>(
                ModelRole.Main to "high",
                ModelRole.Vision to null,
                ModelRole.Light to null,
            ),
            ModelProfiles.effortWrites(coding),
        )
        // A role named with a null effort clears; a named level lands.
        val fast = ModelProfile(
            name = "Fast",
            efforts = mapOf(ModelRole.Main to "low", ModelRole.Light to null),
        )
        assertEquals("low", ModelProfiles.effortWrites(fast)[ModelRole.Main])
        assertNull(ModelProfiles.effortWrites(fast)[ModelRole.Light])
        // No efforts at all clears every role.
        assertEquals(
            ModelRole.entries.associateWith { null },
            ModelProfiles.effortWrites(ModelProfile(name = "Bare")),
        )
    }

    @Test
    fun effortWritesNormalizeUnknownLevelsToClears() {
        // Hand-built profiles can carry a level apply would never persist;
        // the writes normalize it to a clear so isActive/apply agree.
        val weird = ModelProfile(
            name = "Weird",
            efforts = mapOf(ModelRole.Main to "bogus", ModelRole.Light to "  "),
        )
        assertEquals(ModelRole.entries.associateWith { null }, ModelProfiles.effortWrites(weird))
    }

    @Test
    fun nextProfileNameSkipsGapsAndIgnoresNonNumericNames() {
        assertEquals("Profile 1", ModelProfiles.nextProfileName(emptyList()))
        assertEquals(
            "Profile 1",
            ModelProfiles.nextProfileName(listOf(ModelProfile(name = "Coding", builtin = true))),
        )
        // Deleting Profile 2 must not reuse it while Profile 3 exists.
        assertEquals(
            "Profile 4",
            ModelProfiles.nextProfileName(
                listOf(ModelProfile(name = "Profile 1"), ModelProfile(name = "Profile 3")),
            ),
        )
        assertEquals(
            "Profile 2",
            ModelProfiles.nextProfileName(listOf(ModelProfile(name = "Profile 1"))),
        )
        // Look-alike names do not count.
        assertEquals(
            "Profile 1",
            ModelProfiles.nextProfileName(listOf(ModelProfile(name = "Profile 01"))),
        )
        assertEquals(
            "Profile 1",
            ModelProfiles.nextProfileName(listOf(ModelProfile(name = "profile 9"))),
        )
    }
}
