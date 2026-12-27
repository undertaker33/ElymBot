package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.PlatformMessageAuthorship
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal enum class QqOfficialGatewayFailureKind {
    NETWORK,
    TIMEOUT,
    PROTOCOL,
    AUTHENTICATION,
    RATE_LIMITED,
    FATAL_CLOSE,
}

internal class QqOfficialGatewayFailure(
    val kind: QqOfficialGatewayFailureKind,
    val closeCode: Int? = null,
    val retryable: Boolean = true,
) : IOException()

internal data class QqOfficialGatewayReady(
    val sessionId: String,
    val sequence: Long,
    val resumed: Boolean,
)

internal data class QqOfficialGatewayEvent(
    val type: String,
    val data: JsonObject,
    val sequence: Long,
)

internal object QqOfficialGatewayChecks {
    fun sameVerifiedBotUser(previousUserId: String, current: QqOfficialBotIdentity): Boolean =
        previousUserId == current.userId

    fun readyIdentityMatches(appId: String, verifiedBot: QqOfficialBotIdentity, user: JsonObject): Boolean {
        if (verifiedBot.appId != appId || verifiedBot.botFlag == false) return false
        val id = user.string("id")?.takeIf(::validOpaqueId) ?: return false
        if (id != verifiedBot.userId) return false
        val botElement = user["bot"] ?: return verifiedBot.botFlag == true
        val primitive = botElement as? JsonPrimitive ?: return false
        if (primitive.isString) return false
        val bot = primitive.booleanOrNull ?: return false
        return bot
    }
}

/** Minimal Gateway client for the two currently supported event types. */
internal class QqOfficialGatewaySession(
    private val appId: String,
    private val verifiedBot: QqOfficialBotIdentity,
    private val client: OkHttpClient = websocketClient(),
    private val nowNanos: () -> Long = System::nanoTime,
) {
    suspend fun run(
        gateway: QqOfficialGateway,
        token: String,
        priorSessionId: String?,
        priorSequence: Long?,
        onSequence: suspend (String?, Long?) -> Unit,
        onReady: suspend (QqOfficialGatewayReady) -> Unit,
        onEvent: suspend (QqOfficialGatewayEvent) -> Unit,
        onStage: (QqOfficialLoginFailureStage) -> Unit = {},
    ): Nothing {
        require(verifiedBot.appId == appId && validOpaqueId(verifiedBot.userId))
        require(token.isNotBlank() && token.length <= 16_384)
        var connection: GatewayConnection? = null
        try {
            onStage(QqOfficialLoginFailureStage.WSS_CONNECTION)
            val activeConnection = openConnection(gateway.url.toString())
            connection = activeConnection
            val hello = activeConnection.receive(HELLO_TIMEOUT_MILLIS)
            if (hello.op != OP_HELLO) throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = true)
            val intervalMillis = hello.data?.long("heartbeat_interval")
                ?.takeIf { it in MIN_HEARTBEAT_INTERVAL_MILLIS..MAX_HEARTBEAT_INTERVAL_MILLIS }
                ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
            val useResume = verifiedBot.botFlag == true && priorSessionId != null &&
                validOpaqueId(priorSessionId) && priorSequence != null && priorSequence >= 0
            onStage(
                if (useResume) QqOfficialLoginFailureStage.RESUME_CONFIRMATION
                else QqOfficialLoginFailureStage.READY_IDENTITY,
            )
            if (useResume) activeConnection.send(resume(token, priorSessionId!!, priorSequence!!))
            else activeConnection.send(identify(token))

            var sessionId: String? = priorSessionId.takeIf { useResume }
            var sequence = priorSequence.takeIf { useResume }
            var readyUserAccepted = false
            var ready = false
            var resumed = useResume
            var heartbeatPending = false
            var heartbeatDeadlineNanos = 0L
            var readyDeadlineNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(READY_TIMEOUT_MILLIS)
            var nextHeartbeatNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
            var firstHeartbeatSent = false
            var firstHeartbeatAcknowledged = false
            val queuedDispatches = ArrayList<QqOfficialGatewayEvent>(MAX_PRE_READY_EVENTS)

            suspend fun sendHeartbeat(): Unit {
                if (heartbeatPending) {
                    throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.TIMEOUT)
                }
                onStage(QqOfficialLoginFailureStage.HEARTBEAT_ACK)
                activeConnection.send(heartbeat(sequence))
                heartbeatPending = true
                heartbeatDeadlineNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
                if (!firstHeartbeatSent) firstHeartbeatSent = true
            }

            while (true) {
                val now = nowNanos()
                if (heartbeatPending && now >= heartbeatDeadlineNanos) {
                    throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.TIMEOUT)
                }
                if (ready && !heartbeatPending && now >= nextHeartbeatNanos) {
                    sendHeartbeat()
                    nextHeartbeatNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
                }
                val untilHeartbeat = if (!ready) Long.MAX_VALUE else (nextHeartbeatNanos - now)
                    .coerceAtLeast(1L).let { TimeUnit.NANOSECONDS.toMillis(it).coerceAtLeast(1L) }
                val untilReadyDeadline = if (!ready) {
                    val remaining = readyDeadlineNanos - now
                    if (remaining <= 0) throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.TIMEOUT)
                    TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L)
                } else Long.MAX_VALUE
                val timeout = if (heartbeatPending) {
                    minOf(untilHeartbeat, untilReadyDeadline, TimeUnit.NANOSECONDS.toMillis(heartbeatDeadlineNanos - now).coerceAtLeast(1L))
                } else minOf(untilHeartbeat, untilReadyDeadline)
                val packet = activeConnection.receiveOrNull(timeout)
                if (packet == null) {
                    if (ready && nowNanos() >= nextHeartbeatNanos) {
                        sendHeartbeat()
                        nextHeartbeatNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
                    }
                    continue
                }
                when (packet.op) {
                    OP_RECONNECT -> throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.NETWORK)
                    OP_HEARTBEAT -> {
                        if (ready && !heartbeatPending) sendHeartbeat() else activeConnection.send(heartbeat(sequence))
                    }
                    OP_HEARTBEAT_ACK -> {
                        val acknowledgedPendingHeartbeat = heartbeatPending
                        if (acknowledgedPendingHeartbeat) heartbeatPending = false
                        if (acknowledgedPendingHeartbeat && firstHeartbeatSent && !firstHeartbeatAcknowledged) {
                            firstHeartbeatAcknowledged = true
                            val currentSessionId = sessionId
                                ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                            val currentSequence = sequence
                                ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                            onReady(QqOfficialGatewayReady(currentSessionId, currentSequence, resumed))
                            while (queuedDispatches.isNotEmpty()) {
                                val event = queuedDispatches.removeAt(0)
                                onEvent(event)
                                onSequence(sessionId, event.sequence)
                            }
                        } else if (acknowledgedPendingHeartbeat && firstHeartbeatAcknowledged) {
                            onStage(QqOfficialLoginFailureStage.ONLINE_SESSION)
                        }
                    }
                    OP_INVALID_SESSION -> {
                        if (packet.dataBoolean == false) {
                            resumed = false
                            sessionId = null
                            sequence = null
                            onSequence(null, null)
                            throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.AUTHENTICATION, retryable = true)
                        } else if (packet.dataBoolean == true) {
                            throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = true)
                        } else {
                            throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                        }
                    }
                    OP_DISPATCH -> {
                        val eventSequence = packet.sequence
                            ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                        sequence = eventSequence
                        val type = packet.eventType
                        if (type == EVENT_RESUMED) {
                            if (!packet.dataIsEmptyString || !useResume || sessionId == null) {
                                throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                            }
                            readyUserAccepted = true
                            ready = true
                            sendHeartbeat()
                            nextHeartbeatNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
                        } else {
                            val data = packet.data
                                ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                            if (type == EVENT_READY) {
                                val user = data.obj("user")
                                    ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.AUTHENTICATION, retryable = false)
                                if (!QqOfficialGatewayChecks.readyIdentityMatches(appId, verifiedBot, user)) {
                                    throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.AUTHENTICATION, retryable = false)
                                }
                                val remoteSession = data.string("session_id")?.takeIf(::validOpaqueId)
                                    ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                                sessionId = remoteSession
                                readyUserAccepted = true
                                ready = true
                                // The first ACK is an explicit online gate before publishing CONNECTED.
                                sendHeartbeat()
                                nextHeartbeatNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(intervalMillis)
                            } else if (!readyUserAccepted) {
                                // Non-READY dispatches before authenticated READY are discarded.
                            } else if (type == QqOfficialMessages.EVENT_C2C || type == QqOfficialMessages.EVENT_GROUP_AT) {
                                val event = QqOfficialGatewayEvent(type, data, eventSequence)
                                if (firstHeartbeatAcknowledged) onEvent(event)
                                else if (queuedDispatches.size < MAX_PRE_READY_EVENTS) queuedDispatches += event
                                if (firstHeartbeatAcknowledged) onSequence(sessionId, eventSequence)
                            }
                        }
                    }
                    OP_HELLO -> throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
                    else -> Unit
                }
            }
        } finally {
            connection?.close()
            shutdownClient()
        }
    }

    private fun identify(token: String) = buildJsonObject {
        put("op", OP_IDENTIFY)
        put("d", buildJsonObject {
            put("token", "QQBot $token")
            put("intents", MINIMAL_INTENTS)
            put("shard", JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(1))))
            put("properties", buildJsonObject {
                put("\$os", "android")
                put("\$browser", "ElymBot")
                put("\$device", "ElymBot")
            })
        })
    }

    private fun resume(token: String, sessionId: String, sequence: Long) = buildJsonObject {
        put("op", OP_RESUME)
        put("d", buildJsonObject {
            put("token", "QQBot $token")
            put("session_id", sessionId)
            put("seq", sequence)
        })
    }

    private fun heartbeat(sequence: Long?) = buildJsonObject {
        put("op", OP_HEARTBEAT)
        put("d", sequence?.let(::JsonPrimitive) ?: JsonNull)
    }

    private data class Packet(
        val op: Int,
        val data: JsonObject?,
        val dataBoolean: Boolean?,
        val sequence: Long?,
        val eventType: String?,
        val dataIsEmptyString: Boolean,
    )

    private fun decode(text: String): Packet {
        if (text.length > MAX_PACKET_CHARS) throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
        val root = QqOfficialJson.parseObject(text.toByteArray(Charsets.UTF_8))
            ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
        val op = root.long("op")?.takeIf { it in 0..16 }?.toInt()
            ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
        val sequence = root.long("s")?.takeIf { it >= 0 }
        if (op == OP_DISPATCH && sequence == null) {
            throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.PROTOCOL, retryable = false)
        }
        val dataBoolean = (root["d"] as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.booleanOrNull
        val dataIsEmptyString = (root["d"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull == ""
        return Packet(op, root.obj("d"), dataBoolean, sequence, root.string("t"), dataIsEmptyString)
    }

    private suspend fun openConnection(address: String): GatewayConnection {
        val frames = Channel<String>(FRAME_BUFFER)
        val opened = CompletableDeferred<WebSocket>()
        val request = Request.Builder().url(address).header("User-Agent", "ElymBot-QQOfficial").build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MAX_PACKET_CHARS || !frames.trySend(text).isSuccess) {
                    webSocket.close(1013, "")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!opened.isCompleted) opened.completeExceptionally(QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.NETWORK))
                frames.close(QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.NETWORK))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val kind = when {
                    code == INVALID_TOKEN_CLOSE_CODE -> QqOfficialGatewayFailureKind.AUTHENTICATION
                    code in FATAL_CLOSE_CODES -> QqOfficialGatewayFailureKind.FATAL_CLOSE
                    else -> QqOfficialGatewayFailureKind.NETWORK
                }
                frames.close(
                    QqOfficialGatewayFailure(
                        kind,
                        code,
                        retryable = kind == QqOfficialGatewayFailureKind.NETWORK || kind == QqOfficialGatewayFailureKind.AUTHENTICATION,
                    ),
                )
            }
        })
        val openedSocket = try {
            withTimeoutOrNull(CONNECT_TIMEOUT_MILLIS) { opened.await() }
        } catch (e: CancellationException) {
            socket.cancel()
            frames.close()
            throw e
        }
        if (openedSocket == null) {
            socket.cancel()
            frames.close()
            throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.TIMEOUT)
        }
        return GatewayConnection(openedSocket, frames)
    }

    private fun shutdownClient() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    private inner class GatewayConnection(
        private val socket: WebSocket,
        private val frames: Channel<String>,
    ) {
        suspend fun receive(timeoutMillis: Long): Packet = receiveOrNull(timeoutMillis)
            ?: throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.TIMEOUT)

        suspend fun receiveOrNull(timeoutMillis: Long): Packet? {
            val text = withTimeoutOrNull(timeoutMillis) { frames.receive() }
                ?: return null
            return decode(text)
        }

        fun send(payload: JsonObject) {
            if (!socket.send(payload.toString())) {
                throw QqOfficialGatewayFailure(QqOfficialGatewayFailureKind.NETWORK)
            }
        }

        fun close() {
            socket.close(1000, "")
            frames.close()
        }

    }

    private companion object {
        const val OP_DISPATCH = 0
        const val OP_HEARTBEAT = 1
        const val OP_IDENTIFY = 2
        const val OP_RESUME = 6
        const val OP_RECONNECT = 7
        const val OP_INVALID_SESSION = 9
        const val OP_HELLO = 10
        const val OP_HEARTBEAT_ACK = 11
        const val EVENT_READY = "READY"
        const val EVENT_RESUMED = "RESUMED"
        const val MINIMAL_INTENTS = 1 shl 25
        const val CONNECT_TIMEOUT_MILLIS = 20_000L
        const val HELLO_TIMEOUT_MILLIS = 20_000L
        const val READY_TIMEOUT_MILLIS = 20_000L
        const val MIN_HEARTBEAT_INTERVAL_MILLIS = 1_000L
        const val MAX_HEARTBEAT_INTERVAL_MILLIS = 300_000L
        const val MAX_PACKET_CHARS = 1_048_576
        const val MAX_PRE_READY_EVENTS = 16
        const val FRAME_BUFFER = 128
        const val INVALID_TOKEN_CLOSE_CODE = 4004
        val FATAL_CLOSE_CODES = setOf(4004, 4010, 4011, 4012, 4013, 4014, 4914, 4915)
        fun websocketClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }
    ?.contentOrNull
private fun JsonObject.long(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value.isString) return null
    return value.longOrNull
}
