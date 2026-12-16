package com.example.shiina.core.run

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Test

/** P31 core: retest hint only appended to model failures with an untested provider. */
class RetestHintTest {
    private val hint: (String) -> String = { "Test $it again in Settings" }

    @Test fun modelFailureWithUntestedProviderGetsHintLine() {
        val end = TaskState.Failed("boom", FailKind.Model)
        val hinted = RetestHint.apply(end, "acme", hint)
        assertEquals("boom\nTest acme again in Settings", (hinted as TaskState.Failed).reason)
    }

    @Test fun otherOutcomesUnchanged() {
        val gaveUp = TaskState.Failed("no", FailKind.GaveUp)
        assertEquals(gaveUp, RetestHint.apply(gaveUp, "acme", hint))
        val tested = TaskState.Failed("boom", FailKind.Model)
        assertEquals(tested, RetestHint.apply(tested, null, hint))
        val ok = TaskState.Succeeded("done")
        assertEquals(ok, RetestHint.apply(ok, "acme", hint))
    }
}
