package com.example.shiina.core.learn.knowledge

import com.example.shiina.core.learn.skills.InMemoryPersonalSkills
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.skills.personalSkill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-034: GuideCatalog caching.
 * - items/find/view/fullText must not re-parse personal YAML on every read:
 *   the merged list and the personal-entry bodies are cached under one
 *   (personalVersion, pluginVersion) key.
 * - A real change (new/edited/disabled skill) still misses and rebuilds.
 * - loadBundled is memoized per ClassLoader (bundled index is immutable).
 */
class GuideCatalog034Test {

    private fun catalogWith(personal: InMemoryPersonalSkills): GuideCatalog {
        val bundled = testCatalog(skillMd("bundled-skill"))
        return GuideCatalog.withPersonal(bundled, personal)
    }

    @Test
    fun itemsAndFullTextReuseCacheUntilPersonalSkillChanges() {
        val store = InMemoryPersonalSkills(
            personalSkill("alpha", body = "## Steps\nAlpha body v1"),
        )
        val catalog = catalogWith(store)

        val firstFind = catalog.find("alpha")
        assertEquals(listOf("alpha"), firstFind.map { it.name })
        val firstText = catalog.fullText(catalog.items.first { it.name == "alpha" })
        assertTrue(firstText!!.contains("Alpha body v1"))

        // Same version: identical list instance is served from cache, and
        // repeated fullText/view reads return the cached body.
        val itemsAgain = catalog.items
        assertSame(itemsAgain, catalog.items)
        val secondText = catalog.fullText(catalog.items.first { it.name == "alpha" })
        assertEquals(firstText, secondText)

        // Edit the markdown: version key (name, hashCode, status) changes.
        store.put(
            PersonalSkill(
                name = "alpha",
                markdown = "---\nname: alpha\ndescription: Edited\n---\n## Steps\nAlpha body v2",
                status = SkillStatus.active,
                learnedFrom = "run1",
                replacesDraftOf = null,
                createdAt = 0L,
                outcomes = emptyList(),
            )
        )
        val edited = catalog.fullText(catalog.items.first { it.name == "alpha" })
        assertTrue("stale body after edit: $edited", edited!!.contains("Alpha body v2"))
        val view = catalog.view("alpha")
        assertTrue(view is GuideView.Found)
        assertTrue((view as GuideView.Found).content.contains("Alpha body v2"))

        // Disabling (removing from the active set) drops it from items too.
        store.remove("alpha")
        assertTrue(catalog.items.none { it.name == "alpha" })
    }

    @Test
    fun loadBundledIsMemoizedPerLoader() {
        val loader = fixtureLoader(mapOf(skillMd("memo-skill")))
        val a = GuideCatalog.loadBundled(loader)
        val b = GuideCatalog.loadBundled(loader)
        assertSame(a, b)
        // A fresh fixture loader is a different key (no cross-fixture bleed).
        val other = GuideCatalog.loadBundled(fixtureLoader(mapOf(skillMd("memo-skill"))))
        assertTrue(other !== a)
        assertEquals(a.items.map { it.name }, other.items.map { it.name })
    }

    @Test
    fun personalSkillShadowsBundledWithSameName() {
        val store = InMemoryPersonalSkills(personalSkill("bundled-skill", body = "## Steps\nPersonal override"))
        val catalog = catalogWith(store)
        val hits = catalog.items.filter { it.name == "bundled-skill" }
        assertEquals(1, hits.size)
        assertEquals(PERSONAL_KIND, hits.single().kind)
    }
}
