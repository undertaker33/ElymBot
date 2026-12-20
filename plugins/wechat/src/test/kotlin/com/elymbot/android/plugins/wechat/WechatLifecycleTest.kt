package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WechatLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun pollsOnceRoutesOnlyOwnerAndDoesNotRetryUnknownSend() = runBlocking {
        val directory = temporary.newFolder()
        val cipher = TestWechatSecretCipher()
        val store = WechatAccountStore(directory, cipher)
        store.write(WechatAccount("bot", "owner", "secret", ILINK_BASE))
        val received = CompletableDeferred<PlatformInboundEnvelope>()
        var polls = 0
        var sends = 0
        val transport = object : WechatTransport {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject {
                return when {
                    path.endsWith("getupdates") -> {
                        if (polls++ > 0) awaitCancellation()
                        json("""{"get_updates_buf":"next","msgs":[
                            {"message_type":1,"from_user_id":"stranger","message_id":"bad","item_list":[{"type":1,"text_item":{"text":"bad"}}]},
                            {"message_type":1,"from_user_id":"owner","to_user_id":"bot","message_id":"good",
                            "context_token":"context","item_list":[{"type":1,"text_item":{"text":"hello"}}]}]}""")
                    }
                    path.endsWith("sendmessage") -> {
                        sends++
                        assertEquals("context", body?.obj("msg")?.string("context_token"))
                        throw WechatHttpFailure()
                    }
                    else -> error("unexpected request")
                }
            }
            override suspend fun cdn(url: String): ByteArray = error("unused")
        }
        val identity = ToolInstallationIdentity("wechat", "instance")
        val handle = WechatPlatformHandle(PluginHostContext(identity, directory), transport, cipher)
        val host = object : PlatformRuntimeHost {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
                error("unused")
        }
        try {
            handle.start(host, PlatformInboundSink {
                received.complete(it)
                PlatformInboundResult.Accepted
            })
            val event = withTimeout(5000) { received.await() }
            assertEquals("good", event.message.messageId)
            assertEquals("owner", handle.authenticatedPeerId.value)
            val target = requireNotNull(event.message.target)
            val invalid = handle.sendWithContext(PlatformOutboundMessage(target.copy(conversationId = "stranger"),
                listOf(AgentMessageSegment.Text("reply"))), "good")
            assertTrue(invalid is PlatformDeliveryResult.Failed)
            assertEquals(0, sends)
            val unknown = handle.sendWithContext(PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("reply"))), "good")
            assertTrue(unknown is PlatformDeliveryResult.Unknown)
            assertEquals(1, sends)
            handle.stop()
            assertNull(handle.authenticatedPeerId.value)
            assertNotNull(store.read())
            handle.logout()
            assertNull(store.read())
        } finally {
            handle.close()
        }
    }

    @Test fun usesExactContextAndRejectsUnsupportedMedia() = runBlocking {
        val directory = temporary.newFolder()
        val cipher = TestWechatSecretCipher()
        WechatAccountStore(directory, cipher).write(WechatAccount("bot", "owner", "secret", ILINK_BASE))
        val received = CompletableDeferred<PlatformInboundEnvelope>()
        val sent = mutableListOf<JsonObject>()
        var receivedCount = 0
        val transport = object : WechatTransport {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject = when {
                path.endsWith("getupdates") -> {
                    if (receivedCount > 0) awaitCancellation()
                    json("""{"msgs":[
                        {"message_type":1,"from_user_id":"owner","message_id":"one","context_token":"ctx-one",
                         "item_list":[{"type":1,"text_item":{"text":"first"}}]},
                        {"message_type":1,"from_user_id":"owner","message_id":"two","context_token":"ctx-two",
                         "item_list":[{"type":1,"text_item":{"text":"second"}}]}
                    ]}""")
                }
                path.endsWith("sendmessage") -> {
                    sent.add(requireNotNull(body))
                    json("""{"ret":0,"message_id":"sent"}""")
                }
                else -> error("unexpected request")
            }
            override suspend fun cdn(url: String): ByteArray = error("unexpected download")
        }
        val host = object : PlatformRuntimeHost {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
                error("unused")
        }
        val handle = WechatPlatformHandle(PluginHostContext(ToolInstallationIdentity("wechat", "instance"), directory),
            transport, cipher)
        try {
            handle.start(host, PlatformInboundSink {
                if (++receivedCount == 2) received.complete(it)
                PlatformInboundResult.Accepted
            })
            val event = withTimeout(5000) { received.await() }
            val target = requireNotNull(event.message.target)
            val text = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("reply")))
            assertTrue(handle.sendWithContext(text, "one") is PlatformDeliveryResult.Delivered)
            assertTrue(handle.sendWithContext(text, "two") is PlatformDeliveryResult.Delivered)
            assertEquals("ctx-one", sent[0].obj("msg")?.string("context_token"))
            assertEquals("ctx-two", sent[1].obj("msg")?.string("context_token"))
            assertTrue(handle.sendWithContext(text, "missing") is PlatformDeliveryResult.Failed)
            assertTrue(handle.send(text) is PlatformDeliveryResult.Failed)
            assertEquals(2, sent.size)
            val image = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Image(
                MediaResourceReference("asset", "image/png"))))
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                handle.sendWithContext(image, "one"))
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY, false),
                handle.sendWithContext(text.copy(reference = MessageReference(target, "one")), "one"))
            assertEquals(2, sent.size)
        } finally {
            handle.close()
        }
    }
}
