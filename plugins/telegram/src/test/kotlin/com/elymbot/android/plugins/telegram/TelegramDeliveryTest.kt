package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TelegramDeliveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val installation = ToolInstallationIdentity("telegram", "test")
    private val token = "12345:abcdefghijklmnopqrstuvwxyz"
    private class Cipher : TelegramSecretCipher {
        override fun encrypt(plain: ByteArray) = plain.copyOf()
        override fun decrypt(encrypted: ByteArray) = encrypted.copyOf()
        override fun deleteKey() {}
    }
    private class Api : TelegramApi {
        val sends = AtomicInteger()
        private var emitted = false
        override suspend fun call(token: String, method: String, body: JsonObject, file: File?, field: String?): JsonElement = when (method) {
            "getMe" -> buildJsonObject { put("id", 12345); put("is_bot", true); put("first_name", "Bot"); put("username", "ExampleBot") }
            "getWebhookInfo" -> buildJsonObject { put("url", "") }
            "getUpdates" -> {
                if (emitted) awaitCancellation()
                emitted = true
                val now = System.currentTimeMillis() / 1000
                Json.parseToJsonElement("""[
                  {"update_id":1,"message":{"message_id":11,"message_thread_id":9,"date":$now,"chat":{"id":-10042,"type":"supergroup","title":"Group"},"from":{"id":42,"is_bot":false,"first_name":"User"},"text":"hello"}},
                  {"update_id":2,"channel_post":{"message_id":12,"date":$now,"chat":{"id":-10077,"type":"channel","title":"Channel"},"text":"post"}},
                  {"update_id":3,"message":{"message_id":13,"date":$now,"chat":{"id":42,"type":"private"},"from":{"id":42,"is_bot":false,"first_name":"User"},"text":"hello"}}
                ]""")
            }
            "sendMessage", "sendPhoto" -> {
                sends.incrementAndGet()
                // An unexpected destination must never be treated as delivery success.
                buildJsonObject { put("message_id", 99); put("chat", buildJsonObject { put("id", -10099) }) }
            }
            else -> error("Unexpected API call")
        }
        override suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long = error("unused")
    }
    private val runtime = object : PlatformRuntimeHost {
        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess = error("unused")
    }
    private suspend fun fixture(): Triple<TelegramPlatformHandle, Api, List<AgentMessage>> {
        val api = Api()
        val handle = TelegramPlatformHandle(PluginHostContext(installation, folder.root), api, Cipher())
        assertEquals(PluginConfigurationResult.Saved, handle.updateConfiguration("token", token))
        val received = mutableListOf<AgentMessage>()
        val ready = CompletableDeferred<Unit>()
        handle.start(runtime, PlatformInboundSink { envelope ->
            synchronized(received) {
                received.add(envelope.message)
                if (received.size == 3) ready.complete(Unit)
            }
            PlatformInboundResult.Accepted
        })
        withTimeout(10_000) { ready.await() }
        return Triple(handle, api, synchronized(received) { received.toList() })
    }

    @Test fun rejectsChannelCrossAccountAndCrossTopicWithoutNetwork() = runBlocking {
        val (handle, api, messages) = fixture()
        try {
            val group = messages.first().target!!
            val channel = messages[1].target!!
            val text = listOf(AgentMessageSegment.Text("reply"))
            val attempts = listOf(
                handle.send(PlatformOutboundMessage(channel, text)),
                handle.sendWithContext(PlatformOutboundMessage(group.copy(accountId = "99999"), text), "11"),
                handle.sendWithContext(PlatformOutboundMessage(group.copy(conversationId = "-10043"), text), "11"),
                handle.sendWithContext(PlatformOutboundMessage(group.copy(threadId = "10"), text), "11"),
                handle.send(PlatformOutboundMessage(group, listOf(AgentMessageSegment.Mention("42")))),
            )
            assertTrue(attempts.all { it is PlatformDeliveryResult.Failed })
            val tool = handle.toolSources.first { it.definition.id == "telegram_send" }
            val context = ToolExecutionContext("session", 1, "attempt", 1, ToolScope.MAIN_SESSION, installationIdentity = installation)
            val result = tool.execute(ModelToolCall("call", "telegram_send", """{"target":{"channelId":"telegram","accountId":"12345","conversationId":"-10077","scene":"CHANNEL"},"text":"test"}"""), context) {}
            assertEquals(ToolResultStatus.FAILED, result.status)
            assertEquals(0, api.sends.get())
        } finally { handle.stop(); handle.close() }
    }

    @Test fun mismatchedTextAndMediaReceiptsRemainUnknownWithoutRetry() = runBlocking {
        val (handle, api, messages) = fixture()
        try {
            val target = messages.first().target!!
            val text = handle.sendWithContext(PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("reply"))), "11")
            assertTrue(text is PlatformDeliveryResult.Unknown)
            val resource = MediaResourceReference("test", "image/png", "sample.png", 1, target)
            val reader = object : PlatformOutboundMediaReader {
                override suspend fun isAuthorized(reference: MediaResourceReference) = reference == resource
                override suspend fun copyMedia(reference: MediaResourceReference, output: OutputStream, maxBytes: Long): PlatformMediaReadResult {
                    output.write(1)
                    return PlatformMediaReadResult.Copied("image/png", 1, "sample.png")
                }
            }
            val media = handle.sendMedia(PlatformOutboundMessage(target, listOf(AgentMessageSegment.Image(resource))), "11", reader)
            assertTrue(media is PlatformDeliveryResult.Unknown)
            assertEquals(2, api.sends.get())
        } finally { handle.stop(); handle.close() }
    }
}
