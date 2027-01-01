package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.*
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginManagementFailure
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.android.ui.ChatInputPart
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.Conversation
import com.elymbot.android.runtime.media.MediaProcessingLimits
import com.elymbot.android.runtime.background.PlatformMessageNotificationEvent
import com.elymbot.android.ui.UiServiceException
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T04PlatformHostTest {
    @Test
    fun authorityRevisionAdvancesAcrossAccountReturnAndLoginLifecycle() = runBlocking {
        val fixture = Fixture.create()
        try {
            val plugin = fixture.identity.pluginId
            val service = fixture.service
            PlatformAccountPolicyStore(fixture.database).save(
                fixture.identity, "", null, platformAccountDefaults(PlatformAccountType.SHARED),
            )
            fixture.awaitVerified("account")
            val first = service.platformAuthorityRevision(plugin)

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "other")
            fixture.awaitVerified("other")
            val second = service.platformAuthorityRevision(plugin)
            assertTrue(second > first)

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.awaitVerified("account")
            val returned = service.platformAuthorityRevision(plugin)
            assertTrue(returned > second)
            assertEquals(0L, service.platformAuthorityRevision("unrelated"))

            assertEquals(PlatformUiActionResult.Completed, service.refreshPlatformLogin("main", plugin))
            val refreshed = service.platformAuthorityRevision(plugin)
            assertTrue(refreshed > returned)
            assertEquals(PlatformUiActionResult.Completed, service.stopPlatform("main", plugin))
            val stopped = service.platformAuthorityRevision(plugin)
            assertTrue(stopped > refreshed)
            assertEquals(PlatformUiActionResult.Completed, service.logoutPlatform("main", plugin))
            assertTrue(service.platformAuthorityRevision(plugin) > stopped)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun unavailableVoiceKeepsUntimedPlatformTranscriptButCannotAnswerAnExcerpt() = runBlocking {
        val fixture = Fixture.create()
        try {
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val sink = fixture.sink()
            fun voice(id: String, text: String, size: Long? = null): PlatformInboundEnvelope =
                fixture.envelope(route, id, text).let {
                    it.copy(message = it.message.copy(segments = listOf(
                        AgentMessageSegment.Text(text),
                        AgentMessageSegment.Audio(MediaResourceReference(id, "audio/ogg", sizeBytes = size, scope = route)),
                    ))).withSegmentDetails(mapOf(1 to PlatformSegmentDetails(
                        voice = true, transcript = "PLATFORM_VOICE_SENTINEL", durationMillis = null,
                    )))
                }
            fixture.awaitAccount(voice("missing-voice", "VOICE_REQUEST"), sink)
            val full = fixture.awaitRequest("PLATFORM_VOICE_SENTINEL")
            assertTrue(full.messages.toString().contains("Audio original unavailable"))
            fixture.awaitStage("voice completed") {
                fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" }
            }
            fixture.awaitDelivery("fixture response", "DELIVERED")
            fixture.awaitAccount(voice("range-voice", "RANGE_REQUEST 0:01-0:02"), sink)
            val range = fixture.awaitRequest("RANGE_REQUEST")
            assertFalse(range.messages.toString().contains("PLATFORM_VOICE_SENTINEL"))
            assertTrue(range.messages.toString().contains("Time range unavailable"))
            fixture.awaitStage("range completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 2
            }
            fixture.awaitAccount(voice("large-voice", "LARGE_REQUEST", MediaProcessingLimits.AV_BYTES + 1), sink)
            val large = fixture.awaitRequest("LARGE_REQUEST")
            assertTrue(large.messages.toString().contains("Audio exceeds the input limit"))
            val display = withTimeout(15_000) {
                fixture.service.conversation("main").first { conversation ->
                    conversation.messages.any { it.text.contains("LARGE_REQUEST") }
                }
            }.messages.first { it.text.contains("LARGE_REQUEST") }
            assertTrue(display.parts.any { it is ChatDisplayPart.Attachment && it.tooLarge })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun wechatInlineQuoteCanReturnItsOwnImage() = runBlocking {
        val fixture = Fixture.create(pluginId = "wechat")
        try {
            fixture.gateway.supportsVision = true
            fixture.gateway.replyWithMedia = true
            fixture.handle.peer.value = "owner"
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            val route = MessageRoute("wechat", "owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE)
            val bytes = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
            )
            fixture.handle.media["inline"] = route to bytes
            val input = fixture.envelope(route, "inline-request", "请把引用的图片发回来").let {
                it.copy(message = it.message.copy(segments = listOf(
                    AgentMessageSegment.Image(MediaResourceReference("inline", "image/png", scope = route)),
                    AgentMessageSegment.Text("请把引用的图片发回来"),
                ))).withSegmentDetails(mapOf(0 to PlatformSegmentDetails(inlineQuote = true)))
            }
            fixture.awaitAccount(input, fixture.sink())
            fixture.awaitDelivery("RETURNED", "DELIVERED")
            assertArrayEquals(bytes, fixture.handle.mediaSent.single())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun priorImageIsSelectedPastAnUnrelatedDocument() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.supportsVision = true
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val bytes = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
            )
            fixture.handle.media["image"] = route to bytes
            fixture.handle.media["document"] = route to "document".toByteArray()
            fixture.handle.mediaTypes["document"] = "text/plain"
            val sink = fixture.sink()
            suspend fun send(id: String, segment: AgentMessageSegment) {
                val input = fixture.envelope(route, id, id).let {
                    it.copy(message = it.message.copy(segments = listOf(AgentMessageSegment.Text(id), segment)))
                }
                fixture.awaitAccount(input, sink)
                fixture.awaitStage("source completion") {
                    fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" && it.sequence ==
                        fixture.database.platformRouteDao().getTriggeredInboundForTurn("main", it.sequence)?.turnSequence }
                }
            }
            send("image-source", AgentMessageSegment.Image(MediaResourceReference("image", "image/png", scope = route)))
            send("document-source", AgentMessageSegment.File(MediaResourceReference("document", "text/plain", scope = route)))
            fixture.awaitStage("both sources") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 2
            }
            fixture.gateway.replyWithMedia = true
            fixture.awaitAccount(fixture.envelope(route, "request", "把刚才那张发回来"), sink)
            fixture.awaitDelivery("RETURNED", "DELIVERED")
            assertArrayEquals(bytes, fixture.handle.mediaSent.single())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun requestedMediaIsQueuedAndDeliveredToOriginalPlatformOnly() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.supportsVision = true
            fixture.gateway.replyWithMedia = true
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val bytes = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
            )
            fixture.handle.media["original-image"] = route to bytes
            val envelope = fixture.envelope(route, "media-request", "请把这张图片发回来").let {
                it.copy(message = it.message.copy(segments = listOf(
                    AgentMessageSegment.Text("请把这张图片发回来"),
                    AgentMessageSegment.Image(MediaResourceReference("original-image", "image/png", scope = route)),
                )))
            }
            fixture.awaitAccount(envelope, fixture.sink())
            fixture.awaitDelivery("RETURNED", "DELIVERED")
            assertEquals(1, fixture.handle.mediaSent.size)
            assertArrayEquals(bytes, fixture.handle.mediaSent.single())
            val sent = fixture.handle.sent.single()
            assertEquals(route, sent.target)
            assertNull("Private delivery must follow the saved null reference", sent.reference)
            assertTrue(sent.segments.any { it is AgentMessageSegment.Image })
            assertTrue(sent.segments.none { it is AgentMessageSegment.File })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun appMediaReplyReturnsOnlyToItsLocalTranscript() = runBlocking {
        val fixture = Fixture.create()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "media-reply-${UUID.randomUUID()}.txt")
        try {
            file.writeText("local document")
            fixture.gateway.replyWithMedia = true
            fixture.service.sendParts("main", listOf(
                ChatInputPart.Text("请把这个文件发回来"),
                ChatInputPart.Attachment(android.net.Uri.fromFile(file), ChatMediaKind.FILE),
            ))
            val conversation = withTimeout(15_000) {
                fixture.service.conversation("main").first { value ->
                    value.messages.any { it.assistant && it.text.contains("RETURNED") &&
                        it.parts.any { part -> part is ChatDisplayPart.Attachment } }
                }
            }
            assertTrue(conversation.messages.any { it.assistant && it.text.contains("RETURNED") })
            assertTrue(fixture.handle.sent.isEmpty())
        } finally {
            fixture.close()
            file.delete()
        }
    }

    @Test
    fun mediaRevocationAndUnknownReceiptsNeverSendOrRetry() = runBlocking {
        for (revoke in listOf(true, false)) {
            val fixture = Fixture.create()
            try {
                fixture.gateway.supportsVision = true
                fixture.gateway.replyWithMedia = true
                val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
                val bytes = java.util.Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
                )
                fixture.handle.media["image"] = route to bytes
                val gate = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
                if (revoke) fixture.handle.mediaGate = gate
                else fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
                val input = fixture.envelope(route, "media-request", "请把这张图片发回来").let {
                    it.copy(message = it.message.copy(segments = listOf(
                        AgentMessageSegment.Text("请把这张图片发回来"),
                        AgentMessageSegment.Image(MediaResourceReference("image", "image/png", scope = route)),
                    )))
                }
                fixture.awaitAccount(input, fixture.sink())
                if (revoke) {
                    withTimeout(15_000) { gate.first.await() }
                    fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "other")
                    gate.second.complete(Unit)
                    fixture.awaitDelivery("RETURNED", "FAILED")
                    assertTrue(fixture.handle.sent.isEmpty())
                    assertTrue(fixture.handle.mediaSent.isEmpty())
                } else {
                    fixture.awaitDelivery("RETURNED", "UNKNOWN")
                    delay(300)
                    assertEquals(1, fixture.handle.sent.size)
                    assertEquals(1, fixture.handle.mediaSent.size)
                }
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun explicitReferenceAndSameSourceHistoryWorkWithoutFallbackForMissingReference() = runBlocking {
        for (explicit in listOf(true, false)) {
            val fixture = Fixture.create()
            try {
                fixture.gateway.supportsVision = true
                val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
                val bytes = java.util.Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
                )
                fixture.handle.media["first"] = route to bytes
                val original = fixture.envelope(route, "original", "Original image").let {
                    it.copy(message = it.message.copy(segments = listOf(
                        AgentMessageSegment.Text("Original image"),
                        AgentMessageSegment.Image(MediaResourceReference("first", "image/png", scope = route)),
                    )))
                }
                val sink = fixture.sink()
                fixture.awaitAccount(original, sink)
                fixture.awaitStage("original complete") {
                    fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 1
                }
                fixture.awaitDelivery("fixture response", "DELIVERED")
                fixture.gateway.replyWithMedia = true
                val request = fixture.envelope(route, "request", if (explicit) "请把引用的图片发回来" else "把刚才那张发回来")
                    .let { if (explicit) it.copy(message = it.message.copy(reference = MessageReference(route, "original"))) else it }
                fixture.awaitAccount(request, sink)
                fixture.awaitDelivery("RETURNED", "DELIVERED")
                assertEquals(1, fixture.handle.mediaSent.size)
                assertArrayEquals(bytes, fixture.handle.mediaSent.single())
                assertNull("Private reply must preserve the saved null reference", fixture.handle.sent.last().reference)
                val missing = fixture.envelope(route, "missing-request", "请把引用的图片发回来").let {
                    it.copy(message = it.message.copy(reference = MessageReference(route, "missing")))
                }
                fixture.awaitAccount(missing, sink)
                fixture.awaitStage("missing reference complete") {
                    fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 3
                }
                assertEquals(1, fixture.handle.mediaSent.size)
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun orderedMediaAndReferencesSurviveHostRestartWithoutRebinding() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.supportsVision = true
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val sink = fixture.sink()
            val bytes = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/Vx8AAAAASUVORK5CYII=",
            )
            fixture.handle.media["image"] = route to bytes
            val image = AgentMessageSegment.Image(MediaResourceReference("image", "image/png", scope = route))
            val first = fixture.envelope(route, "original", "FIRST").let {
                it.copy(message = it.message.copy(segments = listOf(
                    AgentMessageSegment.Text("FIRST"), image, AgentMessageSegment.Text("AFTER_IMAGE"),
                    AgentMessageSegment.Unknown("future"),
                )))
            }
            fixture.awaitAccount(first, sink)
            fixture.awaitRequest("FIRST")
            fixture.awaitStage("original completion") {
                fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" }
            }
            val second = fixture.envelope(route, "reply", "SECOND_START").let {
                it.copy(message = it.message.copy(reference = MessageReference(route, "original"),
                    segments = listOf(AgentMessageSegment.Text("SECOND_START"), image, AgentMessageSegment.Text("SECOND_END"))))
            }
            fixture.awaitAccount(second, sink)
            val request = fixture.awaitRequest("SECOND_START")
            val input = request.messages.last { it.role == ModelRole.USER }.content
            assertTrue(input.any { it is ModelContentPart.Image })
            val start = input.indexOfFirst { it is ModelContentPart.Text && it.value.contains("SECOND_START") }
            val end = input.indexOfFirst { it is ModelContentPart.Text && it.value.contains("SECOND_END") }
            assertTrue(start >= 0 && end > start)
            assertTrue(input.subList(start + 1, end).any { it is ModelContentPart.Image })
            fixture.awaitStage("reply completion") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 2
            }
            fixture.restart()
            val replay = fixture.service.conversation("main").first { conversation ->
                conversation.messages.any { it.text.contains("SECOND_START") }
            }.messages.first { it.text.contains("SECOND_START") }
            assertEquals("original", replay.reference?.messageId)
            assertTrue(replay.reference?.parts?.any { it is ChatDisplayPart.Attachment && it.kind == ChatMediaKind.IMAGE && it.uri != null } == true)
            assertTrue(replay.parts[0] is ChatDisplayPart.Text && replay.parts[1] is ChatDisplayPart.Attachment &&
                replay.parts[2] is ChatDisplayPart.Text)
            val originalChat = fixture.service.conversation("main").first().messages.first { it.text.contains("FIRST") }
            fixture.service.sendParts("main", listOf(ChatInputPart.Text("APP_QUOTE")), originalChat.id)
            val appRequest = fixture.awaitRequest("APP_QUOTE")
            assertTrue(appRequest.messages.last { it.role == ModelRole.USER }.content.any { it is ModelContentPart.Image })
            fixture.awaitStage("app quote completion") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 3
            }
            val dao = fixture.database.platformRouteDao()
            val original = requireNotNull(dao.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route, false), "original"))
            fixture.database.openHelper.writableDatabase.execSQL("DELETE FROM platform_inbound_inbox WHERE id = ?", arrayOf(original.id))
            fixture.awaitAccount(fixture.envelope(route, "original", "REBOUND"), fixture.sink())
            fixture.restart()
            val after = fixture.service.conversation("main").first { conversation ->
                conversation.messages.any { it.text.contains("SECOND_START") }
            }.messages.first { it.text.contains("SECOND_START") }
            assertEquals("original", after.reference?.messageId)
            assertTrue(after.reference?.parts.orEmpty().isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun pairedPrivateTurnCanManageTasksAndCreateCardsUntilOwnerChanges() = runBlocking {
        val fixture = Fixture.create(pluginId = "wechat")
        try {
            fixture.handle.peer.value = "peer"
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "bot")
            fixture.gateway.holdMarker = "TASK_OWNER"
            val route = MessageRoute("wechat", "peer", "bot", "peer", fixture.identity, PlatformMessageScene.PRIVATE)
            val envelope = fixture.envelope(route, "owner-message", "TASK_OWNER")
            fixture.awaitAccount(envelope, fixture.sink())
            fixture.awaitRequest("TASK_OWNER")
            val turn = requireNotNull(fixture.database.turnDao().latest("main"))
            val taskPlugin = ToolInstallationIdentity("scheduled-tasks", "tasks")
            val stamp = ToolExecutionContext::class.java.declaredMethods.single {
                it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
            }
            fun context(session: String = "main", message: AgentMessage = envelope.message): ToolExecutionContext {
                val raw = ToolExecutionContext(session, turn.sequence, turn.attemptId, turn.sequence, ToolScope.MAIN_SESSION,
                    turn.executionId, message, taskPlugin)
                val initiator = AgentTurnInitiator(message.origin, message.messageId)
                    .withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE)
                return stamp.invoke(raw, initiator, false) as ToolExecutionContext
            }
            val owner = context()
            assertTrue(fixture.service.isCurrentScheduledTaskAuthority(taskPlugin, owner))
            assertTrue(fixture.service.isAuthorizedMainTaskCreate(taskPlugin, ModelToolCall("create", "ScheduledTasks",
                """{"action":"create"}"""), owner))
            assertFalse(fixture.service.isCurrentScheduledTaskAuthority(taskPlugin, context(session = "dedicated")))
            assertFalse(fixture.service.isCurrentScheduledTaskAuthority(taskPlugin,
                context(message = envelope.message.copy(origin = route.copy(actorId = "other")))))
            fixture.handle.peer.value = "replacement"
            assertFalse(fixture.service.isCurrentScheduledTaskAuthority(taskPlugin, owner))
            assertFalse(fixture.service.isAuthorizedMainTaskCreate(taskPlugin, ModelToolCall("create", "ScheduledTasks",
                """{"action":"create"}"""), owner))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun wechatPairsFirstPrivateMessageAndRevokesOldPeerOnChange() = runBlocking {
        val fixture = Fixture.create(pluginId = "wechat")
        try {
            val routes = fixture.database.platformRouteDao()
            val sink = fixture.sink()
            fun route(peer: String, scene: PlatformMessageScene = PlatformMessageScene.PRIVATE) =
                MessageRoute("wechat", peer, "account", peer, fixture.identity, scene)
            val firstRoute = route("peer-one")
            // No authority exists before the authenticated pairing response.
            assertTrue(sink.accept(fixture.envelope(firstRoute, "before", "BEFORE_PAIR")) is PlatformInboundResult.Rejected)
            fixture.handle.peer.value = "peer-one"
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            // The first ingress must also establish the pairing barrier if the watcher has not run yet.
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(firstRoute, "first", "WECHAT_FIRST")))
            fixture.awaitVerified("account")
            assertEquals("peer-one", routes.getOwnerBinding(fixture.identity, "account")?.actorId)
            val first = requireNotNull(routes.scopedInbound(
                "wechat", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, firstRoute, false), "first",
            ))
            assertEquals("main", first.sessionId)
            fixture.awaitRequest("WECHAT_FIRST")
            fixture.awaitDelivery("fixture response", "DELIVERED")
            assertEquals("first", fixture.handle.contexts.first().second)
            assertEquals(firstRoute, fixture.handle.contexts.first().first.target)
            val target = MessageReference(firstRoute, "first")
            assertNull(fixture.service.manualReplyTarget("main", first.id).first())
            assertTrue(fixture.service.sendManualReply("main", first.id, target, "WECHAT_MANUAL") is PlatformUiActionResult.Rejected)

            for (invalid in listOf(
                route("stranger"),
                firstRoute.copy(conversationId = "stranger"),
                firstRoute.copy(accountId = "other-account"),
                route("peer-one", PlatformMessageScene.GROUP),
            )) {
                assertTrue(sink.accept(fixture.envelope(invalid, "invalid", "WECHAT_DENIED")) is PlatformInboundResult.Rejected)
            }
            fixture.handle.peer.value = "peer-two"
            assertTrue(sink.accept(fixture.envelope(firstRoute, "old", "WECHAT_OLD")) is PlatformInboundResult.Rejected)
            val secondRoute = route("peer-two")
            fixture.awaitAccount(fixture.envelope(secondRoute, "second", "WECHAT_SECOND"), sink)
            val second = requireNotNull(routes.scopedInbound(
                "wechat", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, secondRoute, false), "second",
            ))
            assertEquals("main", second.sessionId)
            assertEquals("peer-two", routes.getOwnerBinding(fixture.identity, "account")?.actorId)
            assertFalse(fixture.service.authorizeScopedReply(first))
            assertTrue(fixture.service.sendManualReply("main", first.id, target, "STALE_PEER") is PlatformUiActionResult.Rejected)
            assertNull(fixture.service.manualReplyTarget("main", second.id).first())
            assertTrue(fixture.service.sendManualReply("main", second.id, MessageReference(secondRoute, "second"), "WECHAT_MANUAL") is PlatformUiActionResult.Rejected)
            fixture.awaitRequest("WECHAT_SECOND")
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("WECHAT_DENIED") })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun wechatRejectsPermissionSnapshotAfterPairedPeerChanges() = runBlocking {
        val fixture = Fixture.create(checkToolAccess = true, pluginId = "wechat")
        try {
            val permissions = requireNotNull(fixture.permissions)
            fixture.handle.peer.value = "peer-one"
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.awaitVerified("account")
            val original = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.toolPermissionSourceSnapshots.first { it["wechat"]?.ownerActorId == "peer-one" }["wechat"]
            })
            val key = ToolPermissionKey("elymbot.current-time", ToolPermissionSource.PLATFORM_OWNER, platformId = "wechat")
            fixture.service.setPlatformToolPermission(key, ToolPermissionLevel.ALLOW, original)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(key))

            fixture.handle.peer.value = "peer-two"
            val replacement = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.toolPermissionSourceSnapshots.first { it["wechat"]?.ownerActorId == "peer-two" }["wechat"]
            })
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(key))
            val stale = runCatching { fixture.service.setPlatformToolPermission(key, ToolPermissionLevel.ALLOW, original) }
            assertTrue(stale.isFailure)
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(key))
            fixture.service.setPlatformToolPermission(key, ToolPermissionLevel.ALLOW, replacement)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(key))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqHostingSwitchPersistsAndDiscardsPendingWait() = runBlocking {
        val fixture = Fixture.create(pluginId = "qq")
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val defaults = platformAccountDefaults(PlatformAccountType.SHARED, qq = true)
            policies.save(fixture.identity, "", null, defaults)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "123456")
            fixture.awaitVerified("123456")
            var snapshot = requireNotNull(policies.read(fixture.identity, "123456"))
            assertFalse(snapshot.settings.hosting.autoReplyEnabled)
            val waiting = snapshot.settings.copy(rules = snapshot.settings.rules.copy(whitelistEnabled = false), hosting = snapshot.settings.hosting.copy(
                autoReplyEnabled = true, mode = PlatformHostingMode.AFTER_TIMEOUT, replyDelayMillis = 600_000,
            ))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", snapshot.revision, waiting, false,
            ))
            val route = MessageRoute("qq", "private:111", "123456", "111", fixture.identity, PlatformMessageScene.PRIVATE)
            val key = PlatformHostingKey(fixture.identity, "123456", "private:111", actorId = "111")
            assertEquals(PlatformInboundResult.Accepted, fixture.sink().accept(fixture.envelope(route, "waiting", "WAITING")))
            assertNotNull(policies.hosting(key, route).firstUnansweredAt)
            snapshot = requireNotNull(policies.read(fixture.identity, "123456"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", snapshot.revision,
                snapshot.settings.copy(hosting = snapshot.settings.hosting.copy(autoReplyEnabled = false)), false,
            ))
            assertNull(policies.hosting(key, route).firstUnansweredAt)
            val inbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                "qq", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), "waiting",
            ))
            assertEquals("STALE", inbox.status)
            fixture.restart()
            snapshot = requireNotNull(policies.read(fixture.identity, "123456"))
            assertFalse(snapshot.settings.hosting.autoReplyEnabled)
            assertEquals(PlatformHostingMode.AFTER_TIMEOUT, snapshot.settings.hosting.mode)
            assertEquals(600_000L, snapshot.settings.hosting.replyDelayMillis)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqAccountPausePersistsAndOnlyNewAutomaticMessagesResume() = runBlocking {
        val fixture = Fixture.create(pluginId = "qq")
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            policies.save(fixture.identity, "", null, platformAccountDefaults(PlatformAccountType.SHARED))
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "123456")
            fixture.awaitVerified("123456")
            val original = requireNotNull(policies.read(fixture.identity, "123456"))
            val rules = PlatformAdmissionRules(privateUsers = setOf("111", "222", "333"))
            val manual = original.settings.copy(rules = rules)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", original.revision, manual, false,
            ))
            fun route(actor: String) = MessageRoute("qq", "private:$actor", "123456", actor, fixture.identity, PlatformMessageScene.PRIVATE)
            fun scope(actor: String) = platformConversationScopeId(fixture.identity, route(actor), false)
            suspend fun source(actor: String, id: String, text: String): PlatformInboundInboxEntity {
                assertEquals(PlatformInboundResult.Accepted, fixture.sink().accept(fixture.envelope(route(actor), id, text)))
                return requireNotNull(fixture.database.platformRouteDao().scopedInbound("qq", fixture.identity.instanceId, scope(actor), id))
            }
            val explicit = source("222", "explicit", "EXPLICIT")
            assertEquals(PlatformUiActionResult.Completed, fixture.service.setPlatformConversationPaused(explicit.sessionId, explicit.id, true))
            val explicitKey = PlatformHostingKey(fixture.identity, "123456", "private:222", actorId = "222")
            val explicitUntil = requireNotNull(policies.hosting(explicitKey, route("222")).pausedUntil)
            val current = requireNotNull(policies.read(fixture.identity, "123456"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", current.revision,
                current.settings.copy(hosting = current.settings.hosting.copy(mode = PlatformHostingMode.ALWAYS, autoReplyEnabled = true)), false,
            ))
            fixture.gateway.holdMarker = "OLD_AUTO"
            val old = source("111", "old", "OLD_AUTO")
            fixture.awaitRequest("OLD_AUTO")
            assertEquals(PlatformUiActionResult.Completed, fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "123456", 7))
            val until = requireNotNull(policies.accountPause(fixture.identity, "123456").pausedUntil)
            assertTrue(until > System.currentTimeMillis())
            val paused = source("333", "paused", "PAUSED_AUTO")
            assertEquals("CONTEXT_ONLY", paused.processing)
            val target = requireNotNull(fixture.service.manualReplyTarget(paused.sessionId, paused.id).first { it != null })
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(paused.sessionId, paused.id, target, "MANUAL_DURING_PAUSE"))
            fixture.awaitDelivery("MANUAL_DURING_PAUSE", "DELIVERED")
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("PAUSED_AUTO") })
            fixture.restart()
            val live = withTimeout(15_000) { fixture.service.platformAccountSettings("main", "qq").first { it?.accountId == "123456" } }
            assertEquals(until, live?.hostingPausedUntil)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "123456", null))
            assertEquals(explicitUntil, policies.hosting(explicitKey, route("222")).pausedUntil)
            assertFalse(policies.accountPause(fixture.identity, "123456").blocksAutomatic(System.currentTimeMillis() + 1, System.currentTimeMillis()))
            assertFalse(fixture.service.authorizeScopedReply(old))
            source("333", "new", "NEW_AUTO")
            fixture.awaitRequest("NEW_AUTO")
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("PAUSED_AUTO") })
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "654321")
            fixture.awaitVerified("654321")
            assertTrue(fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "123456", 1) is PlatformUiActionResult.Rejected)
            assertNull(policies.accountPause(fixture.identity, "654321").pausedUntil)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialAdmissionUsesObservedOwnerAndNeverSendsUnselectedBodiesToModel() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(pluginId = pluginId)
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            fixture.awaitVerified("account")
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, qqOfficialAccountDefaults(), false,
            ))
            val routes = fixture.database.platformRouteDao()
            val previous = requireNotNull(routes.getOwnerBinding(fixture.identity, "account"))
            routes.markOwnerUnbound(previous.pluginId, previous.installationInstanceId, previous.accountId,
                previous.autoGrantedPrivatePermission, System.currentTimeMillis())

            fun route(actor: String) = MessageRoute(
                pluginId, actor, "account", actor, fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fun inbound(actor: String, id: String, text: String) = fixture.envelope(route(actor), id, text)
            val sink = fixture.sink()
            assertTrue(sink.accept(inbound("owner", "before-owner", "UNBOUND_PRIVATE_BODY")) is PlatformInboundResult.Rejected)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("UNBOUND_PRIVATE_BODY") })

            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("owner", PlatformDirectoryKind.USER, "Owner"),
                PlatformDirectoryEntry("other", PlatformDirectoryKind.USER, "Other"),
                PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group title"),
                PlatformDirectoryEntry("member", PlatformDirectoryKind.USER, "Member title", parentId = "group"),
                PlatformDirectoryEntry("mentioned-member", PlatformDirectoryKind.USER, "Mentioned Member", parentId = "group"),
                PlatformDirectoryEntry("owner", PlatformDirectoryKind.USER, "Owner in group", parentId = "group"),
                PlatformDirectoryEntry("outsider", PlatformDirectoryKind.USER, "Unselected member", parentId = "group"),
            ))
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "owner"))
            fixture.awaitAccount(inbound("owner", "after-owner", "SELECTED_OWNER_BODY"), sink)
            fixture.awaitRequest("SELECTED_OWNER_BODY")
            val privateNotification = fixture.awaitNotification(predicate = {
                it.content?.body?.contains("SELECTED_OWNER_BODY") == true
            })
            val privateContent = requireNotNull(privateNotification.content)
            assertEquals("Owner", privateContent.conversationName)
            assertEquals("Owner", privateContent.senderName)
            assertFalse(privateContent.isGroupConversation)
            assertEquals(1, fixture.notificationEvents.count { it.content?.body?.contains("SELECTED_OWNER_BODY") == true })
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(inbound("owner", "after-owner", "SELECTED_OWNER_BODY")))
            assertEquals(1, fixture.notificationEvents.count { it.content?.body?.contains("SELECTED_OWNER_BODY") == true })
            assertTrue(sink.accept(inbound("other", "not-owner", "UNSELECTED_OWNER_BODY")) is PlatformInboundResult.Rejected)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("UNSELECTED_OWNER_BODY") })

            val policy = requireNotNull(policies.read(fixture.identity, "account"))
            val allowlist = policy.settings.copy(rules = policy.settings.rules.copy(
                privateMode = PlatformPrivateMode.ALLOWLIST,
                privateUsers = setOf("other"),
                groupRules = mapOf("group" to PlatformGroupRules(
                    memberIds = setOf("member", "owner"),
                    triggers = setOf(PlatformGroupTrigger.MENTION),
                )),
            ))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", policy.revision, allowlist, false,
            ))
            fun groupInbound(
                groupId: String,
                actorId: String,
                messageId: String,
                body: String,
                includeOtherMention: Boolean = false,
                includeBotMention: Boolean = true,
            ) = PlatformInboundEnvelope(
                AgentMessage(
                    messageId,
                    origin = MessageRoute(pluginId, groupId, "account", actorId, fixture.identity, PlatformMessageScene.GROUP),
                    segments = buildList {
                        if (body.isNotBlank()) add(AgentMessageSegment.Text(body))
                        if (includeBotMention) add(AgentMessageSegment.Mention("account", "Visible Bot"))
                        if (includeOtherMention) add(AgentMessageSegment.Mention("mentioned-member", "Mentioned Member"))
                    },
                ),
                PlatformInboundProcessing.TRIGGER_AGENT,
                PlatformHistoryVisibility.GROUP_MEMBER,
                PlatformMessageAuthorship.OTHER,
            )
            val contextOnlyGroupMessage = groupInbound(
                "group", "member", "authorized-group-without-at", "GROUP_CONTEXT_ONLY_BODY", includeBotMention = false,
            )
            assertEquals(PlatformInboundResult.Accepted, sink.accept(contextOnlyGroupMessage))
            val contextOnlyScope = platformConversationScopeId(fixture.identity, contextOnlyGroupMessage.message.origin, false)
            val contextOnlyInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, fixture.identity.instanceId, contextOnlyScope, "authorized-group-without-at",
            ))
            assertEquals(PlatformInboundProcessing.CONTEXT_ONLY.name, contextOnlyInbox.processing)
            assertEquals("STORED_CONTEXT", contextOnlyInbox.status)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("GROUP_CONTEXT_ONLY_BODY") })
            assertTrue(fixture.notificationEvents.none { it.content?.body?.contains("GROUP_CONTEXT_ONLY_BODY") == true })
            assertTrue(sink.accept(groupInbound("unknown-group", "member", "unknown-group-at", "UNAUTHORIZED_GROUP_BODY")) is
                PlatformInboundResult.Rejected)
            assertTrue(sink.accept(groupInbound("group", "outsider", "unselected-member-at", "UNAUTHORIZED_MEMBER_BODY")) is
                PlatformInboundResult.Rejected)
            val authorizedGroup = groupInbound(
                "group", "member", "authorized-group-at", "AUTHORIZED_GROUP_BODY", includeOtherMention = true,
            )
            fixture.awaitAccount(authorizedGroup, sink)
            val authorizedGroupRequest = fixture.awaitRequest("AUTHORIZED_GROUP_BODY")
            val authorizedGroupModelText = authorizedGroupRequest.messages.last { it.role == ModelRole.USER }
                .content.filterIsInstance<ModelContentPart.Text>().joinToString("") { it.value }
            assertTrue(authorizedGroupModelText.contains("@Visible Bot"))
            assertTrue(authorizedGroupModelText.contains("[Mention mentioned-member (Mentioned Member)]"))
            assertFalse(authorizedGroupModelText.contains("account"))
            val groupNotification = fixture.awaitNotification(predicate = {
                it.content?.body?.contains("AUTHORIZED_GROUP_BODY") == true
            })
            val groupContent = requireNotNull(groupNotification.content)
            assertEquals("Group title", groupContent.conversationName)
            assertEquals("Member title", groupContent.senderName)
            assertTrue(groupContent.isGroupConversation)
            assertEquals(1, fixture.notificationEvents.count { it.content?.body?.contains("AUTHORIZED_GROUP_BODY") == true })
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(authorizedGroup))
            assertEquals(1, fixture.notificationEvents.count { it.content?.body?.contains("AUTHORIZED_GROUP_BODY") == true })
            val groupScope = platformConversationScopeId(fixture.identity, authorizedGroup.message.origin, false)
            val groupInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, fixture.identity.instanceId, groupScope, "authorized-group-at",
            ))
            assertNotEquals("main", groupInbox.sessionId)
            val storedGroupMentions = fixture.database.platformRouteDao().inboundSegments(groupInbox.id)
                .filter { it.kind == "STRUCTURED" }
                .mapNotNull { row -> row.textValue?.let { AgentMessageJson.decodeSegment(Json.parseToJsonElement(it).jsonObject) } }
                .filterIsInstance<AgentMessageSegment.Mention>()
            assertTrue(storedGroupMentions.any { !it.all && it.accountId == "account" })

            fixture.awaitStage("group message turn completed") {
                fixture.database.turnDao().observeForSession(groupInbox.sessionId).first().any { it.status == "COMPLETED" }
            }
            val beforeMentionOnly = fixture.gateway.requests.size
            fixture.awaitAccount(groupInbound("group", "member", "authorized-mention-only", ""), sink)
            fixture.awaitStage("mention-only model input") {
                fixture.gateway.requests.drop(beforeMentionOnly).any { request ->
                    request.messages.lastOrNull { it.role == ModelRole.USER }?.content
                        ?.filterIsInstance<ModelContentPart.Text>()?.joinToString("") { it.value }
                        ?.contains("@Visible Bot") == true
                }
            }
            val mentionOnlyRequest = fixture.gateway.requests.drop(beforeMentionOnly)
                .last { request -> request.messages.lastOrNull { it.role == ModelRole.USER }?.content
                    ?.filterIsInstance<ModelContentPart.Text>()?.joinToString("") { it.value }
                    ?.contains("@Visible Bot") == true }
            val userMessages = mentionOnlyRequest.messages.filter { it.role == ModelRole.USER }
            val mentionOnlyText = userMessages.last().content.filterIsInstance<ModelContentPart.Text>()
                .joinToString("") { it.value }
            val userHistoryText = userMessages.flatMap { message ->
                message.content.filterIsInstance<ModelContentPart.Text>().map { it.value }
            }.joinToString("\n")
            assertTrue(mentionOnlyText.isNotBlank())
            assertFalse(userHistoryText.contains("account"))
            assertTrue(userHistoryText.contains("AUTHORIZED_GROUP_BODY"))
            assertTrue(userHistoryText.contains("[Mention mentioned-member (Mentioned Member)]"))

            val authorizedOwnerGroup = groupInbound("group", "owner", "authorized-owner-group-at", "AUTHORIZED_OWNER_GROUP_BODY")
            fixture.awaitAccount(authorizedOwnerGroup, sink)
            fixture.awaitRequest("AUTHORIZED_OWNER_GROUP_BODY")
            val ownerGroupScope = platformConversationScopeId(fixture.identity, authorizedOwnerGroup.message.origin, false)
            val ownerGroupInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, fixture.identity.instanceId, ownerGroupScope, "authorized-owner-group-at",
            ))
            assertNotEquals("main", ownerGroupInbox.sessionId)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("UNAUTHORIZED_GROUP_BODY") })
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("UNAUTHORIZED_MEMBER_BODY") })
            val saved = requireNotNull(policies.read(fixture.identity, "account"))
            assertTrue(fixture.service.savePlatformAccountSettings("main", fixture.identity, "account", saved.revision,
                saved.settings.copy(rules = saved.settings.rules.copy(privateUsers = setOf("invented"))), false) is
                PlatformUiActionResult.Rejected)
            fixture.handle.replaceObservedDirectory(emptyList())
            val unchanged = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", unchanged.revision,
                unchanged.settings.copy(rules = unchanged.settings.rules.copy(privateUsers = emptySet())), false,
            ))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialGroupMemberPolicySavesObservedScopeAndAllowsNullMemberIds() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            fixture.awaitVerified("account")
            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group"),
                PlatformDirectoryEntry("other-group", PlatformDirectoryKind.GROUP, "Other group"),
                PlatformDirectoryEntry("member", PlatformDirectoryKind.USER, "Member", parentId = "group"),
                PlatformDirectoryEntry("other-member", PlatformDirectoryKind.USER, "Other member", parentId = "other-group"),
            ))
            val initial = requireNotNull(policies.read(fixture.identity, "account"))
            val officialDefaults = qqOfficialAccountDefaults()
            val allMembers = officialDefaults.copy(rules = officialDefaults.rules.copy(
                groupRules = mapOf("group" to PlatformGroupRules(
                    memberIds = null,
                    triggers = setOf(PlatformGroupTrigger.MENTION),
                )),
            ))
            val firstSave = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", initial.revision, allMembers, false,
            )
            assertEquals("save official defaults with an observed all-member group", PlatformUiActionResult.Completed, firstSave)

            val opened = requireNotNull(policies.read(fixture.identity, "account"))
            val unobservedGroup = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", opened.revision,
                opened.settings.copy(rules = opened.settings.rules.copy(
                    groupRules = opened.settings.rules.groupRules + ("unobserved" to PlatformGroupRules(
                        memberIds = null,
                        triggers = setOf(PlatformGroupTrigger.MENTION),
                    )),
                )), false,
            )
            assertEquals("reject an unobserved new group",
                PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict), unobservedGroup)

            val selectedBase = requireNotNull(policies.read(fixture.identity, "account"))
            val selected = selectedBase.settings.copy(rules = selectedBase.settings.rules.copy(
                groupRules = mapOf("group" to PlatformGroupRules(
                    memberIds = setOf("member"),
                    triggers = setOf(PlatformGroupTrigger.MENTION),
                )),
            ))
            val selectObservedMember = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", selectedBase.revision, selected, false,
            )
            assertEquals("select a member observed in this group", PlatformUiActionResult.Completed, selectObservedMember)
            val selectedPolicy = requireNotNull(policies.read(fixture.identity, "account"))
            val crossGroupMember = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", selectedPolicy.revision,
                selectedPolicy.settings.copy(rules = selectedPolicy.settings.rules.copy(
                    groupRules = mapOf("group" to PlatformGroupRules(
                        memberIds = setOf("other-member"),
                        triggers = setOf(PlatformGroupTrigger.MENTION),
                    )),
                )), false,
            )
            assertEquals("reject a member observed only in another group",
                PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict), crossGroupMember)

            val beforeDisable = requireNotNull(policies.read(fixture.identity, "account"))
            val disableGroup = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeDisable.revision,
                beforeDisable.settings.copy(rules = beforeDisable.settings.rules.copy(
                    groupRules = mapOf("group" to beforeDisable.settings.rules.groupRules.getValue("group").copy(enabled = false)),
                )), false,
            )
            assertEquals("disable an existing group while preserving its member selection", PlatformUiActionResult.Completed, disableGroup)
            fixture.handle.replaceObservedDirectory(emptyList())
            val disabled = requireNotNull(policies.read(fixture.identity, "account"))
            val enableWithoutObservedGroup = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", disabled.revision,
                disabled.settings.copy(rules = disabled.settings.rules.copy(
                    groupRules = mapOf("group" to disabled.settings.rules.groupRules.getValue("group").copy(enabled = true)),
                )), false,
            )
            assertEquals("reject re-enabling a group absent from the current directory",
                PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict), enableWithoutObservedGroup)

            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group"),
            ))
            val beforeReEnable = requireNotNull(policies.read(fixture.identity, "account"))
            val reEnableExistingMember = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeReEnable.revision,
                beforeReEnable.settings.copy(rules = beforeReEnable.settings.rules.copy(
                    groupRules = mapOf("group" to beforeReEnable.settings.rules.groupRules.getValue("group").copy(enabled = true)),
                )), false,
            )
            assertEquals("re-enable an observed group while retaining its prior member selection",
                PlatformUiActionResult.Completed, reEnableExistingMember)

            val beforeNewMember = requireNotNull(policies.read(fixture.identity, "account"))
            val addUnobservedMember = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeNewMember.revision,
                beforeNewMember.settings.copy(rules = beforeNewMember.settings.rules.copy(
                    groupRules = mapOf("group" to beforeNewMember.settings.rules.groupRules.getValue("group").copy(
                        memberIds = setOf("member", "new-member"),
                    )),
                )), false,
            )
            assertEquals("reject a newly selected member absent from the current directory",
                PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict), addUnobservedMember)
            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group"),
                PlatformDirectoryEntry("new-member", PlatformDirectoryKind.USER, "New member", parentId = "group"),
            ))
            val beforeObservedMember = requireNotNull(policies.read(fixture.identity, "account"))
            val addObservedMember = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeObservedMember.revision,
                beforeObservedMember.settings.copy(rules = beforeObservedMember.settings.rules.copy(
                    groupRules = mapOf("group" to beforeObservedMember.settings.rules.groupRules.getValue("group").copy(
                        memberIds = setOf("member", "new-member"),
                    )),
                )), false,
            )
            assertEquals("add a member after observing it in the target group", PlatformUiActionResult.Completed, addObservedMember)

            fixture.handle.replaceObservedDirectory(emptyList())
            val beforeClear = requireNotNull(policies.read(fixture.identity, "account"))
            val clearSelection = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeClear.revision,
                beforeClear.settings.copy(rules = beforeClear.settings.rules.copy(
                    groupRules = mapOf("group" to beforeClear.settings.rules.groupRules.getValue("group").copy(memberIds = null)),
                )), false,
            )
            assertEquals("clear member restriction with an unavailable directory", PlatformUiActionResult.Completed, clearSelection)
            val beforeEmpty = requireNotNull(policies.read(fixture.identity, "account"))
            val selectEmptyMemberSet = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeEmpty.revision,
                beforeEmpty.settings.copy(rules = beforeEmpty.settings.rules.copy(
                    groupRules = mapOf("group" to beforeEmpty.settings.rules.groupRules.getValue("group").copy(memberIds = emptySet())),
                )), false,
            )
            assertEquals("save an empty member allowlist", PlatformUiActionResult.Completed, selectEmptyMemberSet)
            val beforeClose = requireNotNull(policies.read(fixture.identity, "account"))
            val closeGroup = fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", beforeClose.revision,
                beforeClose.settings.copy(rules = beforeClose.settings.rules.copy(
                    groupRules = mapOf("group" to beforeClose.settings.rules.groupRules.getValue("group").copy(
                        enabled = false, memberIds = null,
                    )),
                )), false,
            )
            assertEquals("disable the group and clear its member restriction", PlatformUiActionResult.Completed, closeGroup)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialAuthorizationMapsStableInstallationToOnlyItsCurrentRuntimeIdentity() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(pluginId = pluginId)
        try {
            val stable = fixture.identity
            val runtime = ToolInstallationIdentity(pluginId, "current-runtime-instance")
            fixture.access.stableMapping = stable
            fixture.access.active = runtime
            fixture.restart()
            fixture.awaitVerified("account")

            val route = MessageRoute(pluginId, "private:owner", "account", "owner", stable, PlatformMessageScene.PRIVATE)
            val envelope = fixture.envelope(route, "stable-runtime-positive", "STABLE_RUNTIME_POSITIVE")
            val currentSink = fixture.sink()
            assertEquals(PlatformInboundResult.Accepted, currentSink.accept(envelope))
            fixture.awaitRequest("STABLE_RUNTIME_POSITIVE")
            val scopeId = platformConversationScopeId(stable, route, false)
            val stored = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, stable.instanceId, scopeId, "stable-runtime-positive",
            ))
            assertEquals(stable.instanceId, stored.installationInstanceId)

            val staleRuntime = ToolInstallationIdentity(pluginId, "old-runtime-instance")
            val staleSink = fixture.service.HostPlatformInboundSink(
                staleRuntime, pluginId, fixture.handle.state, fixture.handle,
            )
            assertTrue(staleSink.accept(fixture.envelope(route, "old-runtime-negative", "OLD_RUNTIME_REJECTED")) is
                PlatformInboundResult.Rejected)

            val oldInstallation = ToolInstallationIdentity(pluginId, "old-installation-id")
            val oldRoute = route.copy(installationIdentity = oldInstallation)
            assertTrue(currentSink.accept(fixture.envelope(oldRoute, "old-installation-negative", "OLD_INSTALLATION_REJECTED")) is
                PlatformInboundResult.Rejected)
            assertTrue(fixture.gateway.requests.none { request ->
                request.messages.toString().contains("OLD_RUNTIME_REJECTED") ||
                    request.messages.toString().contains("OLD_INSTALLATION_REJECTED")
            })
            assertNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, stable.instanceId, scopeId, "old-runtime-negative",
            ))
            assertNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, oldInstallation.instanceId, platformConversationScopeId(oldInstallation, oldRoute, false),
                "old-installation-negative",
            ))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialPrivateAndGroupRepliesUseTheirOwnInboundMessageContexts() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            val privateRoute = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.gateway.replyArguments = """{"messages":[{"text":"private passive response"}]}"""
            fixture.awaitAccount(fixture.envelope(privateRoute, "private-raw-message-id", "PRIVATE_CONTEXT_TRIGGER"), fixture.sink())
            fixture.awaitRequest("PRIVATE_CONTEXT_TRIGGER")
            fixture.awaitDelivery("private passive response", ReplyDeliveryStatus.DELIVERED.name)
            val privateContext = fixture.handle.contexts.single()
            assertEquals("private-raw-message-id", privateContext.second)
            assertEquals(privateRoute, privateContext.first.target)
            assertEquals(1, fixture.handle.sent.size)

            val privateInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID,
                fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, privateRoute, false),
                "private-raw-message-id",
            ))
            val manualReference = withTimeout(15_000) {
                fixture.service.manualReplyTarget(privateInbox.sessionId, privateInbox.id).first { it != null }
            }
            assertNotNull(manualReference)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                privateInbox.sessionId, privateInbox.id, requireNotNull(manualReference), "manual passive response",
            ))
            fixture.awaitDelivery("manual passive response", ReplyDeliveryStatus.DELIVERED.name)
            assertEquals("private-raw-message-id", fixture.handle.contexts.last().second)
            assertEquals(2, fixture.handle.sent.size)

            val groupRoute = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "300003", "account", "400004", fixture.identity, PlatformMessageScene.GROUP,
            )
            val groupEnvelope = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = "group-raw-message-id",
                    origin = groupRoute,
                    target = groupRoute.copy(actorId = null),
                    segments = listOf(AgentMessageSegment.Text("GROUP_CONTEXT_TRIGGER"), AgentMessageSegment.Mention("account")),
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
                authorship = PlatformMessageAuthorship.OTHER,
            )
            fixture.gateway.replyArguments = """{"messages":[{"text":"group passive response"}]}"""
            fixture.awaitAccount(groupEnvelope, fixture.sink())
            fixture.awaitRequest("GROUP_CONTEXT_TRIGGER")
            fixture.awaitDelivery("group passive response", ReplyDeliveryStatus.DELIVERED.name)
            val groupContext = fixture.handle.contexts.single { it.second == "group-raw-message-id" }
            assertEquals(groupRoute.copy(actorId = null), groupContext.first.target)
            assertEquals(3, fixture.handle.sent.size)
            val groupScope = platformConversationScopeId(fixture.identity, groupRoute, false)
            val groupInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID, fixture.identity.instanceId, groupScope, "group-raw-message-id",
            ))
            assertNotEquals("main", groupInbox.sessionId)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialExpiredPassiveContextDoesNotFallBackToActiveSend() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            fixture.handle.unavailableContextMessageIds += "expired-raw-message-id"
            fixture.gateway.replyArguments = """{"messages":[{"text":"expired passive response"}]}"""
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.awaitAccount(fixture.envelope(route, "expired-raw-message-id", "EXPIRED_CONTEXT_TRIGGER"), fixture.sink())
            fixture.awaitRequest("EXPIRED_CONTEXT_TRIGGER")
            fixture.awaitDelivery("expired passive response", ReplyDeliveryStatus.FAILED.name)
            assertEquals(listOf("expired-raw-message-id"), fixture.handle.contexts.map { it.second })
            assertTrue(fixture.handle.sent.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialManualReplyUsesTheOriginalContextForPausedContextOnlySource() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "account", 8))
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.awaitAccount(fixture.envelope(route, "paused-manual-raw-id", "PAUSED_MANUAL_SOURCE"), fixture.sink())
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID,
                fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route, false),
                "paused-manual-raw-id",
            ))
            assertEquals(PlatformInboundProcessing.CONTEXT_ONLY.name, source.processing)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("PAUSED_MANUAL_SOURCE") })
            val reference = withTimeout(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            }
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                source.sessionId, source.id, requireNotNull(reference), "manual paused passive response",
            ))
            fixture.awaitDelivery("manual paused passive response", ReplyDeliveryStatus.DELIVERED.name)
            assertEquals(listOf("paused-manual-raw-id"), fixture.handle.contexts.map { it.second })
            val outbound = fixture.handle.contexts.single().first
            assertEquals(route, outbound.target)
            assertEquals(route, requireNotNull(reference).route)
            assertEquals("paused-manual-raw-id", reference.messageId)
            assertEquals("paused-manual-raw-id", reference.rootMessageId)
            assertEquals("paused-manual-raw-id", reference.parentMessageId)
            // QQ Official uses the separately supplied passive context without a native quote.
            assertNull(outbound.reference)
            assertEquals(listOf(AgentMessageSegment.Text("manual paused passive response")), outbound.segments)
            assertEquals(1, fixture.handle.sent.size)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun telegramStoredPrivateContextFollowsResetAndCheckpointWithoutCrossingSessions() = runBlocking {
        val fixture = Fixture.create(pluginId = "telegram")
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            val settings = telegramAccountDefaults().let {
                // A second explicitly allowed actor supplies a separate conversation for isolation checks.
                it.copy(rules = it.rules.copy(privateMode = PlatformPrivateMode.ALLOWLIST, privateUsers = setOf("other")))
            }
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, settings, false,
            ))
            assertFalse(settings.hosting.autoReplyEnabled)
            val owner = MessageRoute("telegram", "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE)
            val other = MessageRoute("telegram", "private:other", "account", "other", fixture.identity, PlatformMessageScene.PRIVATE)
            val sink = fixture.sink()
            suspend fun receive(route: MessageRoute, id: String): PlatformInboundInboxEntity {
                fixture.awaitAccount(fixture.envelope(route, id, id), sink)
                val row = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                    "telegram", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), id,
                ))
                assertEquals(PlatformInboundProcessing.CONTEXT_ONLY.name, row.processing)
                assertEquals("STORED_CONTEXT", row.status)
                return row
            }
            suspend fun visible(sessionId: String, present: Set<String>, absent: Set<String>) {
                withTimeout(15_000) {
                    fixture.service.conversation(sessionId).first { conversation ->
                        val ids = conversation.messages.map { it.id }
                        present.all { id -> ids.count { it == "platform-context:$id" } == 1 } &&
                            absent.none { "platform-context:$it" in ids }
                    }
                }
            }

            val initial = fixture.service.checkpoints("main").first().single()
            val initialContext = receive(owner, "telegram-initial-context")
            assertEquals("main", initialContext.sessionId)
            val otherContext = receive(other, "telegram-other-context")
            assertNotEquals("main", otherContext.sessionId)
            visible("main", setOf(initialContext.id), emptySet())
            visible(otherContext.sessionId, setOf(otherContext.id), emptySet())
            val otherBubble = fixture.service.conversation(otherContext.sessionId).first()
                .messages.single { it.id == "platform-context:${otherContext.id}" }
            assertNull(otherBubble.author)
            assertTrue(fixture.gateway.requests.isEmpty())

            fixture.service.send("main", "/reset", null)
            visible("main", emptySet(), setOf(initialContext.id))
            visible(otherContext.sessionId, setOf(otherContext.id), emptySet())
            assertEquals(initial.id, fixture.service.checkpoints("main").first().single().id)
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(fixture.envelope(owner, "telegram-initial-context", "telegram-initial-context")))

            fixture.service.send("main", "checkpoint seed", null)
            fixture.awaitStage("checkpoint seed completed") {
                fixture.database.turnDao().latest("main")?.status == "COMPLETED"
            }
            val before = receive(owner, "telegram-before-checkpoint")
            visible("main", setOf(before.id), setOf(initialContext.id))
            fixture.service.saveCheckpoint("main")
            val checkpoint = fixture.service.checkpoints("main").first().maxBy { it.displayNumber }
            val after = receive(owner, "telegram-after-checkpoint")
            visible("main", setOf(before.id, after.id), setOf(initialContext.id))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(
                fixture.envelope(owner, "telegram-after-checkpoint", "telegram-after-checkpoint"),
            ))
            fixture.service.restoreCheckpoint("main", checkpoint.displayNumber, checkpoint.id)
            visible("main", setOf(before.id), setOf(initialContext.id, after.id))
            visible(otherContext.sessionId, setOf(otherContext.id), emptySet())

            fixture.restart()
            visible("main", setOf(before.id), setOf(initialContext.id, after.id))
            visible(otherContext.sessionId, setOf(otherContext.id), emptySet())
            assertEquals(PlatformInboundResult.Duplicate, fixture.sink().accept(
                fixture.envelope(owner, "telegram-after-checkpoint", "telegram-after-checkpoint"),
            ))
            val next = receive(owner, "telegram-after-restore")
            visible("main", setOf(before.id, next.id), setOf(initialContext.id, after.id))
            visible(otherContext.sessionId, setOf(otherContext.id), emptySet())
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("telegram-") })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun failedManualRepliesCanBeRemovedWithoutSendingOrAffectingOtherTargets() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            assertEquals(PlatformUiActionResult.Completed, fixture.service.setPlatformAccountHostingPause(
                "main", fixture.identity, "account", 8,
            ))
            val privateRoute = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            val groupRoute = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "300003", "account", "400004", fixture.identity, PlatformMessageScene.GROUP,
            )
            val sink = fixture.sink()
            suspend fun source(route: MessageRoute, id: String): Pair<PlatformInboundInboxEntity, MessageReference> {
                fixture.awaitAccount(fixture.envelope(route, id, id, mention = route.scene == PlatformMessageScene.GROUP), sink)
                val row = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                    QQ_OFFICIAL_PLUGIN_ID, fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), id,
                ))
                var emissions = 0
                val reference = withTimeoutOrNull(15_000) {
                    fixture.service.manualReplyTarget(row.sessionId, row.id).first { emissions++; it != null }
                } ?: throw AssertionError("manual target $id: expected available, actual emissions=$emissions, available=false")
                return row to reference
            }
            suspend fun delivery(stage: String, text: String, expected: String): Pair<String, String> {
                try {
                    return fixture.awaitDelivery(text, expected, stage)
                } catch (failure: AssertionError) {
                    val statuses = fixture.database.openHelper.readableDatabase.query(
                        "SELECT d.status, COUNT(*) FROM reply_deliveries d JOIN messages m ON m.id = d.messageId " +
                            "WHERE m.text = ? AND d.targetKind = 'PLATFORM' GROUP BY d.status",
                        arrayOf(text),
                    ).use { cursor ->
                        buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1)) }
                    }
                    throw AssertionError("$stage: expected=$expected, actual status counts=$statuses", failure)
                }
            }
            val (privateSource, privateTarget) = source(privateRoute, "manual-private-source")
            val (groupSource, groupTarget) = source(groupRoute, "manual-group-source")
            assertNotEquals(privateSource.sessionId, groupSource.sessionId)
            suspend fun failed(
                source: PlatformInboundInboxEntity, target: MessageReference, text: String,
            ): Pair<String, String> {
                fixture.handle.results.add(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true))
                assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, text))
                return delivery("failure $text", text, "FAILED")
            }
            val fresh = failed(privateSource, privateTarget, "FRESH_FAILED")
            assertEquals(listOf(AgentMessageSegment.Text("FRESH_FAILED")), fixture.handle.contexts.single().first.segments)
            val sent = fixture.handle.contexts.single()
            assertEquals(privateRoute, sent.first.target)
            assertEquals(privateTarget.messageId, sent.second)
            assertNull(sent.first.reference)
            val legacy = failed(privateSource, privateTarget, "LEGACY_FAILED")
            val other = failed(groupSource, groupTarget, "OTHER_FAILED")
            val retryable = failed(privateSource, privateTarget, "RETRY_FAILED")
            fixture.service.retryDelivery(retryable.first, retryable.second)
            assertEquals(retryable, delivery("confirmed retry", "RETRY_FAILED", "DELIVERED"))
            val retried = fixture.handle.contexts.last()
            assertEquals(privateRoute, retried.first.target)
            assertEquals(privateTarget.messageId, retried.second)
            assertNull(retried.first.reference)
            assertEquals(listOf(AgentMessageSegment.Text("RETRY_FAILED")), retried.first.segments)
            fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                privateSource.sessionId, privateSource.id, privateTarget, "UNKNOWN_RESULT",
            ))
            val unknown = delivery("unknown result", "UNKNOWN_RESULT", "UNKNOWN")
            suspend fun pending(
                stage: String, sessionId: String, expected: Map<String, Pair<String, ChatDeliveryStatus?>>,
            ): Conversation {
                var actual = "no emission"
                return withTimeoutOrNull(15_000) {
                    fixture.service.conversation(sessionId).first { conversation ->
                        val byId = conversation.pendingDeliveries.associate { it.id to it.status }
                        actual = "total=${byId.size}, statuses=${byId.values.groupingBy { it }.eachCount()}, " +
                            expected.entries.joinToString { (name, value) -> "$name=${byId[value.first] ?: "absent"}" }
                        expected.values.all { (id, status) -> byId[id] == status }
                    }
                } ?: throw AssertionError("$stage: expected=${expected.mapValues { it.value.second ?: "absent" }}, actual $actual")
            }
            val beforeRemoval = pending("before removal", privateSource.sessionId, mapOf(
                "fresh" to (fresh.second to ChatDeliveryStatus.Failed),
                "legacy" to (legacy.second to ChatDeliveryStatus.Failed),
                "unknown" to (unknown.second to ChatDeliveryStatus.Unknown),
            ))
            assertEquals("FRESH_FAILED", beforeRemoval.pendingDeliveries.single { it.id == fresh.second }.manualPreview)
            assertEquals("LEGACY_FAILED", beforeRemoval.pendingDeliveries.single { it.id == legacy.second }.manualPreview)

            // Later history advances the live tail beyond these failed manual messages.
            fixture.awaitStage("retry projected to history") {
                fixture.repository.historyStore.messages(privateSource.sessionId).any { it.text == "RETRY_FAILED" }
            }
            val lastTurn = fixture.repository.historyStore.highestTurnSequence(privateSource.sessionId) ?: 0L
            val now = System.currentTimeMillis()
            repeat(60) { index ->
                fixture.repository.historyStore.appendMessage(SessionHistoryMessage(
                    "anchor-fixture-$index", privateSource.sessionId, lastTurn + index + 1, 0,
                    "USER", "HISTORY", "anchor fixture $index", now + index,
                ))
            }
            val anchorId = "anchor-fixture-59"
            assertTrue(fixture.service.setViewedConversationAtMessage(privateSource.sessionId, anchorId))
            val anchored = withTimeoutOrNull(15_000) {
                fixture.service.conversation(privateSource.sessionId).first { conversation ->
                    conversation.messages.any { it.id == anchorId }
                }
            } ?: throw AssertionError("latest anchor: expected anchor in history, actual unavailable")
            assertFalse(anchored.hasNewerMessages)
            assertTrue(anchored.hasOlderMessages)
            assertTrue(anchored.pendingDeliveries.none { it.id in setOf(fresh.second, legacy.second, unknown.second) })
            fixture.repository.historyStore.removeMessages(privateSource.sessionId, setOf(anchorId))
            val invalidAnchor = withTimeoutOrNull(15_000) {
                fixture.service.conversation(privateSource.sessionId).first { conversation ->
                    conversation.messages.none { it.id.startsWith("anchor-fixture-") }
                }
            } ?: throw AssertionError("removed anchor: expected empty anchored history, actual still available")
            assertTrue(invalidAnchor.pendingDeliveries.none { it.id in setOf(fresh.second, legacy.second, unknown.second) })
            fixture.service.loadLatestMessages(privateSource.sessionId)
            pending("live tail after invalid anchor", privateSource.sessionId, mapOf(
                "fresh" to (fresh.second to ChatDeliveryStatus.Failed),
                "legacy" to (legacy.second to ChatDeliveryStatus.Failed),
                "unknown" to (unknown.second to ChatDeliveryStatus.Unknown),
            ))
            val removedAnchors = fixture.repository.historyStore.removeMessages(
                privateSource.sessionId, (0 until 59).mapTo(mutableSetOf()) { "anchor-fixture-$it" },
            )
            assertEquals(59, removedAnchors.size)

            // Reproduce a record written before text segments were stored with the target.
            val legacyTarget = AgentMessageJson.encode(AgentMessage(
                origin = privateTarget.route, target = privateTarget.route, reference = privateTarget, segments = emptyList(),
            )).toString()
            fixture.database.openHelper.writableDatabase.execSQL(
                "UPDATE reply_deliveries SET targetMessageJson = ? WHERE id = ?", arrayOf(legacyTarget, legacy.second),
            )
            val sendsBeforeRemoval = fixture.handle.sent.size
            val wrongSession = runCatching {
                fixture.service.dismissFailedDelivery(groupSource.sessionId, fresh.first, fresh.second)
            }
            assertTrue(wrongSession.exceptionOrNull() is UiServiceException)
            val unknownRemoval = runCatching {
                fixture.service.dismissFailedDelivery(privateSource.sessionId, unknown.first, unknown.second)
            }
            assertTrue(unknownRemoval.exceptionOrNull() is UiServiceException)
            fixture.service.dismissFailedDelivery(privateSource.sessionId, fresh.first, fresh.second)
            pending("after fresh removal", privateSource.sessionId, mapOf(
                "fresh" to (fresh.second to null), "legacy" to (legacy.second to ChatDeliveryStatus.Failed),
                "unknown" to (unknown.second to ChatDeliveryStatus.Unknown),
            ))
            fixture.service.dismissFailedDelivery(privateSource.sessionId, legacy.first, legacy.second)
            val privateUi = pending("after legacy removal", privateSource.sessionId, mapOf(
                "fresh" to (fresh.second to null), "legacy" to (legacy.second to null),
                "unknown" to (unknown.second to ChatDeliveryStatus.Unknown),
            ))
            assertEquals(listOf(unknown.second), privateUi.pendingDeliveries.map { it.id })
            pending("other session remains", groupSource.sessionId, mapOf("other" to (other.second to ChatDeliveryStatus.Failed)))
            assertTrue(runCatching { fixture.service.retryDelivery(fresh.first, fresh.second) }.exceptionOrNull() is UiServiceException)
            assertEquals(sendsBeforeRemoval, fixture.handle.sent.size)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                privateSource.sessionId, privateSource.id, privateTarget, "AFTER_REMOVAL",
            ))
            delivery("new reply after removal", "AFTER_REMOVAL", "DELIVERED")
            fixture.awaitStage("new reply projected once before restart") {
                fixture.repository.historyStore.messages(privateSource.sessionId).count { it.text == "AFTER_REMOVAL" } == 1
            }
            assertEquals(sendsBeforeRemoval + 1, fixture.handle.sent.size)
            fixture.restart()
            pending("after service restart", privateSource.sessionId, mapOf(
                "fresh" to (fresh.second to null), "legacy" to (legacy.second to null),
                "unknown" to (unknown.second to ChatDeliveryStatus.Unknown),
            ))
            assertEquals(1, fixture.repository.historyStore.messages(privateSource.sessionId).count { it.text == "AFTER_REMOVAL" })
            assertEquals(sendsBeforeRemoval + 1, fixture.handle.sent.size)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun resetRetiresLaterManualReplyToAnEarlierPlatformTurnWithoutResending() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.gateway.replyArguments = """{"messages":[{"text":"automatic before checkpoint"}]}"""
            fixture.awaitAccount(fixture.envelope(route, "old-source", "source before checkpoint"), fixture.sink())
            fixture.awaitDelivery("automatic before checkpoint", "DELIVERED")
            fixture.awaitStage("original turn completed") { fixture.database.turnDao().latest("main")?.status == "COMPLETED" }
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID, fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), "old-source",
            ))
            assertEquals("main", source.sessionId)
            fixture.service.saveCheckpoint("main")
            val checkpoint = fixture.service.checkpoints("main").first().maxBy { it.displayNumber }
            val target = requireNotNull(withTimeout(15_000) {
                fixture.service.manualReplyTarget("main", source.id).first { it != null }
            })
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                "main", source.id, target, "manual after checkpoint",
            ))
            val manual = fixture.awaitDelivery("manual after checkpoint", "DELIVERED")
            fixture.awaitStage("manual reply projected to history") {
                fixture.repository.historyStore.messages("main").any { it.text == "manual after checkpoint" }
            }
            fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                "main", source.id, target, "uncertain after checkpoint",
            ))
            val unknown = fixture.awaitDelivery("uncertain after checkpoint", "UNKNOWN")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.handle.sendGate = entered to release
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(
                "main", source.id, target, "in flight after checkpoint",
            ))
            withTimeout(15_000) { entered.await() }
            val inFlight = fixture.awaitDelivery("in flight after checkpoint", "SENDING")
            assertEquals(4, fixture.handle.sent.size)
            assertEquals(route, target.route)
            assertEquals("old-source", target.messageId)
            for (text in listOf("manual after checkpoint", "uncertain after checkpoint", "in flight after checkpoint")) {
                val sent = fixture.handle.contexts.single { it.first.segments == listOf(AgentMessageSegment.Text(text)) }
                assertEquals(route, sent.first.target)
                assertEquals("old-source", sent.second)
                assertNull(sent.first.reference)
            }

            fixture.service.restoreCheckpoint("main", checkpoint.displayNumber, checkpoint.id)
            suspend fun assertHistory() {
                val messages = fixture.repository.historyStore.messages("main")
                assertTrue(messages.any { it.text == "source before checkpoint" })
                assertFalse(messages.any { it.text == "manual after checkpoint" })
            }
            assertHistory()
            assertEquals("DELIVERED", fixture.database.replyDeliveryDao().get(manual.second)?.status)
            assertEquals("UNKNOWN", fixture.database.replyDeliveryDao().get(unknown.second)?.status)
            withTimeout(15_000) {
                fixture.service.conversation("main").first { conversation ->
                    conversation.messages.any { it.text == "source before checkpoint" } &&
                        conversation.messages.none { it.text in setOf("manual after checkpoint", "uncertain after checkpoint", "in flight after checkpoint") } &&
                        conversation.detachedDeliveryReceipts.any {
                            it.messageId == unknown.first && it.status == com.elymbot.android.ui.ChatDeliveryStatus.Unknown
                        } && conversation.detachedDeliveryReceipts.any {
                            it.messageId == inFlight.first && it.status == com.elymbot.android.ui.ChatDeliveryStatus.Unknown
                        }
                }
            }
            assertTrue(runCatching { fixture.service.retryDelivery(unknown.first, unknown.second) }.exceptionOrNull() is UiServiceException)
            assertTrue(runCatching {
                fixture.service.dismissFailedDelivery("main", unknown.first, unknown.second)
            }.exceptionOrNull() is UiServiceException)
            fixture.handle.sendGate = null
            release.complete(Unit)
            fixture.awaitStage("late delivery receipt") {
                fixture.database.replyDeliveryDao().get(inFlight.second)?.status == "DELIVERED"
            }
            fixture.restart()
            assertHistory()
            assertEquals("DELIVERED", fixture.database.replyDeliveryDao().get(manual.second)?.status)
            assertEquals("UNKNOWN", fixture.database.replyDeliveryDao().get(unknown.second)?.status)
            withTimeout(15_000) {
                fixture.service.conversation("main").first { conversation ->
                    conversation.detachedDeliveryReceipts.any {
                        it.messageId == unknown.first && it.status == com.elymbot.android.ui.ChatDeliveryStatus.Unknown
                    } && conversation.messages.none {
                        it.text in setOf("manual after checkpoint", "uncertain after checkpoint", "in flight after checkpoint")
                    }
                }
            }
            assertEquals(4, fixture.handle.sent.size)
            assertEquals(4, fixture.handle.contexts.size)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun manualSubmissionDoesNotChooseTheFirstAgentReplyTarget() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.gateway.holdMarker = "SNAPSHOT_HOLD"
            fixture.awaitAccount(fixture.envelope(route, "snapshot-source", "SNAPSHOT_HOLD"), fixture.sink())
            fixture.awaitRequest("SNAPSHOT_HOLD")
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID, fixture.identity.instanceId, platformConversationScopeId(fixture.identity, route, false), "snapshot-source",
            ))
            val turn = requireNotNull(fixture.database.turnDao().get(source.sessionId, requireNotNull(source.turnSequence)))
            val context = ReplySubmissionContext(turn.sessionId, turn.executionId, turn.attemptId, turn.sequence, 0, 0, "agent-reply")
            val otherRoute = route.copy(conversationId = "private:other", actorId = "other")
            val manualId = "manual-snapshot-fixture"
            fixture.database.messageDao().insert(MessageEntity(
                manualId, turn.sessionId, turn.sequence, fixture.database.messageDao().nextIndex(turn.sessionId, turn.sequence),
                "ASSISTANT", "manual fixture", "OUTBOX", null, null,
            ))
            fixture.database.replySubmissionDao().insert(ReplySubmissionEntity(
                manualId, turn.sessionId, turn.sequence, turn.executionId, turn.attemptId,
                Int.MAX_VALUE, Int.MAX_VALUE, 0, "manual:other-source", 0, "manual:other-source", 1,
            ))
            fixture.database.replyDeliveryDao().insert(ReplyDeliveryEntity(
                "manual-delivery-fixture", manualId, "manual:other-source", "PLATFORM",
                otherRoute.channelId, otherRoute.conversationId, otherRoute.accountId, otherRoute.actorId,
                fixture.identity.pluginId, fixture.identity.instanceId, "FAILED", true, 1, null, null, 1,
                AgentMessageJson.encode(AgentMessage(origin = otherRoute, target = otherRoute, segments = emptyList())).toString(),
            ))
            var authorized = true
            val provider = AppReplyTargetSnapshotProvider(
                fixture.database, platformAccess = fixture.access, authorizeScopedTarget = { authorized },
            )
            val first = provider.snapshot(context)
            assertEquals(route, first.targets.single().route)
            assertEquals(MessageReference(route, "snapshot-source"), first.targets.single().reference)
            assertNotEquals("manual:other-source", first.historyVisibilityTargetKey)
            val submitted = RoomReplySubmitter(fixture.database, provider).submit(
                ReplySubmission(context, listOf(ReplyMessage("agent fixture", 0))),
            )
            assertTrue(submitted is ReplySubmissionResult.Accepted)
            authorized = false
            val reused = provider.snapshot(context.copy(toolStepOrdinal = 1, toolCallId = "next-reply"))
            assertEquals(first, reused)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialMainSessionOwnerTakeoverRepliesWithResumeMessageContext() = runBlocking {
        val fixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            fixture.configureQqOfficialReplyRoutes()
            fixture.gateway.holdMarker = "QQ_OFFICIAL_APP_TURN"
            fixture.service.send("main", "QQ_OFFICIAL_APP_TURN", null)
            fixture.awaitRequest("QQ_OFFICIAL_APP_TURN", "App turn before owner takeover")
            fixture.awaitStage("App turn can pause") { fixture.service.conversation("main").first().canPauseTurn }
            fixture.service.pauseTurn("main")
            fixture.awaitStage("App turn is paused") { fixture.service.conversation("main").first().canResumeTurn }
            val paused = requireNotNull(fixture.database.turnDao().latest("main"))
            fixture.gateway.release.complete(Unit)

            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            fixture.awaitAccount(fixture.envelope(route, "owner-resume-raw-message-id", "继续"), fixture.sink())
            val takeover = withTimeout(15_000) {
                var current: PlatformInboundInboxEntity? = null
                while (current == null) {
                    current = fixture.database.platformRouteDao().activeOwnerTakeover(
                        "main", paused.sequence, paused.executionId, paused.attemptId,
                    )
                    if (current == null) delay(20)
                }
                current
            }
            val takeoverSource = requireNotNull(takeover)
            assertEquals("owner-resume-raw-message-id", takeoverSource.messageId)
            val recoveredSource = fixture.database.platformRouteDao().ownerTakeoverForControl(
                "main", paused.sequence, paused.executionId, paused.attemptId, takeoverSource.id,
            )
            assertEquals(takeoverSource.id, recoveredSource?.id)
            val reply = fixture.awaitDelivery("fixture response", ReplyDeliveryStatus.DELIVERED.name)
            fixture.awaitStage("owner takeover turn completes") {
                fixture.database.turnDao().get("main", paused.sequence)?.status == "COMPLETED"
            }
            val sent = fixture.handle.contexts.single()
            assertEquals("owner-resume-raw-message-id", sent.second)
            assertEquals(route, sent.first.target)
            assertNull(sent.first.reference)
            assertEquals(1, fixture.handle.sent.size)
            val deliveries = fixture.database.replyDeliveryDao().forMessage(reply.first)
            assertEquals(1, deliveries.count { it.targetKind == ReplyDeliveryTargetKind.PLATFORM.name })
            assertTrue(deliveries.single { it.targetKind == ReplyDeliveryTargetKind.PLATFORM.name }
                .status == ReplyDeliveryStatus.DELIVERED.name)
        } finally {
            fixture.gateway.release.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun qqOfficialMissingContextFailsClosedWithInternalFailure() = runBlocking {
        val missingFixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            missingFixture.configureQqOfficialReplyRoutes()
            missingFixture.gateway.holdMarker = "LOST_CONTEXT_TRIGGER"
            missingFixture.gateway.replyArguments = """{"messages":[{"text":"must not send without context"}]}"""
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", missingFixture.identity, PlatformMessageScene.PRIVATE,
            )
            missingFixture.awaitAccount(
                missingFixture.envelope(route, "lost-raw-message-id", "LOST_CONTEXT_TRIGGER"), missingFixture.sink(),
            )
            missingFixture.awaitRequest("LOST_CONTEXT_TRIGGER")
            val source = requireNotNull(missingFixture.database.platformRouteDao().scopedInbound(
                QQ_OFFICIAL_PLUGIN_ID,
                missingFixture.identity.instanceId,
                platformConversationScopeId(missingFixture.identity, route, false),
                "lost-raw-message-id",
            ))
            val turnSequence = requireNotNull(source.turnSequence)
            missingFixture.database.openHelper.writableDatabase.execSQL(
                "DELETE FROM platform_inbound_inbox WHERE id = ?", arrayOf(source.id),
            )
            missingFixture.gateway.release.complete(Unit)
            missingFixture.awaitQqOfficialInternalFailure(turnSequence, "accepted source was removed")
            assertEquals(0, missingFixture.platformDeliveryCount(turnSequence))
            assertTrue(missingFixture.handle.contexts.isEmpty())
            assertTrue(missingFixture.handle.sent.isEmpty())
        } finally {
            missingFixture.gateway.release.complete(Unit)
            missingFixture.close()
        }
    }

    @Test
    fun qqOfficialChangedInstallationContextFailsClosedWithInternalFailure() = runBlocking {
        val changedFixture = Fixture.create(pluginId = QQ_OFFICIAL_PLUGIN_ID)
        try {
            changedFixture.configureQqOfficialReplyRoutes()
            changedFixture.gateway.holdMarker = "CHANGED_INSTALLATION_TRIGGER"
            changedFixture.gateway.replyArguments = """{"messages":[{"text":"must not send on another installation"}]}"""
            val route = MessageRoute(
                QQ_OFFICIAL_PLUGIN_ID, "private:owner", "account", "owner", changedFixture.identity, PlatformMessageScene.PRIVATE,
            )
            changedFixture.awaitAccount(
                changedFixture.envelope(route, "changed-installation-raw-id", "CHANGED_INSTALLATION_TRIGGER"), changedFixture.sink(),
            )
            changedFixture.awaitRequest("CHANGED_INSTALLATION_TRIGGER")
            val turnSequence = requireNotNull(changedFixture.database.turnDao().latest("main")).sequence
            changedFixture.access.active = ToolInstallationIdentity(QQ_OFFICIAL_PLUGIN_ID, "replacement-installation")
            changedFixture.gateway.release.complete(Unit)
            changedFixture.awaitQqOfficialInternalFailure(turnSequence, "active installation changed")
            assertEquals(0, changedFixture.platformDeliveryCount(turnSequence))
            assertTrue(changedFixture.handle.contexts.isEmpty())
            assertTrue(changedFixture.handle.sent.isEmpty())
        } finally {
            changedFixture.gateway.release.complete(Unit)
            changedFixture.close()
        }
    }

    @Test
    fun qqOfficialAccountPauseIsIsolatedByPluginInstallationAndAccount() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(pluginId = pluginId, materialHistory = true)
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            policies.save(fixture.identity, "", null, qqOfficialAccountDefaults())
            fixture.awaitVerified("account")

            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "account", 8))
            val firstUntil = requireNotNull(policies.accountPause(fixture.identity, "account").pausedUntil)
            assertTrue(firstUntil > System.currentTimeMillis())
            assertEquals(firstUntil, fixture.service.platformAccountSettings("main", pluginId)
                .first { it?.accountId == "account" }?.hostingPausedUntil)
            val pausedRoute = MessageRoute(
                pluginId, "private:owner", "account", "owner", fixture.identity, PlatformMessageScene.PRIVATE,
            )
            val pausedMessage = fixture.envelope(pausedRoute, "paused-account-message", "OFFICIAL_PAUSED_BODY")
            assertEquals(PlatformInboundResult.Accepted, fixture.sink().accept(pausedMessage))
            val pausedScope = platformConversationScopeId(fixture.identity, pausedRoute, false)
            val pausedInbox = requireNotNull(fixture.database.platformRouteDao().scopedInbound(
                pluginId, fixture.identity.instanceId, pausedScope, "paused-account-message",
            ))
            assertEquals("CONTEXT_ONLY", pausedInbox.processing)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("OFFICIAL_PAUSED_BODY") })

            assertEquals(PlatformUiActionResult.Completed, fixture.service.stopPlatform("main", pluginId))
            val stopped = withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it?.runtime?.phase == PlatformRuntimePhase.STOPPED && it.editingAccountId == "account"
                }
            }
            assertEquals(firstUntil, stopped?.hostingPausedUntil)

            val napcat = ToolInstallationIdentity("qq", fixture.identity.instanceId)
            val replacement = ToolInstallationIdentity(pluginId, "replacement-installation")
            assertNull(policies.accountPause(napcat, "account").pausedUntil)
            assertNull(policies.accountPause(replacement, "account").pausedUntil)
            assertNull(policies.accountPause(fixture.identity, "other-account").pausedUntil)

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "other-account")
            fixture.awaitVerified("other-account")
            withTimeout(15_000) {
                while (policies.read(fixture.identity, "other-account") == null) delay(20)
            }
            assertNull(fixture.service.platformAccountSettings("main", pluginId)
                .first { it?.accountId == "other-account" }?.hostingPausedUntil)
            assertTrue(fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "account", 1) is
                PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "other-account", 2))
            val otherUntil = requireNotNull(policies.accountPause(fixture.identity, "other-account").pausedUntil)
            assertTrue(otherUntil > System.currentTimeMillis())
            assertFalse(otherUntil == firstUntil)
            assertEquals(firstUntil, policies.accountPause(fixture.identity, "account").pausedUntil)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialExplicitLogoutRetiresOwnerPermissionsAndAccountPause() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(pluginId = pluginId, checkToolAccess = true, materialHistory = true)
        try {
            val permissions = requireNotNull(fixture.permissions)
            val scope = ToolPermissionAccountScope(pluginId, fixture.identity.instanceId, "account")
            val ownerPermission = ToolPermissionKey("qq_official_user_info", ToolPermissionSource.PLATFORM_OWNER, scope)
            val policies = PlatformAccountPolicyStore(fixture.database)
            policies.save(fixture.identity, "", null, qqOfficialAccountDefaults())
            fixture.awaitVerified("account")
            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("owner", PlatformDirectoryKind.USER, "Owner"),
            ))
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "owner"))
            permissions.set(ownerPermission, ToolPermissionLevel.ALLOW, PluginToolAccess.ACCOUNT_READ)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(ownerPermission, PluginToolAccess.ACCOUNT_READ))
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.setPlatformAccountHostingPause("main", fixture.identity, "account", 5))
            assertTrue(withTimeout(15_000) {
                requireNotNull(fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.accountId == "account" && it.hasPreviousLogin
                }).hasPreviousLogin
            })

            assertEquals(PlatformUiActionResult.Completed, fixture.service.logoutPlatform("main", pluginId))
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(ownerPermission, PluginToolAccess.ACCOUNT_READ))
            assertFalse(requireNotNull(fixture.database.platformRouteDao().getOwnerBinding(fixture.identity, "account")).ownerBound)
            assertTrue(policies.accountPause(fixture.identity, "account").pausedUntil == null)
            assertEquals(qqOfficialAccountDefaults(), requireNotNull(policies.read(fixture.identity, "account")).settings)

            withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED &&
                        it.accountId == null && it.editingAccountId == null && !it.hasPreviousLogin
                }
            }

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.handle.replaceObservedDirectory(emptyList())
            fixture.awaitVerified("account")
            val live = withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.accountId == "account" && it.hasPreviousLogin
                }
            }
            assertTrue(live?.hasPreviousLogin == true)
            assertNull(live?.ownerActorId)
            assertEquals(PlatformPrivateMode.OWNER_ONLY, live?.policy?.settings?.rules?.privateMode)
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "account", "owner") is
                PlatformUiActionResult.Rejected)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialPreviousLoginHintIsVerifiedScopedAndDoesNotChangePermissions() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(
            checkToolAccess = true,
            pluginId = pluginId,
            materialHistory = true,
            initialRuntimeState = PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
        )
        try {
            val permissions = requireNotNull(fixture.permissions)
            val appPermission = ToolPermissionKey("core.history-read", ToolPermissionSource.APP_MAIN)
            permissions.set(appPermission, ToolPermissionLevel.ALLOW)
            val beforeLogin = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first { it?.runtime?.phase == PlatformRuntimePhase.STOPPED }
            })
            assertFalse(beforeLogin.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.awaitVerified("account")
            val loggedIn = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first { it?.accountId == "account" && it.hasPreviousLogin }
            })
            assertTrue(loggedIn.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            assertEquals(PlatformUiActionResult.Completed, fixture.service.stopPlatform("main", pluginId))
            val stopped = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED && it.hasPreviousLogin
                }
            })
            assertTrue(stopped.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            fixture.restart()
            val restored = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED && it.hasPreviousLogin
                }
            })
            assertTrue(restored.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            val replacement = ToolInstallationIdentity(pluginId, "replacement-installation")
            fixture.access.active = replacement
            val newInstallation = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first { it?.installation == replacement }
            })
            assertFalse(newInstallation.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            fixture.access.active = fixture.identity
            assertEquals(PlatformUiActionResult.Completed, fixture.service.logoutPlatform("main", pluginId))
            val loggedOut = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED &&
                        it.accountId == null && !it.hasPreviousLogin
                }
            })
            assertFalse(loggedOut.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.awaitVerified("account")
            assertTrue(withTimeout(15_000) {
                requireNotNull(fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.accountId == "account" && it.hasPreviousLogin
                }).hasPreviousLogin
            })
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            fixture.awaitStage("login hint state stop") { fixture.handle.state.value.phase == PlatformRuntimePhase.STOPPED }
            fixture.service.clearPreviousLoginAfterUninstall(
                pluginId,
                PluginManagementActionResult.Rejected(PluginManagementFailure.UninstallCleanupPending),
            )
            assertTrue(withTimeout(15_000) {
                requireNotNull(fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED && it.hasPreviousLogin
                }).hasPreviousLogin
            })
            fixture.access.active = replacement
            fixture.service.clearPreviousLoginAfterUninstall(pluginId, PluginManagementActionResult.Completed)
            fixture.access.active = fixture.identity
            val uninstalled = requireNotNull(withTimeout(15_000) {
                fixture.service.platformAccountSettings("main", pluginId).first {
                    it != null && it.runtime.phase == PlatformRuntimePhase.STOPPED && !it.hasPreviousLogin
                }
            })
            assertFalse(uninstalled.hasPreviousLogin)
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(appPermission))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOfficialOwnerRebindAndUnbindRequireObservedPrivateSenders() = runBlocking {
        val pluginId = QQ_OFFICIAL_PLUGIN_ID
        val fixture = Fixture.create(pluginId = pluginId, checkToolAccess = true)
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            fixture.awaitVerified("account")
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, qqOfficialAccountDefaults(), false,
            ))
            val previous = requireNotNull(fixture.database.platformRouteDao().getOwnerBinding(fixture.identity, "account"))
            fixture.database.platformRouteDao().markOwnerUnbound(
                previous.pluginId, previous.installationInstanceId, previous.accountId,
                previous.autoGrantedPrivatePermission, System.currentTimeMillis(),
            )
            fixture.handle.replaceObservedDirectory(listOf(
                PlatformDirectoryEntry("first", PlatformDirectoryKind.USER, "First sender"),
                PlatformDirectoryEntry("second", PlatformDirectoryKind.USER, "Second sender"),
                PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group"),
                PlatformDirectoryEntry("member", PlatformDirectoryKind.USER, "Group member", parentId = "group"),
            ))
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "account", "group") is
                PlatformUiActionResult.Rejected)
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "account", "member") is
                PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "first"))

            val permissions = requireNotNull(fixture.permissions)
            val scope = ToolPermissionAccountScope(pluginId, fixture.identity.instanceId, "account")
            val ownerPermission = ToolPermissionKey("qq_official_user_info", ToolPermissionSource.PLATFORM_OWNER, scope)
            permissions.set(ownerPermission, ToolPermissionLevel.ALLOW, PluginToolAccess.ACCOUNT_READ)
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "second"))
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(ownerPermission, PluginToolAccess.ACCOUNT_READ))

            val currentPolicy = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", currentPolicy.revision, qqOfficialAccountDefaults(), false,
            ))
            fun inbound(actorId: String, messageId: String, body: String) = fixture.envelope(
                MessageRoute(pluginId, actorId, "account", actorId, fixture.identity, PlatformMessageScene.PRIVATE),
                messageId, body,
            )
            assertTrue(fixture.sink().accept(inbound("first", "old-owner", "OLD_OWNER_BODY")) is
                PlatformInboundResult.Rejected)
            fixture.awaitAccount(inbound("second", "new-owner", "NEW_OWNER_BODY"), fixture.sink())
            fixture.awaitRequest("NEW_OWNER_BODY")
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", null))
            assertNull(fixture.database.platformRouteDao().getOwnerBinding(fixture.identity, "account"))
            assertTrue(fixture.sink().accept(inbound("second", "after-unbind", "UNBOUND_OWNER_BODY")) is
                PlatformInboundResult.Rejected)
            assertTrue(fixture.gateway.requests.none { it.messages.toString().contains("UNBOUND_OWNER_BODY") })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqOwnerBindsWithoutHistoryAndRechecksIdentityOnReplacementAndAccountChange() = runBlocking {
        val fixture = Fixture.create(pluginId = "qq")
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            policies.save(fixture.identity, "", null, platformAccountDefaults(PlatformAccountType.BOT))
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "123456")
            fixture.awaitVerified("123456")
            val states = fixture.service.platformAccountSettings("main", "qq")
            withTimeout(15_000) { states.first { it?.accountId == "123456" } }
            val routes = fixture.database.platformRouteDao()
            assertEquals(PlatformUiActionResult.Completed, fixture.service.bindPlatformOwner("main", fixture.identity, "123456", "222"))
            val first = requireNotNull(routes.getOwnerBinding(fixture.identity, "123456"))
            assertEquals("private:222", first.conversationId)
            assertTrue(fixture.service.bindPlatformOwner("not-main", fixture.identity, "123456", "333") is PlatformUiActionResult.Rejected)
            for (invalid in listOf("", " ", "222 ", "private:222", "123456", "nickname", "0", "0222")) {
                assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "123456", invalid) is PlatformUiActionResult.Rejected)
            }
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "wrong", "333") is PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.bindPlatformOwner("main", fixture.identity, "123456", "333"))
            assertEquals("333", routes.getOwnerBinding(fixture.identity, "123456")?.actorId)
            fun route(actor: String, group: Boolean = false) = MessageRoute(
                "qq", if (group) "group:44" else "private:$actor", "123456", actor, fixture.identity,
                if (group) PlatformMessageScene.GROUP else PlatformMessageScene.PRIVATE,
            )
            val sink = fixture.sink()
            val current = requireNotNull(policies.read(fixture.identity, "123456"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", current.revision,
                current.settings.copy(rules = current.settings.rules.copy(whitelistEnabled = false)),
            ))
            val owner = fixture.envelope(route("333"), "first", "FIRST_OWNER")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(owner))
            val ownerRow = requireNotNull(routes.scopedInbound("qq", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route("333"), false), "first"))
            assertEquals("main", ownerRow.sessionId)
            val old = fixture.envelope(route("222"), "old", "OLD_OWNER")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(old))
            val oldRow = requireNotNull(routes.scopedInbound("qq", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route("222"), false), "old"))
            assertTrue(oldRow.sessionId != "main")
            val malformed = fixture.envelope(route("333").copy(conversationId = "private:222"), "bad", "BAD")
            assertTrue(sink.accept(malformed) is PlatformInboundResult.Rejected)
            val group = fixture.envelope(route("333", true), "group", "GROUP")
            sink.accept(group)
            val groupRow = routes.scopedInbound("qq", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route("333", true), false), "group")
            assertTrue(groupRow?.sessionId != "main")
            fixture.restart()
            assertEquals("333", routes.getOwnerBinding(fixture.identity, "123456")?.actorId)
            assertEquals(PlatformInboundResult.Accepted, fixture.sink().accept(
                fixture.envelope(route("333"), "after-restart", "RESTORED_OWNER"),
            ))
            val restored = requireNotNull(routes.scopedInbound("qq", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route("333"), false), "after-restart"))
            assertEquals("main", restored.sessionId)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "654321")
            fixture.awaitVerified("654321")
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "123456", "222") is PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.bindPlatformOwner("main", fixture.identity, "654321", "222"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.bindPlatformOwner("main", fixture.identity, "654321", null))
            assertTrue(routes.getOwnerBinding(fixture.identity, "654321")?.ownerBound != true)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun ownerRouteIsResolvedOnlyFromAnAdmittedLivePrivateMessage() = runBlocking {
        val fixture = Fixture.create()
        try {
            val routes = fixture.database.platformRouteDao()
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(rules = current.settings.rules.copy(blockedPatterns = listOf("BLOCKED"))),
            ))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.bindPlatformOwner(
                "main", fixture.identity, "account", "new-owner",
            ))
            val route = fixture.route(PlatformMessageScene.PRIVATE, "new-owner")
            val sink = fixture.sink()
            val blocked = fixture.envelope(route, "blocked", "BLOCKED")
            assertTrue(sink.accept(blocked) is PlatformInboundResult.Rejected)
            val backfill = fixture.envelope(route, "backfill", "BACKFILL")
                .copy(processing = PlatformInboundProcessing.CONTEXT_ONLY)
            assertTrue(sink.accept(backfill, PlatformInboundSource.BACKFILL, "invalid") is PlatformInboundResult.Rejected)
            assertEquals("", routes.getOwnerBinding(fixture.identity, "account")?.conversationId)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(route, "live", "LIVE")))
            assertEquals(route.conversationId, routes.getOwnerBinding(fixture.identity, "account")?.conversationId)
            val policy = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", policy.revision, policy.settings.copy(type = PlatformAccountType.SHARED),
            ))
            assertTrue(routes.getOwnerBinding(fixture.identity, "account")?.ownerBound != true)
            assertTrue(fixture.service.bindPlatformOwner("main", fixture.identity, "account", "another") is PlatformUiActionResult.Rejected)
            val shared = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", shared.revision, shared.settings.copy(type = PlatformAccountType.BOT),
            ))
            assertTrue(routes.getOwnerBinding(fixture.identity, "account")?.ownerBound != true)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun qqCandidatesIncludeRejectedLiveRoutesAndRemainScopedWithoutAdmittingMessages() = runBlocking {
        val fixture = Fixture.create(pluginId = "qq")
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val settings = platformAccountDefaults(PlatformAccountType.SHARED).copy(
                rules = PlatformAdmissionRules(whitelistEnabled = true, privateUsers = setOf("111"), groups = setOf("group:44")),
            )
            policies.save(fixture.identity, "", null, settings)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "123456")
            fixture.awaitVerified("123456")
            val current = requireNotNull(policies.read(fixture.identity, "123456"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "123456", current.revision, settings, false,
            ))
            val sink = fixture.sink()
            fun route(actor: String, group: String? = null) = MessageRoute(
                "qq", group?.let { "group:$it" } ?: "private:$actor", "123456", actor, fixture.identity,
                if (group == null) PlatformMessageScene.PRIVATE else PlatformMessageScene.GROUP,
            )
            suspend fun ids(result: QqDirectoryResult): Set<String> =
                (result as QqDirectoryResult.Available).entries.map { it.id }.toSet()
            assertTrue(ids(fixture.service.listQqObservedUsers("main")).isEmpty())
            val privateTarget = route("111")
            val accepted = fixture.envelope(privateTarget, "allowed", "ALLOWED").let {
                it.copy(message = it.message.copy(target = privateTarget))
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(accepted))
            val deniedTarget = route("222")
            val denied = fixture.envelope(deniedTarget, "denied", "PRIVATE_DENIED").let {
                it.copy(message = it.message.copy(target = deniedTarget, reference = MessageReference(deniedTarget, "parent")))
            }
            assertTrue(sink.accept(denied) is PlatformInboundResult.Rejected)
            val groupOrigin = route("333", "44")
            val groupTarget = groupOrigin.copy(actorId = null)
            val group = fixture.envelope(groupOrigin, "group-ok", "GROUP_OK").let {
                it.copy(message = it.message.copy(target = groupTarget, reference = MessageReference(groupTarget, "group-parent")))
            }
            assertTrue(sink.accept(group) is PlatformInboundResult.Accepted)
            assertTrue(sink.accept(fixture.envelope(route("444", "45"), "group-denied", "GROUP_DENIED")) is PlatformInboundResult.Rejected)
            assertEquals(setOf("111", "222"), ids(fixture.service.listQqFriends("main")))
            assertEquals(setOf("44", "45"), ids(fixture.service.listQqGroups("main")))
            assertEquals(setOf("333"), ids(fixture.service.listQqGroupMembers("main", "44")))
            assertEquals(setOf("444"), ids(fixture.service.listQqGroupMembers("main", "45")))
            assertTrue(ids(fixture.service.listQqGroupMembers("main", "46")).isEmpty())
            assertEquals(setOf("111", "222", "333", "444"), ids(fixture.service.listQqObservedUsers("main")))
            val version = fixture.service.qqObservedCandidatesVersion.value
            assertTrue(sink.accept(denied) is PlatformInboundResult.Rejected)
            val self = fixture.envelope(route("123456"), "self", "SELF")
            assertTrue(sink.accept(self) is PlatformInboundResult.Rejected)
            val backfill = fixture.envelope(route("555"), "backfill", "BACKFILL")
                .copy(processing = PlatformInboundProcessing.CONTEXT_ONLY)
            sink.accept(backfill, PlatformInboundSource.BACKFILL, "invalid")
            val malformed = fixture.envelope(route("666").copy(conversationId = "private:222"), "malformed", "MALFORMED")
            assertTrue(sink.accept(malformed) is PlatformInboundResult.Rejected)
            assertEquals(version, fixture.service.qqObservedCandidatesVersion.value)
            assertEquals(setOf("111", "222", "333", "444"), ids(fixture.service.listQqObservedUsers("main")))
            val routes = fixture.database.platformRouteDao()
            assertNull(routes.scopedInbound("qq", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route("222"), false), "denied"))
            assertTrue(fixture.gateway.requests.isEmpty())
            assertTrue(fixture.service.listQqObservedUsers("not-main") is QqDirectoryResult.Failed)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "654321")
            fixture.awaitVerified("654321")
            assertTrue(ids(fixture.service.listQqObservedUsers("main")).isEmpty())
            assertTrue(ids(fixture.service.listQqGroups("main")).isEmpty())
            assertTrue(ids(fixture.service.listQqGroupMembers("main", "44")).isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun ownerRebindingRevokesOnlyOwnerGrantsAndRejectsTheOldRunningTurn() = runBlocking {
        val fixture = Fixture.create(checkToolAccess = true)
        try {
            val permissions = requireNotNull(fixture.permissions)
            val account = ToolPermissionAccountScope(fixture.identity.pluginId, fixture.identity.instanceId, "account")
            val app = ToolPermissionKey("fixture_private", ToolPermissionSource.APP_MAIN, account)
            val owner = app.copy(source = ToolPermissionSource.PLATFORM_OWNER)
            val other = app.copy(source = ToolPermissionSource.PLATFORM_OTHER)
            permissions.set(app, ToolPermissionLevel.ALLOW, PluginToolAccess.PLATFORM_ACTION)
            permissions.set(owner, ToolPermissionLevel.ALLOW, PluginToolAccess.PLATFORM_ACTION)
            permissions.set(other, ToolPermissionLevel.DENY, PluginToolAccess.PLATFORM_ACTION)
            permissions.setPlatformToolEnabled(account, "fixture_private", false)

            val dao = fixture.database.platformRouteDao()
            val binding = requireNotNull(dao.getOwnerBinding(fixture.identity, "account"))
            dao.deleteOwnerBinding(binding)
            val originalRoute = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "owner"))
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "owner"))
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(owner, PluginToolAccess.PLATFORM_ACTION))
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(app, PluginToolAccess.PLATFORM_ACTION))
            assertTrue(!permissions.platformToolEnabled(account, "fixture_private"))

            fixture.gateway.holdMarker = "OWNER_HELD"
            val envelope = fixture.envelope(originalRoute, "owner-turn", "OWNER_HELD")
            fixture.awaitAccount(envelope, fixture.sink())
            fixture.awaitRequest("OWNER_HELD")
            val turn = requireNotNull(fixture.database.turnDao().latest("main"))
            val raw = ToolAccessContext(
                ToolScope.MAIN_SESSION, sessionId = "main", executionId = turn.executionId,
                attemptId = turn.attemptId, turnSequence = turn.sequence, inputMessage = envelope.message,
            )
            val stamp = ToolAccessContext::class.java.declaredMethods.single {
                it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
            }
            val initiator = AgentTurnInitiator(originalRoute, "owner-turn")
                .withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE)
            val context = stamp.invoke(raw, initiator, false) as ToolAccessContext
            assertTrue(fixture.service.authorizeToolPermissionOrigin(context, ToolPermissionSource.PLATFORM_OWNER))

            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", "replacement"))
            assertFalse(fixture.service.authorizeToolPermissionOrigin(context, ToolPermissionSource.PLATFORM_OWNER))
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(owner, PluginToolAccess.PLATFORM_ACTION))
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(app, PluginToolAccess.PLATFORM_ACTION))
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(other, PluginToolAccess.PLATFORM_ACTION))
            assertTrue(!permissions.platformToolEnabled(account, "fixture_private"))

            permissions.set(owner, ToolPermissionLevel.ALLOW, PluginToolAccess.PLATFORM_ACTION)
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.bindPlatformOwner("main", fixture.identity, "account", null))
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(owner, PluginToolAccess.PLATFORM_ACTION))
            assertEquals(ToolPermissionLevel.ALLOW, permissions.effective(app, PluginToolAccess.PLATFORM_ACTION))
            assertTrue(!permissions.platformToolEnabled(account, "fixture_private"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun newAccountDoesNotInheritPrivateRulesOwnerOrToolGrants() = runBlocking {
        val fixture = Fixture.create(checkToolAccess = true)
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val startup = platformAccountDefaults(PlatformAccountType.SHARED).copy(
                rules = PlatformAdmissionRules(whitelistEnabled = true, privateUsers = setOf("private-owner")),
                hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL),
            )
            policies.save(fixture.identity, "", null, startup)
            val sink = fixture.sink()
            fixture.awaitAccount(fixture.envelope(fixture.route(PlatformMessageScene.PRIVATE, "owner"), "before", "BEFORE"), sink)
            val scope = ToolPermissionAccountScope("fixture", fixture.identity.instanceId, "account")
            val key = ToolPermissionKey("fixture_private", ToolPermissionSource.PLATFORM_OWNER, scope)
            val permissions = requireNotNull(fixture.permissions)
            permissions.set(key, ToolPermissionLevel.ALLOW, PluginToolAccess.ACCOUNT_READ)

            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account-two")
            fixture.awaitVerified("account-two")
            val settings = requireNotNull(policies.read(fixture.identity, "account-two")).settings
            assertEquals(PlatformAccountType.SHARED, settings.type)
            assertTrue(settings.rules.privateUsers.isEmpty())
            assertEquals(PlatformPublicContext.Restricted, settings.publicContext)
            assertNull(fixture.database.platformRouteDao().getOwnerBinding(fixture.identity, "account-two"))
            assertFalse(requireNotNull(fixture.database.platformRouteDao().getOwnerBinding(fixture.identity, "account")).ownerBound)
            assertEquals(ToolPermissionLevel.DENY, permissions.effective(key, PluginToolAccess.ACCOUNT_READ))
            assertEquals(startup, policies.read(fixture.identity, "")?.settings)
        } finally {
            fixture.close()
        }
    }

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
                rules = current.settings.rules.copy(privateUsers = setOf("owner")),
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
            assertNotEquals("main", source.sessionId)
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            })
            assertEquals(route, target.route)
            assertTrue(fixture.service.sendManualReply("main", source.id, target, "WRONG_SESSION") is PlatformUiActionResult.Rejected)
            assertTrue(fixture.service.sendManualReply(source.sessionId, source.id, target.copy(messageId = "wrong"), "INVALID") is PlatformUiActionResult.Rejected)
            fixture.handle.results.add(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, "MANUAL_RETRY"))
            val failed = fixture.awaitDelivery("MANUAL_RETRY", "FAILED")
            assertEquals(0, fixture.gateway.requests.size)
            fixture.service.retryDelivery(failed.first, failed.second)
            fixture.awaitDelivery("MANUAL_RETRY", "DELIVERED")
            assertEquals(2, fixture.handle.sent.size)
            assertTrue(fixture.handle.sent.all { it.target == route && it.reference == target })
            fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, "MANUAL_UNKNOWN"))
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
            assertTrue(fixture.service.sendManualReply(source.sessionId, source.id, target, "STALE") is PlatformUiActionResult.Rejected)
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
                rules = current.settings.rules.copy(privateUsers = setOf("owner", "other")),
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
            assertNotEquals("main", source.sessionId)
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            })
            assertEquals(owner, target.route)
            assertTrue(fixture.service.sendManualReply("main", source.id, target, "WRONG_SESSION") is PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, "HUMAN_REPLY"))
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
    fun storedCommunityContextPromotesOnceWhenAnIndependentLiveMentionArrives() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(hosting = PlatformHostingSettings(PlatformHostingMode.ALWAYS),
                    communityReplyLimit = 3), false,
            ))
            val sink = fixture.sink()
            val route = fixture.route(PlatformMessageScene.COMMENT, "owner")
            val root = requireNotNull(route.threadId)
            val scopeId = platformConversationScopeId(fixture.identity, route, true)
            val dao = fixture.database.platformRouteDao()
            suspend fun stored() = requireNotNull(dao.scopedInbound(
                fixture.identity.pluginId, fixture.identity.instanceId, scopeId, root,
            ))
            fun incoming(actor: String, mention: Boolean): PlatformInboundEnvelope {
                val envelope = fixture.envelope(route.copy(actorId = actor), root, "PROMOTED_MENTION", mention)
                return envelope.copy(message = envelope.message.withCommunityContext(
                    CommunityMessageContext("account", "Public post", root),
                ))
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(incoming("owner", false)))
            val prior = stored()
            assertEquals("STORED_CONTEXT", prior.status)
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(incoming("other", true)))
            assertEquals("STORED_CONTEXT", stored().status)
            val results = withTimeout(10_000) {
                List(2) { async { sink.accept(incoming("owner", true)) } }.awaitAll()
            }
            assertEquals(1, results.count { it == PlatformInboundResult.Accepted })
            assertEquals(1, results.count { it == PlatformInboundResult.Duplicate })
            fixture.awaitRequest("PROMOTED_MENTION")
            val promoted = stored()
            assertEquals(prior.id, promoted.id)
            assertEquals(prior.sessionId, promoted.sessionId)
            assertEquals("TRIGGER_AGENT", promoted.processing)
            assertEquals("owner", promoted.targetActorId)
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(incoming("owner", false)))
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

    @Test
    fun accountAndInstallationChangesCannotInheritOwnerOrPersonaBindings() = runBlocking {
        val fixture = Fixture.create()
        try {
            val sink = fixture.sink()
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            fixture.awaitAccount(fixture.envelope(owner, "owner", "OWNER_BEFORE"), sink)
            fixture.awaitAccount(fixture.envelope(other, "other", "OTHER_BEFORE"), sink)
            val routes = fixture.database.platformRouteDao()
            val old = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, other, false), "other"))
            fixture.awaitStage("owner turn completed before persona switch") {
                fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" }
            }
            val secondPersona = fixture.service.savePersona(com.elymbot.android.ui.PersonaCard(name = "Second fixture"))
            fixture.service.activatePersona(secondPersona)
            fixture.awaitAccount(fixture.envelope(other, "again", "OTHER_AFTER"), sink)
            val again = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, other, false), "again"))
            assertEquals(old.sessionId, again.sessionId)
            assertEquals("persona", fixture.database.conversationDao().get(old.sessionId)?.personaId)
            val fresh = fixture.route(PlatformMessageScene.PRIVATE, "new-person")
            fixture.awaitAccount(fixture.envelope(fresh, "other", "NEW_PERSON"), sink)
            val newRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, fresh, false), "other"))
            assertEquals(secondPersona, fixture.database.conversationDao().get(newRow.sessionId)?.personaId)
            assertEquals(secondPersona, fixture.database.conversationDao().getMain()?.personaId)

            val policies = PlatformAccountPolicyStore(fixture.database)
            val settings = requireNotNull(policies.read(fixture.identity, "account")).settings
            policies.save(fixture.identity, "account-two", null, settings)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account-two")
            val secondAccount = owner.copy(accountId = "account-two")
            fixture.awaitAccount(fixture.envelope(secondAccount, "owner", "SECOND_ACCOUNT"), sink)
            val accountRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, secondAccount, false), "owner"))
            assertNotEquals("main", accountRow.sessionId)
            assertTrue("Old account must be rejected", sink.accept(fixture.envelope(owner, "old", "OLD")) is PlatformInboundResult.Rejected)

            val reinstalled = ToolInstallationIdentity("fixture", "replacement")
            policies.save(reinstalled, "account-two", null, settings)
            fixture.access.active = reinstalled
            fixture.service.observePlatformAccount(reinstalled, fixture.handle.state)
            assertTrue("Old installation must be rejected", sink.accept(fixture.envelope(secondAccount, "old-install", "OLD")) is PlatformInboundResult.Rejected)
            val newRoute = secondAccount.copy(installationIdentity = reinstalled)
            val replacementSink = fixture.service.HostPlatformInboundSink(reinstalled, fixture.handle.platformId, fixture.handle.state)
            fixture.awaitAccount(fixture.envelope(newRoute, "owner", "REINSTALLED"), replacementSink)
            val replacement = requireNotNull(routes.scopedInbound("fixture", reinstalled.instanceId,
                platformConversationScopeId(reinstalled, newRoute, false), "owner"))
            assertNotEquals("main", replacement.sessionId)
            assertNotEquals(accountRow.sessionId, replacement.sessionId)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun pauseSurvivesServiceRestartAndBackfillDoesNotTrigger() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(type = PlatformAccountType.SHARED,
                    rules = current.settings.rules.copy(privateUsers = setOf("owner")),
                    hosting = PlatformHostingSettings(PlatformHostingMode.ALWAYS, humanPauseMillis = 120_000)), false,
            ))
            val route = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            var sink = fixture.sink()
            fixture.awaitAccount(fixture.envelope(route, "source", "RESTART_SOURCE"), sink)
            fixture.awaitDelivery("fixture response", "DELIVERED", "initial platform response")
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route, false), "source"))
            assertNotEquals("main", source.sessionId)
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            })
            assertEquals(route, target.route)
            assertTrue(fixture.service.sendManualReply("main", source.id, target, "WRONG_SESSION") is PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, "RESTART_MANUAL"))
            fixture.awaitDelivery("RESTART_MANUAL", "DELIVERED", "manual reply before restart")
            val count = fixture.gateway.requests.size
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            assertTrue("Disconnected input must be rejected",
                sink.accept(fixture.envelope(route, "offline", "OFFLINE")) is PlatformInboundResult.Rejected)
            fixture.handle.account.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
            fixture.restart()
            sink = fixture.sink()
            fixture.awaitAccount(fixture.envelope(route, "paused", "PAUSED_AFTER_RESTART"), sink)
            assertEquals(count, fixture.gateway.requests.size)
            val backfill = fixture.envelope(route, "backfill", "BACKFILL_MARKER")
                .copy(processing = PlatformInboundProcessing.CONTEXT_ONLY)
            val resolver = fixture.historyResolver(policies)
            val snapshot = resolver.historyScopeSnapshot()
            assertTrue("Allowed private route must be in history scope",
                snapshot.scopes.any { it.route == route && it.historyVisibility == PlatformHistoryVisibility.PRIVATE })
            assertEquals(PlatformInboundResult.Accepted, sink.acceptBackfill(backfill, snapshot.policyRevision))
            assertEquals(PlatformInboundResult.Duplicate, sink.acceptBackfill(backfill, snapshot.policyRevision))
            assertEquals(count, fixture.gateway.requests.size)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.resumePlatformHosting("main", fixture.identity, route))
            assertEquals(count, fixture.gateway.requests.size)
            val remoteId = "remote-${fixture.handle.sent.size + 1}"
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(route, "new", "NEW_AFTER_RESUME")))
            fixture.awaitRequest("NEW_AFTER_RESUME", "new request after resume")
            fixture.awaitStage("new response projected") {
                fixture.database.openHelper.readableDatabase.query(
                    "SELECT 1 FROM reply_deliveries d JOIN messages m ON m.id = d.messageId " +
                        "WHERE d.remoteMessageId = ? AND d.status = 'DELIVERED' AND m.category = 'PROJECTED_REPLY'",
                    arrayOf(remoteId),
                ).use { it.moveToFirst() }
            }
            fixture.awaitStage("new delivery changes history boundary") {
                val latest = resolver.historyScopeSnapshot()
                latest.policyRevision != snapshot.policyRevision &&
                    latest.scopes.any { it.route == route && it.lastOwnReplyMessageId == remoteId }
            }
            val latest = resolver.historyScopeSnapshot()
            assertEquals(remoteId, latest.scopes.single { it.route == route }.lastOwnReplyMessageId)
            assertTrue("Old history revision must be rejected after a new delivery boundary",
                sink.acceptBackfill(backfill, snapshot.policyRevision) is PlatformInboundResult.Rejected)
            assertEquals(PlatformInboundResult.Duplicate, sink.acceptBackfill(backfill, latest.policyRevision))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun echoBeforeReceiptCannotTriggerAndUnknownDeliveryCannotBeRetried() = runBlocking {
        val fixture = Fixture.create()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            fixture.handle.sendGate = entered to release
            val sink = fixture.sink()
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(owner, "first", "FIRST_INBOUND"), sink)
            assertNotNull("Platform send did not start", withTimeoutOrNull(15_000) { entered.await(); true })
            val echo = fixture.envelope(owner.copy(actorId = "account"), "remote-1", "ECHO")
                .copy(authorship = PlatformMessageAuthorship.AGENT_ECHO)
            assertTrue("Unconfirmed echo must not enter the conversation", sink.accept(echo) is PlatformInboundResult.Rejected)
            fixture.handle.sendGate = null
            release.complete(Unit)
            fixture.awaitDelivery("fixture response", "DELIVERED", "first receipt committed")
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            for (wrong in listOf(
                owner.copy(actorId = "account", conversationId = "private:other"),
                owner.copy(actorId = "account", accountId = "other-account"),
                owner.copy(actorId = "account", installationIdentity = ToolInstallationIdentity("fixture", "other-install")),
            )) {
                assertTrue("Echo from a different target, account or installation must be rejected",
                    sink.accept(echo.copy(message = echo.message.copy(origin = wrong))) is PlatformInboundResult.Rejected)
            }
            fixture.gateway.replyArguments = """{"messages":[{"text":"UNKNOWN_RESPONSE"}]}"""
            fixture.handle.results.add(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST))
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(owner, "second", "SECOND_INBOUND")))
            val unknown = fixture.awaitDelivery("UNKNOWN_RESPONSE", "UNKNOWN", "unknown platform receipt")
            assertTrue(runCatching { fixture.service.retryDelivery(unknown.first, unknown.second) }.exceptionOrNull() is UiServiceException)
            assertEquals(2, fixture.handle.sent.size)
            val uncertainEcho = echo.copy(message = echo.message.copy(messageId = "remote-2"))
            assertTrue("Unknown receipt must not authenticate an echo", sink.accept(uncertainEcho) is PlatformInboundResult.Rejected)
            assertEquals(2, fixture.handle.sent.size)
        } finally {
            release.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun onlyBoundOwnerCanContinuePausedAppTurn() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.holdMarker = "PRIVATE_APP_TURN"
            fixture.service.send("main", "PRIVATE_APP_TURN", null)
            fixture.awaitRequest("PRIVATE_APP_TURN", "initial App request")
            fixture.awaitStage("App pause available") { fixture.service.conversation("main").first().canPauseTurn }
            fixture.service.pauseTurn("main")
            fixture.awaitStage("App turn paused") { fixture.service.conversation("main").first().canResumeTurn }
            fixture.gateway.release.complete(Unit)
            val sink = fixture.sink()
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            fixture.awaitAccount(fixture.envelope(other, "other-continue", "继续"), sink)
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val paused = fixture.database.turnDao().latest("main") ?: error("Missing paused turn")
            assertNull("Other actor cannot take over the App turn",
                fixture.database.platformRouteDao().ownerTakeover("main", paused.sequence, paused.executionId, paused.attemptId))
            assertTrue(fixture.service.conversation("main").first().canResumeTurn)
            fixture.awaitAccount(fixture.envelope(owner, "owner-continue", "继续"), sink)
            fixture.awaitStage("bound owner resumed the original turn") {
                fixture.database.platformRouteDao().ownerTakeover("main", paused.sequence, paused.executionId, paused.attemptId) != null
            }
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(fixture.envelope(owner, "owner-continue", "继续")))
            assertEquals(paused.sequence, fixture.database.turnDao().latest("main")?.sequence)
        } finally {
            fixture.gateway.release.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun sameMessageIdInTwoThreadsKeepsSeparateTargetsAndLateEchoes() = runBlocking {
        val fixture = Fixture.create()
        try {
            val sink = fixture.sink()
            val first = fixture.route(PlatformMessageScene.COMMENT, "owner")
            val second = first.copy(threadId = "second-thread")
            val a = fixture.envelope(first, "same-id", "THREAD_A", true)
            val b = fixture.envelope(second, "same-id", "THREAD_B", true)
            fixture.awaitAccount(a, sink)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(b))
            fixture.awaitStage("both thread replies") {
                fixture.handle.sent.count { it.reference?.messageId == "same-id" } == 2
            }
            val targets = fixture.handle.sent.filter { it.reference?.messageId == "same-id" }.map { it.target }.toSet()
            assertEquals(setOf(first, second), targets)
            val routes = fixture.database.platformRouteDao()
            val firstRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, first, false), "same-id"))
            val secondRow = requireNotNull(routes.scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, second, false), "same-id"))
            assertNotEquals(firstRow.id, secondRow.id)
            fixture.awaitStage("both receipts committed") {
                routes.confirmedReplySource("fixture", fixture.identity.instanceId, "account", "fixture", "remote-1") != null &&
                    routes.confirmedReplySource("fixture", fixture.identity.instanceId, "account", "fixture", "remote-2") != null
            }
            fixture.awaitStage("both inbound turns completed") {
                routes.scopedInbound("fixture", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, first, false), "same-id")?.status == "COMPLETED" &&
                    routes.scopedInbound("fixture", fixture.identity.instanceId, platformConversationScopeId(fixture.identity, second, false), "same-id")?.status == "COMPLETED"
            }
            val requests = fixture.gateway.requests.size
            val echo = fixture.envelope(first.copy(actorId = "account"), "remote-1", "LATE_ECHO")
                .copy(authorship = PlatformMessageAuthorship.AGENT_ECHO)
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(a))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(b))
            assertEquals(requests, fixture.gateway.requests.size)
            assertEquals(2, fixture.handle.sent.count { it.reference?.messageId == "same-id" })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun privateQuestionRejectsOtherSourcesAsAnswers() = runBlocking {
        val fixture = Fixture.create()
        try {
            fixture.gateway.askOnMarker = "PRIVATE_QUESTION"
            val sink = fixture.sink()
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(owner, "question", "PRIVATE_QUESTION"), sink)
            fixture.awaitStage("private question waiting") {
                fixture.service.executionSnapshots.first()["main"]?.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
            }
            assertTrue(fixture.gateway.requests.any { request ->
                request.messages.toString().contains("PRIVATE_QUESTION") && request.tools.any { it.name == "AskUserQuestion" }
            })
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(other, "other", "OTHER_PRIVATE")))
            fixture.awaitRequest("OTHER_PRIVATE", "other private progresses")
            val public = fixture.route(PlatformMessageScene.COMMENT, "owner")
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(public, "public", "PUBLIC_NOT_ANSWER", true)))
            val intents = fixture.database.sessionControlIntentDao()
            assertTrue(intents.forSession("main").none { it.action == "ANSWER" || it.action == "STEER" })
            assertEquals(AgentExecutionPhase.WAITING_FOR_ANSWER, fixture.service.executionSnapshots.first()["main"]?.phase)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(fixture.envelope(owner, "answer", "OWNER_ANSWER")))
            val resumed = fixture.awaitRequest("OWNER_ANSWER", "owner answer resumes")
            assertFalse(resumed.messages.toString().contains("OTHER_PRIVATE"))
            assertFalse(resumed.messages.toString().contains("PUBLIC_NOT_ANSWER"))
            fixture.awaitStage("owner answer recorded") {
                intents.forSession("main").any { it.action == "ANSWER" && it.principalActorId == "owner" }
            }
            assertTrue(intents.forSession("main").filter { it.action == "ANSWER" }.all { it.principalActorId == "owner" })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun backfillCannotAnswerPrivateQuestionAndRetriesKeepTheirOriginalTargets() = runBlocking {
        val fixture = Fixture.create()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val initial = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", initial.revision,
                initial.settings.copy(rules = initial.settings.rules.copy(publicGroupHistory = setOf("group"))), false,
            ))
            fixture.gateway.askOnMarker = "APP_QUESTION"
            fixture.service.send("main", "APP_QUESTION", null)
            fixture.awaitStage("app question waiting") {
                fixture.service.executionSnapshots.first()["main"]?.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
            }
            val sink = fixture.sink()
            val group = fixture.route(PlatformMessageScene.GROUP, "other").copy(conversationId = "group")
            fixture.awaitAccount(fixture.envelope(group, "live-context", "GROUP_LIVE_CONTEXT")
                .copy(processing = PlatformInboundProcessing.CONTEXT_ONLY), sink)
            val snapshot = fixture.historyResolver(policies).historyScopeSnapshot()
            assertTrue("Public group must have a verified history binding", snapshot.scopes.any {
                it.route == group.copy(actorId = null) && it.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC
            })
            val revision = snapshot.policyRevision
            val history = fixture.envelope(group, "backfill", "GROUP_BACKFILL")
                .copy(processing = PlatformInboundProcessing.CONTEXT_ONLY, historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC)
            assertTrue("Stale history revision must be rejected",
                sink.acceptBackfill(history, "platform-history:stale") is PlatformInboundResult.Rejected)
            assertEquals(PlatformInboundResult.Accepted, sink.acceptBackfill(history, revision))
            assertEquals(PlatformInboundResult.Duplicate, sink.acceptBackfill(history, revision))
            assertEquals(AgentExecutionPhase.WAITING_FOR_ANSWER, fixture.service.executionSnapshots.first()["main"]?.phase)
            assertTrue(fixture.database.sessionControlIntentDao().forSession("main").none { it.action == "ANSWER" })
            fixture.service.send("main", "APP_ANSWER", null)
            val resumed = fixture.awaitRequest("APP_ANSWER", "app answer resumes")
            assertFalse(resumed.messages.toString().contains("GROUP_BACKFILL"))
            fixture.awaitStage("app turn completed") {
                fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" }
            }

            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(type = PlatformAccountType.SHARED, hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL)), false,
            ))
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            fixture.awaitAccount(fixture.envelope(owner, "owner-src", "OWNER_SOURCE"), sink)
            fixture.awaitAccount(fixture.envelope(other, "other-src", "OTHER_SOURCE"), sink)
            val dao = fixture.database.platformRouteDao()
            suspend fun target(route: MessageRoute, id: String): Pair<PlatformInboundInboxEntity, MessageReference> {
                val row = requireNotNull(dao.scopedInbound("fixture", fixture.identity.instanceId,
                    platformConversationScopeId(fixture.identity, route, false), id))
                val reference = requireNotNull(withTimeoutOrNull(15_000) {
                    fixture.service.manualReplyTarget(row.sessionId, row.id).first { it != null }
                })
                return row to reference
            }
            val (ownerRow, ownerTarget) = target(owner, "owner-src")
            val (otherRow, otherTarget) = target(other, "other-src")
            fixture.handle.results.add(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(ownerRow.sessionId, ownerRow.id, ownerTarget, "OWNER_RETRY"))
            val failed = fixture.awaitDelivery("OWNER_RETRY", "FAILED")
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(otherRow.sessionId, otherRow.id, otherTarget, "OTHER_SEND"))
            fixture.awaitDelivery("OTHER_SEND", "DELIVERED")
            fixture.service.retryDelivery(failed.first, failed.second)
            fixture.awaitDelivery("OWNER_RETRY", "DELIVERED")
            assertEquals(listOf(owner, other, owner), fixture.handle.sent.map { it.target })
            assertEquals(listOf(ownerTarget, otherTarget, ownerTarget), fixture.handle.sent.map { it.reference })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun historyToolCannotReadPrivateMaterialFromPublicOrOtherActor() = runBlocking {
        val fixture = Fixture.create(checkToolAccess = true)
        try {
            fixture.gateway.probeHistory = true
            fixture.service.send("main", "PRIVATE_HISTORY_SENTINEL", null)
            fixture.awaitStage("private seed turn") {
                fixture.database.turnDao().observeForSession("main").first().any { it.status == "COMPLETED" }
            }
            val reference = fixture.results.persist("main", "PRIVATE_RESULT_SENTINEL")
            fixture.gateway.probeReference = reference.ref
            fixture.service.send("main", "READ_PRIVATE", null)
            suspend fun toolResult(probe: String): String {
                fixture.awaitStage("history tool result for $probe") {
                    fixture.gateway.requests.any { request ->
                        request.messages.any { it.role == ModelRole.TOOL && it.toolCallId == probe }
                    }
                }
                val request = fixture.gateway.requests.first { r ->
                    r.messages.any { it.role == ModelRole.TOOL && it.toolCallId == probe }
                }
                return request.messages.last { it.role == ModelRole.TOOL && it.toolCallId == probe }
                    .content.filterIsInstance<ModelContentPart.Text>().joinToString("") { it.value }
            }
            fun jsonOrNull(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            fun historyRecords(text: String) = requireNotNull(jsonOrNull(text)) { "HistoryRead must return a scoped JSON page" }
                .also { assertEquals("current", it.getValue("sessionScope").jsonPrimitive.content) }
                .getValue("records").jsonArray.map { it.jsonObject.getValue("text").jsonPrimitive.content }
            assertTrue("Private read must establish the sentinel in a tool result",
                historyRecords(toolResult("probe-READ_PRIVATE")).any { it.contains("PRIVATE_HISTORY_SENTINEL") })
            assertTrue("Private result must be readable in its own session",
                toolResult("result-READ_PRIVATE").contains("PRIVATE_RESULT_SENTINEL"))
            fixture.awaitStage("private read turn completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 2
            }
            val sink = fixture.sink()
            val comment = fixture.route(PlatformMessageScene.COMMENT, "owner")
            fixture.awaitAccount(fixture.envelope(comment, "restricted", "READ_RESTRICTED", true), sink)
            val restricted = toolResult("probe-READ_RESTRICTED")
            assertTrue("First restricted public history must be empty", historyRecords(restricted).isEmpty())
            val restrictedResult = toolResult("result-READ_RESTRICTED")
            assertNull("Restricted result read must not return a result page", jsonOrNull(restrictedResult)?.get("ref"))
            assertFalse("Restricted result read leaked private output", restrictedResult.contains("PRIVATE_RESULT_SENTINEL"))
            fixture.awaitStage("restricted turn completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 3
            }
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision, current.settings, true,
            ))
            fixture.awaitAccount(fixture.envelope(comment, "full", "READ_FULL", true), sink)
            val full = toolResult("probe-READ_FULL")
            assertNull("Full context must not return a private history page", jsonOrNull(full)?.get("records"))
            assertFalse("Public source cannot invoke private history even with full context", full.contains("PRIVATE_HISTORY_SENTINEL"))
            val fullResult = toolResult("result-READ_FULL")
            assertNull("Full context cannot grant result readback", jsonOrNull(fullResult)?.get("ref"))
            assertFalse(fullResult.contains("PRIVATE_RESULT_SENTINEL"))
            fixture.awaitStage("full turn completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 4
            }
            val latest = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", latest.revision,
                latest.settings.copy(publicContext = PlatformPublicContext.Restricted), false,
            ))
            fixture.awaitAccount(fixture.envelope(comment, "restricted-again", "READ_AGAIN", true), sink)
            val againRecords = historyRecords(toolResult("probe-READ_AGAIN"))
            assertTrue("Re-restricted history leaked private text", againRecords.none { it.contains("PRIVATE_HISTORY_SENTINEL") })
            assertFalse("Re-restricted result read leaked private output", toolResult("result-READ_AGAIN").contains("PRIVATE_RESULT_SENTINEL"))
            fixture.awaitStage("re-restricted turn completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 5
            }
            requireNotNull(fixture.permissions).set(
                ToolPermissionKey("core.history-read", ToolPermissionSource.PLATFORM_OTHER), ToolPermissionLevel.DENY,
            )
            fixture.awaitAccount(fixture.envelope(comment, "denied", "READ_DENIED", true), sink)
            val denied = toolResult("probe-READ_DENIED")
            assertNull("Revoked history permission must not return a page", jsonOrNull(denied)?.get("records"))
            assertFalse(denied.contains("PRIVATE_HISTORY_SENTINEL"))
            fixture.awaitStage("revoked history turn completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } >= 6
            }
            requireNotNull(fixture.permissions).set(
                ToolPermissionKey("core.history-read", ToolPermissionSource.PLATFORM_OTHER), ToolPermissionLevel.ALLOW,
            )
            val other = fixture.route(PlatformMessageScene.PRIVATE, "other")
            fixture.awaitAccount(fixture.envelope(other, "other", "READ_OTHER"), sink)
            assertTrue("Other actor's history leaked main history",
                historyRecords(toolResult("probe-READ_OTHER")).none { it.contains("PRIVATE_HISTORY_SENTINEL") })
            assertFalse("Other actor's result read leaked main output", toolResult("result-READ_OTHER").contains("PRIVATE_RESULT_SENTINEL"))
            val completedBefore = fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" }
            val secondThread = comment.copy(threadId = "other-thread")
            fixture.awaitAccount(fixture.envelope(comment, "scope-first", "FIRST_SCOPE_MARKER", true), sink)
            fixture.awaitStage("first public scope completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } > completedBefore
            }
            fixture.awaitAccount(fixture.envelope(secondThread, "scope-second", "SECOND_SCOPE_MARKER", true), sink)
            fixture.awaitStage("second public scope completed") {
                fixture.database.turnDao().observeForSession("main").first().count { it.status == "COMPLETED" } > completedBefore + 1
            }
            fixture.awaitAccount(fixture.envelope(comment, "scope-read", "READ_SCOPE", true), sink)
            val scopedRecords = historyRecords(toolResult("probe-READ_SCOPE"))
            assertTrue("Same public thread must retain its history", scopedRecords.any { it.contains("FIRST_SCOPE_MARKER") })
            assertTrue("Other thread and private history must stay excluded",
                scopedRecords.none { it.contains("SECOND_SCOPE_MARKER") || it.contains("PRIVATE_HISTORY_SENTINEL") })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun boundOwnerReadsExactMaterialWhileOtherAndPublicSourcesCannotCross() = runBlocking {
        val fixture = Fixture.create(checkToolAccess = true, materialHistory = true)
        try {
            val service = fixture.service
            val repository = fixture.repository
            val session = service.newSession("persona")
            val initial = requireNotNull(fixture.database.checkpointDao().getByNumber(session, 1))
            val bytes = "material-attachment-sentinel".toByteArray()
            val imported = repository.assets.importPlatformMedia(session, "fixture.txt", 1024, "text/plain") { out ->
                out.write(bytes)
                PlatformMediaReadResult.Copied("text/plain", bytes.size.toLong())
            } as PlatformAssetImportResult.Stored
            try {
                assertTrue(repository.historyStore.appendMessage(SessionHistoryMessage(
                    "material-original", session, 1, 0, "USER", "HISTORY", "material-history-sentinel", 1,
                    attachments = listOf(SessionHistoryAttachment("material-attachment", imported.asset.relativePath,
                        "text/plain", bytes.size.toLong())),
                )))
            } finally { imported.asset.referenceLease?.close() }
            val conversation = requireNotNull(fixture.database.conversationDao().get(session))
            fixture.database.conversationDao().update(conversation.copy(nextTurnSequence = 2))
            fixture.gateway.materialProbe = Triple(session, "material-original", "material-attachment")
            assertEquals(PlatformUiActionResult.Completed, service.bindPlatformOwner("main", fixture.identity, "account", "owner"))

            suspend fun probe(route: MessageRoute, marker: String, mention: Boolean = false): Pair<String, String> {
                val id = "inbound-$marker"
                fixture.awaitAccount(fixture.envelope(route, id, "MATERIAL_PROBE_$marker", mention), fixture.sink())
                val call = "material-attachment-$marker"
                fixture.awaitStage("material probe $marker") {
                    fixture.gateway.requests.any { request -> request.messages.any { it.role == ModelRole.TOOL && it.toolCallId == call } }
                }
                val request = fixture.gateway.requests.first { r -> r.messages.any { it.role == ModelRole.TOOL && it.toolCallId == call } }
                fun result(callId: String) = request.messages.last { it.role == ModelRole.TOOL && it.toolCallId == callId }
                    .content.filterIsInstance<ModelContentPart.Text>().joinToString("") { it.value }
                val result = result("material-history-$marker") to result(call)
                fixture.awaitStage("material turn $marker completed") {
                    val row = fixture.database.platformRouteDao().scopedInbound("fixture", fixture.identity.instanceId,
                        platformConversationScopeId(fixture.identity, route, false), id)
                    val turn = row?.let { entry -> entry.turnSequence?.let { fixture.database.turnDao().get(entry.sessionId, it) } }
                    turn != null && turn.status != "RUNNING"
                }
                return result
            }
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            val allowed = probe(owner, "OWNER")
            assertTrue(Json.parseToJsonElement(allowed.first).jsonObject.getValue("records").jsonArray
                .any { it.jsonObject.getValue("text").jsonPrimitive.content == "material-history-sentinel" })
            assertEquals("material-attachment-sentinel", Json.parseToJsonElement(allowed.second).jsonObject
                .getValue("text").jsonPrimitive.content)
            val materialNames = com.elymbot.core.tool.MaterialFileToolKind.entries.map { it.toolName }.toSet()
            assertTrue(fixture.gateway.materialTools.getValue("OWNER").containsAll(materialNames))
            val other = probe(fixture.route(PlatformMessageScene.PRIVATE, "other"), "OTHER")
            val group = owner.copy(scene = PlatformMessageScene.GROUP, conversationId = "group:42", contentId = null, threadId = null)
            val public = probe(group, "GROUP", true)
            fun assertDenied(marker: String, denied: Pair<String, String>) {
                assertTrue("$marker history: ${denied.first}", denied.first.contains("The history is unavailable or unauthorized."))
                assertTrue("$marker attachment: ${denied.second}", denied.second.contains("The historical attachment is unavailable or unauthorized."))
                assertTrue("$marker must not discover ordinary material tools",
                    fixture.gateway.materialTools.getValue(marker).intersect(materialNames).isEmpty())
            }
            assertDenied("OTHER", other)
            assertDenied("GROUP", public)
            assertEquals(PlatformUiActionResult.Completed, service.bindPlatformOwner("main", fixture.identity, "account", null))
            val unbound = probe(owner, "UNBOUND")
            assertDenied("UNBOUND", unbound)
            assertEquals(PlatformUiActionResult.Completed, service.bindPlatformOwner("main", fixture.identity, "account", "owner"))
            service.restoreCheckpoint(session, initial.displayNumber, initial.id)
            val reset = probe(owner, "RESET")
            assertTrue(Json.parseToJsonElement(reset.first).jsonObject.getValue("records").jsonArray.isEmpty())
            assertTrue(reset.second.contains("The historical attachment is unavailable or unauthorized."))
            assertTrue(fixture.gateway.materialTools.getValue("RESET").containsAll(materialNames))
        } finally { fixture.close() }
    }

    @Test
    fun manualEchoBeforeAndAfterReceiptProjectsOnlyOnce() = runBlocking {
        val fixture = Fixture.create()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val policies = PlatformAccountPolicyStore(fixture.database)
            val current = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", current.revision,
                current.settings.copy(type = PlatformAccountType.SHARED, hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL)), false,
            ))
            val sink = fixture.sink()
            val owner = fixture.route(PlatformMessageScene.PRIVATE, "owner")
            fixture.awaitAccount(fixture.envelope(owner, "source", "MANUAL_ECHO_SOURCE"), sink)
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, owner, false), "source"))
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            })
            fixture.handle.sendGate = entered to release
            assertTrue(fixture.service.sendManualReply(source.sessionId, source.id, target.copy(messageId = "wrong"), "INVALID") is PlatformUiActionResult.Rejected)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.sendManualReply(source.sessionId, source.id, target, "MANUAL_ECHO_TEXT"))
            assertNotNull("Manual send did not start", withTimeoutOrNull(15_000) { entered.await(); true })
            val echo = fixture.envelope(owner.copy(actorId = "account"), "remote-1", "MANUAL_ECHO_TEXT")
                .copy(authorship = PlatformMessageAuthorship.AGENT_ECHO)
            assertTrue("Unconfirmed manual echo must not be accepted", sink.accept(echo) is PlatformInboundResult.Rejected)
            fixture.handle.sendGate = null
            release.complete(Unit)
            fixture.awaitDelivery("MANUAL_ECHO_TEXT", "DELIVERED", "manual receipt committed")
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(echo))
            for (wrong in listOf(
                owner.copy(actorId = "account", conversationId = "private:other"),
                owner.copy(actorId = "account", accountId = "other-account"),
                owner.copy(actorId = "account", installationIdentity = ToolInstallationIdentity("fixture", "other-install")),
            )) {
                assertTrue("Manual echo from a different target, account or installation must be rejected",
                    sink.accept(echo.copy(message = echo.message.copy(origin = wrong))) is PlatformInboundResult.Rejected)
            }
            assertEquals(0, fixture.gateway.requests.size)
            assertEquals(1, fixture.handle.sent.size)
            val count = fixture.database.openHelper.readableDatabase.query(
                "SELECT COUNT(*) FROM messages WHERE sessionId = ? AND role = 'ASSISTANT' AND text = ?",
                arrayOf(source.sessionId, "MANUAL_ECHO_TEXT"),
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getInt(0) }
            assertEquals("Manual reply must be projected once", 1, count)
            val policy = requireNotNull(policies.read(fixture.identity, "account"))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.savePlatformAccountSettings(
                "main", fixture.identity, "account", policy.revision, policy.settings.copy(rules = PlatformAdmissionRules()), false,
            ))
            assertTrue(fixture.service.sendManualReply(source.sessionId, source.id, target, "STALE") is PlatformUiActionResult.Rejected)
            assertEquals(1, fixture.handle.sent.size)
        } finally {
            release.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun communityFollowUpRequiresBotReplyNotManualReply() = runBlocking {
        val fixture = Fixture.create()
        try {
            val sink = fixture.sink()
            val route = fixture.route(PlatformMessageScene.COMMENT, "owner")
            fixture.awaitAccount(fixture.envelope(route, "root", "COMMUNITY_ROOT", true), sink)
            fixture.awaitDelivery("fixture response", "DELIVERED", "bot community reply")
            val source = requireNotNull(fixture.database.platformRouteDao().scopedInbound("fixture", fixture.identity.instanceId,
                platformConversationScopeId(fixture.identity, route, false), "root"))
            val target = requireNotNull(withTimeoutOrNull(15_000) {
                fixture.service.manualReplyTarget(source.sessionId, source.id).first { it != null }
            })
            assertEquals(PlatformUiActionResult.Completed,
                fixture.service.sendManualReply(source.sessionId, source.id, target, "MANUAL_COMMUNITY"))
            fixture.awaitDelivery("MANUAL_COMMUNITY", "DELIVERED", "manual community reply")
            assertEquals(2, fixture.handle.sent.size)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.resumePlatformHosting("main", fixture.identity, route))
            val manualFollow = fixture.envelope(route, "manual-follow", "NO_MENTION").let {
                it.copy(message = it.message.copy(reference = MessageReference(route, "remote-2", "root")))
            }
            assertTrue("A manual reply cannot authorize a Bot continuation", sink.accept(manualFollow) is PlatformInboundResult.Rejected)
            val botFollow = fixture.envelope(route, "bot-follow", "BOT_CONTINUATION").let {
                it.copy(message = it.message.copy(reference = MessageReference(route, "remote-1", "root")))
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(botFollow))
            fixture.awaitRequest("BOT_CONTINUATION", "bot community continuation")
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(botFollow))
        } finally {
            fixture.close()
        }
    }

    private fun Fixture.platformDeliveryCount(turnSequence: Long): Int =
        database.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM reply_deliveries d " +
                "JOIN reply_submissions s ON s.messageId = d.messageId " +
                "WHERE s.sessionId = 'main' AND s.turnSequence = ? AND d.targetKind = 'PLATFORM'",
            arrayOf(turnSequence.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private suspend fun Fixture.awaitQqOfficialInternalFailure(turnSequence: Long, sourceEvent: String) {
        val reached = withTimeoutOrNull(15_000L) {
            repeat(750) {
                val turn = database.turnDao().get("main", turnSequence)
                if (turn?.status == "FAILED" && turn.failureKind == AgentFailureKind.INTERNAL.name && !turn.retryable) {
                    return@withTimeoutOrNull true
                }
                delay(20L)
            }
            false
        }
        val turn = database.turnDao().get("main", turnSequence)
        val queueStates = database.openHelper.readableDatabase.query(
            "SELECT status, processing, historyVisibility, COUNT(*) FROM platform_inbound_inbox " +
                "WHERE sessionId = 'main' GROUP BY status, processing, historyVisibility ORDER BY status, processing",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add("${cursor.getString(0)}/${cursor.getString(1)}/${cursor.getString(2)}=${cursor.getInt(3)}")
                }
            }.ifEmpty { listOf("EMPTY") }.joinToString(",")
        }
        assertTrue(
            "$sourceEvent terminal diagnostic status=${turn?.status ?: "MISSING"}, " +
                "failureKind=${turn?.failureKind ?: "NONE"}, retryable=${turn?.retryable}, " +
                "platformDeliveries=${platformDeliveryCount(turnSequence)}, " +
                "contextCalls=${handle.contexts.size}, sends=${handle.sent.size}, platformQueue=$queueStates",
            reached == true,
        )
    }

    private suspend fun Fixture.configureQqOfficialReplyRoutes() {
        awaitVerified("account")
        val groupId = "300003"
        val memberId = "400004"
        handle.replaceObservedDirectory(listOf(
            PlatformDirectoryEntry("owner", PlatformDirectoryKind.USER, "Owner"),
            PlatformDirectoryEntry(groupId, PlatformDirectoryKind.GROUP, "Group"),
            PlatformDirectoryEntry(memberId, PlatformDirectoryKind.USER, "Group member", parentId = groupId),
        ))
        val policies = PlatformAccountPolicyStore(database)
        val current = requireNotNull(policies.read(identity, "account"))
        val defaults = qqOfficialAccountDefaults()
        val settings = defaults.copy(rules = defaults.rules.copy(
            groupRules = mapOf(groupId to PlatformGroupRules(
                memberIds = setOf(memberId),
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        ))
        assertEquals(PlatformUiActionResult.Completed, service.savePlatformAccountSettings(
            "main", identity, "account", current.revision, settings, false,
        ))
        val routes = database.platformRouteDao()
        val previous = requireNotNull(routes.getOwnerBinding(identity, "account"))
        routes.markOwnerUnbound(
            previous.pluginId, previous.installationInstanceId, previous.accountId,
            previous.autoGrantedPrivatePermission, System.currentTimeMillis(),
        )
        assertEquals(PlatformUiActionResult.Completed, service.bindPlatformOwner("main", identity, "account", "owner"))
    }

    private class RecordingHandle(
        override val platformId: String = "fixture",
        initialState: PlatformRuntimeState? = null,
    ) :
        PlatformPluginHandle, PlatformDirectoryHandle, PlatformAuthenticatedPeerProvider, PlatformContextReplyHandle,
        PlatformMediaReplyHandle {
        val account = MutableStateFlow(initialState ?: if (platformId == "wechat") {
            PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        } else PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account"))
        val peer = MutableStateFlow<String?>(null)
        private val observedEntries = MutableStateFlow<List<PlatformDirectoryEntry>>(emptyList())
        private val observedVersion = MutableStateFlow(0L)
        override val authenticatedPeerId = peer.asStateFlow()
        override val directoryVersion = observedVersion.asStateFlow()
        override val state = account.asStateFlow()
        override val toolSources: List<ToolSource> = emptyList()
        override val capabilities = if (platformId == "wechat") PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.BOT),
            scenes = mapOf(PlatformMessageScene.PRIVATE to PlatformSceneCapability(
                receive = true, send = true, reply = true,
                segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE),
            )),
        ) else if (platformId == QQ_OFFICIAL_PLUGIN_ID) PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.BOT),
            scenes = setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP).associateWith {
                PlatformSceneCapability(
                    receive = true,
                    send = true,
                    reply = true,
                    nestedReply = false,
                    segmentTypes = setOf(
                        PlatformSegmentType.TEXT, PlatformSegmentType.MENTION, PlatformSegmentType.IMAGE,
                        PlatformSegmentType.AUDIO, PlatformSegmentType.VIDEO, PlatformSegmentType.FILE,
                    ),
                )
            },
        ) else PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.BOT, PlatformAccountType.SHARED),
            scenes = PlatformMessageScene.entries.filter { it != PlatformMessageScene.UNSPECIFIED }.associateWith {
                PlatformSceneCapability(true, true, true, true, true, true, PlatformSegmentType.entries.toSet())
            },
            identifiesHumanMessages = true,
        )
        val sent = CopyOnWriteArrayList<PlatformOutboundMessage>()
        val contexts = CopyOnWriteArrayList<Pair<PlatformOutboundMessage, String>>()
        val unavailableContextMessageIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val results = ConcurrentLinkedQueue<PlatformDeliveryResult>()
        val media = java.util.concurrent.ConcurrentHashMap<String, Pair<MessageRoute, ByteArray>>()
        val mediaTypes = java.util.concurrent.ConcurrentHashMap<String, String>()
        val mediaSent = CopyOnWriteArrayList<ByteArray>()
        @Volatile var mediaGate: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null
        @Volatile var sendGate: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null
        fun replaceObservedDirectory(entries: List<PlatformDirectoryEntry>) {
            observedEntries.value = entries.toList()
            observedVersion.value += 1L
        }
        override suspend fun observedDirectory(): List<PlatformDirectoryEntry> = observedEntries.value
        override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) = Unit
        override suspend fun stop() {
            account.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED, accountId = account.value.accountId)
        }
        override suspend fun refreshLogin() = Unit
        override suspend fun reconnect() = Unit
        override suspend fun logout() {
            account.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            replaceObservedDirectory(emptyList())
        }
        override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
            sent += request
            sendGate?.let { (entered, release) -> entered.complete(Unit); release.await() }
            return results.poll() ?: PlatformDeliveryResult.Delivered("remote-${sent.size}")
        }
        override suspend fun sendWithContext(request: PlatformOutboundMessage, contextMessageId: String): PlatformDeliveryResult {
            contexts += request to contextMessageId
            if (contextMessageId in unavailableContextMessageIds) {
                return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY, false)
            }
            return send(request)
        }
        override suspend fun sendMedia(
            request: PlatformOutboundMessage, contextMessageId: String, reader: PlatformOutboundMediaReader,
        ): PlatformDeliveryResult {
            mediaGate?.let { (entered, release) -> entered.complete(Unit); release.await() }
            for (segment in request.segments) {
                val resource = when (segment) {
                    is AgentMessageSegment.Image -> segment.resource
                    is AgentMessageSegment.Audio -> segment.resource
                    is AgentMessageSegment.Video -> segment.resource
                    is AgentMessageSegment.File -> segment.resource
                    else -> continue
                }
                if (!reader.isAuthorized(resource)) return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false)
                val output = java.io.ByteArrayOutputStream()
                val copied = reader.copyMedia(resource, output, 1024 * 1024)
                if (copied !is PlatformMediaReadResult.Copied || !reader.isAuthorized(resource)) {
                    return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false)
                }
                mediaSent += output.toByteArray()
            }
            return send(request)
        }
        override suspend fun copyMedia(reference: MediaResourceReference, destination: OutputStream, maxBytes: Long): PlatformMediaReadResult {
            val (route, bytes) = media[reference.resourceId] ?: return PlatformMediaReadResult.NotFound
            if (reference.scope != route) return PlatformMediaReadResult.NotFound
            if (bytes.size > maxBytes) return PlatformMediaReadResult.TooLarge
            destination.write(bytes)
            return PlatformMediaReadResult.Copied(mediaTypes[reference.resourceId] ?: "image/png", bytes.size.toLong())
        }
        override fun close() = Unit
    }

    private class FixtureAccess(private val handle: PlatformPluginHandle) : PlatformInboundRuntimeAccess {
        @Volatile var stableMapping: ToolInstallationIdentity? = null
        @Volatile var active = ToolInstallationIdentity(handle.platformId, "installation")
        private val handleLock = Mutex()
        override fun isActive(identity: ToolInstallationIdentity) = identity == active
        override fun activeIdentity(pluginId: String) = active.takeIf { it.pluginId == pluginId }
        override fun stableIdentity(identity: ToolInstallationIdentity) =
            stableMapping?.takeIf { identity == active } ?: identity.takeIf(::isActive)
        override fun runtimeIdentity(stable: ToolInstallationIdentity) =
            stableMapping?.takeIf { it == stable }?.let { active } ?: stable.takeIf(::isActive)
        override suspend fun <Result> withActivePlatformHandle(
            identity: ToolInstallationIdentity, action: suspend (PlatformPluginHandle) -> Result,
        ): Result? = if (handle.platformId == "wechat" || handle.platformId == QQ_OFFICIAL_PLUGIN_ID) {
            handleLock.withLock { if (isActive(identity)) action(handle) else null }
        } else if (isActive(identity)) action(handle) else null
    }

    private class RecordingGateway : ModelGateway {
        val requests = CopyOnWriteArrayList<ModelRequest>()
        @Volatile var materialProbe: Triple<String, String, String>? = null
        val materialTools = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
        @Volatile var holdMarker: String? = null
        @Volatile var supportsVision = false
        @Volatile var replyWithMedia = false
        @Volatile var mediaOptionsObserved = false
        @Volatile var mediaCallSubmitted = false
        @Volatile var probeHistory = false
        @Volatile var probeReference: String? = null
        @Volatile var askOnMarker: String? = null
        private val asked = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var replyArguments = """{"messages":[{"text":"fixture response"}]}"""
        val release = CompletableDeferred<Unit>()
        override suspend fun listModels(serviceId: String): List<String> = listOf("test")
        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model, CapabilityStatus.SUPPORTED,
            if (supportsVision) CapabilityStatus.SUPPORTED else CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED,
        )
        override suspend fun probeVision(model: ModelReference): ModelCapabilityReport =
            if (supportsVision) ModelCapabilityReport(model, CapabilityStatus.SUPPORTED,
                CapabilityStatus.SUPPORTED, CapabilityStatus.SUPPORTED) else super<ModelGateway>.probeVision(model)
        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            materialProbe?.let { (session, message, attachment) ->
                val last = request.messages.lastOrNull()
                if (last?.role == ModelRole.TOOL && last.toolCallId?.startsWith("material-attachment-") == true) {
                    return ModelResponse("", ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("reply", "reply", replyArguments)))
                }
                val input = request.messages.lastOrNull { it.role == ModelRole.USER }?.content
                    ?.filterIsInstance<ModelContentPart.Text>()?.joinToString("") { it.value }.orEmpty()
                val marker = Regex("MATERIAL_PROBE_([A-Z]+)").find(input)?.groupValues?.get(1)
                if (last?.role != ModelRole.TOOL && marker != null) {
                    materialTools[marker] = request.tools.mapTo(mutableSetOf()) { it.name }
                    return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                        ModelToolCall("material-history-$marker", "HistoryRead", """{"sessionId":"$session","fromTurn":1,"toTurn":1}"""),
                        ModelToolCall("material-attachment-$marker", "HistoryRead",
                            """{"sessionId":"$session","messageId":"$message","attachmentId":"$attachment"}"""),
                    ))
                }
            }
            if (replyWithMedia && request.messages.lastOrNull()?.role == ModelRole.USER) {
                val description = request.tools.firstOrNull { it.name == "reply" }?.description.orEmpty()
                val options = description.substringAfter("Available media: ", "")
                if (options.isNotEmpty()) {
                    mediaOptionsObserved = true
                    val token = Json.parseToJsonElement(options).jsonArray.first().jsonObject.getValue("token").jsonPrimitive.content
                    mediaCallSubmitted = true
                    return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                        ModelToolCall("reply-media", "reply", """{"messages":[{"segments":[{"text":"RETURNED"},{"token":"$token"}]}]}"""),
                    ))
                }
            }
            if (holdMarker?.let { request.messages.toString().contains(it) } == true) release.await()
            if (probeHistory) {
                val last = request.messages.lastOrNull()
                if (last?.role == ModelRole.TOOL && last.toolCallId?.startsWith("probe-") == true) {
                    val reference = probeReference
                    if (reference != null) return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                        ModelToolCall("result-${requireNotNull(last.toolCallId).removePrefix("probe-")}", "ToolResultRead",
                            """{"ref":"$reference","offset":0,"limit":1024}"""),
                    ))
                    return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("reply", "reply", replyArguments)))
                }
                if (last?.role == ModelRole.TOOL && last.toolCallId?.startsWith("result-") == true) {
                    return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("reply", "reply", replyArguments)))
                }
                if (last?.role != ModelRole.TOOL) {
                    val input = request.messages.lastOrNull { it.role == ModelRole.USER }?.content.toString()
                    val marker = listOf("READ_PRIVATE", "READ_RESTRICTED", "READ_FULL", "READ_AGAIN", "READ_DENIED", "READ_OTHER", "READ_SCOPE")
                        .firstOrNull { input.contains(it) }
                    if (marker != null) return ModelResponse("", ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("probe-$marker", "HistoryRead", "{}")))
                }
            }
            if (askOnMarker?.let { request.messages.toString().contains(it) } == true && asked.compareAndSet(false, true)) {
                return ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                    ModelToolCall("ask", "AskUserQuestion", """{"question":"Choose a format.","options":["Short","Detailed"]}"""),
                ))
            }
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
        var service: ElymBotSessionService,
        val gateway: RecordingGateway,
        val handle: RecordingHandle,
        val results: ToolResultStore,
        val permissions: AppToolPermissionStore?,
        val access: FixtureAccess,
        private var scope: CoroutineScope,
        private val root: File,
        private val createService: (CoroutineScope) -> ElymBotSessionService,
        val repository: ElymBotDataRepository,
        val notificationEvents: CopyOnWriteArrayList<PlatformMessageNotificationEvent>,
        private val cleanup: () -> Unit,
    ) {
        val identity = ToolInstallationIdentity(handle.platformId, "installation")
        suspend fun awaitVerified(accountId: String) = withTimeout(15_000) {
            service.awaitPlatformAccountVerification(access.active, handle.state, accountId)
        }
        fun sink() = service.HostPlatformInboundSink(access.active, handle.platformId, handle.state, handle)
        fun historyResolver(policies: PlatformAccountPolicyStore) = PlatformHistoryScopeResolver(
            identity, handle.platformId, database, policies, handle.state, access::isActive,
        )
        suspend fun restart() {
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            service = createService(scope)
            service.observePlatformAccount(access.active, handle.state)
            handle.state.value.takeIf { it.phase == PlatformRuntimePhase.CONNECTED }?.accountId?.let { awaitVerified(it) }
        }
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
        suspend fun awaitNotification(
            predicate: (PlatformMessageNotificationEvent) -> Boolean,
            stage: String = "platform notification",
        ): PlatformMessageNotificationEvent {
            var match: PlatformMessageNotificationEvent? = null
            withTimeout(15_000) {
                while (match == null) {
                    match = notificationEvents.firstOrNull(predicate)
                    if (match == null) delay(20)
                }
            }
            return requireNotNull(match) { "Timed out waiting for $stage" }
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
            cleanup()
            root.deleteRecursively()
        }
        companion object {
            suspend fun create(
                checkToolAccess: Boolean = false,
                pluginId: String = "fixture",
                materialHistory: Boolean = false,
                initialRuntimeState: PlatformRuntimeState? = null,
            ): Fixture {
                val base = ApplicationProvider.getApplicationContext<Context>()
                val root = File(base.cacheDir, "t04-platform-${UUID.randomUUID()}").apply { check(mkdirs()) }
                val prefs = ConcurrentLinkedQueue<String>()
                val context = if (!materialHistory) base else object : ContextWrapper(base) {
                    override fun getApplicationContext(): Context = this
                    override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
                    override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
                    override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(
                        "$name-${root.name}".also { prefs += it }, mode,
                    )
                }
                val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val identity = ToolInstallationIdentity(pluginId, "installation")
                val handle = RecordingHandle(pluginId, initialRuntimeState)
                val history = JsonlSessionHistoryStore(File(root, "history"))
                val repository = ElymBotDataRepository(context, database,
                    assets = PrivateAssetStore(context, root = File(root, "media")), historyStore = history)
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
                if (pluginId != "wechat") {
                    PlatformAccountPolicyStore(database).save(identity, "account", null, settings)
                    if (!materialHistory) database.platformRouteDao().upsertOwnerBinding(PlatformOwnerBindingEntity(
                        pluginId, "installation", pluginId, "account", "private:owner", "owner", updatedAtEpochMillis = 1,
                    ))
                }
                val access = FixtureAccess(handle)
                val gateway = RecordingGateway()
                val notificationEvents = CopyOnWriteArrayList<PlatformMessageNotificationEvent>()
                val permissions = if (checkToolAccess) AppToolPermissionStore(object : ToolPermissionStorage {
                    private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
                    override fun read(): Map<String, String> = values.toMap()
                    override fun write(key: String, value: String): Boolean { values[key] = value; return true }
                }) else null
                val createService: (CoroutineScope) -> ElymBotSessionService = { serviceScope ->
                    lateinit var service: ElymBotSessionService
                    val reader = if (materialHistory) AppHistoryMaterialReader(
                        AppAuthorizedHistoryReader(history) { service.readAuthorizedHistoryImage(it) }, history,
                        repository.materialArchive, database, { service.authorizeMaterialAccess(it, "core.history-read") },
                        MaterialDocumentProjection(File(root, "projection")),
                    ) else null
                    val historyReader: HistoryReader = reader ?: history
                    val materialRegistrations = if (materialHistory) {
                        val files = AppMaterialFileAccess(repository.assets.mediaSpace.documents,
                            { context, id -> service.materialPermission(context, id) },
                            { context, action, content -> service.requestFileOperationConfirmation(context, action, content) })
                        com.elymbot.core.tool.MaterialFileToolKind.entries.map {
                            ToolRegistration(com.elymbot.core.tool.MaterialFileToolSource(it, files))
                        }
                    } else emptyList()
                    service = ElymBotSessionService(
                        context, repository, RoomModelServiceConnectionProvider(repository), gateway,
                        ReActAgentRuntime(gateway, ContextCompiler(historyReader, history, gateway), historyReader,
                            continuationStore = repository.continuationStore),
                        DefaultSlashCommandParser(), scope = serviceScope, platformInboundRuntimeAccess = access,
                        toolPermissionStore = permissions,
                        toolRegistrations = { materialRegistrations },
                        toolAccessPolicy = if (checkToolAccess) AppToolAccessPolicy(
                            PluginRuntimeManager(context),
                            permissionStore = permissions,
                            originVisible = { accessContext, source -> service.toolOriginVisible(accessContext, source) },
                            authorizeOrigin = { accessContext, source -> service.authorizeToolPermissionOrigin(accessContext, source) },
                        ) else BuiltInOnlyToolAccessPolicy,
                        replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(
                            database, platformAccess = access, authorizeScopedTarget = { service.authorizeScopedReply(it) },
                        ),
                        notificationEventSink = { notificationEvents += it },
                    )
                    service
                }
                val service = createService(scope)
                service.observePlatformAccount(access.active, handle.state)
                if (pluginId != "wechat" && handle.state.value.phase == PlatformRuntimePhase.CONNECTED) {
                    withTimeout(15_000) { service.awaitPlatformAccountVerification(access.active, handle.state, "account") }
                }
                return Fixture(database, service, gateway, handle, repository.toolResultFileStore, permissions, access, scope, root,
                    createService, repository, notificationEvents, { prefs.distinct().forEach { base.deleteSharedPreferences(it) } })
            }
        }
    }
}
