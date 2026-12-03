package com.elymbot.android.plugins.qq

import java.io.BufferedReader
import java.io.BufferedInputStream
import java.io.InputStreamReader
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOneBotReverseWebSocketServerTest {
    @Test
    fun requiresExactBearerTokenBeforeWebSocketUpgrade() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = QqOneBotReverseWebSocketServer(
            onEvent = {},
            onConnectionChanged = {},
            token = TEST_TOKEN,
            port = port,
        )
        try {
            server.start(scope)

            assertTrue(request(port, authorization = null).startsWith("HTTP/1.1 401"))
            assertTrue(request(port, authorization = "Bearer wrong-token").startsWith("HTTP/1.1 401"))
            assertTrue(request(port, authorization = "Bearer $TEST_TOKEN").startsWith("HTTP/1.1 101"))
        } finally {
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun eventHandlerCanAwaitActionEchoWhileReaderKeepsOrderingInboundEvents() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val firstEventStarted = CompletableDeferred<Unit>()
        val firstActionResult = CompletableDeferred<QqOneBotActionResult>()
        val finishFirstEvent = CompletableDeferred<Unit>()
        val received = CopyOnWriteArrayList<String>()
        lateinit var server: QqOneBotReverseWebSocketServer
        server = QqOneBotReverseWebSocketServer(
            onEvent = { payload ->
                received += payload
                if (payload == FIRST_EVENT) {
                    firstEventStarted.complete(Unit)
                    firstActionResult.complete(server.sendAction("test_action", buildJsonObject {}))
                    finishFirstEvent.await()
                }
            },
            onConnectionChanged = {},
            token = TEST_TOKEN,
            port = port,
        )
        var client: TestWebSocketClient? = null
        try {
            server.start(scope)
            client = TestWebSocketClient.connect(port)
            client.sendText(FIRST_EVENT)
            withTimeout(TEST_WAIT_MILLIS) { firstEventStarted.await() }

            val action = Json.parseToJsonElement(withTimeout(TEST_WAIT_MILLIS) { client.readServerText() }).jsonObject
            val echo = action["echo"]?.jsonPrimitive?.contentOrNull ?: error("Missing action echo")
            client.sendText("""{"status":"ok","retcode":0,"data":{"message_id":9},"echo":"$echo"}""")
            assertTrue(withTimeout(TEST_WAIT_MILLIS) { firstActionResult.await() } is QqOneBotActionResult.Response)

            client.sendText(SECOND_EVENT)
            delay(50)
            assertEquals(listOf(FIRST_EVENT), received.toList())
            finishFirstEvent.complete(Unit)
            withTimeout(TEST_WAIT_MILLIS) {
                while (received.size < 2) delay(5)
            }
            assertEquals(listOf(FIRST_EVENT, SECOND_EVENT), received.toList())
        } finally {
            finishFirstEvent.complete(Unit)
            client?.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun overflowingEventQueueClosesConnectionAndUnblocksPendingAction() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val actionResult = CompletableDeferred<QqOneBotActionResult>()
        lateinit var server: QqOneBotReverseWebSocketServer
        server = QqOneBotReverseWebSocketServer(
            onEvent = { payload ->
                if (payload == FIRST_EVENT) {
                    actionResult.complete(server.sendAction("test_action", buildJsonObject {}))
                }
            },
            onConnectionChanged = {},
            token = TEST_TOKEN,
            port = port,
            eventQueueCapacity = 1,
        )
        var client: TestWebSocketClient? = null
        try {
            server.start(scope)
            client = TestWebSocketClient.connect(port)
            client.sendText(FIRST_EVENT)
            client.readServerText()
            client.sendText(SECOND_EVENT)
            client.sendText(THIRD_EVENT)

            assertEquals(QqOneBotActionResult.Unknown, withTimeout(TEST_WAIT_MILLIS) { actionResult.await() })
            withTimeout(TEST_WAIT_MILLIS) {
                while (server.isConnected) delay(5)
            }
            assertFalse(server.isConnected)
        } finally {
            client?.close()
            server.close()
            scope.cancel()
        }
    }

    private fun request(port: Int, authorization: String?): String = Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = SOCKET_TIMEOUT_MILLIS
        val request = buildString {
            append("GET /ws HTTP/1.1\r\n")
            append("Host: 127.0.0.1:$port\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n")
            authorization?.let { append("Authorization: $it\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.US_ASCII))
            flush()
        }
        BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)).use { it.readLine().orEmpty() }
    }

    private companion object {
        const val TEST_TOKEN = "synthetic-test-token-1234567890"
        const val SOCKET_TIMEOUT_MILLIS = 2_000
        const val TEST_WAIT_MILLIS = 2_000L
        const val FIRST_EVENT = """{"event":"first"}"""
        const val SECOND_EVENT = """{"event":"second"}"""
        const val THIRD_EVENT = """{"event":"third"}"""
    }

    private class TestWebSocketClient private constructor(
        private val socket: Socket,
        private val input: BufferedInputStream,
    ) : AutoCloseable {
        fun sendText(text: String) {
            val payload = text.toByteArray(Charsets.UTF_8)
            val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)
            val output = socket.getOutputStream()
            output.write(0x81)
            when {
                payload.size < 126 -> output.write(0x80 or payload.size)
                payload.size <= 0xffff -> {
                    output.write(0x80 or 126)
                    output.write(payload.size ushr 8)
                    output.write(payload.size)
                }
                else -> throw IllegalArgumentException("Test frame is too large")
            }
            output.write(mask)
            payload.indices.forEach { index -> output.write(payload[index].toInt() xor mask[index % mask.size].toInt()) }
            output.flush()
        }

        fun readServerText(): String {
            val first = input.read().takeIf { it >= 0 } ?: throw EOFException("WebSocket closed before response")
            val second = input.read().takeIf { it >= 0 } ?: throw EOFException("WebSocket response ended early")
            assertEquals(0x81, first and 0xff)
            assertEquals(0, second and 0x80)
            var length = second and 0x7f
            if (length == 126) length = (requiredByte() shl 8) or requiredByte()
            if (length == 127) throw IllegalArgumentException("Test server frame is too large")
            val payload = ByteArray(length)
            var offset = 0
            while (offset < payload.size) {
                val count = input.read(payload, offset, payload.size - offset)
                if (count < 0) throw EOFException("WebSocket response ended early")
                offset += count
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun requiredByte(): Int = input.read().takeIf { it >= 0 }
            ?: throw EOFException("WebSocket response ended early")

        override fun close() {
            socket.close()
        }

        companion object {
            fun connect(port: Int): TestWebSocketClient {
                val socket = Socket("127.0.0.1", port).apply { soTimeout = SOCKET_TIMEOUT_MILLIS }
                val input = BufferedInputStream(socket.getInputStream())
                val request = "GET /ws HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                    "Authorization: Bearer $TEST_TOKEN\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val response = ByteArrayOutputStream()
                while (!response.toString(Charsets.US_ASCII.name()).endsWith("\r\n\r\n")) {
                    val next = input.read()
                    if (next < 0) throw EOFException("WebSocket handshake ended early")
                    response.write(next)
                    if (response.size() > 16 * 1024) throw IllegalStateException("WebSocket handshake too large")
                }
                assertTrue(response.toString(Charsets.US_ASCII.name()).startsWith("HTTP/1.1 101"))
                return TestWebSocketClient(socket, input)
            }
        }
    }
}
