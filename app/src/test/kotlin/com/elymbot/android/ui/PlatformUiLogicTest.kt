package com.elymbot.android.ui

import com.elymbot.android.R
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqPlatformSettingsRejection
import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformUiLogicTest {
    @Test
    fun artifactTransferPercentageHandlesUnknownAndOutOfRangeTotals() {
        assertEquals(
            25,
            ArtifactTransferProgress(ArtifactTransferPhase.Downloading, downloadedBytes = 25, totalBytes = 100).percentage,
        )
        assertEquals(
            100,
            ArtifactTransferProgress(ArtifactTransferPhase.Verifying, downloadedBytes = 150, totalBytes = 100).percentage,
        )
        assertEquals(
            null,
            ArtifactTransferProgress(ArtifactTransferPhase.Downloading, downloadedBytes = 25, totalBytes = null).percentage,
        )
        assertEquals(
            null,
            ArtifactTransferProgress(ArtifactTransferPhase.Downloading, downloadedBytes = 25, totalBytes = 0).percentage,
        )
    }

    @Test
    fun qqPolicyIssueLabelMapsAllFiveRejectionsDistinctly() {
        assertEquals(
            R.string.elym_qq_reject_invalid_settings,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_SETTINGS),
        )
        assertEquals(
            R.string.elym_qq_reject_store_unavailable,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.SettingsUnavailable, QqPlatformSettingsRejection.STORE_UNAVAILABLE),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_keyword,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_KEYWORD_PATTERN),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_alias,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_rate_limit,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
        )
        assertEquals(
            R.string.elym_qq_settings_conflict,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.SettingsConflict, null),
        )
        assertEquals(
            R.string.elym_invalid_input,
            qqPolicyIssueLabel(setOf(R.string.elym_qq_private_rate), null, null),
        )
    }

    @Test
    fun qqDirectoryFailureMapsAllThreeReasons() {
        assertEquals(R.string.elym_qq_dir_not_connected, QqDirectoryFailure.NOT_CONNECTED.label)
        assertEquals(R.string.elym_qq_dir_unsupported, QqDirectoryFailure.UNSUPPORTED.label)
        assertEquals(R.string.elym_qq_dir_query_failed, QqDirectoryFailure.QUERY_FAILED.label)
    }

    @Test
    fun externalChannelLabelResDistinguishesQqGroupPrivateAndGeneric() {
        assertEquals(R.string.elym_channel_qq_group, externalChannelLabelRes("qq", ExternalConversationKind.GROUP))
        assertEquals(R.string.elym_channel_qq_private, externalChannelLabelRes("qq", ExternalConversationKind.PRIVATE))
        assertEquals(R.string.elym_external_conversation, externalChannelLabelRes("other", ExternalConversationKind.GROUP))
        assertEquals(R.string.elym_external_conversation, externalChannelLabelRes(null, null))
    }

    @Test
    fun pluginRefreshFeedbackCoversReadyCachedAndFailures() {
        val qqRef = PluginReleaseReference(pluginId = "qq", publisherId = "elymbot", version = "0.2.0")
        val qqUpdate = PluginReleaseReference(pluginId = "qq", publisherId = "elymbot", version = "0.3.0")
        val readyWithUpdate = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            trustConfigurationFailure = null,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
            directoryFailure = null,
            usingLastGoodDirectory = false,
            releases = listOf(PluginReleaseOption(qqUpdate, compatible = true)),
            installed = listOf(
                InstalledPluginSummary(
                    pluginId = "qq",
                    publisherId = "elymbot",
                    version = "0.2.0",
                    enabled = true,
                    availability = PluginRuntimeAvailability.Active,
                    cleanupPending = false,
                    availableUpdate = qqUpdate,
                ),
            ),
        )
        assertEquals(
            PluginRefreshFeedback.Success(releaseCount = 1, updateCount = 1),
            resolvePluginRefreshFeedback(readyWithUpdate),
        )
        assertEquals(
            PluginRefreshFeedback.Cached(releaseCount = 1),
            resolvePluginRefreshFeedback(readyWithUpdate.copy(usingLastGoodDirectory = true)),
        )
        assertEquals(
            PluginRefreshFeedback.Failed(R.string.elym_plugins_network_error),
            resolvePluginRefreshFeedback(
                readyWithUpdate.copy(
                    directoryStatus = PluginDistributionStatus.NetworkError,
                    releases = listOf(PluginReleaseOption(qqRef, compatible = true)),
                ),
            ),
        )
        assertEquals(
            PluginRefreshFeedback.Failed(R.string.elym_plugins_unconfigured),
            resolvePluginRefreshFeedback(
                readyWithUpdate.copy(trustConfigurationStatus = PluginTrustConfigurationStatus.NotConfigured),
            ),
        )
        assertEquals(
            PluginRefreshFeedback.Loading,
            resolvePluginRefreshFeedback(readyWithUpdate.copy(directoryStatus = PluginDistributionStatus.Loading)),
        )
    }
}
