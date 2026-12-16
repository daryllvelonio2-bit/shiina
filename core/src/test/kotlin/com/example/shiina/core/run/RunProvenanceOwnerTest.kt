package com.example.shiina.core.run

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunProvenanceOwnerTest {
    // A sub-task follows the main task that spawned it: spawned by the owner's task counts as the owner's task, spawned by a group chat or computer does not
    @Test fun childFollowsItsParent() {
        assertTrue(RunProvenance(RunOrigin.Child, Attendance.Unattended, ownerParent = true).ownerTask)
        assertFalse(RunProvenance(RunOrigin.Child, Attendance.Unattended, ownerParent = false).ownerTask)
        assertFalse(RunProvenance(RunOrigin.Child, Attendance.Unattended, groupChat = true, ownerParent = true).ownerTask)
    }
}
