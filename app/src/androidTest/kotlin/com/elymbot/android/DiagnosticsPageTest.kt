package com.elymbot.android

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.diagnostics.AndroidDiagnosticService
import com.elymbot.android.diagnostics.CacheDiagnosticSummary
import com.elymbot.android.diagnostics.CacheResourceLease
import com.elymbot.android.diagnostics.DiagnosticCheckId
import com.elymbot.android.diagnostics.DiagnosticCheckResult
import com.elymbot.android.diagnostics.DiagnosticCheckState
import com.elymbot.android.diagnostics.DiagnosticExportFile
import com.elymbot.android.diagnostics.DiagnosticExportHandle
import com.elymbot.android.diagnostics.DiagnosticExportManifest
import com.elymbot.android.diagnostics.DiagnosticExportOperations
import com.elymbot.android.diagnostics.DiagnosticIssueLink
import com.elymbot.android.diagnostics.DiagnosticReleaseChannel
import com.elymbot.android.diagnostics.DiagnosticRepairTarget
import com.elymbot.android.diagnostics.DiagnosticReportBuilder
import com.elymbot.android.diagnostics.DiagnosticSnapshot
import com.elymbot.android.diagnostics.DiagnosticTextModelProvider
import com.elymbot.android.diagnostics.PlatformDiagnosticSummary
import com.elymbot.android.diagnostics.SessionDiagnosticSummary
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.ui.DiagnosticPlatformActions
import com.elymbot.android.ui.DiagnosticsPage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticsPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun localChecksDefaultToIssuesOnlyExpandAllAndTriggerRepairTargets() {
        val snapshot = sampleSnapshot(
            checks = listOf(
                DiagnosticCheckResult(
                    DiagnosticCheckId.NOTIFICATION_PERMISSION,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.BackgroundSettings(
                        BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                    ),
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.BackgroundSettings(
                        BackgroundSettingsAction.OPEN_FOREGROUND_SERVICE_CHANNEL,
                    ),
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.BATTERY_OPTIMIZATION,
                    DiagnosticCheckState.OK,
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.APP_BACKGROUND_RESTRICTION,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.BackgroundSettings(
                        BackgroundSettingsAction.OPEN_APP_DETAILS,
                    ),
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.VENDOR_AUTO_START,
                    DiagnosticCheckState.UNKNOWN,
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.GUEST_PROCESS_LIMIT,
                    DiagnosticCheckState.UNKNOWN,
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.PLATFORM_RUNTIME,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.OpenPlatforms,
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.SESSION_RUNTIME,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.OpenSession("session-4"),
                ),
                DiagnosticCheckResult(
                    DiagnosticCheckId.CACHE_HEALTH,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    repairTarget = null,
                ),
            ),
            sessions = SessionDiagnosticSummary(
                idleCount = null,
                runningCount = 1,
                pausedCount = 0,
                waitingForAnswerCount = 0,
                failedCount = null,
                queuedInputCount = null,
            ),
            platforms = PlatformDiagnosticSummary(
                stoppedCount = 0,
                connectingCount = 0,
                stoppingCount = 1,
                connectedCount = 0,
                retryingCount = null,
                failedCount = 1,
            ),
            cache = CacheDiagnosticSummary(
                reclaimableBytes = null,
                protectedBytes = null,
                recentCrashCount = 2,
                lastCleanupEpochMillis = null,
            ),
        )
        val exports = RecordingDiagnosticExportOperations(snapshot)
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val repairs = CopyOnWriteArrayList<DiagnosticRepairTarget>()
        val configureModelClicks = AtomicInteger(0)
        val actions = RecordingDiagnosticPlatformActions()

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = { repairs += it },
                            onConfigureModels = { configureModelClicks.incrementAndGet() },
                            platformActions = actions,
                        )
                    }
                }
            }
        }

        val modelMissing = label(R.string.elym_diag_check_model_missing)
        val notifDisabled = label(R.string.elym_diag_check_notif_attention)
        val fgsChannelDisabled = label(R.string.elym_diag_check_fgs_channel_attention)
        val bgRestricted = label(R.string.elym_diag_check_bg_restriction_attention)
        val platformFailed = label(R.string.elym_diag_check_platform_failed)
        val sessionAttention = label(R.string.elym_diag_check_session_attention)
        val cacheAttention = label(R.string.elym_diag_check_cache_attention)
        val batteryOk = label(R.string.elym_diag_check_battery_ok)
        val vendorUnknown = label(R.string.elym_diag_check_vendor_autostart_unknown)
        val guestUnknown = label(R.string.elym_diag_check_guest_process_unknown)
        val platformStopping = label(R.string.elym_diag_platform_stopping, 1)
        val attentionPill = label(R.string.elym_diag_status_attention)
        val configureAction = label(R.string.elym_diag_action_configure)
        val settingsAction = label(R.string.elym_diag_action_settings)
        val openAction = label(R.string.elym_diag_action_open)
        val viewAll = label(R.string.elym_diag_view_all, 10)
        val collapse = label(R.string.elym_diag_collapse)

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(modelMissing)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(modelMissing).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(notifDisabled).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(fgsChannelDisabled).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(bgRestricted).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(platformFailed).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(platformStopping, substring = true)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(sessionAttention).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(cacheAttention).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(attentionPill).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(batteryOk).assertDoesNotExist()
        compose.onNodeWithText(vendorUnknown).assertDoesNotExist()
        compose.onNodeWithText(guestUnknown).assertDoesNotExist()

        compose.onNode(hasText(configureAction) and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, configureModelClicks.get())

        val settingsButtons = compose.onAllNodes(hasText(settingsAction) and hasClickAction())
        settingsButtons.assertCountEquals(3)
        repeat(3) { index ->
            settingsButtons[index].performScrollTo().performClick()
        }
        val openButtons = compose.onAllNodes(hasText(openAction) and hasClickAction())
        openButtons.assertCountEquals(2)
        repeat(2) { index ->
            openButtons[index].performScrollTo().performClick()
        }
        assertEquals(
            listOf(
                DiagnosticRepairTarget.BackgroundSettings(
                    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                ),
                DiagnosticRepairTarget.BackgroundSettings(
                    BackgroundSettingsAction.OPEN_FOREGROUND_SERVICE_CHANNEL,
                ),
                DiagnosticRepairTarget.BackgroundSettings(
                    BackgroundSettingsAction.OPEN_APP_DETAILS,
                ),
                DiagnosticRepairTarget.OpenPlatforms,
                DiagnosticRepairTarget.OpenSession("session-4"),
            ),
            repairs.toList(),
        )

        compose.onNodeWithText(viewAll).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(batteryOk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(vendorUnknown).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(guestUnknown).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(collapse).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(batteryOk).assertDoesNotExist()
        compose.onNodeWithText(vendorUnknown).assertDoesNotExist()
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun allNormalChecksShowSingleSummaryRowAndExpandAll() {
        val snapshot = sampleSnapshot(
            checks = allOkChecks(),
        )
        val exports = RecordingDiagnosticExportOperations(snapshot)
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { ModelReference("svc", "text-model") },
            modelGateway = gateway,
        )

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = RecordingDiagnosticPlatformActions(),
                        )
                    }
                }
            }
        }

        val allOk = label(R.string.elym_diag_all_ok)
        val modelOk = label(R.string.elym_diag_check_model_ok)
        val fgsChannelOk = label(R.string.elym_diag_check_fgs_channel_ok)
        val bgRestrictionOk = label(R.string.elym_diag_check_bg_restriction_ok)
        val viewAll = label(R.string.elym_diag_view_all, 10)
        val collapse = label(R.string.elym_diag_collapse)

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(allOk)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(allOk).assertIsDisplayed()
        compose.onNodeWithText(modelOk).assertDoesNotExist()

        compose.onNodeWithText(viewAll).performScrollTo().performClick()
        compose.onNodeWithText(modelOk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(fgsChannelOk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(bgRestrictionOk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(collapse).performScrollTo().performClick()
        compose.onNodeWithText(allOk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(modelOk).assertDoesNotExist()
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun unknownChecksAndNullCountsDoNotDisguiseAsNormalOrFabricateValues() {
        val snapshot = sampleSnapshot(
            checks = listOf(
                DiagnosticCheckResult(DiagnosticCheckId.NOTIFICATION_PERMISSION, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.BATTERY_OPTIMIZATION, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.APP_BACKGROUND_RESTRICTION, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.VENDOR_AUTO_START, DiagnosticCheckState.UNKNOWN),
                DiagnosticCheckResult(DiagnosticCheckId.GUEST_PROCESS_LIMIT, DiagnosticCheckState.UNKNOWN),
                DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.UNKNOWN),
                DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.CACHE_HEALTH, DiagnosticCheckState.UNKNOWN),
            ),
            sessions = SessionDiagnosticSummary(
                idleCount = null,
                runningCount = 0,
                pausedCount = 0,
                waitingForAnswerCount = 0,
                failedCount = null,
                queuedInputCount = null,
            ),
            platforms = PlatformDiagnosticSummary(
                stoppedCount = null,
                connectingCount = null,
                stoppingCount = null,
                connectedCount = null,
                retryingCount = null,
                failedCount = null,
            ),
            cache = CacheDiagnosticSummary(
                reclaimableBytes = null,
                protectedBytes = null,
                recentCrashCount = null,
                lastCleanupEpochMillis = null,
            ),
        )
        val exports = RecordingDiagnosticExportOperations(snapshot)
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { ModelReference("svc", "text-model") },
            modelGateway = gateway,
        )

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = RecordingDiagnosticPlatformActions(),
                        )
                    }
                }
            }
        }

        val allOk = label(R.string.elym_diag_all_ok)
        val noIssues = label(R.string.elym_diag_no_issues)
        val statusUnknown = label(R.string.elym_diag_status_unknown)
        val checkedCount = compose.activity.resources.getQuantityString(R.plurals.elym_diag_checked_count, 10, 10)
        val checkedWithUnknown = label(R.string.elym_diag_checked_with_unknown, checkedCount, 4)
        val viewAll = label(R.string.elym_diag_view_all, 10)
        val vendorUnknown = label(R.string.elym_diag_check_vendor_autostart_unknown)
        val guestUnknown = label(R.string.elym_diag_check_guest_process_unknown)
        val platformUnknown = label(R.string.elym_diag_check_platform_unknown)
        val cacheUnknown = label(R.string.elym_diag_check_cache_unknown)

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(noIssues)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(noIssues).assertIsDisplayed()
        compose.onNodeWithText(checkedWithUnknown).assertIsDisplayed()
        compose.onNodeWithText(statusUnknown).assertIsDisplayed()
        compose.onNodeWithText(allOk).assertDoesNotExist()

        compose.onNodeWithText(viewAll).performScrollTo().performClick()
        compose.onNodeWithText(vendorUnknown).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(guestUnknown).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(platformUnknown).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(cacheUnknown).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("0 B", substring = true)).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.elym_diag_platform_connected, 0))).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.elym_diag_session_idle, 0))).assertDoesNotExist()
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun missingModelDisablesSmartDiagnosisWhileExportActionsAndHandleLifecycleWork() {
        val snapshot = sampleSnapshot(
            checks = allOkChecks(),
        )
        val exports = RecordingDiagnosticExportOperations(snapshot)
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val saveDestination = Uri.parse("content://com.elymbot.android.test/exports/diag.zip")
        val actions = RecordingDiagnosticPlatformActions(saveDestination = saveDestination)
        var mounted by mutableStateOf(true)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        if (mounted) {
                            DiagnosticsPage(
                                diagnosticService = service,
                                back = {},
                                onRepair = {},
                                onConfigureModels = {},
                                platformActions = actions,
                            )
                        }
                    }
                }
            }
        }

        val smartRun = label(R.string.elym_diag_smart_run)
        val modelMissingShort = label(R.string.elym_diag_model_missing_short)
        val exportBundle = label(R.string.elym_diag_export_bundle)
        val saveZip = label(R.string.elym_diag_export_save_zip)
        val shareZip = label(R.string.elym_diag_export_share)
        val savedToast = label(R.string.elym_diag_export_saved)
        val copyMd = label(R.string.elym_diag_export_copy_md)
        val copiedToast = label(R.string.elym_diag_export_copied)
        val prefillIssue = label(R.string.elym_diag_export_prefill_issue)

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(modelMissingShort)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(smartRun) and hasClickAction()).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(modelMissingShort).performScrollTo().assertIsDisplayed()

        // 1. Open export sheet, verify sanitized manifest preview, then dismiss and verify lease release.
        compose.onNode(hasText(exportBundle) and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("diagnostics.md")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("diagnostics.md").assertIsDisplayed()
        compose.onNodeWithText("runtime.log").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_close)).performClick()
        compose.waitUntil(5_000) {
            exports.releasedHandleCount.get() == 1 &&
                compose.onAllNodes(hasText("diagnostics.md")).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()

        // 2. Open export sheet and save ZIP via SAF callback; verify saveZipTo called, sheet exits, toast appears, and handle released.
        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(saveZip)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(saveZip) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            exports.savedDestinations.size == 1 &&
                exports.releasedHandleCount.get() == 2 &&
                compose.onAllNodes(hasText(saveZip)).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
        assertEquals(listOf(saveDestination), exports.savedDestinations.toList())
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(savedToast)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(savedToast).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(savedToast)).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()

        // 3. Copy Markdown copies report and releases handle immediately.
        waitUntilEnabledAndClick(copyMd)
        compose.waitUntil(5_000) {
            actions.copiedTexts.size == 1 && exports.releasedHandleCount.get() == 3
        }
        assertTrue(actions.copiedTexts.single().contains("0.3.0-alpha.2 (4)"))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(copiedToast)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(copiedToast).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(copiedToast)).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()

        // 4. Prefill GitHub Issue builds canonical GitHub URL and releases handle without auto-submitting.
        waitUntilEnabledAndClick(prefillIssue)
        compose.waitUntil(5_000) {
            actions.openedIssueUris.size == 1 && exports.releasedHandleCount.get() == 4
        }
        compose.waitForIdle()
        val issueUri = actions.openedIssueUris.single().toString()
        assertTrue(issueUri.startsWith("https://github.com/undertaker33/ElymBot/issues/new?title="))

        // 5. Share runs suspend preparation, opens system chooser, closes sheet, and releases UI handle lease immediately.
        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(shareZip)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(shareZip) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            actions.sharedIntents.size == 1 &&
                exports.sharePreparedCount.get() == 1 &&
                exports.releasedHandleCount.get() == 5 &&
                compose.onAllNodes(hasText(shareZip)).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
        assertEquals(Intent.ACTION_SEND, actions.sharedIntents.single().action)
        assertEquals("application/zip", actions.sharedIntents.single().type)

        // 6. Disposing the page while an export sheet is open releases that sheet's handle cleanly.
        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("diagnostics.md")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(5, exports.releasedHandleCount.get())
        compose.runOnUiThread { mounted = false }
        compose.waitUntil(5_000) { exports.releasedHandleCount.get() == 6 }
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun smartDiagnosisCallsModelOnlyOnExplicitButtonClickAndRendersInlineResult() {
        val snapshot = sampleSnapshot(
            checks = listOf(
                DiagnosticCheckResult(DiagnosticCheckId.NOTIFICATION_PERMISSION, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL, DiagnosticCheckState.OK),
                DiagnosticCheckResult(
                    DiagnosticCheckId.BATTERY_OPTIMIZATION,
                    DiagnosticCheckState.NEEDS_ATTENTION,
                    DiagnosticRepairTarget.BackgroundSettings(
                        BackgroundSettingsAction.OPEN_BATTERY_OPTIMIZATION_LIST,
                    ),
                ),
                DiagnosticCheckResult(DiagnosticCheckId.APP_BACKGROUND_RESTRICTION, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.VENDOR_AUTO_START, DiagnosticCheckState.UNKNOWN),
                DiagnosticCheckResult(DiagnosticCheckId.GUEST_PROCESS_LIMIT, DiagnosticCheckState.UNKNOWN),
                DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK),
                DiagnosticCheckResult(DiagnosticCheckId.CACHE_HEALTH, DiagnosticCheckState.UNKNOWN),
            ),
        )
        val exports = RecordingDiagnosticExportOperations(snapshot)
        val conclusion = "Battery optimization is active; exempt ElymBot in battery settings."
        val gateway = RecordingDiagnosticModelGateway(conclusion = conclusion)
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { ModelReference("svc", "text-model") },
            modelGateway = gateway,
        )

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = RecordingDiagnosticPlatformActions(),
                        )
                    }
                }
            }
        }

        val symptomHint = label(R.string.elym_diag_symptom_hint)
        val smartRun = label(R.string.elym_diag_smart_run)
        val runButton = compose.onNode(hasText(smartRun) and hasClickAction())

        compose.waitUntil(5_000) {
            runCatching { runButton.assertIsEnabled(); true }.getOrDefault(false)
        }
        compose.onNode(hasContentDescription(symptomHint) and hasSetTextAction())
            .performScrollTo()
            .performTextInput("QQ disconnects after screen lock")
        compose.waitForIdle()
        assertEquals(0, gateway.requests.size)

        runButton.performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(conclusion)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(conclusion).performScrollTo().assertIsDisplayed()
        assertEquals(1, gateway.requests.size)
        val userPrompt = gateway.requests.single().messages
            .single { it.role == ModelRole.USER }
            .content
            .filterIsInstance<ModelContentPart.Text>()
            .single()
            .value
        assertTrue(userPrompt.contains("QQ disconnects after screen lock"))
    }

    @Test
    fun exportManifestPreviewReadsOnlyClickedEntryCopiesTextAndReturnsToOriginalManifest() {
        val snapshot = sampleSnapshot(checks = allOkChecks())
        val runtimeLogPreview = "[INFO] diagnostic.export.created redacted=true\n[WARN] heartbeat.delay=120ms"
        val exports = RecordingDiagnosticExportOperations(
            snapshot = snapshot,
            previewContents = mapOf(
                "diagnostics.md" to "# Sanitized Diagnostic Report",
                "runtime.log" to runtimeLogPreview,
            ),
        )
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val saveDestination = Uri.parse("content://com.elymbot.android.test/exports/after-preview.zip")
        val actions = RecordingDiagnosticPlatformActions(saveDestination = saveDestination)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = actions,
                        )
                    }
                }
            }
        }

        val exportBundle = label(R.string.elym_diag_export_bundle)
        val copyContent = label(R.string.elym_diag_preview_copy)
        val previewCopied = label(R.string.elym_diag_preview_copied)
        val backToManifest = label(R.string.elym_diag_preview_back)
        val saveZip = label(R.string.elym_diag_export_save_zip)
        val savedToast = label(R.string.elym_diag_export_saved)

        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("runtime.log") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(exports.previewRequestedEntries.isEmpty())
        assertEquals(1, exports.createdHandleCount.get())

        compose.onNode(hasText("runtime.log") and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(runtimeLogPreview)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(runtimeLogPreview).assertIsDisplayed()
        assertEquals(listOf("runtime.log"), exports.previewRequestedEntries.toList())
        assertEquals(0, exports.releasedHandleCount.get())

        compose.onNode(hasText(copyContent) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            actions.copiedTexts.size == 1 &&
                compose.onAllNodes(hasText(previewCopied)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(runtimeLogPreview), actions.copiedTexts.toList())
        assertEquals(listOf("runtime.log"), actions.copiedLabels.toList())

        compose.onNode(hasText(backToManifest) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(saveZip) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("diagnostics.md") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("runtime.log") and hasClickAction()).assertIsDisplayed()
        assertEquals(1, exports.createdHandleCount.get())
        assertEquals(0, exports.releasedHandleCount.get())

        compose.onNode(hasText(saveZip) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            exports.savedDestinations.size == 1 &&
                exports.releasedHandleCount.get() == 1 &&
                compose.onAllNodes(hasText(saveZip)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf(saveDestination), exports.savedDestinations.toList())
        assertEquals(1, exports.createdHandleCount.get())
        assertEquals(listOf("runtime.log"), exports.previewRequestedEntries.toList())
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(savedToast)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun exportManifestPreviewFailureRetryAndCancellationStayBoundedAndKeepManifestUsable() {
        val snapshot = sampleSnapshot(checks = allOkChecks())
        val recoveredRuntimeLog = "[INFO] recovered sanitized entry"
        val exports = RecordingDiagnosticExportOperations(
            snapshot = snapshot,
            previewContents = mapOf(
                "runtime.log" to recoveredRuntimeLog,
            ),
        )
        exports.previewFailures["runtime.log"] = IOException("archive entry unreadable")
        val firstGate = CompletableDeferred<String>()
        exports.previewGates["diagnostics.md"] = firstGate

        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = RecordingDiagnosticPlatformActions(),
                        )
                    }
                }
            }
        }

        val exportBundle = label(R.string.elym_diag_export_bundle)
        val previewFailed = label(R.string.elym_diag_preview_failed)
        val previewLoading = label(R.string.elym_diag_preview_loading)
        val retry = label(R.string.elym_diag_retry)
        val copyContent = label(R.string.elym_diag_preview_copy)
        val backToManifest = label(R.string.elym_diag_preview_back)
        val saveZip = label(R.string.elym_diag_export_save_zip)
        val closeSheet = label(R.string.elym_close)

        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("runtime.log") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Read failure shows error state and keeps manifest handle alive.
        compose.onNode(hasText("runtime.log") and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(previewFailed)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(previewFailed).assertIsDisplayed()
        compose.onNode(hasText(copyContent)).assertDoesNotExist()
        assertEquals(0, exports.releasedHandleCount.get())

        // 2. Retry succeeds and returning keeps the same original manifest handle.
        exports.previewFailures.remove("runtime.log")
        compose.onNode(hasText(retry) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(recoveredRuntimeLog)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(recoveredRuntimeLog).assertIsDisplayed()
        compose.onNode(hasText(backToManifest) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(saveZip) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, exports.createdHandleCount.get())
        assertEquals(0, exports.releasedHandleCount.get())

        // 3. Returning while preview is loading cancels the in-flight read without releasing the manifest handle.
        compose.onNode(hasText("diagnostics.md") and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(previewLoading)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(backToManifest) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            exports.cancelledPreviewEntries.size == 1 &&
                compose.onAllNodes(hasText(saveZip) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("diagnostics.md"), exports.cancelledPreviewEntries.toList())
        assertEquals(0, exports.releasedHandleCount.get())

        // 4. Dismissing the sheet while preview is loading cancels the coroutine and releases the handle.
        val secondGate = CompletableDeferred<String>()
        exports.previewGates["diagnostics.md"] = secondGate
        compose.onNode(hasText("diagnostics.md") and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(previewLoading)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(closeSheet).performClick()
        compose.waitUntil(5_000) {
            exports.cancelledPreviewEntries.size == 2 &&
                exports.releasedHandleCount.get() == 1 &&
                compose.onAllNodes(hasText(previewLoading)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, exports.createdHandleCount.get())
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun sharePreparationFailureAndChooserUnavailableShowFeedbackWithoutOpeningChooserOrLeakingHandle() {
        val snapshot = sampleSnapshot(checks = allOkChecks())
        val shareGate = CompletableDeferred<Unit>()
        val exports = RecordingDiagnosticExportOperations(snapshot = snapshot)
        exports.pendingShareGate = shareGate
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val actions = RecordingDiagnosticPlatformActions()

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            platformActions = actions,
                        )
                    }
                }
            }
        }

        val exportBundle = label(R.string.elym_diag_export_bundle)
        val shareZip = label(R.string.elym_diag_export_share)
        val sharingZip = label(R.string.elym_diag_export_sharing)
        val saveZip = label(R.string.elym_diag_export_save_zip)
        val shareFailed = label(R.string.elym_diag_export_share_failed)
        val shareUnavailable = label(R.string.elym_diag_export_share_unavailable)
        val closeSheet = label(R.string.elym_close)

        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(shareZip) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Share suspends before opening chooser; failure surfaces feedback and never opens chooser.
        compose.onNode(hasText(shareZip) and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(sharingZip)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(saveZip) and hasClickAction()).assertIsNotEnabled()
        assertTrue(actions.sharedIntents.isEmpty())

        shareGate.completeExceptionally(IOException("failed to persist share marker"))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(shareFailed)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(shareFailed).assertIsDisplayed()
        assertTrue(actions.sharedIntents.isEmpty())
        assertEquals(0, exports.releasedHandleCount.get())

        // 2. When preparation succeeds but chooser cannot open, feedback is shown and sheet/handle stay intact until dismissed.
        exports.pendingShareGate = null
        actions.shareLaunchResult = false
        compose.onNode(hasText(shareZip) and hasClickAction()).assertIsEnabled().performClick()
        compose.waitUntil(5_000) {
            actions.shareLaunchAttempts.get() == 1 &&
                compose.onAllNodes(hasText(shareUnavailable)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(shareUnavailable).assertIsDisplayed()
        assertEquals(1, exports.sharePreparedCount.get())
        assertTrue(actions.sharedIntents.isEmpty())
        assertEquals(0, exports.releasedHandleCount.get())

        // 3. Closing the sheet releases the UI handle lease cleanly.
        compose.onNodeWithContentDescription(closeSheet).performClick()
        compose.waitUntil(5_000) {
            exports.releasedHandleCount.get() == 1 &&
                compose.onAllNodes(hasText(shareZip)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, exports.createdHandleCount.get())
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun leavingDiagnosticsPageDuringExportPreparationSuppressesPlatformActionsAndReleasesEveryHandle() {
        val snapshot = sampleSnapshot(checks = allOkChecks())
        val exports = RecordingDiagnosticExportOperations(snapshot = snapshot)
        val gateway = RecordingDiagnosticModelGateway()
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val actions = RecordingDiagnosticPlatformActions()
        var current by mutableStateOf(true)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticsPage(
                            diagnosticService = service,
                            back = {},
                            onRepair = {},
                            onConfigureModels = {},
                            current = current,
                            platformActions = actions,
                        )
                    }
                }
            }
        }

        val exportBundle = label(R.string.elym_diag_export_bundle)
        val shareZip = label(R.string.elym_diag_export_share)
        val copyMarkdown = label(R.string.elym_diag_export_copy_md)
        val prefillIssue = label(R.string.elym_diag_export_prefill_issue)

        // A share result arriving after page deactivation must release the sheet lease without opening a chooser.
        val shareGate = CompletableDeferred<Unit>()
        exports.pendingShareGate = shareGate
        waitUntilEnabledAndClick(exportBundle)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(shareZip) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(shareZip) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { exports.sharePreparationStartedCount.get() == 1 }
        compose.runOnUiThread { current = false }
        compose.waitUntil(5_000) { exports.cancelledSharePreparationCount.get() == 1 }
        assertEquals(0, actions.shareLaunchAttempts.get())
        shareGate.complete(Unit)
        compose.waitUntil(5_000) {
            exports.sharePreparedCount.get() == 1 && exports.releasedHandleCount.get() == 1
        }
        assertTrue(actions.sharedIntents.isEmpty())

        // A createExport result arriving after cancellation must be released without touching the clipboard.
        compose.runOnUiThread { current = true }
        val copyGate = CompletableDeferred<Unit>()
        exports.pendingCreateExportGate = copyGate
        waitUntilEnabledAndClick(copyMarkdown)
        compose.waitUntil(5_000) { exports.gatedCreateExportStartedCount.get() == 1 }
        compose.runOnUiThread { current = false }
        compose.waitUntil(5_000) { exports.cancelledCreateExportCount.get() == 1 }
        assertTrue(actions.copiedTexts.isEmpty())
        copyGate.complete(Unit)
        compose.waitUntil(5_000) { exports.releasedHandleCount.get() == 2 }
        assertTrue(actions.copiedTexts.isEmpty())

        // The same cancellation boundary must suppress the prefetched browser launch and release its handle.
        compose.runOnUiThread { current = true }
        val issueGate = CompletableDeferred<Unit>()
        exports.pendingCreateExportGate = issueGate
        waitUntilEnabledAndClick(prefillIssue)
        compose.waitUntil(5_000) { exports.gatedCreateExportStartedCount.get() == 2 }
        compose.runOnUiThread { current = false }
        compose.waitUntil(5_000) { exports.cancelledCreateExportCount.get() == 2 }
        assertTrue(actions.openedIssueUris.isEmpty())
        issueGate.complete(Unit)
        compose.waitUntil(5_000) { exports.releasedHandleCount.get() == 3 }

        assertEquals(3, exports.createdHandleCount.get())
        assertEquals(3, exports.releasedHandleCount.get())
        assertEquals(0, actions.shareLaunchAttempts.get())
        assertTrue(actions.sharedIntents.isEmpty())
        assertTrue(actions.copiedTexts.isEmpty())
        assertTrue(actions.openedIssueUris.isEmpty())
        assertEquals(0, gateway.requests.size)
    }

    private fun waitUntilEnabledAndClick(text: String) {
        val node = compose.onNode(hasText(text) and hasClickAction())
        compose.waitUntil(5_000) {
            runCatching { node.assertIsEnabled(); true }.getOrDefault(false)
        }
        node.performScrollTo().assertIsDisplayed().performClick()
    }

    private fun label(resource: Int, vararg args: Any): String = compose.activity.getString(resource, *args)

    private fun allOkChecks(): List<DiagnosticCheckResult> = listOf(
        DiagnosticCheckResult(DiagnosticCheckId.NOTIFICATION_PERMISSION, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.BATTERY_OPTIMIZATION, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.APP_BACKGROUND_RESTRICTION, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.VENDOR_AUTO_START, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.GUEST_PROCESS_LIMIT, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK),
        DiagnosticCheckResult(DiagnosticCheckId.CACHE_HEALTH, DiagnosticCheckState.OK),
    )

    private fun sampleSnapshot(
        checks: List<DiagnosticCheckResult>,
        sessions: SessionDiagnosticSummary = SessionDiagnosticSummary(
            idleCount = 2,
            runningCount = 0,
            pausedCount = 0,
            waitingForAnswerCount = 0,
            failedCount = 0,
            queuedInputCount = 0,
        ),
        platforms: PlatformDiagnosticSummary = PlatformDiagnosticSummary(
            stoppedCount = 0,
            connectingCount = 0,
            stoppingCount = 0,
            connectedCount = 1,
            retryingCount = null,
            failedCount = 0,
        ),
        cache: CacheDiagnosticSummary = CacheDiagnosticSummary(
            reclaimableBytes = 24 * 1024L,
            protectedBytes = 8 * 1024L,
            recentCrashCount = 0,
            lastCleanupEpochMillis = null,
        ),
    ): DiagnosticSnapshot = DiagnosticSnapshot(
        generatedAtEpochMillis = 1_765_000_000_000L,
        appVersionName = "0.3.0-alpha.2",
        appVersionCode = 4L,
        releaseChannel = DiagnosticReleaseChannel.ALPHA,
        androidApiLevel = 35,
        checks = checks,
        sessions = sessions,
        platforms = platforms,
        cache = cache,
    )

    private class RecordingDiagnosticExportOperations(
        private val snapshot: DiagnosticSnapshot,
        private val previewContents: Map<String, String> = emptyMap(),
    ) : DiagnosticExportOperations {
        val createdHandleCount = AtomicInteger(0)
        val releasedHandleCount = AtomicInteger(0)
        val sharePreparedCount = AtomicInteger(0)
        val sharePreparationStartedCount = AtomicInteger(0)
        val cancelledSharePreparationCount = AtomicInteger(0)
        val gatedCreateExportStartedCount = AtomicInteger(0)
        val cancelledCreateExportCount = AtomicInteger(0)
        val savedDestinations = CopyOnWriteArrayList<Uri>()
        val previewRequestedEntries = CopyOnWriteArrayList<String>()
        val cancelledPreviewEntries = CopyOnWriteArrayList<String>()
        val previewFailures = ConcurrentHashMap<String, Exception>()
        val previewGates = ConcurrentHashMap<String, CompletableDeferred<String>>()
        @Volatile var pendingCreateExportGate: CompletableDeferred<Unit>? = null
        @Volatile var pendingShareGate: CompletableDeferred<Unit>? = null

        override suspend fun registerCacheOwner() = Unit

        override suspend fun collectLocalSnapshot(): DiagnosticSnapshot = snapshot

        override suspend fun createExport(symptom: String?): DiagnosticExportHandle {
            val index = createdHandleCount.incrementAndGet()
            val markdown = DiagnosticReportBuilder.markdown(snapshot, emptyList(), symptom)
            val issueBody = DiagnosticReportBuilder.compactIssueBody(snapshot, symptom)
            val lease = CacheResourceLease {
                releasedHandleCount.incrementAndGet()
            }
            val handle = DiagnosticExportHandle(
                uri = Uri.parse("content://com.elymbot.android.debug.diagnostics/exports/diagnostic-$index.zip"),
                manifest = DiagnosticExportManifest(
                    files = listOf(
                        DiagnosticExportFile("diagnostics.md", markdown.toByteArray().size.toLong()),
                        DiagnosticExportFile("runtime.log", 2_048L),
                    ),
                    archiveSizeBytes = 4_096L,
                ),
                markdown = markdown,
                issueBody = issueBody,
                archiveFile = File("diagnostic-$index.zip"),
                lease = lease,
            )
            pendingCreateExportGate?.let { gate ->
                pendingCreateExportGate = null
                gatedCreateExportStartedCount.incrementAndGet()
                try {
                    gate.await()
                } catch (cancellation: CancellationException) {
                    cancelledCreateExportCount.incrementAndGet()
                    awaitIgnoringCancellation(gate)
                }
            }
            return handle
        }

        override suspend fun createShareIntent(handle: DiagnosticExportHandle): Intent {
            pendingShareGate?.let { gate ->
                pendingShareGate = null
                sharePreparationStartedCount.incrementAndGet()
                try {
                    gate.await()
                } catch (cancellation: CancellationException) {
                    cancelledSharePreparationCount.incrementAndGet()
                    awaitIgnoringCancellation(gate)
                }
                sharePreparedCount.incrementAndGet()
                return Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, handle.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            sharePreparedCount.incrementAndGet()
            return Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, handle.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        override suspend fun previewExportFile(handle: DiagnosticExportHandle, entryName: String): String {
            previewRequestedEntries += entryName
            previewFailures[entryName]?.let { throw it }
            previewGates[entryName]?.let { gate ->
                try {
                    return gate.await()
                } catch (cancellation: CancellationException) {
                    cancelledPreviewEntries += entryName
                    throw cancellation
                }
            }
            return previewContents[entryName]
                ?: if (entryName == "diagnostics.md") handle.markdown else "sanitized:$entryName"
        }

        override suspend fun saveZipTo(handle: DiagnosticExportHandle, destination: Uri): Long {
            savedDestinations += destination
            return handle.manifest.archiveSizeBytes
        }

        override fun createIssueUri(issueCreationPage: Uri, title: String, handle: DiagnosticExportHandle): Uri =
            Uri.parse(DiagnosticIssueLink.build(issueCreationPage.toString(), title, handle.issueBody))
    }

    private class RecordingDiagnosticPlatformActions(
        private val saveDestination: Uri? = null,
    ) : DiagnosticPlatformActions {
        val sharedIntents = CopyOnWriteArrayList<Intent>()
        val shareLaunchAttempts = AtomicInteger(0)
        val copiedLabels = CopyOnWriteArrayList<String>()
        val copiedTexts = CopyOnWriteArrayList<String>()
        val openedIssueUris = CopyOnWriteArrayList<Uri>()
        @Volatile var shareLaunchResult = true

        override fun launchCreateZipDocument(suggestedName: String, onResult: (Uri?) -> Unit): Boolean {
            onResult(saveDestination)
            return true
        }

        override fun launchShareIntent(intent: Intent, chooserTitle: String): Boolean {
            shareLaunchAttempts.incrementAndGet()
            if (!shareLaunchResult) return false
            sharedIntents += intent
            return true
        }

        override fun copyText(label: String, text: String): Boolean {
            copiedLabels += label
            copiedTexts += text
            return true
        }

        override fun openIssueUri(uri: Uri): Boolean {
            openedIssueUris += uri
            return true
        }
    }

    private class RecordingDiagnosticModelGateway(
        private val conclusion: String = "Local status looks healthy.",
    ) : ModelGateway {
        val requests = CopyOnWriteArrayList<ModelRequest>()
        val probeCalls = AtomicInteger(0)
        val modelListCalls = AtomicInteger(0)

        override suspend fun listModels(serviceId: String): List<String> {
            modelListCalls.incrementAndGet()
            return emptyList()
        }

        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            return ModelResponse(
                text = conclusion,
                finishReason = ModelFinishReason.STOP,
            )
        }

        override suspend fun probe(model: ModelReference): ModelCapabilityReport {
            probeCalls.incrementAndGet()
            return ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.UNKNOWN,
                vision = CapabilityStatus.UNKNOWN,
                structuredToolCalls = CapabilityStatus.UNKNOWN,
            )
        }
    }
}

private suspend fun awaitIgnoringCancellation(gate: CompletableDeferred<Unit>) {
    suspendCoroutine<Unit> { continuation ->
        gate.invokeOnCompletion { failure ->
            if (failure == null) {
                continuation.resume(Unit)
            } else {
                continuation.resumeWithException(failure)
            }
        }
    }
}
