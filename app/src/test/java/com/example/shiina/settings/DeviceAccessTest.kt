package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure part of DeviceAccess: the parsing of the colon-separated lists
 * Android keeps in Settings.Secure ("enabled_accessibility_services",
 * "enabled_notification_listeners"). The android.* wrappers cannot run here.
 */
class DeviceAccessTest {

    private val pkg = "com.example.shiina"

    // --- entries / packageOf ---

    @Test
    fun entriesSplitsOnColonsAndDropsBlanks() {
        assertEquals(
            listOf("a/b", "c/d"),
            ComponentList.entries("a/b:c/d"),
        )
        assertEquals(listOf("a/b"), ComponentList.entries("a/b:"))
        assertEquals(listOf("a/b", "c/d"), ComponentList.entries(" a/b : :c/d "))
        assertTrue(ComponentList.entries(null).isEmpty())
        assertTrue(ComponentList.entries("").isEmpty())
        assertTrue(ComponentList.entries("  ").isEmpty())
        assertTrue(ComponentList.entries("::").isEmpty())
    }

    @Test
    fun packageOfTakesThePartBeforeTheSlash() {
        assertEquals(pkg, ComponentList.packageOf("$pkg/$pkg.ShiinaAccessibilityService"))
        assertEquals(pkg, ComponentList.packageOf("$pkg/.ShiinaAccessibilityService"))
        assertEquals(pkg, ComponentList.packageOf(pkg))
        assertEquals(pkg, ComponentList.packageOf(" $pkg/com.other.Service "))
    }

    // --- accessibility service / notification listener listing ---

    @Test
    fun packageIsListedWhenTheRealComponentIsPresent() {
        val raw = "com.other.app/com.other.app.Svc:$pkg/$pkg.ShiinaAccessibilityService"
        assertTrue(ComponentList.isPackageListed(raw, pkg))
    }

    @Test
    fun packageIsListedForAbbreviatedAndPackageOnlyEntries() {
        assertTrue(ComponentList.isPackageListed("$pkg/.ShiinaAccessibilityService", pkg))
        assertTrue(ComponentList.isPackageListed(pkg, pkg))
        assertTrue(ComponentList.isPackageListed("$pkg:$pkg/.Svc", pkg))
    }

    @Test
    fun packageIsNotListedForNullOrEmptyState() {
        assertFalse(ComponentList.isPackageListed(null, pkg))
        assertFalse(ComponentList.isPackageListed("", pkg))
        assertFalse(ComponentList.isPackageListed(":", pkg))
    }

    @Test
    fun packageIsNotListedWhenOnlyAnotherPackageIsEnabled() {
        val raw = "com.other.app/com.other.app.Svc:com.another/com.another.Svc"
        assertFalse(ComponentList.isPackageListed(raw, pkg))
    }

    @Test
    fun prefixAndSuffixPackagesDoNotCountAsOurs() {
        assertFalse(ComponentList.isPackageListed("$pkg.helper/$pkg.helper.Svc", pkg))
        assertFalse(ComponentList.isPackageListed("com.example.shiina2/com.example.shiina2.Svc", pkg))
        // The package must be the component's package half, not a substring of the class.
        assertFalse(ComponentList.isPackageListed("com.other.app/$pkg.Svc", pkg))
    }

    @Test
    fun notificationListenerListUsesTheSameColonSeparatedShape() {
        val raw = "com.other.app/com.other.app.Listener:$pkg/$pkg.ShiinaNotificationListener"
        assertTrue(ComponentList.isPackageListed(raw, pkg))
        assertFalse(ComponentList.isPackageListed("com.other.app/com.other.app.Listener", pkg))
    }

    @Test
    fun blankPackageNameIsNeverListed() {
        assertFalse(ComponentList.isPackageListed(pkg, ""))
        assertFalse(ComponentList.isPackageListed(pkg, "   "))
    }

    // --- exact component matching ---

    @Test
    fun componentIsListedMatchingAbbreviatedFormsEitherWay() {
        val component = "$pkg/$pkg.ShiinaAccessibilityService"
        assertTrue(ComponentList.isComponentListed(component, component))
        assertTrue(ComponentList.isComponentListed("$pkg/.ShiinaAccessibilityService", component))
        assertTrue(ComponentList.isComponentListed("$pkg/$pkg.ShiinaAccessibilityService", "$pkg/.ShiinaAccessibilityService"))
    }

    @Test
    fun componentIsNotListedForADifferentClassInTheSamePackage() {
        val component = "$pkg/$pkg.ShiinaAccessibilityService"
        assertFalse(ComponentList.isComponentListed("$pkg/$pkg.OtherService", component))
        assertFalse(ComponentList.isComponentListed(null, component))
        assertFalse(ComponentList.isComponentListed(component, ""))
    }

    // --- the row model's static shape ---

    @Test
    fun everyAccessHasALabelAndTheOrderIsStable() {
        assertEquals(
            listOf(
                "Notifications",
                "Accessibility service",
                "Display over other apps",
                "Unrestricted battery",
                "Notification access",
                "Default assistant",
            ),
            PhoneAccess.entries.map { it.label },
        )
    }
}
