package com.elymbot.android.session

import android.content.Context
import android.graphics.Bitmap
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
import com.elymbot.android.runtime.background.PlatformMessageNotificationEvent
import com.elymbot.android.ui.ModelRole
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.*
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.ModelRole as CoreModelRole
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqOfflineImageIntegrationTest {
    @Test
    fun liveAndBackfillOverlapIsIdempotentOnRoom() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "qq-overlap-" + UUID.randomUUID())
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            root.mkdirs()
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(
                context, db, assets = PrivateAssetStore(context, root = File(root, "assets")),
                historyStore = JsonlSessionHistoryStore(File(root, "history")),
            )
            repository.initialize()
            db.modelConfigurationDao().upsertService(
                ModelServiceEntity("service", "test", "Test", "https://example.invalid/v1", "text", "[]"),
            )
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(ModelRole.Text.name, "service", "text"))
            val image = png(0xffff0000.toInt())
            val identity = ToolInstallationIdentity("qq", "installation")
            val handle = NumericQqHandle(
                PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                    QqPlatformSettings(whitelistEnabled = true, allowedPrivateUserIds = setOf("10")),
                    mapOf("image" to image),
                ),
            )
            val runtime = HoldingRuntime()
            val notifications = CopyOnWriteArrayList<PlatformMessageNotificationEvent>()
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = RecordingVisionGateway(image, image), agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(), scope = scope,
                platformInboundRuntimeAccess = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle),
                notificationEventSink = { notifications += it },
            )
            val sink = service.HostPlatformInboundSink(identity, "qq", handle.state)
            val resolver = QqHistoryScopeResolver(
                identity, db, { it == identity }, handle.state, handle.settings,
            ) { conversation, actor, visibility, settings ->
                visibility == "PRIVATE" && conversation == "private:$actor" && actor in settings.allowedPrivateUserIds
            }
            val route = MessageRoute("qq", "private:10", "123456", "10")
            val now = System.currentTimeMillis() - 60_000
            fun live(id: String, withImage: Boolean) = PlatformInboundEnvelope(
                AgentMessage(
                    messageId = id, createdAtEpochMillis = now,
                    origin = route, target = route,
                    segments = buildList {
                        add(AgentMessageSegment.Text("synthetic"))
                        if (withImage) add(AgentMessageSegment.Image(MediaResourceReference("image", "image/png")))
                    },
                ),
                PlatformInboundProcessing.TRIGGER_AGENT, PlatformHistoryVisibility.PRIVATE,
            )
            fun contextOnly(envelope: PlatformInboundEnvelope) = envelope.copy(
                message = envelope.message.copy(target = null),
                processing = PlatformInboundProcessing.CONTEXT_ONLY,
            )
            assertEquals(PlatformInboundResult.Accepted, sink.accept(live("seed", false)))
            val seed = withTimeout(10_000) { runtime.requests.receive() }
            seed.release.complete(Unit)
            withTimeout(10_000) {
                while (db.turnDao().latest(seed.request.sessionId)?.status != "COMPLETED") delay(10)
            }
            notifications.clear()
            for (historyFirst in listOf(true, false)) {
                val snapshot = resolver.historyScopeSnapshot()
                assertTrue(snapshot.policyRevision.isNotBlank())
                val envelope = live(if (historyFirst) "history-first" else "live-first", true)
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                handle.beforeCopy = {
                    entered.complete(Unit)
                    release.await()
                }
                coroutineScope {
                    suspend fun accept(history: Boolean) = if (history) {
                        sink.accept(contextOnly(envelope), PlatformInboundSource.BACKFILL, snapshot.policyRevision)
                    } else sink.accept(envelope)
                    val first = async(start = CoroutineStart.UNDISPATCHED) { accept(historyFirst) }
                    withTimeout(10_000) { entered.await() }
                    val second = async(start = CoroutineStart.UNDISPATCHED) { accept(!historyFirst) }
                    release.complete(Unit)
                    assertEquals(PlatformInboundResult.Accepted, withTimeout(10_000) { first.await() })
                    val secondResult = withTimeout(10_000) { second.await() }
                    if (historyFirst) {
                        assertEquals(PlatformInboundResult.Accepted, secondResult)
                    } else {
                        // A live admission may refresh the binding revision before backfill.
                        val current = resolver.historyScopeSnapshot()
                        assertEquals(
                            if (current.policyRevision == snapshot.policyRevision) PlatformInboundResult.Duplicate
                            else PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                            secondResult,
                        )
                    }
                }
                handle.beforeCopy = {}
                val request = withTimeout(10_000) { runtime.requests.receive() }
                assertEquals(envelope.message.messageId, request.request.turnInitiator?.messageId)
                request.release.complete(Unit)
                withTimeout(10_000) {
                    while (db.turnDao().latest(request.request.sessionId)?.status != "COMPLETED") delay(10)
                }
                // Reconnect replaces the ingress sink while retaining the host and Room.
                val reconnectedSink = service.HostPlatformInboundSink(identity, "qq", handle.state)
                val current = resolver.historyScopeSnapshot()
                assertEquals(PlatformInboundResult.Duplicate, reconnectedSink.accept(envelope))
                assertEquals(
                    PlatformInboundResult.Duplicate,
                    reconnectedSink.accept(contextOnly(envelope), PlatformInboundSource.BACKFILL, current.policyRevision),
                )
                val row = requireNotNull(db.platformRouteDao().getInbound(
                    "qq", "qq", "123456", "private:10", requireNotNull(envelope.message.messageId),
                ))
                assertEquals("TRIGGER_AGENT", row.processing)
                assertEquals(1, notifications.count { it.eventId == row.id })
                assertTrue(runtime.requests.tryReceive().isFailure)
            }
            assertEquals(2, notifications.size)
            assertTrue(runtime.controls.isEmpty())
        } finally {
            job.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun authorizedBackfillIsProjectedInOrderAndOriginalImagesAreReauthorized() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "qq-offline-image-" + UUID.randomUUID())
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            root.mkdirs()
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(
                context, db, assets = PrivateAssetStore(context, root = File(root, "assets")),
                historyStore = JsonlSessionHistoryStore(File(root, "history")),
            )
            repository.initialize()
            db.modelConfigurationDao().upsertService(
                ModelServiceEntity("service", "test", "Test", "https://example.invalid/v1", "text", "[]"),
            )
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(ModelRole.Text.name, "service", "text"))
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(ModelRole.Vision.name, "service", "vision"))

            val red = png(0xffff0000.toInt())
            val blue = png(0xff0000ff.toInt())
            val identity = ToolInstallationIdentity("qq", "installation")
            val handle = NumericQqHandle(
                PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                    QqPlatformSettings(
                        whitelistEnabled = true, allowedPrivateUserIds = setOf("10", "20"),
                        allowedGroupIds = setOf("100"), publicGroupHistoryGroupIds = setOf("100"),
                    ),
                    mapOf("red" to red, "blue" to blue),
                ),
            )
            val gateway = RecordingVisionGateway(red, blue)
            val runtime = HoldingRuntime()
            val notifications = CopyOnWriteArrayList<PlatformMessageNotificationEvent>()
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = gateway, agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
                platformInboundRuntimeAccess = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle),
                notificationEventSink = { notifications += it },
            )
            val sink = service.HostPlatformInboundSink(identity, "qq", handle.state)
            val resolver = QqHistoryScopeResolver(
                identity, db, { it == identity }, handle.state, handle.settings,
            ) { conversation, actor, visibility, settings ->
                when (visibility) {
                    "PRIVATE" -> conversation == "private:" + actor && actor in settings.allowedPrivateUserIds
                    "GROUP_PUBLIC" -> conversation == "group:100" && "100" in settings.publicGroupHistoryGroupIds
                    else -> false
                }
            }
            val baseTime = System.currentTimeMillis() - 60_000
            fun privateMessage(id: String, peer: String, trigger: Boolean, time: Long, segments: List<AgentMessageSegment>) =
                PlatformInboundEnvelope(
                    AgentMessage(
                        messageId = id, createdAtEpochMillis = time,
                        origin = MessageRoute("qq", "private:" + peer, "123456", peer),
                        target = if (trigger) MessageRoute("qq", "private:" + peer, "123456", peer) else null,
                        segments = segments,
                    ),
                    if (trigger) PlatformInboundProcessing.TRIGGER_AGENT else PlatformInboundProcessing.CONTEXT_ONLY,
                    PlatformHistoryVisibility.PRIVATE,
                )
            fun groupMessage(id: String, member: Boolean, time: Long, segments: List<AgentMessageSegment>) =
                PlatformInboundEnvelope(
                    AgentMessage(
                        messageId = id, createdAtEpochMillis = time,
                        origin = MessageRoute("qq", if (member) "group:100:member:30" else "group:100", "123456", "30"),
                        target = if (member) MessageRoute("qq", "group:100", "123456", "30") else null,
                        segments = segments,
                    ),
                    if (member) PlatformInboundProcessing.TRIGGER_AGENT else PlatformInboundProcessing.CONTEXT_ONLY,
                    if (member) PlatformHistoryVisibility.GROUP_MEMBER else PlatformHistoryVisibility.GROUP_PUBLIC,
                )
            fun text(value: String) = listOf(AgentMessageSegment.Text(value))
            fun image(value: String) = AgentMessageSegment.Image(MediaResourceReference(value, "image/png"))
            fun row(conversation: String, id: String) = conversation to id
            suspend fun inbox(key: Pair<String, String>) = requireNotNull(
                db.platformRouteDao().getInbound("qq", "qq", "123456", key.first, key.second),
            )

            // Establish real route bindings before requesting a history scope.
            assertEquals(PlatformInboundResult.Accepted, sink.accept(privateMessage("seed-private", "10", true, baseTime, text("seed"))))
            val seed = withTimeout(10_000) { runtime.requests.receive() }
            seed.release.complete(Unit)
            withTimeout(10_000) {
                while (db.turnDao().latest(seed.request.sessionId)?.status != "COMPLETED") delay(10)
            }
            val privateSession = inbox(row("private:10", "seed-private")).sessionId
            assertEquals(PlatformInboundResult.Accepted, sink.accept(groupMessage("seed-group", false, baseTime + 1, text("group seed"))))
            val groupSession = inbox(row("group:100", "seed-group")).sessionId
            val snapshot = resolver.historyScopeSnapshot()
            assertEquals("123456", snapshot.verifiedAccountId)
            assertEquals(setOf("private:10", "group:100"), snapshot.scopes.map { it.route.conversationId }.toSet())
            assertTrue(snapshot.policyRevision.isNotBlank())
            notifications.clear()

            suspend fun backfill(envelope: PlatformInboundEnvelope) =
                sink.accept(envelope, PlatformInboundSource.BACKFILL, snapshot.policyRevision)
            val privateFirst = privateMessage(
                "private-first", "10", false, baseTime + 2,
                listOf(AgentMessageSegment.Text("before "), image("red"), AgentMessageSegment.Text(" after")),
            )
            val privateSecond = privateMessage("private-second", "10", false, baseTime + 3, listOf(image("blue")))
            val groupFirst = groupMessage("group-first", false, baseTime + 4, listOf(AgentMessageSegment.Text("public "), image("blue")))
            val groupSecond = groupMessage("group-second", false, baseTime + 5, listOf(image("red")))
            for (envelope in listOf(privateFirst, privateSecond, groupFirst, groupSecond)) {
                assertEquals(PlatformInboundResult.Accepted, backfill(envelope))
                assertEquals(PlatformInboundResult.Duplicate, backfill(envelope))
            }
            // A live/history overlap must remain idempotent and never trigger a new turn.
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(groupFirst))
            assertEquals(PlatformInboundResult.Duplicate, backfill(privateMessage("seed-private", "10", false, baseTime, text("seed"))))
            assertEquals("STORED_CONTEXT", inbox(row("private:10", "private-first")).status)
            assertEquals("STORED_CONTEXT", inbox(row("group:100", "group-first")).status)
            assertTrue(notifications.isEmpty())
            assertTrue(runtime.requests.tryReceive().isFailure)
            assertNull(db.turnDao().latest(groupSession))
            assertEquals(seed.request.turnSequence, db.turnDao().latest(privateSession)?.sequence)
            val privateHistory = repository.historyStore.messages(privateSession)
            assertTrue(privateHistory.any { it.text == "seed" })
            assertTrue(privateHistory.none { it.text.contains("before ") })

            val privateInbox = inbox(row("private:10", "private-first"))
            val privateInbox2 = inbox(row("private:10", "private-second"))
            val groupInbox = inbox(row("group:100", "group-first"))
            val groupInbox2 = inbox(row("group:100", "group-second"))
            val privateLocator = historyImageLocator(privateInbox.id, 1)
            val privateLocator2 = historyImageLocator(privateInbox2.id, 0)
            val groupLocator = historyImageLocator(groupInbox.id, 1)
            val groupLocator2 = historyImageLocator(groupInbox2.id, 0)
            val privateUi = withTimeout(10_000) {
                service.conversation(privateSession).first { c -> c.messages.any { it.id == "platform-context:" + privateInbox.id } }
            }
            val groupUi = withTimeout(10_000) {
                service.conversation(groupSession).first { c -> c.messages.any { it.id == "platform-context:" + groupInbox.id } }
            }
            for ((conversation, id, expected) in listOf(
                Triple(privateUi, privateInbox.id, red), Triple(groupUi, groupInbox.id, blue),
            )) {
                val message = conversation.messages.single { it.id == "platform-context:" + id }
                val uri = requireNotNull(message.image)
                val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                assertArrayEquals(expected, bytes)
                assertTrue(!message.text.contains("description:"))
            }

            assertEquals(PlatformInboundResult.Accepted, sink.accept(privateMessage("next-private", "10", true, baseTime + 6, text("next"))))
            val privateRun = withTimeout(10_000) { runtime.requests.receive() }
            val privateContext = privateRun.request.supplementalContext.single().messages
            assertEquals(2, privateContext.size)
            assertEquals("before [Image locator=" + privateLocator + "; description: red] after", privateContext[0].text)
            assertEquals("[Image locator=" + privateLocator2 + "; description: blue]", privateContext[1].text)
            assertEquals(listOf("red", "blue"), gateway.takeDescriptions())

            assertEquals(PlatformInboundResult.Accepted, sink.accept(groupMessage("next-group", true, baseTime + 7, text("next"))))
            val groupRun = withTimeout(10_000) { runtime.requests.receive() }
            val groupContext = groupRun.request.supplementalContext.single().messages
            // The live public seed also belongs to the shared group context.
            assertEquals(listOf("group seed", "public [Image locator=" + groupLocator + "; description: blue]",
                "[Image locator=" + groupLocator2 + "; description: red]"), groupContext.map { it.text })
            assertEquals(listOf("blue", "red"), gateway.takeDescriptions())
            fun readRequest(request: AgentRequest, locator: String) =
                HistoryImageReadRequest(request.executionKey, request.historyUpperBoundExclusive, locator)
            assertArrayEquals(red, requireNotNull(service.readAuthorizedHistoryImage(readRequest(privateRun.request, privateLocator))).bytes)
            assertArrayEquals(blue, requireNotNull(service.readAuthorizedHistoryImage(readRequest(groupRun.request, groupLocator))).bytes)
            assertNull(service.readAuthorizedHistoryImage(readRequest(privateRun.request, groupLocator)))
            assertNull(service.readAuthorizedHistoryImage(readRequest(groupRun.request, privateLocator)))
            assertNull(service.readAuthorizedHistoryImage(readRequest(privateRun.request, privateLocator).copy(historyUpperBoundExclusive = 0)))

            // Exercise the same reader and tool registration used by the application. The
            // scripted gateway never contacts a model service or submits an external reply.
            suspend fun project(
                request: AgentRequest,
                locators: List<String>,
                primaryVision: CapabilityStatus,
                revokeAfterRead: Boolean = false,
            ): ImageProjectionGateway {
                val gateway = ImageProjectionGateway(locators, red, blue)
                val reader = AppAuthorizedHistoryReader(repository.historyStore) { imageRequest ->
                    val image = service.readAuthorizedHistoryImage(imageRequest)
                    if (revokeAfterRead && image != null) {
                        handle.updateSettings(
                            handle.settings.value.revision,
                            handle.settings.value.settings.copy(
                                allowedPrivateUserIds = setOf("20"), publicGroupHistoryGroupIds = emptySet(),
                            ),
                        )
                    }
                    image
                }
                fun selection(id: String, vision: CapabilityStatus): ModelSelection {
                    val reference = ModelReference("test", id)
                    return ModelSelection(
                        reference, ModelCapabilityReport(reference, CapabilityStatus.SUPPORTED, vision, CapabilityStatus.SUPPORTED),
                    )
                }
                val runtime = ReActAgentRuntime(
                    gateway, ContextCompiler(reader, repository.historyStore, gateway), reader,
                )
                val events = runtime.run(
                    request.copy(
                        primaryModel = selection("primary", primaryVision),
                        visionModel = selection("vision", CapabilityStatus.SUPPORTED),
                        toolSources = emptyList(),
                        replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
                    ),
                ).toList()
                assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
                return gateway
            }

            val privateProjection = project(
                privateRun.request, listOf(privateLocator, privateLocator2, groupLocator), CapabilityStatus.SUPPORTED,
            )
            val privateDelivery = privateProjection.primaryRequests[1].messages
            val privateImages = privateDelivery.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>()
            assertEquals(2, privateImages.size)
            assertArrayEquals(red, privateImages[0].bytes)
            assertArrayEquals(blue, privateImages[1].bytes)
            assertTrue(privateDelivery.any { it.role == CoreModelRole.TOOL &&
                it.content.contains(ModelContentPart.Text("The historical image is unavailable or unauthorized.")) })
            assertTrue(privateProjection.visionRequests.isEmpty())

            val groupProjection = project(
                groupRun.request, listOf(groupLocator, groupLocator2, privateLocator), CapabilityStatus.UNSUPPORTED,
            )
            val groupDelivery = groupProjection.primaryRequests[1].messages
            assertTrue(groupDelivery.flatMap { it.content }.none { it is ModelContentPart.Image })
            assertEquals(
                listOf("Historical image description:\nblue", "Historical image description:\nred"),
                groupDelivery.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
                    .map { it.value }.filter { it.startsWith("Historical image description:") },
            )
            val visionImages = groupProjection.visionBeforeDelivery.map {
                it.messages.flatMap { message -> message.content }.filterIsInstance<ModelContentPart.Image>().single()
            }
            assertEquals(2, visionImages.size)
            assertArrayEquals(blue, visionImages[0].bytes)
            assertArrayEquals(red, visionImages[1].bytes)
            assertTrue(groupDelivery.any { it.role == CoreModelRole.TOOL &&
                it.content.contains(ModelContentPart.Text("The historical image is unavailable or unauthorized.")) })

            val revokedProjection = project(
                privateRun.request, listOf(privateLocator), CapabilityStatus.SUPPORTED, revokeAfterRead = true,
            )
            val revokedDelivery = revokedProjection.primaryRequests[1].messages.flatMap { it.content }
            assertTrue(revokedDelivery.none { it is ModelContentPart.Image })
            assertTrue(revokedDelivery.contains(ModelContentPart.Text("Historical image unavailable or outside the attachment limit.")))
            assertNull(service.readAuthorizedHistoryImage(readRequest(privateRun.request, privateLocator)))
            assertNull(service.readAuthorizedHistoryImage(readRequest(groupRun.request, groupLocator)))
            assertEquals(
                PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                backfill(privateMessage("revoked", "10", false, baseTime + 8, listOf(image("red")))),
            )
            assertEquals(
                PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                backfill(groupMessage("revoked-group", false, baseTime + 9, listOf(image("blue")))),
            )
            privateRun.release.complete(Unit)
            groupRun.release.complete(Unit)
            Unit
        } finally {
            job.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    private fun png(color: Int): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private class ImageProjectionGateway(
        private val locators: List<String>,
        private val red: ByteArray,
        private val blue: ByteArray,
    ) : ModelGateway {
        val primaryRequests = CopyOnWriteArrayList<ModelRequest>()
        val visionRequests = CopyOnWriteArrayList<ModelRequest>()
        var visionBeforeDelivery: List<ModelRequest> = emptyList()
            private set

        override suspend fun listModels(serviceId: String): List<String> = emptyList()
        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model, CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            if (request.model.modelId == "vision") {
                visionRequests += request
                val image = request.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().single()
                val description = when {
                    image.bytes.contentEquals(red) -> "red"
                    image.bytes.contentEquals(blue) -> "blue"
                    else -> error("Unexpected synthetic image")
                }
                return ModelResponse(description, ModelFinishReason.STOP)
            }
            if (primaryRequests.size == 1) visionBeforeDelivery = visionRequests.toList()
            primaryRequests += request
            return when (primaryRequests.size) {
                1 -> ModelResponse(
                    "", ModelFinishReason.TOOL_CALLS,
                    locators.mapIndexed { index, locator ->
                        ModelToolCall("image-$index", "HistoryRead", """{"imageLocator":"$locator"}""")
                    },
                )
                2 -> ModelResponse(
                    "", ModelFinishReason.TOOL_CALLS,
                    listOf(ModelToolCall("reply", "reply", """{"messages":[{"text":"Done."}]}""")),
                )
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
    }

    private class NumericQqHandle(private val delegate: PlatformMessageNotificationProducerTest.FakeQqPlatformHandle) :
        PlatformPluginHandle by delegate, QqPlatformSettingsHandle by delegate {
        override val toolDeclarations get() = emptyList<com.elymbot.core.contract.PluginToolDeclaration>()
        @Volatile var beforeCopy: suspend () -> Unit = {}
        override val state = MutableStateFlow(PlatformRuntimeState(phase = PlatformRuntimePhase.CONNECTED, accountId = "123456"))
        override val toolSources get() = delegate.toolSources
        override suspend fun copyMedia(
            reference: MediaResourceReference,
            destination: java.io.OutputStream,
            maxBytes: Long,
        ): PlatformMediaReadResult {
            beforeCopy()
            return delegate.copyMedia(reference, destination, maxBytes)
        }
        override fun close() = delegate.close()
    }

    private class RecordingVisionGateway(private val red: ByteArray, private val blue: ByteArray) : ModelGateway {
        private val descriptions = CopyOnWriteArrayList<String>()
        override suspend fun listModels(serviceId: String): List<String> = emptyList()
        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model, CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN,
        )
        override suspend fun complete(request: ModelRequest): ModelResponse {
            val image = request.messages.last().content.single() as ModelContentPart.Image
            val description = when {
                image.bytes.contentEquals(red) -> "red"
                image.bytes.contentEquals(blue) -> "blue"
                else -> error("Unexpected image")
            }
            descriptions += description
            return ModelResponse(description, ModelFinishReason.STOP)
        }

        fun takeDescriptions(): List<String> = descriptions.toList().also { descriptions.clear() }
    }

    private data class HeldRequest(val request: AgentRequest, val release: CompletableDeferred<Unit>)

    private class HoldingRuntime : AgentRuntime, AgentRuntimeControl {
        val requests = Channel<HeldRequest>(Channel.UNLIMITED)
        val controls = CopyOnWriteArrayList<AgentControlRequest>()
        override suspend fun control(request: AgentControlRequest): AgentControlResult {
            controls += request
            return AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE)
        }
        override suspend fun notifyAskUserReplyDelivered(
            executionKey: AgentExecutionKey,
            submissionMessageId: String,
        ): AgentControlResult = AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE)
        override fun run(request: AgentRequest) = flow {
            val held = HeldRequest(request, CompletableDeferred())
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING)))
            requests.send(held)
            held.release.await()
            emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
        }
    }
}
