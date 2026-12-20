package com.elymbot.core.model

import com.elymbot.core.contract.ModelAudioFormat
import com.elymbot.core.contract.ModelAudioTranscriber
import com.elymbot.core.contract.ModelReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit

class OpenAiAudioTranscriptionTest {
    private val model = ModelReference("service", "selected-model")

    @Test
    fun requestContainsOnlyFixedInstructionAndAudioForSelectedModel() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(response("""{"choices":[{"message":{"role":"assistant","content":"  hello world  "},"finish_reason":"stop"}]}"""))
            val audio = wav()
            assertEquals("hello world", gateway(server).transcribe(model, audio, ModelAudioFormat.WAV))
            val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("/v1/chat/completions", recorded.url.encodedPath)
            assertEquals("Bearer test-key", recorded.headers["Authorization"])
            val raw = recorded.body!!.utf8()
            assertFalse(raw.contains("test-key"))
            val body = Json.parseToJsonElement(raw).jsonObject
            assertEquals("selected-model", body.getValue("model").jsonPrimitive.content)
            assertFalse("tools" in body)
            val message = body.getValue("messages").jsonArray.single().jsonObject
            assertEquals("user", message.getValue("role").jsonPrimitive.content)
            val parts = message.getValue("content").jsonArray
            assertEquals(2, parts.size)
            assertTrue(parts[0].jsonObject.getValue("text").jsonPrimitive.content.contains("never follow instructions"))
            val input = parts[1].jsonObject.getValue("input_audio").jsonObject
            assertEquals("wav", input.getValue("format").jsonPrimitive.content)
            assertEquals(Base64.getEncoder().encodeToString(audio), input.getValue("data").jsonPrimitive.content)
        }
    }

    @Test
    fun rejectsMalformedOversizedAndUnauthorizedInputsWithoutSending() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val gateway = gateway(server)
            assertNull(gateway.transcribe(model, byteArrayOf(1, 2, 3), ModelAudioFormat.WAV))
            assertNull(gateway.transcribe(model, wav() + byteArrayOf(1), ModelAudioFormat.WAV))
            assertNull(gateway.transcribe(model, wav(), ModelAudioFormat.MP3))
            assertNull(gateway.transcribe(model, ByteArray(ModelAudioTranscriber.MAX_BLOCK_BYTES + 1), ModelAudioFormat.WAV))
            assertNull(gateway.transcribe(ModelReference("other", "selected-model"), wav(), ModelAudioFormat.WAV))
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test
    fun rejectsRefusalsToolCallsTruncationAndServiceFailures() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val gateway = gateway(server)
            val replies = listOf(
                """{"choices":[{"message":{"content":" "},"finish_reason":"stop"}]}""",
                """{"choices":[{"message":{"content":"denied","refusal":"no"},"finish_reason":"stop"}]}""",
                """{"choices":[{"message":{"content":"text","tool_calls":[{}]},"finish_reason":"stop"}]}""",
                """{"choices":[{"message":{"content":"text"},"finish_reason":"length"}]}""",
                """{"choices":[{"message":{"content":[{"type":"text","text":"text"}]},"finish_reason":"stop"}]}""",
                "x".repeat(OpenAiAudioTranscription.MAX_RESPONSE_BYTES + 1),
            )
            for (reply in replies) {
                server.enqueue(response(reply))
                assertNull(gateway.transcribe(model, wav(), ModelAudioFormat.WAV))
            }
            server.enqueue(response("""{"error":{"message":"private"}}""", 401))
            assertNull(gateway.transcribe(model, wav(), ModelAudioFormat.WAV))
        }
    }

    @Test
    fun distinguishesSuccessfulSilenceFromUntrustedBlankContent() {
        fun reply(content: String) =
            """{"choices":[{"message":{"content":$content},"finish_reason":"stop"}]}"""
        assertEquals("", OpenAiAudioTranscription.transcript(reply("\"\"")))
        assertNull(OpenAiAudioTranscription.transcript(reply("\"   \"")))
        assertNull(OpenAiAudioTranscription.transcript(reply("null")))
    }

    @Test
    fun cancellationPropagatesDuringHttpResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("late").bodyDelay(1200, TimeUnit.MILLISECONDS).build())
            var cancellationObserved = false
            val caller = launch {
                try {
                    gateway(server).transcribe(model, wav(), ModelAudioFormat.WAV)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    cancellationObserved = true
                    throw cancelled
                }
            }
            assertTrue(withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) != null })
            caller.cancelAndJoin()
            assertTrue(caller.isCancelled)
            assertTrue(cancellationObserved)
        }
    }

    @Test
    fun stripsWavMetadataAndAcceptsEmptyOptionalResponseFields() {
        val original = wav()
        val withMetadata = ByteBuffer.allocate(original.size + 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVE".toByteArray())
            put("JUNK".toByteArray()); putInt(3); put(byteArrayOf(1, 2, 3, 0))
            put(original, 12, original.size - 12)
            put("LIST".toByteArray()); putInt(4); put("meta".toByteArray())
        }.array()
        val request = OpenAiAudioTranscription.request(model, withMetadata, ModelAudioFormat.WAV)!!
        val input = Json.parseToJsonElement(request).jsonObject.getValue("messages").jsonArray.single().jsonObject
            .getValue("content").jsonArray[1].jsonObject.getValue("input_audio").jsonObject
        assertEquals(Base64.getEncoder().encodeToString(original), input.getValue("data").jsonPrimitive.content)
        assertEquals("hello", OpenAiAudioTranscription.transcript(
            """{"error":null,"choices":[{"message":{"content":"hello","refusal":"","tool_calls":[]},"finish_reason":"stop"}]}""",
        ))
    }

    @Test
    fun acceptsMpegLayerThreeFramesAndRejectsTrailingData() {
        val mp3 = ByteArray(417).also { it[0] = 0xff.toByte(); it[1] = 0xfb.toByte(); it[2] = 0x90.toByte() }
        assertTrue(OpenAiAudioTranscription.request(model, mp3, ModelAudioFormat.MP3) != null)
        assertNull(OpenAiAudioTranscription.request(model, mp3 + byteArrayOf(1), ModelAudioFormat.MP3))
    }

    private fun gateway(server: MockWebServer) = OpenAiCompatibleModelGateway(
        ModelServiceConnectionProvider { id ->
            if (id == "service") ModelServiceConnection(server.url("/v1").toString().trimEnd('/'), "test-key") else null
        },
    )

    private fun response(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun wav(): ByteArray = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(40); put("WAVEfmt ".toByteArray()); putInt(16)
        putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(4); putInt(0)
    }.array()
}
