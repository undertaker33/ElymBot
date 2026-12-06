package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformQrMatrix
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PluginEntrypoint
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.QqAutoLoginSettingsHandle
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import com.elymbot.core.contract.QqInboundCandidateObservationSink
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsHandle
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.MessageReference
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal class QqStartupProgressTracker {
    private var generation = 0L
    private var progressPercent: Int? = null

    @Synchronized
    fun begin(): Long {
        generation += 1
        progressPercent = PREPARATION_START_PERCENT
        return generation
    }

    @Synchronized
    fun report(attempt: Long, candidatePercent: Int): Int? {
        if (attempt != generation) return null
        val current = progressPercent ?: return null
        val next = maxOf(current, candidatePercent.coerceIn(PREPARATION_START_PERCENT, COMPLETE_PERCENT))
        progressPercent = next
        return next
    }

    @Synchronized
    fun reportGuestSample(attempt: Long, guestPercent: Int?): Int? {
        if (attempt != generation) return null
        val current = progressPercent ?: return null
        val candidate = guestPercent?.let(::mapGuestProgress) ?: current
        val next = maxOf(current, candidate)
        progressPercent = next
        return next
    }

    @Synchronized
    fun current(attempt: Long): Int? = progressPercent.takeIf { attempt == generation }

    @Synchronized
    fun currentAttempt(): Long? = generation.takeIf { progressPercent != null }

    @Synchronized
    fun isCurrent(attempt: Long): Boolean = attempt == generation && progressPercent != null

    @Synchronized
    fun invalidate(attempt: Long? = null) {
        if (attempt == null || attempt == generation) {
            generation += 1
            progressPercent = null
        }
    }

    companion object {
        const val PREPARATION_START_PERCENT = 5
        const val GUEST_START_PERCENT = 55
        const val CONNECTING_PERCENT = 95
        const val COMPLETE_PERCENT = 100

        fun mapGuestProgress(progressPercent: Int): Int = GUEST_START_PERCENT +
            (progressPercent.coerceIn(0, 100) * (CONNECTING_PERCENT - GUEST_START_PERCENT) / 100)
    }
}

/** Public no-argument entrypoint declared by the signed QQ plugin package. */
class QqPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = QqPlatformPluginHandleImpl(context)
}

internal class QqPlatformPluginHandleImpl(
    context: PluginHostContext,
    resourceLoader: ClassLoader = QqPlatformPluginHandleImpl::class.java.classLoader
        ?: ClassLoader.getSystemClassLoader(),
    private val runtimeAssetPreparationOverride: (suspend () -> Unit)? = null,
    private val oneBotServerStartOverride: (() -> Unit)? = null,
    private val loginApiOverride: QqNapCatLoginApi? = null,
    private val oneBotPortOverride: Int? = null,
) : PlatformPluginHandle, QqPlatformSettingsHandle, QqPlatformCommandSettingsHandle, QqAutoLoginSettingsHandle {
    private val dataDirectory = context.dataDirectory.canonicalFile
    private val assets = QqRuntimeAssets(dataDirectory, resourceLoader)
    private val settingsStore = QqPlatformSettingsStore(dataDirectory)
    private val loginApi = loginApiOverride ?: QqNapCatLoginApi(assets.runtimeSecretFile())
    private val mediaSources = QqMediaSourceRegistry()
    private val operationMutex = Mutex()
    private val managementCommandHandler = QqManagementCommandHandler(
        settingsStore = settingsStore,
        operationMutex = operationMutex,
        isCurrentAccount = ::isCurrentAccount,
    )
    private val inboundAdapter = QqOneBotInboundAdapter(
        mediaSources = mediaSources,
        commandHandler = managementCommandHandler,
        currentSettingsProvider = { settingsStore.settings.value.settings },
        currentCommandSettingsProvider = { settingsStore.commandSettings.value.settings },
        commandReplySender = ::sendManagementReply,
    )
    private val backfillBridge = QqOneBotBackfillBridge(
        historyClient = QqOneBotHistoryClient { action, params ->
            oneBotServer?.sendAction(action, params) ?: QqOneBotActionResult.NotConnected
        },
        inboundAdapter = inboundAdapter,
        currentSettingsProvider = { settingsStore.settings.value.settings },
        currentAccountProvider = { mutableState.value.accountId?.takeIf(::isCurrentAccount) },
    )
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val replayWakeups = Channel<Unit>(Channel.CONFLATED)
    private val qrChallengeLock = Any()
    private val startupStateLock = Any()
    private val historyBackfillLock = Any()
    private val startupProgress = QqStartupProgressTracker()
    private val closed = AtomicBoolean(false)
    private val mutableState = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))

    @Volatile
    private var runtimeHost: PlatformRuntimeHost? = null

    @Volatile
    private var manualLoginWaitGeneration: Long? = null

    private var nextManualLoginWaitGeneration = 0L

    @Volatile
    private var activeInboundSink: PlatformInboundSink? = null

    @Volatile
    private var guestProcess: PlatformGuestProcess? = null

    @Volatile
    private var oneBotServer: QqOneBotReverseWebSocketServer? = null

    @Volatile
    private var monitorJob: Job? = null

    @Volatile
    private var stashReplayJob: Job? = null

    @Volatile
    private var historyBackfillJob: Job? = null

    @Volatile
    private var historyBackfillKey: String? = null

    @Volatile
    private var cachedQrContent: String? = null

    @Volatile
    private var cachedQrMatrix: PlatformQrMatrix? = null

    override val platformId: String = QQ_PLATFORM_ID
    override val toolSources: List<com.elymbot.core.contract.ToolSource> = emptyList()
    override val state: StateFlow<PlatformRuntimeState> = mutableState.asStateFlow()
    override val settings: StateFlow<QqPlatformSettingsSnapshot> = settingsStore.settings
    override val commandSettings: StateFlow<QqPlatformCommandSettingsSnapshot> = settingsStore.commandSettings
    override val autoLoginSettings: StateFlow<QqAutoLoginSettingsSnapshot> = settingsStore.autoLoginSettings

    override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) {
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            this.runtimeHost = runtimeHost
            this.activeInboundSink = inboundSink
            if (guestProcess?.isAlive == true) return@withLock
            if (!settingsStore.autoLoginSettings.value.enabled) {
                manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                return@withLock
            }
            manualLoginWaitGeneration = null
            startGuestWithFailureHandlingLocked(runtimeHost)
        }
    }

    override suspend fun refreshLogin() {
        val requestedManualLoginWaitGeneration = manualLoginWaitGeneration
        var startedForManualLogin = false
        var activeAttempt: Long? = null
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            if (guestProcess?.isAlive != true) {
                if (requestedManualLoginWaitGeneration == null ||
                    requestedManualLoginWaitGeneration != manualLoginWaitGeneration ||
                    mutableState.value.phase != PlatformRuntimePhase.WAITING_FOR_LOGIN
                ) {
                    throw IllegalStateException("QQ runtime is not waiting for manual login")
                }
                val host = runtimeHost ?: throw IllegalStateException("QQ runtime host is unavailable")
                manualLoginWaitGeneration = null
                startGuestWithFailureHandlingLocked(host)
                startedForManualLogin = true
            } else {
                activeAttempt = startupProgress.currentAttempt()
            }
        }
        if (startedForManualLogin) return
        val attempt = activeAttempt ?: return
        clearQrChallengeCache()
        inboundAdapter.clearStashes()
        synchronized(startupStateLock) {
            if (!startupProgress.isCurrent(attempt) || guestProcess?.isAlive != true) return
            mutableState.value = mutableState.value.copy(accountId = null, loginChallenge = null)
        }
        loginApi.refreshQr()
        if (startupProgress.isCurrent(attempt) && guestProcess?.isAlive == true) {
            refreshObservedLoginState(attempt)
        }
    }

    override suspend fun stop() {
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            stopGuestLocked()
        }
    }

    override suspend fun reconnect() {
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            val host = runtimeHost ?: throw IllegalStateException("QQ runtime has not been started")
            try {
                stopGuestLocked()
                startGuestLocked(host)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { stopGuestLocked() }
                throw cancelled
            } catch (failure: Exception) {
                cleanupAfterFailure()
                synchronized(startupStateLock) {
                    if (!closed.get()) {
                        mutableState.value = PlatformRuntimeState(
                            phase = PlatformRuntimePhase.FAILED,
                            failure = PlatformRuntimeFailure(
                                if (failure is QqRuntimePreparationException) {
                                    PlatformRuntimeFailureReason.ASSET_PREPARATION
                                } else {
                                    PlatformRuntimeFailureReason.STARTUP
                                },
                                retryable = true,
                            ),
                        )
                    }
                }
                throw failure
            }
        }
    }

    override suspend fun logout() {
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            inboundAdapter.clearStashes()
            val host = runtimeHost ?: return@withLock
            if (guestProcess?.isAlive != true) return@withLock

            stopGuestLocked()
            loginApi.invalidateCredential()
            delay(LOGOUT_RESTART_DELAY_MILLIS)
            try {
                startGuestLocked(host)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { stopGuestLocked() }
                throw cancelled
            } catch (failure: Exception) {
                cleanupAfterFailure()
                synchronized(startupStateLock) {
                    if (!closed.get()) {
                        mutableState.value = PlatformRuntimeState(
                            phase = PlatformRuntimePhase.FAILED,
                            failure = PlatformRuntimeFailure(
                                if (failure is QqRuntimePreparationException) {
                                    PlatformRuntimeFailureReason.ASSET_PREPARATION
                                } else {
                                    PlatformRuntimeFailureReason.STARTUP
                                },
                                retryable = true,
                            ),
                        )
                    }
                }
                throw IOException("QQ logout restart failed", failure)
            }

            repeat(LOGOUT_STATUS_ATTEMPTS) {
                delay(LOGOUT_STATUS_INTERVAL_MILLIS)
                val login = try {
                    loginApi.status()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (guestProcess?.isAlive == true && login != null && !login.isLoggedIn) {
                    val attempt = startupProgress.currentAttempt() ?: return@withLock
                    val challenge = loginChallenge(login.qrContent)
                    readProgress(attempt)
                    synchronized(startupStateLock) {
                        if (!startupProgress.isCurrent(attempt)) return@withLock
                        val currentProgress = if (challenge != null) {
                            reportStartupProgress(attempt, QqStartupProgressTracker.COMPLETE_PERCENT)
                        } else {
                            startupProgress.current(attempt)
                        } ?: return@withLock
                        mutableState.value = PlatformRuntimeState(
                            phase = PlatformRuntimePhase.WAITING_FOR_LOGIN,
                            progressPercent = currentProgress,
                            loginChallenge = challenge,
                        )
                    }
                    return@withLock
                }
            }
            throw IOException("QQ logout could not be confirmed after runtime restart")
        }
    }

    override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
        val destination = parseTarget(request.target)
            ?: return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        val unsupportedSegment = request.segments.any { it !is AgentMessageSegment.Text }
        if (unsupportedSegment) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, retryable = false)
        }
        val text = request.segments.filterIsInstance<AgentMessageSegment.Text>().joinToString("") { it.value }
        if (text.isBlank() && request.reference == null) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.MESSAGE_REJECTED, retryable = false)
        }
        val reference = request.reference?.takeIf { isSameRoute(it.route, request.target) }
        return deliverQqTextChunks(text, includeReplyReference = reference != null) { chunk, includeReference ->
            val message = buildJsonArray {
                if (includeReference) {
                    reference?.let { replyReference ->
                        add(buildJsonObject {
                            put("type", "reply")
                            put("data", buildJsonObject { put("id", replyReference.messageId) })
                        })
                    }
                }
                if (chunk.isNotEmpty()) {
                    add(buildJsonObject {
                        put("type", "text")
                        put("data", buildJsonObject { put("text", chunk) })
                    })
                }
            }
            val params = buildJsonObject {
                when (destination) {
                    is QqOutboundTarget.Private -> put("user_id", destination.id)
                    is QqOutboundTarget.Group -> put("group_id", destination.id)
                }
                put("message", message)
            }
            when (val result = oneBotServer?.sendAction(destination.action, params)
                ?: QqOneBotActionResult.NotConnected
            ) {
                QqOneBotActionResult.NotConnected ->
                    PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = true)
                QqOneBotActionResult.Unknown ->
                    PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
                is QqOneBotActionResult.Response -> result.json.toQqDeliveryResult()
            }
        }
    }

    private suspend fun sendManagementReply(
        event: OneBotInboundEvent,
        text: String,
    ): PlatformDeliveryResult {
        val target = event.message.target
            ?: return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        return send(
            PlatformOutboundMessage(
                target = target,
                segments = listOf(AgentMessageSegment.Text(text)),
            ),
        )
    }

    override suspend fun copyMedia(
        reference: com.elymbot.core.contract.MediaResourceReference,
        destination: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult = withContext(Dispatchers.IO) {
        val source = mediaSources.find(reference.resourceId) ?: return@withContext PlatformMediaReadResult.NotFound
        assets.copyMedia(source, destination, maxBytes) { resolveOneBotImage(source) }
    }

    private suspend fun resolveOneBotImage(source: OneBotMediaSource): OneBotMediaSource? {
        val fileToken = source.fileToken?.takeIf(String::isNotBlank) ?: return null
        val result = oneBotServer?.sendAction(
            action = "get_image",
            params = buildJsonObject { put("file", fileToken) },
        ) as? QqOneBotActionResult.Response ?: return null
        val response = result.json
        if ((response["status"] as? JsonPrimitive)?.contentOrNull != "ok" ||
            (response["retcode"] as? JsonPrimitive)?.contentOrNull != "0"
        ) return null
        val data = response["data"] as? JsonObject ?: return null
        val resolvedFile = (data["file"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        val resolvedUrl = (data["url"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        if (resolvedFile == null && resolvedUrl == null) return null
        return source.copy(
            fileToken = resolvedFile ?: source.fileToken,
            downloadUrl = resolvedUrl ?: source.downloadUrl,
        )
    }

    override suspend fun updateSettings(
        expectedRevision: Long,
        settings: QqPlatformSettings,
    ): QqPlatformSettingsUpdateResult {
        if (closed.get()) return QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.STORE_UNAVAILABLE)
        val result = settingsStore.updateSettings(expectedRevision, settings)
        if (result is QqPlatformSettingsUpdateResult.Saved) wakeStashReplayIfPending()
        return result
    }

    override suspend fun updateCommandSettings(
        expectedRevision: Long,
        settings: QqPlatformCommandSettings,
    ): QqPlatformCommandSettingsUpdateResult {
        if (closed.get()) return QqPlatformCommandSettingsUpdateResult.Rejected
        val result = settingsStore.updateCommandSettings(expectedRevision, settings)
        if (result is QqPlatformCommandSettingsUpdateResult.Saved) wakeStashReplayIfPending()
        return result
    }

    override suspend fun updateAutoLogin(
        enabled: Boolean,
        expectedRevision: Long,
    ): QqAutoLoginSettingsUpdateResult = if (closed.get()) {
        QqAutoLoginSettingsUpdateResult.Rejected(
            com.elymbot.core.contract.QqAutoLoginSettingsRejection.STORE_UNAVAILABLE,
        )
    } else {
        settingsStore.updateAutoLogin(enabled, expectedRevision)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        inboundAdapter.clearStashes()
        synchronized(startupStateLock) {
            startupProgress.invalidate()
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPING)
        }
        manualLoginWaitGeneration = null
        oneBotServer?.close()
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        cleanupScope.launch {
            operationMutex.withLock {
                monitorJob?.cancelAndJoin()
                monitorJob = null
                stashReplayJob?.cancelAndJoin()
                stashReplayJob = null
                oneBotServer?.close()
                oneBotServer = null
                guestProcess?.let { process ->
                    guestProcess = null
                    try {
                        process.stop()
                    } catch (_: Exception) {
                        // The plugin is closing; the host process handle owns the final shutdown boundary.
                    }
                }
                runtimeScope.cancel()
                clearQrChallengeCache()
                synchronized(startupStateLock) {
                    mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
                }
            }
            cleanupScope.cancel()
        }
    }

    private suspend fun launchGuest(host: PlatformRuntimeHost) {
        val process = host.launchGuest(assets.rootfsRelativePath, assets.guestEntryPath)
        if (closed.get()) {
            process.stop()
            throw CancellationException("QQ plugin installation closed during startup")
        }
        guestProcess = process
    }

    private suspend fun startGuestLocked(host: PlatformRuntimeHost) {
        manualLoginWaitGeneration = null
        val attempt = synchronized(startupStateLock) {
            check(!closed.get()) { "QQ plugin installation is closed" }
            val currentAttempt = startupProgress.begin()
            mutableState.value = PlatformRuntimeState(
                phase = PlatformRuntimePhase.PREPARING,
                progressPercent = QqStartupProgressTracker.PREPARATION_START_PERCENT,
            )
            currentAttempt
        }
        oneBotServer?.close()
        oneBotServer = null
        val preparationOverride = runtimeAssetPreparationOverride
        if (preparationOverride == null) {
            withContext(Dispatchers.IO) { assets.prepare { progress -> reportStartupProgress(attempt, progress) } }
        } else {
            preparationOverride()
        }
        currentCoroutineContext().ensureActive()
        check(!closed.get()) { "QQ plugin installation is closed" }
        reportStartupProgress(attempt, 50)
        val serverStartOverride = oneBotServerStartOverride
        if (serverStartOverride == null) ensureOneBotServer(attempt) else serverStartOverride()
        assets.resetGuestProgress()
        val guestStartProgress = reportStartupProgress(attempt, QqStartupProgressTracker.GUEST_START_PERCENT)
            ?: throw CancellationException("QQ runtime startup attempt is no longer active")
        synchronized(startupStateLock) {
            if (!startupProgress.isCurrent(attempt)) {
                throw CancellationException("QQ runtime startup attempt is no longer active")
            }
            mutableState.value = PlatformRuntimeState(
                phase = PlatformRuntimePhase.STARTING,
                progressPercent = maxOf(guestStartProgress, startupProgress.current(attempt) ?: guestStartProgress),
            )
        }
        launchGuest(host)
        currentCoroutineContext().ensureActive()
        startMonitor(attempt)
        startStashReplay()
        wakeStashReplayIfPending()
    }

    private fun ensureOneBotServer(attempt: Long) {
        if (oneBotServer?.isConnected == true || oneBotServer != null) return
        if (activeInboundSink == null) throw IllegalStateException("QQ inbound sink is unavailable")
        val server = if (oneBotPortOverride == null) {
            QqOneBotReverseWebSocketServer(
                onEvent = ::acceptOneBotPayload,
                onConnectionChanged = { connected -> onOneBotConnectionChanged(attempt, connected) },
                token = assets.oneBotToken(),
            )
        } else {
            QqOneBotReverseWebSocketServer(
                onEvent = ::acceptOneBotPayload,
                onConnectionChanged = { connected -> onOneBotConnectionChanged(attempt, connected) },
                token = assets.oneBotToken(),
                port = oneBotPortOverride,
            )
        }
        server.start(runtimeScope)
        oneBotServer = server
    }

    internal suspend fun acceptOneBotPayload(payload: String) {
        val sink = activeInboundSink ?: return
        try {
            inboundAdapter.accept(
                payload = payload,
                configuration = settings.value.settings,
                sink = sink,
                candidateObservationSink = sink as? QqInboundCandidateObservationSink,
                verifiedAccountIdProvider = {
                    if (activeInboundSink !== sink) {
                        null
                    } else {
                        mutableState.value.accountId?.takeIf(::isCurrentAccount)
                    }
                },
            )
        } finally {
            wakeStashReplayIfPending()
        }
    }

    private fun startStashReplay() {
        if (stashReplayJob?.isActive == true) return
        stashReplayJob = runtimeScope.launch {
            while (currentCoroutineContext().isActive && !closed.get()) {
                replayWakeups.receive()
                while (currentCoroutineContext().isActive && !closed.get()) {
                    val sink = activeInboundSink ?: break
                    try {
                        inboundAdapter.releaseReady(settings.value.settings, sink)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Rejected or failed host acceptance releases its event reservation; keep watching other stashes.
                    }
                    if (!inboundAdapter.hasPendingStash()) break
                    delay(STASH_REPLAY_POLL_INTERVAL_MILLIS)
                }
            }
        }
    }

    private fun wakeStashReplayIfPending() {
        if (inboundAdapter.hasPendingStash()) replayWakeups.trySend(Unit)
    }

    private fun startMonitor(attempt: Long) {
        monitorJob?.cancel()
        monitorJob = runtimeScope.launch {
            monitorRuntime(attempt)
        }
    }

    private fun scheduleHistoryBackfill(attempt: Long, accountId: String) {
        val server = oneBotServer?.takeIf { it.isConnected } ?: return
        if (!isCurrentAccount(accountId)) return
        val key = "$attempt:${server.connectionRevision}:$accountId"
        synchronized(historyBackfillLock) {
            if (historyBackfillKey == key) return
            historyBackfillJob?.cancel()
            historyBackfillKey = key
            historyBackfillJob = runtimeScope.launch {
                try {
                    backfillBridge.pullConnectedAccount(
                        connectedAccountId = accountId,
                        scopeProvider = runtimeHost as? PlatformHistoryScopeProvider,
                        inboundSink = activeInboundSink,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Backfill is best-effort; the live stream remains active and host authorization is rechecked per item.
                }
            }
        }
    }

    private fun cancelHistoryBackfill() {
        synchronized(historyBackfillLock) {
            historyBackfillKey = null
            historyBackfillJob?.cancel()
            historyBackfillJob = null
        }
    }

    private suspend fun monitorRuntime(attempt: Long) {
        while (currentCoroutineContext().isActive && !closed.get() && startupProgress.isCurrent(attempt)) {
            val process = guestProcess
            if (process == null || !process.isAlive) {
                operationMutex.withLock {
                    synchronized(startupStateLock) {
                        if (!startupProgress.isCurrent(attempt)) return@withLock
                        startupProgress.invalidate(attempt)
                        inboundAdapter.clearStashes()
                        mutableState.value = PlatformRuntimeState(
                            phase = PlatformRuntimePhase.FAILED,
                            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.STARTUP, retryable = true),
                        )
                    }
                }
                return
            }
            readProgress(attempt)
            if (!startupProgress.isCurrent(attempt)) return
            if (loginApi.isReachable()) {
                try {
                    val login = loginApi.status()
                    val verifiedAccount = resolveOneBotAccount(login)
                    val challenge = if (login.isLoggedIn) {
                        clearQrChallengeCache()
                        null
                    } else {
                        loginChallenge(login.qrContent)
                    }
                    operationMutex.withLock {
                        synchronized(startupStateLock) {
                            if (!startupProgress.isCurrent(attempt)) return@withLock
                            val accountId = verifiedAccount?.takeIf(::isCurrentOneBotAccount)?.accountId
                            clearStashesForAccountChange(login.isLoggedIn, accountId)
                            val currentProgress = when {
                                accountId != null || challenge != null ->
                                    reportStartupProgress(attempt, QqStartupProgressTracker.COMPLETE_PERCENT)
                                login.isLoggedIn ->
                                    reportStartupProgress(attempt, QqStartupProgressTracker.CONNECTING_PERCENT)
                                else -> startupProgress.current(attempt)
                            } ?: return@withLock
                            mutableState.value = PlatformRuntimeState(
                                phase = when {
                                    accountId != null -> PlatformRuntimePhase.CONNECTED
                                    login.isLoggedIn -> PlatformRuntimePhase.CONNECTING
                                    login.qrContent != null -> PlatformRuntimePhase.WAITING_FOR_LOGIN
                                    else -> PlatformRuntimePhase.STARTING
                                },
                                progressPercent = currentProgress,
                                accountId = accountId,
                                loginChallenge = challenge,
                            )
                        }
                    }
                    mutableState.value.accountId?.takeIf(::isCurrentAccount)?.let { accountId ->
                        scheduleHistoryBackfill(attempt, accountId)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    operationMutex.withLock {
                        synchronized(startupStateLock) {
                            if (!startupProgress.isCurrent(attempt)) return@withLock
                            inboundAdapter.clearStashes()
                            val currentProgress = startupProgress.current(attempt) ?: return@withLock
                            val connected = oneBotServer?.isConnected == true
                            if (connected) reportStartupProgress(attempt, QqStartupProgressTracker.CONNECTING_PERCENT)
                            mutableState.value = mutableState.value.copy(
                                phase = if (connected) PlatformRuntimePhase.CONNECTING else PlatformRuntimePhase.STARTING,
                                progressPercent = maxOf(
                                    mutableState.value.progressPercent ?: 0,
                                    startupProgress.current(attempt) ?: currentProgress,
                                ),
                                accountId = null,
                                loginChallenge = null,
                                failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
                            )
                        }
                    }
                }
            } else {
                operationMutex.withLock {
                    synchronized(startupStateLock) {
                        if (!startupProgress.isCurrent(attempt)) return@withLock
                        clearQrChallengeCache()
                        inboundAdapter.clearStashes()
                        mutableState.value = mutableState.value.copy(
                            phase = PlatformRuntimePhase.STARTING,
                            progressPercent = maxOf(
                                mutableState.value.progressPercent ?: 0,
                                startupProgress.current(attempt) ?: return@withLock,
                            ),
                            accountId = null,
                            loginChallenge = null,
                        )
                    }
                }
            }
            delay(LOGIN_POLL_INTERVAL_MILLIS)
        }
    }

    private suspend fun refreshObservedLoginState(attempt: Long) {
        if (!loginApi.isReachable()) throw IOException("NapCat login service is not available")
        val login = loginApi.status()
        val verifiedAccount = resolveOneBotAccount(login)
        val challenge = if (login.isLoggedIn) {
            clearQrChallengeCache()
            null
        } else {
            loginChallenge(login.qrContent)
        }
        operationMutex.withLock {
            synchronized(startupStateLock) {
                if (!startupProgress.isCurrent(attempt)) return@withLock
                val accountId = verifiedAccount?.takeIf(::isCurrentOneBotAccount)?.accountId
                clearStashesForAccountChange(login.isLoggedIn, accountId)
                val currentProgress = when {
                    accountId != null || challenge != null ->
                        reportStartupProgress(attempt, QqStartupProgressTracker.COMPLETE_PERCENT)
                    login.isLoggedIn ->
                        reportStartupProgress(attempt, QqStartupProgressTracker.CONNECTING_PERCENT)
                    else -> startupProgress.current(attempt)
                } ?: return@withLock
                mutableState.value = PlatformRuntimeState(
                    phase = when {
                        accountId != null -> PlatformRuntimePhase.CONNECTED
                        login.isLoggedIn -> PlatformRuntimePhase.CONNECTING
                        login.qrContent != null -> PlatformRuntimePhase.WAITING_FOR_LOGIN
                        else -> PlatformRuntimePhase.STARTING
                    },
                    progressPercent = currentProgress,
                    accountId = accountId,
                    loginChallenge = challenge,
                )
            }
        }
    }

    private suspend fun stopGuestLocked() {
        manualLoginWaitGeneration = null
        synchronized(startupStateLock) {
            startupProgress.invalidate()
        }
        cancelHistoryBackfill()
        try {
            inboundAdapter.clearStashes()
            monitorJob?.cancelAndJoin()
            monitorJob = null
            stashReplayJob?.cancelAndJoin()
            stashReplayJob = null
            oneBotServer?.close()
            oneBotServer = null
            guestProcess?.let { process ->
                guestProcess = null
                process.stop()
            }
        } finally {
            clearQrChallengeCache()
            synchronized(startupStateLock) {
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            }
        }
    }

    private fun loginChallenge(content: String?): PlatformLoginChallenge? {
        if (content.isNullOrBlank()) {
            clearQrChallengeCache()
            return null
        }
        synchronized(qrChallengeLock) {
            if (cachedQrContent != content) {
                cachedQrContent = content
                cachedQrMatrix = QqLoginQrEncoder.encode(content)
            }
            return cachedQrMatrix?.let(::PlatformLoginChallenge)
        }
    }

    private fun clearQrChallengeCache() {
        synchronized(qrChallengeLock) {
            cachedQrContent = null
            cachedQrMatrix = null
        }
    }

    private suspend fun cleanupAfterFailure() {
        try {
            stopGuestLocked()
        } catch (_: Exception) {
            oneBotServer?.close()
            oneBotServer = null
            stashReplayJob?.cancel()
            stashReplayJob = null
            guestProcess = null
        }
    }

    private suspend fun startGuestWithFailureHandlingLocked(host: PlatformRuntimeHost) {
        try {
            startGuestLocked(host)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { stopGuestLocked() }
            throw cancelled
        } catch (failure: Exception) {
            withContext(NonCancellable) { cleanupAfterFailure() }
            synchronized(startupStateLock) {
                if (!closed.get()) {
                    mutableState.value = PlatformRuntimeState(
                        phase = PlatformRuntimePhase.FAILED,
                        failure = PlatformRuntimeFailure(
                            reason = if (failure is QqRuntimePreparationException) {
                                PlatformRuntimeFailureReason.ASSET_PREPARATION
                            } else {
                                PlatformRuntimeFailureReason.STARTUP
                            },
                            retryable = true,
                        ),
                    )
                }
            }
            throw failure
        }
    }

    private fun readProgress(attempt: Long): Int? {
        val guestProgress = runCatching {
            val file = assets.guestProgressFile()
            if (!file.isFile || file.length() > MAX_PROGRESS_FILE_BYTES) null
            else file.readText(Charsets.UTF_8).trim().toIntOrNull()?.coerceIn(0, 100)
        }.getOrNull()
        return reportGuestProgress(attempt, guestProgress)
    }

    private fun reportStartupProgress(attempt: Long, candidatePercent: Int): Int? = synchronized(startupStateLock) {
        val progress = startupProgress.report(attempt, candidatePercent) ?: return@synchronized null
        publishProgress(progress)
        progress
    }

    private fun reportGuestProgress(attempt: Long, guestPercent: Int?): Int? = synchronized(startupStateLock) {
        val progress = startupProgress.reportGuestSample(attempt, guestPercent) ?: return@synchronized null
        publishProgress(progress)
        progress
    }

    private fun publishProgress(progress: Int) {
        val current = mutableState.value
        if (current.phase == PlatformRuntimePhase.PREPARING ||
            current.phase == PlatformRuntimePhase.STARTING ||
            current.phase == PlatformRuntimePhase.CONNECTING ||
            current.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN ||
            current.phase == PlatformRuntimePhase.CONNECTED
        ) {
            val monotonicProgress = maxOf(current.progressPercent ?: 0, progress)
            mutableState.value = current.copy(progressPercent = monotonicProgress)
        }
    }

    private fun onOneBotConnectionChanged(attempt: Long, connected: Boolean) {
        if (!connected) cancelHistoryBackfill()
        synchronized(startupStateLock) {
            if (!startupProgress.isCurrent(attempt)) return
            val current = mutableState.value
            if (current.phase == PlatformRuntimePhase.STOPPED || current.phase == PlatformRuntimePhase.STOPPING ||
                current.phase == PlatformRuntimePhase.FAILED
            ) return
            inboundAdapter.clearStashes()
            mutableState.value = if (connected) {
                val progress = reportStartupProgress(attempt, QqStartupProgressTracker.CONNECTING_PERCENT) ?: return
                current.copy(
                    phase = PlatformRuntimePhase.CONNECTING,
                    progressPercent = maxOf(current.progressPercent ?: 0, progress),
                    accountId = null,
                    failure = null,
                )
            } else if (current.phase == PlatformRuntimePhase.CONNECTED || current.accountId != null) {
                current.copy(
                    phase = PlatformRuntimePhase.CONNECTING,
                    accountId = null,
                    failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
                )
            } else {
                current.copy(accountId = null)
            }
        }
    }

    private suspend fun resolveOneBotAccount(login: QqNapCatLoginStatus): VerifiedOneBotAccount? {
        if (!login.isLoggedIn || !login.coreReady) return null
        val server = oneBotServer?.takeIf { it.isConnected } ?: return null
        val connectionRevision = server.connectionRevision
        val result = server.sendAction("get_login_info", buildJsonObject { })
        val accountId = login.resolveAccountId(result) ?: return null
        val verified = VerifiedOneBotAccount(accountId, server, connectionRevision)
        return verified.takeIf(::isCurrentOneBotAccount)
    }

    private fun isCurrentOneBotAccount(account: VerifiedOneBotAccount): Boolean =
        oneBotServer === account.server && account.server.isConnected &&
            account.server.connectionRevision == account.connectionRevision

    private fun parseTarget(route: MessageRoute): QqOutboundTarget? {
        if (route.channelId != QQ_PLATFORM_ID || route.accountId.isNullOrBlank()) return null
        val activeAccount = mutableState.value.accountId
        if (activeAccount != null && route.accountId != activeAccount) return null
        val privateId = route.conversationId.removePrefix("private:").takeIf {
            route.conversationId.startsWith("private:") && QQ_ID_PATTERN.matches(it)
        }
        if (privateId != null) return QqOutboundTarget.Private(privateId)
        val groupId = route.conversationId.removePrefix("group:").takeIf {
            route.conversationId.startsWith("group:") && QQ_ID_PATTERN.matches(it)
        } ?: return null
        return QqOutboundTarget.Group(groupId)
    }

    private fun isCurrentAccount(accountId: String): Boolean {
        val current = mutableState.value
        return !closed.get() && current.phase == PlatformRuntimePhase.CONNECTED &&
            current.accountId == accountId && guestProcess?.isAlive == true && oneBotServer?.isConnected == true
    }

    private fun clearStashesForAccountChange(isLoggedIn: Boolean, accountId: String?) {
        val currentAccount = mutableState.value.accountId
        if (!isLoggedIn || currentAccount != accountId) {
            inboundAdapter.clearStashes()
        }
    }

    private fun isSameRoute(first: MessageRoute, second: MessageRoute): Boolean =
        first.channelId == second.channelId && first.conversationId == second.conversationId &&
            first.accountId == second.accountId

    private sealed interface QqOutboundTarget {
        val id: String
        val action: String

        data class Private(override val id: String) : QqOutboundTarget {
            override val action: String = "send_private_msg"
        }

        data class Group(override val id: String) : QqOutboundTarget {
            override val action: String = "send_group_msg"
        }
    }

    private data class VerifiedOneBotAccount(
        val accountId: String,
        val server: QqOneBotReverseWebSocketServer,
        val connectionRevision: Long,
    )

    private companion object {
        const val LOGIN_POLL_INTERVAL_MILLIS = 2_000L
        const val LOGOUT_RESTART_DELAY_MILLIS = 1_500L
        const val LOGOUT_STATUS_INTERVAL_MILLIS = 3_000L
        const val LOGOUT_STATUS_ATTEMPTS = 12
        const val STASH_REPLAY_POLL_INTERVAL_MILLIS = 100L
        const val MAX_PROGRESS_FILE_BYTES = 16L
    }
}

internal fun JsonObject.toQqDeliveryResult(): PlatformDeliveryResult {
    val status = (this["status"] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull
    val retcodePrimitive = this["retcode"] as? JsonPrimitive
    val retcode = retcodePrimitive
        ?.takeUnless(JsonPrimitive::isString)
        ?.contentOrNull
        ?.toIntOrNull()

    if (status == "ok" && retcode == SUCCESS_RETCODE) {
        val messageId = (this["data"] as? JsonObject)
            ?.get("message_id")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
        return PlatformDeliveryResult.Delivered(messageId)
    }

    if (status == "failed" && retcode != null && retcode != SUCCESS_RETCODE && retcode != ASYNC_RETCODE) {
        return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.MESSAGE_REJECTED, retryable = false)
    }

    return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID)
}

private const val SUCCESS_RETCODE = 0
private const val ASYNC_RETCODE = 1
