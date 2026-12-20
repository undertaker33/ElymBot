package com.elymbot.android

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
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
    private val ownerBindings = mutableListOf<String?>()

    @Test
    fun wechatOnlyWithoutMainOffersPersonaActivationAfterExit() {
        val mainId = mutableStateOf<String?>(null)
        var activations = 0
        val connections = PlatformConnectionsState(
            authorized = true,
            restorationComplete = true,
            connections = listOf(PlatformConnectionState(WechatPluginId, true, PlatformAvailability.Active)),
        )
        render {
            PlatformPage(
                state = connections, current = true, footerClearance = 0.dp,
                onQq = {}, onPlugins = null, sessionId = mainId.value,
                onActivatePersona = if (mainId.value == null) {
                    { activations++; mainId.value = "main" }
                } else null,
                onWechat = {},
            )
        }
        compose.onNodeWithText(text(R.string.pa_qq)).assertDoesNotExist()
        click(R.string.elym_guide_activate_persona)
        compose.onNodeWithText(text(R.string.wx_name)).assertExists()
        compose.onNodeWithText(text(R.string.pa_qq)).assertDoesNotExist()
        compose.runOnIdle { mainId.value = null }
        compose.onNodeWithText(text(R.string.pa_qq)).assertDoesNotExist()
        click(R.string.elym_guide_activate_persona)
        compose.runOnIdle { assertEquals(2, activations) }
    }

    private fun account(types: Set<PlatformAccountType>): MutableStateFlow<PlatformAccountUiState> {
        val state = MutableStateFlow(PlatformAccountUiState(
            installation, "account",
            PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account"),
            PlatformCapabilities(types, mapOf(PlatformMessageScene.COMMENT to PlatformSceneCapability(send = true))),
            PlatformAccountPolicySnapshot(7, settings), "owner",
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
                    override suspend fun bindPlatformOwner(
                        sessionId: String, installation: ToolInstallationIdentity, accountId: String, actorId: String?,
                    ): PlatformUiActionResult {
                        check(installation == state.value.installation && accountId == "account")
                        ownerBindings += actorId
                        state.value = state.value.copy(ownerActorId = actorId)
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            PlatformAccountSheet(model, agent, installation.pluginId) {}
        }
        return state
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
        compose.onNodeWithText(text(R.string.elym_cancel)).performClick()
        compose.onNodeWithText(text(R.string.pa_bot)).assertIsSelected()
        compose.onNodeWithText(text(R.string.elym_save)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saved.size) }
        click(R.string.pa_shared)
        val confirm = hasText(text(R.string.pa_confirm_switch)) and hasClickAction()
        compose.onNode(confirm).performClick()
        compose.runOnIdle {
            assertEquals(listOf(settings.copy(type = PlatformAccountType.SHARED) to false), saved)
        }
    }

    @Test
    fun genericBotOwnerBindingUsesUserIdAndSharedSkipsSeparateBinding() {
        val state = account(PlatformAccountType.entries.toSet())
        click(R.string.pa_owner)
        val field = compose.onNodeWithContentDescription(text(R.string.pa_owner_user_id))
        field.assertIsDisplayed()
        compose.onNodeWithText(text(R.string.pa_owner_qq_id)).assertDoesNotExist()
        compose.onNodeWithText("owner").assertIsDisplayed()
        field.performTextReplacement("account")
        compose.onNodeWithText(text(R.string.elym_invalid_input)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.pa_replace)).assertIsNotEnabled()
        field.performTextReplacement("bad id")
        compose.onNodeWithText(text(R.string.elym_invalid_input)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.pa_replace)).assertIsNotEnabled()
        val longId = "u".repeat(160)
        field.performTextReplacement(longId)
        compose.onNodeWithText(text(R.string.elym_invalid_input)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.pa_replace)).assertIsEnabled()
        field.performScrollTo().performTextReplacement("user_new-2")
        compose.onNodeWithText(text(R.string.elym_invalid_input)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.pa_replace)).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("user_new-2").assertIsDisplayed()
        compose.onNodeWithText("owner").assertDoesNotExist()
        click(R.string.pa_unbind)
        compose.onNodeWithText(text(R.string.pa_unbind_warning)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.elym_cancel)).performClick()
        compose.onNodeWithText("user_new-2").assertIsDisplayed()
        click(R.string.pa_unbind)
        compose.onNode(
            hasText(text(R.string.pa_unbind)) and hasClickAction() and
                hasAnyAncestor(hasAnyDescendant(hasText(text(R.string.pa_unbind_warning)))),
        ).performClick()
        compose.onNodeWithText(text(R.string.pa_unbound)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("user_new-2", null), ownerBindings) }
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.runOnIdle {
            state.value = state.value.copy(
                policy = PlatformAccountPolicySnapshot(8, settings.copy(type = PlatformAccountType.SHARED)),
            )
        }
        compose.onNodeWithText(text(R.string.pa_current)).assertExists()
        compose.onNodeWithText(text(R.string.pa_owner)).assertIsNotEnabled()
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
    fun legacyPauseAndCompletedTaskReactivationRetainOldFailure() {
        val labels = mapOf(
            ScheduledTaskState.RUNNING to R.string.elym_task_enabled,
            ScheduledTaskState.PAUSED to R.string.elym_task_paused,
            ScheduledTaskState.DEPENDENCY_MISSING to R.string.elym_task_paused,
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
        for (label in labels.values.distinct()) {
            val chip = compose.onNode(hasText(text(label)) and button and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            chip.performScrollTo().performClick().assertIsSelected()
            tasks.forEach { task ->
                val row = compose.onNodeWithText(task.title)
                if (labels[task.state] == label) row.assertExists() else row.assertDoesNotExist()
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
    fun adviceInChinese() = advice(Locale.SIMPLIFIED_CHINESE)

    @Test
    fun adviceInEnglish() = advice(Locale.ENGLISH)

    private fun advice(locale: Locale) {
        val context = compose.activity
        val resources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(locale) },
        ).resources
        render {
            CompositionLocalProvider(LocalResources provides resources) {
                PlatformPerformanceSheet {}
            }
        }
        for (label in listOf(R.string.pa_processor, R.string.pa_memory, R.string.pa_simultaneous)) {
            compose.onNodeWithText(resources.getString(label), useUnmergedTree = true).assertExists()
        }
        for ((processor, gb, count) in listOf(
            Triple(R.string.pa_chip_6_gen_1, 6, 1),
            Triple(R.string.pa_chip_7_plus_gen_2, 8, 2),
            Triple(R.string.pa_chip_8_gen_2, 12, 3),
            Triple(R.string.pa_chip_8_elite_gen_5, 16, 6),
        )) {
            compose.onNode(
                hasText(resources.getString(processor)) and
                    hasText(resources.getString(R.string.pa_memory_gb, gb)) and
                    hasText(resources.getQuantityString(R.plurals.pa_platform_count, count, count)),
            ).assertExists()
        }
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }
}
