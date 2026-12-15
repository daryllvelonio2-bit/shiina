package com.example.shiina.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectCodecTest {

    private fun file() = ProjectFile(
        projects = listOf(
            ProjectRecord(
                id = "p1", name = "House hunt", createdAtMs = 1_700_000_000_000L,
                env = mapOf("CITY" to "Manila", "BUDGET" to "25000"),
                conversationIds = listOf("c1", "c2"),
            ),
            ProjectRecord(id = "p2", name = "Empty project", createdAtMs = 2L),
        ),
    )

    @Test
    fun roundTripKeepsEveryField() {
        assertEquals(file(), ProjectCodec.decode(ProjectCodec.encode(file())))
    }

    @Test
    fun decodeToleratesUnknownKeysAndGarbage() {
        val raw = ProjectCodec.encode(file())
        val withExtra = raw.replaceFirst("{", "{\"futureField\":\"ignored\",")
        assertEquals(file(), ProjectCodec.decode(withExtra))

        assertNull(ProjectCodec.decode(""))
        assertNull(ProjectCodec.decode("not json"))
        assertNull(ProjectCodec.decode("{\"projects\":\"wrong type\"}"))
        assertNull(ProjectCodec.decode("[]"))
    }

    @Test
    fun encodeOfAnEmptyStoreIsReadable() {
        val empty = ProjectCodec.decode(ProjectCodec.encode(ProjectFile()))!!
        assertTrue(empty.projects.isEmpty())
    }

    @Test
    fun envAndMembershipSurviveUnicodeAndQuotes() {
        val f = ProjectFile(
            projects = listOf(
                ProjectRecord(
                    id = "p\"1", name = "Café \"plans\" — niño", createdAtMs = 7L,
                    env = mapOf("PATH-LIKE" to "a=b\nc", "" to "blank key kept"),
                    conversationIds = listOf("x", "y"),
                ),
            ),
        )
        assertEquals(f, ProjectCodec.decode(ProjectCodec.encode(f)))
    }
}
