package com.elymbot.android

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
import com.elymbot.android.ui.AppGuideState
import com.elymbot.android.ui.AppGuideStatus
import com.elymbot.android.ui.AppUpdateCandidate
import com.elymbot.android.ui.AppUpdateInstallFailure
import com.elymbot.android.ui.AppUpdateInstallResult
import com.elymbot.android.ui.AppUpdateInstallTicket
import com.elymbot.android.ui.AppUpdatePrompt
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.AppUpdateUiStatus
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.ArtifactTransferProgress
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotApp
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginManagementFailure
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.android.ui.ScheduledTaskDetail
import com.elymbot.android.ui.formatFullVersionLabel
import com.elymbot.android.ui.formatUpdateCandidateVersionLabel
import com.elymbot.android.ui.installedVersionInfo
import com.elymbot.core.contract.ScheduledTask
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskCreationSource
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskSnapshot
import com.elymbot.core.contract.ScheduledTaskUiState
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskAndUpdateLifecycleTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun pausedTaskCanRunManually() {
        val invocations = AtomicInteger()
        val task = ScheduledTask(
            id = "test-task", revision = 1, title = "Test task", prompt = "Test prompt",
            startLocalDateTime = LocalDateTime.parse("2030-01-01T08:00"), timeZoneId = "UTC",
            repeatRule = ScheduledTaskRepeatRule.Once, endCondition = ScheduledTaskEndCondition.Never,
            enabled = false, nextRunAt = null, creationSource = ScheduledTaskCreationSource.APP,
            createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false) {
                    Column {
                        ScheduledTaskDetail(task, emptyList(), busy = false, onRun = { invocations.incrementAndGet() },
                            onToggle = {}, onEdit = {}, onDelete = {})
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_task_run_now)).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, invocations.get()) }
    }

    @Test
    fun activityRecreationCleansAnUnhandedUpdateTicket() {
        val entered = AtomicReference<Continuation<AppUpdateInstallResult>?>()
        val finished = AtomicReference<String?>()
        val disposed = AtomicBoolean()
        val dismissed = AtomicInteger()
        val ticket = AppUpdateInstallTicket("test-ticket", Intent("com.elymbot.android.test.UPDATE_INSTALLER"), 2L, "2-test")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override fun canRequestAppUpdateInstall() = true

                // Deliver a ticket even when Activity teardown races with preparation completing.
                override suspend fun prepareAppUpdateInstall(offerId: String): AppUpdateInstallResult =
                    suspendCoroutine { entered.set(it) }

                override suspend fun finishAppUpdateInstall(ticketId: String) {
                    finished.set(ticketId)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                ElymBotTheme(dark = false) {
                    AppUpdatePrompt(model, AppUpdateCandidate("test-offer", 2L, "2-test")) { dismissed.incrementAndGet() }
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_update_download)).performClick()
        compose.waitUntil("confirmed download begins", timeoutMillis = 5_000) { entered.get() != null }
        val preparation = checkNotNull(entered.get())
        compose.activityRule.scenario.recreate()
        compose.waitUntil("old Activity composition is disposed", timeoutMillis = 5_000) { disposed.get() }
        preparation.resume(AppUpdateInstallResult.Ready(ticket))
        compose.waitUntil("unhanded update ticket is cleaned", timeoutMillis = 5_000) { finished.get() != null }
        assertEquals(ticket.id, finished.get())
        assertEquals(0, dismissed.get())
    }

    @Test
    fun updateFailureClearsTransferProgressAndRetryChecksInstallerPermissionAgain() {
        val canInstall = AtomicBoolean(true)
        val preparations = AtomicInteger()
        val result = CompletableDeferred<AppUpdateInstallResult>()
        val candidate = AppUpdateCandidate("test-offer", 2L, "2-test")
        val updateState = MutableStateFlow(
            AppUpdateState(
                status = AppUpdateUiStatus.UpdateAvailable,
                availableUpdate = candidate,
            ),
        )
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = updateState
                override fun canRequestAppUpdateInstall() = canInstall.get()

                override suspend fun prepareAppUpdateInstall(offerId: String): AppUpdateInstallResult {
                    preparations.incrementAndGet()
                    return result.await()
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                val update = updateState.collectAsStateWithLifecycle().value
                ElymBotTheme(dark = false) {
                    AppUpdatePrompt(model, candidate, update = update) {}
                }
            }
        }

        compose.onNodeWithText(label(R.string.elym_update_download)).performClick()
        compose.onNodeWithText(label(R.string.elym_update_downloading_verifying)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_close)).performTouchInput {
            swipe(start = center, end = center + Offset(0f, 360.dp.toPx()), durationMillis = 240)
        }
        compose.onNodeWithText(label(R.string.elym_update_downloading_verifying)).assertIsDisplayed()

        val totalBytes = 4L * 1024L * 1024L
        updateState.value = updateState.value.copy(
            transferProgress = ArtifactTransferProgress(
                phase = ArtifactTransferPhase.Downloading,
                downloadedBytes = 2L * 1024L * 1024L,
                totalBytes = totalBytes,
                resumed = true,
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_resuming)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 50)).assertIsDisplayed()
        compose.onNodeWithText("2.0 MB / 4.0 MB").assertIsDisplayed()

        updateState.value = updateState.value.copy(
            transferProgress = ArtifactTransferProgress(
                phase = ArtifactTransferPhase.Downloading,
                downloadedBytes = 0L,
                totalBytes = totalBytes,
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_downloading)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 0)).assertIsDisplayed()
        compose.onNodeWithText("0 B / 4.0 MB").assertIsDisplayed()
        compose.onNodeWithText("2.0 MB / 4.0 MB").assertDoesNotExist()

        updateState.value = updateState.value.copy(
            transferProgress = ArtifactTransferProgress(
                phase = ArtifactTransferPhase.Verifying,
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_verifying)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 100)).assertIsDisplayed()
        compose.onNodeWithText("4.0 MB / 4.0 MB").assertDoesNotExist()

        updateState.value = updateState.value.copy(
            transferProgress = ArtifactTransferProgress(
                phase = ArtifactTransferPhase.Installing,
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
            ),
        )
        compose.onNodeWithText(label(R.string.elym_plugin_progress_updating_install)).assertIsDisplayed()
        compose.onNodeWithText("4.0 MB / 4.0 MB").assertDoesNotExist()

        updateState.value = updateState.value.copy(transferProgress = null)
        result.complete(AppUpdateInstallResult.Rejected(AppUpdateInstallFailure.DownloadFailed))
        compose.onNodeWithText(label(R.string.elym_update_download_failed)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_plugin_progress_updating_install)).assertDoesNotExist()
        compose.onNodeWithText("4.0 MB / 4.0 MB").assertDoesNotExist()
        canInstall.set(false)
        compose.onNodeWithText(label(R.string.elym_retry)).performClick()

        compose.onNodeWithText(label(R.string.elym_update_permissions_settings)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.elym_update_download_failed)).assertDoesNotExist()
        assertEquals(1, preparations.get())
    }

    @Test
    fun updatePromptShowsFormattedCurrentVersionAcrossCheckingUpToDateAndAvailableStates() {
        val installed = checkNotNull(compose.activity.installedVersionInfo())
        val expectedCurrent = formatFullVersionLabel(
            versionName = installed.versionName,
            versionCode = installed.versionCode,
            releaseChannel = BuildConfig.RELEASE_CHANNEL,
            isDebug = BuildConfig.DEBUG,
        )
        val expectedCurrentLine = compose.activity.getString(R.string.elym_update_current_version, expectedCurrent)
        val candidateVersionName = if (BuildConfig.RELEASE_CHANNEL.equals("alpha", ignoreCase = true)) {
            "0.3.0-alpha.2"
        } else {
            "0.3.0-debug"
        }
        val candidate = AppUpdateCandidate("offer-next", installed.versionCode + 1L, candidateVersionName)
        val expectedCandidateLine = compose.activity.getString(
            R.string.elym_about_version,
            formatUpdateCandidateVersionLabel(candidate.versionName, candidate.versionCode, BuildConfig.RELEASE_CHANNEL),
        )
        val updateState = MutableStateFlow(AppUpdateState(status = AppUpdateUiStatus.Checking))

        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = updateState
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                val update = updateState.collectAsStateWithLifecycle().value
                ElymBotTheme(dark = false, reducedMotion = true) {
                    AppUpdatePrompt(
                        model = model,
                        candidate = update.availableUpdate,
                        update = update,
                        manualOpen = true,
                        onDismiss = {},
                    )
                }
            }
        }

        compose.waitUntil("checking version fallback rendered", timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(expectedCurrent)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(label(R.string.elym_update_checking)).assertIsDisplayed()
        compose.onNodeWithText(expectedCurrent).assertIsDisplayed()

        updateState.value = AppUpdateState(
            status = AppUpdateUiStatus.UpToDate,
            installedVersionCode = installed.versionCode,
            installedVersionName = installed.versionName,
        )
        compose.onNodeWithText(label(R.string.elym_update_current)).assertIsDisplayed()
        compose.onNodeWithText(expectedCurrentLine).assertIsDisplayed()

        updateState.value = AppUpdateState(
            status = AppUpdateUiStatus.UpdateAvailable,
            installedVersionCode = installed.versionCode,
            installedVersionName = installed.versionName,
            availableUpdate = candidate,
        )
        compose.onNodeWithText(expectedCandidateLine).assertIsDisplayed()
        compose.onNodeWithText(expectedCurrentLine).assertIsDisplayed()
    }

    @Test
    fun pluginDiscoveryOpensTheSelectedPublisherAndTracksTransferProgressThroughRetry() {
        val first = PluginReleaseReference("qq", "first-publisher", "1.0.0")
        val selected = PluginReleaseReference("qq", "second-publisher", "2.0.0")
        val initialState = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf(
                PluginReleaseOption(first, compatible = true),
                PluginReleaseOption(selected, compatible = true),
            ),
        )
        val pluginState = MutableStateFlow(initialState)
        val firstInstallResult = CompletableDeferred<PluginManagementActionResult>()
        val retryInstallResult = CompletableDeferred<PluginManagementActionResult>()
        val installCalls = AtomicInteger()
        val retryReturned = AtomicBoolean()
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = flowOf(AppUpdateState())
                override val pluginManagement = pluginState

                override suspend fun installPlugin(reference: PluginReleaseReference): PluginManagementActionResult {
                    assertEquals(selected, reference)
                    return when (installCalls.incrementAndGet()) {
                        1 -> firstInstallResult.await()
                        2 -> retryInstallResult.await().also { retryReturned.set(true) }
                        else -> error("Unexpected plugin install call.")
                    }
                }
            }
            activity.viewModelStore.clear()
            activity.setContent {
                ElymBotApp(
                    service, AppearanceMode.LIGHT, darkTheme = false, motionMode = MotionMode.REDUCED,
                    onAppearanceModeChange = {},
                )
            }
        }

        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText(label(R.string.elym_plugins))).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_plugin_version, selected.version)).performClick()

        val installLabel = compose.activity.getString(R.string.elym_plugin_install_version, selected.version)
        compose.onNodeWithText(selected.publisherId).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(installLabel).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.elym_plugin_qq_risk_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_plugin_qq_risk_message)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_plugin_qq_risk_acknowledge)).performClick()
        compose.waitUntil("selected plugin install starts", timeoutMillis = 5_000) { installCalls.get() == 1 }

        val totalBytes = 4L * 1024L * 1024L
        pluginState.value = initialState.copy(
            transferProgress = mapOf(
                selected to ArtifactTransferProgress(
                    phase = ArtifactTransferPhase.Downloading,
                    downloadedBytes = 2L * 1024L * 1024L,
                    totalBytes = totalBytes,
                    resumed = true,
                ),
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_resuming)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 50)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2.0 MB / 4.0 MB", substring = true).performScrollTo().assertIsDisplayed()

        pluginState.value = initialState.copy(
            transferProgress = mapOf(
                selected to ArtifactTransferProgress(
                    phase = ArtifactTransferPhase.Downloading,
                    downloadedBytes = 0L,
                    totalBytes = totalBytes,
                ),
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_downloading)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 0)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0 B / 4.0 MB", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2.0 MB / 4.0 MB", substring = true).assertDoesNotExist()

        pluginState.value = initialState.copy(
            transferProgress = mapOf(
                selected to ArtifactTransferProgress(
                    phase = ArtifactTransferPhase.Verifying,
                    downloadedBytes = totalBytes,
                    totalBytes = totalBytes,
                ),
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_verifying)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 100)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4.0 MB / 4.0 MB", substring = true).assertDoesNotExist()

        pluginState.value = initialState.copy(
            transferProgress = mapOf(
                selected to ArtifactTransferProgress(
                    phase = ArtifactTransferPhase.Installing,
                    downloadedBytes = totalBytes,
                    totalBytes = totalBytes,
                ),
            ),
        )
        compose.onNodeWithText(label(R.string.elym_transfer_installing)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4.0 MB / 4.0 MB", substring = true).assertDoesNotExist()

        pluginState.value = initialState.copy(transferProgress = emptyMap())
        firstInstallResult.complete(
            PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed),
        )
        compose.onNodeWithText(label(R.string.elym_plugin_install_failed)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_transfer_installing)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_retry)).performScrollTo().performClick()
        compose.waitUntil("plugin retry starts", timeoutMillis = 5_000) { installCalls.get() == 2 }

        pluginState.value = initialState.copy(
            transferProgress = mapOf(
                selected to ArtifactTransferProgress(
                    phase = ArtifactTransferPhase.Downloading,
                    downloadedBytes = 0L,
                    totalBytes = totalBytes,
                ),
            ),
        )
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_percent, 0)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0 B / 4.0 MB", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_plugin_install_failed)).assertDoesNotExist()

        pluginState.value = initialState.copy(transferProgress = emptyMap())
        retryInstallResult.complete(PluginManagementActionResult.Completed)
        compose.waitUntil("plugin retry finishes", timeoutMillis = 5_000) { retryReturned.get() }
        compose.onNodeWithText(label(R.string.elym_plugin_progress_installing)).assertDoesNotExist()
        compose.onNodeWithText(installLabel).performScrollTo().assertIsEnabled()
    }

    @Test
    fun pluginMarketGroupsVersionsAndDetailSwitchesCompatibleAndIncompatibleState() {
        val qqV1 = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.1")
        val qqV2 = PluginReleaseReference("qq", "elymbot", "0.1.0-alpha.2")
        val tasksV1 = PluginReleaseReference("scheduled-tasks", "elymbot", "0.1.0-alpha.1")
        val tasksV2 = PluginReleaseReference("scheduled-tasks", "elymbot", "0.1.0-alpha.2")
        val state = PluginManagementState(
            trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
            restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready,
            releases = listOf(
                PluginReleaseOption(qqV1, compatible = true, minHostVersionCode = 2L, minHostVersionName = "0.2.0-alpha.1"),
                PluginReleaseOption(qqV2, compatible = false, minHostVersionCode = 3L, minHostVersionName = "0.2.0-alpha.2", requiresHostUpdate = true),
                PluginReleaseOption(tasksV1, compatible = true, minHostVersionCode = 2L, minHostVersionName = "0.2.0-alpha.1"),
                PluginReleaseOption(tasksV2, compatible = false, minHostVersionCode = 3L, minHostVersionName = "0.2.0-alpha.2", requiresHostUpdate = true),
            ),
        )
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = flowOf(AppUpdateState())
                override val pluginManagement = flowOf(state)
            }
            activity.viewModelStore.clear()
            activity.setContent {
                ElymBotApp(
                    service, AppearanceMode.LIGHT, darkTheme = false, motionMode = MotionMode.REDUCED,
                    onAppearanceModeChange = {},
                )
            }
        }

        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText(label(R.string.elym_plugins))).performClick()
        compose.onAllNodesWithText(label(R.string.elym_plugin_qq)).assertCountEquals(1)
        compose.onAllNodesWithText(label(R.string.elym_scheduled_tasks)).assertCountEquals(1)

        compose.onNodeWithText(label(R.string.elym_plugin_qq)).performClick()
        val installV1 = compose.activity.getString(R.string.elym_plugin_install_version, qqV1.version)
        val requiredV2Text = compose.activity.getString(R.string.elym_plugin_min_host_version_full, "0.2.0-alpha.2", 3L)
        val requiresV2Button = compose.activity.getString(R.string.elym_plugin_requires_app_version, requiredV2Text)
        val chipV1 = compose.activity.getString(R.string.elym_plugin_version_chip, qqV1.version)
        val chipV2 = compose.activity.getString(R.string.elym_plugin_version_chip, qqV2.version)

        compose.onNodeWithText(installV1).performScrollTo().assertIsEnabled()
        compose.onAllNodesWithText(label(R.string.elym_plugin_compatible)).assertCountEquals(2)

        compose.onNodeWithText(chipV1).performScrollTo().performClick()
        compose.onNodeWithText(chipV2).performClick()
        compose.onNodeWithText(requiresV2Button).performScrollTo().assertIsNotEnabled()
        compose.onAllNodesWithText(label(R.string.elym_plugin_incompatible)).assertCountEquals(2)
        compose.onNodeWithText(requiredV2Text).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText(chipV2).performScrollTo().performClick()
        compose.onNodeWithText(chipV1).performClick()
        compose.onNodeWithText(installV1).performScrollTo().assertIsEnabled()
        compose.onAllNodesWithText(label(R.string.elym_plugin_compatible)).assertCountEquals(2)
    }

    @Test
    fun scheduledTasksListAndDetailNavigateInStandardMotion() {
        assertScheduledTasksListAndDetailNavigation(MotionMode.STANDARD)
    }

    @Test
    fun scheduledTasksListAndDetailNavigateInReducedMotion() {
        assertScheduledTasksListAndDetailNavigation(MotionMode.REDUCED)
    }

    private fun assertScheduledTasksListAndDetailNavigation(mode: MotionMode) {
        val phase = mode.name
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val persona = PersonaCard(id = "p-main", name = "Test Persona")
        val mainSummary = ConversationSummary(id = "main-session", personaId = persona.id, title = persona.name)
        val task = ScheduledTask(
            id = "task-a13", revision = 1, title = "Morning Briefing", prompt = "Summarize updates",
            startLocalDateTime = LocalDateTime.parse("2030-01-01T08:00"), timeZoneId = "UTC",
            repeatRule = ScheduledTaskRepeatRule.Daily, endCondition = ScheduledTaskEndCondition.Never,
            enabled = true, nextRunAt = Instant.parse("2030-01-01T08:00:00Z"),
            creationSource = ScheduledTaskCreationSource.APP,
            createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        val uiState = ScheduledTaskUiStateResult.Visible(
            ScheduledTaskUiState(
                snapshot = ScheduledTaskSnapshot(tasks = listOf(task), runs = emptyList(), capturedAt = Instant.EPOCH),
                pendingConfirmations = emptyList(),
                firstTaskCreated = true,
                guideSkipped = true,
                dataRevision = 1L,
            ),
        )
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = flowOf(AppUpdateState())
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override val personas = flowOf(listOf(persona))
                override val mainSession = flowOf(mainSummary)
                override fun conversation(sessionId: String) = flowOf(Conversation())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(sessionId == mainSummary.id)
                override fun scheduledTaskUiState(sessionId: String, taskId: String?) = flowOf(uiState)
            }
            activity.viewModelStore.clear()
            activity.setContent {
                key(service, mode) {
                    ElymBotApp(
                        service, AppearanceMode.LIGHT, darkTheme = false, motionMode = mode,
                        onAppearanceModeChange = {},
                    )
                }
            }
        }

        val personaCard = hasText(persona.name) and hasClickAction()
        compose.waitUntil("[$phase] gallery persona card rendered", timeoutMillis = 5_000) {
            compose.onAllNodes(personaCard).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasText(label(R.string.elym_persona)) and heading).assertIsDisplayed()
        compose.onNode(personaCard).performClick()

        val chatMenu = compose.onNodeWithContentDescription(label(R.string.elym_chat_menu))
        compose.waitUntil("[$phase] chat menu visible", timeoutMillis = 5_000) {
            compose.onAllNodes(hasContentDescription(label(R.string.elym_chat_menu))).fetchSemanticsNodes().isNotEmpty()
        }
        chatMenu.assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.elym_scheduled_tasks)).assertIsDisplayed().performClick()
        compose.onNode(hasText(label(R.string.elym_scheduled_tasks)) and heading).assertIsDisplayed()

        compose.onNode(hasText(task.title) and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNode(hasText(label(R.string.elym_task_detail)) and heading).assertIsDisplayed()
        compose.onNodeWithText(task.prompt).assertIsDisplayed()

        compose.onNodeWithContentDescription(label(R.string.elym_back)).assertIsDisplayed().performClick()
        compose.onNode(hasText(label(R.string.elym_scheduled_tasks)) and heading).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.elym_task_detail)) and heading).assertDoesNotExist()
        compose.onNode(hasText(task.title) and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination() {
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val persona = PersonaCard(id = "p-main", name = "Test Persona")
        val mainSummary = ConversationSummary(id = "main-session", personaId = persona.id, title = persona.name)
        val createdTask = ScheduledTask(
            id = "task-late-create", revision = 1, title = "Late Created Task", prompt = "Run later",
            startLocalDateTime = LocalDateTime.parse("2030-01-01T09:00"), timeZoneId = "UTC",
            repeatRule = ScheduledTaskRepeatRule.Once, endCondition = ScheduledTaskEndCondition.Never,
            enabled = true, nextRunAt = Instant.parse("2030-01-01T09:00:00Z"),
            creationSource = ScheduledTaskCreationSource.APP,
            createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        val tasksAvailableFlow = MutableStateFlow(true)
        val uiStateFlow = MutableStateFlow<ScheduledTaskUiStateResult>(
            ScheduledTaskUiStateResult.Visible(
                ScheduledTaskUiState(
                    snapshot = ScheduledTaskSnapshot(tasks = emptyList(), runs = emptyList(), capturedAt = Instant.EPOCH),
                    pendingConfirmations = emptyList(),
                    firstTaskCreated = true,
                    guideSkipped = true,
                    dataRevision = 1L,
                ),
            ),
        )
        val createStarted = AtomicBoolean()
        val createFinished = AtomicBoolean()
        val createResult = CompletableDeferred<ScheduledTaskActionResult>()

        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = flowOf(AppUpdateState())
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override val personas = flowOf(listOf(persona))
                override val mainSession = flowOf(mainSummary)
                override fun conversation(sessionId: String) = flowOf(Conversation())
                override fun scheduledTasksAvailable(sessionId: String) = tasksAvailableFlow
                override fun scheduledTaskUiState(sessionId: String, taskId: String?) = uiStateFlow
                override suspend fun requestScheduledTaskAction(
                    sessionId: String,
                    requestId: String,
                    action: ScheduledTaskAction,
                ): ScheduledTaskActionResult {
                    createStarted.set(true)
                    return createResult.await().also { createFinished.set(true) }
                }
            }
            activity.viewModelStore.clear()
            activity.setContent {
                key(service) {
                    ElymBotApp(
                        service, AppearanceMode.LIGHT, darkTheme = false, motionMode = MotionMode.REDUCED,
                        onAppearanceModeChange = {},
                    )
                }
            }
        }

        val personaCard = hasText(persona.name) and hasClickAction()
        compose.waitUntil("[lateCreate] gallery persona card rendered", timeoutMillis = 5_000) {
            compose.onAllNodes(personaCard).fetchSemanticsNodes().size == 1
        }
        compose.onNode(personaCard).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.elym_scheduled_tasks)).performClick()
        compose.onNode(hasText(label(R.string.elym_scheduled_tasks)) and heading).assertIsDisplayed()

        compose.onNodeWithContentDescription(label(R.string.elym_task_new)).performClick()
        compose.onNode(hasContentDescription(label(R.string.elym_task_name)) and hasSetTextAction())
            .performTextInput(createdTask.title)
        compose.onNode(hasContentDescription(label(R.string.elym_prompt)) and hasSetTextAction())
            .performTextInput(createdTask.prompt)
        compose.onNodeWithText(label(R.string.elym_save)).performScrollTo().performClick()
        compose.waitUntil("create request starts", timeoutMillis = 5_000) { createStarted.get() }

        // Simulate leaving the scheduled tasks list while the async create request is still in flight.
        tasksAvailableFlow.value = false
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed()

        tasksAvailableFlow.value = true
        uiStateFlow.value = ScheduledTaskUiStateResult.Visible(
            ScheduledTaskUiState(
                snapshot = ScheduledTaskSnapshot(tasks = listOf(createdTask), runs = emptyList(), capturedAt = Instant.EPOCH),
                pendingConfirmations = emptyList(),
                firstTaskCreated = true,
                guideSkipped = true,
                dataRevision = 2L,
            ),
        )
        createResult.complete(ScheduledTaskActionResult.Saved(createdTask))
        compose.waitUntil("create request finishes", timeoutMillis = 5_000) { createFinished.get() }
        compose.waitForIdle()

        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.elym_task_detail)) and heading).assertDoesNotExist()
    }

    private fun label(resource: Int) = compose.activity.getString(resource)
}
