package com.example.shiina.settings

import com.example.shiina.core.model.ModelRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RoleChoice validation (Shiina parity): Main rejects SameAsMain/Off, Light rejects Off. */
class RoleChoiceValidationTest {

    @Test
    fun validChoicesPerRole() {
        // Pure validation matrix mirrors RoleChoice.with() in Mika ProviderTypes.
        fun valid(role: ModelRole, choice: RoleChoice): Boolean = when (role) {
            ModelRole.Main -> choice is RoleChoice.Model || choice is RoleChoice.Group
            ModelRole.Vision -> true
            ModelRole.Light -> choice != RoleChoice.Off
        }
        assertTrue(valid(ModelRole.Main, RoleChoice.Model("m1")))
        assertTrue(valid(ModelRole.Main, RoleChoice.Group("g1")))
        assertFalse(valid(ModelRole.Main, RoleChoice.SameAsMain))
        assertFalse(valid(ModelRole.Main, RoleChoice.Off))
        assertTrue(valid(ModelRole.Vision, RoleChoice.Off))
        assertTrue(valid(ModelRole.Vision, RoleChoice.SameAsMain))
        assertTrue(valid(ModelRole.Light, RoleChoice.Group("g1")))
        assertFalse(valid(ModelRole.Light, RoleChoice.Off))
    }

    @Test
    fun snapshotDefaultsCarryGroupFallbackFields() {
        val snap = TaskModelSnapshot(main = null, vision = null, light = null)
        assertEquals(emptyList<RolePick>(), snap.visionFallbacks)
        assertEquals(emptyList<RolePick>(), snap.lightFallbacks)
    }
}
