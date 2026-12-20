package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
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

class WechatMediaProtocolTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val account = WechatAccount("bot", "owner", "token", ILINK_BASE)
    private val key = ByteArray(16) { it.toByte() }
    private val key64 = Base64.getEncoder().encodeToString(key)
    private val media = """{"encrypt_query_param":"param","aes_key":"$key64"}"""

    @Test fun preservesMixedOrderInlineQuotesAndVoiceMetadata() {
        val messages = WechatMessages(ToolInstallationIdentity("wechat", "instance"))
        val wire = json("""{"message_type":1,"from_user_id":"owner","to_user_id":"bot","message_id":"m",
            "item_list":[
              {"type":1,"text_item":{"text":"first"}},
              {"type":3,"voice_item":{"media":$media,"encode_type":6,"playtime":1234,"text":"spoken"}},
              {"type":1,"ref_msg":{"message_item":{"type":2,"image_item":{"media":$media}}},"text_item":{"text":"reply"}},
              {"type":99}, {"type":4,"file_item":{"media":$media,"file_name":"song.mp3","len":"8"}},
              {"type":5,"video_item":{"media":$media}}, {"type":4,"file_item":{"media":$media,"file_name":"../report.pdf","len":"9"}}
            ]}""")
        val event = requireNotNull(messages.parse(account, wire, false))
        val parts = event.message.segments
        assertEquals(8, parts.size)
        assertEquals(AgentMessageSegment.Text("first"), parts[0])
        assertTrue(parts[1] is AgentMessageSegment.Audio)
        assertEquals(PlatformSegmentDetails(voice = true, transcript = "spoken", durationMillis = 1234), event.segmentDetails[1])
        assertTrue(parts[2] is AgentMessageSegment.Image)
        assertEquals(true, event.segmentDetails[2]?.inlineQuote)
        assertEquals(AgentMessageSegment.Text("reply"), parts[3])
        assertTrue(parts[4] is AgentMessageSegment.Unknown)
        assertTrue(parts[5] is AgentMessageSegment.Audio)
        assertNull(event.segmentDetails[5])
        assertTrue(parts[6] is AgentMessageSegment.Video)
        assertEquals("report.pdf", (parts[7] as AgentMessageSegment.File).resource.displayName)
        assertNull(event.message.reference)
        val transcript = requireNotNull(messages.parse(account, json("""{"message_type":1,"from_user_id":"owner",
            "message_id":"t","item_list":[{"type":3,"voice_item":{"text":"transcribed","playtime":10}}]}"""), false))
        assertEquals(AgentMessageSegment.Text("transcribed"), transcript.message.segments.single())
        assertEquals(true, transcript.segmentDetails[0]?.voice)
    }

    @Test fun retainsAdditionalReferencesAndBoundsSegments() {
        val messages = WechatMessages(ToolInstallationIdentity("wechat", "instance"))
        val wire = json("""{"message_type":1,"from_user_id":"owner","message_id":"m","item_list":[
            {"type":1,"text_item":{"text":"first"},"ref_msg":{"svr_id":"original-one"}},
            {"type":1,"text_item":{"text":"second"},"ref_msg":{"svr_id":"original-two"}}
        ]}""")
        val event = requireNotNull(messages.parse(account, wire, false))
        assertEquals("original-one", event.message.reference?.messageId)
        assertEquals(AgentMessageSegment.Unknown("additional_reference"), event.message.segments[1])
        val long = (0..40).joinToString(",") { """{"type":1,"text_item":{"text":"part-$it"}}""" }
        val limited = requireNotNull(messages.parse(account,
            json("""{"message_type":1,"from_user_id":"owner","message_id":"long","item_list":[$long]}"""), false))
        assertEquals(32, limited.message.segments.size)
        assertEquals(AgentMessageSegment.Unknown("segment_limit"), limited.message.segments.last())
    }

    @Test fun invalidOrOversizedDownloadsNeverPublishPartialPlaintext() = runBlocking {
        val directory = temporary.newFolder()
        val plain = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1)
        val encrypted = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        }.doFinal(plain)
        val emptyPlaintext = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        }.doFinal(byteArrayOf())
        var response = encrypted
        val transport = object : TestWechatTransport() {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject = error("unused")
            override suspend fun download(url: String, output: OutputStream, maxBytes: Long) {
                for (byte in response) output.write(byte.toInt())
            }
        }
        val source = WechatMediaSource("$CDN_BASE/download", key, WechatMediaKind.IMAGE, "image/unknown")
        val media = WechatMedia(transport, directory)
        val output = ByteArrayOutputStream()
        assertTrue(media.copy(source, output, 100) is PlatformMediaReadResult.Copied)
        assertArrayEquals(plain, output.toByteArray())
        output.reset()
        for (invalid in listOf(byteArrayOf(), encrypted.copyOf(encrypted.size - 1), emptyPlaintext)) {
            response = invalid
            assertEquals(PlatformMediaReadResult.Failed, media.copy(source, output, 100))
            assertEquals(0, output.size())
        }
        response = encrypted
        assertEquals(PlatformMediaReadResult.TooLarge, media.copy(source, output, 1))
        assertEquals(0, output.size())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun cleansOnlyUnlockedOldPluginMediaFiles() {
        val directory = temporary.newFolder()
        val old = File(directory, ".wechat-media-123.enc").apply { writeBytes(byteArrayOf(1)); setLastModified(1000) }
        val lockFile = File(directory, ".wechat-media-123.enc.lock")
        val unrelated = File(directory, "other.enc").apply { writeBytes(byteArrayOf(1)); setLastModified(1000) }
        val media = WechatMedia(object : TestWechatTransport() {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject = error("unused")
        }, directory)
        FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                media.cleanOrphans()
                assertTrue(old.exists())
            }
        }
        media.cleanOrphans()
        assertFalse(old.exists())
        assertFalse(lockFile.exists())
        assertTrue(unrelated.exists())
    }

    @Test fun streamsEncryptedUploadAndDeletesTemporaryFiles() = runBlocking {
        val directory = temporary.newFolder()
        val plain = ByteArray(30_000) { (it % 251).toByte() }
        var uploadKey: String? = null
        var uploaded = byteArrayOf()
        val transport = object : TestWechatTransport() {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject {
                assertEquals("ilink/bot/getuploadurl", path)
                assertEquals("3", body?.string("media_type"))
                assertEquals(plain.size.toString(), body?.string("rawsize"))
                uploadKey = body?.string("aeskey")
                return json("""{"upload_param":"param"}""")
            }
            override suspend fun upload(url: String, ciphertext: File): String {
                assertTrue(url.startsWith(CDN_BASE))
                uploaded = ciphertext.readBytes()
                return "download"
            }
        }
        val resource = MediaResourceReference("asset", "audio/mpeg", "song.mp3")
        val reader = object : PlatformOutboundMediaReader {
            override suspend fun isAuthorized(reference: MediaResourceReference) = reference == resource
            override suspend fun copyMedia(reference: MediaResourceReference, output: OutputStream, maxBytes: Long): PlatformMediaReadResult {
                output.write(plain)
                return PlatformMediaReadResult.Copied("audio/mpeg", plain.size.toLong())
            }
        }
        val result = WechatMedia(transport, directory).upload(account, resource, WechatMediaKind.AUDIO, reader, 100_000)
        assertEquals("4", result.item.string("type"))
        assertEquals("song.mp3", result.item.obj("file_item")?.string("file_name"))
        val decrypt = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(requireNotNull(hexBytes(requireNotNull(uploadKey))), "AES"))
        }
        assertArrayEquals(plain, decrypt.doFinal(uploaded))
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun refusesLimitsAndRevokedOrCancelledUploads() = runBlocking {
        val directory = temporary.newFolder()
        val media = WechatMedia(object : TestWechatTransport() {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject = error("unexpected request")
        }, directory)
        val resource = MediaResourceReference("asset", "image/png")
        val reader = object : PlatformOutboundMediaReader {
            override suspend fun isAuthorized(reference: MediaResourceReference) = false
            override suspend fun copyMedia(reference: MediaResourceReference, output: OutputStream, maxBytes: Long): PlatformMediaReadResult {
                val image = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                output.write(image)
                return PlatformMediaReadResult.Copied("image/png", image.size.toLong())
            }
        }
        try {
            media.upload(account, resource, WechatMediaKind.IMAGE, reader, 2)
            fail("Limit must reject")
        } catch (_: MediaLimitExceeded) { }
        try {
            media.upload(account, resource, WechatMediaKind.IMAGE, reader, 100)
            fail("Revocation must reject")
        } catch (_: WechatMediaDenied) { }
        val cancelled = object : PlatformOutboundMediaReader {
            override suspend fun isAuthorized(reference: MediaResourceReference) = true
            override suspend fun copyMedia(reference: MediaResourceReference, output: OutputStream, maxBytes: Long): PlatformMediaReadResult =
                throw CancellationException("cancelled")
        }
        try {
            media.upload(account, resource, WechatMediaKind.IMAGE, cancelled, 100)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun sendsOnlyToCurrentPeerWithExactContextAndRechecksAfterUpload() = runBlocking {
        val directory = temporary.newFolder()
        val cipher = TestWechatSecretCipher()
        WechatAccountStore(directory, cipher).write(account)
        val inbound = CompletableDeferred<PlatformInboundEnvelope>()
        var polls = 0
        var uploads = 0
        var authorized = true
        var failUpload = false
        var revokeOnUpload = true
        var revokeOnSend = false
        var expectedResource: MediaResourceReference? = null
        val sent = mutableListOf<JsonObject>()
        val transport = object : TestWechatTransport() {
            override suspend fun api(base: String, path: String, token: String?, body: JsonObject?,
                query: Map<String, String>, timeoutMs: Long): JsonObject = when {
                path.endsWith("getupdates") -> {
                    if (polls++ > 0) awaitCancellation()
                    json("""{"msgs":[{"message_type":1,"from_user_id":"owner","to_user_id":"bot",
                        "message_id":"original","context_token":"original-context",
                        "item_list":[{"type":1,"text_item":{"text":"hello"}}]}]}""")
                }
                path.endsWith("getuploadurl") -> json("""{"upload_param":"param"}""")
                path.endsWith("sendmessage") -> {
                    sent.add(requireNotNull(body))
                    if (revokeOnSend) authorized = false
                    json("""{"ret":0,"message_id":"delivered"}""")
                }
                else -> error("Unexpected request")
            }
            override suspend fun upload(url: String, ciphertext: File): String {
                uploads++
                if (failUpload) throw WechatHttpFailure()
                if (revokeOnUpload) authorized = false
                return "download"
            }
        }
        val reader = object : PlatformOutboundMediaReader {
            override suspend fun isAuthorized(reference: MediaResourceReference): Boolean {
                expectedResource?.let { assertSame(it, reference) }
                return authorized
            }
            override suspend fun copyMedia(reference: MediaResourceReference, output: OutputStream, maxBytes: Long): PlatformMediaReadResult {
                expectedResource?.let { assertSame(it, reference) }
                val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                output.write(bytes)
                return PlatformMediaReadResult.Copied("image/png", bytes.size.toLong())
            }
        }
        val handle = WechatPlatformHandle(PluginHostContext(ToolInstallationIdentity("wechat", "instance"), directory),
            transport, cipher)
        val host = object : PlatformRuntimeHost {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
                error("unused")
        }
        try {
            handle.start(host, PlatformInboundSink { inbound.complete(it); PlatformInboundResult.Accepted })
            val event = withTimeout(5000) { inbound.await() }
            val target = requireNotNull(event.message.target)
            val request = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Image(MediaResourceReference("asset", "image/png"))))
            assertTrue(handle.sendMedia(request.copy(target = target.copy(conversationId = "other")), "original", reader)
                is PlatformDeliveryResult.Failed)
            assertTrue(handle.sendMedia(request, "expired", reader) is PlatformDeliveryResult.Failed)
            assertEquals(0, uploads)
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false),
                handle.sendMedia(request, "original", reader))
            assertEquals(1, uploads)
            assertTrue(sent.isEmpty())
            authorized = true
            val partial = request.copy(segments = listOf(AgentMessageSegment.Text("first")) + request.segments)
            assertEquals(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.INVALID_TARGET),
                handle.sendMedia(partial, "original", reader))
            assertEquals(2, uploads)
            assertEquals(1, sent.size)
            authorized = true
            failUpload = true
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.CONNECTION_LOST, false),
                handle.sendMedia(request, "original", reader))
            assertEquals(3, uploads)
            assertEquals(1, sent.size)
            failUpload = false
            authorized = false
            val headText = request.copy(segments = listOf(AgentMessageSegment.Text("head")) + request.segments)
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false),
                handle.sendMedia(headText, "original", reader))
            assertEquals(3, uploads)
            assertEquals(1, sent.size)

            authorized = true
            revokeOnUpload = false
            revokeOnSend = true
            val tailText = request.copy(segments = request.segments + AgentMessageSegment.Text("tail"))
            assertEquals(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.INVALID_TARGET),
                handle.sendMedia(tailText, "original", reader))
            assertEquals(4, uploads)
            assertEquals(2, sent.size)
            val imageItem = (sent.last().obj("msg")?.get("item_list") as kotlinx.serialization.json.JsonArray).first() as JsonObject
            assertEquals("2", imageItem.string("type"))

            authorized = true
            revokeOnSend = false
            val originalResource = MediaResourceReference("host-asset", "image/png", scope = event.message.origin)
            expectedResource = originalResource
            val scopedMedia = request.copy(segments = listOf(AgentMessageSegment.Image(originalResource)))
            val text = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("reply")))
            val ownerTarget = target.copy(actorId = "owner")
            for (validTarget in listOf(target, ownerTarget)) {
                assertTrue(handle.sendWithContext(text.copy(target = validTarget), "original") is PlatformDeliveryResult.Delivered)
                assertTrue(handle.sendMedia(scopedMedia.copy(target = validTarget), "original", reader) is PlatformDeliveryResult.Delivered)
                assertEquals("original-context", sent.last().obj("msg")?.string("context_token"))
            }
            assertEquals(6, sent.size)
            assertEquals(6, uploads)
            val invalidTargets = listOf(
                target.copy(actorId = "stranger"),
                ownerTarget.copy(accountId = "other-bot"),
                ownerTarget.copy(conversationId = "other-peer"),
                ownerTarget.copy(channelId = "other-platform"),
                ownerTarget.copy(installationIdentity = ToolInstallationIdentity("wechat", "other-instance")),
                ownerTarget.copy(scene = PlatformMessageScene.GROUP),
            )
            for (invalid in invalidTargets) {
                val rejection = PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false)
                assertEquals(rejection, handle.sendWithContext(text.copy(target = invalid), "original"))
                assertEquals(rejection, handle.sendMedia(scopedMedia.copy(target = invalid), "original", reader))
            }
            assertEquals(6, sent.size)
            assertEquals(6, uploads)
            assertTrue(directory.listFiles().orEmpty().none { it.name.startsWith(".wechat-media-") })
        } finally {
            handle.close()
        }
    }
}
