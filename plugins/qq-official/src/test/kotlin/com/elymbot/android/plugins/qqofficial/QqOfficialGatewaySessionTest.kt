package com.elymbot.android.plugins.qqofficial

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialGatewaySessionTest {
    @Test
    fun helloIdentifyReadyAndHeartbeatAckCompletesOnlineGate() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            val identify = requireNotNull(readClientFrame(input))
            val identifyJson = Json.parseToJsonElement(identify.payload).jsonObject
            assertEquals(2L, identifyJson["op"]?.jsonPrimitive?.content?.toLong())
            val data = identifyJson["d"]!!.jsonObject
            assertEquals("QQBot synthetic-token", data["token"]?.jsonPrimitive?.content)
            assertEquals(1L shl 25, data["intents"]?.jsonPrimitive?.content?.toLong())
            assertEquals("[0,1]", data["shard"].toString())

            sendText(
                output,
                """{"op":0,"s":1,"t":"READY","d":{"session_id":"session!unit","user":{"id":"bot-user!unit","bot":true}}}""",
            )
            val heartbeat = requireNotNull(readClientFrame(input))
            assertEquals(1, heartbeat.opcode)
            val heartbeatJson = Json.parseToJsonElement(heartbeat.payload).jsonObject
            assertEquals(1L, heartbeatJson["op"]?.jsonPrimitive?.content?.toLong())
            assertEquals(1L, heartbeatJson["d"]?.jsonPrimitive?.content?.toLong())
            sendText(output, """{"op":11,"d":null}""")
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        val readyValues = mutableListOf<QqOfficialGatewayReady>()
        val stages = mutableListOf<QqOfficialLoginFailureStage>()
        try {
            val stoppedAtReady = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", null),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = "prior-session!unit",
                    priorSequence = 0,
                    onSequence = { _, _ -> },
                    onReady = { ready ->
                        readyValues += ready
                        throw StopAtReadyException
                    },
                    onEvent = { error("No event expected in handshake fixture") },
                    onStage = { stages += it },
                )
            }.exceptionOrNull()
            server.await()
            assertTrue(stoppedAtReady === StopAtReadyException)
            assertEquals(listOf(QqOfficialGatewayReady("session!unit", 1, false)), readyValues)
            assertEquals(
                listOf(
                    QqOfficialLoginFailureStage.WSS_CONNECTION,
                    QqOfficialLoginFailureStage.READY_IDENTITY,
                    QqOfficialLoginFailureStage.HEARTBEAT_ACK,
                ),
                stages,
            )
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun resumeRequiresCurrentTokenBotProofAndCompletesHeartbeatGate() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            val resume = requireNotNull(readClientFrame(input))
            val resumeJson = Json.parseToJsonElement(resume.payload).jsonObject
            assertEquals(6L, resumeJson["op"]?.jsonPrimitive?.content?.toLong())
            val data = resumeJson["d"]!!.jsonObject
            assertEquals("QQBot synthetic-token", data["token"]?.jsonPrimitive?.content)
            assertEquals("prior-session!unit", data["session_id"]?.jsonPrimitive?.content)
            assertEquals(4L, data["seq"]?.jsonPrimitive?.content?.toLong())
            sendText(output, """{"op":0,"s":5,"t":"RESUMED","d":""}""")
            val heartbeat = requireNotNull(readClientFrame(input))
            val heartbeatJson = Json.parseToJsonElement(heartbeat.payload).jsonObject
            assertEquals(1L, heartbeatJson["op"]?.jsonPrimitive?.content?.toLong())
            assertEquals(5L, heartbeatJson["d"]?.jsonPrimitive?.content?.toLong())
            sendText(output, """{"op":11,"d":null}""")
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        val readyValues = mutableListOf<QqOfficialGatewayReady>()
        val stages = mutableListOf<QqOfficialLoginFailureStage>()
        try {
            val stoppedAtReady = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = "prior-session!unit",
                    priorSequence = 4,
                    onSequence = { _, _ -> },
                    onReady = { ready ->
                        readyValues += ready
                        throw StopAtReadyException
                    },
                    onEvent = { error("No event expected in resume fixture") },
                    onStage = { stages += it },
                )
            }.exceptionOrNull()
            server.await()
            assertTrue(stoppedAtReady === StopAtReadyException)
            assertEquals(listOf(QqOfficialGatewayReady("prior-session!unit", 5, true)), readyValues)
            assertEquals(
                listOf(
                    QqOfficialLoginFailureStage.WSS_CONNECTION,
                    QqOfficialLoginFailureStage.RESUME_CONFIRMATION,
                    QqOfficialLoginFailureStage.HEARTBEAT_ACK,
                ),
                stages,
            )
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun resumeRejectsNonEmptyResumedDataBeforeHeartbeat() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            requireNotNull(readClientFrame(input))
            sendText(output, """{"op":0,"s":5,"t":"RESUMED","d":{}}""")
            val frames = mutableListOf<ClientFrame>()
            while (true) {
                val frame = readClientFrame(input) ?: break
                frames += frame
                if (frame.opcode == 8) {
                    sendClose(output)
                    break
                }
            }
            assertFalse(frames.any { it.opcode == 1 })
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        try {
            val failure = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = "prior-session!unit",
                    priorSequence = 4,
                    onSequence = { _, _ -> },
                    onReady = { error("Malformed RESUMED must not publish online") },
                    onEvent = { error("No event expected for malformed RESUMED") },
                )
            }.exceptionOrNull()
            server.await()
            val gatewayFailure = failure as? QqOfficialGatewayFailure ?: error("Expected gateway failure")
            assertEquals(QqOfficialGatewayFailureKind.PROTOCOL, gatewayFailure.kind)
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun readyIdentityConflictStopsBeforeHeartbeatAndOnlineCallback() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            val identify = requireNotNull(readClientFrame(input))
            assertTrue(identify.payload.contains("synthetic-token"))
            sendText(
                output,
                """{"op":0,"s":1,"t":"READY","d":{"session_id":"session!unit","user":{"id":"other-user","bot":true}}}""",
            )
            val frames = mutableListOf<ClientFrame>()
            while (true) {
                val frame = readClientFrame(input) ?: break
                frames += frame
                if (frame.opcode == 8) {
                    sendClose(output)
                    break
                }
            }
            assertFalse(frames.any { it.opcode == 1 })
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        var readyCalled = false
        try {
            val failure = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = null,
                    priorSequence = null,
                    onSequence = { _, _ -> },
                    onReady = { readyCalled = true },
                    onEvent = { error("No event expected in conflict fixture") },
                )
            }.exceptionOrNull()
            server.await()
            assertTrue(failure is QqOfficialGatewayFailure)
            assertEquals(QqOfficialGatewayFailureKind.AUTHENTICATION, (failure as QqOfficialGatewayFailure).kind)
            assertFalse(readyCalled)
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun invalidSessionFalseIsClassifiedForCredentialRefreshOrchestration() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            requireNotNull(readClientFrame(input))
            sendText(output, """{"op":9,"d":false}""")
            while (true) {
                val frame = readClientFrame(input) ?: break
                if (frame.opcode == 8) {
                    sendClose(output)
                    break
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        var readyCalled = false
        try {
            val failure = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = null,
                    priorSequence = null,
                    onSequence = { _, _ -> },
                    onReady = { readyCalled = true },
                    onEvent = { error("No event expected for invalid session") },
                )
            }.exceptionOrNull()
            server.await()
            val gatewayFailure = failure as? QqOfficialGatewayFailure ?: error("Expected gateway failure")
            assertEquals(QqOfficialGatewayFailureKind.AUTHENTICATION, gatewayFailure.kind)
            assertTrue(gatewayFailure.retryable)
            assertFalse(readyCalled)
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun invalidSessionStringFalseIsRejectedAsMalformedProtocol() = runBlocking {
        val server = LocalGatewayServer { input, output ->
            sendText(output, """{"op":10,"d":{"heartbeat_interval":1000}}""")
            requireNotNull(readClientFrame(input))
            sendText(output, """{"op":9,"d":"false"}""")
            while (true) {
                val frame = readClientFrame(input) ?: break
                if (frame.opcode == 8) {
                    sendClose(output)
                    break
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        try {
            val failure = runCatching {
                QqOfficialGatewaySession(
                    appId = "app!unit",
                    verifiedBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true),
                    client = client,
                ).run(
                    gateway = server.gateway,
                    token = "synthetic-token",
                    priorSessionId = null,
                    priorSequence = null,
                    onSequence = { _, _ -> },
                    onReady = { error("Malformed INVALID SESSION must not publish READY") },
                    onEvent = { error("No event expected for malformed invalid session") },
                )
            }.exceptionOrNull()
            server.await()
            val gatewayFailure = failure as? QqOfficialGatewayFailure ?: error("Expected gateway failure")
            assertEquals(QqOfficialGatewayFailureKind.PROTOCOL, gatewayFailure.kind)
            assertFalse(gatewayFailure.retryable)
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private class LocalGatewayServer(
        private val exchange: (BufferedInputStream, BufferedOutputStream) -> Unit,
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor()
        private var clientSocket: Socket? = null
        private var task: java.util.concurrent.Future<*>? = null
        val gateway = QqOfficialGateway(
            url = "http://127.0.0.1:${listener.localPort}/websocket".toHttpUrl(),
            shards = 1,
            remainingSessions = 1,
        )
        fun start() {
            check(task == null)
            task = executor.submit {
                listener.accept().use { socket ->
                    clientSocket = socket
                    socket.soTimeout = 5_000
                    val input = BufferedInputStream(socket.getInputStream())
                    val output = BufferedOutputStream(socket.getOutputStream())
                    acceptWebSocket(input, output)
                    exchange(input, output)
                }
            }
        }

        fun await() {
            requireNotNull(task).get(6, TimeUnit.SECONDS)
        }

        override fun close() {
            runCatching { clientSocket?.close() }
            runCatching { listener.close() }
            executor.shutdownNow()
            executor.awaitTermination(1, TimeUnit.SECONDS)
        }
    }

    private data class ClientFrame(val opcode: Int, val payload: String)

    private companion object {
        const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun acceptWebSocket(input: BufferedInputStream, output: BufferedOutputStream) {
            val headers = ByteArrayOutputStream()
            var end = 0
            while (end != 0x0d0a0d0a) {
                val value = input.read()
                check(value >= 0) { "Client closed before WebSocket upgrade" }
                headers.write(value)
                end = (end shl 8) or value
            }
            val request = headers.toString(Charsets.ISO_8859_1.name())
            val key = request.lineSequence().mapNotNull { line ->
                val separator = line.indexOf(':')
                if (separator >= 0 && line.substring(0, separator).trim().equals("Sec-WebSocket-Key", ignoreCase = true)) {
                    line.substring(separator + 1).trim()
                } else null
            }.firstOrNull() ?: error("Missing WebSocket key")
            val accept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1").digest((key + WEBSOCKET_GUID).toByteArray(Charsets.ISO_8859_1)),
            )
            output.write(
                ("HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
            )
            output.flush()
        }

        fun readClientFrame(input: BufferedInputStream): ClientFrame? {
            val first = input.read()
            if (first < 0) return null
            val second = input.read()
            if (second < 0) return null
            val opcode = first and 0x0f
            val masked = second and 0x80 != 0
            var length = (second and 0x7f).toLong()
            if (length == 126L) {
                length = ((input.read().toLong() and 0xff) shl 8) or (input.read().toLong() and 0xff)
            } else if (length == 127L) {
                length = 0
                repeat(8) { length = (length shl 8) or (input.read().toLong() and 0xff) }
            }
            require(length in 0..1_048_576)
            val mask = readExactly(input, if (masked) 4 else 0)
            val payload = readExactly(input, length.toInt())
            if (masked) payload.indices.forEach { payload[it] = (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
            return ClientFrame(opcode, payload.toString(Charsets.UTF_8))
        }

        private fun readExactly(input: BufferedInputStream, count: Int): ByteArray {
            val result = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(result, offset, count - offset)
                if (read < 0) throw java.io.EOFException("WebSocket frame ended early")
                offset += read
            }
            return result
        }

        fun sendText(output: BufferedOutputStream, content: String) {
            val payload = content.toByteArray(Charsets.UTF_8)
            require(payload.size < 126)
            output.write(0x81)
            output.write(payload.size)
            output.write(payload)
            output.flush()
        }

        private fun sendClose(output: BufferedOutputStream) {
            output.write(0x88)
            output.write(2)
            output.write(byteArrayOf(0x03, 0xe8.toByte()))
            output.flush()
        }
    }

    private object StopAtReadyException : RuntimeException()
}
