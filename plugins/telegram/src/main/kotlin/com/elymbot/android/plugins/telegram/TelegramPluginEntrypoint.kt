package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import com.elymbot.android.plugins.telegram.ui.TelegramSettingsPresenter
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

class TelegramPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = TelegramPlatformHandle(context)
}

internal class TelegramPlatformHandle(
    private val context: PluginHostContext,
    private val api: TelegramApi = HttpTelegramApi(),
    cipher: TelegramSecretCipher = AndroidTelegramSecretCipher(context.dataDirectory),
) : PlatformPluginHandle, PluginConfigurationHandle, PlatformVerifiedConfigurationHandle, PlatformDirectoryHandle, BotSettingsUiHandle,
    PlatformContextReplyHandle, PlatformMediaReplyHandle {
    private val store = TelegramAccountStore(context.dataDirectory, cipher)
    private val messages = TelegramMessages(context.installationIdentity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private val outgoing = Mutex()
    private val gate = Any()
    private val closed = AtomicBoolean(false)
    private val mutableState = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
    private val version = MutableStateFlow(0L)
    private var worker: Job? = null
    private var active: TelegramAccount? = null
    @Volatile private var verifiedCandidate: TelegramAccount? = null
    private var sink: PlatformInboundSink? = null
    private val sends = mutableSetOf<Job>()
    private val nextSend = mutableMapOf<String, Long>()
    private var globalNextSend = 0L

    override val platformId = "telegram"
    override val state = mutableState.asStateFlow()
    override val directoryVersion = version.asStateFlow()
    override val capabilities = PlatformCapabilities(
        accountTypes = setOf(PlatformAccountType.BOT),
        scenes = mapOf(
            PlatformMessageScene.PRIVATE to PlatformSceneCapability(receive = true, send = true, reply = true, nestedReply = true,
                segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.AUDIO, PlatformSegmentType.VIDEO, PlatformSegmentType.FILE)),
            PlatformMessageScene.GROUP to PlatformSceneCapability(receive = true, send = true, reply = true, nestedReply = true,
                segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.AUDIO, PlatformSegmentType.VIDEO, PlatformSegmentType.FILE)),
            PlatformMessageScene.CHANNEL to PlatformSceneCapability(receive = true),
        ),
    )
    private val tools = TelegramTools(context.installationIdentity, { synchronized(gate) { active?.botId } }, ::send, api,
        { synchronized(gate) { active?.token } }, ::copyMedia)
    override val toolSources = tools.sources
    override val toolDeclarations = tools.declarations
    override fun createSettingsPresenter(): BotSettingsPresenter = TelegramSettingsPresenter()
    override suspend fun observedDirectory() = messages.directory()

    override suspend fun configuration() = listOf(PluginConfigurationField("token", secret = true, configured = store.read() != null))

    override suspend fun updateConfiguration(key: String, value: String): PluginConfigurationResult {
        val checked = verifyConfiguration(key, value) as? PlatformVerifiedConfigurationResult.Saved
            ?: return PluginConfigurationResult.Rejected("verification_failed")
        return when (updateVerifiedConfiguration(key, value, checked.accountId)) {
            is PlatformVerifiedConfigurationResult.Saved -> PluginConfigurationResult.Saved
            PlatformVerifiedConfigurationResult.Rejected -> PluginConfigurationResult.Rejected("verification_failed")
        }
    }

    override suspend fun verifyConfiguration(key: String, value: String): PlatformVerifiedConfigurationResult = lifecycle.withLock {
        verifiedCandidate = null
        if (key != "token" || !validTelegramToken(value.trim())) return@withLock PlatformVerifiedConfigurationResult.Rejected
        try {
            val candidate = verify(value.trim())
            verifiedCandidate = candidate
            PlatformVerifiedConfigurationResult.Saved(candidate.botId)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { PlatformVerifiedConfigurationResult.Rejected }
    }

    override fun discardVerifiedConfiguration() {
        verifiedCandidate = null
    }

    override suspend fun updateVerifiedConfiguration(key: String, value: String, expectedAccountId: String): PlatformVerifiedConfigurationResult = lifecycle.withLock {
        val verified = verifiedCandidate
        verifiedCandidate = null
        if (key != "token" || verified == null || verified.token != value.trim() ||
            verified.botId != expectedAccountId)
            return@withLock PlatformVerifiedConfigurationResult.Rejected
        try {
            stopWorker()
            val prior = store.read()
            val account = if (prior?.botId == verified.botId) prior.withCredential(verified) else verified
            store.write(account)
            messages.reset(account, store.readDirectory(account.botId))
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED, accountId = account.botId)
            version.value++
            PlatformVerifiedConfigurationResult.Saved(account.botId)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { PlatformVerifiedConfigurationResult.Rejected }
    }

    private suspend fun verify(token: String): TelegramAccount {
        val me = api.call(token, "getMe") as? JsonObject ?: throw TelegramFailure()
        val id = me.string("id")?.takeIf(::telegramId) ?: throw TelegramFailure()
        val username = me.string("username")?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,64}")) } ?: throw TelegramFailure()
        val name = me.string("first_name")?.take(256)?.takeIf { it.isNotBlank() } ?: throw TelegramFailure()
        if (me.string("is_bot") != "true") throw TelegramFailure()
        val webhook = api.call(token, "getWebhookInfo") as? JsonObject ?: throw TelegramFailure()
        if (!webhook.string("url").isNullOrEmpty()) throw TelegramFailure(409)
        return TelegramAccount(token, id, name, username)
    }

    override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink): Unit = lifecycle.withLock {
        check(!closed.get())
        sink = inboundSink
        if (worker?.isActive != true) launchWorker()
        Unit
    }

    override suspend fun stop(): Unit = lifecycle.withLock {
        verifiedCandidate = null
        stopWorker()
        store.read()?.let { store.write(it.withBoundary(it.ignoreBefore, true)) }
        Unit
    }
    override suspend fun reconnect() = lifecycle.withLock {
        check(!closed.get())
        if (sink == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
        stopWorker()
        launchWorker()
    }
    override suspend fun refreshLogin() = reconnect()
    override suspend fun logout(): Unit = lifecycle.withLock {
        stopWorker()
        store.clear()
        messages.reset(null)
        mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        version.value++
        Unit
    }

    private suspend fun stopWorker() {
        synchronized(gate) {
            active = null
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPING)
            sends.toList().forEach { it.cancel() }
        }
        worker?.cancelAndJoin()
        worker = null
        messages.clearLeases()
        mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED, accountId = store.read()?.botId)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(gate) {
            active = null
            sends.toList().forEach { it.cancel() }
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        }
        verifiedCandidate = null
        scope.cancel()
        messages.clearLeases()
    }

    private fun fail(reason: PlatformRuntimeFailureReason, retryable: Boolean) {
        synchronized(gate) {
            active = null
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.FAILED, failure = PlatformRuntimeFailure(reason, retryable))
            sends.toList().forEach { it.cancel() }
        }
        messages.reset(null)
        version.value++
    }

    private fun launchWorker() {
        worker = scope.launch {
            val saved = store.read()
            if (saved == null) {
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                return@launch
            }
            var account = try {
                if (saved.resetOnStart) {
                    saved.withBoundary(System.currentTimeMillis() / 1000, false).also { store.write(it) }
                } else saved
            } catch (_: Exception) {
                fail(PlatformRuntimeFailureReason.INTERNAL, false)
                return@launch
            }
            var failures = 0
            while (isActive) {
                try {
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                    val verified = verify(account.token)
                    if (verified.botId != account.botId) {
                        fail(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                        return@launch
                    }
                    account = account.withCredential(verified)
                    messages.reset(account, store.readDirectory(account.botId))
                    version.value++
                    synchronized(gate) {
                        active = account
                        mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = account.botId)
                    }
                    while (isActive) {
                        val updates = api.call(account.token, "getUpdates", buildJsonObject {
                            if (account.offset > 0) put("offset", account.offset)
                            put("timeout", 50)
                            put("allowed_updates", buildJsonArray {
                                listOf("message", "channel_post", "my_chat_member", "chat_member").forEach { add(it) }
                            })
                        }) as? JsonArray ?: throw TelegramFailure()
                        failures = 0
                        for (item in updates) {
                            val update = item as? JsonObject ?: continue
                            val id = update.string("update_id")?.toLongOrNull()?.takeIf { it >= account.offset && it < Long.MAX_VALUE } ?: continue
                            val before = messages.directory()
                            val envelope = messages.parse(account, update)
                            if (before != messages.directory()) {
                                store.writeDirectory(account.botId, messages.directory())
                                version.value++
                            }
                            val date = update.obj("message")?.string("date")?.toLongOrNull()
                                ?: update.obj("channel_post")?.string("date")?.toLongOrNull()
                            if (envelope != null && date != null && date >= account.ignoreBefore) {
                                when (val result = sink?.accept(envelope)) {
                                    null -> return@launch
                                    is PlatformInboundResult.Rejected -> if (result.reason == PlatformInboundRejection.PERSISTENCE ||
                                        result.reason == PlatformInboundRejection.INACTIVE_INSTANCE) throw TelegramFailure()
                                    else -> Unit
                                }
                            }
                            val next = account.withOffset(id + 1)
                            store.write(next)
                            account = next
                            synchronized(gate) { active = account }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: TelegramFailure) {
                    if (e.code == 401 || e.code == 403 || e.code == 409) {
                        fail(if (e.code == 401 || e.code == 403) PlatformRuntimeFailureReason.AUTHENTICATION else PlatformRuntimeFailureReason.PROTOCOL, false)
                        return@launch
                    }
                    synchronized(gate) { active = null }
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                    failures = (failures + 1).coerceAtMost(6)
                    delay(maxOf((1000L shl (failures - 1)).coerceAtMost(30_000), (e.retryAfter ?: 0).coerceIn(0, 1_000_000_000_000L) * 1000))
                } catch (_: Exception) {
                    synchronized(gate) { active = null }
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                    failures = (failures + 1).coerceAtMost(6)
                    delay((1000L shl (failures - 1)).coerceAtMost(30_000))
                }
            }
        }
    }

    override suspend fun copyMedia(reference: MediaResourceReference, destination: OutputStream, maxBytes: Long): PlatformMediaReadResult {
        val account = synchronized(gate) { active } ?: return PlatformMediaReadResult.NotFound
        val resource = messages.resource(reference) ?: return PlatformMediaReadResult.NotFound
        if (resource.route.accountId != account.botId || maxBytes <= 0) return PlatformMediaReadResult.NotFound
        return try {
            val file = api.call(account.token, "getFile", buildJsonObject { put("file_id", resource.fileId) }) as? JsonObject
                ?: return PlatformMediaReadResult.Failed
            val path = file.string("file_path") ?: return PlatformMediaReadResult.Failed
            val size = api.download(account.token, path, destination, maxBytes)
            PlatformMediaReadResult.Copied(resource.mime, size, resource.name)
        } catch (e: CancellationException) { throw e }
        catch (e: TelegramFailure) { if (e.code == 413) PlatformMediaReadResult.TooLarge else PlatformMediaReadResult.Failed }
        catch (_: Exception) { PlatformMediaReadResult.Failed }
    }

    override suspend fun send(request: PlatformOutboundMessage) = dispatch(request, null, null)
    override suspend fun sendWithContext(request: PlatformOutboundMessage, contextMessageId: String) = dispatch(request, contextMessageId, null)
    override suspend fun sendMedia(request: PlatformOutboundMessage, contextMessageId: String, reader: PlatformOutboundMediaReader) =
        dispatch(request, contextMessageId, reader)

    private suspend fun dispatch(request: PlatformOutboundMessage, contextId: String?, reader: PlatformOutboundMediaReader?): PlatformDeliveryResult = coroutineScope {
        val job = requireNotNull(currentCoroutineContext()[Job])
        val account = synchronized(gate) { active?.also { sends.add(job) } }
            ?: return@coroutineScope PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, false)
        try { outgoing.withLock { deliver(account, request, contextId, reader) } }
        finally { synchronized(gate) { sends.remove(job) } }
    }

    private suspend fun deliver(account: TelegramAccount, request: PlatformOutboundMessage, contextId: String?,
                                reader: PlatformOutboundMediaReader?): PlatformDeliveryResult {
        fun fail(reason: PlatformDeliveryFailure) = PlatformDeliveryResult.Failed(reason, false)
        val target = request.target
        if (target.channelId != platformId || target.accountId != account.botId ||
            target.installationIdentity != context.installationIdentity || !telegramId(target.conversationId) ||
            target.threadId?.let { !telegramId(it) } == true || target.contentId != null ||
            target.scene !in setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP))
            return fail(PlatformDeliveryFailure.INVALID_TARGET)
        if (target.scene == PlatformMessageScene.PRIVATE && target.actorId != null && target.actorId != target.conversationId)
            return fail(PlatformDeliveryFailure.INVALID_TARGET)
        capabilities.outboundRejection(request)?.let { return fail(it) }
        if (request.segments.isEmpty() || request.segments.size > 32) return fail(PlatformDeliveryFailure.MESSAGE_REJECTED)
        val replyId = request.reference?.messageId ?: contextId
        if (replyId != null && (!telegramId(replyId) || !messages.routeFor(replyId, target)))
            return fail(PlatformDeliveryFailure.INVALID_TARGET)
        if (contextId != null && !messages.routeFor(contextId, target)) return fail(PlatformDeliveryFailure.INVALID_TARGET)
        val directory = messages.directory()
        val kind = if (target.scene == PlatformMessageScene.PRIVATE) PlatformDirectoryKind.USER else PlatformDirectoryKind.GROUP
        if (directory.none { it.id == target.conversationId && it.kind == kind && it.parentId == null })
            return fail(PlatformDeliveryFailure.INVALID_TARGET)
        if (target.threadId != null && directory.none { it.kind == PlatformDirectoryKind.TOPIC && it.id == target.threadId && it.parentId == target.conversationId })
            return fail(PlatformDeliveryFailure.INVALID_TARGET)
        val refs = request.segments.mapNotNull { when (it) {
            is AgentMessageSegment.Image -> it.resource
            is AgentMessageSegment.Audio -> it.resource
            is AgentMessageSegment.Video -> it.resource
            is AgentMessageSegment.File -> it.resource
            else -> null
        } }
        if (refs.isNotEmpty() && reader == null) return fail(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        if (request.segments.filterIsInstance<AgentMessageSegment.Text>().any { it.value.isBlank() || it.value.length > 4096 })
            return fail(PlatformDeliveryFailure.MESSAGE_REJECTED)
        suspend fun authorized() = refs.all { reader?.isAuthorized(it) == true }
        fun connected() = synchronized(gate) { active?.botId == account.botId && active?.token == account.token }
        var delivered = false
        var last: String? = null
        fun incomplete(reason: PlatformDeliveryFailure): PlatformDeliveryResult =
            if (delivered) PlatformDeliveryResult.Unknown(reason) else fail(reason)
        if (!authorized()) return fail(PlatformDeliveryFailure.INVALID_TARGET)
        for (segment in request.segments) {
            val body = buildJsonObject {
                put("chat_id", target.conversationId)
                target.threadId?.let { put("message_thread_id", it.toLong()) }
                replyId?.let { put("reply_parameters", buildJsonObject { put("message_id", it.toLong()); put("allow_sending_without_reply", false) }) }
                if (segment is AgentMessageSegment.Text) put("text", segment.value)
            }
            val field = when (segment) {
                is AgentMessageSegment.Image -> "photo"
                is AgentMessageSegment.Audio -> "audio"
                is AgentMessageSegment.Video -> "video"
                is AgentMessageSegment.File -> "document"
                else -> null
            }
            val ref = when (segment) {
                is AgentMessageSegment.Image -> segment.resource
                is AgentMessageSegment.Audio -> segment.resource
                is AgentMessageSegment.Video -> segment.resource
                is AgentMessageSegment.File -> segment.resource
                else -> null
            }
            val method = when (field) {
                "photo" -> "sendPhoto"; "audio" -> "sendAudio"; "video" -> "sendVideo"; "document" -> "sendDocument"
                else -> "sendMessage"
            }
            var temp: File? = null
            try {
                if (ref != null) {
                    val dir = File(context.dataDirectory, "outgoing")
                    if (!dir.isDirectory && !dir.mkdirs()) return incomplete(PlatformDeliveryFailure.INTERNAL)
                    val name = ref.displayName?.substringAfterLast('/')?.substringAfterLast('\\')
                        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.take(100)?.takeIf { it != "." && it != ".." && it.isNotBlank() } ?: "media.bin"
                    val staging = File.createTempFile("upload-", ".tmp", dir)
                    temp = staging
                    val result = staging.outputStream().use { requireNotNull(reader).copyMedia(ref, it, if (field == "photo") 10L * 1024 * 1024 else 50L * 1024 * 1024) }
                    if (result !is PlatformMediaReadResult.Copied || staging.length() != result.sizeBytes)
                        return incomplete(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    // Preserve a safe filename for multipart without allowing a path from the model.
                    val renamed = File(dir, java.util.UUID.randomUUID().toString() + "-" + name)
                    if (!staging.renameTo(renamed)) return incomplete(PlatformDeliveryFailure.INTERNAL)
                    temp = renamed
                }
                val now = System.currentTimeMillis()
                val wait = maxOf(globalNextSend, nextSend[target.conversationId] ?: 0L) - now
                if (wait > 0) delay(wait)
                if (!connected() || !authorized()) return incomplete(PlatformDeliveryFailure.INVALID_TARGET)
                val result = try { api.call(account.token, method, body, temp, field) as? JsonObject }
                catch (e: CancellationException) { throw e }
                catch (e: TelegramFailure) {
                    if (e.retryAfter != null) globalNextSend = System.currentTimeMillis() + e.retryAfter.coerceIn(1, 1_000_000_000_000L) * 1000
                    return if (e.code in 400..499) incomplete(PlatformDeliveryFailure.MESSAGE_REJECTED)
                    else PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
                }
                catch (_: Exception) { return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST) }
                val id = result?.string("message_id")?.takeIf(::telegramId)
                val chat = result?.obj("chat")?.string("id")
                val thread = result?.string("message_thread_id")
                val reply = result?.obj("reply_to_message")?.string("message_id")
                if (id == null || chat != target.conversationId || (target.threadId != null && thread != target.threadId) ||
                    (replyId != null && reply != replyId)) return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID)
                delivered = true
                last = id
                val sent = System.currentTimeMillis()
                globalNextSend = sent + 40
                nextSend[target.conversationId] = sent + if (target.scene == PlatformMessageScene.GROUP) 3000 else 1000
                if (nextSend.size > 1024) nextSend.remove(nextSend.keys.first())
            } finally { temp?.delete() }
        }
        return PlatformDeliveryResult.Delivered(last)
    }
}
