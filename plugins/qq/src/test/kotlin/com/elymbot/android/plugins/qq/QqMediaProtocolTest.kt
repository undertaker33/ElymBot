package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMediaReader
import com.elymbot.core.contract.PlatformOutboundMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqMediaProtocolTest {
    private val route = MessageRoute("qq", "group:2000", "1000", scene = PlatformMessageScene.GROUP)
    private val image = MediaResourceReference("opaque", "image/png", sizeBytes = 3, scope = route)
    private val audio = MediaResourceReference("audio", "audio/ogg", sizeBytes = 3, scope = route)

    private class Reader : PlatformOutboundMediaReader {
        var allowed = true
        var bytes = byteArrayOf(1, 2, 3)
        var result: PlatformMediaReadResult? = null
        var revokeAfterCopy = false
        override suspend fun isAuthorized(reference: MediaResourceReference) = allowed
        override suspend fun copyMedia(
            reference: MediaResourceReference,
            output: OutputStream,
            maxBytes: Long,
        ): PlatformMediaReadResult {
            output.write(bytes)
            if (revokeAfterCopy) allowed = false
            return result ?: PlatformMediaReadResult.Copied(reference.mediaType, bytes.size.toLong())
        }
    }

    private suspend fun withStaging(block: suspend (File, QqOutboundMediaStaging) -> Unit) {
        val root = Files.createTempDirectory("qq-media-protocol").toFile().canonicalFile
        try {
            block(root, QqOutboundMediaStaging(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sendsOrderedSegmentsWithPrivateGuestPathsAndCleansEachStage() = runBlocking {
        withStaging { root, staging ->
            val video = image.copy(resourceId = "video", mediaType = "video/mp4")
            val file = image.copy(resourceId = "file", mediaType = "application/pdf", displayName = "notes.pdf")
            val request = PlatformOutboundMessage(route, listOf(
                AgentMessageSegment.Text("before"), AgentMessageSegment.Mention("3000"),
                AgentMessageSegment.Image(image), AgentMessageSegment.Text("between"),
                AgentMessageSegment.Audio(audio), AgentMessageSegment.Video(video), AgentMessageSegment.File(file),
                AgentMessageSegment.Text("after"),
            ))
            val seen = mutableListOf<String>()
            var actions = 0
            val result = deliverQqParts(request, Reader(), staging) { index, segments, mediaBytes ->
                assertEquals(actions++, index)
                if (index in setOf(1, 3, 4, 5)) assertEquals(3L, mediaBytes) else assertEquals(null, mediaBytes)
                segments.forEach { segment ->
                    val type = segment.getValue("type").jsonPrimitive.content
                    seen += type
                    if (type in setOf("image", "record", "video", "file")) {
                        val data = segment.getValue("data").jsonObject
                        val uri = data.getValue("file").jsonPrimitive.content
                        assertTrue(uri.startsWith("file:///root/.elymbot/runtime/outbound/"))
                        assertFalse(uri.contains(root.absolutePath))
                        val local = File(root, uri.removePrefix("file:///"))
                        assertTrue(local.isFile)
                        assertTrue(local.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
                        if (type == "file") assertEquals("notes.pdf", data.getValue("name").jsonPrimitive.content)
                    }
                }
                PlatformDeliveryResult.Delivered(index.toString())
            }
            assertEquals(PlatformDeliveryResult.Delivered("6"), result)
            assertEquals(listOf("text", "at", "image", "text", "record", "video", "file", "text"), seen)
            assertTrue(File(root, "root/.elymbot/runtime/outbound").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun rejectsForeignScopeRevocationAndOversizeWithoutSending() = runBlocking {
        withStaging { _, staging ->
            val reader = Reader()
            val foreign = image.copy(scope = route.copy(accountId = "9999"))
            val rejected = deliverQqParts(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Image(foreign))), reader, staging) { _, _, _ ->
                error("Unexpected send")
            }
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false), rejected)
            val partial = deliverQqParts(PlatformOutboundMessage(route, listOf(
                AgentMessageSegment.Text("first"), AgentMessageSegment.Image(image),
            )), reader, staging) { _, _, _ ->
                reader.allowed = false
                PlatformDeliveryResult.Delivered("1")
            }
            assertEquals(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.INVALID_TARGET), partial)
            reader.allowed = true
            val oversized = image.copy(sizeBytes = QqMediaKind.IMAGE.limit + 1)
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                deliverQqParts(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Image(oversized))), reader, staging) { _, _, _ ->
                    error("Unexpected send")
                })
            val tooManyImages = image.copy(sizeBytes = QqMediaKind.IMAGE.limit)
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                deliverQqParts(PlatformOutboundMessage(route, List(3) { AgentMessageSegment.Image(tooManyImages) }), reader, staging) { _, _, _ ->
                    error("Unexpected send")
                })
            val fullBudget = listOf(
                AgentMessageSegment.Audio(audio.copy(sizeBytes = QqMediaKind.AUDIO.limit)),
                AgentMessageSegment.File(image.copy(sizeBytes = QqMediaKind.FILE.limit)),
                AgentMessageSegment.Image(image.copy(sizeBytes = 12L * 1024 * 1024)),
                AgentMessageSegment.Image(image.copy(sizeBytes = 6L * 1024 * 1024)),
                AgentMessageSegment.Image(image.copy(sizeBytes = null)),
            )
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                deliverQqParts(PlatformOutboundMessage(route, fullBudget), reader, staging) { _, _, _ ->
                    error("Unexpected send")
                })
        }
    }

    @Test
    fun cleansAfterFailureUnknownCancellationAndUnboundedReader() = runBlocking {
        withStaging { root, staging ->
            val request = PlatformOutboundMessage(route, listOf(AgentMessageSegment.Image(image)))
            val reader = Reader()
            val failure = PlatformDeliveryResult.Failed(PlatformDeliveryFailure.MESSAGE_REJECTED, false)
            assertEquals(failure, deliverQqParts(request, reader, staging) { _, _, _ -> failure })
            val unknown = PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
            assertEquals(unknown, deliverQqParts(request, reader, staging) { _, _, _ -> unknown })
            try {
                deliverQqParts(request, reader, staging) { _, _, _ -> throw CancellationException("cancelled") }
                error("Cancellation expected")
            } catch (_: CancellationException) {
                // Cancellation must propagate after cleanup.
            }
            reader.bytes = ByteArray(QqMediaKind.IMAGE.limit.toInt() + 1)
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                deliverQqParts(request, reader, staging) { _, _, _ -> error("Unexpected send") })
            assertTrue(File(root, "root/.elymbot/runtime/outbound").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun streamsHttpBodiesWithLimits() {
        val body = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Type: image/png\r\n\r\n3\r\nabc\r\n0\r\n\r\n"
        val output = ByteArrayOutputStream()
        assertEquals(QqMediaDownloader.MediaHttpResponse.Streamed(3, "image/png"),
            QqMediaDownloader.parseHttpResponse(body.byteInputStream(), 3, output))
        assertEquals("abc", output.toString("UTF-8"))
        assertEquals(QqMediaDownloader.MediaHttpResponse.TooLarge,
            QqMediaDownloader.parseHttpResponse(body.byteInputStream(), 2, ByteArrayOutputStream()))
    }

    @Test
    fun cleansOnlyOldUnlockedStagesAndKeepsMediaTimeoutBounded() = runBlocking {
        withStaging { root, staging ->
            val dir = File(root, "root/.elymbot/runtime/outbound").apply { mkdirs() }
            val old = File(dir, "${UUID.randomUUID()}.png").apply { writeText("old") }
            val active = File(dir, "${UUID.randomUUID()}.png").apply { writeText("active") }
            val unrelated = File(dir, "other.png").apply { writeText("keep") }
            val past = FileTime.fromMillis(System.currentTimeMillis() - 120_000)
            listOf(old, active, unrelated).forEach { Files.setLastModifiedTime(it.toPath(), past) }
            FileChannel.open(active.toPath(), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { staging.cleanOrphans() }
            }
            assertFalse(old.exists())
            assertTrue(active.exists())
            assertTrue(unrelated.exists())
            assertEquals(16_000L, qqMediaActionTimeout(1))
            assertEquals(415_000L, qqMediaActionTimeout(QqMediaKind.VIDEO.limit))
        }
    }

    @Test
    fun stagesSupportedAudioMimeParametersAndRejectsUnknownFormats() = runBlocking {
        withStaging { root, staging ->
            val formats = mapOf("audio/mp4; codecs=mp4a" to "m4a", "audio/aac" to "aac",
                "audio/opus" to "ogg", "audio/flac" to "flac")
            formats.forEach { (mime, extension) ->
                val ref = audio.copy(mediaType = mime)
                val result = deliverQqParts(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Audio(ref))), Reader(), staging) { _, segments, _ ->
                    val uri = segments.single().getValue("data").jsonObject.getValue("file").jsonPrimitive.content
                    assertTrue(uri.endsWith(".$extension"))
                    assertTrue(File(root, uri.removePrefix("file:///")).isFile)
                    PlatformDeliveryResult.Delivered("1")
                }
                assertEquals(PlatformDeliveryResult.Delivered("1"), result)
            }
            val unknown = audio.copy(mediaType = "audio/unknown")
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, false),
                deliverQqParts(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Audio(unknown))), Reader(), staging) { _, _, _ ->
                    error("Unexpected send")
                })
        }
    }

    @Test
    fun detectsWildcardFormatsAndRechecksAfterCopy() = runBlocking {
        withStaging { root, staging ->
            val reader = Reader().apply {
                bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
            }
            val ref = image.copy(mediaType = "image/*", sizeBytes = null)
            val request = PlatformOutboundMessage(route, listOf(AgentMessageSegment.Image(ref)))
            val result = deliverQqParts(request, reader, staging) { _, segments, _ ->
                val uri = segments.single().getValue("data").jsonObject.getValue("file").jsonPrimitive.content
                assertTrue(uri.endsWith(".png"))
                assertTrue(File(root, uri.removePrefix("file:///")).readBytes().contentEquals(reader.bytes))
                PlatformDeliveryResult.Delivered("1")
            }
            assertEquals(PlatformDeliveryResult.Delivered("1"), result)
            reader.revokeAfterCopy = true
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false),
                deliverQqParts(request, reader, staging) { _, _, _ -> error("Unexpected send") })
            reader.allowed = true
            reader.revokeAfterCopy = false
            reader.result = PlatformMediaReadResult.Failed
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INTERNAL, false),
                deliverQqParts(request, reader, staging) { _, _, _ -> error("Unexpected send") })
            assertTrue(File(root, "root/.elymbot/runtime/outbound").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun rejectsLinkedStagingDirectoryWhenSupported() = runBlocking {
        withStaging { root, staging ->
            val outside = Files.createTempDirectory("qq-outside").toFile()
            try {
                val parent = File(root, "root/.elymbot/runtime").apply { mkdirs() }
                val link = File(parent, "outbound").toPath()
                val linked = runCatching { Files.createSymbolicLink(link, outside.toPath()) }.isSuccess
                if (linked) {
                    val result = deliverQqParts(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Image(image))), Reader(), staging) { _, _, _ ->
                        error("Unexpected send")
                    }
                    assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INTERNAL, false), result)
                    assertTrue(outside.listFiles().orEmpty().isEmpty())
                    Files.deleteIfExists(link)
                }
            } finally {
                outside.deleteRecursively()
            }
        }
    }

    @Test
    fun inboundReferencesStayInTheirOriginAndHideLocations() = runBlocking {
        val payload = """{"post_type":"message","message_type":"group","self_id":1000,"user_id":3000,"group_id":2000,"message_id":4000,"message":[{"type":"text","data":{"text":"a"}},{"type":"image","data":{"file":"/root/private","url":"https://example.invalid/?token=secret","name":"/root/private"}},{"type":"unknown","data":{"secret":"value"}},{"type":"text","data":{"text":"b"}}]}"""
        val event = (OneBotMessageParser().parse(payload) as OneBotPayloadParseResult.Message).event
        val resource = (event.message.segments[1] as AgentMessageSegment.Image).resource
        assertEquals(event.message.origin, resource.scope)
        assertEquals(null, resource.displayName)
        assertFalse(resource.resourceId.contains("secret"))
        assertTrue(event.message.segments[2] is AgentMessageSegment.Unknown)
        val registry = QqMediaSourceRegistry()
        try {
            registry.withAcceptedEventSources(event) {
                assertTrue(registry.find(resource.resourceId, event.message.origin) != null)
                assertEquals(null, registry.find(resource.resourceId, event.message.origin.copy(actorId = "9999")))
                PlatformInboundResult.Accepted
            }
            assertTrue(registry.find(resource.resourceId, event.message.origin) != null)
            assertEquals(null, registry.find(resource.resourceId, event.message.origin.copy(accountId = "9999")))
        } finally {
            registry.clear()
        }
    }
}
