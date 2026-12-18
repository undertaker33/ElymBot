package com.elymbot.android

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.elymbot.android.session.*
import com.elymbot.android.ui.*
import com.elymbot.core.contract.*
import java.time.Instant
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class T04EntryFlowUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val install = ToolInstallationIdentity("fixture-platform", "instance")
    private val mainId = "fixture-main"

    private fun show(content: @Composable (ElymBotUiService) -> Unit) {
        compose.activityRule.scenario.onActivity { activity ->
            val delegate = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) { content(delegate) }
            }
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)
    private fun tap(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()

    @Test
    fun platformRequiresSelectionBeforeStartAndPluginDetailsReadBackSamePolicy() {
        val live = MutableStateFlow(PlatformAccountUiState(
            install, null, PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()), null, null, emptyList(),
        ))
        val plugin = InstalledPluginSummary(install.pluginId, "publisher", "1.0.0", true, PluginRuntimeAvailability.Active, false)
        val management = PluginManagementState(
            PluginTrustConfigurationStatus.Ready, restorationComplete = true,
            directoryStatus = PluginDistributionStatus.Ready, installed = listOf(plugin),
        )
        var details by mutableStateOf(false)
        show { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override val personas = flowOf(emptyList<PersonaCard>())
                    override fun pluginConfiguration(sessionId: String, pluginId: String) = flowOf<PluginConfigurationUiState?>(null)
                    override fun platformAccountSettings(sessionId: String, pluginId: String) = live
                    override suspend fun savePlatformAccountSettings(
                        sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                        expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                    ): PlatformUiActionResult {
                        check(installation == install && accountId == null && expectedRevision == null)
                        live.value = live.value.copy(policy = PlatformAccountPolicySnapshot(1, settings))
                        return PlatformUiActionResult.Completed
                    }
                    override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                        check(pluginId == install.pluginId && live.value.policy?.settings?.type == PlatformAccountType.SHARED)
                        live.value = live.value.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN))
                        return PlatformUiActionResult.Completed
                    }
                    override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult {
                        live.value = live.value.copy(accountId = "fixture-account", editingAccountId = "fixture-account",
                            runtime = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "fixture-account"))
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            if (details) {
                PluginDetailPage(model, install.pluginId, plugin.publisherId, management, true, {}, sessionId = mainId)
            } else {
                val connection = PlatformConnectionState(install.pluginId, true, PlatformAvailability.Active, live.value.runtime)
                PlatformPage(PlatformConnectionsState(true, true, listOf(connection)), true, 0.dp, {}, null, model, mainId)
            }
        }
        compose.onNodeWithText(install.pluginId).performScrollTo().performClick()
        tap(R.string.pa_begin)
        tap(R.string.pa_shared)
        tap(R.string.pa_login)
        compose.onNodeWithText("fixture-account").assertExists()
        compose.runOnIdle { details = true }
        tap(R.string.pa_settings)
        compose.onNodeWithText("fixture-account").assertExists()
        compose.onNodeWithText(label(R.string.pa_shared)).assertExists()
        tap(R.string.pa_host_page)
        compose.onNodeWithText(label(R.string.pa_manual)).assertIsSelected()
        compose.onNodeWithContentDescription(label(R.string.pa_idle)).assertIsOff()
    }

    @Test
    fun externalChatAllowsManualDeliveryWithoutOrdinaryComposer() = chat(false)

    @Test
    fun mainChatCancelDoesNotRouteOrdinaryTextExternally() = chat(true)

    private fun chat(main: Boolean) {
        val session = if (main) mainId else "fixture-external"
        val persona = PersonaCard(id = "fixture-persona", name = "Fixture")
        val inbound = ChatMessage(id = "source", text = "incoming", author = "actor")
        val target = MessageReference(MessageRoute("fixture-channel", "topic", "account", "actor", install,
            PlatformMessageScene.COMMENT, "post", "thread"), "comment")
        val conversation = MutableStateFlow(Conversation(messages = listOf(inbound), readOnly = !main))
        val manual = mutableListOf<MessageReference>()
        val ordinary = mutableListOf<String>()
        show { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun conversation(sessionId: String) = conversation
                    override fun manualReplyTarget(sessionId: String, messageId: String) =
                        flowOf(target.takeIf { messageId == inbound.id && sessionId == session })
                    override fun platformConversationHosting(sessionId: String, messageId: String) =
                        flowOf<PlatformConversationHostingState?>(null)
                    override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                    override suspend fun send(sessionId: String, text: String, image: Uri?) {
                        ordinary += text
                    }
                    override suspend fun sendManualReply(
                        sessionId: String, messageId: String, expectedTarget: MessageReference, text: String,
                    ): PlatformUiActionResult {
                        check(sessionId == session && messageId == inbound.id)
                        manual += expectedTarget
                        val delivered = ChatDeliveryTarget("delivery", "PLATFORM", "fixture-channel", "topic", "account",
                            ChatDeliveryStatus.Delivered, manual = true)
                        conversation.value = conversation.value.copy(messages = listOf(inbound,
                            ChatMessage("reply", text, assistant = true, deliveryTargets = listOf(delivered))))
                        return PlatformUiActionResult.Completed
                    }
                })
            }
            ChatPage(model, persona, session, "Chat", main, listOf(persona), {}, true, {}, {}, {}, {})
        }
        val replyAction = hasText(label(R.string.mr_reply)) and hasClickAction()
        compose.waitUntil(5000) { compose.onAllNodes(replyAction).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(replyAction).assertIsEnabled().performClick()
        compose.onNodeWithContentDescription(label(R.string.mr_text)).performScrollTo().performTextInput("manual-draft")
        if (main) {
            tap(R.string.elym_cancel)
            compose.onNodeWithContentDescription(label(R.string.elym_type_message)).performTextInput("local-only")
            compose.onNodeWithContentDescription(label(R.string.elym_send)).performClick()
            compose.runOnIdle {
                assertEquals(listOf("local-only"), ordinary)
                assertTrue(manual.isEmpty())
            }
        } else {
            tap(R.string.mr_send)
            compose.onNodeWithContentDescription(label(R.string.mr_text)).assertDoesNotExist()
            compose.onNodeWithText("manual-draft").assertExists()
            val manualAuthor = hasText(label(R.string.pc_manual)) and !hasClickAction()
            compose.onNode(manualAuthor).assertExists()
            compose.onNodeWithContentDescription(label(R.string.elym_type_message)).assertDoesNotExist()
            compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(target), manual)
                assertTrue(ordinary.isEmpty())
            }
        }
    }

    @Test
    fun englishReopenReadsResumedTaskAndFailedRunFromFreshSnapshot() {
        val resources = compose.activity.let { activity ->
            activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                setLocale(Locale.ENGLISH)
            }).resources
        }
        var task = ScheduledTask(
            "task", 4, "Fixture schedule", "fixture prompt", LocalDateTime.parse("2020-05-01T09:00"), "UTC",
            ScheduledTaskRepeatRule.Daily, ScheduledTaskEndCondition.Never, false, null,
            ScheduledTaskCreationSource.APP, Instant.EPOCH, Instant.EPOCH, ScheduledTaskState.COMPLETED,
            completedAt = Instant.EPOCH,
        )
        val failed = ScheduledTaskRunRecord(task.id, "previous", null, 3, null, Instant.EPOCH,
            ScheduledTaskRunOrigin.MANUAL, install, ScheduledTaskRunStatus.FAILED, Instant.EPOCH)
        val reads = mutableListOf<Long>()
        show { origin ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by origin {
                    override fun scheduledTaskMonitorOptions(sessionId: String) = flowOf(emptyList<PlatformMonitorOption>())
                    override fun scheduledTaskUiState(sessionId: String, taskId: String?): kotlinx.coroutines.flow.Flow<ScheduledTaskUiStateResult> {
                        if (taskId != null) reads += task.revision
                        val snapshot = ScheduledTaskSnapshot(Instant.EPOCH, listOf(task), listOf(failed))
                        return flowOf(ScheduledTaskUiStateResult.Visible(ScheduledTaskUiState(snapshot, emptyList(), true, true, task.revision)))
                    }
                    override suspend fun requestScheduledTaskAction(
                        sessionId: String, requestId: String, action: ScheduledTaskAction,
                    ): ScheduledTaskActionResult {
                        val draft = requireNotNull((action as ScheduledTaskAction.Resume).draft)
                        task = task.copy(state = ScheduledTaskState.RUNNING, enabled = true, completedAt = null,
                            revision = 5, startLocalDateTime = draft.startLocalDateTime)
                        return ScheduledTaskActionResult.Saved(task)
                    }
                })
            }
            CompositionLocalProvider(LocalResources provides resources) {
                var detail by remember { mutableStateOf(true) }
                if (detail) ScheduledTaskDetailPage(model, mainId, task.id, true, true) { detail = false }
                else ScheduledTasksPage(model, mainId, "owner", true, true, {}) { detail = true }
            }
        }
        compose.onNodeWithText("Reactivate").performScrollTo().performClick()
        compose.onNodeWithText(resources.getString(R.string.elym_save)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(5L, task.revision) }
        compose.onNodeWithContentDescription(resources.getString(R.string.elym_back)).performClick()
        compose.onNodeWithText(task.title).performScrollTo().performClick()
        compose.onNodeWithText("Running").assertExists()
        compose.onNodeWithText("Run failed").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(4L, 5L), reads) }
    }
}
