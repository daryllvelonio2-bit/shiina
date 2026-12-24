package com.example.shiina.skills

import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.SkillOrigin
import com.example.shiina.core.learn.skills.SkillRevision
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.settings.SkillEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the pure P145 helpers: update-check eligibility and revision ordering/labels. */
class SkillsScreenTest {

    private fun skill(origin: SkillOrigin?) = PersonalSkill(
        name = "demo",
        markdown = "---\nname: demo\ndescription: Demo\n---\n# Demo\n",
        status = SkillStatus.active,
        learnedFrom = null,
        replacesDraftOf = null,
        createdAt = 0L,
        outcomes = emptyList(),
        origin = origin,
    )

    @Test
    fun linkImportedSkillCanCheckUpdates() {
        assertTrue(skillCanCheckUpdate(skill(SkillOrigin(kind = SkillOrigin.KIND_GITHUB, url = "https://github.com/a/b"))))
        assertTrue(skillCanCheckUpdate(skill(SkillOrigin(kind = SkillOrigin.KIND_URL, url = "http://example.com/s.zip"))))
    }

    @Test
    fun skillWithoutHttpOriginCannotCheckUpdates() {
        assertFalse(skillCanCheckUpdate(skill(null)))
        assertFalse(skillCanCheckUpdate(skill(SkillOrigin(kind = SkillOrigin.KIND_FILE, url = "SKILL.md"))))
        assertFalse(skillCanCheckUpdate(skill(SkillOrigin(kind = SkillOrigin.KIND_SHARE, url = null))))
        assertFalse(skillCanCheckUpdate(skill(SkillOrigin(kind = SkillOrigin.KIND_PASTE, url = "paste"))))
    }

    @Test
    fun revisionsSortNewestFirst() {
        val sorted = sortedSkillRevisions(
            listOf(
                SkillRevision(id = "old", operation = "edit", atMs = 10L),
                SkillRevision(id = "new", operation = "update", atMs = 30L),
                SkillRevision(id = "mid", operation = "edit", atMs = 20L),
            ),
        )
        assertEquals(listOf("new", "mid", "old"), sorted.map { it.id })
    }

    @Test
    fun revisionLabelNamesOperationAndHandlesUnknownDate() {
        assertEquals("Earlier version", skillRevisionLabel(SkillRevision(id = "r1", operation = "", atMs = 0L)))
        assertTrue(skillRevisionLabel(SkillRevision(id = "r2", operation = "update", atMs = 1_700_000_000_000L)).startsWith("update · "))
    }

    @Test
    fun taughtSkillIsShownOnlyOnceAcrossSections() {
        val personal = listOf(skill(null).copy(name = "Taught"))
        val registry = listOf(SkillEntry("taught"), SkillEntry("registry-only"))
        assertEquals(listOf("registry-only"), uniqueDeviceSkills(registry, personal).map { it.name })
        val auto = listOf(AutoLearnedSkillUi("taught"), AutoLearnedSkillUi("registry-only"), AutoLearnedSkillUi("fresh"))
        assertEquals(listOf("fresh"), uniqueAutoLearnedSkills(auto, personal, registry).map { it.name })
    }

    @Test
    fun unifiedListShowsEachSkillOnceWithOriginBadge() {
        val taught = skill(null).copy(name = "Taught", source = "user")
        val imported = skill(SkillOrigin(kind = SkillOrigin.KIND_GITHUB)).copy(name = "Imported")
        val learned = skill(null).copy(name = "AutoOne", learnedFrom = "task-1")
        val registryDup = SkillEntry("taught")
        val autoDup = AutoLearnedSkillUi("imported")
        val registryOnly = SkillEntry("reg-only", description = "desc")
        val autoOnly = AutoLearnedSkillUi("fresh", trial = true)
        val rows = unifiedSkillRows(listOf(taught, imported, learned), listOf(registryDup, registryOnly), listOf(autoDup, autoOnly, AutoLearnedSkillUi("taught")))
        assertEquals(listOf("Taught", "Imported", "AutoOne", "reg-only", "fresh"), rows.map { it.name })
        assertEquals(listOf("Taught", "Imported", "Auto", "Device", "Auto"), rows.map { it.originBadge })
        // Trial auto row is the only Trial-filter hit; taught user-sourced is Active-not-trial.
        assertEquals(listOf("fresh"), filterUnifiedRows(rows, PersonalSkillFilter.Trial).map { it.name })
        assertEquals(listOf("Taught", "Imported", "AutoOne", "reg-only"), filterUnifiedRows(rows, PersonalSkillFilter.Active).map { it.name })
        // Registry-only paused row reads Paused.
        val pausedRows = unifiedSkillRows(emptyList(), listOf(SkillEntry("off", enabled = false)), emptyList())
        assertEquals(listOf("off"), filterUnifiedRows(pausedRows, PersonalSkillFilter.Paused).map { it.name })
        assertEquals(emptyList<String>(), filterUnifiedRows(pausedRows, PersonalSkillFilter.Active).map { it.name })
        // Every row appears exactly once even when all three stores name it.
        val allThree = unifiedSkillRows(listOf(skill(null).copy(name = "Same")), listOf(SkillEntry("same")), listOf(AutoLearnedSkillUi("same")))
        assertEquals(listOf("Same"), allThree.map { it.name })
    }
}
