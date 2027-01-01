package com.elymbot.android.runtime.pluginpackage

import com.elymbot.android.ui.InstalledPluginSummary
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginUpdateAvailabilityTest {
    @Test
    fun activePlatformFactSurvivesUpdateProjection() {
        val ordinary = plugin(version = "1.0.0").copy(pluginId = "ordinary-plugin")
        val platform = plugin(version = "1.0.0").copy(isActivePlatform = true)
        val result = findAvailablePluginUpdates(
            listOf(platform, ordinary),
            listOf(release(version = "1.1.0")),
            trustConfigurationReady = true,
        )

        assertTrue(result[0].isActivePlatform)
        assertFalse(result[1].isActivePlatform)
        assertEquals(reference(version = "1.1.0"), result[0].availableUpdate)
    }

    @Test
    fun onlySameTrustedCompatibleIdentityWithNewerVersionIsAvailable() {
        val installed = listOf(plugin(version = "1.9"))
        val releases = listOf(
            release(version = "1.10"),
            release(version = "2.0", compatible = false),
            release(publisherId = "other-publisher", version = "9.0"),
            release(pluginId = "another-plugin", version = "9.0"),
            release(version = "1.8"),
        )

        val result = findAvailablePluginUpdates(installed, releases, trustConfigurationReady = true)

        assertEquals(reference(version = "1.10"), result.single().availableUpdate)
        val state = pluginState(result)
        assertEquals(1, state.availableUpdateCount)
        assertTrue(state.hasAvailableUpdates)
    }

    @Test
    fun untrustedDirectoryDoesNotExposeUpdateAndFailedInstallKeepsCandidate() {
        val installed = plugin(version = "1.0.0")
        val releases = listOf(release(version = "2.0.0"))

        val untrusted = findAvailablePluginUpdates(listOf(installed), releases, trustConfigurationReady = false)
        assertEquals(null, untrusted.single().availableUpdate)
        assertFalse(pluginState(untrusted).hasAvailableUpdates)

        val stillInstalledAfterFailure = findAvailablePluginUpdates(
            listOf(installed),
            releases,
            trustConfigurationReady = true,
        )
        assertEquals("1.0.0", stillInstalledAfterFailure.single().version)
        assertEquals(reference(version = "2.0.0"), stillInstalledAfterFailure.single().availableUpdate)
        assertEquals(1, pluginState(stillInstalledAfterFailure).availableUpdateCount)
    }

    @Test
    fun publishedInstalledVersionImmediatelyClearsUpdateCount() {
        val installed = plugin(version = "1.9")
        val releases = listOf(release(version = "1.10"), release(version = "2.0"))
        val beforeInstall = findAvailablePluginUpdates(listOf(installed), releases, trustConfigurationReady = true)
        assertEquals(reference(version = "2.0"), beforeInstall.single().availableUpdate)
        assertTrue(pluginState(beforeInstall).hasAvailableUpdates)

        val afterInstall = findAvailablePluginUpdates(
            listOf(installed.copy(version = "2.0", availableUpdate = null)),
            releases,
            trustConfigurationReady = true,
        )
        assertEquals(null, afterInstall.single().availableUpdate)
        assertEquals(0, pluginState(afterInstall).availableUpdateCount)
        assertFalse(pluginState(afterInstall).hasAvailableUpdates)
    }

    @Test
    fun hostVersionCodeGateBlocksOlderAppAllowsMatchingAndNewerApks() {
        val hostApi = "elymbot-plugin-api-v1"
        val abis = setOf("arm64-v8a")

        // Alpha.1 (vc=2) cannot install plugin first released with Alpha.2 (minHostVersionCode=3),
        // but can install Alpha.1 plugin (minHostVersionCode=2).
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 2L),
        )
        assertFalse(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 3L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 2L),
        )

        // Alpha.2 (vc=3) can install Alpha.2 plugin (minHostVersionCode=3) and Alpha.1 plugin (minHostVersionCode=2).
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 3L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 3L),
        )
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 3L),
        )

        // APK-only bump (vc=4) keeps compatibility with existing plugins without modifying their threshold.
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 4L),
        )
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 3L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 4L),
        )

        // Stable channel thresholds evaluate independently by actual versionCode; host API and ABI gates remain enforced.
        assertFalse(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 1L),
        )
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 2L),
        )
        assertFalse(
            isPluginReleaseCompatible("elymbot-plugin-api-v2", abis, minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 5L),
        )
        assertFalse(
            isPluginReleaseCompatible(hostApi, setOf("x86_64"), minHostVersionCode = 2L, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 5L),
        )

        // Legacy entries without minHostVersionCode stay compatible when API and ABI match.
        assertTrue(
            isPluginReleaseCompatible(hostApi, abis, minHostVersionCode = null, hostApi = hostApi, supportedAbis = abis, hostVersionCode = 1L),
        )
    }

    @Test
    fun updateBadgeExcludesIncompatibleHostVersionUntilHostUpgrades() {
        val installedAlpha1 = InstalledPluginSummary(
            pluginId = "qq",
            publisherId = "elymbot",
            version = "0.1.0-alpha.1",
            enabled = true,
            availability = PluginRuntimeAvailability.Active,
            cleanupPending = false,
        )
        val alpha1Releases = listOf(
            PluginReleaseOption(
                reference = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.1"),
                compatible = true,
                minHostVersionCode = 2L,
                minHostVersionName = "0.2.0-alpha.1",
                requiresHostUpdate = false,
            ),
            PluginReleaseOption(
                reference = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.2"),
                compatible = false,
                minHostVersionCode = 3L,
                minHostVersionName = "0.2.0-alpha.2",
                requiresHostUpdate = true,
            ),
        )
        val onAlpha1 = findAvailablePluginUpdates(listOf(installedAlpha1), alpha1Releases, trustConfigurationReady = true)
        assertEquals(null, onAlpha1.single().availableUpdate)
        assertEquals(0, pluginState(onAlpha1).availableUpdateCount)
        assertFalse(pluginState(onAlpha1).hasAvailableUpdates)

        val alpha2Releases = alpha1Releases.map {
            it.copy(compatible = true, requiresHostUpdate = false)
        }
        val onAlpha2 = findAvailablePluginUpdates(listOf(installedAlpha1), alpha2Releases, trustConfigurationReady = true)
        assertEquals(PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.2"), onAlpha2.single().availableUpdate)
        assertEquals(1, pluginState(onAlpha2).availableUpdateCount)
        assertTrue(pluginState(onAlpha2).hasAvailableUpdates)
    }

    private fun plugin(version: String) = InstalledPluginSummary(
        pluginId = "sample-plugin",
        publisherId = "trusted-publisher",
        version = version,
        enabled = true,
        availability = PluginRuntimeAvailability.Active,
        cleanupPending = false,
    )

    private fun release(
        pluginId: String = "sample-plugin",
        publisherId: String = "trusted-publisher",
        version: String,
        compatible: Boolean = true,
    ) = PluginReleaseOption(reference(pluginId, publisherId, version), compatible)

    private fun reference(
        pluginId: String = "sample-plugin",
        publisherId: String = "trusted-publisher",
        version: String,
    ) = PluginReleaseReference(pluginId, publisherId, version)

    private fun pluginState(installed: List<InstalledPluginSummary>) = PluginManagementState(
        trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
        directoryStatus = PluginDistributionStatus.Ready,
        installed = installed,
    )
}
