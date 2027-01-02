package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformLoginException.Reason
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformMediaReplyHandle
import com.elymbot.core.contract.PlatformOutboundMediaReader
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
import com.elymbot.core.contract.QqAccountScopedSettingsHandle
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
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.PlatformSegmentType
import com.elymbot.core.contract.outboundRejection
import com.elymbot.core.contract.PlatformCommandParser
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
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

/** Bounds first-run guest preparation independently of the login-service reconnect window. */
internal class QqGuestPreparationWindow {
    private var startedNanos: Long? = null
    private var lastProgressNanos: Long? = null
    private var lastProgress: Int? = null
    private var finished = false

    fun begin(nowNanos: Long) {
        startedNanos = nowNanos
        lastProgressNanos = null
        lastProgress = null
        finished = false
    }

    fun observe(nowNanos: Long, progress: Int?): Decision {
        val started = startedNanos ?: return Decision.NOT_PREPARING
        if (progress != null && progress >= 96) finished = true
        if (finished) return Decision.NOT_PREPARING
        if (progress != null && progress != lastProgress) {
            lastProgress = progress
            lastProgressNanos = nowNanos
        }
        val last = lastProgressNanos ?: return Decision.INITIAL
        return if (nowNanos - started >= MAX_PREPARATION_NANOS || nowNanos - last >= MAX_IDLE_NANOS) {
            Decision.EXHAUSTED
        } else {
            Decision.WAIT
        }
    }

    enum class Decision { INITIAL, NOT_PREPARING, WAIT, EXHAUSTED }

    private companion object {
        // The guest can download and install several packages, including mirror fallback.
        const val MAX_PREPARATION_NANOS = 45L * 60 * 1_000 * 1_000_000
        const val MAX_IDLE_NANOS = 10L * 60 * 1_000 * 1_000_000
    }
}

private data class QqOneBotTransportHealth(
    val attempt: Long,
    val server: QqOneBotReverseWebSocketServer,
    val connectionRevision: Long,
    val connectedAtNanos: Long,
    val heartbeatAtNanos: Long? = null,
    val heartbeat: QqOneBotHeartbeat? = null,
)

private data class QqGuestExitObservation(
    val attempt: Long,
    val process: PlatformGuestProcess,
    val exitCode: Int?,
)

private data class QqLoginObservationSnapshot(
    val attempt: Long,
    val server: QqOneBotReverseWebSocketServer?,
    val connectionRevision: Long?,
    val observationRevision: Long,
)

private data class QqNetworkRecoverySignal(
    val attempt: Long,
    val host: PlatformRuntimeHost,
    val server: QqOneBotReverseWebSocketServer?,
    val connectionRevision: Long?,
    val connected: Boolean,
)

private class QqLoginActionBlocked : IOException("QQ login requires manual recovery")

private data class QqAutomaticRecoveryRequest(
    val generation: Long,
    val failureCount: Int,
)

private sealed interface QqAutomaticRecoveryStartResult {
    data class Started(val attempt: Long) : QqAutomaticRecoveryStartResult
    data class Retry(val failureCount: Int) : QqAutomaticRecoveryStartResult
    data object Stop : QqAutomaticRecoveryStartResult
}

private data class QqAutomaticRecoveryFailureDecision(
    val shouldRetry: Boolean,
    val resultingState: PlatformRuntimeState,
    val failureCount: Int,
)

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
    private val recoveryDelayOverride: (suspend (Long) -> Unit)? = null,
    private val beforeRecoveryScheduleOverride: (suspend () -> Unit)? = null,
    private val loginThrottleOverride: QqLoginThrottle? = null,
    private val preparationNowNanos: () -> Long = System::nanoTime,
    private val loginNowNanos: () -> Long = System::nanoTime,
) : PlatformPluginHandle, PlatformMediaReplyHandle, PlatformCommandParser, QqAccountScopedSettingsHandle, QqPlatformCommandSettingsHandle, QqAutoLoginSettingsHandle {
    override fun parseCommand(text: String, aliases: Map<String, String>) =
        QqPlatformCommandParser.parseCommand(text, aliases)
    private val installation = context.installationIdentity
    private val confirmedEchoes = LinkedHashSet<String>()
    private val dataDirectory = context.dataDirectory.canonicalFile
    private val assets = QqRuntimeAssets(dataDirectory, resourceLoader)
    private val savedLoginAccount = QqSavedLoginAccount(dataDirectory)
    private val settingsStore = QqAccountSettingsStore(dataDirectory, savedLoginAccount.read())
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
        isConfirmedEcho = { event ->
            synchronized(confirmedEchoes) {
                "${event.accountId}:${event.message.origin.conversationId}:${event.message.messageId}" in confirmedEchoes
            }
        },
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
    private val monitorWakeups = Channel<Unit>(Channel.CONFLATED)
    private val pendingNetworkRecoverySignal = AtomicReference<QqNetworkRecoverySignal?>(null)
    private val qrChallengeLock = Any()
    private val startupStateLock = Any()
    private val historyBackfillLock = Any()
    private val startupProgress = QqStartupProgressTracker()
    private val loginThrottle = loginThrottleOverride ?: QqLoginThrottle(dataDirectory)
    private val manualRefreshMutex = Mutex()
    private val urgentLoginCheck = AtomicBoolean(false)
    private val manualRefreshJob = AtomicReference<Job?>(null)
    private val guestPreparationWindow = QqGuestPreparationWindow()
    private var loginServiceReached = false
    private var nativeLoginReady = false
    private var nativeInitializationStartedNanos: Long? = null
    private var nativeQrGraceUntilNanos: Long? = null
    private var nativeQrGraceStarted = false
    private val closed = AtomicBoolean(false)
    private val mutableState = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
    private var loginObservationRevision = 0L
    private var loginPollingEpisodeAttempt: Long? = null
    private var automaticRecoveryGeneration = 0L
    private var consecutiveGuestFailureCount = 0
    private var automaticRecoverySuppressed = false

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
    private var oneBotTransportHealth: QqOneBotTransportHealth? = null

    private var verifiedOutboundAccount: VerifiedOneBotAccount? = null

    @Volatile
    private var pendingGuestExit: QqGuestExitObservation? = null

    // At most one automatic quick-login request per guest startup.
    private var quickLoginAttempt: Long? = null
    private var verifiedLoginAttempt: Long? = null
    private var quickLoginListChecks = 0
    private var quickSubmissionNanos: Long? = null
    private var awaitingQuickFallbackQr = false
    private var automaticQrRefreshAttempts = 0
    private var qrWaitStartedNanos: Long? = null
    private var qrNextRefreshNanos: Long? = null
    private var connectionRecheckStartedNanos: Long? = null
    @Volatile private var quickLoginSuppressed = false

    @Volatile
    private var monitorJob: Job? = null

    @Volatile
    private var networkRecoveryJob: Job? = null

    @Volatile
    private var automaticRecoveryJob: Job? = null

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
    override val capabilities = PlatformCapabilities(
        accountTypes = setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT),
        scenes = listOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP).associateWith {
            PlatformSceneCapability(
                receive = true, send = true, history = true, reply = true,
                segmentTypes = setOf(
                    PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.AUDIO,
                    PlatformSegmentType.VIDEO, PlatformSegmentType.FILE,
                ) +
                    if (it == PlatformMessageScene.GROUP) setOf(PlatformSegmentType.MENTION) else emptySet(),
            )
        },
        // OneBot does not identify whether a self-authored message came from a human.
        identifiesHumanMessages = false,
    )
    private val qqTools = QqPlatformTools(
        accountId = {
            synchronized(startupStateLock) {
                verifiedOutboundAccount?.takeIf { isCurrentAccount(it.accountId) && isCurrentOneBotAccount(it) }?.accountId
            }
        },
        send = ::send,
        action = { action, params ->
            val verified = synchronized(startupStateLock) {
                verifiedOutboundAccount?.takeIf { isCurrentAccount(it.accountId) && isCurrentOneBotAccount(it) }
            }
            verified?.server?.sendAction(action, params, verified.connectionRevision)
                ?: QqOneBotActionResult.NotConnected
        },
        installation = installation,
        copyMedia = ::copyMedia,
    )
    override val toolSources get() = qqTools.sources
    override val toolDeclarations get() = qqTools.declarations
    override val state: StateFlow<PlatformRuntimeState> = mutableState.asStateFlow()
    override val settings: StateFlow<QqPlatformSettingsSnapshot> = settingsStore.settings
    override val commandSettings: StateFlow<QqPlatformCommandSettingsSnapshot> = settingsStore.commandSettings
    override val autoLoginSettings: StateFlow<QqAutoLoginSettingsSnapshot> = settingsStore.autoLoginSettings

    override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) {
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            withContext(Dispatchers.IO) { assets.outboundMedia.cleanOrphans() }
            this.runtimeHost = runtimeHost
            this.activeInboundSink = inboundSink
            if (guestProcess != null &&
                (mutableState.value.phase == PlatformRuntimePhase.FAILED || guestProcess?.isAlive != true)
            ) {
                // Retry cleanup before any new launch, including a guest that already exited.
                stopGuestLocked()
            }
            if (guestProcess?.isAlive == true) {
                startupProgress.currentAttempt()?.let { attempt ->
                    startNetworkRecoveryMonitor(attempt, runtimeHost)
                }
                return@withLock
            }
            if (automaticRecoveryJob?.isActive == true) {
                if (mutableState.value.phase != PlatformRuntimePhase.FAILED) return@withLock
                invalidateAutomaticRecovery(suppress = false)
            }
            synchronized(startupStateLock) {
                automaticRecoveryGeneration += 1
                consecutiveGuestFailureCount = 0
                automaticRecoverySuppressed = false
            }
            if (savedLoginAccount.requiresManual() || !settingsStore.autoLoginSettings.value.enabled) {
                manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                return@withLock
            }
            manualLoginWaitGeneration = null
            if (!loginThrottle.newIntent(loginNowNanos())) {
                manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                mutableState.value = PlatformRuntimeState(
                    PlatformRuntimePhase.WAITING_FOR_LOGIN,
                )
                return@withLock
            }
            startGuestWithFailureHandlingLocked(runtimeHost)
        }
    }

    override suspend fun refreshLogin() {
        if (!manualRefreshMutex.tryLock()) throw PlatformLoginException(Reason.BUSY)
        try {
            coroutineScope {
                manualRefreshJob.set(currentCoroutineContext()[Job])
                try {
                    if (guestProcess?.isAlive == true) loginThrottle.reserveManualQr(loginNowNanos())
                    refreshLoginExclusive()
                } finally {
                    manualRefreshJob.compareAndSet(currentCoroutineContext()[Job], null)
                }
            }
        } finally {
            manualRefreshMutex.unlock()
        }
    }

    private suspend fun refreshLoginExclusive() {
        quickLoginSuppressed = true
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
                    throw PlatformLoginException(Reason.NOT_READY)
                }
                val host = runtimeHost ?: throw PlatformLoginException(Reason.NOT_READY)
                loginThrottle.newIntent(loginNowNanos(), explicit = true)
                manualLoginWaitGeneration = null
                synchronized(startupStateLock) {
                    automaticRecoveryGeneration += 1
                    consecutiveGuestFailureCount = 0
                    automaticRecoverySuppressed = false
                }
                startGuestWithFailureHandlingLocked(host)
                startedForManualLogin = true
            } else {
                activeAttempt = startupProgress.currentAttempt()?.also { quickLoginAttempt = it }
            }
        }
        if (startedForManualLogin) return
        val attempt = activeAttempt ?: throw PlatformLoginException(Reason.NOT_READY)
        clearQrChallengeCache()
        inboundAdapter.clearStashes()
        val observation = synchronized(startupStateLock) {
            if (!startupProgress.isCurrent(attempt) || guestProcess?.isAlive != true ||
                manualLoginWaitGeneration != null
            ) throw PlatformLoginException(Reason.NOT_READY)
            loginObservationRevision += 1
            quickLoginAttempt = attempt // An explicit QR refresh takes precedence.
            quickSubmissionNanos = null
            awaitingQuickFallbackQr = false
            automaticQrRefreshAttempts = 0
            qrWaitStartedNanos = null
            qrNextRefreshNanos = null
            connectionRecheckStartedNanos = null
            loginPollingEpisodeAttempt = attempt
            verifiedOutboundAccount = null
            clearAccountProjection()
            if (mutableState.value.accountId != null) cancelHistoryBackfill()
            mutableState.value = mutableState.value.copy(
                phase = PlatformRuntimePhase.CONNECTING,
                accountId = null,
                loginChallenge = null,
                failure = null,
            )
            val server = oneBotServer
            QqLoginObservationSnapshot(
                attempt = attempt,
                server = server,
                connectionRevision = server?.connectionRevision,
                observationRevision = loginObservationRevision,
            )
        }
        try {
            loginApi.refreshQr()
            val observationCurrent = synchronized(startupStateLock) {
                isCurrentLoginObservation(observation) && guestProcess?.isAlive == true
            }
            if (observationCurrent && loginThrottle.reserveCheck(loginNowNanos(), urgent = true)) {
                refreshObservedLoginState(attempt, observation = observation)
            } else if (observationCurrent) {
                loginThrottle.requestUrgent(loginNowNanos())
            }
        } catch (cancelled: CancellationException) {
            loginThrottle.block(loginNowNanos())
            withContext(NonCancellable) { publishLoginBlocked(observation) }
            throw cancelled
        } catch (failure: IOException) {
            val seconds = loginThrottle.block(
                loginNowNanos(), restricted = failure is QqNapCatAccessRestricted,
                retryAfterSeconds = (failure as? QqNapCatAccessRestricted)?.retryAfterSeconds,
            )
            publishLoginBlocked(observation)
            throw when (failure) {
                is QqNapCatAccessRestricted -> if (failure.statusCode == 429) {
                    PlatformLoginException(Reason.RATE_LIMITED, seconds)
                } else PlatformLoginException(Reason.ACCESS_DENIED)
                is QqNapCatUnauthorized -> PlatformLoginException(Reason.ACCESS_DENIED)
                is QqNapCatRequestRejected -> PlatformLoginException(Reason.REJECTED)
                is QqNapCatStatusNotReady -> PlatformLoginException(Reason.NOT_READY)
                else -> PlatformLoginException(Reason.UNKNOWN)
            }
        } finally {
            val observationCurrent = synchronized(startupStateLock) {
                isCurrentLoginObservation(observation) && guestProcess?.isAlive == true
            }
            if (observationCurrent) monitorWakeups.trySend(Unit)
        }
    }

    override suspend fun stop() {
        quickLoginSuppressed = true
        check(!closed.get()) { "QQ plugin installation is closed" }
        invalidateAutomaticRecovery(suppress = true)
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            stopGuestLocked()
        }
    }

    override suspend fun reconnect() {
        check(!closed.get()) { "QQ plugin installation is closed" }
        invalidateAutomaticRecovery(suppress = true)
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            val host = runtimeHost ?: throw IllegalStateException("QQ runtime has not been started")
            if (savedLoginAccount.requiresManual()) {
                manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                return@withLock
            }
            try {
                stopGuestLocked()
                synchronized(startupStateLock) {
                    consecutiveGuestFailureCount = 0
                    automaticRecoverySuppressed = false
                }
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
        quickLoginSuppressed = true
        check(!closed.get()) { "QQ plugin installation is closed" }
        invalidateAutomaticRecovery(suppress = true)
        operationMutex.withLock {
            check(!closed.get()) { "QQ plugin installation is closed" }
            if (!settingsStore.ensureMigrated()) throw IOException("QQ account settings could not be migrated")
            savedLoginAccount.clear()
            inboundAdapter.clearStashes()
            stopGuestLocked()
            loginApi.invalidateCredential()
            clearAccountProjection()
            manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
        }
    }

    override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult =
        sendParts(request, null)

    override suspend fun sendMedia(
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader,
    ): PlatformDeliveryResult {
        if (contextMessageId.isBlank()) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        }
        return sendParts(request, reader)
    }

    private suspend fun sendParts(
        request: PlatformOutboundMessage,
        reader: PlatformOutboundMediaReader?,
    ): PlatformDeliveryResult {
        val verified = synchronized(startupStateLock) {
            verifiedOutboundAccount?.takeIf {
                mutableState.value.phase == PlatformRuntimePhase.CONNECTED &&
                    mutableState.value.accountId == it.accountId && request.target.accountId == it.accountId &&
                    guestProcess?.isAlive == true && isCurrentOneBotAccount(it)
            }
        } ?: return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = false)
        val destination = parseTarget(request.target)
            ?: return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        if (request.target.installationIdentity != null && request.target.installationIdentity != installation) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        }
        capabilities.outboundRejection(request)?.let {
            return PlatformDeliveryResult.Failed(it, retryable = false)
        }
        val reference = request.reference
        if (reference != null && !isSameRoute(reference.route, request.target)) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, retryable = false)
        }
        if (request.segments.filterIsInstance<AgentMessageSegment.Mention>().any { !QQ_ID_PATTERN.matches(it.accountId) }) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MENTION, retryable = false)
        }
        if (request.segments.isEmpty() || request.segments.all { it is AgentMessageSegment.Text && it.value.isBlank() }) {
            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.MESSAGE_REJECTED, retryable = false)
        }
        return deliverQqParts(request, reader, assets.outboundMedia) { index, chunk, mediaBytes ->
            val message = buildJsonArray {
                if (index == 0) request.reference?.let { reference ->
                    add(buildJsonObject {
                        put("type", "reply")
                        put("data", buildJsonObject { put("id", reference.messageId) })
                    })
                }
                chunk.forEach { add(it) }
            }
            val params = buildJsonObject {
                when (destination) {
                    is QqOutboundTarget.Private -> put("user_id", destination.id)
                    is QqOutboundTarget.Group -> put("group_id", destination.id)
                }
                put("message", message)
            }
            // Check the exact serialized action envelope before passing it to the socket.
            if (!qqActionFitsFrame(destination.action, params)) {
                return@deliverQqParts PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA, retryable = false)
            }
            val stillVerified = synchronized(startupStateLock) {
                verifiedOutboundAccount == verified && mutableState.value.phase == PlatformRuntimePhase.CONNECTED &&
                    mutableState.value.accountId == verified.accountId && isCurrentOneBotAccount(verified)
            }
            val result = if (stillVerified) verified.server.sendAction(
                destination.action, params, verified.connectionRevision,
                mediaBytes?.let(::qqMediaActionTimeout) ?: QQ_ONEBOT_ACTION_TIMEOUT_MILLIS,
            )
                else QqOneBotActionResult.NotConnected
            val delivery = when (result) {
                QqOneBotActionResult.NotConnected -> PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = false)
                QqOneBotActionResult.Unknown -> PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
                is QqOneBotActionResult.Response -> result.json.toQqDeliveryResult()
            }
            if (delivery is PlatformDeliveryResult.Delivered) {
                delivery.remoteMessageId?.let { id ->
                    synchronized(confirmedEchoes) {
                        confirmedEchoes.add("${verified.accountId}:${request.target.conversationId}:$id")
                        while (confirmedEchoes.size > 512) confirmedEchoes.remove(confirmedEchoes.first())
                    }
                }
            }
            delivery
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
        val scope = reference.scope ?: return@withContext PlatformMediaReadResult.NotFound
        if (scope.channelId != QQ_PLATFORM_ID ||
                scope.accountId != mutableState.value.accountId ||
                scope.installationIdentity != null && scope.installationIdentity != installation
        ) return@withContext PlatformMediaReadResult.NotFound
        val source = mediaSources.find(reference.resourceId, scope) ?: return@withContext PlatformMediaReadResult.NotFound
        assets.copyMedia(source, destination, maxBytes) { resolveOneBotImage(source, scope.accountId) }
    }

    private suspend fun resolveOneBotImage(source: OneBotMediaSource, accountId: String?): OneBotMediaSource? {
        val fileToken = source.fileToken?.takeIf(String::isNotBlank) ?: return null
        val verified = synchronized(startupStateLock) {
            verifiedOutboundAccount?.takeIf { it.accountId == accountId && isCurrentOneBotAccount(it) }
        } ?: return null
        val result = verified.server.sendAction(
            action = "get_image",
            params = buildJsonObject { put("file", fileToken) },
            expectedRevision = verified.connectionRevision,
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
    ): QqAutoLoginSettingsUpdateResult {
        if (closed.get()) {
            return QqAutoLoginSettingsUpdateResult.Rejected(
                com.elymbot.core.contract.QqAutoLoginSettingsRejection.STORE_UNAVAILABLE,
            )
        }
        return operationMutex.withLock {
            if (closed.get()) {
                return@withLock QqAutoLoginSettingsUpdateResult.Rejected(
                    com.elymbot.core.contract.QqAutoLoginSettingsRejection.STORE_UNAVAILABLE,
                )
            }
            val result = settingsStore.updateAutoLogin(enabled, expectedRevision)
            if (!enabled && result is QqAutoLoginSettingsUpdateResult.Saved) {
                quickLoginSuppressed = true
                val pendingJob = synchronized(startupStateLock) {
                    if (guestProcess?.isAlive == true || automaticRecoveryJob?.isActive != true ||
                        mutableState.value.phase != PlatformRuntimePhase.CONNECTING
                    ) {
                        null
                    } else {
                        automaticRecoveryGeneration += 1
                        automaticRecoverySuppressed = true
                        val previous = automaticRecoveryJob
                        automaticRecoveryJob = null
                        manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                        mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
                        previous
                    }
                }
                pendingJob?.cancel()
            }
            result
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        invalidateAutomaticRecovery(suppress = true)
        inboundAdapter.clearStashes()
        synchronized(startupStateLock) {
            startupProgress.invalidate()
            loginPollingEpisodeAttempt = null
            verifiedOutboundAccount = null
            clearAccountProjection()
            mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPING)
        }
        manualLoginWaitGeneration = null
        oneBotServer?.close()
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        cleanupScope.launch {
            operationMutex.withLock {
                monitorJob?.cancelAndJoin()
                monitorJob = null
                networkRecoveryJob?.cancelAndJoin()
                networkRecoveryJob = null
                stashReplayJob?.cancelAndJoin()
                stashReplayJob = null
                oneBotServer?.close()
                oneBotServer = null
                var stopped = true
                guestProcess?.let { process ->
                    try {
                        process.stop()
                        guestProcess = null
                    } catch (_: Exception) {
                        stopped = false
                    }
                }
                runtimeScope.cancel()
                clearQrChallengeCache()
                synchronized(startupStateLock) {
                    mutableState.value = if (stopped) PlatformRuntimeState(PlatformRuntimePhase.STOPPED) else recoveryFailedState()
                }
            }
            cleanupScope.cancel()
        }
    }

    private suspend fun launchGuest(host: PlatformRuntimeHost) {
        val process = host.launchGuest(assets.rootfsRelativePath, assets.guestEntryPath)
        guestProcess = process
        if (closed.get()) {
            process.stop()
            guestProcess = null
            throw CancellationException("QQ plugin installation closed during startup")
        }
    }

    private suspend fun startGuestLocked(
        host: PlatformRuntimeHost,
        scanOnly: Boolean = false,
        onAttemptStarted: ((Long) -> Unit)? = null,
    ) {
        if (guestProcess != null) throw IOException("Previous QQ guest has not been stopped")
        manualLoginWaitGeneration = null
        val attempt = synchronized(startupStateLock) {
            check(!closed.get()) { "QQ plugin installation is closed" }
            val currentAttempt = startupProgress.begin()
            loginServiceReached = false
            nativeLoginReady = false
            nativeInitializationStartedNanos = null
            nativeQrGraceUntilNanos = null
            nativeQrGraceStarted = false
            loginPollingEpisodeAttempt = null
            quickLoginAttempt = null
            quickLoginListChecks = 0
            quickSubmissionNanos = null
            awaitingQuickFallbackQr = false
            automaticQrRefreshAttempts = 0
            qrWaitStartedNanos = null
            qrNextRefreshNanos = null
            connectionRecheckStartedNanos = null
            quickLoginSuppressed = scanOnly
            mutableState.value = PlatformRuntimeState(
                phase = PlatformRuntimePhase.PREPARING,
                progressPercent = QqStartupProgressTracker.PREPARATION_START_PERCENT,
            )
            currentAttempt
        }
        onAttemptStarted?.invoke(attempt)
        loginApi.invalidateCredential()
        oneBotServer?.close()
        oneBotServer = null
        oneBotTransportHealth = null
        pendingGuestExit = null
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
            guestPreparationWindow.begin(preparationNowNanos())
            mutableState.value = PlatformRuntimeState(
                phase = PlatformRuntimePhase.STARTING,
                progressPercent = maxOf(guestStartProgress, startupProgress.current(attempt) ?: guestStartProgress),
            )
        }
        launchGuest(host)
        currentCoroutineContext().ensureActive()
        startMonitor(attempt)
        startNetworkRecoveryMonitor(attempt, host)
        startStashReplay()
        wakeStashReplayIfPending()
    }

    private fun ensureOneBotServer(attempt: Long) {
        if (oneBotServer?.isConnected == true || oneBotServer != null) return
        if (activeInboundSink == null) throw IllegalStateException("QQ inbound sink is unavailable")
        lateinit var transportServer: QqOneBotReverseWebSocketServer
        val onEvent: suspend (String) -> Unit = { payload ->
            acceptOneBotPayloadFromTransport(attempt, transportServer, payload)
        }
        val onConnectionChanged: (Boolean) -> Unit = { connected ->
            onOneBotConnectionChanged(attempt, transportServer, connected)
        }
        val createdServer = if (oneBotPortOverride == null) {
            QqOneBotReverseWebSocketServer(
                onEvent = onEvent,
                onConnectionChanged = onConnectionChanged,
                token = assets.oneBotToken(),
            )
        } else {
            QqOneBotReverseWebSocketServer(
                onEvent = onEvent,
                onConnectionChanged = onConnectionChanged,
                token = assets.oneBotToken(),
                port = oneBotPortOverride,
            )
        }
        transportServer = createdServer
        oneBotServer = createdServer
        createdServer.start(runtimeScope)
    }

    private suspend fun acceptOneBotPayloadFromTransport(
        attempt: Long,
        server: QqOneBotReverseWebSocketServer,
        payload: String,
    ) {
        val connectionRevision = server.connectionRevision
        if (!isCurrentOneBotTransport(attempt, server, connectionRevision, connected = true)) return
        QqOneBotRuntimeEventParser.heartbeat(payload)?.let { heartbeat ->
            observeOneBotHeartbeat(attempt, server, connectionRevision, heartbeat)
        }
        val eventAccount = runCatching {
            (Json.parseToJsonElement(payload) as? JsonObject)?.get("self_id") as? JsonPrimitive
        }.getOrNull()?.contentOrNull ?: return
        val verified = synchronized(startupStateLock) {
            verifiedOutboundAccount?.takeIf {
                it.accountId == eventAccount && mutableState.value.phase == PlatformRuntimePhase.CONNECTED &&
                    mutableState.value.accountId == eventAccount && isCurrentOneBotAccount(it)
            }
        } ?: return
        if (verified.server !== server || verified.connectionRevision != connectionRevision) return
        acceptOneBotPayload(payload)
    }

    internal suspend fun acceptOneBotPayload(payload: String) {
        val sink = activeInboundSink ?: return
        try {
            inboundAdapter.accept(
                payload = payload,
                configuration = settings.value.settings,
                sink = sink,
                candidateObservationSink = sink as? QqInboundCandidateObservationSink,
                hostManaged = true,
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
        val process = guestProcess ?: return
        monitorJob = runtimeScope.launch {
            val processExitMonitor = launch { monitorGuestProcessExit(attempt, process) }
            try {
                monitorRuntime(attempt)
            } finally {
                processExitMonitor.cancelAndJoin()
            }
        }
    }

    private suspend fun startNetworkRecoveryMonitor(attempt: Long, host: PlatformRuntimeHost) {
        networkRecoveryJob?.cancelAndJoin()
        networkRecoveryJob = null
        pendingNetworkRecoverySignal.set(null)
        val provider = host as? PlatformNetworkRecoveryProvider ?: return
        networkRecoveryJob = runtimeScope.launch {
            try {
                provider.networkRestoredEvents().collect {
                    val signal = captureNetworkRecoverySignal(attempt, host) ?: return@collect
                    pendingNetworkRecoverySignal.set(signal)
                    monitorWakeups.trySend(Unit)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Network observation is optional; the existing monitor remains active without it.
            }
        }
    }

    private fun captureNetworkRecoverySignal(
        attempt: Long,
        host: PlatformRuntimeHost,
    ): QqNetworkRecoverySignal? = synchronized(startupStateLock) {
        if (closed.get() || !startupProgress.isCurrent(attempt) || runtimeHost !== host ||
            guestProcess?.isAlive != true
        ) return@synchronized null
        val server = oneBotServer
        QqNetworkRecoverySignal(
            attempt = attempt,
            host = host,
            server = server,
            connectionRevision = server?.connectionRevision,
            connected = server?.isConnected == true,
        )
    }

    private fun isCurrentNetworkRecoverySignal(signal: QqNetworkRecoverySignal): Boolean =
        synchronized(startupStateLock) {
            !closed.get() && startupProgress.isCurrent(signal.attempt) && runtimeHost === signal.host &&
                guestProcess?.isAlive == true && oneBotServer === signal.server &&
                signal.server?.connectionRevision == signal.connectionRevision &&
                (signal.server?.isConnected == true) == signal.connected
        }

    private suspend fun monitorGuestProcessExit(attempt: Long, process: PlatformGuestProcess) {
        while (currentCoroutineContext().isActive && !closed.get() &&
            startupProgress.isCurrent(attempt) && guestProcess === process
        ) {
            try {
                val exitCode = process.awaitExit(GUEST_EXIT_AWAIT_TIMEOUT_MILLIS)
                if (exitCode != null) {
                    pendingGuestExit = QqGuestExitObservation(attempt, process, exitCode)
                    monitorWakeups.trySend(Unit)
                    return
                }
                delay(GUEST_EXIT_REARM_DELAY_MILLIS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pendingGuestExit = QqGuestExitObservation(attempt, process, exitCode = null)
                monitorWakeups.trySend(Unit)
                return
            }
        }
    }

    private fun scheduleHistoryBackfill(attempt: Long, accountId: String) {
        if (!startupProgress.isCurrent(attempt)) return
        val server = oneBotServer?.takeIf { it.isConnected } ?: return
        if (!isCurrentAccount(accountId)) return
        val connectionRevision = server.connectionRevision
        val key = "$attempt:$connectionRevision:$accountId"
        synchronized(historyBackfillLock) {
            if (!startupProgress.isCurrent(attempt) || oneBotServer !== server || !server.isConnected ||
                server.connectionRevision != connectionRevision ||
                !isCurrentAccount(accountId)
            ) return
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
        var reachedConnected = mutableState.value.phase == PlatformRuntimePhase.CONNECTED
        var handledHeartbeatTimeoutToken: Long? = null
        var needsInitialLoginCheck = true
        while (currentCoroutineContext().isActive && !closed.get() && startupProgress.isCurrent(attempt)) {
            val exit = pendingGuestExit?.takeIf {
                it.attempt == attempt && guestProcess === it.process
            }
            if (exit != null) {
                handleGuestProcessExit(exit)
                return
            }

            val currentState = mutableState.value
            val loginPollingEpisode = isLoginPollingEpisode(attempt)
            if (currentState.phase == PlatformRuntimePhase.CONNECTED) reachedConnected = true
            if (loginPollingEpisode) {
                reachedConnected = false
            }
            if (!reachedConnected && needsInitialLoginCheck) {
                needsInitialLoginCheck = false
                recheckMonitoredLoginState(attempt, allowVerifiedAccount = true, readProgress = true)
                if (mutableState.value.phase == PlatformRuntimePhase.CONNECTED) reachedConnected = true
                continue
            }
            val health = currentOneBotTransportHealth(attempt)
            val heartbeatToken = health?.heartbeatAtNanos ?: health?.connectedAtNanos
            val heartbeatWaitMillis = if (reachedConnected && currentState.phase == PlatformRuntimePhase.CONNECTED) {
                heartbeatWaitMillis(health, heartbeatToken, handledHeartbeatTimeoutToken)
            } else {
                null
            }
            val shouldPollLogin = currentState.phase != PlatformRuntimePhase.FAILED && (!reachedConnected ||
                ((currentState.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN ||
                    currentState.phase == PlatformRuntimePhase.STARTING) &&
                    guestProcess?.isAlive == true && manualLoginWaitGeneration == null) ||
                loginPollingEpisode)
            val waitMillis = when {
                shouldPollLogin -> minOf(
                    loginThrottle.delayMillis(loginNowNanos()),
                    loginDeadlineDelayMillis() ?: Long.MAX_VALUE,
                ).coerceAtLeast(250)
                currentState.phase == PlatformRuntimePhase.CONNECTED -> heartbeatWaitMillis
                else -> null
            }
            val woke = if (waitMillis == null) {
                monitorWakeups.receive()
                true
            } else {
                withTimeoutOrNull(waitMillis) {
                    monitorWakeups.receive()
                    true
                } ?: false
            }

            if (!woke) {
                if (shouldPollLogin) {
                    recheckMonitoredLoginState(
                        attempt, allowVerifiedAccount = true, readProgress = true,
                        urgent = (loginDeadlineDelayMillis() ?: Long.MAX_VALUE) <= 1L,
                    )
                } else if (currentState.phase == PlatformRuntimePhase.CONNECTED &&
                    health != null && heartbeatToken != null && heartbeatToken != handledHeartbeatTimeoutToken
                ) {
                    if (markHeartbeatTimedOut(attempt, health, heartbeatToken)) {
                        handledHeartbeatTimeoutToken = heartbeatToken
                        recheckMonitoredLoginState(attempt, allowVerifiedAccount = false, readProgress = false)
                    }
                }
                continue
            }

            val awakenedExit = pendingGuestExit?.takeIf {
                it.attempt == attempt && guestProcess === it.process
            }
            if (awakenedExit != null) {
                handleGuestProcessExit(awakenedExit)
                return
            }
            if (!startupProgress.isCurrent(attempt)) return

            val networkRecoverySignal = pendingNetworkRecoverySignal.getAndSet(null)
            if (networkRecoverySignal != null && isCurrentNetworkRecoverySignal(networkRecoverySignal)) {
                if (mutableState.value.phase == PlatformRuntimePhase.FAILED) continue
                loginThrottle.requestUrgent(loginNowNanos())
                val checked = recheckMonitoredLoginState(
                    attempt = attempt,
                    allowVerifiedAccount = true,
                    readProgress = false,
                    urgent = true,
                )
                if (!checked && !loginThrottle.isBlocked()) {
                    synchronized(startupStateLock) {
                        if (startupProgress.isCurrent(attempt)) loginPollingEpisodeAttempt = attempt
                    }
                }
                if (mutableState.value.phase == PlatformRuntimePhase.CONNECTED) reachedConnected = true
                continue
            }

            val stateAfterSignal = mutableState.value
            val latestHealth = currentOneBotTransportHealth(attempt)
            val loginPollingEpisodeAfterWake = isLoginPollingEpisode(attempt)
            if (loginPollingEpisodeAfterWake) reachedConnected = false
            val connectedEvidenceCurrent = stateAfterSignal.phase == PlatformRuntimePhase.CONNECTED &&
                stateAfterSignal.accountId != null && latestHealth != null &&
                latestHealth.heartbeat?.isHealthy != false &&
                (latestHealth.heartbeat?.accountId == null ||
                    latestHealth.heartbeat.accountId == stateAfterSignal.accountId)
            if (connectedEvidenceCurrent) {
                reachedConnected = true
                continue
            }
            if (urgentLoginCheck.getAndSet(false) && stateAfterSignal.phase != PlatformRuntimePhase.CONNECTED) {
                recheckMonitoredLoginState(attempt, allowVerifiedAccount = true, readProgress = false, urgent = true)
                if (mutableState.value.phase == PlatformRuntimePhase.CONNECTED) reachedConnected = true
                continue
            }
            if (loginPollingEpisodeAfterWake) continue
            if (!reachedConnected && oneBotServer?.isConnected != true) continue
            recheckMonitoredLoginState(
                attempt = attempt,
                allowVerifiedAccount = latestHealth != null && latestHealth.heartbeat?.isHealthy != false &&
                    (stateAfterSignal.accountId == null || latestHealth.heartbeat?.accountId == null ||
                        latestHealth.heartbeat.accountId == stateAfterSignal.accountId),
                readProgress = !reachedConnected,
            )
            if (mutableState.value.phase == PlatformRuntimePhase.CONNECTED) reachedConnected = true
        }
    }

    private suspend fun recheckMonitoredLoginState(
        attempt: Long,
        allowVerifiedAccount: Boolean,
        readProgress: Boolean,
        urgent: Boolean = false,
    ): Boolean {
        if (!startupProgress.isCurrent(attempt) ||
            !loginThrottle.reserveCheck(
                loginNowNanos(), urgent, deadline = (loginDeadlineDelayMillis() ?: Long.MAX_VALUE) <= 1L,
            )
        ) return false
        if (readProgress) readProgress(attempt)
        val observation = captureLoginObservation(attempt) ?: return false
        try {
            refreshObservedLoginState(attempt, allowVerifiedAccount, observation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (restricted: QqNapCatAccessRestricted) {
            loginThrottle.block(loginNowNanos(), restricted = true, retryAfterSeconds = restricted.retryAfterSeconds)
            publishLoginBlocked(observation)
        } catch (_: QqNapCatRequestRejected) {
            loginThrottle.block(loginNowNanos())
            publishLoginBlocked(observation)
        } catch (_: QqLoginActionBlocked) {
            publishLoginBlocked(observation)
        } catch (_: Exception) {
            publishMonitorConnectionFailure(observation)
        }
        return true
    }

    private suspend fun publishLoginBlocked(observation: QqLoginObservationSnapshot) {
        operationMutex.withLock {
            synchronized(startupStateLock) {
                if (closed.get() || !startupProgress.isCurrent(observation.attempt) ||
                    mutableState.value.phase == PlatformRuntimePhase.STOPPING ||
                    mutableState.value.phase == PlatformRuntimePhase.STOPPED
                ) return@withLock
                verifiedOutboundAccount = null
                clearAccountProjection()
                loginPollingEpisodeAttempt = null
                qrWaitStartedNanos = null
                connectionRecheckStartedNanos = null
                cancelHistoryBackfill()
                mutableState.value = PlatformRuntimeState(
                    PlatformRuntimePhase.FAILED,
                    failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
                )
            }
        }
    }

    private suspend fun publishMonitorConnectionFailure(observation: QqLoginObservationSnapshot) {
        operationMutex.withLock {
            synchronized(startupStateLock) {
                if (!isCurrentLoginObservation(observation)) return@withLock
                qrWaitStartedNanos = null
                nativeQrGraceUntilNanos = null
                inboundAdapter.clearStashes()
                val currentProgress = startupProgress.current(observation.attempt) ?: return@withLock
                val connected = oneBotServer?.isConnected == true
                if (mutableState.value.accountId != null) cancelHistoryBackfill()
                clearAccountProjection()
                if (connected) {
                    reportStartupProgress(observation.attempt, QqStartupProgressTracker.CONNECTING_PERCENT)
                }
                val preparation = if (!loginServiceReached && !connected) {
                    guestPreparationWindow.observe(preparationNowNanos(), readGuestProgress())
                } else QqGuestPreparationWindow.Decision.NOT_PREPARING
                val expired = when (preparation) {
                    QqGuestPreparationWindow.Decision.WAIT -> false
                    QqGuestPreparationWindow.Decision.EXHAUSTED -> true
                    QqGuestPreparationWindow.Decision.INITIAL,
                    QqGuestPreparationWindow.Decision.NOT_PREPARING -> connectionRecheckExpired()
                }
                val waitingForPreparation = !expired && (
                    preparation == QqGuestPreparationWindow.Decision.WAIT ||
                        preparation == QqGuestPreparationWindow.Decision.INITIAL
                    )
                if (preparation == QqGuestPreparationWindow.Decision.WAIT) connectionRecheckStartedNanos = null
                loginPollingEpisodeAttempt = observation.attempt.takeUnless { expired }
                mutableState.value = mutableState.value.copy(
                    phase = when {
                        expired -> PlatformRuntimePhase.FAILED
                        connected -> PlatformRuntimePhase.CONNECTING
                        else -> PlatformRuntimePhase.STARTING
                    },
                    progressPercent = maxOf(
                        mutableState.value.progressPercent ?: 0,
                        startupProgress.current(observation.attempt) ?: currentProgress,
                    ),
                    accountId = null,
                    loginChallenge = null,
                    failure = if (waitingForPreparation) null else
                        PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
                )
            }
        }
    }

    /** Called under startupStateLock while the current connection is being reverified. */
    private fun connectionRecheckExpired(): Boolean {
        val started = connectionRecheckStartedNanos ?: System.nanoTime().also { connectionRecheckStartedNanos = it }
        return System.nanoTime() - started >= CONNECTION_RECHECK_TIMEOUT_MILLIS * NANOS_PER_MILLISECOND
    }

    private suspend fun handleGuestProcessExit(exit: QqGuestExitObservation) {
        var recoveryRequest: QqAutomaticRecoveryRequest? = null
        var previousRecoveryJob: Job? = null
        operationMutex.withLock {
            if (guestProcess !== exit.process || !startupProgress.isCurrent(exit.attempt)) return@withLock
            synchronized(startupStateLock) {
                if (!startupProgress.isCurrent(exit.attempt)) return@withLock
                previousRecoveryJob = automaticRecoveryJob
                automaticRecoveryJob = null
                automaticRecoveryGeneration += 1
                startupProgress.invalidate(exit.attempt)
                loginPollingEpisodeAttempt = null
                inboundAdapter.clearStashes()
                val wasActive = mutableState.value.phase != PlatformRuntimePhase.STOPPED &&
                    mutableState.value.phase != PlatformRuntimePhase.STOPPING
                if (wasActive && isAutomaticRecoveryAllowedLocked() &&
                    loginThrottle.allowGuestRecovery(loginNowNanos())
                ) {
                    consecutiveGuestFailureCount += 1
                    if (consecutiveGuestFailureCount <= MAX_AUTOMATIC_RECOVERY_FAILURES) {
                        recoveryRequest = QqAutomaticRecoveryRequest(
                            generation = automaticRecoveryGeneration,
                            failureCount = consecutiveGuestFailureCount,
                        )
                        mutableState.value = recoveryPendingState()
                    } else {
                        automaticRecoverySuppressed = true
                        mutableState.value = recoveryFailedState()
                    }
                } else if (!closed.get() && mutableState.value.phase != PlatformRuntimePhase.STOPPING) {
                    mutableState.value = recoveryFailedState()
                }
            }
            previousRecoveryJob?.cancel()
            networkRecoveryJob?.cancelAndJoin()
            networkRecoveryJob = null
            pendingNetworkRecoverySignal.set(null)
            cancelHistoryBackfill()
            stashReplayJob?.cancelAndJoin()
            stashReplayJob = null
            oneBotServer?.close()
            oneBotServer = null
            oneBotTransportHealth = null
            pendingGuestExit = null
            guestProcess = null
            clearAccountProjection()
            if (recoveryRequest != null) {
                beforeRecoveryScheduleOverride?.invoke()
                scheduleAutomaticRecovery(checkNotNull(recoveryRequest))
            }
        }
    }

    private fun recoveryPendingState() = PlatformRuntimeState(
        phase = PlatformRuntimePhase.CONNECTING,
        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
    )

    private fun recoveryFailedState() = PlatformRuntimeState(
        phase = PlatformRuntimePhase.FAILED,
        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.STARTUP, retryable = true),
    )

    private fun isAutomaticRecoveryAllowedLocked(): Boolean =
        !closed.get() && !automaticRecoverySuppressed && manualLoginWaitGeneration == null &&
            settingsStore.autoLoginSettings.value.enabled && runtimeHost != null && activeInboundSink != null

    private fun invalidateAutomaticRecovery(suppress: Boolean): Boolean {
        var previous: Job? = null
        val wasActive = synchronized(startupStateLock) {
            automaticRecoveryGeneration += 1
            if (suppress) automaticRecoverySuppressed = true
            previous = automaticRecoveryJob
            automaticRecoveryJob = null
            previous?.isActive == true
        }
        previous?.cancel()
        return wasActive
    }

    private fun scheduleAutomaticRecovery(request: QqAutomaticRecoveryRequest) {
        val job = runtimeScope.launch(start = CoroutineStart.LAZY) {
            runAutomaticRecovery(request)
        }
        val shouldStart = synchronized(startupStateLock) {
            if (request.generation != automaticRecoveryGeneration || !isAutomaticRecoveryAllowedLocked()) {
                false
            } else {
                automaticRecoveryJob?.cancel()
                automaticRecoveryJob = job
                true
            }
        }
        if (shouldStart) job.start() else job.cancel()
    }

    private suspend fun runAutomaticRecovery(request: QqAutomaticRecoveryRequest) {
        var failureCount = request.failureCount
        var recoveryAttempt: Long? = null
        var recoveryStartupInProgress = false
        try {
            while (true) {
                waitForAutomaticRecovery(recoveryDelayMillis(failureCount))
                val result = operationMutex.withLock {
                    val canContinue = synchronized(startupStateLock) {
                        request.generation == automaticRecoveryGeneration && isAutomaticRecoveryAllowedLocked()
                    }
                    if (!canContinue) {
                        transitionAfterRecoveryDisabled(request.generation)
                        return@withLock QqAutomaticRecoveryStartResult.Stop
                    }
                    val host = runtimeHost
                        ?: return@withLock QqAutomaticRecoveryStartResult.Stop
                    try {
                        recoveryStartupInProgress = true
                        startGuestLocked(host, scanOnly = quickLoginSuppressed) { attempt -> recoveryAttempt = attempt }
                        recoveryStartupInProgress = false
                        QqAutomaticRecoveryStartResult.Started(
                            recoveryAttempt ?: return@withLock QqAutomaticRecoveryStartResult.Stop,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val retry = synchronized(startupStateLock) {
                            if (request.generation != automaticRecoveryGeneration) {
                                return@synchronized null
                            }
                            consecutiveGuestFailureCount += 1
                            val continueAutomatically = false
                            if (!continueAutomatically && consecutiveGuestFailureCount >
                                MAX_AUTOMATIC_RECOVERY_FAILURES
                            ) {
                                automaticRecoverySuppressed = true
                            }
                            if (!continueAutomatically) automaticRecoveryJob = null
                            val resultState = if (continueAutomatically) {
                                recoveryPendingState()
                            } else {
                                recoveryFailedState().copy(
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
                            QqAutomaticRecoveryFailureDecision(
                                shouldRetry = continueAutomatically,
                                resultingState = resultState,
                                failureCount = consecutiveGuestFailureCount,
                            )
                        }
                        if (retry == null) {
                            QqAutomaticRecoveryStartResult.Stop
                        } else {
                            withContext(NonCancellable) {
                                runCatching { stopGuestLocked(retry.resultingState) }
                            }
                            if (guestProcess != null) {
                                QqAutomaticRecoveryStartResult.Stop
                            } else if (retry.shouldRetry) {
                                QqAutomaticRecoveryStartResult.Retry(retry.failureCount)
                            } else {
                                QqAutomaticRecoveryStartResult.Stop
                            }
                        }
                    }
                }
                when (result) {
                    is QqAutomaticRecoveryStartResult.Started -> {
                        awaitStableAutomaticRecovery(request.generation, result.attempt)
                        return
                    }
                    is QqAutomaticRecoveryStartResult.Retry -> failureCount = result.failureCount
                    QqAutomaticRecoveryStartResult.Stop -> return
                }
            }
        } catch (cancelled: CancellationException) {
            val interruptedAttempt = recoveryAttempt
            if (recoveryStartupInProgress && interruptedAttempt != null) {
                withContext(NonCancellable) {
                    operationMutex.withLock {
                        if (startupProgress.isCurrent(interruptedAttempt)) {
                            runCatching { stopGuestLocked() }
                        }
                    }
                }
            }
            throw cancelled
        } finally {
            val currentJob = currentCoroutineContext()[Job]
            synchronized(startupStateLock) {
                if (request.generation == automaticRecoveryGeneration && automaticRecoveryJob === currentJob) {
                    automaticRecoveryJob = null
                }
            }
        }
    }

    private suspend fun waitForAutomaticRecovery(delayMillis: Long) {
        val delayOverride = recoveryDelayOverride
        if (delayOverride == null) delay(delayMillis) else delayOverride(delayMillis)
    }

    private suspend fun transitionAfterRecoveryDisabled(generation: Long) {
        synchronized(startupStateLock) {
            if (generation != automaticRecoveryGeneration || closed.get() || guestProcess?.isAlive == true) return
            if (!settingsStore.autoLoginSettings.value.enabled && !automaticRecoverySuppressed) {
                manualLoginWaitGeneration = ++nextManualLoginWaitGeneration
                mutableState.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
            } else if (mutableState.value.phase != PlatformRuntimePhase.STOPPING) {
                mutableState.value = recoveryFailedState()
            }
        }
    }

    private suspend fun awaitStableAutomaticRecovery(generation: Long, attempt: Long) {
        while (true) {
            if (!isRecoveryGenerationCurrent(generation) || startupProgress.currentAttempt() != attempt) return
            if (mutableState.value.phase != PlatformRuntimePhase.CONNECTED) {
                val next = mutableState.first { state ->
                    startupProgress.currentAttempt() != attempt ||
                        state.phase == PlatformRuntimePhase.CONNECTED ||
                        state.phase == PlatformRuntimePhase.FAILED ||
                        state.phase == PlatformRuntimePhase.STOPPED ||
                        state.phase == PlatformRuntimePhase.STOPPING
                }
                if (startupProgress.currentAttempt() != attempt || next.phase == PlatformRuntimePhase.FAILED ||
                    next.phase == PlatformRuntimePhase.STOPPED || next.phase == PlatformRuntimePhase.STOPPING
                ) return
                continue
            }
            val disconnected = withTimeoutOrNull(STABLE_CONNECTED_RECOVERY_RESET_MILLIS) {
                mutableState.first { state ->
                    startupProgress.currentAttempt() != attempt || state.phase != PlatformRuntimePhase.CONNECTED
                }
            }
            if (disconnected == null) {
                synchronized(startupStateLock) {
                    if (generation == automaticRecoveryGeneration && startupProgress.isCurrent(attempt) &&
                        mutableState.value.phase == PlatformRuntimePhase.CONNECTED
                    ) {
                        consecutiveGuestFailureCount = 0
                    }
                }
                return
            }
        }
    }

    private fun isRecoveryGenerationCurrent(generation: Long): Boolean = synchronized(startupStateLock) {
        generation == automaticRecoveryGeneration && !automaticRecoverySuppressed && !closed.get()
    }

    private fun recoveryDelayMillis(failureCount: Int): Long = when (failureCount) {
        1 -> FIRST_AUTOMATIC_RECOVERY_DELAY_MILLIS
        2 -> SECOND_AUTOMATIC_RECOVERY_DELAY_MILLIS
        else -> THIRD_AUTOMATIC_RECOVERY_DELAY_MILLIS
    }

    private fun currentOneBotTransportHealth(attempt: Long): QqOneBotTransportHealth? =
        oneBotTransportHealth?.takeIf { health ->
            health.attempt == attempt && oneBotServer === health.server && health.server.isConnected &&
                health.server.connectionRevision == health.connectionRevision
        }

    private fun isLoginPollingEpisode(attempt: Long): Boolean =
        synchronized(startupStateLock) { loginPollingEpisodeAttempt == attempt }

    private fun loginDeadlineDelayMillis(): Long? = synchronized(startupStateLock) {
        listOfNotNull(
            qrWaitStartedNanos?.let { it + QR_WAIT_TIMEOUT_MILLIS * NANOS_PER_MILLISECOND },
            nativeQrGraceUntilNanos,
            connectionRecheckStartedNanos?.let { it + CONNECTION_RECHECK_TIMEOUT_MILLIS * NANOS_PER_MILLISECOND },
        ).minOrNull()?.let(::millisUntilDeadline)
    }

    private fun millisUntilDeadline(deadlineNanos: Long): Long {
        val remainingNanos = (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
        if (remainingNanos == 0L) return 0L
        return ((remainingNanos - 1L) / NANOS_PER_MILLISECOND) + 1L
    }

    private fun heartbeatWaitMillis(
        health: QqOneBotTransportHealth?,
        heartbeatToken: Long?,
        handledHeartbeatTimeoutToken: Long?,
    ): Long? {
        if (health == null || heartbeatToken == null || heartbeatToken == handledHeartbeatTimeoutToken) return null
        val interval = health.heartbeat?.intervalMillis
            ?.coerceIn(MIN_HEARTBEAT_INTERVAL_MILLIS, MAX_HEARTBEAT_INTERVAL_MILLIS)
            ?: DEFAULT_HEARTBEAT_INTERVAL_MILLIS
        val timeoutNanos = interval * HEARTBEAT_TIMEOUT_MULTIPLIER * NANOS_PER_MILLISECOND
        val elapsedNanos = (System.nanoTime() - heartbeatToken).coerceAtLeast(0L)
        val remainingNanos = (timeoutNanos - elapsedNanos).coerceAtLeast(0L)
        return (remainingNanos / NANOS_PER_MILLISECOND).coerceAtLeast(1L)
    }

    private fun markHeartbeatTimedOut(
        attempt: Long,
        health: QqOneBotTransportHealth,
        expectedHeartbeatToken: Long,
    ): Boolean = synchronized(startupStateLock) {
        if (!isCurrentOneBotTransport(attempt, health.server, health.connectionRevision, connected = true)) {
            return@synchronized false
        }
        val latestHealth = oneBotTransportHealth?.takeIf {
            it.attempt == attempt && it.server === health.server && it.connectionRevision == health.connectionRevision
        } ?: return@synchronized false
        val latestHeartbeatToken = latestHealth.heartbeatAtNanos ?: latestHealth.connectedAtNanos
        if (latestHeartbeatToken != expectedHeartbeatToken) return@synchronized false
        val latestInterval = latestHealth.heartbeat?.intervalMillis
            ?.coerceIn(MIN_HEARTBEAT_INTERVAL_MILLIS, MAX_HEARTBEAT_INTERVAL_MILLIS)
            ?: DEFAULT_HEARTBEAT_INTERVAL_MILLIS
        val latestTimeoutNanos = latestInterval * HEARTBEAT_TIMEOUT_MULTIPLIER * NANOS_PER_MILLISECOND
        if ((System.nanoTime() - latestHeartbeatToken).coerceAtLeast(0L) < latestTimeoutNanos) {
            return@synchronized false
        }
        val current = mutableState.value
        if (current.phase != PlatformRuntimePhase.CONNECTED) return@synchronized false
        loginObservationRevision += 1
        cancelHistoryBackfill()
        inboundAdapter.clearStashes()
        verifiedOutboundAccount = null
        clearAccountProjection()
        mutableState.value = current.copy(
            phase = PlatformRuntimePhase.CONNECTING,
            accountId = null,
            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
        )
        true
    }

    /** The WebUI can answer before the native login service has initialized. */
    private fun publishNativeInitialization(observation: QqLoginObservationSnapshot): Boolean =
        synchronized(startupStateLock) {
            if (nativeLoginReady || !isCurrentLoginObservation(observation)) return@synchronized false
            val now = preparationNowNanos()
            val started = nativeInitializationStartedNanos ?: now.also { nativeInitializationStartedNanos = it }
            val expired = now - started >= NATIVE_INITIALIZATION_TIMEOUT_NANOS
            connectionRecheckStartedNanos = null
            qrWaitStartedNanos = null
            nativeQrGraceUntilNanos = null
            loginPollingEpisodeAttempt = observation.attempt.takeUnless { expired }
            mutableState.value = mutableState.value.copy(
                phase = if (expired) PlatformRuntimePhase.FAILED else PlatformRuntimePhase.STARTING,
                accountId = null,
                loginChallenge = null,
                failure = if (expired) PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true) else null,
            )
            true
        }

    private suspend fun refreshObservedLoginState(
        attempt: Long,
        allowVerifiedAccount: Boolean = true,
        observation: QqLoginObservationSnapshot? = captureLoginObservation(attempt),
    ) {
        val currentObservation = observation ?: return
        if (!loginApi.isReachable()) throw IOException("NapCat login service is not available")
        synchronized(startupStateLock) {
            if (isCurrentLoginObservation(currentObservation)) loginServiceReached = true
        }
        var login = try {
            loginApi.status()
        } catch (notReady: QqNapCatStatusNotReady) {
            if (publishNativeInitialization(currentObservation)) return
            throw notReady
        }
        val initializing = synchronized(startupStateLock) {
            !nativeLoginReady && !login.isLoggedIn && !login.isOffline && login.qrContent == null &&
                login.loginPhase != null && login.loginPhase !in setOf(
                    "ready", "waiting_qrcode", "generating_qrcode", "offline", "reconnecting",
                )
        }
        if (initializing && publishNativeInitialization(currentObservation)) return
        synchronized(startupStateLock) {
            if (isCurrentLoginObservation(currentObservation)) {
                if (!nativeLoginReady && !login.isLoggedIn && !login.isOffline && login.qrContent == null &&
                    (login.loginPhase == null || login.loginPhase in setOf("ready", "waiting_qrcode", "generating_qrcode")) &&
                    !nativeQrGraceStarted
                ) {
                    nativeQrGraceStarted = true
                    nativeQrGraceUntilNanos = System.nanoTime() + NATIVE_QR_GRACE_MILLIS * NANOS_PER_MILLISECOND
                }
                // WebUI reports waiting_qrcode even before the native refresh callback is bound.
                val nativeReady = !login.isOffline && (login.isLoggedIn || login.qrContent != null ||
                    login.loginPhase == null || login.loginPhase == "ready")
                if (nativeReady) {
                    nativeLoginReady = true
                    nativeInitializationStartedNanos = null
                } else if (login.isOffline || login.loginPhase !in setOf("waiting_qrcode", "generating_qrcode")) {
                    nativeQrGraceUntilNanos = null
                }
            }
        }
        if (login.kickedOffline && !login.isLoggedIn && !login.isOffline && login.qrContent == null &&
            restartForScanAfterKick(currentObservation)
        ) return
        val phaseReady = login.loginPhase in setOf(null, "ready", "waiting_qrcode", "generating_qrcode")
        loginThrottle.observeLogin(
            loggedIn = login.isLoggedIn,
            offline = login.isOffline || (login.qrContent == null && !phaseReady),
        )
        if (loginThrottle.canLookUpQuick() && !quickLoginSuppressed && !login.isLoggedIn && !login.isOffline && (login.qrContent != null ||
                login.loginPhase in setOf("ready", "waiting_qrcode", "generating_qrcode"))) {
            operationMutex.withLock {
                val selected = synchronized(startupStateLock) {
                    if (!isCurrentLoginObservation(currentObservation) || guestProcess?.isAlive != true ||
                        quickLoginAttempt == attempt
                    ) return@withLock
                    quickLoginAttempt = attempt
                    savedLoginAccount.read()
                }
                if (selected != null) {
                    quickLoginListChecks += 1
                    val result = try {
                        loginApi.quickLogin(selected) {
                            !quickLoginSuppressed && synchronized(startupStateLock) {
                                isCurrentLoginObservation(currentObservation) && loginThrottle.reserveQuick(loginNowNanos())
                            }
                        }
                    } catch (restricted: QqNapCatAccessRestricted) {
                        loginThrottle.block(loginNowNanos(), restricted = true, retryAfterSeconds = restricted.retryAfterSeconds)
                        throw restricted
                    } catch (cancelled: CancellationException) {
                        loginThrottle.block(loginNowNanos())
                        throw cancelled
                    }
                    if (result == QqQuickLoginResult.REJECTED_OR_UNKNOWN) loginThrottle.block(loginNowNanos())
                    if (result == QqQuickLoginResult.REJECTED_OR_UNKNOWN) throw QqLoginActionBlocked()
                    if (result == QqQuickLoginResult.SUBMISSION_REJECTED) {
                        // NapCat requests a new QR itself. Discard the pre-submission snapshot.
                        synchronized(startupStateLock) {
                            if (!isCurrentLoginObservation(currentObservation)) return
                            awaitingQuickFallbackQr = true
                            login = login.copy(qrContent = null)
                        }
                    }
                    if (result == QqQuickLoginResult.SUBMITTED) quickSubmissionNanos = System.nanoTime()
                    if (result == QqQuickLoginResult.SUBMITTED || result == QqQuickLoginResult.FINISHED) {
                        synchronized(startupStateLock) {
                            if (isCurrentLoginObservation(currentObservation)) nativeLoginReady = true
                        }
                    }
                    if ((result == QqQuickLoginResult.LIST_PENDING || result == QqQuickLoginResult.NOT_SUBMITTED) &&
                        quickLoginListChecks < MAX_QUICK_LOGIN_LIST_CHECKS &&
                        synchronized(startupStateLock) {
                            startupProgress.isCurrent(attempt) && !quickLoginSuppressed &&
                                savedLoginAccount.read() == selected
                        }) {
                        quickLoginAttempt = null
                    }
                }
            }
        }
        if (awaitingQuickFallbackQr && login.hasLoginError) login = login.copy(qrContent = null)
        if (!login.isLoggedIn && !login.isOffline && login.qrContent == null) {
            val shouldRefresh = synchronized(startupStateLock) {
                if (!isCurrentLoginObservation(currentObservation) || guestProcess?.isAlive != true) return
                if (qrWaitStartedNanos == null) qrWaitStartedNanos = System.nanoTime()
                val graceUntil = nativeQrGraceUntilNanos
                val waitingForNativeQr = graceUntil != null && System.nanoTime() < graceUntil
                if (!waitingForNativeQr) nativeQrGraceUntilNanos = null
                val quickPending = quickSubmissionNanos?.let {
                    System.nanoTime() - it < QUICK_LOGIN_GRACE_MILLIS * NANOS_PER_MILLISECOND
                } == true
                val coolingDown = qrNextRefreshNanos?.let { System.nanoTime() < it } == true
                if (awaitingQuickFallbackQr || !nativeLoginReady || !phaseReady || waitingForNativeQr || quickPending || coolingDown ||
                    automaticQrRefreshAttempts >= MAX_AUTOMATIC_QR_REFRESH_ATTEMPTS ||
                    !loginThrottle.reserveAutomaticQr(loginNowNanos())
                ) false
                else {
                    automaticQrRefreshAttempts += 1
                    qrNextRefreshNanos = System.nanoTime() + QR_REFRESH_RETRY_MILLIS * NANOS_PER_MILLISECOND
                    true
                }
            }
            if (shouldRefresh) {
                try {
                    val result = loginApi.refreshQr()
                    if (result.content != null) login = login.copy(qrContent = result.content)
                    else if (result.restarting) synchronized(startupStateLock) {
                        if (isCurrentLoginObservation(currentObservation)) automaticQrRefreshAttempts--
                    }
                } catch (cancelled: CancellationException) {
                    loginThrottle.block(loginNowNanos())
                    throw cancelled
                } catch (failure: IOException) {
                    loginThrottle.block(
                        loginNowNanos(), restricted = failure is QqNapCatAccessRestricted,
                        retryAfterSeconds = (failure as? QqNapCatAccessRestricted)?.retryAfterSeconds,
                    )
                    if (failure is QqNapCatAccessRestricted) throw failure
                    throw QqLoginActionBlocked()
                }
            }
        }
        val verifiedAccount = if (allowVerifiedAccount) resolveOneBotAccount(login) else null
        operationMutex.withLock {
            val candidateId = synchronized(startupStateLock) {
                if (!isCurrentLoginObservation(currentObservation)) return@withLock
                verifiedAccount?.accountId?.takeIf {
                    isCurrentOneBotAccount(verifiedAccount) &&
                        (savedLoginAccount.read()?.let { selected -> selected == it } ?: true)
                }
            }
            val preparedPolicy = candidateId?.let { settingsStore.prepareAccount(it) }
            synchronized(startupStateLock) {
                if (!isCurrentLoginObservation(currentObservation)) return@withLock
                val latestHealth = currentOneBotTransportHealth(attempt)
                val verifiedId = verifiedAccount?.takeIf { verified ->
                    val heartbeat = latestHealth?.heartbeat
                    latestHealth != null && heartbeat?.isHealthy != false &&
                        (heartbeat?.accountId == null || heartbeat.accountId == verified.accountId) &&
                        isCurrentOneBotAccount(verified)
                }?.accountId
                val targetMatches = verifiedId == null || (savedLoginAccount.read()?.let { it == verifiedId } ?: true)
                val acceptedIdentity = verifiedId != null && targetMatches &&
                    preparedPolicy?.accountId == verifiedId
                val accountId = verifiedId?.takeIf { acceptedIdentity }
                if (accountId != null) loginThrottle.connected(loginNowNanos())
                val identityRejected = verifiedId != null && !targetMatches
                val policyFailed = verifiedId != null && targetMatches && !acceptedIdentity
                val accountVerificationRejected = login.isLoggedIn && allowVerifiedAccount &&
                    verifiedAccount != null && accountId == null
                verifiedOutboundAccount = verifiedAccount?.takeIf { accountId != null }
                if (accountId != null) {
                    settingsStore.activate(checkNotNull(preparedPolicy))
                    quickLoginAttempt = attempt
                    savedLoginAccount.save(accountId)
                    verifiedLoginAttempt = attempt
                    quickLoginSuppressed = false
                }
                if (accountId == null) clearAccountProjection()
                val challenge = if (login.isLoggedIn) {
                    clearQrChallengeCache()
                    null
                } else {
                    loginChallenge(login.qrContent.takeUnless { login.isOffline })
                }
                if (login.isLoggedIn || challenge != null) awaitingQuickFallbackQr = false
                if (login.isLoggedIn || login.isOffline || challenge != null) {
                    nativeQrGraceUntilNanos = null
                    automaticQrRefreshAttempts = 0
                    qrWaitStartedNanos = null
                    qrNextRefreshNanos = null
                }
                val qrRefreshExhausted = !login.isLoggedIn && !login.isOffline && challenge == null &&
                    qrWaitStartedNanos?.let {
                        System.nanoTime() - it >= QR_WAIT_TIMEOUT_MILLIS * NANOS_PER_MILLISECOND
                    } == true
                val needsConnectionRecheck = accountId == null && (login.isOffline || login.isLoggedIn)
                val connectionRecheckExhausted = needsConnectionRecheck && connectionRecheckExpired()
                if (!needsConnectionRecheck) connectionRecheckStartedNanos = null
                clearStashesForAccountChange(login.isLoggedIn, accountId)
                if (mutableState.value.accountId != null && mutableState.value.accountId != accountId) {
                    cancelHistoryBackfill()
                }
                val currentProgress = when {
                    accountId != null || challenge != null ->
                        reportStartupProgress(attempt, QqStartupProgressTracker.COMPLETE_PERCENT)
                    login.isLoggedIn ->
                        reportStartupProgress(attempt, QqStartupProgressTracker.CONNECTING_PERCENT)
                    else -> startupProgress.current(attempt)
                } ?: return@withLock
                val nextPhase = when {
                    accountId != null -> PlatformRuntimePhase.CONNECTED
                    qrRefreshExhausted || connectionRecheckExhausted || identityRejected || policyFailed ->
                        PlatformRuntimePhase.FAILED
                    login.isOffline -> PlatformRuntimePhase.CONNECTING
                    login.isLoggedIn -> PlatformRuntimePhase.CONNECTING
                    login.qrContent != null -> PlatformRuntimePhase.WAITING_FOR_LOGIN
                    else -> PlatformRuntimePhase.STARTING
                }
                if (nextPhase == PlatformRuntimePhase.CONNECTED || nextPhase == PlatformRuntimePhase.FAILED) {
                    loginPollingEpisodeAttempt = null
                } else if (needsConnectionRecheck && guestProcess?.isAlive == true) {
                    loginPollingEpisodeAttempt = attempt
                } else if ((nextPhase == PlatformRuntimePhase.WAITING_FOR_LOGIN ||
                        nextPhase == PlatformRuntimePhase.STARTING) &&
                    guestProcess?.isAlive == true && manualLoginWaitGeneration == null
                ) {
                    loginPollingEpisodeAttempt = attempt
                }
                mutableState.value = PlatformRuntimeState(
                    phase = nextPhase,
                    progressPercent = currentProgress,
                    accountId = accountId,
                    loginChallenge = challenge,
                    failure = when {
                        identityRejected -> PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, retryable = true)
                        policyFailed -> PlatformRuntimeFailure(PlatformRuntimeFailureReason.INTERNAL, retryable = true)
                        qrRefreshExhausted || connectionRecheckExhausted || login.isOffline ||
                            ((!allowVerifiedAccount || accountVerificationRejected) && login.isLoggedIn) ->
                            PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true)
                        else -> null
                    },
                )
            }
        }
        mutableState.value.accountId?.takeIf(::isCurrentAccount)?.let { accountId ->
            scheduleHistoryBackfill(attempt, accountId)
        }
    }

    // Single-process NapCat cannot restart its worker after a kick. Never join the monitor from itself.
    private fun restartForScanAfterKick(observation: QqLoginObservationSnapshot): Boolean {
        val generation = synchronized(startupStateLock) {
            if (!isCurrentLoginObservation(observation) || verifiedLoginAttempt != observation.attempt ||
                automaticRecoverySuppressed
            ) return false
            quickLoginSuppressed = true
            verifiedOutboundAccount = null
            clearAccountProjection()
            mutableState.value = recoveryPendingState()
            automaticRecoveryGeneration
        }
        runtimeScope.launch {
            operationMutex.withLock {
                val host = runtimeHost ?: return@withLock
                if (!isRecoveryGenerationCurrent(generation) ||
                    !synchronized(startupStateLock) { isCurrentLoginObservation(observation) }
                ) return@withLock
                try {
                    stopGuestLocked(recoveryPendingState())
                    if (isRecoveryGenerationCurrent(generation)) {
                        startGuestWithFailureHandlingLocked(host, scanOnly = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Both lifecycle operations already publish the failed state.
                }
            }
        }
        return true
    }

    private fun captureLoginObservation(attempt: Long): QqLoginObservationSnapshot? =
        synchronized(startupStateLock) {
            if (!startupProgress.isCurrent(attempt)) return@synchronized null
            val server = oneBotServer
            QqLoginObservationSnapshot(
                attempt = attempt,
                server = server,
                connectionRevision = server?.connectionRevision,
                observationRevision = loginObservationRevision,
            )
        }

    private fun isCurrentLoginObservation(observation: QqLoginObservationSnapshot): Boolean =
        !closed.get() && startupProgress.isCurrent(observation.attempt) &&
            loginObservationRevision == observation.observationRevision &&
            oneBotServer === observation.server &&
            observation.server?.connectionRevision == observation.connectionRevision

    private suspend fun stopGuestLocked(
        resultingState: PlatformRuntimeState = PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
    ) {
        manualRefreshJob.getAndSet(null)?.cancel()
        manualLoginWaitGeneration = null
        synchronized(startupStateLock) {
            startupProgress.invalidate()
            loginPollingEpisodeAttempt = null
        }
        oneBotTransportHealth = null
        pendingGuestExit = null
        cancelHistoryBackfill()
        var stopped = false
        try {
            inboundAdapter.clearStashes()
            monitorJob?.cancelAndJoin()
            monitorJob = null
            networkRecoveryJob?.cancelAndJoin()
            networkRecoveryJob = null
            pendingNetworkRecoverySignal.set(null)
            stashReplayJob?.cancelAndJoin()
            stashReplayJob = null
            oneBotServer?.close()
            oneBotServer = null
            guestProcess?.let { process ->
                process.stop()
                guestProcess = null
            }
            clearAccountProjection()
            stopped = true
        } finally {
            clearQrChallengeCache()
            synchronized(startupStateLock) {
                mutableState.value = if (stopped) resultingState else recoveryFailedState()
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
        }
    }

    private suspend fun startGuestWithFailureHandlingLocked(host: PlatformRuntimeHost, scanOnly: Boolean = false) {
        try {
            startGuestLocked(host, scanOnly = scanOnly)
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
        return reportGuestProgress(attempt, readGuestProgress())
    }

    private fun readGuestProgress(): Int? = runCatching {
        val file = assets.guestProgressFile()
        if (!file.isFile || file.length() > MAX_PROGRESS_FILE_BYTES) null
        else file.readText(Charsets.UTF_8).trim().toIntOrNull()?.coerceIn(0, 100)
    }.getOrNull()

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

    private fun onOneBotConnectionChanged(
        attempt: Long,
        server: QqOneBotReverseWebSocketServer,
        connected: Boolean,
    ) {
        val connectionRevision = server.connectionRevision
        synchronized(startupStateLock) {
            if (!isCurrentOneBotTransport(attempt, server, connectionRevision, connected)) return
            if (connected) {
                urgentLoginCheck.set(true)
                loginThrottle.requestUrgent(loginNowNanos())
            }
            verifiedOutboundAccount = null
            clearAccountProjection()
            loginObservationRevision += 1
            if (connected) connectionRecheckStartedNanos = null
            if (!connected) cancelHistoryBackfill()
            oneBotTransportHealth = if (connected) {
                QqOneBotTransportHealth(
                    attempt = attempt,
                    server = server,
                    connectionRevision = connectionRevision,
                    connectedAtNanos = System.nanoTime(),
                )
            } else {
                null
            }
            val current = mutableState.value
            if (current.phase == PlatformRuntimePhase.STOPPED || current.phase == PlatformRuntimePhase.STOPPING ||
                current.phase == PlatformRuntimePhase.FAILED
            ) {
                monitorWakeups.trySend(Unit)
                return
            }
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
        monitorWakeups.trySend(Unit)
    }

    private fun observeOneBotHeartbeat(
        attempt: Long,
        server: QqOneBotReverseWebSocketServer,
        connectionRevision: Long,
        heartbeat: QqOneBotHeartbeat,
    ) {
        synchronized(startupStateLock) {
            if (!isCurrentOneBotTransport(attempt, server, connectionRevision, connected = true)) return
            val health = oneBotTransportHealth?.takeIf {
                it.attempt == attempt && it.server === server && it.connectionRevision == connectionRevision
            } ?: return
            oneBotTransportHealth = health.copy(
                heartbeatAtNanos = System.nanoTime(),
                heartbeat = heartbeat,
            )
            val current = mutableState.value
            if (heartbeat.isHealthy && health.heartbeat?.isHealthy == false &&
                current.phase != PlatformRuntimePhase.CONNECTED
            ) {
                loginThrottle.requestUrgent(loginNowNanos())
                urgentLoginCheck.set(true)
            }
            val accountMismatch = current.accountId != null && heartbeat.accountId != null &&
                current.accountId != heartbeat.accountId
            val healthBecameUnhealthy = !heartbeat.isHealthy && health.heartbeat?.isHealthy != false
            if (healthBecameUnhealthy || accountMismatch) loginObservationRevision += 1
            if (!heartbeat.isHealthy || accountMismatch) {
                verifiedOutboundAccount = null
                clearAccountProjection()
                cancelHistoryBackfill()
                inboundAdapter.clearStashes()
                if (current.phase == PlatformRuntimePhase.CONNECTED || current.accountId != null) {
                    mutableState.value = current.copy(
                        phase = PlatformRuntimePhase.CONNECTING,
                        accountId = null,
                        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
                    )
                }
            }
        }
        monitorWakeups.trySend(Unit)
    }

    private fun isCurrentOneBotTransport(
        attempt: Long,
        server: QqOneBotReverseWebSocketServer,
        connectionRevision: Long,
        connected: Boolean,
    ): Boolean = !closed.get() && startupProgress.isCurrent(attempt) && oneBotServer === server &&
        server.connectionRevision == connectionRevision && server.isConnected == connected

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
        if (route.accountId != mutableState.value.accountId) return null
        if (route.contentId != null || route.threadId != null) return null
        val privateId = route.conversationId.removePrefix("private:").takeIf {
            route.scene == PlatformMessageScene.PRIVATE && route.conversationId.startsWith("private:") &&
                QQ_ID_PATTERN.matches(it) && route.actorId == it
        }
        if (privateId != null) return QqOutboundTarget.Private(privateId)
        val groupId = route.conversationId.removePrefix("group:").takeIf {
            route.scene == PlatformMessageScene.GROUP && route.conversationId.startsWith("group:") &&
                QQ_ID_PATTERN.matches(it) && route.actorId == null
        } ?: return null
        return QqOutboundTarget.Group(groupId)
    }

    private fun isCurrentAccount(accountId: String): Boolean {
        val current = mutableState.value
        return !closed.get() && current.phase == PlatformRuntimePhase.CONNECTED &&
            current.accountId == accountId && guestProcess?.isAlive == true && oneBotServer?.isConnected == true
    }

    private fun clearAccountProjection() {
        inboundAdapter.clearMediaSources()
        synchronized(confirmedEchoes) { confirmedEchoes.clear() }
        if (mutableState.value.accountId != null || mutableState.value.phase == PlatformRuntimePhase.CONNECTED) {
            val now = loginNowNanos()
            loginThrottle.disconnected(now)
            loginThrottle.requestUrgent(now)
            loginPollingEpisodeAttempt = startupProgress.currentAttempt()
        }
        settingsStore.deactivate()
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
        const val MAX_QUICK_LOGIN_LIST_CHECKS = 3
        const val MAX_AUTOMATIC_QR_REFRESH_ATTEMPTS = 3
        const val QR_WAIT_TIMEOUT_MILLIS = 60_000L
        const val NATIVE_QR_GRACE_MILLIS = 5_000L
        const val NATIVE_INITIALIZATION_TIMEOUT_NANOS = 300_000_000_000L
        const val QR_REFRESH_RETRY_MILLIS = 5_000L
        const val QUICK_LOGIN_GRACE_MILLIS = 15_000L
        const val CONNECTION_RECHECK_TIMEOUT_MILLIS = 60_000L
        const val GUEST_EXIT_AWAIT_TIMEOUT_MILLIS = 60_000L
        const val GUEST_EXIT_REARM_DELAY_MILLIS = 1_000L
        const val MAX_AUTOMATIC_RECOVERY_FAILURES = 3
        const val FIRST_AUTOMATIC_RECOVERY_DELAY_MILLIS = 1_000L
        const val SECOND_AUTOMATIC_RECOVERY_DELAY_MILLIS = 3_000L
        const val THIRD_AUTOMATIC_RECOVERY_DELAY_MILLIS = 8_000L
        const val STABLE_CONNECTED_RECOVERY_RESET_MILLIS = 60_000L
        const val DEFAULT_HEARTBEAT_INTERVAL_MILLIS = 30_000L
        const val MIN_HEARTBEAT_INTERVAL_MILLIS = 1_000L
        const val MAX_HEARTBEAT_INTERVAL_MILLIS = 300_000L
        const val HEARTBEAT_TIMEOUT_MULTIPLIER = 3L
        const val NANOS_PER_MILLISECOND = 1_000_000L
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
