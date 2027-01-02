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
import kotlinx.coroutines.flow.onEach
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class T04PlatformUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val installation = ToolInstallationIdentity("test-platform", "fixture")
    private val agent = "main"
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun stoppedWechatStartsForBothUnlinkedAndLinkedAccounts() {
        val phase = mutableStateOf(PlatformRuntimePhase.STOPPED)
        fun account(linked: Boolean) = PlatformAccountUiState(
            installation = ToolInstallationIdentity(WechatPluginId, "fixture"),
            accountId = if (linked) "account" else null,
            runtime = PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            capabilities = PlatformCapabilities(),
            policy = null,
            ownerActorId = if (linked) "owner" else null,
            automaticOwner = linked,
        )
        val accounts = MutableStateFlow<PlatformAccountUiState?>(account(false))
        val observed = java.util.concurrent.atomic.AtomicReference<PlatformAccountUiState?>()
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val refreshes = java.util.concurrent.atomic.AtomicInteger()
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun platformAccountSettings(sessionId: String, pluginId: String) =
                        accounts.onEach { observed.set(it) }
                    override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                        starts.incrementAndGet()
                        phase.value = PlatformRuntimePhase.CONNECTED
                        return PlatformUiActionResult.Completed
                    }
                    override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult {
                        refreshes.incrementAndGet()
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            val connection = PlatformConnectionState(
                WechatPluginId, true, PlatformAvailability.Active, PlatformRuntimeState(phase.value),
            )
            WechatPlatformPage(model, "main", connection, true, {}, {})
        }
        compose.waitUntil(5_000) { observed.get() != null && observed.get()?.automaticOwner == false }
        compose.waitForIdle()
        click(R.string.wx_scan)
        compose.onNodeWithText(text(R.string.pa_stop)).assertExists()
        assertEquals(1, starts.get())
        assertEquals(0, refreshes.get())
        compose.runOnIdle {
            accounts.value = account(true)
            phase.value = PlatformRuntimePhase.STOPPED
        }
        compose.waitUntil(5_000) { observed.get()?.automaticOwner == true }
        compose.waitForIdle()
        click(R.string.wx_resume)
        compose.onNodeWithText(text(R.string.pa_stop)).assertExists()
        assertEquals(2, starts.get())
        assertEquals(0, refreshes.get())
    }

    @Test
    fun failedWechatScansDirectlyAndConnectedDoesNotStartAgain() {
        val phase = mutableStateOf(PlatformRuntimePhase.FAILED)
        val accounts = MutableStateFlow<PlatformAccountUiState?>(null)
        var starts = 0
        var refreshes = 0
        fun account(linked: Boolean) = PlatformAccountUiState(
            installation = ToolInstallationIdentity(WechatPluginId, "fixture"),
            accountId = if (linked) "account" else null,
            runtime = PlatformRuntimeState(PlatformRuntimePhase.FAILED),
            capabilities = PlatformCapabilities(),
            policy = null,
            ownerActorId = if (linked) "owner" else null,
            automaticOwner = linked,
        )
        accounts.value = account(false)
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun platformAccountSettings(sessionId: String, pluginId: String) = accounts
                    override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                        starts++
                        phase.value = PlatformRuntimePhase.CONNECTED
                        return PlatformUiActionResult.Completed
                    }
                    override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult {
                        refreshes++
                        phase.value = PlatformRuntimePhase.CONNECTED
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            val connection = PlatformConnectionState(
                WechatPluginId, true, PlatformAvailability.Active,
                PlatformRuntimeState(phase.value, failure = if (phase.value == PlatformRuntimePhase.FAILED) {
                    PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                } else null),
            )
            WechatPlatformPage(model, "main", connection, true, {}, {})
        }
        for (linked in listOf(false, true)) {
            compose.runOnIdle {
                accounts.value = account(linked)
                phase.value = PlatformRuntimePhase.FAILED
            }
            compose.onNodeWithText(text(R.string.wx_rejected)).assertExists()
            click(R.string.wx_scan)
            compose.onNodeWithText(text(R.string.pa_stop)).assertExists()
            compose.onNodeWithText(text(R.string.wx_scan)).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(0, starts)
                assertEquals(if (linked) 2 else 1, refreshes)
            }
        }
    }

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

    @Test
    fun wechatRuntimeStatesNeverShowQqInListOrDetail() {
        val phase = mutableStateOf(PlatformRuntimePhase.STARTING)
        val detail = mutableStateOf(false)
        val availability = mutableStateOf(PlatformAvailability.Active)
        val plugin = mutableStateOf(WechatPluginId)
        render { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun platformAccountSettings(sessionId: String, pluginId: String) =
                        flowOf<PlatformAccountUiState?>(null)
                })
            }
            val connection = PlatformConnectionState(
                plugin.value, true, availability.value, PlatformRuntimeState(
                    phase.value,
                    failure = if (phase.value == PlatformRuntimePhase.FAILED) {
                        PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, true)
                    } else null,
                ),
            )
            if (detail.value) {
                WechatPlatformPage(model, "main", connection, true, {}, {})
            } else {
                PlatformPage(PlatformConnectionsState(true, true, listOf(connection)), true, 0.dp, {}, null)
            }
        }
        val phases = listOf(
            PlatformRuntimePhase.STARTING to R.string.elym_platform_starting,
            PlatformRuntimePhase.CONNECTING to R.string.pa_connecting,
            PlatformRuntimePhase.STOPPING to R.string.elym_platform_stopping,
            PlatformRuntimePhase.FAILED to R.string.pa_failed,
        )
        fun assertNoQq() {
            for (id in listOf(R.string.elym_qq_starting, R.string.elym_qq_connecting,
                R.string.elym_qq_stopping, R.string.elym_qq_failed, R.string.elym_qq_connect_failed)) {
                compose.onAllNodesWithText(text(id)).assertCountEquals(0)
            }
        }
        for (showDetail in listOf(false, true)) {
            compose.runOnIdle { detail.value = showDetail }
            for ((runtimePhase, label) in phases) {
                compose.runOnIdle { phase.value = runtimePhase }
                compose.onAllNodesWithText(text(label)).assertAny(hasText(text(label)))
                if (showDetail && runtimePhase == PlatformRuntimePhase.FAILED) {
                    compose.onNodeWithText(text(R.string.wx_failed)).assertExists()
                }
                assertNoQq()
            }
            compose.runOnIdle { phase.value = PlatformRuntimePhase.STOPPED }
            val stopped = if (showDetail) R.string.wx_offline else R.string.elym_stopped
            compose.onAllNodesWithText(text(stopped)).assertAny(hasText(text(stopped)))
            assertNoQq()
            compose.runOnIdle { availability.value = PlatformAvailability.Unavailable }
            compose.onAllNodesWithText(text(R.string.wx_unavailable)).assertAny(hasText(text(R.string.wx_unavailable)))
            assertNoQq()
            compose.runOnIdle { availability.value = PlatformAvailability.Active }
        }
        compose.runOnIdle {
            detail.value = false
            plugin.value = QqPluginId
            phase.value = PlatformRuntimePhase.FAILED
        }
        compose.onAllNodesWithText(text(R.string.elym_qq_failed)).assertAny(hasText(text(R.string.elym_qq_failed)))
        compose.runOnIdle { phase.value = PlatformRuntimePhase.STARTING }
        compose.onAllNodesWithText(text(R.string.elym_qq_starting)).assertAny(hasText(text(R.string.elym_qq_starting)))
    }

    @Test
    fun batchFailuresUseTheSelectedPlatformsLabels() {
        render {
            PlatformBatchFeedbackBanner(
                PlatformBatchActionResult(
                    PlatformBatchAction.Start,
                    listOf(
                        PlatformBatchActionOutcome.Failed(WechatPluginId, PlatformUiFailure.RuntimeFailure),
                        PlatformBatchActionOutcome.Failed(QqPluginId, PlatformUiFailure.InvalidBinding),
                        PlatformBatchActionOutcome.Failed(null, PlatformUiFailure.UnauthorizedSession),
                    ),
                ),
                selectionFailure = null,
                onDismiss = {},
            )
        }
        val wechat = compose.activity.getString(R.string.elym_platform_batch_failed, text(R.string.wx_name), text(R.string.wx_failed))
        val qq = compose.activity.getString(R.string.elym_platform_batch_failed, text(R.string.pa_qq), text(R.string.qq_type_required))
        compose.onNodeWithText(wechat).assertExists()
        compose.onNodeWithText(qq).assertExists()
        compose.onNodeWithText(text(R.string.elym_unavailable)).assertExists()
        compose.onAllNodesWithText(text(R.string.elym_qq_unavailable)).assertCountEquals(0)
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
        compose.onNodeWithText(compose.activity.getString(R.string.mr_destination, text(R.string.mr_external_platform),
            compose.activity.getString(R.string.mr_comment, "").trim())).assertExists()
        compose.onAllNodesWithText("thread", substring = true).assertCountEquals(0)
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
