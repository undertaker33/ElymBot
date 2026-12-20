package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.*
import java.io.OutputStream
import java.util.Base64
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
            override suspend fun cdn(url: String, body: ByteArray?): WechatResponse = error("unused")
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

    @Test fun usesExactContextForTextAndNativeImageQuote() = runBlocking {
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
                    val key = Base64.getEncoder().encodeToString(ByteArray(16))
                    json("""{"msgs":[
                        {"message_type":1,"from_user_id":"owner","message_id":"one","context_token":"ctx-one",
                         "item_list":[{"type":1,"text_item":{"text":"first"}}]},
                        {"message_type":1,"from_user_id":"owner","message_id":"two","context_token":"ctx-two",
                         "item_list":[{"type":1,"text_item":{"text":"second"}}]},
                        {"message_type":1,"from_user_id":"owner","message_id":"img","context_token":"ctx-img",
                         "item_list":[{"type":2,"msg_id":"image-item","image_item":{"media":{
                           "encrypt_query_param":"param","aes_key":"$key"}}}]}]}""")
                }
                path.endsWith("getuploadurl") -> json("""{"upload_param":"upload"}""")
                path.endsWith("sendmessage") -> {
                    sent.add(requireNotNull(body))
                    json("""{"ret":0,"message_id":"sent"}""")
                }
                else -> error("unexpected request")
            }
            override suspend fun cdn(url: String, body: ByteArray?): WechatResponse =
                WechatResponse(byteArrayOf(), "download")
        }
        val host = object : PlatformRuntimeHost, PlatformOutboundMediaProvider {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
                error("unused")
            override suspend fun copyOutboundMedia(reference: MediaResourceReference, destination: OutputStream,
                maxBytes: Long): PlatformMediaReadResult {
                assertEquals("asset", reference.resourceId)
                val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1)
                destination.write(bytes)
                return PlatformMediaReadResult.Copied("image/png", bytes.size.toLong())
            }
        }
        val handle = WechatPlatformHandle(PluginHostContext(ToolInstallationIdentity("wechat", "instance"), directory),
            transport, cipher)
        try {
            handle.start(host, PlatformInboundSink {
                if (++receivedCount == 3) received.complete(it)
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
                MediaResourceReference("asset", "image/png"))), MessageReference(target, "img"))
            assertTrue(handle.sendWithContext(image, "img") is PlatformDeliveryResult.Delivered)
            val message = requireNotNull(sent[2].obj("msg"))
            assertEquals("ctx-img", message.string("context_token"))
            val item = (message["item_list"] as kotlinx.serialization.json.JsonArray).first() as JsonObject
            assertEquals("img", item.obj("ref_msg")?.string("svr_id"))
            assertEquals("image-item", item.obj("ref_msg")?.obj("message_item")?.string("msg_id"))
            assertEquals("2", item.obj("ref_msg")?.obj("message_item")?.string("type"))
        } finally {
            handle.close()
        }
    }
}
