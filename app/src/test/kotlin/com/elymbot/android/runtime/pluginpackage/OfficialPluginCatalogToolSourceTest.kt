package com.elymbot.android.runtime.pluginpackage

import com.elymbot.android.ui.InstalledPluginSummary
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialPluginCatalogToolSourceTest {
    @Test
    fun catalogListsOnlyCompatibleUninstalledPluginsAfterRuntimeRestoration() = runBlocking {
        val state = MutableStateFlow(
            PluginManagementState(
                trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
                restorationComplete = true,
                directoryStatus = PluginDistributionStatus.Ready,
                releases = listOf(
                    release(pluginId = "installed-plugin", publisherId = "new-publisher", compatible = true),
                    release(pluginId = "available-plugin", publisherId = "verified-publisher", compatible = true),
                    release(pluginId = "incompatible-plugin", publisherId = "verified-publisher", compatible = false),
                ),
                installed = listOf(
                    InstalledPluginSummary(
                        pluginId = "installed-plugin",
                        publisherId = "installed-publisher",
                        version = "1.0.0",
                        enabled = true,
                        availability = PluginRuntimeAvailability.Active,
                        cleanupPending = false,
                    ),
                ),
            ),
        )
        var refreshCount = 0
        val source = OfficialPluginCatalogToolSource(state) { refreshCount += 1 }
        val originalState = state.value

        assertEquals(setOf(ToolScope.MAIN_SESSION), source.definition.scopes)
        assertTrue(source.definition.description.contains("read-only"))
        assertTrue(source.definition.description.contains("Use uninstalledCompatibleReleases for recommendations."))

        val rejected = source.execute(
            call = call(),
            context = context(ToolScope.PERSONA_SESSION),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, rejected.status)
        assertEquals(0, refreshCount)

        val result = source.execute(
            call = call(),
            context = context(ToolScope.MAIN_SESSION),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals(1, refreshCount)
        assertEquals("installed-plugin@1.2.0, available-plugin@1.2.0", field(result.content, "releases"))
        assertEquals("Ready", field(result.content, "installationStatus"))
        assertEquals(
            "pluginId=available-plugin, publisherId=verified-publisher, version=1.2.0",
            field(result.content, "uninstalledCompatibleReleases"),
        )
        assertEquals(originalState, state.value)
    }

    @Test
    fun catalogDoesNotClaimUninstalledPluginsDuringRuntimeRestoration() = runBlocking {
        val state = MutableStateFlow(
            PluginManagementState(
                trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
                restorationComplete = false,
                directoryStatus = PluginDistributionStatus.Ready,
                releases = listOf(release(pluginId = "pending-plugin", publisherId = "verified-publisher")),
            ),
        )
        val source = OfficialPluginCatalogToolSource(state) {}

        val result = source.execute(
            call = call(),
            context = context(ToolScope.MAIN_SESSION),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals("pending-plugin@1.2.0", field(result.content, "releases"))
        assertEquals("Restoring", field(result.content, "installationStatus"))
        assertEquals("unavailable", field(result.content, "uninstalledCompatibleReleases"))
    }

    @Test
    fun catalogRequiresCurrentOrLastGoodVerifiedDirectoryForRecommendations() = runBlocking {
        val unverifiedState = MutableStateFlow(
            PluginManagementState(
                trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
                restorationComplete = true,
                directoryStatus = PluginDistributionStatus.NetworkError,
                releases = listOf(release(pluginId = "stale-plugin", publisherId = "verified-publisher")),
            ),
        )
        val unverifiedSource = OfficialPluginCatalogToolSource(unverifiedState) {}

        val withoutDirectory = unverifiedSource.execute(
            call = call(),
            context = context(ToolScope.MAIN_SESSION),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, withoutDirectory.status)
        assertEquals("stale-plugin@1.2.0", field(withoutDirectory.content, "releases"))
        assertEquals("Ready", field(withoutDirectory.content, "installationStatus"))
        assertEquals("unavailable", field(withoutDirectory.content, "uninstalledCompatibleReleases"))

        val cachedState = MutableStateFlow(
            unverifiedState.value.copy(usingLastGoodDirectory = true),
        )
        val cachedSource = OfficialPluginCatalogToolSource(cachedState) {}

        val withVerifiedCache = cachedSource.execute(
            call = call(),
            context = context(ToolScope.MAIN_SESSION),
            onProgress = {},
        )

        assertEquals("true", field(withVerifiedCache.content, "usingLastGoodDirectory"))
        assertEquals("pluginId=stale-plugin, publisherId=verified-publisher, version=1.2.0", field(withVerifiedCache.content, "uninstalledCompatibleReleases"))
    }

    private fun release(
        pluginId: String,
        publisherId: String,
        compatible: Boolean = true,
    ) = PluginReleaseOption(
        reference = PluginReleaseReference(pluginId, publisherId, "1.2.0"),
        compatible = compatible,
    )

    private fun call() = ModelToolCall("catalog-call", "official_plugin_catalog", "{}")

    private fun context(scope: ToolScope) = ToolExecutionContext(
        sessionId = "main",
        turnSequence = 1,
        attemptId = "attempt",
        historyUpperBoundExclusive = 1,
        scope = scope,
    )

    private fun field(content: String, name: String): String =
        content.substringAfter("$name=").substringBefore("; ")
}
