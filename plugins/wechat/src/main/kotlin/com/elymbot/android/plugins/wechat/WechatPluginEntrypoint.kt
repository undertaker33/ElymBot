package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.*
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private class MediaCopySize(val messageId: String, val size: Long, val image: Boolean)

class WechatPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = WechatPlatformHandle(context)
}

internal class WechatPlatformHandle(
    context: PluginHostContext,
    private val transport: WechatTransport = OkHttpWechatTransport(),
    cipher: WechatSecretCipher = AndroidWechatSecretCipher(context.dataDirectory),
) : PlatformPluginHandle, PlatformAuthenticatedPeerProvider, PlatformLoginVerificationHandle, PlatformContextReplyHandle,
    PlatformMediaReplyHandle {
    private val store = WechatAccountStore(context.dataDirectory, cipher)
    private val messages = WechatMessages(context.installationIdentity)
    private val media = WechatMedia(transport, context.dataDirectory)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private val outgoing = Mutex()
    private val copiedSizes = LinkedHashMap<String, MediaCopySize>()
    private val pendingSizes = mutableMapOf<String, MediaCopySize>()
    private val gate = Any()
    private val closed = AtomicBoolean(false)
    private val mutableState = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
    private val mutablePeer = MutableStateFlow<String?>(null)
    private val mutableVerification = MutableStateFlow(false)
    private var worker: Job? = null
    private var codes: Channel<String>? = null
    private var sink: PlatformInboundSink? = null
    private var active: WechatAccount? = null
    private val sends = mutableSetOf<Job>()

    override val platformId = "wechat"
    override val toolSources: List<ToolSource> = emptyList()
    override val state = mutableState.asStateFlow()
    override val authenticatedPeerId = mutablePeer.asStateFlow()
    override val verificationRequired = mutableVerification.asStateFlow()
    override val capabilities = PlatformCapabilities(
        accountTypes = setOf(PlatformAccountType.BOT),
        scenes = mapOf(PlatformMessageScene.PRIVATE to PlatformSceneCapability(
            receive = true, send = true, reply = true,
            segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.AUDIO,
                PlatformSegmentType.VIDEO, PlatformSegmentType.FILE),
        )),
    )

    override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) {
        lifecycle.withLock {
            check(!closed.get())
            sink = inboundSink
            if (worker?.isActive != true) launchWorker(forceLogin = false)
        }
    }

    override suspend fun stop() {
        lifecycle.withLock { stopWorker() }
    }

    override suspend fun refreshLogin() {
        lifecycle.withLock {
            check(!closed.get())
            if (sink == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
            stopWorker()
            launchWorker(forceLogin = true)
        }
    }

    override suspend fun submitVerificationCode(code: String) {
        val value = code.trim()
        if (value.length !in 1..16 || !value.all { it in '0'..'9' }) {
            throw PlatformLoginException(PlatformLoginException.Reason.REJECTED)
        }
        synchronized(gate) {
            if (!mutableVerification.value || codes?.trySend(value)?.isSuccess != true) {
                throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
            }
            mutableVerification.value = false
        }
    }

    override suspend fun reconnect() {
        lifecycle.withLock {
            check(!closed.get())
            if (sink == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
            stopWorker()
            launchWorker(forceLogin = false)
        }
    }

    override suspend fun logout() {
        lifecycle.withLock {
            stopWorker()
            store.clear()
            messages.clear()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(gate) {
            active = null
            mutablePeer.value = null
            mutableVerification.value = false
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            codes?.close()
            sends.toList().forEach { it.cancel() }
            copiedSizes.clear()
            pendingSizes.clear()
        }
        scope.cancel()
        messages.clear()
    }

    private suspend fun stopWorker() {
        synchronized(gate) {
            active = null
            mutablePeer.value = null
            mutableVerification.value = false
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPING)
            sends.toList().forEach { it.cancel() }
            copiedSizes.clear()
            pendingSizes.clear()
        }
        worker?.cancelAndJoin()
        worker = null
        synchronized(gate) {
            codes?.close()
            codes = null
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        }
        messages.clear()
    }

    private fun launchWorker(forceLogin: Boolean) {
        val channel = Channel<String>(Channel.CONFLATED)
        synchronized(gate) { codes = channel }
        worker = scope.launch {
            try {
                runCatching { media.cleanOrphans() }
                val previous = store.read()
                var account = previous
                if (forceLogin || account == null) {
                    val login = WechatLogin(
                        transport,
                        challenge = { challenge ->
                            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = challenge)
                        },
                        verification = { mutableVerification.value = it },
                        codes = channel,
                    )
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                    account = login.pair()
                    if (account == null) {
                        fail(PlatformRuntimeFailureReason.AUTHENTICATION, true)
                        return@launch
                    }
                    store.write(account)
                }
                poll(requireNotNull(account), restored = !forceLogin && previous != null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail(PlatformRuntimeFailureReason.CONNECTION, true)
            } finally {
                synchronized(gate) { mutableVerification.value = false }
            }
        }
    }

    private fun fail(reason: PlatformRuntimeFailureReason, retryable: Boolean) {
        synchronized(gate) {
            active = null
            mutablePeer.value = null
            mutableState.value = PlatformRuntimeState(
                PlatformRuntimePhase.FAILED, failure = PlatformRuntimeFailure(reason, retryable),
            )
        }
    }

    private suspend fun poll(initial: WechatAccount, restored: Boolean) {
        var account = initial
        var cutoff: Long? = if (restored) System.currentTimeMillis() else null
        var failures = 0
        var pollTimeout = 45_000L
        val seen = LinkedHashSet<String>()
        while (currentCoroutineContext().isActive) {
            mutableState.value = if (failures == 0 && active != null) mutableState.value
                else PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
            val started = System.nanoTime()
            val response = try {
                transport.api(account.baseUrl, "ilink/bot/getupdates", account.token, buildJsonObject {
                    put("get_updates_buf", account.cursor)
                    put("base_info", baseInfo())
                }, timeoutMs = pollTimeout).also(::requireApiSuccess)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: WechatApiRejected) {
                if (rejected.code == "-14") {
                    fail(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                    return
                }
                null
            } catch (failure: WechatHttpFailure) {
                // A completed long-poll wait is normal. Early connection/read failures
                // still require reconnection, and an unverified account stays disconnected.
                if (failure.timedOut && (System.nanoTime() - started) / 1_000_000 >= pollTimeout - 1000 &&
                    synchronized(gate) { active != null }
                ) {
                    kotlinx.serialization.json.buildJsonObject { }
                } else null
            }
            if (response == null) {
                synchronized(gate) {
                    active = null
                    mutablePeer.value = null
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                }
                cutoff = System.currentTimeMillis()
                failures = (failures + 1).coerceAtMost(6)
                delay((1000L shl (failures - 1)).coerceAtMost(30_000))
                continue
            }
            failures = 0
            response.string("longpolling_timeout_ms")?.toLongOrNull()?.takeIf { it in 1_000..50_000 }?.let {
                pollTimeout = (it + 10_000).coerceAtMost(60_000)
            }
            synchronized(gate) {
                active = account
                mutablePeer.value = account.peerId
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = account.botId)
            }
            var retry = false
            var changed = false
            val items = when (val raw = response["msgs"]) {
                null -> JsonArray(emptyList())
                is JsonArray -> raw
                else -> throw WechatHttpFailure()
            }
            for (element in items) {
                val raw = element as? JsonObject ?: continue
                val id = raw.string("message_id")?.takeIf(::validId) ?: continue
                if (id in seen) continue
                val time = raw.string("create_time_ms")?.toLongOrNull()
                val contextOnly = cutoff?.let { time == null || time <= it } ?: false
                val envelope = messages.parse(account, raw, contextOnly) ?: continue
                val token = raw.string("context_token")?.takeIf { it.isNotBlank() && it.length <= 8192 }
                val prior = account
                if (token != null) {
                    val contexts = (account.contexts - id + (id to token)).entries.toList()
                        .takeLast(WechatAccountStore.MAX_CONTEXTS).associate { it.toPair() }
                    account = account.updated(contexts = contexts)
                    synchronized(gate) { active = account }
                }
                val result = sink?.accept(envelope) ?: return
                when (result) {
                    PlatformInboundResult.Accepted, PlatformInboundResult.Duplicate -> {
                        if (token != null) changed = true
                        seen.add(id)
                        if (seen.size > 512) seen.remove(seen.first())
                    }
                    is PlatformInboundResult.Rejected -> {
                        account = prior
                        synchronized(gate) { active = account }
                        if (result.reason == PlatformInboundRejection.PERSISTENCE) {
                            retry = true
                            break
                        }
                    }
                }
            }
            if (!retry) {
                val cursor = response.string("get_updates_buf")?.takeIf { it.isNotEmpty() && it.length <= 65536 }
                    ?: account.cursor
                if (cursor != account.cursor || changed) {
                    account = account.updated(cursor = cursor)
                    store.write(account)
                }
                synchronized(gate) { active = account }
                cutoff = null
            } else {
                store.write(account)
                delay(1000)
            }
        }
    }

    override suspend fun copyMedia(
        reference: MediaResourceReference,
        destination: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult = coroutineScope {
        val job = requireNotNull(currentCoroutineContext()[Job])
        val account = synchronized(gate) { active?.also { sends.add(job) } }
            ?: return@coroutineScope PlatformMediaReadResult.NotFound
        try {
            if (reference.scope != messages.route(account, account.peerId)) return@coroutineScope PlatformMediaReadResult.NotFound
            val resource = messages.resource(reference) ?: return@coroutineScope PlatformMediaReadResult.NotFound
            val image = resource.source.kind == WechatMediaKind.IMAGE
            val reservation = synchronized(gate) {
                if (active?.token != account.token || reference.resourceId in pendingSizes) null else {
                    val group = ((copiedSizes + pendingSizes).filterKeys { it != reference.resourceId }.values)
                        .filter { it.messageId == resource.messageId }
                    val total = group.sumOf { it.size }
                    val images = if (image) group.filter { it.image }.sumOf { it.size } else 0L
                    val limit = minOf(maxBytes, MEDIA_TURN_LIMIT - total, if (image) IMAGE_TURN_LIMIT - images else MEDIA_TURN_LIMIT)
                    if (limit <= 0) null else MediaCopySize(resource.messageId, limit, image).also {
                        pendingSizes[reference.resourceId] = it
                    }
                }
            } ?: return@coroutineScope PlatformMediaReadResult.TooLarge
            try {
                val result = media.copy(resource.source, destination, reservation.size)
                synchronized(gate) {
                    if (pendingSizes[reference.resourceId] === reservation && result is PlatformMediaReadResult.Copied) {
                        copiedSizes[reference.resourceId] = MediaCopySize(resource.messageId, result.sizeBytes, image)
                        while (copiedSizes.size > 512) copiedSizes.remove(copiedSizes.keys.first())
                    }
                }
                result
            } finally {
                synchronized(gate) {
                    if (pendingSizes[reference.resourceId] === reservation) pendingSizes.remove(reference.resourceId)
                }
            }
        } finally {
            synchronized(gate) { sends.remove(job) }
        }
    }

    override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult =
        PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false)

    override suspend fun sendWithContext(
        request: PlatformOutboundMessage,
        contextMessageId: String,
    ): PlatformDeliveryResult = dispatch(request, contextMessageId, null)

    override suspend fun sendMedia(
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader,
    ): PlatformDeliveryResult = dispatch(request, contextMessageId, reader)

    private suspend fun dispatch(
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader?,
    ): PlatformDeliveryResult = coroutineScope {
        if (!validId(contextMessageId)) return@coroutineScope PlatformDeliveryResult.Failed(
            PlatformDeliveryFailure.INVALID_TARGET, false,
        )
        val job = requireNotNull(currentCoroutineContext()[Job])
        val account = synchronized(gate) {
            val current = active
            if (current != null && mutableState.value.phase == PlatformRuntimePhase.CONNECTED) {
                sends.add(job)
                current
            } else null
        } ?: return@coroutineScope PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, false)
        try {
            outgoing.withLock { sendLocked(account, request, contextMessageId, reader) }
        } finally {
            synchronized(gate) { sends.remove(job) }
        }
    }

    private suspend fun sendLocked(
        account: WechatAccount,
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader?,
    ): PlatformDeliveryResult {
        fun failed(reason: PlatformDeliveryFailure) = PlatformDeliveryResult.Failed(reason, false)
        val target = request.target
        if (target.actorId != null && target.actorId != account.peerId ||
            target.copy(actorId = null) != messages.route(account)
        ) return failed(PlatformDeliveryFailure.INVALID_TARGET)
        capabilities.outboundRejection(request)?.let { return failed(it) }
        if (request.segments.isEmpty()) return failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        if (request.segments.size > 32) return failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        // Contextual text replies use the inbound token without a native quote.
        if (request.reference != null) return failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
        if (reader == null && request.segments.any { it !is AgentMessageSegment.Text }) return failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        if (request.segments.filterIsInstance<AgentMessageSegment.Text>().any { it.value.isBlank() || it.value.length > 65536 }) {
            return failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        }
        if (request.segments.filterIsInstance<AgentMessageSegment.Audio>().any { audioMime(it.resource.displayName) == null }) {
            return failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        }
        val token = account.contexts[contextMessageId]
        if (token.isNullOrBlank()) return failed(PlatformDeliveryFailure.INVALID_TARGET)
        var delivered = false
        var lastId: String? = null
        var total = 0L
        var imageTotal = 0L
        fun incomplete(reason: PlatformDeliveryFailure): PlatformDeliveryResult =
            if (delivered) PlatformDeliveryResult.Unknown(reason) else failed(reason)
        suspend fun authorized(reader: PlatformOutboundMediaReader, resource: MediaResourceReference): Boolean = try {
            reader.isAuthorized(resource)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        val mediaResources = request.segments.mapNotNull { segment ->
            when (segment) {
                is AgentMessageSegment.Image -> segment.resource
                is AgentMessageSegment.Audio -> segment.resource
                is AgentMessageSegment.Video -> segment.resource
                is AgentMessageSegment.File -> segment.resource
                else -> null
            }
        }
        if (reader != null && mediaResources.any { !authorized(reader, it) }) {
            return failed(PlatformDeliveryFailure.INVALID_TARGET)
        }
        for (segment in request.segments) {
            val resource = when (segment) {
                is AgentMessageSegment.Image -> segment.resource
                is AgentMessageSegment.Audio -> segment.resource
                is AgentMessageSegment.Video -> segment.resource
                is AgentMessageSegment.File -> segment.resource
                else -> null
            }
            val kind = when (segment) {
                is AgentMessageSegment.Image -> WechatMediaKind.IMAGE
                is AgentMessageSegment.Audio -> if (audioMime(segment.resource.displayName) != null) WechatMediaKind.AUDIO else null
                is AgentMessageSegment.Video -> WechatMediaKind.VIDEO
                is AgentMessageSegment.File -> WechatMediaKind.FILE
                else -> null
            }
            val item = if (segment is AgentMessageSegment.Text) {
                buildJsonObject { put("type", 1); put("text_item", buildJsonObject { put("text", segment.value) }) }
            } else {
                if (resource == null || kind == null || reader == null) return if (delivered)
                    PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.UNSUPPORTED_MEDIA) else failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                val limit = minOf(kind.limit, MEDIA_TURN_LIMIT - total,
                    if (kind == WechatMediaKind.IMAGE) IMAGE_TURN_LIMIT - imageTotal else MEDIA_TURN_LIMIT)
                if (limit <= 0) return incomplete(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                if (!authorized(reader, resource)) return incomplete(PlatformDeliveryFailure.INVALID_TARGET)
                val uploaded = try {
                    media.upload(account, resource, kind, reader, limit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: WechatMediaDenied) {
                    return incomplete(PlatformDeliveryFailure.INVALID_TARGET)
                } catch (_: MediaLimitExceeded) {
                    return incomplete(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                } catch (_: WechatMediaRejected) {
                    return incomplete(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                } catch (_: WechatApiRejected) {
                    return incomplete(PlatformDeliveryFailure.MESSAGE_REJECTED)
                } catch (_: WechatHttpFailure) {
                    return incomplete(PlatformDeliveryFailure.CONNECTION_LOST)
                } catch (_: Exception) {
                    return incomplete(PlatformDeliveryFailure.INTERNAL)
                }
                total += uploaded.size
                if (kind == WechatMediaKind.IMAGE) imageTotal += uploaded.size
                if (!authorized(reader, resource)) return incomplete(PlatformDeliveryFailure.INVALID_TARGET)
                uploaded.item
            }
            val body = buildJsonObject {
                put("msg", buildJsonObject {
                    put("from_user_id", "")
                    put("to_user_id", account.peerId)
                    put("client_id", UUID.randomUUID().toString())
                    put("message_type", 2)
                    put("message_state", 2)
                    put("context_token", token)
                    put("item_list", buildJsonArray { add(item) })
                })
                put("base_info", baseInfo())
            }
            // The whole mixed reply depends on these grants, including its text parts.
            if (reader != null && mediaResources.any { !authorized(reader, it) }) {
                return incomplete(PlatformDeliveryFailure.INVALID_TARGET)
            }
            val verified = synchronized(gate) {
                active?.botId == account.botId && active?.peerId == account.peerId &&
                    active?.token == account.token && active?.contexts?.get(contextMessageId) == token
            }
            if (!verified) return incomplete(PlatformDeliveryFailure.NOT_CONNECTED)
            val response = try {
                transport.api(account.baseUrl, "ilink/bot/sendmessage", account.token, body).also(::requireApiSuccess)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: WechatApiRejected) {
                return if (delivered) PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.MESSAGE_REJECTED)
                    else failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
            } catch (_: Exception) {
                return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
            }
            if (response.string("ret") != "0" && response.string("message_id")?.takeIf(::validId) == null) {
                return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID)
            }
            delivered = true
            lastId = response.string("message_id")?.takeIf(::validId)
        }
        return PlatformDeliveryResult.Delivered(lastId)
    }
}
