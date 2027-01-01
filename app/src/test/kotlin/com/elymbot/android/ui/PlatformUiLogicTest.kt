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
    fun personaActivationRequiresAnInstalledPlatformAndNoMainSession() {
        val tool = InstalledPluginSummary(
            "example", "publisher", "1", enabled = true,
            availability = PluginRuntimeAvailability.Active, cleanupPending = false,
        )
        val platform = tool.copy(isActivePlatform = true)
        assertTrue(needsPlatformPersona(null, listOf(platform)))
        assertFalse(needsPlatformPersona("main", listOf(platform)))
        assertFalse(needsPlatformPersona(null, listOf(tool)))
        assertFalse(needsPlatformPersona(null, emptyList()))
        for (id in listOf(QqPluginId, WechatPluginId, BotPluginId, QrBotPluginId)) {
            val legacy = tool.copy(pluginId = id, enabled = false, availability = PluginRuntimeAvailability.Disabled)
            assertTrue(needsPlatformPersona(null, listOf(legacy)))
            assertFalse(needsPlatformPersona("main", listOf(legacy)))
        }
    }

    @Test
    fun batchStartReportsMissingAccountTypeOnlyForCommunityAndQq() {
        fun label(id: String, action: PlatformBatchAction = PlatformBatchAction.Start) =
            PlatformBatchActionOutcome.Failed(id, PlatformUiFailure.InvalidBinding)
                .batchFailureLabel(action, setOf("community"))

        assertEquals(R.string.qq_type_required, label("community"))
        assertEquals(R.string.qq_type_required, label(QqPluginId))
        assertEquals(R.string.wx_rejected, label(WechatPluginId))
        assertEquals(R.string.elym_qq_invalid_binding, label("other"))
        assertEquals(R.string.elym_qq_invalid_binding, label(QqPluginId, PlatformBatchAction.Stop))
        assertEquals(R.string.elym_qq_invalid_binding, PlatformUiFailure.InvalidBinding.label)
    }

    @Test
    fun webPluginHasALocalizedNameWithoutRenamingToolsOrUnknownPlugins() {
        assertEquals(R.string.elym_plugin_web_search, pluginNameResource("web-search"))
        assertEquals(null, pluginNameResource("web_search"))
        assertEquals(null, pluginNameResource("unknown"))
    }

    @Test
    fun historyPageMatchesTheQqFetchLimit() {
        assertEquals(50, QqHistoryFetchLimit)
    }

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
        assertEquals("0.3.0", shortDisplayVersion("v0.3.0-alpha.1"))

        assertEquals("0.2.0", formatFullVersionLabel("0.2.0", 3L, "stable", isDebug = false))
        assertEquals("0.3.0", formatFullVersionLabel("0.3.0+meta", 4L, "stable", isDebug = false))
        assertEquals("0.2.0", formatFullVersionLabel("0.2.0", 3L, "stable", isDebug = true))
        assertEquals("0.2.0", formatFullVersionLabel("0.2.0-debug", 2L, "stable", isDebug = true))
        assertEquals("0.2.0-alpha.2 (3)", formatFullVersionLabel("0.2.0-alpha.2", 3L, "alpha", isDebug = false))
        assertEquals("0.3.0-alpha.1 (4)", formatFullVersionLabel("v0.3.0-alpha.1", 4L, "alpha", isDebug = false))
        assertEquals("0.3.0-alpha (4)", formatFullVersionLabel("0.3.0", 4L, "alpha", isDebug = false))
        assertEquals("0.2.0-alpha.2-debug (3)", formatFullVersionLabel("0.2.0-alpha.2-debug", 3L, "alpha", isDebug = true))
        assertEquals("0.2.0-alpha-debug (3)", formatFullVersionLabel("0.2.0", 3L, "alpha", isDebug = true))
        assertEquals("0.3.0-alpha.1", formatFullVersionLabel("0.3.0-alpha.1", null, "alpha", isDebug = false))
        assertEquals("0.3.0-alpha.1", formatFullVersionLabel("0.3.0-alpha.1", 0L, "alpha", isDebug = false))

        assertEquals("0.3.0", formatUpdateCandidateVersionLabel("0.3.0", 4L, "stable"))
        assertEquals("0.3.0", formatUpdateCandidateVersionLabel("v0.3.0+build", 4L, "stable"))
        assertEquals("0.3.0", formatUpdateCandidateVersionLabel("0.3.0-debug", 4L, "stable"))
        assertEquals("0.3.0-alpha.2 (5)", formatUpdateCandidateVersionLabel("0.3.0-alpha.2", 5L, "alpha"))
        assertEquals("0.3.0-alpha.2 (5)", formatUpdateCandidateVersionLabel("v0.3.0-alpha.2", 5L, "alpha"))
        assertEquals("0.3.0-alpha (5)", formatUpdateCandidateVersionLabel("0.3.0", 5L, "alpha"))

        assertEquals(
            "0.3.0-alpha.1 (4)",
            resolveCurrentVersionLabel(
                installedVersionName = null,
                installedVersionCode = null,
                fallbackVersionName = "0.3.0-alpha.1",
                fallbackVersionCode = 4L,
                releaseChannel = "alpha",
                isDebug = false,
            ),
        )
        assertEquals(
            "0.3.0",
            resolveCurrentVersionLabel(
                installedVersionName = null,
                installedVersionCode = null,
                fallbackVersionName = "0.3.0",
                fallbackVersionCode = 4L,
                releaseChannel = "stable",
                isDebug = false,
            ),
        )
        assertEquals(
            "0.2.0",
            resolveCurrentVersionLabel(
                installedVersionName = null,
                installedVersionCode = null,
                fallbackVersionName = "0.2.0-debug",
                fallbackVersionCode = 2L,
                releaseChannel = "stable",
                isDebug = true,
            ),
        )
        assertEquals(
            "0.3.0-alpha.2 (5)",
            resolveCurrentVersionLabel(
                installedVersionName = "0.3.0-alpha.2",
                installedVersionCode = 5L,
                fallbackVersionName = "0.3.0-alpha.1",
                fallbackVersionCode = 4L,
                releaseChannel = "alpha",
                isDebug = false,
            ),
        )
        assertEquals(
            "0.3.0-alpha.2",
            resolveCurrentVersionLabel(
                installedVersionName = "0.3.0-alpha.2",
                installedVersionCode = null,
                fallbackVersionName = "0.3.0-alpha.1",
                fallbackVersionCode = 4L,
                releaseChannel = "alpha",
                isDebug = false,
            ),
        )
    }

    @Test
    fun discoverGroupsPluginsByPublisherAndIdAndUsesLatestCompatibleForUpdateState() {
        val qqV1 = PluginReleaseOption(
            reference = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.1"),
            compatible = true,
            minHostVersionCode = 2L,
            minHostVersionName = "0.2.0-alpha.1",
            requiresHostUpdate = false,
        )
        val qqV2Incompatible = PluginReleaseOption(
            reference = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.2"),
            compatible = false,
            minHostVersionCode = 3L,
            minHostVersionName = "0.2.0-alpha.2",
            requiresHostUpdate = true,
        )
        val tasksV1 = PluginReleaseOption(
            reference = PluginReleaseReference("scheduled-tasks", "elymbot", "0.1.0-alpha.1"),
            compatible = true,
            minHostVersionCode = 2L,
            minHostVersionName = "0.2.0-alpha.1",
            requiresHostUpdate = false,
        )
        val tasksV2Incompatible = PluginReleaseOption(
            reference = PluginReleaseReference("scheduled-tasks", "elymbot", "0.1.0-alpha.2"),
            compatible = false,
            minHostVersionCode = 3L,
            minHostVersionName = "0.2.0-alpha.2",
            requiresHostUpdate = true,
        )
        val installedQq = InstalledPluginSummary(
            pluginId = "qq",
            publisherId = "elymbot",
            version = "0.1.0-alpha.1",
            enabled = true,
            availability = PluginRuntimeAvailability.Active,
            cleanupPending = false,
            availableUpdate = null,
        )

        val alpha1State = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf(qqV1, qqV2Incompatible, tasksV1, tasksV2Incompatible),
            installed = listOf(installedQq),
        )
        val alpha1Groups = groupPluginDiscoverReleases(alpha1State)
        assertEquals(2, alpha1Groups.size)
        assertEquals(PluginCatalogIdentity("elymbot", "qq"), alpha1Groups[0].identity)
        assertEquals(PluginCatalogIdentity("elymbot", "scheduled-tasks"), alpha1Groups[1].identity)
        assertEquals(listOf("0.1.0-alpha.2", "0.1.0-alpha.1"), alpha1Groups[0].releases.map { it.reference.version })
        assertEquals(null, alpha1Groups[0].compatibleUpdate)
        assertEquals("0.1.0-alpha.1", alpha1Groups[0].defaultSelection.reference.version)
        assertEquals("0.1.0-alpha.1", alpha1Groups[1].defaultSelection.reference.version)
        assertEquals(
            PluginRefreshFeedback.Success(releaseCount = 2, updateCount = 0),
            resolvePluginRefreshFeedback(alpha1State),
        )

        val qqV2Compatible = qqV2Incompatible.copy(compatible = true, requiresHostUpdate = false)
        val alpha2State = alpha1State.copy(
            releases = listOf(qqV1, qqV2Compatible, tasksV1, tasksV2Incompatible.copy(compatible = true, requiresHostUpdate = false)),
            installed = listOf(installedQq.copy(availableUpdate = qqV2Compatible.reference)),
        )
        val alpha2Groups = groupPluginDiscoverReleases(alpha2State)
        assertEquals(2, alpha2Groups.size)
        assertEquals(qqV2Compatible, alpha2Groups[0].compatibleUpdate)
        assertEquals("0.1.0-alpha.2", alpha2Groups[0].defaultSelection.reference.version)
        assertEquals("0.1.0-alpha.2", alpha2Groups[1].defaultSelection.reference.version)
    }

    @Test
    fun detailDefaultVersionSelectionAndSwitchingSyncCompatibilityAndActions() {
        val qqV1Ref = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.1")
        val qqV2Ref = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.2")
        val qqV3Ref = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.3")
        val qqV1 = PluginReleaseOption(qqV1Ref, compatible = true, minHostVersionCode = 2L, minHostVersionName = "0.2.0-alpha.1")
        val qqV2 = PluginReleaseOption(qqV2Ref, compatible = true, minHostVersionCode = 3L, minHostVersionName = "0.2.0-alpha.2")
        val qqV3Incompat = PluginReleaseOption(
            qqV3Ref,
            compatible = false,
            minHostVersionCode = 4L,
            minHostVersionName = "0.2.0-alpha.3",
            requiresHostUpdate = true,
        )
        val installedV1 = InstalledPluginSummary(
            pluginId = "qq",
            publisherId = "elymbot",
            version = "0.1.0-alpha.1",
            enabled = true,
            availability = PluginRuntimeAvailability.Active,
            cleanupPending = false,
            availableUpdate = qqV2Ref,
        )
        val transferV2 = ArtifactTransferProgress(ArtifactTransferPhase.Downloading, 512L, 1024L)
        val stateWithUpdate = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf(qqV1, qqV2, qqV3Incompat),
            installed = listOf(installedV1),
            transferProgress = mapOf(qqV2Ref to transferV2),
        )

        // 1. Compatible update exists -> default selects latest compatible update (0.1.0-alpha.2), not incompatible 0.1.0-alpha.3.
        val (versionsWithUpdate, installed) = resolvePluginDetailVersions("qq", "elymbot", stateWithUpdate)
        val defaultWithUpdate = resolveDefaultPluginDetailVersion(versionsWithUpdate)!!
        assertEquals("0.1.0-alpha.2", defaultWithUpdate.version)
        assertTrue(versionsWithUpdate.single { it.version == "0.1.0-alpha.1" }.isInstalled)
        assertFalse(versionsWithUpdate.single { it.version == "0.1.0-alpha.3" }.isCompatibleUpdate)

        // Presentation for selected v2 includes its own transfer progress and Update action.
        val v2Presentation = resolvePluginDetailVersionPresentation(defaultWithUpdate, installed, installed, stateWithUpdate, busy = false)
        assertEquals(true, v2Presentation.compatible)
        assertEquals(PluginDetailPrimaryActionKind.Update, v2Presentation.primaryActionKind)
        assertTrue(v2Presentation.primaryActionEnabled)
        assertEquals(transferV2, v2Presentation.transferProgress)

        // Switching to incompatible v3 disables action, exposes required host version, and hides v2's transfer progress.
        val v3Item = versionsWithUpdate.single { it.version == "0.1.0-alpha.3" }
        val v3Presentation = resolvePluginDetailVersionPresentation(v3Item, installed, installed, stateWithUpdate, busy = false)
        assertEquals(false, v3Presentation.compatible)
        assertTrue(v3Presentation.requiresHostUpdate)
        assertEquals(4L, v3Presentation.minHostVersionCode)
        assertEquals("0.2.0-alpha.3", v3Presentation.minHostVersionName)
        assertEquals(PluginDetailPrimaryActionKind.Incompatible, v3Presentation.primaryActionKind)
        assertFalse(v3Presentation.primaryActionEnabled)
        assertEquals(null, v3Presentation.transferProgress)

        // Switching back to v2 restores compatibility and action.
        val restoredV2 = resolvePluginDetailVersionPresentation(defaultWithUpdate, installed, installed, stateWithUpdate, busy = false)
        assertEquals(true, restoredV2.compatible)
        assertEquals(PluginDetailPrimaryActionKind.Update, restoredV2.primaryActionKind)
        assertTrue(restoredV2.primaryActionEnabled)

        // 2. Installed and no compatible update -> default selects installed version even if a newer incompatible version exists.
        val stateNoCompatUpdate = stateWithUpdate.copy(
            releases = listOf(qqV1, qqV3Incompat),
            installed = listOf(installedV1.copy(availableUpdate = null)),
            transferProgress = emptyMap(),
        )
        val (versionsNoUpdate, _) = resolvePluginDetailVersions("qq", "elymbot", stateNoCompatUpdate)
        assertEquals("0.1.0-alpha.1", resolveDefaultPluginDetailVersion(versionsNoUpdate)?.version)

        // 3. Not installed -> default selects latest compatible version (0.1.0-alpha.2).
        val stateUninstalled = stateWithUpdate.copy(installed = emptyList(), transferProgress = emptyMap())
        val (versionsUninstalled, _) = resolvePluginDetailVersions("qq", "elymbot", stateUninstalled)
        val defaultUninstalled = resolveDefaultPluginDetailVersion(versionsUninstalled)!!
        assertEquals("0.1.0-alpha.2", defaultUninstalled.version)
        val installPresentation = resolvePluginDetailVersionPresentation(defaultUninstalled, null, null, stateUninstalled, busy = false)
        assertEquals(PluginDetailPrimaryActionKind.Install, installPresentation.primaryActionKind)
        assertTrue(installPresentation.primaryActionEnabled)
    }

    @Test
    fun oldVersionsAndOtherPublishersCannotReplaceInstalledPluginFromDetails() {
        val old = PluginReleaseOption(PluginReleaseReference("qq", "elymbot", "1.0.0"), compatible = true)
        val equivalent = old.copy(reference = old.reference.copy(version = "2.0.0+rebuild"))
        val other = PluginReleaseOption(PluginReleaseReference("qq", "other", "3.0.0"), compatible = true)
        val installed = InstalledPluginSummary(
            pluginId = "qq",
            publisherId = "elymbot",
            version = "2.0.0",
            enabled = true,
            availability = PluginRuntimeAvailability.Active,
            cleanupPending = false,
        )
        val state = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf(old, equivalent, other),
            installed = listOf(installed),
        )

        for (release in state.releases) {
            val (versions, matching) = resolvePluginDetailVersions("qq", release.reference.publisherId, state)
            val item = versions.single { it.release == release }
            val presentation = resolvePluginDetailVersionPresentation(item, matching, installed, state, busy = false)
            assertEquals(true, presentation.compatible)
            assertEquals(PluginDetailPrimaryActionKind.None, presentation.primaryActionKind)
            assertFalse(presentation.primaryActionEnabled)
        }
    }

    @Test
    fun numericVersionsSortBeforeLegacyLabelsInDiscoveryAndDetails() {
        val state = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf("10", "1x", "2").map { version ->
                PluginReleaseOption(PluginReleaseReference("qq", "elymbot", version), compatible = true)
            },
        )

        val group = groupPluginDiscoverReleases(state).single()
        assertEquals(listOf("10", "2", "1x"), group.releases.map { it.reference.version })
        assertEquals("10", group.defaultSelection.reference.version)
        val (versions, _) = resolvePluginDetailVersions("qq", "elymbot", state)
        assertEquals("10", resolveDefaultPluginDetailVersion(versions)?.version)
    }
}
