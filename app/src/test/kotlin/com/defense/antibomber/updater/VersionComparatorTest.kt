package com.defense.antibomber.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionComparatorTest {

    @Test
    fun normalizeTrimsSpacesPrefixAndBuildMetadataWhileKeepingPreRelease() {
        assertEquals("2.9.0-beta.1", VersionComparator.normalize("v2.9.0-beta.1"))
        assertEquals("2.10.1", VersionComparator.normalize("  V2.10.1  "))
        assertEquals("2.9.0", VersionComparator.normalize("2.9.0+12"))
        assertEquals("2.9.0-rc.1", VersionComparator.normalize("v2.9.0-rc.1+build.42"))
        assertEquals("", VersionComparator.normalize(null))
        assertEquals("", VersionComparator.normalize("   "))
    }

    @Test
    fun comparesCoreNumericSegmentsAndPrefixes() {
        assertTrue(VersionComparator.compare("2.10", "2.9") > 0)
        assertTrue(VersionComparator.compare("2.9", "2.10") < 0)
        assertEquals(0, VersionComparator.compare("2.9.0", "2.9"))
        assertEquals(0, VersionComparator.compare("v2.9", "2.9"))
        assertTrue(VersionComparator.compare("V2.10.1", "2.10.0") > 0)
        assertTrue(VersionComparator.isNewer("V2.10.1", "2.10.0"))
        assertFalse(VersionComparator.isNewer("v2.9", "2.9.0"))
    }

    @Test
    fun followsSemVerPreReleasePrecedence() {
        assertTrue(VersionComparator.compare("2.9.0-beta.1", "2.9.0") < 0)
        assertTrue(VersionComparator.compare("2.9.0", "2.9.0-beta.1") > 0)
        assertTrue(VersionComparator.compare("2.9.0-rc.1", "2.9.0") < 0)
        assertTrue(VersionComparator.compare("2.9.0-beta.2", "2.9.0-beta.10") < 0)
        assertTrue(VersionComparator.compare("2.9.0-alpha.1", "2.9.0-beta.1") < 0)
        assertTrue(VersionComparator.compare("2.9.0-1", "2.9.0-alpha") < 0)
        assertTrue(VersionComparator.compare("2.9.0-alpha", "2.9.0-alpha.1") < 0)
        assertEquals(0, VersionComparator.compare("v2.9.0-beta.2", "2.9.0-beta.02"))
    }

    @Test
    fun ignoresBuildMetadataInPrecedence() {
        assertEquals(0, VersionComparator.compare("2.9.0+12", "2.9.0"))
        assertEquals(0, VersionComparator.compare("2.9.0+abc", "2.9.0+xyz"))
        assertEquals(0, VersionComparator.compare("2.9.0-beta.1+5", "2.9.0-beta.1+99"))
    }

    @Test
    fun handlesMalformedAndEmptyInputsWithoutThrowing() {
        assertEquals(0, VersionComparator.compare("", ""))
        assertEquals(0, VersionComparator.compare(null, ""))
        assertEquals(0, VersionComparator.compare("abc", "abc"))
        assertEquals(0, VersionComparator.compare("...", "..."))

        assertTrue(VersionComparator.compare("2.9.0", "") > 0)
        assertTrue(VersionComparator.compare("2.9.0", null) > 0)
        assertTrue(VersionComparator.compare("2.9.0", "abc") > 0)
        assertTrue(VersionComparator.compare("2.9.0", "...") > 0)
        assertTrue(VersionComparator.compare("abc", "2.9.0") < 0)
        assertFalse(VersionComparator.isNewer("abc", "2.9.0"))
        assertFalse(VersionComparator.isNewer("...", "2.9.0"))
    }
}
