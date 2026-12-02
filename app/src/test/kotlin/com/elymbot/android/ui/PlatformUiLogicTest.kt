package com.elymbot.android.ui

import com.elymbot.android.R
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformStartupStage
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqPlatformSettingsRejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun transferProgressFormatsPhaseLabelsAndByteSummaries() {
        val fresh = ArtifactTransferProgress(ArtifactTransferPhase.Downloading, 512L * 1024, 2L * 1024 * 1024, resumed = false)
        assertEquals(R.string.elym_transfer_downloading, fresh.phaseLabelRes())
        assertEquals("512 KB / 2.0 MB", fresh.byteSummaryText())

        val resumed = fresh.copy(resumed = true)
        assertEquals(R.string.elym_transfer_resuming, resumed.phaseLabelRes())

        val verifying = fresh.copy(phase = ArtifactTransferPhase.Verifying)
        assertEquals(R.string.elym_transfer_verifying, verifying.phaseLabelRes())

        val installing = fresh.copy(phase = ArtifactTransferPhase.Installing)
        assertEquals(R.string.elym_transfer_installing, installing.phaseLabelRes(isUpdate = false))
        assertEquals(R.string.elym_plugin_progress_updating_install, installing.phaseLabelRes(isUpdate = true))

        val unknownTotal = ArtifactTransferProgress(ArtifactTransferPhase.Downloading, 1_572_864L, null)
        assertEquals("1.5 MB", unknownTotal.byteSummaryText())
    }

    @Test
    fun platformStartupProgressMapsStagesAndVisibility() {
        val extracting = PlatformRuntimeState(PlatformRuntimePhase.PREPARING, progressPercent = 30)
        assertTrue(extracting.isShowingStartupProgress())
        assertEquals(PlatformStartupStage.EXTRACTING_ROOTFS, extracting.startupStage)
        assertEquals(R.string.elym_qq_stage_extracting_rootfs, extracting.startupLabelRes())
        assertEquals(R.string.elym_qq_startup_notice_foreground, extracting.startupNoticeRes())

        val startingGuest = PlatformRuntimeState(PlatformRuntimePhase.STARTING, progressPercent = 73)
        assertTrue(startingGuest.isShowingStartupProgress())
        assertEquals(PlatformStartupStage.STARTING_GUEST, startingGuest.startupStage)
        assertEquals(R.string.elym_qq_stage_starting_guest, startingGuest.startupLabelRes())
        assertEquals(R.string.elym_qq_startup_notice_foreground, startingGuest.startupNoticeRes())

        val startingGuestAt85 = PlatformRuntimeState(PlatformRuntimePhase.STARTING, progressPercent = 85)
        assertEquals(R.string.elym_qq_stage_starting_guest, startingGuestAt85.startupLabelRes())
        assertEquals(R.string.elym_qq_startup_notice_foreground, startingGuestAt85.startupNoticeRes())

        val startingService = PlatformRuntimeState(PlatformRuntimePhase.STARTING, progressPercent = 93)
        assertEquals(R.string.elym_qq_stage_starting_guest, startingService.startupLabelRes())

        val connecting = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING, progressPercent = 95)
        assertTrue(connecting.isShowingStartupProgress())
        assertEquals(R.string.elym_qq_stage_connecting, connecting.startupLabelRes())
        assertEquals(R.string.elym_qq_startup_notice_connecting, connecting.startupNoticeRes())

        val waitingQr = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, progressPercent = 95)
        assertFalse(waitingQr.isShowingStartupProgress())

        val connected = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, progressPercent = 100)
        assertFalse(connected.isShowingStartupProgress())
    }

    @Test
    fun aboutVersionFormattingSeparatesShortChipAndFullBuildLabel() {
        assertEquals("0.2.0", shortDisplayVersion("0.2.0"))
        assertEquals("0.2.0", shortDisplayVersion("0.2.0-alpha.2"))
        assertEquals("0.2.0", shortDisplayVersion("0.2.0-alpha.2-debug"))

        assertEquals("0.2.0 (3)", formatFullVersionLabel("0.2.0", 3L, "stable", isDebug = false))
        assertEquals("0.2.0-debug (3)", formatFullVersionLabel("0.2.0", 3L, "stable", isDebug = true))
        assertEquals("0.2.0-alpha.2 (3)", formatFullVersionLabel("0.2.0-alpha.2", 3L, "alpha", isDebug = false))
        assertEquals("0.2.0-alpha.2-debug (3)", formatFullVersionLabel("0.2.0-alpha.2-debug", 3L, "alpha", isDebug = true))
        assertEquals("0.2.0-alpha-debug (3)", formatFullVersionLabel("0.2.0", 3L, "alpha", isDebug = true))
    }
}
