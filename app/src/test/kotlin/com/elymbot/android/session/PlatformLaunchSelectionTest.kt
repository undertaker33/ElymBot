package com.elymbot.android.session

import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformLaunchSelectionTest {
    @Test
    fun missingPreferenceSelectsEveryAvailablePlatform() {
        val availablePluginIds = setOf("qq", "timer")

        assertEquals(
            availablePluginIds,
            resolveSelectedLaunchPlatformIds(
                savedPluginIds = null,
                availablePluginIds = availablePluginIds,
            ),
        )
    }

    @Test
    fun explicitlyEmptyPreferenceSelectsNoPlatforms() {
        assertEquals(
            emptySet<String>(),
            resolveSelectedLaunchPlatformIds(
                savedPluginIds = "",
                availablePluginIds = setOf("qq", "timer"),
            ),
        )
    }

    @Test
    fun savedSelectionDropsPlatformsThatAreNoLongerAvailable() {
        assertEquals(
            setOf("qq"),
            resolveSelectedLaunchPlatformIds(
                savedPluginIds = "qq\u001fremoved",
                availablePluginIds = setOf("qq"),
            ),
        )
    }
}
