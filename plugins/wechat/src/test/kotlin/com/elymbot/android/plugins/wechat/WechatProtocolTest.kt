package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WechatProtocolTest {
    @get:Rule val temporary = TemporaryFolder()
    private val account = WechatAccount("bot", "owner", "secret", ILINK_BASE)
    private val messages = WechatMessages(ToolInstallationIdentity("wechat", "instance"))
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun checksRoleTargetAndExactReferenceIds() {
        val original = json("""{"message_type":1,"from_user_id":"owner","to_user_id":"bot",
            "message_id":18446744073709551615,"item_list":[{"type":1,"msg_id":"item","text_item":{"text":"hello"}}]}""")
        val event = requireNotNull(messages.parse(account, original, false))
        assertEquals("18446744073709551615", event.message.messageId)
        assertEquals("owner", event.message.origin.actorId)
        assertEquals(PlatformInboundProcessing.TRIGGER_AGENT, event.processing)
        for (bad in listOf(
            """{"message_type":2,"from_user_id":"owner","message_id":"2","item_list":[{"type":1}]}""",
            """{"message_type":1,"from_user_id":"other","message_id":"2","item_list":[{"type":1}]}""",
            """{"message_type":1,"from_user_id":"owner","to_user_id":"other","message_id":"2","item_list":[{"type":1}]}""",
            """{"message_type":1,"from_user_id":"owner","group_id":"group","message_id":"2","item_list":[{"type":1}]}""",
        )) assertNull(messages.parse(account, json(bad), false))
        val quoted = json("""{"message_type":1,"from_user_id":"owner","message_id":"2","item_list":[
            {"type":1,"text_item":{"text":"reply"},"ref_msg":{"message_item":{"type":1,"msg_id":"18446744073709551615"}}}]}""")
        assertEquals("18446744073709551615", messages.parse(account, quoted, true)?.message?.reference?.messageId)
        val conflict = json("""{"message_type":1,"from_user_id":"owner","message_id":"3","item_list":[
            {"type":1,"text_item":{"text":"reply"},"ref_msg":{"svr_id":"different","message_item":{"type":1,"msg_id":"18446744073709551615"}}}]}""")
        assertNull(messages.parse(account, conflict, false)?.message?.reference)
    }

    @Test fun storesPrivateAccountAndCursorAtomically() {
        val store = WechatAccountStore(temporary.newFolder(), TestWechatSecretCipher())
        assertNull(store.read())
        store.write(account.updated("cursor", mapOf("id" to "context")))
        val restored = requireNotNull(store.read())
        assertEquals("owner", restored.peerId)
        assertEquals("cursor", restored.cursor)
        assertEquals("context", restored.contexts["id"])
        store.clear()
        assertNull(store.read())
    }

    @Test fun uploadsAndReadsEncryptedImageWithoutExposingCdnMetadata() = runBlocking {
        var ciphertext = byteArrayOf()
        var key = ""
        val transport = object : WechatTransport {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject {
                key = requireNotNull(body?.string("aeskey"))
                return json("""{"upload_param":"upload"}""")
            }
            override suspend fun cdn(url: String, body: ByteArray?): WechatResponse {
                if (body != null) ciphertext = body.copyOf()
                return WechatResponse(if (body == null) ciphertext else byteArrayOf(), "download")
            }
        }
        val image = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2)
        val media = WechatMedia(transport)
        val item = media.upload(account, image)
        assertEquals("2", item.string("type"))
        val source = requireNotNull(parseImageSource(item))
        assertArrayEquals(requireNotNull(hexBytes(key)), source.key)
        val output = ByteArrayOutputStream()
        assertTrue(media.copy(source, output, 100) is PlatformMediaReadResult.Copied)
        assertArrayEquals(image, output.toByteArray())
        assertEquals(PlatformMediaReadResult.TooLarge, media.copy(source, ByteArrayOutputStream(), 1))
        val inbound = json("""{"message_type":1,"from_user_id":"owner","message_id":"img","item_list":[]}""")
        assertNull(messages.parse(account, inbound, false))
        assertTrue(imageMime(image) == "image/png")
    }

    @Test fun rejectsUntrustedRedirectsAndEncodesQr() {
        assertTrue(trustedWechatUrl("https://ilinkai.weixin.qq.com"))
        assertFalse(trustedWechatUrl("https://weixin.qq.com.example.org"))
        assertFalse(trustedWechatUrl("http://ilinkai.weixin.qq.com"))
        assertFalse(trustedWechatUrl("https://user@ilinkai.weixin.qq.com"))
        assertNotNull(wechatQr("https://example.org/login"))
        assertNull(wechatQr(""))
    }

    @Test fun readsOnlyImagesScopedToTheAuthenticatedOrigin() = runBlocking {
        val directory = temporary.newFolder()
        val cipher = TestWechatSecretCipher()
        WechatAccountStore(directory, cipher).write(account)
        val key = ByteArray(16) { it.toByte() }
        val image = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2)
        val aes = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        }.doFinal(image)
        val key64 = Base64.getEncoder().encodeToString(key)
        var polls = 0
        var downloads = 0
        val transport = object : WechatTransport {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject {
                if (polls++ > 0) awaitCancellation()
                return json("""{"msgs":[
                    {"message_type":1,"from_user_id":"owner","to_user_id":"bot","message_id":"image",
                     "item_list":[{"type":2,"msg_id":"image-item","image_item":{"media":{
                       "encrypt_query_param":"param","aes_key":"$key64"}}}]},
                    {"message_type":1,"from_user_id":"owner","to_user_id":"bot","message_id":"quote",
                     "item_list":[{"type":1,"text_item":{"text":"reply"},"ref_msg":{"message_item":{
                       "type":2,"image_item":{"media":{"encrypt_query_param":"quoted","aes_key":"$key64"}}}}}]}
                ]}""")
            }
            override suspend fun cdn(url: String, body: ByteArray?): WechatResponse {
                downloads++
                return WechatResponse(aes, null)
            }
        }
        val received = CompletableDeferred<List<com.elymbot.core.contract.PlatformInboundEnvelope>>()
        val events = mutableListOf<com.elymbot.core.contract.PlatformInboundEnvelope>()
        val identity = ToolInstallationIdentity("wechat", "instance")
        val handle = WechatPlatformHandle(PluginHostContext(identity, directory), transport, cipher)
        val host = object : PlatformRuntimeHost {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
                error("unused")
        }
        try {
            handle.start(host, PlatformInboundSink {
                events.add(it)
                if (events.size == 2) received.complete(events.toList())
                PlatformInboundResult.Accepted
            })
            val delivered = withTimeout(5000) { received.await() }
            for (event in delivered) {
                val resource = event.message.segments.filterIsInstance<AgentMessageSegment.Image>().single().resource
                val origin = event.message.origin
                assertEquals(origin, resource.scope)
                val output = ByteArrayOutputStream()
                assertTrue(handle.copyMedia(resource, output, 100) is PlatformMediaReadResult.Copied)
                assertArrayEquals(image, output.toByteArray())
                val wrongScopes = listOf(
                    null,
                    origin.copy(actorId = "other"),
                    origin.copy(accountId = "other-bot"),
                    origin.copy(installationIdentity = ToolInstallationIdentity("wechat", "other-instance")),
                )
                for (scope in wrongScopes) {
                    assertEquals(PlatformMediaReadResult.NotFound, handle.copyMedia(resource.copy(scope = scope),
                        ByteArrayOutputStream(), 100))
                }
            }
            assertEquals(2, downloads)
        } finally {
            handle.close()
        }
    }

    @Test fun pairsWithRedirectAndOptionalVerification() = runBlocking {
        val codes = Channel<String>(1)
        codes.send("1234")
        var verificationSeen = false
        var polls = 0
        val transport = object : WechatTransport {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject {
                if (path.endsWith("get_bot_qrcode")) return json("""{"qrcode":"q","qrcode_img_content":"https://example.org/q"}""")
                return when (polls++) {
                    0 -> json("""{"status":"scaned_but_redirect","redirect_host":"redirect.weixin.qq.com"}""")
                    1 -> {
                        assertEquals("https://redirect.weixin.qq.com", base)
                        json("""{"status":"need_verifycode"}""")
                    }
                    else -> {
                        assertEquals("1234", query["verify_code"])
                        json("""{"status":"confirmed","ilink_bot_id":"bot","ilink_user_id":"owner","bot_token":"secret"}""")
                    }
                }
            }
            override suspend fun cdn(url: String, body: ByteArray?): WechatResponse = error("unused")
        }
        val paired = WechatLogin(transport, {}, { if (it) verificationSeen = true }, codes).pair()
        assertEquals("bot", paired?.botId)
        assertEquals("owner", paired?.peerId)
        assertTrue(verificationSeen)
    }
}
