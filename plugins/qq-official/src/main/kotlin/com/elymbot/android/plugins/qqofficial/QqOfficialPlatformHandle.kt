package com.elymbot.android.plugins.qqofficial

import com.elymbot.android.plugins.qqofficial.ui.QqOfficialSettingsPresenter
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.BotSettingsUiHandle
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformContextReplyHandle
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryHandle
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformMediaReplyHandle
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformOutboundMediaReader
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.PlatformSegmentType
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.ToolSource
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString

internal class QqOfficialPlatformHandle(
    private val context: PluginHostContext,
    private val http: QqOfficialHttp = QqOfficialHttp(),
    private val onboarding: QqOfficialOnboarding = QqOfficialOnboarding(http),
    private val accountStore: QqOfficialAccountStore = QqOfficialAccountStore(context.dataDirectory),
    private val apiFactory: (QqOfficialAccount) -> QqOfficialApiClient = { account ->
        QqOfficialApiClient(account.appId, account.clientSecret, http = http)
    },
    private val loginDiagnostics: QqOfficialLoginDiagnostics = QqOfficialLoginDiagnostics(),
) : PlatformPluginHandle, PlatformDirectoryHandle, BotSettingsUiHandle, PlatformContextReplyHandle, PlatformMediaReplyHandle {
    private val lifecycle = Mutex()
    private val outbound = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val stateValue = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
    private val directory = QqOfficialDirectory()
    private val leases = QqOfficialMediaLeases()
    private val uploadTemporaryStore = QqOfficialUploadTemporaryStore(context.dataDirectory)
    private val messages = QqOfficialMessages(context.installationIdentity, directory, leases)
    private val tools = QqOfficialTools(
        context.installationIdentity,
        directory,
        ::currentAccount,
        ::currentApi,
        { stateValue.value.phase == PlatformRuntimePhase.CONNECTED },
    )
    private val lastSendByTarget = LinkedHashMap<String, Long>()
    private val networkRecoveryLock = Any()
    private var worker: Job? = null
    private var sink: com.elymbot.core.contract.PlatformInboundSink? = null
    private var networkRecoveryProvider: PlatformNetworkRecoveryProvider? = null
    private var networkRecovery: QqOfficialConnectionRecovery? = null
    private var networkRecoveryGeneration = 0L
    private var networkRecoveryObservedWorker: Job? = null
    private var networkRecoveryEnabled = false
    @Volatile private var account: QqOfficialAccount? = null
    @Volatile private var api: QqOfficialApiClient? = null
    @Volatile private var verifiedBotUserIdentity: Pair<String, String>? = null

    override val platformId: String = PLATFORM_ID
    override val state = stateValue.asStateFlow()
    override val directoryVersion = directory.version
    override val toolSources: List<ToolSource> = tools.sources
    override val toolDeclarations = tools.declarations
    override val capabilities = PlatformCapabilities(
        accountTypes = setOf(PlatformAccountType.BOT),
        scenes = mapOf(
            PlatformMessageScene.PRIVATE to PlatformSceneCapability(
                receive = true,
                send = true,
                reply = true,
                segmentTypes = PRIVATE_SEGMENTS,
            ),
            PlatformMessageScene.GROUP to PlatformSceneCapability(
                receive = true,
                send = true,
                reply = true,
                segmentTypes = GROUP_SEGMENTS,
            ),
        ),
        identifiesHumanMessages = false,
    )

    override fun createSettingsPresenter(): BotSettingsPresenter = QqOfficialSettingsPresenter()

    override suspend fun observedDirectory(): List<PlatformDirectoryEntry> = directory.snapshot()

    override suspend fun start(
        runtimeHost: PlatformRuntimeHost,
        inboundSink: com.elymbot.core.contract.PlatformInboundSink,
    ) = lifecycle.withLock {
        check(!closed.get())
        sink = inboundSink
        synchronized(networkRecoveryLock) {
            networkRecoveryProvider = runtimeHost as? PlatformNetworkRecoveryProvider
            networkRecoveryEnabled = networkRecoveryProvider != null
        }
        ensureNetworkRecoveryListener()
        if (worker?.isActive == true) return@withLock
        uploadTemporaryStore.cleanup()
        val saved = accountStore.read()
        if (saved == null) {
            account = null
            api = null
            directory.clear()
            messages.reset()
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
            launchOnboardingWorker()
        } else {
            account = saved
            launchConnection(saved)
        }
    }

    override suspend fun refreshLogin() = lifecycle.withLock {
        ensureOpen()
        if (sink == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
        if (worker?.isActive == true) {
            if (stateValue.value.phase != PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                throw PlatformLoginException(PlatformLoginException.Reason.BUSY)
            }
            worker?.cancel()
            worker?.join()
        }
        synchronized(networkRecoveryLock) { networkRecoveryEnabled = networkRecoveryProvider != null }
        ensureNetworkRecoveryListener()
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
        launchOnboardingWorker()
    }

    private fun launchOnboardingWorker() {
        worker = scope.launch {
            var failureStage = QqOfficialLoginFailureStage.QR_TASK
            try {
                val credentials = onboarding.run(
                    onChallenge = { challenge ->
                        stateValue.value = PlatformRuntimeState(
                            phase = PlatformRuntimePhase.WAITING_FOR_LOGIN,
                            loginChallenge = challenge,
                        )
                    },
                    onStage = { failureStage = it },
                )
                failureStage = QqOfficialLoginFailureStage.TOKEN_EXCHANGE
                stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                val candidate = QqOfficialAccount(credentials.appId, credentials.clientSecret, "")
                val candidateApi = apiFactory(candidate)
                runConnection(candidate, candidateApi, persistBeforeReady = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: QqOfficialApiFailure) {
                loginDiagnostics.failure(failureStage)
                stateValue.value = failed(runtimeReason(e), e.kind == QqOfficialApiFailureKind.NETWORK || e.kind == QqOfficialApiFailureKind.TIMEOUT)
            } catch (e: QqOfficialGatewayFailure) {
                loginDiagnostics.failure(failureStage)
                stateValue.value = failed(runtimeReason(e), e.retryable)
            } catch (_: Exception) {
                loginDiagnostics.failure(failureStage)
                stateValue.value = failed(PlatformRuntimeFailureReason.INTERNAL, false)
            }
        }
    }

    override suspend fun reconnect() = lifecycle.withLock {
        ensureOpen()
        if (sink == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
        synchronized(networkRecoveryLock) { networkRecoveryEnabled = networkRecoveryProvider != null }
        ensureNetworkRecoveryListener()
        worker?.cancel()
        worker?.join()
        val saved = accountStore.read() ?: run {
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
            return@withLock
        }
        account = saved
        launchConnection(saved)
    }

    override suspend fun logout() = lifecycle.withLock {
        stopWorker()
        accountStore.clear()
        account = null
        api = null
        verifiedBotUserIdentity = null
        directory.clear()
        messages.reset()
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
    }

    override suspend fun stop() = lifecycle.withLock {
        stopWorker()
        sink = null
        messages.reset()
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED, accountId = account?.appId)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val recovery = synchronized(networkRecoveryLock) {
            networkRecoveryEnabled = false
            networkRecoveryProvider = null
            networkRecoveryGeneration++
            networkRecoveryObservedWorker = null
            networkRecovery.also { networkRecovery = null }
        }
        recovery?.cancel()
        worker?.cancel()
        worker = null
        sink = null
        account = null
        api = null
        verifiedBotUserIdentity = null
        directory.clear()
        messages.reset()
        scope.cancel()
        uploadTemporaryStore.cleanup()
        http.close()
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
    }

    override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult = sendText(request, passiveContextMessageId = null)

    override suspend fun sendWithContext(
        request: PlatformOutboundMessage,
        contextMessageId: String,
    ): PlatformDeliveryResult = sendText(request, passiveContextMessageId = contextMessageId)

    private suspend fun sendText(
        request: PlatformOutboundMessage,
        passiveContextMessageId: String?,
    ): PlatformDeliveryResult = outbound.withLock {
        val current = account ?: return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        val currentApi = api ?: return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        if (stateValue.value.phase != PlatformRuntimePhase.CONNECTED) return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        if (!validTarget(request.target, current) || request.segments.isEmpty()) return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
        if (request.segments.any { it !is AgentMessageSegment.Text && it !is AgentMessageSegment.Mention }) {
            return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        }
        val content = renderText(request.target, request.segments)
            ?: return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_SEGMENT)
        val reference = request.reference
        if (reference != null &&
            (reference.parentMessageId != null ||
                reference.route.copy(actorId = null) != request.target.copy(actorId = null))
        ) {
            return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
        }
        val nativeReferenceIndex = reference
            ?.takeIf { it.messageId != passiveContextMessageId }
            ?.let { messages.referenceIndex(request.target, it.messageId) }
        if (reference != null && reference.messageId != passiveContextMessageId && nativeReferenceIndex == null) {
            return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
        }
        if (passiveContextMessageId != null) {
            if (!messages.canReply(request.target, passiveContextMessageId)) {
                return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
            }
        } else {
            if (!knownTarget(request.target)) return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
            if (!isProactiveAllowed(currentApi, request.target)) return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        }
        if (!rateLimit(request.target)) return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        val replyReservation = passiveContextMessageId?.let { messages.reserveReply(request.target, it) }
        if (passiveContextMessageId != null && replyReservation == null) return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
        val payload = textPayload(content, passiveContextMessageId, replyReservation?.sequence, nativeReferenceIndex)
        callSend(currentApi, request.target, payload)
    }

    override suspend fun sendMedia(
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader,
    ): PlatformDeliveryResult = outbound.withLock {
        val current = account ?: return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        val currentApi = api ?: return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        if (stateValue.value.phase != PlatformRuntimePhase.CONNECTED) return@withLock failed(PlatformDeliveryFailure.NOT_CONNECTED)
        if (!validTarget(request.target, current) || !knownTarget(request.target)) {
            return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
        }
        val reference = request.reference
        if (reference != null &&
            (reference.parentMessageId != null ||
                reference.route.copy(actorId = null) != request.target.copy(actorId = null))
        ) {
            return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
        }
        val nativeReferenceIndex = reference
            ?.takeIf { it.messageId != contextMessageId }
            ?.let { messages.referenceIndex(request.target, it.messageId) }
        if (reference != null && reference.messageId != contextMessageId && nativeReferenceIndex == null) {
            return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
        }
        if (!messages.canReply(request.target, contextMessageId)) return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
        if (!hasRateLimit(request.target)) return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        val mediaSegments = request.segments.filter {
            it is AgentMessageSegment.Image || it is AgentMessageSegment.Audio || it is AgentMessageSegment.Video || it is AgentMessageSegment.File
        }
        if (mediaSegments.size != 1) return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        val mediaReference = when (val segment = mediaSegments.single()) {
            is AgentMessageSegment.Image -> segment.resource
            is AgentMessageSegment.Audio -> segment.resource
            is AgentMessageSegment.Video -> segment.resource
            is AgentMessageSegment.File -> segment.resource
            else -> return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        }
        if (mediaReference.scope?.copy(actorId = null) != request.target.copy(actorId = null) || !reader.isAuthorized(mediaReference)) {
            return@withLock failed(PlatformDeliveryFailure.INVALID_TARGET)
        }
        val fileType = mediaFileType(mediaSegments.single())
            ?: return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        val content = renderText(
            request.target,
            request.segments.filterNot { it === mediaSegments.single() },
            allowEmpty = true,
        ) ?: return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_SEGMENT)
        val maxBytes = maxMediaSize(fileType)
        val temporaryFile = try {
            uploadTemporaryStore.create()
        } catch (_: Exception) {
            return@withLock failed(PlatformDeliveryFailure.INTERNAL)
        }
        try {
            val copyResult = FileOutputStream(temporaryFile).use { output ->
                reader.copyMedia(mediaReference, output, maxBytes.toLong())
            }
            if (copyResult !is PlatformMediaReadResult.Copied || temporaryFile.length() !in 1..maxBytes.toLong() ||
                copyResult.sizeBytes != temporaryFile.length()
            ) {
                return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
            }
            if (stateValue.value.phase != PlatformRuntimePhase.CONNECTED || account?.appId != current.appId ||
                !validTarget(request.target, current) || !knownTarget(request.target) || !reader.isAuthorized(mediaReference) ||
                !messages.canReply(request.target, contextMessageId) ||
                reference?.takeIf { it.messageId != contextMessageId }
                    ?.let { messages.referenceIndex(request.target, it.messageId) } != nativeReferenceIndex
            ) return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
            if (!hasRateLimit(request.target)) return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
            val upload = try {
                uploadFile(currentApi, request.target, fileType, temporaryFile, temporaryFile.length(), mediaReference.displayName)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
            if (stateValue.value.phase != PlatformRuntimePhase.CONNECTED || account?.appId != current.appId ||
                !validTarget(request.target, current) || !knownTarget(request.target) || !reader.isAuthorized(mediaReference) ||
                !messages.canReply(request.target, contextMessageId) ||
                reference?.takeIf { it.messageId != contextMessageId }
                    ?.let { messages.referenceIndex(request.target, it.messageId) } != nativeReferenceIndex
            ) return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
            if (!rateLimit(request.target)) return@withLock failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
            val reservation = messages.reserveReply(request.target, contextMessageId)
                ?: return@withLock failed(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
            val payload = mediaPayload(content, upload, contextMessageId, reservation.sequence, nativeReferenceIndex)
            callSend(currentApi, request.target, payload)
        } finally {
            uploadTemporaryStore.delete(temporaryFile)
        }
    }

    override suspend fun copyMedia(
        reference: MediaResourceReference,
        destination: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult {
        val lease = leases.find(reference) ?: return PlatformMediaReadResult.NotFound
        if (maxBytes <= 0 || reference.scope == null || lease.reference.scope != reference.scope) return PlatformMediaReadResult.NotFound
        val url = try { URI(lease.url) } catch (_: Exception) { return PlatformMediaReadResult.Unsupported }
        if (!url.scheme.equals("https", true) || url.host.isNullOrBlank() || url.rawUserInfo != null || url.port !in setOf(-1, 443)) {
            return PlatformMediaReadResult.Unsupported
        }
        val request = okhttp3.Request.Builder().url(lease.url).get().build()
        return when (val result = http.download(request, destination, minOf(maxBytes, MAX_INBOUND_MEDIA_BYTES))) {
            is DownloadResult.Copied -> if (result.sizeBytes > 0) {
                PlatformMediaReadResult.Copied(
                    contentType = result.contentType?.takeIf(::safeContentType) ?: reference.mediaType,
                    sizeBytes = result.sizeBytes,
                    displayName = reference.displayName,
                )
            } else PlatformMediaReadResult.Failed
            DownloadResult.TooLarge -> PlatformMediaReadResult.TooLarge
            is DownloadResult.HttpFailure -> PlatformMediaReadResult.Failed
        }
    }

    private fun launchConnection(saved: QqOfficialAccount) {
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING, accountId = saved.appId)
        worker = scope.launch {
            val currentApi = apiFactory(saved)
            api = currentApi
            runConnection(saved, currentApi, persistBeforeReady = true)
        }
    }

    private suspend fun runConnection(
        saved: QqOfficialAccount,
        currentApi: QqOfficialApiClient,
        persistBeforeReady: Boolean,
    ) {
        var current = saved
        var accountCommitted = persistBeforeReady
        var attempts = 0
        var authRefreshes = 0
        var failureStage = QqOfficialLoginFailureStage.TOKEN_EXCHANGE
        var failureReported = false

        fun failState(reason: PlatformRuntimeFailureReason, retryable: Boolean) {
            if (!failureReported) {
                failureReported = true
                loginDiagnostics.failure(failureStage)
            }
            stateValue.value = failed(reason, retryable)
        }

        fun rejectChangedBotIdentity() {
            current = current.copy(sessionId = null, lastSequence = null)
            messages.reset()
            directory.clear()
            currentApi.invalidateToken()
            api?.invalidateToken()
            api = null
            if (accountCommitted) {
                val conflictStage = failureStage
                failureStage = QqOfficialLoginFailureStage.CREDENTIAL_STORE
                accountStore.write(current)
                account = current
                failureStage = conflictStage
            }
        }

        fun isTransientNetworkFailure(error: QqOfficialApiFailure): Boolean =
            error.kind == QqOfficialApiFailureKind.NETWORK || error.kind == QqOfficialApiFailureKind.TIMEOUT

        suspend fun waitForNetworkRetry(): Boolean {
            attempts++
            if (attempts > MAX_RECONNECT_ATTEMPTS) {
                failState(PlatformRuntimeFailureReason.CONNECTION, true)
                return false
            }
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING, accountId = current.appId)
            val backoffMillis = (RECONNECT_BASE_DELAY_MILLIS shl (attempts - 1).coerceAtMost(5))
                .coerceAtMost(MAX_RECONNECT_DELAY_MILLIS)
            val recovery = synchronized(networkRecoveryLock) {
                networkRecovery.takeIf { networkRecoveryEnabled }
            }
            if (recovery == null) delay(backoffMillis) else recovery.awaitBackoff(backoffMillis)
            return true
        }

        try {
            var token = ""
            var initialVerification: QqOfficialBotIdentity? = null
            while (initialVerification == null) {
                try {
                    failureStage = QqOfficialLoginFailureStage.TOKEN_EXCHANGE
                    token = currentApi.accessToken().value
                    failureStage = QqOfficialLoginFailureStage.CURRENT_BOT
                    initialVerification = currentApi.currentBot(token)
                } catch (e: QqOfficialApiFailure) {
                    if (!isTransientNetworkFailure(e)) throw e
                    if (!waitForNetworkRetry()) return
                }
            }
            var verified = requireNotNull(initialVerification)
            var verifiedUserId = verified.userId
            val previousIdentity = verifiedBotUserIdentity
            if (previousIdentity != null && previousIdentity.first == current.appId &&
                !QqOfficialGatewayChecks.sameVerifiedBotUser(previousIdentity.second, verified)
            ) {
                rejectChangedBotIdentity()
                failState(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                return
            }

            fun adoptVerification(next: QqOfficialBotIdentity): Boolean {
                if (next.appId != current.appId || next.botFlag == false) return false
                if (!QqOfficialGatewayChecks.sameVerifiedBotUser(verifiedUserId, next)) {
                    rejectChangedBotIdentity()
                    return false
                }
                verified = next
                verifiedUserId = next.userId
                return true
            }

            suspend fun refreshAuthentication(): Boolean {
                currentApi.invalidateToken()
                while (true) {
                    try {
                        failureStage = QqOfficialLoginFailureStage.TOKEN_EXCHANGE
                        token = currentApi.accessToken().value
                        failureStage = QqOfficialLoginFailureStage.CURRENT_BOT
                        val refreshed = currentApi.currentBot(token)
                        if (!adoptVerification(refreshed)) {
                            failState(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                            return false
                        }
                        authRefreshes++
                        return true
                    } catch (e: QqOfficialApiFailure) {
                        if (!isTransientNetworkFailure(e)) throw e
                        if (!waitForNetworkRetry()) return false
                    }
                }
            }

            if (verified.appId != current.appId || verified.botFlag == false) {
                failState(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                return
            }
            if (current.botName != verified.displayName) {
                current = current.copy(botName = verified.displayName)
                if (accountCommitted) {
                    failureStage = QqOfficialLoginFailureStage.CREDENTIAL_STORE
                    accountStore.write(current)
                    account = current
                }
            }
            while (true) {
                stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
                failureStage = QqOfficialLoginFailureStage.GATEWAY_REQUEST
                val gateway = try {
                    currentApi.gateway(token)
                } catch (e: QqOfficialApiFailure) {
                    if (e.httpStatus == 401 && authRefreshes < MAX_AUTH_REFRESHES) {
                        if (!refreshAuthentication()) return
                        delay(RECONNECT_BASE_DELAY_MILLIS)
                        continue
                    }
                    if (isTransientNetworkFailure(e)) {
                        if (!waitForNetworkRetry()) return
                        continue
                    }
                    throw e
                }
                val session = QqOfficialGatewaySession(current.appId, verified)
                failureStage = QqOfficialLoginFailureStage.WSS_CONNECTION
                try {
                    session.run(
                        gateway = gateway,
                        token = token,
                        priorSessionId = current.sessionId,
                        priorSequence = current.lastSequence,
                        onSequence = { sessionId, sequence ->
                            current = current.copy(sessionId = sessionId, lastSequence = sequence)
                            if (accountCommitted) {
                                failureStage = QqOfficialLoginFailureStage.CREDENTIAL_STORE
                                accountStore.write(current)
                                account = current
                                failureStage = QqOfficialLoginFailureStage.ONLINE_SESSION
                            }
                        },
                        onReady = { ready ->
                            current = current.copy(sessionId = ready.sessionId, lastSequence = ready.sequence)
                            failureStage = QqOfficialLoginFailureStage.CREDENTIAL_STORE
                            accountStore.write(current)
                            accountCommitted = true
                            account = current
                            api = currentApi
                            verifiedBotUserIdentity = current.appId to verified.userId
                            if (directory.snapshot().none { it.kind == PlatformDirectoryKind.BOT && it.id == current.appId }) {
                                messages.reset()
                            }
                            directory.activate(current.appId, current.botName)
                            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = current.appId)
                            synchronized(networkRecoveryLock) { networkRecovery?.clearPendingRestore() }
                            attempts = 0
                            authRefreshes = 0
                            failureStage = QqOfficialLoginFailureStage.ONLINE_SESSION
                        },
                        onEvent = { event -> dispatch(current, event) },
                        onStage = { failureStage = it },
                    )
                } catch (e: QqOfficialGatewayFailure) {
                    if (!e.retryable) {
                        failState(runtimeReason(e), false)
                        return
                    }
                    if (e.kind == QqOfficialGatewayFailureKind.AUTHENTICATION) {
                        if (authRefreshes >= MAX_AUTH_REFRESHES) {
                            failState(PlatformRuntimeFailureReason.AUTHENTICATION, false)
                            return
                        }
                        if (!refreshAuthentication()) return
                        delay(RECONNECT_BASE_DELAY_MILLIS)
                        continue
                    }
                    if (e.kind == QqOfficialGatewayFailureKind.NETWORK || e.kind == QqOfficialGatewayFailureKind.TIMEOUT) {
                        if (!waitForNetworkRetry()) return
                        continue
                    }
                    if (e.kind == QqOfficialGatewayFailureKind.PROTOCOL && e.retryable) {
                        if (!waitForNetworkRetry()) return
                        continue
                    }
                    failState(runtimeReason(e), e.retryable)
                    return
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: QqOfficialApiFailure) {
            failState(runtimeReason(e), e.kind == QqOfficialApiFailureKind.NETWORK || e.kind == QqOfficialApiFailureKind.TIMEOUT)
        } catch (e: QqOfficialGatewayFailure) {
            failState(runtimeReason(e), e.retryable)
        } catch (_: Exception) {
            failState(PlatformRuntimeFailureReason.INTERNAL, false)
        }
    }

    private suspend fun dispatch(current: QqOfficialAccount, event: QqOfficialGatewayEvent) {
        val targetSink = sink ?: return
        messages.observeSource(event.type, event.data)
        val envelope = messages.parse(event.type, event.data, current) ?: return
        try {
            targetSink.accept(envelope)
        } finally {
            messages.releaseMedia(envelope)
        }
    }

    private suspend fun uploadFile(
        currentApi: QqOfficialApiClient,
        target: MessageRoute,
        fileType: Int,
        file: File,
        sizeBytes: Long,
        name: String?,
    ): String? {
        if (!file.isFile || sizeBytes !in 1..maxMediaSize(fileType).toLong() || file.length() != sizeBytes) return null
        if (sizeBytes <= SMALL_UPLOAD_MAX_BYTES) {
            val bytes = file.readBytes()
            try {
                val payload = buildJsonObject {
                    put("file_type", fileType)
                    put("file_data", bytes.toByteString().base64())
                    put("srv_send_msg", false)
                    if (fileType == FILE_TYPE && !name.isNullOrBlank()) put("file_name", safeFileNameForUpload(name))
                }
                val response = if (target.scene == PlatformMessageScene.PRIVATE) currentApi.uploadC2C(target.conversationId, payload)
                else currentApi.uploadGroup(target.conversationId, payload)
                return response.string("file_info")?.takeIf { it.isNotBlank() && it.length <= MAX_FILE_INFO_CHARS }
            } finally {
                bytes.fill(0)
            }
        }
        return uploadChunkedFile(currentApi, target, fileType, file, sizeBytes, name)
    }

    private suspend fun uploadChunkedFile(
        currentApi: QqOfficialApiClient,
        target: MessageRoute,
        fileType: Int,
        file: File,
        sizeBytes: Long,
        name: String?,
    ): String? {
        val hashes = fileHashes(file, sizeBytes) ?: return null
        val preparePayload = buildJsonObject {
            put("file_type", fileType)
            if (fileType == FILE_TYPE && !name.isNullOrBlank()) put("file_name", safeFileNameForUpload(name))
            put("file_size", sizeBytes)
            put("md5", hashes.md5)
            put("sha1", hashes.sha1)
            put("md5_10m", hashes.md5FirstTenMegabytes)
        }
        val prepared = if (target.scene == PlatformMessageScene.PRIVATE) {
            currentApi.uploadPrepareC2C(target.conversationId, preparePayload)
        } else {
            currentApi.uploadPrepareGroup(target.conversationId, preparePayload)
        }
        val uploadId = prepared.string("upload_id")?.takeIf(::validOpaqueId) ?: return null
        val blockSize = prepared.long("block_size")?.takeIf { it in 1..MAX_UPLOAD_PART_BYTES.toLong() } ?: return null
        val parts = (prepared["parts"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { item ->
            val part = item as? JsonObject ?: return@mapNotNull null
            val index = part.long("index")?.takeIf { it in 1..MAX_UPLOAD_PARTS.toLong() }?.toInt() ?: return@mapNotNull null
            val url = part.string("presigned_url")?.let(::trustedPresignedUploadUrl) ?: return@mapNotNull null
            index to url
        } ?: return null
        if (parts.isEmpty() || parts.size > MAX_UPLOAD_PARTS || parts.map { it.first }.sorted() != (1..parts.size).toList()) return null
        if (parts.size.toLong() != (sizeBytes + blockSize - 1) / blockSize) return null

        val randomAccess = java.io.RandomAccessFile(file, "r")
        try {
            for ((partIndex, url) in parts.sortedBy { it.first }) {
                val offset = (partIndex - 1L) * blockSize
                val partLength = minOf(blockSize, sizeBytes - offset).toInt()
                if (partLength <= 0) return null
                val bytes = ByteArray(partLength)
                randomAccess.seek(offset)
                randomAccess.readFully(bytes)
                val md5 = try { digestHex("MD5", bytes) } catch (_: Exception) { return null }
                val request = Request.Builder()
                    .url(url)
                    .put(bytes.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
                    .header("Content-Type", "application/octet-stream")
                    .build()
                val putResult = try {
                    http.execute(request, maxResponseBytes = MAX_UPLOAD_RESPONSE_BYTES, timeoutSeconds = UPLOAD_PART_TIMEOUT_SECONDS)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    bytes.fill(0)
                    return null
                } finally {
                    bytes.fill(0)
                }
                if (putResult.statusCode !in 200..299) return null
                val finishPayload = buildJsonObject {
                    put("upload_id", uploadId)
                    put("part_index", partIndex)
                    put("block_size", partLength)
                    put("md5", md5)
                }
                val finish = if (target.scene == PlatformMessageScene.PRIVATE) {
                    currentApi.uploadPartFinishC2C(target.conversationId, finishPayload)
                } else {
                    currentApi.uploadPartFinishGroup(target.conversationId, finishPayload)
                }
                if (!businessSuccess(finish)) return null
            }
        } finally {
            randomAccess.close()
        }
        val completePayload = buildJsonObject { put("upload_id", uploadId) }
        val completed = if (target.scene == PlatformMessageScene.PRIVATE) {
            currentApi.uploadCompleteC2C(target.conversationId, completePayload)
        } else {
            currentApi.uploadCompleteGroup(target.conversationId, completePayload)
        }
        return completed.string("file_info")?.takeIf { it.isNotBlank() && it.length <= MAX_FILE_INFO_CHARS }
    }

    private fun fileHashes(file: File, sizeBytes: Long): QqOfficialFileHashes? = try {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val md5Ten = MessageDigest.getInstance("MD5")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                md5.update(buffer, 0, count)
                sha1.update(buffer, 0, count)
                val remaining = MD5_FIRST_TEN_BYTES - total
                if (remaining > 0) md5Ten.update(buffer, 0, minOf(count.toLong(), remaining).toInt())
                total += count
            }
            buffer.fill(0)
            if (total != sizeBytes) return null
        }
        val md5Value = md5.digest().toHexString()
        val md5First = if (sizeBytes > MD5_FIRST_TEN_BYTES) md5Ten.digest().toHexString() else md5Value
        QqOfficialFileHashes(md5Value, sha1.digest().toHexString(), md5First)
    } catch (_: Exception) {
        null
    }

    private fun trustedPresignedUploadUrl(raw: String): String? = try {
        val uri = URI(raw)
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val trustedHost = host.matches(Regex("^[a-z0-9-]+\\.cos\\.(?:accelerate|[a-z0-9-]+)\\.myqcloud\\.com$"))
        if (!uri.scheme.equals("https", true) || !trustedHost || uri.port !in setOf(-1, 443) ||
            uri.rawUserInfo != null || uri.rawQuery.isNullOrBlank() || uri.rawFragment != null
        ) null else raw
    } catch (_: Exception) {
        null
    }

    private fun businessSuccess(result: JsonObject): Boolean {
        val code = result.long("code")
        val errorCode = result.long("err_code")
        return (code == null || code == 0L) && (errorCode == null || errorCode == 0L)
    }

    private fun safeFileNameForUpload(value: String): String = value.trim().take(128).filterNot(Char::isISOControl).ifBlank { "file" }

    private data class QqOfficialFileHashes(
        val md5: String,
        val sha1: String,
        val md5FirstTenMegabytes: String,
    )

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    private fun digestHex(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm).digest(bytes).toHexString()

    private suspend fun isProactiveAllowed(currentApi: QqOfficialApiClient, target: MessageRoute): Boolean = try {
        val state = if (target.scene == PlatformMessageScene.PRIVATE) {
            currentApi.userInfo(target.conversationId)
        } else {
            currentApi.groupBotState(target.conversationId)
        }
        state.boolean("allow_proactive_msg") == true
    } catch (_: CancellationException) {
        throw CancellationException("Canceled")
    } catch (_: Exception) {
        false
    }

    private fun knownTarget(target: MessageRoute): Boolean {
        val entries = directory.snapshot()
        return when (target.scene) {
            PlatformMessageScene.PRIVATE -> entries.any {
                it.kind == PlatformDirectoryKind.USER && it.parentId == null && it.id == target.conversationId
            }
            PlatformMessageScene.GROUP -> entries.any {
                it.kind == PlatformDirectoryKind.GROUP && it.id == target.conversationId
            }
            else -> false
        }
    }

    private fun rateLimit(target: MessageRoute): Boolean = synchronized(lastSendByTarget) {
        val key = "${target.accountId}:${target.scene}:${target.conversationId}"
        val now = System.nanoTime()
        val last = lastSendByTarget[key]
        if (last != null && now - last < MIN_SEND_INTERVAL_NANOS) return@synchronized false
        lastSendByTarget[key] = now
        while (lastSendByTarget.size > MAX_RATE_KEYS) lastSendByTarget.remove(lastSendByTarget.keys.first())
        true
    }

    private fun hasRateLimit(target: MessageRoute): Boolean = synchronized(lastSendByTarget) {
        val key = "${target.accountId}:${target.scene}:${target.conversationId}"
        val last = lastSendByTarget[key]
        last == null || System.nanoTime() - last >= MIN_SEND_INTERVAL_NANOS
    }

    private fun renderText(
        target: MessageRoute,
        segments: List<AgentMessageSegment>,
        allowEmpty: Boolean = false,
    ): String? = QqOfficialOutboundTextRenderer.render(segments, allowEmpty)

    private fun textPayload(content: String, messageId: String?, sequence: Int?, referenceIndex: String?) = buildJsonObject {
        put("content", content)
        put("msg_type", 0)
        if (messageId != null) {
            put("msg_id", messageId)
            put("msg_seq", sequence ?: 1)
        }
        referenceIndex?.let { index ->
            put("message_reference", buildJsonObject { put("message_id", index) })
        }
    }

    private fun mediaPayload(content: String, fileInfo: String, messageId: String, sequence: Int, referenceIndex: String?) =
        buildJsonObject {
            put("content", content.ifBlank { " " })
            put("msg_type", 7)
            put("media", buildJsonObject { put("file_info", fileInfo) })
            put("msg_id", messageId)
            put("msg_seq", sequence)
            referenceIndex?.let { index ->
                put("message_reference", buildJsonObject { put("message_id", index) })
            }
        }

    private suspend fun callSend(currentApi: QqOfficialApiClient, target: MessageRoute, payload: JsonObject): PlatformDeliveryResult = try {
        val response = if (target.scene == PlatformMessageScene.PRIVATE) currentApi.sendC2C(target.conversationId, payload)
        else currentApi.sendGroup(target.conversationId, payload)
        val remoteMessageId = response.string("id")?.takeIf(::validOpaqueId)
        if (remoteMessageId != null) {
            messages.rememberOutboundMessage(
                target,
                remoteMessageId,
                (response["ext_info"] as? JsonObject)?.string("ref_idx"),
            )
        }
        PlatformDeliveryResult.Delivered(remoteMessageId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: QqOfficialApiFailure) {
        when {
            e.kind == QqOfficialApiFailureKind.NETWORK || e.kind == QqOfficialApiFailureKind.TIMEOUT ||
                e.httpStatus == null || e.httpStatus in 500..599 -> PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
            else -> failed(PlatformDeliveryFailure.MESSAGE_REJECTED)
        }
    } catch (_: Exception) {
        PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID)
    }

    private fun validTarget(target: MessageRoute, current: QqOfficialAccount): Boolean =
        target.channelId == PLATFORM_ID && target.accountId == current.appId &&
            target.installationIdentity == context.installationIdentity && validOpaqueId(target.conversationId) &&
            target.scene in setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP)

    private fun currentAccount() = account
    private fun currentApi() = api

    private suspend fun stopWorker() {
        stopNetworkRecoveryListener()
        worker?.cancel()
        worker?.join()
        worker = null
        api?.invalidateToken()
        leases.clear()
        outbound.withLock { uploadTemporaryStore.cleanup() }
    }

    private fun ensureNetworkRecoveryListener() {
        synchronized(networkRecoveryLock) {
            val provider = networkRecoveryProvider
            if (closed.get() || !networkRecoveryEnabled || provider == null || networkRecovery?.isActive == true) {
                return@synchronized
            }
            networkRecoveryGeneration++
            val generation = networkRecoveryGeneration
            val recovery = QqOfficialConnectionRecovery(scope, provider) {
                onNetworkRestored(generation)
            }
            networkRecovery = recovery
            recovery.start()
        }
    }

    private suspend fun stopNetworkRecoveryListener() {
        val recovery = synchronized(networkRecoveryLock) {
            networkRecoveryEnabled = false
            networkRecoveryGeneration++
            networkRecoveryObservedWorker = null
            networkRecovery.also { networkRecovery = null }
        }
        recovery?.stop()
    }

    private suspend fun onNetworkRestored(generation: Long) = lifecycle.withLock {
        val recovery = synchronized(networkRecoveryLock) {
            if (closed.get() || !networkRecoveryEnabled || networkRecoveryGeneration != generation) null
            else networkRecovery
        } ?: return@withLock

        val activeWorker = worker?.takeIf { it.isActive }
        if (activeWorker == null) {
            startSavedConnectionAfterNetworkRestore(recovery)
            return@withLock
        }

        val shouldObserve = synchronized(networkRecoveryLock) {
            if (networkRecoveryObservedWorker === activeWorker) false
            else {
                networkRecoveryObservedWorker = activeWorker
                true
            }
        }
        if (!shouldObserve) return@withLock

        activeWorker.invokeOnCompletion {
            scope.launch {
                lifecycle.withLock {
                    val currentRecovery = synchronized(networkRecoveryLock) {
                        if (networkRecoveryObservedWorker === activeWorker) networkRecoveryObservedWorker = null
                        if (closed.get() || !networkRecoveryEnabled || networkRecoveryGeneration != generation ||
                            worker !== activeWorker
                        ) {
                            null
                        } else {
                            networkRecovery
                        }
                    } ?: return@withLock
                    startSavedConnectionAfterNetworkRestore(currentRecovery)
                }
            }
        }
    }

    private fun startSavedConnectionAfterNetworkRestore(recovery: QqOfficialConnectionRecovery) {
        val current = account ?: return
        val currentState = stateValue.value
        if (!currentState.allowsQqNetworkRecovery(current.appId)) return
        val saved = try {
            accountStore.read()
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            null
        } ?: return
        if (saved.appId != current.appId || saved.appId != currentState.accountId) return
        if (!recovery.consumePendingRestore()) return
        account = saved
        launchConnection(saved)
    }

    private fun ensureOpen() {
        if (closed.get()) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
    }

    private fun failed(reason: PlatformDeliveryFailure) = PlatformDeliveryResult.Failed(reason, retryable = false)

    private fun failed(reason: PlatformRuntimeFailureReason, retryable: Boolean) = PlatformRuntimeState(
        phase = PlatformRuntimePhase.FAILED,
        accountId = account?.appId,
        failure = PlatformRuntimeFailure(reason, retryable),
    )

    private fun runtimeReason(e: QqOfficialApiFailure): PlatformRuntimeFailureReason = when (e.kind) {
        QqOfficialApiFailureKind.AUTHENTICATION, QqOfficialApiFailureKind.ACCESS_DENIED -> PlatformRuntimeFailureReason.AUTHENTICATION
        QqOfficialApiFailureKind.NETWORK, QqOfficialApiFailureKind.TIMEOUT -> PlatformRuntimeFailureReason.CONNECTION
        else -> PlatformRuntimeFailureReason.PROTOCOL
    }

    private fun runtimeReason(e: QqOfficialGatewayFailure): PlatformRuntimeFailureReason = when (e.kind) {
        QqOfficialGatewayFailureKind.AUTHENTICATION -> PlatformRuntimeFailureReason.AUTHENTICATION
        QqOfficialGatewayFailureKind.NETWORK, QqOfficialGatewayFailureKind.TIMEOUT -> PlatformRuntimeFailureReason.CONNECTION
        else -> PlatformRuntimeFailureReason.PROTOCOL
    }

    private fun mediaFileType(segment: AgentMessageSegment): Int? {
        val mediaType = when (segment) {
            is AgentMessageSegment.Image -> segment.resource.mediaType
            is AgentMessageSegment.Video -> segment.resource.mediaType
            is AgentMessageSegment.Audio -> segment.resource.mediaType
            is AgentMessageSegment.File -> return FILE_TYPE
            else -> return null
        }.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when {
            segment is AgentMessageSegment.Image && mediaType in IMAGE_MEDIA_TYPES -> IMAGE_TYPE
            segment is AgentMessageSegment.Video && mediaType == "video/mp4" -> VIDEO_TYPE
            segment is AgentMessageSegment.Audio && mediaType in VOICE_MEDIA_TYPES -> VOICE_TYPE
            else -> null
        }
    }

    private fun maxMediaSize(fileType: Int): Int = when (fileType) {
        IMAGE_TYPE -> MAX_IMAGE_BYTES
        VIDEO_TYPE -> MAX_VIDEO_BYTES
        VOICE_TYPE -> MAX_VOICE_BYTES
        FILE_TYPE -> MAX_FILE_BYTES
        else -> 0
    }

    companion object {
        const val PLATFORM_ID = "qq-official"
        const val IMAGE_TYPE = 1
        const val VIDEO_TYPE = 2
        const val VOICE_TYPE = 3
        const val FILE_TYPE = 4
        const val SMALL_UPLOAD_MAX_BYTES = 5 * 1024 * 1024
        const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
        const val MAX_VIDEO_BYTES = 30 * 1024 * 1024
        const val MAX_VOICE_BYTES = 20 * 1024 * 1024
        const val MAX_FILE_BYTES = 32 * 1024 * 1024
        const val MAX_UPLOAD_PART_BYTES = 8 * 1024 * 1024
        const val MAX_UPLOAD_PARTS = 128
        const val MAX_UPLOAD_RESPONSE_BYTES = 64 * 1024
        const val UPLOAD_PART_TIMEOUT_SECONDS = 120L
        const val HASH_BUFFER_BYTES = 64 * 1024
        const val MD5_FIRST_TEN_BYTES = 10_002_432L
        const val MAX_FILE_INFO_CHARS = 32 * 1024
        const val MAX_INBOUND_MEDIA_BYTES = 100L * 1024 * 1024
        const val MAX_OUTBOUND_TEXT_CHARS = 4_000
        const val MAX_RECONNECT_ATTEMPTS = 6
        const val MAX_AUTH_REFRESHES = 1
        const val RECONNECT_BASE_DELAY_MILLIS = 1_000L
        const val MAX_RECONNECT_DELAY_MILLIS = 30_000L
        const val MIN_SEND_INTERVAL_NANOS = 500_000_000L
        const val MAX_RATE_KEYS = 1_024
        val MEDIA_AND_TEXT_SEGMENTS = setOf(
            PlatformSegmentType.TEXT,
            PlatformSegmentType.IMAGE,
            PlatformSegmentType.AUDIO,
            PlatformSegmentType.VIDEO,
            PlatformSegmentType.FILE,
        )
        val PRIVATE_SEGMENTS = MEDIA_AND_TEXT_SEGMENTS
        val GROUP_SEGMENTS = MEDIA_AND_TEXT_SEGMENTS
        private val IMAGE_MEDIA_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp")
        private val VOICE_MEDIA_TYPES = setOf("audio/silk", "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/ogg")
        val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String): Long? {
    val value = this[key] as? kotlinx.serialization.json.JsonPrimitive ?: return null
    if (value.isString) return value.content.toLongOrNull()
    return value.longOrNull
}
private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)
    ?.takeUnless { it.isString }
    ?.booleanOrNull
private fun safeContentType(value: String): Boolean = value.length in 3..128 && value.contains('/') && value.none(Char::isISOControl)

internal object QqOfficialOutboundTextRenderer {
    fun render(
        segments: List<AgentMessageSegment>,
        allowEmpty: Boolean = false,
    ): String? = buildString {
        for (segment in segments) when (segment) {
            is AgentMessageSegment.Text -> append(segment.value)
            is AgentMessageSegment.Mention -> return null
            else -> return null
        }
        if (length > MAX_TEXT_CHARS || (!allowEmpty && isBlank())) return null
    }

    private const val MAX_TEXT_CHARS = 4_000
}
