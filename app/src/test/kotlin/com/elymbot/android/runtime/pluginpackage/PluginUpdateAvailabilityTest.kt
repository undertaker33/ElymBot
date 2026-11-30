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
