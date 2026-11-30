package com.elymbot.android.runtime.pluginpackage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginVersionComparisonTest {
    @Test
    fun comparesNumericComponentsInsteadOfLexicographicText() {
        assertTrue(isPluginVersionNewer("1.9", "1.10"))
        assertTrue(isPluginVersionNewer("1.2.9", "1.3.0"))
        assertFalse(isPluginVersionNewer("1.10", "1.9"))
    }

    @Test
    fun acceptsOnlyStrictlyNewerVersions() {
        assertTrue(isPluginVersionNewer("1.2", "1.2.1"))
        assertFalse(isPluginVersionNewer("1.2", "1.2.0"))
        assertFalse(isPluginVersionNewer("2.0.0", "1.9.9"))
    }

    @Test
    fun followsSemanticPrereleasePrecedence() {
        assertTrue(isPluginVersionNewer("1.0.0-alpha.2", "1.0.0-alpha.10"))
        assertTrue(isPluginVersionNewer("1.0.0-rc.1", "1.0.0"))
        assertFalse(isPluginVersionNewer("1.0.0", "1.0.0-rc.1"))
    }

    @Test
    fun ignoresBuildMetadataAndRejectsInvalidVersions() {
        assertFalse(isPluginVersionNewer("1.0.0+build.1", "1.0.0+build.2"))
        assertFalse(isPluginVersionNewer("latest", "999"))
        assertFalse(isPluginVersionNewer("1.0.0", "1.0.0-01"))
    }
}
