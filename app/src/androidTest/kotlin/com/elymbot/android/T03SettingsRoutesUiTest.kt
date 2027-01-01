package com.elymbot.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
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
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSettingsActionResult
import com.elymbot.android.runtime.background.BackgroundSettingsUnavailableReason
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.ForegroundServiceObservation
import com.elymbot.android.runtime.background.ForegroundWakeLockObservation
import com.elymbot.android.runtime.background.PlatformNotificationDestination
import com.elymbot.android.runtime.background.PlatformNotificationRouteState
import com.elymbot.android.ui.AppGuideState
import com.elymbot.android.ui.AppGuideStatus
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.BackgroundSettingsPort
import com.elymbot.android.ui.ChatCheckpoint
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.DiagnosticPlatformActions
import com.elymbot.android.ui.ElymBotApp
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.android.ui.ModelServiceItem
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T03SettingsRoutesUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun taskCenterOpensFromSearchAndReturnsToSettings() {
        val base = createSyntheticUiService(MutableStateFlow(AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)))
        setAppContent(
            service = object : ElymBotUiService by base {
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
            },
            motionMode = MotionMode.REDUCED,
            backgroundPort = FakeBackgroundSettingsPort(healthyBackgroundSnapshot()),
        )
        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        val search = label(R.string.elym_search)
        val title = label(R.string.tc_center)
        compose.onNodeWithContentDescription(search).performClick()
        compose.onNode(hasContentDescription(search) and hasSetTextAction()).performTextInput(title)
        val row = hasText(title) and hasClickAction() and !hasSetTextAction()
        val about = hasText(label(R.string.elym_about)) and hasClickAction() and !hasSetTextAction()
        compose.onNode(about).assertDoesNotExist()
        compose.onNode(row).performClick()
        waitForHeading(R.string.tc_center)
        compose.onNodeWithText(label(R.string.elym_plugins_discover)).assertExists()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_settings)
        // PrimaryPage closes search when the page stops being current.
        compose.onNode(hasContentDescription(search) and hasSetTextAction()).assertDoesNotExist()
        compose.onNode(about).assertExists()
        compose.onNode(row).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch() {
        val backgroundPort = FakeBackgroundSettingsPort(attentionBackgroundSnapshot())
        val requestedPermissions = CopyOnWriteArrayList<String>()
        val launchedIntents = CopyOnWriteArrayList<Intent>()

        setAppContent(
            service = createSyntheticUiService(
                appGuide = MutableStateFlow(AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)),
            ),
            motionMode = MotionMode.STANDARD,
            backgroundPort = backgroundPort,
            onLaunchBackgroundPermission = { requestedPermissions += it },
            onLaunchBackgroundSettingsIntent = { launchedIntents += it },
        )

        val settingsTab = compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings)))
        val settingsSearch = label(R.string.elym_search)
        val backgroundTitle = label(R.string.elym_bg_settings_title)
        val aboutTitle = label(R.string.elym_about)
        val attentionLabel = label(R.string.elym_diag_status_attention)
        val okLabel = label(R.string.elym_diag_status_ok)

        settingsTab.performClick()
        waitForHeading(R.string.elym_settings)
        compose.onNode(hasText(backgroundTitle) and hasClickAction() and !hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithText(attentionLabel).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_attention_badge)).assertIsDisplayed()

        compose.onNodeWithContentDescription(settingsSearch).performClick()
        compose.onNode(hasContentDescription(settingsSearch) and hasSetTextAction())
            .performTextInput(backgroundTitle)
        compose.onNode(hasText(aboutTitle) and hasClickAction() and !hasSetTextAction()).assertDoesNotExist()
        compose.onNode(hasText(backgroundTitle) and hasClickAction() and !hasSetTextAction()).performClick()

        waitForHeading(R.string.elym_bg_settings_title)
        assertTrue(requestedPermissions.isEmpty())
        assertTrue(launchedIntents.isEmpty())
        compose.onNodeWithText(label(R.string.elym_bg_section_notifications)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_foreground_service)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()

        compose.onNode(hasText(label(R.string.elym_bg_notification_permission)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requestedPermissions.toList())

        compose.onNode(hasText(label(R.string.elym_bg_battery_optimization)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNode(
            hasText(label(R.string.elym_bg_battery_settings_prompt_title)) and !hasClickAction(),
        ).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
        assertTrue(launchedIntents.isEmpty())
        compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
        assertTrue(launchedIntents.isEmpty())

        compose.onNode(hasText(label(R.string.elym_bg_battery_optimization)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNode(
            hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
        ).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
        assertEquals(1, launchedIntents.size)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launchedIntents.single().action)
        assertEquals("package:${BuildConfig.APPLICATION_ID}", launchedIntents.single().dataString)

        compose.onNodeWithContentDescription(label(R.string.elym_bg_wake_lock))
            .performScrollTo()
            .performClick()
        compose.waitUntil(5_000) { backgroundPort.wakeLockUpdates.contains(true) }

        backgroundPort.snapshot = healthyBackgroundSnapshot(wakeLockEnabled = true)
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_settings)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(okLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(okLabel).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_attention_badge)).assertDoesNotExist()

        val backgroundRowMatcher = hasText(backgroundTitle) and hasClickAction() and !hasSetTextAction()
        openUnfilteredSettingsEntry(backgroundRowMatcher)
        waitForHeading(R.string.elym_bg_settings_title)
        compose.onNode(hasText(label(R.string.elym_bg_notification_permission)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_message)).assertIsDisplayed()
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
        compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })

        compose.onNode(hasText(label(R.string.elym_bg_notification_permission)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNode(
            hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
        ).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
        assertEquals(
            listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
            launchedIntents.map { it.action },
        )
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForSettingsAtTop(backgroundRowMatcher)
    }

    @Test
    fun appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion() {
        val backgroundPort = FakeBackgroundSettingsPort(attentionBackgroundSnapshot())
        val requestedPermissions = CopyOnWriteArrayList<String>()
        val launchedIntents = CopyOnWriteArrayList<Intent>()
        val appGuide = MutableStateFlow(AppGuideState(AppGuideStatus.NeedsSetup, ProbeStatus.Unknown))
        val models = MutableStateFlow(ModelConfiguration())
        val skipGuideCalls = AtomicInteger(0)

        setAppContent(
            service = createSyntheticUiService(
                appGuide = appGuide,
                models = models,
                onSkipAppGuide = {
                    skipGuideCalls.incrementAndGet()
                    appGuide.value = AppGuideState(AppGuideStatus.Skipped, appGuide.value.structuredToolCalls)
                },
            ),
            motionMode = MotionMode.REDUCED,
            backgroundPort = backgroundPort,
            onLaunchBackgroundPermission = { requestedPermissions += it },
            onLaunchBackgroundSettingsIntent = { launchedIntents += it },
        )

        compose.onNode(hasText(label(R.string.elym_guide_start)) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_guide_title)
        assertTrue(requestedPermissions.isEmpty())
        assertTrue(launchedIntents.isEmpty())
        compose.onNodeWithText(label(R.string.elym_bg_setup_step_title)).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.elym_guide_later)) and hasClickAction()).performClick()
        assertEquals(0, skipGuideCalls.get())
        compose.onNode(hasText(label(R.string.elym_guide_start_chat)) and hasClickAction()).assertDoesNotExist()

        compose.onNode(hasText(label(R.string.elym_bg_setup_step_title)) and headingMatcher())
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_setup_skippable)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()

        compose.onNode(hasText(label(R.string.elym_bg_notification_permission)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requestedPermissions.toList())

        compose.onNode(hasText(label(R.string.elym_bg_setup_skip_action)) and hasClickAction()).assertDoesNotExist()

        compose.onNode(hasText(label(R.string.elym_bg_setup_open_full)) and hasClickAction())
            .performScrollTo()
            .performClick()
        waitForHeading(R.string.elym_bg_settings_title)

        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_guide_title)
        compose.onNodeWithText(label(R.string.elym_bg_setup_skippable)).performScrollTo().assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasText(label(R.string.elym_bg_setup_step_title)) and headingMatcher()).assertDoesNotExist()
        assertEquals(0, skipGuideCalls.get())
        compose.onNode(hasText(label(R.string.elym_guide_later)) and hasClickAction()).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNode(hasText(label(R.string.elym_bg_setup_step_title)) and headingMatcher()).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.elym_guide_later)) and hasClickAction()).performClick()
        compose.onNode(hasText(label(R.string.elym_guide_later)) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_persona)
        compose.waitUntil(5_000) { skipGuideCalls.get() == 1 }
        assertEquals(1, skipGuideCalls.get())

        // Completed setup must not force rerun even when optional permissions remain disabled,
        // and users can still reach background settings directly from Settings.
        models.value = readyModelConfiguration()
        appGuide.value = AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)
        compose.waitForIdle()
        compose.onNode(hasText(label(R.string.elym_guide_start)) and hasClickAction()).assertDoesNotExist()

        val backgroundRowMatcher = hasText(label(R.string.elym_bg_settings_title)) and
            hasClickAction() and !hasSetTextAction()
        val faqRowMatcher = hasText(label(R.string.elym_faq)) and hasClickAction() and !hasSetTextAction()

        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        openUnfilteredSettingsEntry(backgroundRowMatcher)
        waitForHeading(R.string.elym_bg_settings_title)
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForSettingsAtTop(backgroundRowMatcher)

        // Re-opening setup from FAQ while permissions are ungranted still allows explicit continuation.
        openUnfilteredSettingsEntry(faqRowMatcher)
        waitForHeading(R.string.elym_faq)
        compose.onNode(hasText(label(R.string.elym_faq_setup_question)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.elym_faq_open_setup)).performClick()
        waitForHeading(R.string.elym_guide_title)
        compose.onNode(hasText(label(R.string.elym_bg_setup_step_title)) and headingMatcher()).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.elym_guide_next)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_setup_skippable)).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(label(R.string.elym_guide_start_chat)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(label(R.string.elym_chat_menu)))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed()
    }

    @Test
    fun faqDiagnosticsRouteRestoresFaqStateHandlesAllRepairTargetsAndNeverAutoCallsModel() {
        val backgroundPort = FakeBackgroundSettingsPort(
            initial = attentionBackgroundSnapshot(),
            actionOverrides = mapOf(
                BackgroundSettingsAction.OPEN_APP_DETAILS to BackgroundSettingsActionResult.Unavailable(
                    BackgroundSettingsUnavailableReason.NO_RESOLVABLE_ACTIVITY,
                ),
            ),
        )
        val requestedPermissions = CopyOnWriteArrayList<String>()
        val launchedIntents = CopyOnWriteArrayList<Intent>()
        val exports = FakeDiagnosticExportOperations(
            sampleDiagnosticSnapshot(
                checks = listOf(
                    DiagnosticCheckResult(
                        DiagnosticCheckId.NOTIFICATION_PERMISSION,
                        DiagnosticCheckState.NEEDS_ATTENTION,
                        DiagnosticRepairTarget.BackgroundSettings(
                            BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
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
                        DiagnosticRepairTarget.OpenSession(MAIN_SESSION_ID),
                    ),
                    DiagnosticCheckResult(
                        DiagnosticCheckId.CACHE_HEALTH,
                        DiagnosticCheckState.UNKNOWN,
                    ),
                ),
            ),
        )
        val gateway = RecordingModelGateway()
        val diagnosticService = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val platformActions = RecordingDiagnosticPlatformActions()

        setAppContent(
            service = createSyntheticUiService(
                appGuide = MutableStateFlow(AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)),
                sessionOwners = mapOf(MAIN_SESSION_ID to TEST_PERSONA_ID),
            ),
            motionMode = MotionMode.REDUCED,
            backgroundPort = backgroundPort,
            diagnosticService = diagnosticService,
            onLaunchBackgroundPermission = { requestedPermissions += it },
            onLaunchBackgroundSettingsIntent = { launchedIntents += it },
            diagnosticPlatformActions = platformActions,
        )

        val faqTitle = label(R.string.elym_faq)
        val diagTitle = label(R.string.elym_diag_title)
        val modelsQuestion = label(R.string.elym_faq_models_question)
        val modelsAnswer = label(R.string.elym_faq_models_answer)
        val faqSearch = label(R.string.elym_faq_search)
        val faqRowMatcher = hasText(faqTitle) and hasClickAction() and !hasSetTextAction()

        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        openUnfilteredSettingsEntry(faqRowMatcher)
        waitForHeading(R.string.elym_faq)

        // Mutate FAQ search and expansion state before opening Diagnostics.
        compose.onNode(hasContentDescription(faqSearch) and hasSetTextAction())
            .performTextInput(modelsAnswer.takeLast(10))
        compose.onNode(hasText(modelsQuestion) and hasClickAction()).performClick()
        compose.onNodeWithText(modelsAnswer).assertIsDisplayed()

        compose.onNode(hasText(diagTitle) and hasClickAction()).assertIsDisplayed().performClick()
        waitForHeading(R.string.elym_diag_title)

        val modelMissing = label(R.string.elym_diag_check_model_missing)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(modelMissing)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, gateway.requests.size)

        // Existing export UI & service work through formal route without calling model.
        compose.onNode(hasText(label(R.string.elym_diag_export_copy_md)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.waitUntil(5_000) { platformActions.copiedTexts.size == 1 }
        val copiedToast = label(R.string.elym_diag_export_copied)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(copiedToast)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(copiedToast).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(copiedToast)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(0, gateway.requests.size)

        // 1) Missing model -> Configure models -> Back restores Diagnostics.
        compose.onNode(hasText(label(R.string.elym_diag_action_configure)) and hasClickAction())
            .performScrollTo()
            .performClick()
        waitForHeading(R.string.elym_config)
        compose.onNode(hasText(label(R.string.elym_config_models)) and isSelectable()).assertIsSelected()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_diag_title)

        // 2) BackgroundSettings(REQUEST_NOTIFICATION_PERMISSION) dispatches resolved permission action.
        val settingsAction = label(R.string.elym_diag_action_settings)
        compose.onAllNodes(hasText(settingsAction) and hasClickAction())[0]
            .performScrollTo()
            .performClick()
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requestedPermissions.toList())
        assertTrue(launchedIntents.isEmpty())

        // 3) BackgroundSettings(OPEN_APP_DETAILS) returning Unavailable falls back to BackgroundSettingsPage -> Back restores Diagnostics.
        compose.onAllNodes(hasText(settingsAction) and hasClickAction())[1]
            .performScrollTo()
            .performClick()
        waitForHeading(R.string.elym_bg_settings_title)
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_diag_title)

        // Returning from Diagnostics restores FAQ with prior search and expanded answer intact.
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_faq)
        compose.onNodeWithText(modelsAnswer).assertIsDisplayed()

        // 4) OpenSession navigates to the verified existing session.
        compose.onNode(hasText(diagTitle) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_diag_title)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())
                .fetchSemanticsNodes()
                .size == 2
        }
        compose.onAllNodes(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())[1]
            .performScrollTo()
            .performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(label(R.string.elym_chat_menu)))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed()

        // 5) OpenPlatforms routes to Platform page cleanly.
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        waitForHeading(R.string.elym_persona)
        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForSettingsAtTop(faqRowMatcher)
        openUnfilteredSettingsEntry(faqRowMatcher)
        waitForHeading(R.string.elym_faq)
        compose.onNode(hasText(diagTitle) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_diag_title)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())
                .fetchSemanticsNodes()
                .size == 2
        }
        compose.onAllNodes(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())[0]
            .performScrollTo()
            .performClick()
        waitForHeading(R.string.elym_platform)
        assertEquals(0, gateway.requests.size)
    }

    @Test
    fun diagnosticsBatteryRepairShowsPromptBeforeOpeningAppDetails() {
        val backgroundPort = FakeBackgroundSettingsPort(attentionBackgroundSnapshot())
        val launchedIntents = CopyOnWriteArrayList<Intent>()
        val exports = FakeDiagnosticExportOperations(
            sampleDiagnosticSnapshot(
                checks = listOf(
                    DiagnosticCheckResult(
                        DiagnosticCheckId.BATTERY_OPTIMIZATION,
                        DiagnosticCheckState.NEEDS_ATTENTION,
                        DiagnosticRepairTarget.BackgroundSettings(
                            BackgroundSettingsAction.OPEN_APP_BATTERY,
                        ),
                    ),
                ),
            ),
        )
        val diagnosticService = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = RecordingModelGateway(),
        )
        val faqRowMatcher = hasText(label(R.string.elym_faq)) and hasClickAction() and !hasSetTextAction()

        setAppContent(
            service = createSyntheticUiService(
                appGuide = MutableStateFlow(AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)),
            ),
            motionMode = MotionMode.REDUCED,
            backgroundPort = backgroundPort,
            diagnosticService = diagnosticService,
            onLaunchBackgroundSettingsIntent = { launchedIntents += it },
        )

        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        openUnfilteredSettingsEntry(faqRowMatcher)
        waitForHeading(R.string.elym_faq)
        compose.onNode(hasText(label(R.string.elym_diag_title)) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_diag_title)

        val settingsAction = hasText(label(R.string.elym_diag_action_settings)) and hasClickAction()
        compose.waitUntil(5_000) {
            compose.onAllNodes(settingsAction).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNode(settingsAction).performScrollTo().performClick()
        compose.onNode(
            hasText(label(R.string.elym_bg_battery_settings_prompt_title)) and !hasClickAction(),
        ).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
        assertTrue(launchedIntents.isEmpty())

        compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
        assertTrue(launchedIntents.isEmpty())

        compose.onNode(settingsAction).performScrollTo().performClick()
        compose.onNode(
            hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
        ).performClick()
        compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
        assertEquals("package:${BuildConfig.APPLICATION_ID}", launchedIntents.single().dataString)
    }

    @Test
    fun staleOpenSessionTargetStaysSafeAndNotificationRouteWorksFromNewSettingsPages() {
        val backgroundPort = FakeBackgroundSettingsPort(healthyBackgroundSnapshot())
        val exports = FakeDiagnosticExportOperations(
            sampleDiagnosticSnapshot(
                checks = listOf(
                    DiagnosticCheckResult(
                        DiagnosticCheckId.SESSION_RUNTIME,
                        DiagnosticCheckState.NEEDS_ATTENTION,
                        DiagnosticRepairTarget.OpenSession("missing-session"),
                    ),
                ),
            ),
        )
        val gateway = RecordingModelGateway()
        val diagnosticService = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = gateway,
        )
        val routeState = PlatformNotificationRouteState()
        val faqRowMatcher = hasText(label(R.string.elym_faq)) and hasClickAction() and !hasSetTextAction()

        setAppContent(
            service = createSyntheticUiService(
                appGuide = MutableStateFlow(AppGuideState(AppGuideStatus.Ready, ProbeStatus.Supported)),
                sessionOwners = mapOf(MAIN_SESSION_ID to TEST_PERSONA_ID),
            ),
            motionMode = MotionMode.REDUCED,
            backgroundPort = backgroundPort,
            diagnosticService = diagnosticService,
            notificationRouteState = routeState,
        )

        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        openUnfilteredSettingsEntry(faqRowMatcher)
        waitForHeading(R.string.elym_faq)
        compose.onNode(hasText(label(R.string.elym_diag_title)) and hasClickAction()).performClick()
        waitForHeading(R.string.elym_diag_title)

        val openButton = compose.onNode(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(label(R.string.elym_diag_action_open)) and hasClickAction())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val snapshotsBefore = exports.snapshotCollectCount.get()
        openButton.performScrollTo().performClick()
        compose.waitUntil(5_000) { exports.snapshotCollectCount.get() > snapshotsBefore }
        compose.onNode(hasText(label(R.string.elym_diag_title)) and headingMatcher()).assertIsDisplayed()
        assertEquals(0, gateway.requests.size)

        // Preserving c350d47 notification route from the new routes.
        compose.runOnIdle {
            assertTrue(routeState.offer(PlatformNotificationDestination(MAIN_SESSION_ID)))
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(label(R.string.elym_chat_menu)))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed()
    }

    private fun setAppContent(
        service: ElymBotUiService,
        motionMode: MotionMode,
        backgroundPort: BackgroundSettingsPort,
        diagnosticService: AndroidDiagnosticService? = null,
        onLaunchBackgroundPermission: ((String) -> Unit)? = null,
        onLaunchBackgroundSettingsIntent: ((Intent) -> Unit)? = null,
        diagnosticPlatformActions: DiagnosticPlatformActions? = null,
        notificationRouteState: PlatformNotificationRouteState? = null,
    ) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.viewModelStore.clear()
            activity.setContent {
                ElymBotApp(
                    service = service,
                    appearanceMode = AppearanceMode.LIGHT,
                    darkTheme = false,
                    motionMode = motionMode,
                    onAppearanceModeChange = {},
                    pendingNotificationRoute = notificationRouteState?.pending,
                    onConsumeNotificationRoute = { requestId, ownerId ->
                        notificationRouteState?.consume(requestId, ownerId)
                    },
                    backgroundSettingsPort = backgroundPort,
                    diagnosticService = diagnosticService,
                    onLaunchBackgroundPermission = onLaunchBackgroundPermission,
                    onLaunchBackgroundSettingsIntent = onLaunchBackgroundSettingsIntent,
                    diagnosticPlatformActions = diagnosticPlatformActions,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun createSyntheticUiService(
        appGuide: MutableStateFlow<AppGuideState>,
        models: MutableStateFlow<ModelConfiguration> = MutableStateFlow(ModelConfiguration()),
        sessionOwners: Map<String, String> = mapOf(MAIN_SESSION_ID to TEST_PERSONA_ID),
        onSkipAppGuide: () -> Unit = {},
    ): ElymBotUiService {
        lateinit var realService: ElymBotUiService
        compose.activityRule.scenario.onActivity { activity ->
            realService = (activity.application as ElymBotApplication).uiService
        }
        val persona = PersonaCard(id = TEST_PERSONA_ID, name = "Route Test Persona")
        val mainConversation = ConversationSummary(
            id = MAIN_SESSION_ID,
            personaId = TEST_PERSONA_ID,
            title = "Main",
        )
        val pluginState = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
        )
        return object : ElymBotUiService by realService {
            override val personas: Flow<List<PersonaCard>> = flowOf(listOf(persona))
            override val personaTags: Flow<List<String>> = flowOf(emptyList())
            override val activePersonaId: Flow<String?> = flowOf(TEST_PERSONA_ID)
            override val mainSession: Flow<ConversationSummary?> = flowOf(mainConversation)
            override val models: Flow<ModelConfiguration> = models
            override val appGuide: Flow<AppGuideState> = appGuide
            override val commandNames: Flow<Map<ChatCommand, String>> = flowOf(emptyMap())
            override val pluginManagement: Flow<PluginManagementState> = flowOf(pluginState)
            override val appUpdate: Flow<AppUpdateState> = flowOf(AppUpdateState())
            override val selectedLaunchPlatformIds: Flow<Set<String>> = flowOf(emptySet())

            override fun sessions(personaId: String): Flow<List<ConversationSummary>> = flowOf(emptyList())
            override fun conversation(sessionId: String): Flow<Conversation> = flowOf(Conversation())
            override fun checkpoints(sessionId: String): Flow<List<ChatCheckpoint>> = flowOf(emptyList())
            override fun scheduledTasksAvailable(sessionId: String): Flow<Boolean> = flowOf(false)
            override fun platformConnections(sessionId: String): Flow<PlatformConnectionsState> =
                flowOf(PlatformConnectionsState(authorized = true, restorationComplete = true))
            override fun qqPlatformSettings(sessionId: String): Flow<QqPlatformSettingsUiState> =
                flowOf(QqPlatformSettingsUiState())
            override suspend fun setViewedConversation(sessionId: String?) = Unit
            override suspend fun skipAppGuide() {
                onSkipAppGuide()
            }
            override suspend fun resolveSessionOwner(sessionId: String): String? = sessionOwners[sessionId]
        }
    }

    private fun openUnfilteredSettingsEntry(entryMatcher: SemanticsMatcher) {
        val settingsScrollContainer = findSettingsScrollContainer(entryMatcher)
        settingsScrollContainer.assertIsDisplayed()
        val viewportNode = settingsScrollContainer.fetchSemanticsNode()
        val viewportBounds = viewportNode.boundsInRoot
        val scrollRange = viewportNode.config[SemanticsProperties.VerticalScrollAxisRange]
        val currentScrollValue = scrollRange.value()
        val entryNode = compose.onNode(entryMatcher).fetchSemanticsNode()
        // positionInRoot + size keeps the row midpoint unclipped when the row is offscreen.
        val entryMidpointY = entryNode.positionInRoot.y + entryNode.size.height / 2f
        val viewportMidpointY = (viewportBounds.top + viewportBounds.bottom) / 2f
        val requestedScrollValue = currentScrollValue + entryMidpointY - viewportMidpointY
        val targetScrollValue = requestedScrollValue.coerceIn(0f, scrollRange.maxValue())
        settingsScrollContainer.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
            scrollBy(0f, targetScrollValue - currentScrollValue)
        }
        compose.waitForIdle()
        val finalScrollRange = settingsScrollContainer.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(
            "Settings row did not reach its clamped centered scroll position",
            targetScrollValue,
            finalScrollRange.value(),
            1f,
        )
        compose.onNode(entryMatcher).assertIsDisplayed().performTouchInput { click() }
    }

    private fun waitForSettingsAtTop(entryMatcher: SemanticsMatcher) {
        val settingsScrollContainer = findSettingsScrollContainer(entryMatcher)
        settingsScrollContainer.assertIsDisplayed()
        settingsScrollContainer.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
            scrollBy(0f, -4_096f)
        }
        compose.waitForIdle()
        val topScrollPosition = settingsScrollContainer.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals("Settings list did not return to its top", 0f, topScrollPosition, 1f)
        waitForHeading(R.string.elym_settings)
    }

    private fun findSettingsScrollContainer(entryMatcher: SemanticsMatcher) =
        compose.onNode(hasScrollAction() and hasAnyDescendant(entryMatcher))

    private fun waitForHeading(titleRes: Int) {
        val text = label(titleRes)
        val headingCheck = runCatching {
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(text) and headingMatcher()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasText(text) and headingMatcher()).assertIsDisplayed()
        }
        val failure = headingCheck.exceptionOrNull() ?: return
        if (titleRes != R.string.elym_bg_settings_title) throw failure

        val headingCount = runCatching {
            compose.onAllNodes(hasText(text) and headingMatcher()).fetchSemanticsNodes().size
        }.getOrElse { -1 }
        val entryMatcher = hasText(text) and hasClickAction() and !hasSetTextAction()
        val geometry = runCatching {
            val settingsNode = findSettingsScrollContainer(entryMatcher).fetchSemanticsNode()
            val entryNode = compose.onNode(entryMatcher).fetchSemanticsNode()
            val range = settingsNode.config[SemanticsProperties.VerticalScrollAxisRange]
            "viewport=${settingsNode.boundsInRoot}, entryPosition=${entryNode.positionInRoot}, " +
                "entrySize=${entryNode.size}, scrollValue=${range.value()}, scrollMax=${range.maxValue()}"
        }.getOrElse { "Settings entry geometry unavailable: ${it.message}" }
        val reason = failure.message ?: failure::class.java.simpleName
        throw AssertionError("Timed out waiting for $text; headingNodes=$headingCount; $geometry; $reason")
    }

    private fun headingMatcher(): SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun tabMatcher(): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun readyModelConfiguration(): ModelConfiguration = ModelConfiguration(
        services = listOf(
            ModelServiceItem(
                id = "svc-1",
                provider = "openai-compatible",
                name = "Test Service",
                baseUrl = "https://example.invalid/v1",
                modelId = "test-model",
                hasKey = true,
                catalog = listOf("test-model"),
            ),
        ),
        text = ModelChoice(serviceId = "svc-1", modelId = "test-model"),
    )

    private fun attentionBackgroundSnapshot(
        wakeLockEnabled: Boolean = false,
        messageNotificationsEnabled: Boolean = true,
    ): AndroidBackgroundSettingsSnapshot = AndroidBackgroundSettingsSnapshot(
        notificationPermission = BackgroundSystemStatus.DISABLED,
        appNotifications = BackgroundSystemStatus.ENABLED,
        messageNotificationChannel = BackgroundSystemStatus.ENABLED,
        messageNotificationsEnabled = messageNotificationsEnabled,
        batteryOptimization = BackgroundSystemStatus.BATTERY_OPTIMIZED,
        appBackgroundRestriction = BackgroundSystemStatus.BACKGROUND_UNRESTRICTED,
        vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
        guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
        foregroundRuntimeRequirement = ForegroundRuntimeRequirement.NOT_REQUIRED,
        foregroundService = ForegroundServiceObservation.STOPPED,
        wakeLock = ForegroundWakeLockObservation.NOT_HELD,
        wakeLockEnabled = wakeLockEnabled,
    )

    private fun healthyBackgroundSnapshot(
        wakeLockEnabled: Boolean = false,
        messageNotificationsEnabled: Boolean = true,
    ): AndroidBackgroundSettingsSnapshot = AndroidBackgroundSettingsSnapshot(
        notificationPermission = BackgroundSystemStatus.ENABLED,
        appNotifications = BackgroundSystemStatus.ENABLED,
        messageNotificationChannel = BackgroundSystemStatus.ENABLED,
        messageNotificationsEnabled = messageNotificationsEnabled,
        batteryOptimization = BackgroundSystemStatus.BATTERY_EXEMPT,
        appBackgroundRestriction = BackgroundSystemStatus.BACKGROUND_UNRESTRICTED,
        vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
        guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
        foregroundRuntimeRequirement = ForegroundRuntimeRequirement.NOT_REQUIRED,
        foregroundService = ForegroundServiceObservation.STOPPED,
        wakeLock = ForegroundWakeLockObservation.NOT_HELD,
        wakeLockEnabled = wakeLockEnabled,
    )

    private fun sampleDiagnosticSnapshot(
        checks: List<DiagnosticCheckResult>,
    ): DiagnosticSnapshot = DiagnosticSnapshot(
        generatedAtEpochMillis = 1_765_000_000_000L,
        appVersionName = "0.3.0-alpha.2",
        appVersionCode = 4L,
        releaseChannel = DiagnosticReleaseChannel.ALPHA,
        androidApiLevel = 35,
        checks = checks,
        sessions = SessionDiagnosticSummary(
            idleCount = 1,
            runningCount = 0,
            pausedCount = 0,
            waitingForAnswerCount = 0,
            failedCount = 1,
            queuedInputCount = 0,
        ),
        platforms = PlatformDiagnosticSummary(
            stoppedCount = 0,
            connectingCount = 0,
            stoppingCount = 0,
            connectedCount = 0,
            retryingCount = null,
            failedCount = 1,
        ),
        cache = CacheDiagnosticSummary(
            reclaimableBytes = null,
            protectedBytes = null,
            recentCrashCount = 0,
            lastCleanupEpochMillis = null,
        ),
    )

    private class FakeBackgroundSettingsPort(
        initial: AndroidBackgroundSettingsSnapshot,
        private val actionOverrides: Map<BackgroundSettingsAction, BackgroundSettingsActionResult> = emptyMap(),
    ) : BackgroundSettingsPort {
        @Volatile var snapshot: AndroidBackgroundSettingsSnapshot = initial
        val wakeLockUpdates = CopyOnWriteArrayList<Boolean>()

        override fun refresh(): AndroidBackgroundSettingsSnapshot = snapshot

        override suspend fun setWakeLockEnabled(enabled: Boolean): Boolean {
            wakeLockUpdates += enabled
            snapshot = snapshot.copy(wakeLockEnabled = enabled)
            return true
        }

        override fun resolveAction(action: BackgroundSettingsAction): BackgroundSettingsActionResult {
            actionOverrides[action]?.let { return it }
            return when (action) {
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION ->
                    if (snapshot.notificationPermission == BackgroundSystemStatus.DISABLED) {
                        BackgroundSettingsActionResult.RequestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        BackgroundSettingsActionResult.OpenSystemSettings(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                        )
                    }
                BackgroundSettingsAction.OPEN_APP_BATTERY ->
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${BuildConfig.APPLICATION_ID}"),
                        ),
                    )
                BackgroundSettingsAction.OPEN_APP_DETAILS ->
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                    )
                BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS,
                BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL,
                -> BackgroundSettingsActionResult.OpenSystemSettings(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                )
                BackgroundSettingsAction.OPEN_VENDOR_AUTO_START,
                BackgroundSettingsAction.OPEN_GUEST_PROCESS_LIMITS,
                -> BackgroundSettingsActionResult.Unavailable(
                    BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION,
                )
            }
        }
    }

    private class FakeDiagnosticExportOperations(
        private val snapshot: DiagnosticSnapshot,
    ) : DiagnosticExportOperations {
        val snapshotCollectCount = AtomicInteger(0)
        val createdHandleCount = AtomicInteger(0)
        val releasedHandleCount = AtomicInteger(0)

        override suspend fun registerCacheOwner() = Unit

        override suspend fun collectLocalSnapshot(): DiagnosticSnapshot {
            snapshotCollectCount.incrementAndGet()
            return snapshot
        }

        override suspend fun createExport(symptom: String?): DiagnosticExportHandle {
            val index = createdHandleCount.incrementAndGet()
            val markdown = DiagnosticReportBuilder.markdown(snapshot, emptyList(), symptom)
            val issueBody = DiagnosticReportBuilder.compactIssueBody(snapshot, symptom)
            return DiagnosticExportHandle(
                uri = Uri.parse("content://com.elymbot.android.debug.diagnostics/exports/route-$index.zip"),
                manifest = DiagnosticExportManifest(
                    files = listOf(
                        DiagnosticExportFile("diagnostics.md", markdown.toByteArray().size.toLong()),
                    ),
                    archiveSizeBytes = 2_048L,
                ),
                markdown = markdown,
                issueBody = issueBody,
                archiveFile = File("route-$index.zip"),
                lease = CacheResourceLease { releasedHandleCount.incrementAndGet() },
            )
        }

        override suspend fun createShareIntent(handle: DiagnosticExportHandle): Intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, handle.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        override suspend fun previewExportFile(handle: DiagnosticExportHandle, entryName: String): String =
            handle.markdown

        override suspend fun saveZipTo(handle: DiagnosticExportHandle, destination: Uri): Long =
            handle.manifest.archiveSizeBytes

        override fun createIssueUri(issueCreationPage: Uri, title: String, handle: DiagnosticExportHandle): Uri =
            Uri.parse(DiagnosticIssueLink.build(issueCreationPage.toString(), title, handle.issueBody))
    }

    private class RecordingDiagnosticPlatformActions : DiagnosticPlatformActions {
        val copiedTexts = CopyOnWriteArrayList<String>()

        override fun launchCreateZipDocument(suggestedName: String, onResult: (Uri?) -> Unit): Boolean {
            onResult(null)
            return true
        }

        override fun launchShareIntent(intent: Intent, chooserTitle: String): Boolean = true

        override fun copyText(label: String, text: String): Boolean {
            copiedTexts += text
            return true
        }

        override fun openIssueUri(uri: Uri): Boolean = true
    }

    private class RecordingModelGateway : ModelGateway {
        val requests = CopyOnWriteArrayList<ModelRequest>()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            return ModelResponse(
                text = "unexpected",
                finishReason = ModelFinishReason.STOP,
            )
        }

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.UNKNOWN,
            vision = CapabilityStatus.UNKNOWN,
            structuredToolCalls = CapabilityStatus.UNKNOWN,
        )
    }

    private companion object {
        const val TEST_PERSONA_ID = "route-persona-1"
        const val MAIN_SESSION_ID = "route-main-1"
    }
}
