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
}
