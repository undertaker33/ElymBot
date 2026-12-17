package com.elymbot.android

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.session.*
import com.elymbot.android.ui.*
import com.elymbot.core.contract.*
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class T04PlatformUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val installation = ToolInstallationIdentity("test-platform", "fixture")
    private val agent = "main"
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun text(id: Int) = compose.activity.getString(id)
    private fun click(id: Int) = compose.onNodeWithText(text(id)).performScrollTo().performClick()
    private fun render(content: @Composable (ElymBotUiService) -> Unit) {
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) { content(origin) }
            }
        }
    }

    private val settings = platformAccountDefaults(PlatformAccountType.BOT).copy(
        rules = PlatformAdmissionRules(users = setOf("contact-a"), groups = setOf("group:b")),
    )
    private val saved = mutableListOf<Pair<PlatformAccountSettings, Boolean>>()

    private fun account(types: Set<PlatformAccountType>) {
        val state = MutableStateFlow(PlatformAccountUiState(
            installation, "account",
            PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account"),
            PlatformCapabilities(types, mapOf(PlatformMessageScene.COMMENT to PlatformSceneCapability(send = true))),
            PlatformAccountPolicySnapshot(7, settings), "owner", emptyList(),
        ))
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override val personas = flowOf(emptyList<PersonaCard>())
                    override fun platformAccountSettings(sessionId: String, pluginId: String) = state
                    override suspend fun savePlatformAccountSettings(
                        sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                        expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                    ): PlatformUiActionResult {
                        check(installation == state.value.installation && accountId == "account" && expectedRevision == 7L)
                        saved += settings to confirmPublicFull
                        val effective = if (confirmPublicFull) settings.copy(
                            publicContext = PlatformPublicContext.FullMain(PlatformOwnerIdentity(installation, "account", "owner")),
                        ) else settings
                        state.value = state.value.copy(policy = PlatformAccountPolicySnapshot(8, effective))
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            PlatformAccountSheet(model, agent, installation.pluginId) {}
        }
    }

    @Test
    fun singleIdentityRequiresExplicitPublicConfirmation() {
        account(setOf(PlatformAccountType.BOT))
        compose.onNodeWithText(text(R.string.pa_bot)).assertHasNoClickAction()
        compose.onNodeWithText(text(R.string.pa_shared)).assertDoesNotExist()
        click(R.string.pa_public)
        compose.onNodeWithText(text(R.string.pa_restricted)).assertIsSelected()
        click(R.string.pa_full)
        compose.onNodeWithText(text(R.string.pa_full_warning)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.elym_cancel)).performClick()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText(text(R.string.pa_restricted)).assertIsSelected()
        click(R.string.pa_full)
        val confirm = hasText(text(R.string.pa_full)) and hasClickAction() and
            hasAnyAncestor(hasAnyDescendant(hasText(text(R.string.pa_full_warning))))
        compose.onNode(confirm).performClick()
        compose.runOnIdle { assertEquals(listOf(settings to true), saved) }
        click(R.string.pa_public)
        compose.onNodeWithText(text(R.string.pa_full)).assertIsSelected()
    }

    @Test
    fun switchingAccountTypePreservesAllowlistWithoutApplyingDefaults() {
        account(PlatformAccountType.entries.toSet())
        click(R.string.pa_type)
        click(R.string.pa_shared)
        compose.onNodeWithText(text(R.string.pa_shared)).assertIsSelected()
        click(R.string.pa_defaults)
        compose.onNodeWithText(text(R.string.pa_reset_warning)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.elym_cancel)).performClick()
        click(R.string.elym_save)
        val confirm = hasText(text(R.string.elym_save)) and hasClickAction() and
            hasAnyAncestor(hasAnyDescendant(hasText(text(R.string.pa_change_warning))))
        compose.onNode(confirm).performClick()
        compose.runOnIdle {
            assertEquals(listOf(settings.copy(type = PlatformAccountType.SHARED) to false), saved)
        }
    }

    @Test
    fun rejectedReplyKeepsDraftAndUnknownResultBlocksResubmission() {
        val target = MessageReference(
            MessageRoute("platform", "topic", "account", installationIdentity = installation,
                scene = PlatformMessageScene.COMMENT, contentId = "post", threadId = "thread"),
            "comment",
        )
        val calls = mutableListOf<MessageReference>()
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun manualReplyTarget(sessionId: String, messageId: String) = flowOf(target)
                    override fun platformConversationHosting(sessionId: String, messageId: String) =
                        flowOf<PlatformConversationHostingState?>(null)
                    override suspend fun sendManualReply(
                        sessionId: String, messageId: String, expectedTarget: MessageReference, text: String,
                    ): PlatformUiActionResult {
                        calls += expectedTarget
                        if (calls.size == 1) return PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
                        error("unconfirmed")
                    }
                })
            }
            ManualReplySheet(model, agent, ManualReplySelection("inbound", target)) {}
        }
        compose.onNodeWithText("thread", substring = true).assertExists()
        compose.onNodeWithContentDescription(text(R.string.mr_text)).performScrollTo().performTextInput("draft")
        click(R.string.mr_send)
        compose.onNodeWithText(text(PlatformUiFailure.InvalidBinding.label)).assertExists()
        compose.onNodeWithText("draft").assertExists()
        click(R.string.mr_send)
        compose.onNodeWithText(text(R.string.mr_unknown)).assertExists()
        compose.onNodeWithText(text(R.string.mr_send)).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(target, target), calls) }
    }

    @Test
    fun fourFiltersAndCompletedTaskReactivationRetainOldFailure() {
        val labels = mapOf(
            ScheduledTaskState.RUNNING to R.string.elym_task_enabled,
            ScheduledTaskState.PAUSED to R.string.elym_task_paused,
            ScheduledTaskState.DEPENDENCY_MISSING to R.string.task_missing,
            ScheduledTaskState.COMPLETED to R.string.elym_task_ended,
        )
        val tasks = labels.keys.map { state ->
            ScheduledTask(
                state.name, 3, "task-${state.name}", "prompt-${state.name}",
                LocalDateTime.parse("2020-01-01T09:00"), "UTC", ScheduledTaskRepeatRule.Daily,
                ScheduledTaskEndCondition.Never, state == ScheduledTaskState.RUNNING, null,
                ScheduledTaskCreationSource.APP, Instant.EPOCH, Instant.EPOCH, state,
                completedAt = Instant.EPOCH.takeIf { state == ScheduledTaskState.COMPLETED },
                dependencyReason = "missing-source".takeIf { state == ScheduledTaskState.DEPENDENCY_MISSING },
            )
        }
        val completed = tasks.single { it.state == ScheduledTaskState.COMPLETED }
        val run = ScheduledTaskRunRecord(
            completed.id, "old-failure", null, 2, null, Instant.EPOCH, ScheduledTaskRunOrigin.MANUAL,
            installation, ScheduledTaskRunStatus.FAILED, Instant.EPOCH,
        )
        val snapshot = ScheduledTaskSnapshot(Instant.EPOCH, tasks, listOf(run))
        val initial = ScheduledTaskUiState(snapshot, emptyList(), true, true, 1)
        val updates = MutableStateFlow(ScheduledTaskUiStateResult.Visible(initial))
        val actions = mutableListOf<ScheduledTaskAction>()
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun scheduledTaskUiState(sessionId: String, taskId: String?) = updates
                    override fun scheduledTaskMonitorOptions(sessionId: String) = flowOf(emptyList<PlatformMonitorOption>())
                    override suspend fun requestScheduledTaskAction(
                        sessionId: String, requestId: String, action: ScheduledTaskAction,
                    ): ScheduledTaskActionResult {
                        actions += action
                        val next = requireNotNull((action as ScheduledTaskAction.Resume).draft)
                        val resumed = completed.copy(
                            enabled = true, state = ScheduledTaskState.RUNNING, completedAt = null,
                            startLocalDateTime = next.startLocalDateTime, revision = 4,
                        )
                        updates.value = ScheduledTaskUiStateResult.Visible(initial.copy(
                            snapshot = snapshot.copy(tasks = listOf(resumed)), dataRevision = 2,
                        ))
                        return ScheduledTaskActionResult.Saved(resumed)
                    }
                })
            }
            var detail by remember { mutableStateOf<String?>(null) }
            val selected = detail
            if (selected == null) {
                ScheduledTasksPage(model, agent, "owner", true, true, {}) { detail = it }
            } else {
                ScheduledTaskDetailPage(model, agent, selected, true, true) { detail = null }
            }
        }
        for ((state, label) in labels) {
            val chip = compose.onNode(hasText(text(label)) and button and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            chip.performScrollTo().performClick().assertIsSelected()
            tasks.forEach { task ->
                val row = compose.onNodeWithText(task.title)
                if (task.state == state) row.assertExists() else row.assertDoesNotExist()
            }
        }
        compose.onNodeWithText(completed.title).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.elym_task_run_failed)).performScrollTo().assertIsDisplayed()
        click(R.string.task_restart)
        compose.onNodeWithContentDescription(text(R.string.elym_task_start_date)).assertExists()
        click(R.string.elym_save)
        compose.runOnIdle {
            val resumed = actions.single() as ScheduledTaskAction.Resume
            assertEquals(completed.id, resumed.taskId)
            assertEquals(completed.revision, resumed.expectedRevision)
            assertTrue(requireNotNull(resumed.draft).startLocalDateTime.isAfter(LocalDateTime.now(ZoneOffset.UTC)))
        }
        compose.onNodeWithText(text(R.string.elym_task_enabled)).assertExists()
        compose.onNodeWithText(text(R.string.elym_task_run_failed)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun estimatesInChinese() = estimates(Locale.SIMPLIFIED_CHINESE)

    @Test
    fun estimatesInEnglish() = estimates(Locale.ENGLISH)

    private fun estimates(locale: Locale) {
        val context = compose.activity
        val resources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(locale) },
        ).resources
        val capacities = listOf(
            PlatformDeviceCapacity(2, 1L shl 30, 2L shl 30, true) to R.string.pa_low,
            PlatformDeviceCapacity(4, 3L shl 30, 6L shl 30, false) to R.string.pa_middle,
            PlatformDeviceCapacity(8, 5L shl 30, 9L shl 30, false) to R.string.pa_high,
        )
        val current = mutableIntStateOf(0)
        render { origin ->
            CompositionLocalProvider(LocalResources provides resources) {
                key(current.intValue) {
                    val capacity = capacities[current.intValue].first
                    val estimate = recommendPlatformConcurrency(capacity)
                    val service = remember {
                        object : ElymBotUiService by origin {
                            override fun platformDeviceRecommendation(sessionId: String) =
                                flowOf(PlatformDeviceUiState(capacity, estimate, null, estimate.limits))
                        }
                    }
                    PlatformPerformanceSheet(service, agent, emptySet(), emptySet()) {}
                }
            }
        }
        capacities.forEachIndexed { index, (capacity, tier) ->
            compose.runOnIdle { current.intValue = index }
            val label = resources.getString(R.string.pa_estimate, resources.getString(tier),
                capacity.cpuCores, capacity.availableMemoryBytes / 1048576L)
            compose.onNodeWithText(label).assertExists()
            val limits = recommendPlatformConcurrency(capacity).limits
            for ((field, value) in listOf(
                R.string.pa_weight to limits.onlineWeight,
                R.string.pa_sessions to limits.sessions,
                R.string.pa_requests to limits.modelRequests,
            )) {
                compose.onNodeWithContentDescription(resources.getString(field))
                    .assert(hasSetTextAction()).assertTextContains(value.toString())
            }
        }
    }
}
