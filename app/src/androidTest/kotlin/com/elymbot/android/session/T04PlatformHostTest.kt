package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.*
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.*
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T04PlatformHostTest {
    @Test
    fun scopedInboundUsesVerifiedIdentityAndDeduplicatesWithinItsScope() = runBlocking {
        val fixture = Fixture.create()
        try {
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val first = fixture.envelope(owner, "same-id", "OWNER_MARKER")
            fixture.awaitAccount(first, sink)
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(first))
            val other = fixture.envelope(owner.copy(actorId = "other", conversationId = "private:other"), "same-id", "OTHER_MARKER")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(other))
            val forged = fixture.envelope(owner.copy(installationIdentity = ToolInstallationIdentity("fixture", "forged")), "forged", "FORGED")
            assertTrue(sink.accept(forged) is PlatformInboundResult.Rejected)
            val routes = fixture.database.platformRouteDao()
            val ownerScope = platformConversationScopeId(fixture.identity, owner, false)
            val otherScope = platformConversationScopeId(fixture.identity, other.message.origin, false)
            assertNotEquals(ownerScope, otherScope)
            val ownerRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId, ownerScope, "same-id"))
            val otherRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId, otherScope, "same-id"))
            assertEquals("main", ownerRow.sessionId)
            assertNotEquals(ownerRow.sessionId, otherRow.sessionId)
            assertNotEquals("main", otherRow.sessionId)
            withTimeout(15_000) {
                while (fixture.gateway.requests.none { it.messages.toString().contains("OWNER_MARKER") }) delay(20)
            }
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "new-account")
            withTimeout(10_000) { while (sink.accept(first) !is PlatformInboundResult.Rejected) delay(20) }
            val newAccount = owner.copy(accountId = "new-account")
            assertNotEquals(ownerScope, platformConversationScopeId(fixture.identity, newAccount, false))
            assertTrue(sink.accept(fixture.envelope(newAccount, "same-id", "NEW_ACCOUNT")) is PlatformInboundResult.Rejected)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun publicRequestsExcludePrivateHistoryAndAppRepliesStayLocal() = runBlocking {
        val fixture = Fixture.create()
        try {
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            fixture.awaitAccount(fixture.envelope(owner, "private", "PRIVATE_SECRET_MARKER"), sink)
            withTimeout(15_000) { fixture.database.turnDao().observeForSession("main").first { it.any { turn -> turn.status == "COMPLETED" } } }
            val privateCount = fixture.gateway.requests.size
            val comment = fixture.route(PlatformMessageScene.COMMENT, "owner")
            val public = fixture.envelope(comment, "comment", "PUBLIC_MARKER", mention = true)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(public))
            val request = withTimeout(15_000) {
                while (fixture.gateway.requests.none { it.messages.toString().contains("PUBLIC_MARKER") }) delay(20)
                fixture.gateway.requests.first { it.messages.toString().contains("PUBLIC_MARKER") }
            }
            assertFalse(request.messages.toString().contains("PRIVATE_SECRET_MARKER"))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(public))
            withTimeout(15_000) { fixture.database.turnDao().observeForSession("main").first { it.count { turn -> turn.status == "COMPLETED" } >= 2 } }
            withTimeout(15_000) { while (fixture.handle.sent.size < 2) delay(20) }
            val priorSends = fixture.handle.sent.size
            val priorRequests = fixture.gateway.requests.size
            fixture.service.send("main", "LOCAL_APP_MARKER", null)
            withTimeout(15_000) { fixture.database.turnDao().observeForSession("main").first { it.count { turn -> turn.status == "COMPLETED" } >= 3 } }
            assertTrue(fixture.gateway.requests.size > priorRequests)
            assertTrue(privateCount > 0)
            assertEquals(priorSends, fixture.handle.sent.size)
            val platformTargets = fixture.handle.sent.toList()
            assertTrue(platformTargets.any { it.target == owner })
            assertTrue(platformTargets.any { it.target == comment && it.reference?.messageId == "comment" })
            assertTrue(platformTargets.none { it.segments.toString().contains("LOCAL_APP_MARKER") })
            withTimeout(15_000) {
                while (fixture.database.platformRouteDao().confirmedReplySource(
                        "fixture", fixture.identity.instanceId, "account", "fixture", "remote-1",
                    ) == null) delay(20)
            }
            val echo = fixture.envelope(owner.copy(actorId = "account"), "remote-1", "ECHO_MARKER")
                .copy(authorship = PlatformMessageAuthorship.AGENT_ECHO)
            val beforeEcho = fixture.gateway.requests.size
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            assertEquals(beforeEcho, fixture.gateway.requests.size)

            val policies = PlatformAccountPolicyStore(fixture.database)
            val initial = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", initial.revision, initial.settings, confirmPublicFull = true,
            ))
            val full = fixture.envelope(comment, "full", "FULL_PUBLIC_MARKER", mention = true)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(full))
            val fullRequest = fixture.awaitRequest("FULL_PUBLIC_MARKER")
            assertTrue(fullRequest.messages.toString().contains("PRIVATE_SECRET_MARKER"))
            withTimeout(15_000) { while (fixture.handle.sent.size < 3) delay(20) }
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertTrue(current.settings.publicContext is PlatformPublicContext.FullMain)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(publicContext = PlatformPublicContext.Restricted), confirmPublicFull = false,
            ))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(
                fixture.envelope(comment, "restricted-again", "RESTRICTED_AGAIN_MARKER", mention = true),
            ))
            assertFalse(fixture.awaitRequest("RESTRICTED_AGAIN_MARKER").messages.toString().contains("PRIVATE_SECRET_MARKER"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun manualReplyHasNoModelAndOnlyConfirmedFailureCanBeRetried() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            val shared = current.settings.copy(type = PlatformAccountType.SHARED,
                hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, shared, confirmPublicFull = false,
            ))
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(route, "manual-source", "MANUAL_SOURCE"), sink)
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                "fixture", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), "manual-source",
            ))
            val target = requireNotNull(withTimeout(10_000) {
                fixture.service.manualReplyTarget("main", source.id).first { it != null }
            })
            assertTrue(fixture.service.sendManualReply("main", source.id, target.copy(messageId = "wrong"), "INVALID") is PlatformUiActionResult.Rejected)
            fixture.handle.results.add(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply("main", source.id, target, "MANUAL_RETRY"))
            val failed = fixture.awaitDelivery("MANUAL_RETRY", "FAILED")
            assertEquals(0, fixture.gateway.requests.size)
            fixture.service.retryDelivery(failed.first, failed.second)
            fixture.awaitDelivery("MANUAL_RETRY", "DELIVERED")
            assertEquals(2, fixture.handle.sent.size)
            assertTrue(fixture.handle.sent.all { it.target == route && it.reference == target })
            fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply("main", source.id, target, "MANUAL_UNKNOWN"))
            val unknown = fixture.awaitDelivery("MANUAL_UNKNOWN", "UNKNOWN")
            val retry = runCatching { fixture.service.retryDelivery(unknown.first, unknown.second) }
            assertTrue(retry.exceptionOrNull() is UiServiceException)
            assertEquals(3, fixture.handle.sent.size)
            assertEquals(0, fixture.gateway.requests.size)
            val revision = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", revision.revision,
                revision.settings.copy(rules = PlatformAdmissionRules()), confirmPublicFull = false,
            ))
            assertTrue(fixture.service.sendManualReply("main", source.id, target, "STALE") is PlatformUiActionResult.Rejected)
            assertEquals(3, fixture.handle.sent.size)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun humanTakeoverPausesOnlyItsConversationAndResumeDoesNotReplay() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            val shared = current.settings.copy(type = PlatformAccountType.SHARED,
                hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, shared, false,
            ))
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(owner, "source", "SOURCE"), sink)
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                "fixture", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, owner, false), "source",
            ))
            val target = requireNotNull(fixture.service.manualReplyTarget("main", source.id).first { it != null })
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply("main", source.id, target, "HUMAN_REPLY"))
            fixture.awaitDelivery("HUMAN_REPLY", "DELIVERED")
            val saved = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", saved.revision,
                saved.settings.copy(hosting = PlatformHostingSettings(PlatformHostingMode.ALWAYS)), false,
            ))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(owner, "paused", "PAUSED_MARKER")))
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(other, "other", "OTHER_ACTIVE_MARKER")))
            fixture.awaitRequest("OTHER_ACTIVE_MARKER")
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("PAUSED_MARKER") })
            assertEquals(PlatformUiActionResult.Completed, fixture.service.resumePlatformHosting("main", fixture.identity, owner))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(owner, "resumed", "RESUMED_MARKER")))
            fixture.awaitRequest("RESUMED_MARKER")
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(fixture.envelope(owner, "resumed", "RESUMED_MARKER")))
            val pausedScope = platformConversationScopeId(fixture.identity, owner, false)
            val paused = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                "fixture", fixture.identity.instanceId, pausedScope, "paused",
            ))
            assertEquals("CONTEXT_ONLY", paused.processing)
            assertNull(paused.turnSequence)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun communityContinuationAndGroupHistoryStayInsideTheirScope() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            val rules = current.settings.rules.copy(
                communityUsers = setOf("owner", "other"), publicGroupHistory = emptySet(),
            )
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, current.settings.copy(rules = rules), false,
            ))
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val comment = fixture.route(PlatformMessageScene.COMMENT, "owner")
            fixture.awaitAccount(fixture.envelope(comment, "root", "OWNER_COMMENT", true), sink)
            assertTrue("Plain text cannot trigger a community reply",
                sink.accept(fixture.envelope(comment, "fake", "@account")) is PlatformInboundResult.Rejected)
            fixture.awaitStage("community root platform send") { fixture.handle.sent.any { it.reference?.messageId == "root" } }
            val index = fixture.handle.sent.indexOfFirst { it.reference?.messageId == "root" }
            val remote = "remote-${index + 1}"
            fixture.awaitStage("community root confirmed receipt") {
                fixture.database.platformRouteDao().confirmedReplySource(
                        "fixture", fixture.identity.instanceId, "account", "fixture", remote,
                    ) != null
            }
            val reference = MessageReference(comment, remote, "root")
            val follow = fixture.envelope(comment, "follow", "OWNER_FOLLOW").let {
                it.copy(message = it.message.copy(reference = reference))
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(follow))
            fixture.awaitRequest("OWNER_FOLLOW")
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(follow))
            val third = follow.copy(message = follow.message.copy(messageId = "third", origin = comment.copy(actorId = "other")))
            assertTrue(sink.accept(third) is PlatformInboundResult.Rejected)
            val independent = fixture.envelope(comment.copy(actorId = "other"), "independent", "OTHER_COMMENT", true)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(independent))
            assertFalse(fixture.awaitRequest("OTHER_COMMENT").messages.toString().contains("OWNER_COMMENT"))

            val group = comment.copy(scene = PlatformMessageScene.GROUP, conversationId = "group",
                contentId = null, threadId = null, actorId = "owner")
            val groupOther = group.copy(actorId = "other")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(groupOther, "g1", "OTHER_GROUP_CONTEXT")))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(group, "g2", "OWNER_GROUP", true)))
            val isolated = fixture.awaitRequest("OWNER_GROUP", "isolated group trigger request").messages.toString()
            assertFalse("Isolated group request included another member's context", isolated.contains("OTHER_GROUP_CONTEXT"))
            val latest = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", latest.revision,
                latest.settings.copy(rules = rules.copy(publicGroupHistory = setOf("group"))), false,
            ))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(groupOther, "g3", "SHARED_GROUP_CONTEXT")))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(group, "g4", "SHARED_GROUP_TRIGGER", true)))
            assertTrue("Shared group history must reach the triggered request",
                fixture.awaitRequest("SHARED_GROUP_TRIGGER", "shared group trigger request").messages.toString().contains("SHARED_GROUP_CONTEXT"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun mainQueueWaitsForItsInitiatorWhileAnotherConversationAdvances() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.holdMarker = "APP_HELD"
            fixture.service.send("main", "APP_HELD", null)
            fixture.awaitRequest("APP_HELD")
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            fixture.awaitAccount(fixture.envelope(owner, "queued", "OWNER_QUEUED"), sink)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(other, "independent", "OTHER_PROGRESS")))
            fixture.awaitRequest("OTHER_PROGRESS")
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("OWNER_QUEUED") })
            fixture.gateway.release.complete(Unit)
            val ownerRequest = fixture.awaitRequest("OWNER_QUEUED")
            assertFalse(ownerRequest.messages.toString().contains("OTHER_PROGRESS"))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(fixture.envelope(owner, "queued", "OWNER_QUEUED")))
        } finally {
            fixture.gateway.release.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun manualTakeoverCancelsOnlyUnsentSegments() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.replyArguments =
                """{"messages":[{"text":"FIRST_SEGMENT"},{"text":"LATER_SEGMENT","delayMillis":30000}]}"""
            val sink = fixture.service.HostPlatformInboundSink(fixture.identity, fixture.handle.platformId, fixture.handle.state)
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(route, "source", "MULTI_SOURCE"), sink)
            fixture.awaitDelivery("FIRST_SEGMENT", "DELIVERED", "first platform segment delivered")
            fixture.awaitDelivery("LATER_SEGMENT", "PENDING", "later platform segment queued")
            val completed = withTimeoutOrNull(15_000) {
                fixture.database.turnDao().observeForSession("main").first { turns -> turns.any { it.status == "COMPLETED" } }
            }
            assertNotNull("Original turn did not complete before manual takeover", completed)
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                "fixture", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), "source",
            ))
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget("main", source.id).first { it != null }
            }) { "Manual reply target was unavailable after the original turn completed" }
            val callsBefore = fixture.gateway.requests.size
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply("main", source.id, target, "TAKEOVER"))
            fixture.awaitDelivery("LATER_SEGMENT", "CANCELLED", "unsent platform segment cancelled")
            fixture.awaitDelivery("TAKEOVER", "DELIVERED", "manual platform reply delivered")
            assertEquals(1, fixture.handle.sent.count { it.segments.toString().contains("FIRST_SEGMENT") })
            assertEquals(0, fixture.handle.sent.count { it.segments.toString().contains("LATER_SEGMENT") })
            assertEquals(1, fixture.handle.sent.count { it.segments.toString().contains("TAKEOVER") })
            assertEquals(callsBefore, fixture.gateway.requests.size)
        } finally {
            fixture.close()
        }
    }

    private class RecordingHandle : PlatformPluginHandle {
        val account = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account"))
        override val state = account.asStateFlow()
        override val platformId = "fixture"
        override val toolSources: List<ToolSource> = emptyList()
        override val capabilities = PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.BOT, PlatformAccountType.SHARED),
            scenes = PlatformMessageScene.entries.filter { it != PlatformMessageScene.UNSPECIFIED }.associateWith {
                PlatformSceneCapability(true, true, true, true, true, true, PlatformSegmentType.entries.toSet())
            },
            identifiesHumanMessages = true,
        )
        val sent = CopyOnWriteArrayList<PlatformOutboundMessage>()
        val results = ConcurrentLinkedQueue<PlatformDeliveryResult>()
        override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) = Unit
        override suspend fun stop() = Unit
        override suspend fun refreshLogin() = Unit
        override suspend fun reconnect() = Unit
        override suspend fun logout() = Unit
        override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
            sent += request
            return results.poll() ?: PlatformDeliveryResult.Delivered("remote-${sent.size}")
        }
        override suspend fun copyMedia(reference: MediaResourceReference, destination: OutputStream, maxBytes: Long) =
            PlatformMediaReadResult.NotFound
        override fun close() = Unit
    }

    private class RecordingGateway : ModelGateway {
        val requests = CopyOnWriteArrayList<ModelRequest>()
        @Volatile var holdMarker: String? = null
        @Volatile var replyArguments = """{"messages":[{"text":"fixture response"}]}"""
        val release = CompletableDeferred<Unit>()
        override suspend fun listModels(serviceId: String): List<String> = listOf("test")
        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model, CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED,
        )
        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            if (holdMarker?.let { request.messages.toString().contains(it) } == true) release.await()
            return if (request.messages.lastOrNull()?.role == ModelRole.TOOL) {
                ModelResponse("", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                    ModelToolCall("reply", "reply", replyArguments),
                ))
            }
        }
    }

    private class Fixture(
        val database: ElymBotDatabase,
        val service: ElymBotSessionService,
        val gateway: RecordingGateway,
        val handle: RecordingHandle,
        private val scope: CoroutineScope,
        private val root: File,
    ) {
        val identity = ToolInstallationIdentity("fixture", "installation")
        fun route(scene: PlatformMessageScene, actor: String) = MessageRoute(
            "fixture", if (scene == PlatformMessageScene.COMMENT) "discussion" else "private:$actor",
            "account", actor, identity, scene,
            if (scene == PlatformMessageScene.COMMENT) "content" else null,
            if (scene == PlatformMessageScene.COMMENT) "thread" else null,
        )
        fun envelope(route: MessageRoute, id: String, text: String, mention: Boolean = false) = PlatformInboundEnvelope(
            AgentMessage(id, origin = route, segments = buildList {
                add(AgentMessageSegment.Text(text))
                if (mention) add(AgentMessageSegment.Mention("account"))
            }),
            PlatformInboundProcessing.TRIGGER_AGENT, PlatformHistoryVisibility.PRIVATE, PlatformMessageAuthorship.OTHER,
        )
        suspend fun awaitAccount(envelope: PlatformInboundEnvelope, sink: PlatformInboundSourceAwareSink) {
            var last: PlatformInboundResult? = null
            val accepted = withTimeoutOrNull(10_000) {
                while (true) {
                    val result = sink.accept(envelope)
                    last = result
                    when (result) {
                        PlatformInboundResult.Accepted -> return@withTimeoutOrNull true
                        is PlatformInboundResult.Rejected -> delay(20)
                        PlatformInboundResult.Duplicate -> error("Unexpected duplicate")
                    }
                }
            }
            assertTrue("Initial inbound ${envelope.message.messageId} was not accepted; last result=$last", accepted == true)
        }
        suspend fun awaitStage(stage: String, condition: suspend () -> Boolean) {
            val observed = withTimeoutOrNull(15_000) {
                while (!condition()) delay(20)
                true
            }
            assertTrue("Timed out waiting for $stage", observed == true)
        }
        suspend fun awaitRequest(marker: String, stage: String = "model request"): ModelRequest {
            awaitStage(stage) { gateway.requests.any { it.messages.toString().contains(marker) } }
            return gateway.requests.first { it.messages.toString().contains(marker) }
        }
        suspend fun awaitDelivery(text: String, status: String, stage: String = "platform delivery $status"): Pair<String, String> {
            var result: Pair<String, String>? = null
            awaitStage(stage) {
                database.openHelper.readableDatabase.query(
                    "SELECT d.messageId, d.id FROM reply_deliveries d JOIN messages m ON m.id = d.messageId WHERE m.text = ? AND d.status = ? AND d.targetKind = 'PLATFORM'",
                    arrayOf(text, status),
                ).use { cursor -> if (cursor.moveToFirst()) result = cursor.getString(0) to cursor.getString(1) }
                result != null
            }
            return requireNotNull(result)
        }
        suspend fun close() {
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            database.close()
            root.deleteRecursively()
        }
        companion object {
            suspend fun create(): Fixture {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val root = File(context.cacheDir, "t04-platform-${UUID.randomUUID()}").apply { check(mkdirs()) }
                val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val identity = ToolInstallationIdentity("fixture", "installation")
                val handle = RecordingHandle()
                val history = JsonlSessionHistoryStore(File(root, "history"))
                val repository = ElymBotDataRepository(context, database, historyStore = history)
                database.personaDao().insert(PersonaEntity(
                    "persona", "Fixture", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0,
                ))
                repository.initialize()
                database.modelConfigurationDao().upsertService(ModelServiceEntity(
                    "model", "test", "Fixture", "https://fixture.invalid/v1", "test", "[]",
                ))
                database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity("Text", "model", "test"))
                val settings = platformAccountDefaults(PlatformAccountType.BOT).copy(
                    rules = PlatformAdmissionRules(whitelistEnabled = false, communityUsers = setOf("owner")),
                )
                PlatformAccountPolicyStore(database).save(identity, "account", null, settings)
                database.platformRouteDao().upsertOwnerBinding(PlatformOwnerBindingEntity(
                    "fixture", "installation", "fixture", "account", "private:owner", "owner", updatedAtEpochMillis = 1,
                ))
                val access = object : PlatformInboundRuntimeAccess {
                    override fun isActive(identity: ToolInstallationIdentity) = identity == ToolInstallationIdentity("fixture", "installation")
                    override suspend fun <Result> withActivePlatformHandle(
                        identity: ToolInstallationIdentity, action: suspend (PlatformPluginHandle) -> Result,
                    ): Result? = if (isActive(identity)) action(handle) else null
                }
                val gateway = RecordingGateway()
                val runtime = ReActAgentRuntime(gateway, ContextCompiler(history, history, gateway), history,
                    continuationStore = repository.continuationStore)
                lateinit var service: ElymBotSessionService
                service = ElymBotSessionService(
                    context, repository, RoomModelServiceConnectionProvider(repository), gateway, runtime,
                    DefaultSlashCommandParser(), scope = scope, platformInboundRuntimeAccess = access,
                    replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(
                        database, platformAccess = access, authorizeScopedTarget = { service.authorizeScopedReply(it) },
                    ),
                )
                service.observePlatformAccount(identity, handle.state)
                return Fixture(database, service, gateway, handle, scope, root)
            }
        }
    }
}
