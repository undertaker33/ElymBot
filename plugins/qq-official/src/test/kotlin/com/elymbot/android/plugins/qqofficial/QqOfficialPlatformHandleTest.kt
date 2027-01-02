package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMediaReader
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformSegmentType
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.OutputStream
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.flow.MutableStateFlow

class QqOfficialPlatformHandleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val installation = ToolInstallationIdentity("qq-official", "synthetic-runtime")
    private val account = QqOfficialAccount("app!unit", "synthetic-secret", "Unit Bot")
    private val target = MessageRoute(
        channelId = "qq-official",
        conversationId = "user!one",
        accountId = account.appId,
        installationIdentity = installation,
        scene = PlatformMessageScene.PRIVATE,
    )

    @Test
    fun outgoingCapabilitiesExcludeMention() {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = false)
        try {
            assertFalse(
                fixture.handle.capabilities.scenes.getValue(PlatformMessageScene.PRIVATE)
                    .segmentTypes.contains(PlatformSegmentType.MENTION),
            )
            assertFalse(
                fixture.handle.capabilities.scenes.getValue(PlatformMessageScene.GROUP)
                    .segmentTypes.contains(PlatformSegmentType.MENTION),
            )
            assertEquals(0, server.requestCount)
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun outgoingMentionIsRejectedWithoutPlaintextOrApiRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = false)
        try {
            val groupTarget = target.copy(conversationId = "group!one", scene = PlatformMessageScene.GROUP)
            field<QqOfficialDirectory>(fixture.handle, "directory").observeGroup(groupTarget.conversationId)
            val result = fixture.handle.sendWithContext(
                PlatformOutboundMessage(
                    groupTarget,
                    listOf(
                        com.elymbot.core.contract.AgentMessageSegment.Text("hello "),
                        com.elymbot.core.contract.AgentMessageSegment.Mention("member!one"),
                    ),
                    MessageReference(groupTarget, "message!current"),
                ),
                "message!current",
            )

            assertTrue(result is PlatformDeliveryResult.Failed)
            assertEquals(0, server.requestCount)
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun tokenIdentityAndGatewayNetworkFailuresWakeForSameAccountWithoutDuplicateWorker() = runBlocking {
        val server = MockWebServer()
        server.start()
        val tokenAttempts = AtomicInteger()
        val identityAttempts = AtomicInteger()
        val gatewayAttempts = AtomicInteger()
        val tokenFailure = CompletableDeferred<Unit>()
        val identityFailure = CompletableDeferred<Unit>()
        val gatewayFailure = CompletableDeferred<Unit>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (chain.request().url.encodedPath) {
                    "/app/getAppAccessToken" -> if (tokenAttempts.incrementAndGet() == 1) {
                        tokenFailure.complete(Unit)
                        throw UnknownHostException("synthetic network failure")
                    }
                    "/users/@me" -> if (identityAttempts.incrementAndGet() == 1) {
                        identityFailure.complete(Unit)
                        throw UnknownHostException("synthetic network failure")
                    }
                    "/gateway/bot" -> if (gatewayAttempts.incrementAndGet() == 1) {
                        gatewayFailure.complete(Unit)
                        throw UnknownHostException("synthetic network failure")
                    }
                }
                chain.proceed(chain.request())
            }
            .build()
        val http = QqOfficialHttp(client)
        val dataDirectory = folder.newFolder()
        val accountStore = QqOfficialAccountStore(dataDirectory, InMemoryCipher())
        accountStore.write(account)
        val restored = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 8)
        val runtimeHost = TestNetworkRuntimeHost(restored)
        val handle = QqOfficialPlatformHandle(
            PluginHostContext(installation, dataDirectory),
            http = http,
            accountStore = accountStore,
            apiFactory = { saved -> QqOfficialApiClient(saved.appId, saved.clientSecret, http, server.url("/")) },
        )
        val sink = com.elymbot.core.contract.PlatformInboundSink { PlatformInboundResult.Accepted }
        try {
            server.enqueue(tokenResponse())
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"bot-user!unit","bot":true,"username":"Unit Bot"}""").build())
            server.enqueue(
                MockResponse.Builder().code(200)
                    .body("""{"url":"wss://untrusted.example.invalid/websocket","shards":1,"session_start_limit":{"remaining":1}}""")
                    .build(),
            )
            handle.start(runtimeHost, sink)
            withTimeout(2_000) { tokenFailure.await() }
            handle.start(runtimeHost, sink)
            restored.emit(Unit)
            withTimeout(2_000) { identityFailure.await() }
            restored.emit(Unit)
            withTimeout(2_000) { gatewayFailure.await() }
            restored.emit(Unit)

            withTimeout(2_000) {
                while (handle.state.value.phase != PlatformRuntimePhase.FAILED) delay(5)
            }
            assertEquals(PlatformRuntimeFailureReason.PROTOCOL, handle.state.value.failure?.reason)
            assertEquals(2, tokenAttempts.get())
            assertEquals(2, identityAttempts.get())
            assertEquals(2, gatewayAttempts.get())
            assertEquals(3, server.requestCount)

            restored.emit(Unit)
            delay(25)
            assertEquals(2, tokenAttempts.get())
            assertEquals(2, identityAttempts.get())
            assertEquals(2, gatewayAttempts.get())
            handle.stop()
            restored.emit(Unit)
            delay(25)
            assertEquals(3, server.requestCount)
        } finally {
            handle.close()
            server.close()
        }
    }

    @Test
    fun networkRestoreAfterExhaustedRetriesRestartsOnlyTheSavedConnection() = runBlocking {
        val server = MockWebServer()
        server.start()
        val dataDirectory = folder.newFolder()
        val accountStore = QqOfficialAccountStore(dataDirectory, InMemoryCipher())
        accountStore.write(account)
        val restored = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 8)
        val runtimeHost = TestNetworkRuntimeHost(restored)
        val factoryCalls = AtomicInteger()
        val sameAppId = AtomicBoolean(true)
        val http = QqOfficialHttp(OkHttpClient())
        val handle = QqOfficialPlatformHandle(
            PluginHostContext(installation, dataDirectory),
            http = http,
            accountStore = accountStore,
            apiFactory = { saved ->
                if (saved.appId != account.appId) sameAppId.set(false)
                factoryCalls.incrementAndGet()
                QqOfficialApiClient(saved.appId, saved.clientSecret, http, server.url("/"))
            },
        )
        val failedState = PlatformRuntimeState(
            phase = PlatformRuntimePhase.FAILED,
            accountId = account.appId,
            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
        )
        try {
            setField(handle, "account", account)
            field<MutableStateFlow<PlatformRuntimeState>>(handle, "stateValue").value = failedState
            setField(handle, "networkRecoveryProvider", runtimeHost)
            setField(handle, "networkRecoveryEnabled", true)
            val ensureListener = handle.javaClass.getDeclaredMethod("ensureNetworkRecoveryListener")
            ensureListener.isAccessible = true
            ensureListener.invoke(handle)

            restored.emit(Unit)
            withTimeout(1_000) {
                while (factoryCalls.get() < 1) delay(5)
            }
            assertTrue(sameAppId.get())
            restored.emit(Unit)
            delay(25)
            assertEquals(1, factoryCalls.get())

            handle.stop()
            restored.emit(Unit)
            delay(25)
            assertEquals(1, factoryCalls.get())
        } finally {
            handle.close()
            server.close()
        }
    }

    @Test
    fun passiveTextUsesMessageIdAndKeepsAutomaticReferenceOutOfNativeQuoteField() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = true)
        try {
            server.enqueue(tokenResponse())
            server.enqueue(sendResponse("bot!reply", "REFIDX_bot_reply=="))
            val result = fixture.handle.sendWithContext(
                PlatformOutboundMessage(
                    target,
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Text("reply")),
                    MessageReference(target, "message!current"),
                ),
                "message!current",
            )

            assertTrue(result is PlatformDeliveryResult.Delivered)
            assertEquals("/app/getAppAccessToken", server.takeRequestWithinTimeout().url.encodedPath)
            val response = server.takeRequestWithinTimeout()
            assertEquals("/v2/users/user!one/messages", response.url.encodedPath)
            val payload = Json.parseToJsonElement(response.body?.utf8().orEmpty()).jsonObject
            assertEquals("message!current", payload["msg_id"]?.toString()?.trim('"'))
            assertEquals("1", payload["msg_seq"]?.toString())
            assertTrue(payload["message_reference"] == null)
            assertEquals("REFIDX_bot_reply==", fixture.messages.referenceIndex(target, "bot!reply"))
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun nativeQuoteReferenceUsesOfficialIndexAlongsidePassiveReplyContext() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = true)
        try {
            server.enqueue(tokenResponse())
            server.enqueue(sendResponse("bot!reply", "REFIDX_bot_reply=="))
            val result = fixture.handle.sendWithContext(
                PlatformOutboundMessage(
                    target,
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Text("reply")),
                    MessageReference(target, "message!original"),
                ),
                "message!current",
            )

            assertTrue(result is PlatformDeliveryResult.Delivered)
            server.takeRequestWithinTimeout()
            val payload = Json.parseToJsonElement(server.takeRequestWithinTimeout().body?.utf8().orEmpty()).jsonObject
            assertEquals("message!current", payload["msg_id"]?.toString()?.trim('"'))
            assertEquals("REFIDX_original==", payload["message_reference"]?.jsonObject?.get("message_id")?.toString()?.trim('"'))
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun existingImageIsUploadedAndReturnedToTheSamePrivateMessage() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = false)
        try {
            server.enqueue(tokenResponse())
            server.enqueue(MockResponse.Builder().code(200).body("""{"file_info":"synthetic-file-info"}""").build())
            server.enqueue(sendResponse("bot!image-reply", "REFIDX_bot_image=="))
            val media = com.elymbot.core.contract.MediaResourceReference("same-message-image", "image/png", "sample.png", 4, target)
            val reader = object : PlatformOutboundMediaReader {
                override suspend fun isAuthorized(reference: com.elymbot.core.contract.MediaResourceReference) = reference == media
                override suspend fun copyMedia(
                    reference: com.elymbot.core.contract.MediaResourceReference,
                    output: OutputStream,
                    maxBytes: Long,
                ): com.elymbot.core.contract.PlatformMediaReadResult {
                    assertTrue(maxBytes >= 4)
                    output.write(byteArrayOf(1, 2, 3, 4))
                    return com.elymbot.core.contract.PlatformMediaReadResult.Copied("image/png", 4, "sample.png")
                }
            }
            val result = fixture.handle.sendMedia(
                PlatformOutboundMessage(
                    target,
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Image(media)),
                    MessageReference(target, "message!current"),
                ),
                "message!current",
                reader,
            )

            assertTrue(result is PlatformDeliveryResult.Delivered)
            server.takeRequestWithinTimeout()
            val upload = server.takeRequestWithinTimeout()
            assertEquals("/v2/users/user!one/files", upload.url.encodedPath)
            val uploadPayload = Json.parseToJsonElement(upload.body?.utf8().orEmpty()).jsonObject
            assertEquals("1", uploadPayload["file_type"]?.toString())
            assertEquals("AQIDBA==", uploadPayload["file_data"]?.toString()?.trim('"'))
            assertEquals("false", uploadPayload["srv_send_msg"]?.toString())
            val send = server.takeRequestWithinTimeout()
            assertEquals("/v2/users/user!one/messages", send.url.encodedPath)
            val messagePayload = Json.parseToJsonElement(send.body?.utf8().orEmpty()).jsonObject
            assertEquals("7", messagePayload["msg_type"]?.toString())
            assertEquals("message!current", messagePayload["msg_id"]?.toString()?.trim('"'))
            assertEquals("synthetic-file-info", messagePayload["media"]?.jsonObject?.get("file_info")?.toString()?.trim('"'))
            assertFalse(messagePayload.containsKey("message_reference"))
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun activeSendWithoutPlatformEligibilityAndUnknownTargetsNeverPostMessages() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = true)
        try {
            server.enqueue(tokenResponse())
            server.enqueue(MockResponse.Builder().code(200).body("""{"username":"Synthetic User","allow_proactive_msg":false}""").build())
            val denied = fixture.handle.send(
                PlatformOutboundMessage(target, listOf(com.elymbot.core.contract.AgentMessageSegment.Text("active"))),
            )
            assertTrue(denied is PlatformDeliveryResult.Failed)
            assertEquals("/app/getAppAccessToken", server.takeRequestWithinTimeout().url.encodedPath)
            assertEquals("/v2/users/user!one/info", server.takeRequestWithinTimeout().url.encodedPath)

            server.enqueue(MockResponse.Builder().code(200).body("""{"username":"Synthetic User","allow_proactive_msg":false}""").build())
            val quotedActive = fixture.handle.send(
                PlatformOutboundMessage(
                    target,
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Text("active quote")),
                    MessageReference(target, "message!original"),
                ),
            )
            assertTrue(quotedActive is PlatformDeliveryResult.Failed)
            assertEquals(3, server.requestCount)
            assertEquals("/v2/users/user!one/info", server.takeRequestWithinTimeout().url.encodedPath)
            assertEquals(3, server.requestCount)

            val unknownTarget = target.copy(conversationId = "user!unobserved")
            val rejected = fixture.handle.send(
                PlatformOutboundMessage(unknownTarget, listOf(com.elymbot.core.contract.AgentMessageSegment.Text("active"))),
            )
            assertTrue(rejected is PlatformDeliveryResult.Failed)

            val unsupportedChannel = fixture.handle.send(
                PlatformOutboundMessage(
                    target.copy(scene = PlatformMessageScene.CHANNEL),
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Text("active")),
                ),
            )
            assertTrue(unsupportedChannel is PlatformDeliveryResult.Failed)
            assertEquals(3, server.requestCount)
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun explicitQuoteWithoutAnObservedOfficialIndexDoesNotFallBackToSending() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = true)
        try {
            val result = fixture.handle.sendWithContext(
                PlatformOutboundMessage(
                    target,
                    listOf(com.elymbot.core.contract.AgentMessageSegment.Text("reply")),
                    MessageReference(target, "unobserved-message-id"),
                ),
                "message!current",
            )
            assertTrue(result is PlatformDeliveryResult.Failed)
            assertEquals(0, server.requestCount)
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    @Test
    fun expiredPassiveContextRejectsTextAndMediaBeforeApiOrCopy() = runBlocking {
        val server = MockWebServer()
        server.start()
        val fixture = createHandle(server, withQuotedInput = false, inputTimestamp = "2000-01-01T00:00:00Z")
        var copies = 0
        try {
            val text = fixture.handle.sendWithContext(
                PlatformOutboundMessage(target, listOf(com.elymbot.core.contract.AgentMessageSegment.Text("late"))),
                "message!current",
            )
            assertTrue(text is PlatformDeliveryResult.Failed)
            val media = com.elymbot.core.contract.MediaResourceReference("expired-image", "image/png", sizeBytes = 1, scope = target)
            val reader = object : PlatformOutboundMediaReader {
                override suspend fun isAuthorized(reference: com.elymbot.core.contract.MediaResourceReference) = reference == media
                override suspend fun copyMedia(
                    reference: com.elymbot.core.contract.MediaResourceReference,
                    output: OutputStream,
                    maxBytes: Long,
                ): com.elymbot.core.contract.PlatformMediaReadResult {
                    copies++
                    output.write(1)
                    return com.elymbot.core.contract.PlatformMediaReadResult.Copied("image/png", 1)
                }
            }
            val image = fixture.handle.sendMedia(
                PlatformOutboundMessage(target, listOf(com.elymbot.core.contract.AgentMessageSegment.Image(media))),
                "message!current",
                reader,
            )
            assertTrue(image is PlatformDeliveryResult.Failed)
            assertEquals(0, copies)
            assertEquals(0, server.requestCount)
        } finally {
            fixture.handle.close()
            server.close()
        }
    }

    private fun createHandle(server: MockWebServer, withQuotedInput: Boolean, inputTimestamp: String? = null): Fixture {
        val dataDirectory = folder.newFolder()
        val http = QqOfficialHttp(OkHttpClient())
        val client = QqOfficialApiClient(account.appId, account.clientSecret, http, server.url("/"))
        val handle = QqOfficialPlatformHandle(
            PluginHostContext(installation, dataDirectory),
            http = http,
            accountStore = QqOfficialAccountStore(dataDirectory, InMemoryCipher()),
            apiFactory = { client },
        )
        setField(handle, "account", account)
        setField(handle, "api", client)
        val state = field<MutableStateFlow<PlatformRuntimeState>>(handle, "stateValue")
        state.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = account.appId)
        val directory = field<QqOfficialDirectory>(handle, "directory")
        directory.activate(account.appId, account.botName)
        directory.observePrivateUser(target.conversationId, "Synthetic User")
        val messages = field<QqOfficialMessages>(handle, "messages")
        if (withQuotedInput) {
            val originalEvent = requireNotNull(
                QqOfficialJson.parseObject(
                    """{"id":"message!original","message_type":0,"content":"quoted","message_scene":{"ext":["msg_idx=REFIDX_original=="]},"author":{"user_openid":"user!one"}}""".toByteArray(),
                ),
            )
            messages.observeSource(QqOfficialMessages.EVENT_C2C, originalEvent)
            messages.parse(QqOfficialMessages.EVENT_C2C, originalEvent, account)
        }
        val messageType = if (withQuotedInput) "103" else "0"
        val ext = if (withQuotedInput) ",\"message_scene\":{\"ext\":[\"msg_idx=REFIDX_current==\",\"ref_msg_idx=REFIDX_original==\"]},\"msg_elements\":[{\"msg_idx\":\"REFIDX_original==\",\"message_type\":0,\"content\":\"quoted\"}]" else ""
        val timestamp = inputTimestamp?.let { ",\"timestamp\":\"$it\"" }.orEmpty()
        val event = requireNotNull(
            QqOfficialJson.parseObject(
                """{"id":"message!current","message_type":$messageType,"content":"current"$timestamp,"author":{"user_openid":"user!one"}$ext}""".toByteArray(),
            ),
        )
        messages.observeSource(QqOfficialMessages.EVENT_C2C, event)
        messages.parse(QqOfficialMessages.EVENT_C2C, event, account)
        return Fixture(handle, messages)
    }

    private fun MockWebServer.takeRequestWithinTimeout() =
        requireNotNull(takeRequest(2, TimeUnit.SECONDS)) { "Expected a request within 2 seconds" }

    private fun <T> field(target: Any, name: String): T {
        val declared = target.javaClass.getDeclaredField(name)
        declared.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return declared.get(target) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val declared = target.javaClass.getDeclaredField(name)
        declared.isAccessible = true
        declared.set(target, value)
    }

    private fun tokenResponse() = MockResponse.Builder()
        .code(200)
        .body("""{"access_token":"synthetic-token","expires_in":7200}""")
        .build()

    private fun sendResponse(id: String, refIndex: String) = MockResponse.Builder()
        .code(200)
        .body("""{"id":"$id","timestamp":"2026-12-27T00:00:00+08:00","ext_info":{"ref_idx":"$refIndex"}}""")
        .build()

    private data class Fixture(val handle: QqOfficialPlatformHandle, val messages: QqOfficialMessages)

    private class InMemoryCipher : QqOfficialSecretCipher {
        override fun encrypt(plain: ByteArray) = plain.copyOf()
        override fun decrypt(encrypted: ByteArray) = encrypted.copyOf()
        override fun deleteKey() = Unit
    }

    private class TestNetworkRuntimeHost(
        private val restored: Flow<Unit>,
    ) : PlatformRuntimeHost, PlatformNetworkRecoveryProvider {
        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
            error("Guest process should not be requested by this test")

        override fun networkRestoredEvents(): Flow<Unit> = restored
    }
}
