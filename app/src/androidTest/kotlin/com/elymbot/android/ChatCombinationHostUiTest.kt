package com.elymbot.android

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.session.PlatformMessageNotificationProducerTest
import com.elymbot.android.session.QqHistoryScopeResolver
import com.elymbot.android.session.PlatformInboundRuntimeAccess
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatCombinationHostUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun controlsFollowRealHostAndStopReturnsToIdle() = runBlocking {
        val gateway = ScriptedGateway()
        val fixture = fixture(gateway)
        val session = fixture.main
        try {
            mount(fixture.service, session)
            action(R.string.elym_send).assertIsDisplayed()
            val input = action(R.string.elym_type_message)
            input.performTextInput("Original request")
            action(R.string.elym_send).performClick()
            withTimeout(15_000) { gateway.requests.receive() }
            waitAction(R.string.elym_pause_turn)
            compose.onNodeWithText(label(R.string.elym_chat_typing)).assertIsDisplayed()
            action(R.string.elym_pause_turn).performClick()
            waitAction(R.string.elym_resume_turn)
            compose.onNodeWithText(label(R.string.elym_chat_paused)).assertIsDisplayed()
            compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
            action(R.string.elym_resume_turn).performClick()
            withTimeout(15_000) { gateway.requests.receive() }
            waitAction(R.string.elym_pause_turn)
            action(R.string.elym_pause_turn).performClick()
            waitAction(R.string.elym_resume_turn)
            input.performTextReplacement("Change direction")
            action(R.string.elym_steer_resume_send).assertIsEnabled().performClick()
            val steered = withTimeout(15_000) { gateway.requests.receive() }
            assertTrue(steered.messages.any { message ->
                message.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("Change direction") }
            })
            waitAction(R.string.elym_pause_turn)
            compose.onNodeWithText("Change direction").assertIsDisplayed()
            action(R.string.elym_stop).performClick()
            waitAction(R.string.elym_send)
            compose.onAllNodesWithContentDescription(label(R.string.elym_stop)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.elym_chat_paused)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.elym_chat_waiting_answer)).assertCountEquals(0)
            assertEquals(1, fixture.db.turnDao().observeForSession(session).first().size)
            val projected = withTimeout(15_000) { fixture.service.conversation(session).first { !it.generating } }
            assertEquals(1, projected.messages.count { it.text == "Change direction" })
        } finally {
            unmount()
            fixture.close()
        }
    }

    @Test
    fun queuedMemberAndOfflineImageAppearAsOrdinaryMessages() = runBlocking<Unit> {
        val png = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val identity = ToolInstallationIdentity("qq", "installation")
        val handle = NumericQqHandle(
            PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                QqPlatformSettings(
                    whitelistEnabled = true, allowedPrivateUserIds = setOf("10"),
                    allowedGroupIds = setOf("100"), publicGroupHistoryGroupIds = setOf("100"),
                ),
                mapOf("image" to png),
            ),
        )
        val access = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
        val runtime = HoldingRuntime()
        val fixture = fixture(ScriptedGateway(), runtime, access)
        try {
            val sink = fixture.service.HostPlatformInboundSink(identity, "qq", handle.state)
            fun envelope(id: String, actor: String, group: Boolean = false, trigger: Boolean = true, image: Boolean = false): PlatformInboundEnvelope {
                val origin = MessageRoute("qq", if (group) "group:100:member:" + actor else "private:" + actor, "123456", actor)
                val target = if (group) MessageRoute("qq", "group:100", "123456", actor) else origin
                val segments = if (image) listOf(
                    AgentMessageSegment.Text("Photo caption"),
                    AgentMessageSegment.Image(MediaResourceReference("image", "image/png")),
                ) else listOf(AgentMessageSegment.Text(id))
                return PlatformInboundEnvelope(
                    AgentMessage(messageId = id, origin = origin, target = if (trigger) target else null, segments = segments),
                    if (trigger) PlatformInboundProcessing.TRIGGER_AGENT else PlatformInboundProcessing.CONTEXT_ONLY,
                    if (group) PlatformHistoryVisibility.GROUP_MEMBER else PlatformHistoryVisibility.PRIVATE,
                )
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("private seed", "10")))
            val seed = withTimeout(15_000) { runtime.requests.receive() }
            seed.release.complete(Unit)
            withTimeout(15_000) {
                while (fixture.db.turnDao().latest(seed.request.sessionId)?.status != "COMPLETED") delay(10)
            }
            val revision = QqHistoryScopeResolver(
                identity, fixture.db, { it == identity }, handle.state, handle.settings,
            ) { conversation, actor, visibility, settings ->
                when (visibility) {
                    "PRIVATE" -> conversation == "private:" + actor && actor in settings.allowedPrivateUserIds
                    "GROUP_PUBLIC" -> conversation == "group:100" && "100" in settings.publicGroupHistoryGroupIds
                    else -> false
                }
            }.historyScopeSnapshot().policyRevision
            assertEquals(
                PlatformInboundResult.Accepted,
                sink.accept(envelope("offline image", "10", trigger = false, image = true), PlatformInboundSource.BACKFILL, revision),
            )
            val inbox = requireNotNull(fixture.db.platformRouteDao().getInbound("qq", "qq", "123456", "private:10", "offline image"))
            val imageConversation = withTimeout(15_000) {
                fixture.service.conversation(seed.request.sessionId).first { c ->
                    c.messages.any { it.id == "platform-context:" + inbox.id }
                }
            }
            val imageMessage = imageConversation.messages.single { it.id == "platform-context:" + inbox.id }
            assertEquals("Photo caption", imageMessage.text)
            val uri = requireNotNull(imageMessage.image)
            val context = ApplicationProvider.getApplicationContext<Context>()
            assertArrayEquals(png, requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("private follow-up", "10")))
            val followUp = withTimeout(15_000) { runtime.requests.receive() }
            val contextText = followUp.request.supplementalContext.flatMap { it.messages }.joinToString { it.text }
            assertTrue(contextText.contains("locator="))
            assertTrue(contextText.contains("Image description"))
            val ready = withTimeout(15_000) {
                fixture.service.conversation(seed.request.sessionId).first { c ->
                    c.messages.any { it.id == "platform-context:" + inbox.id && it.image != null } &&
                        c.messages.any { it.text == "private follow-up" }
                }
            }
            assertEquals("Photo caption", ready.messages.single { it.id == "platform-context:" + inbox.id }.text)
            mount(fixture.service, seed.request.sessionId)
            showMessage("Photo caption", "private follow-up", showImage = true)
            compose.onAllNodesWithText("description:", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("Image description", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("locator=", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("1 queued", substring = true).assertCountEquals(0)
            followUp.release.complete(Unit)

            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("first member", "1", group = true)))
            val first = withTimeout(15_000) { runtime.requests.receive() }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("second member", "2", group = true)))
            val queued = requireNotNull(fixture.db.platformRouteDao().getInbound("qq", "qq", "123456", "group:100:member:2", "second member"))
            assertEquals("QUEUED", queued.status)
            assertTrue(runtime.requests.tryReceive().isFailure)
            first.release.complete(Unit)
            val second = withTimeout(15_000) { runtime.requests.receive() }
            assertEquals(queued.sessionId, second.request.sessionId)
            second.release.complete(Unit)
            withTimeout(15_000) {
                while (fixture.db.turnDao().latest(queued.sessionId)?.status != "COMPLETED") delay(10)
            }
            val queuedConversation = withTimeout(15_000) {
                fixture.service.conversation(queued.sessionId).first { c -> c.messages.any { it.text == "second member" } }
            }
            assertEquals(listOf("second member"), queuedConversation.messages.map { it.text })
            assertTrue(queuedConversation.messages.none { it.text.contains("locator=") || it.text.contains("description:") })
            mount(fixture.service, queued.sessionId)
            showMessage("second member")
            compose.onAllNodesWithText("locator=", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("description:", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("1 queued", substring = true).assertCountEquals(0)
        } finally {
            unmount()
            fixture.close()
        }
    }

    private fun mount(service: ElymBotSessionService, session: String) {
        val persona = PersonaCard(id = "test-persona", name = "Test")
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model, persona = persona, id = session, title = persona.name,
                        main = true, personas = listOf(persona), back = {}, current = true,
                        onSessions = {}, onEdit = {}, onDelete = {}, onRename = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun label(resource: Int) = compose.activity.getString(resource)

    private fun showMessage(text: String, readyText: String = text, showImage: Boolean = false) {
        val attachment = label(R.string.elym_attachment)
        var stage = "waiting for rendered conversation"
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText(readyText).fetchSemanticsNodes().isNotEmpty()
            }
            stage = "scrolling to message"
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
            stage = "checking message visibility"
            compose.onNodeWithText(text).assertIsDisplayed()
            if (showImage) {
                stage = "waiting for image rendering"
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription(attachment).fetchSemanticsNodes().isNotEmpty()
                }
                stage = "scrolling to image"
                compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(attachment))
                stage = "checking image visibility"
                compose.onNodeWithContentDescription(attachment).assertIsDisplayed()
            }
        } catch (failure: Exception) {
            throw AssertionError(messageDisplayDiagnostic(stage, text, readyText, attachment))
        } catch (failure: AssertionError) {
            throw AssertionError(messageDisplayDiagnostic(stage, text, readyText, attachment))
        }
    }

    private fun messageDisplayDiagnostic(stage: String, text: String, readyText: String, attachment: String): String {
        val targetCount = compose.onAllNodesWithText(text).fetchSemanticsNodes().size
        val readyCount = compose.onAllNodesWithText(readyText).fetchSemanticsNodes().size
        val imageCount = compose.onAllNodesWithContentDescription(attachment).fetchSemanticsNodes().size
        val timelineCount = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size
        return "Chat display failed at ${stage}; targetNodes=${targetCount}, readyNodes=${readyCount}, imageNodes=${imageCount}, scrollNodes=${timelineCount}"
    }

    private fun unmount() {
        compose.activityRule.scenario.onActivity { activity -> activity.setContent {} }
        compose.waitForIdle()
    }

    private fun action(resource: Int) = compose.onNodeWithContentDescription(label(resource))
    private fun waitAction(resource: Int) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(label(resource)).fetchSemanticsNodes().isNotEmpty()
        }
        action(resource).assertIsDisplayed()
    }

    private class ScriptedGateway : ModelGateway {
        val requests = Channel<ModelRequest>(Channel.UNLIMITED)
        override suspend fun listModels(serviceId: String): List<String> = emptyList()
        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model, CapabilityStatus.SUPPORTED, CapabilityStatus.SUPPORTED, CapabilityStatus.SUPPORTED,
        )
        override suspend fun complete(request: ModelRequest): ModelResponse {
            if (request.messages.last().content.any { it is ModelContentPart.Image }) {
                return ModelResponse("Image description", ModelFinishReason.STOP)
            }
            requests.send(request)
            awaitCancellation()
        }
    }

    private data class Held(val request: AgentRequest, val release: CompletableDeferred<Unit>)
    private class NumericQqHandle(private val delegate: PlatformMessageNotificationProducerTest.FakeQqPlatformHandle) :
        PlatformPluginHandle by delegate, QqPlatformSettingsHandle by delegate {
        override val toolDeclarations get() = emptyList<com.elymbot.core.contract.PluginToolDeclaration>()
        override val state = MutableStateFlow(PlatformRuntimeState(phase = PlatformRuntimePhase.CONNECTED, accountId = "123456"))
        override val toolSources get() = delegate.toolSources
        override fun close() = delegate.close()
    }

    private class HoldingRuntime : AgentRuntime {
        val requests = Channel<Held>(Channel.UNLIMITED)
        override fun run(request: AgentRequest) = flow {
            val held = Held(request, CompletableDeferred())
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING)))
            requests.send(held)
            held.release.await()
            emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
        }
    }

    private data class Fixture(
        val db: ElymBotDatabase,
        val service: ElymBotSessionService,
        val main: String,
        val job: kotlinx.coroutines.Job,
        val root: File,
    ) {
        suspend fun close() {
            job.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    private suspend fun fixture(
        gateway: ModelGateway,
        runtime: AgentRuntime? = null,
        access: PlatformInboundRuntimeAccess? = null,
    ): Fixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "chat-combination-" + UUID.randomUUID())
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val job = SupervisorJob()
        try {
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            val history = JsonlSessionHistoryStore(File(root, "history"))
            val repository = ElymBotDataRepository(
                context, db, assets = PrivateAssetStore(context, root = File(root, "assets")), historyStore = history,
            )
            repository.initialize()
            db.modelConfigurationDao().upsertService(
                ModelServiceEntity("service", "test", "Test", "https://example.invalid/v1", "text", "[]"),
            )
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(com.elymbot.android.ui.ModelRole.Text.name, "service", "text"))
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(com.elymbot.android.ui.ModelRole.Vision.name, "service", "vision"))
            val agent = runtime ?: ReActAgentRuntime(
                modelGateway = gateway, contextCompiler = ContextCompiler(history, history, gateway),
                historyReader = history, continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                context = context, repository = repository, connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = gateway, agentRuntime = agent, commandParser = DefaultSlashCommandParser(),
                scope = CoroutineScope(job + Dispatchers.IO), platformInboundRuntimeAccess = access,
            )
            return Fixture(db, service, requireNotNull(db.conversationDao().getMain()).id, job, root)
        } catch (failure: Throwable) {
            job.cancelAndJoin()
            db.close()
            root.deleteRecursively()
            throw failure
        }
    }
}
