package com.example.shiina.core.miniapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeErrorsTest {
    @Test fun blankProbeErrorsAreNotFailures() {
        // A shiina-form page always carries a hidden, empty error box; collecting its text must not fail the save.
        assertTrue(meaningfulProbeErrors(listOf("")).isEmpty())
        assertTrue(meaningfulProbeErrors(listOf("  ", "\t")).isEmpty())
        assertTrue(meaningfulProbeErrors(emptyList()).isEmpty())
    }

    @Test fun realErrorsAreTrimmedAndDeduped() {
        assertEquals(
            listOf("no_table: entries", "console error: boom"),
            meaningfulProbeErrors(listOf(" no_table: entries ", "", "console error: boom", "no_table: entries")),
        )
    }
}
