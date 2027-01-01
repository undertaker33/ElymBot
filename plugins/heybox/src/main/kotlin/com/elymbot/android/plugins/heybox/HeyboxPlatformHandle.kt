package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.android.plugins.heybox.ui.HeyboxSettingsPresenter
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.BotSettingsUiHandle
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebSessionProvider
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Read-only platform lifecycle. Login UI is opened only by the host's explicit refresh action. */
internal class HeyboxPlatformHandle(
    private val installation: ToolInstallationIdentity,
    private val images: HeyboxImageFetcher = HeyboxPublicImages(),
) : PlatformPluginHandle, BotSettingsUiHandle {
    private val gate = Mutex()
    private val closed = AtomicBoolean(false)
    private val stateValue = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
    private val tools = HeyboxTools(installation, images)
    @Volatile private var provider: PlatformWebSessionProvider? = null
    @Volatile private var running = false
    @Volatile private var activeJob: Job? = null
    @Volatile private var confirmedProfile: String? = null

    init { tools.attach(this) }

    override val platformId = "heybox"
    override val state = stateValue.asStateFlow()
    override val capabilities = PlatformCapabilities(accountTypes = setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT))
    override val toolSources = tools.sources
    override val toolDeclarations = tools.declarations
    override fun createSettingsPresenter(): BotSettingsPresenter = HeyboxSettingsPresenter()

    override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) {
        exclusive {
            check(!closed.get())
            running = true
            provider = runtimeHost as? PlatformWebSessionProvider
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
            restore()
        }
    }

    override suspend fun reconnect() {
        exclusive {
            if (closed.get() || provider == null) return@exclusive
            running = true
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)
            restore()
        }
    }

    private suspend fun restore() {
        val host = provider
        if (host == null) {
            failed(HeyboxReadError.WEBVIEW_UNAVAILABLE)
            return
        }
        try {
            val profile = HeyboxWebReader(host).session { account() }
            if (confirmedProfile != null && confirmedProfile != profile) {
                failed(HeyboxReadError.IDENTITY_UNVERIFIED)
                return
            }
            connected(profile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: HeyboxReadFailure) {
            failed(failure.code)
        } catch (_: Exception) {
            failed(HeyboxReadError.UNAVAILABLE)
        }
    }

    override suspend fun refreshLogin() {
        exclusive {
            val host = provider
            if (!running || closed.get() || host == null) throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)
            tools.clear()
            try {
                // The host's single-use foreground permit is in this coroutine context.
                val profile = HeyboxWebReader(host).session {
                    showLogin()
                    account()
                }
                images.resumeAfterLogin()
                connected(profile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HeyboxReadFailure) {
                failed(failure.code)
                throw PlatformLoginException(when (failure.code) {
                    HeyboxReadError.RATE_LIMITED -> PlatformLoginException.Reason.RATE_LIMITED
                    HeyboxReadError.PRIVATE -> PlatformLoginException.Reason.ACCESS_DENIED
                    HeyboxReadError.UNAVAILABLE, HeyboxReadError.WEBVIEW_UNAVAILABLE, HeyboxReadError.LOADING ->
                        PlatformLoginException.Reason.NOT_READY
                    else -> PlatformLoginException.Reason.REJECTED
                })
            } catch (_: Exception) {
                failed(HeyboxReadError.UNAVAILABLE)
                throw PlatformLoginException(PlatformLoginException.Reason.UNKNOWN)
            }
        }
    }

    override suspend fun stop() {
        running = false
        val current = currentCoroutineContext()[Job]
        activeJob?.takeUnless { it === current }?.cancel()
        gate.withLock {
            tools.invalidateCandidates()
            stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        }
    }

    override suspend fun logout() {
        exclusive {
            val host = provider ?: throw PlatformLoginException(PlatformLoginException.Reason.NOT_READY)
            tools.clear()
            stateValue.value = PlatformRuntimeState(
                if (running) PlatformRuntimePhase.WAITING_FOR_LOGIN else PlatformRuntimePhase.STOPPED,
            )
            val result = try {
                host.clearWebSessionData()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed(HeyboxReadError.UNAVAILABLE)
                throw PlatformLoginException(PlatformLoginException.Reason.STORAGE)
            }
            if (result !is PlatformWebResult.Ready) {
                failed(HeyboxReadError.UNAVAILABLE)
                throw PlatformLoginException(PlatformLoginException.Reason.STORAGE)
            }
            confirmedProfile = null
            stateValue.value = PlatformRuntimeState(
                if (running) PlatformRuntimePhase.WAITING_FOR_LOGIN else PlatformRuntimePhase.STOPPED,
            )
        }
    }

    /** Bind the whole operation to a verified account, then recheck before exposing its result. */
    suspend fun <T> withReader(
        context: ToolExecutionContext,
        onVerified: (String) -> Unit = {},
        block: suspend (HeyboxWebReader, HeyboxWebReader.Page, String) -> T,
    ): T = exclusive {
        val host = provider
        val profile = confirmedProfile
        if (closed.get() || !running || host == null || profile == null ||
            stateValue.value.phase != PlatformRuntimePhase.CONNECTED || context.installationIdentity != installation
        ) throw HeyboxReadFailure(HeyboxReadError.LOGIN_REQUIRED)
        val reader = HeyboxWebReader(host)
        try {
            val result = reader.session {
                if (account() != profile) throw HeyboxReadFailure(HeyboxReadError.IDENTITY_UNVERIFIED)
                val result = block(reader, this, profile)
                if (account() != profile) throw HeyboxReadFailure(HeyboxReadError.IDENTITY_UNVERIFIED)
                result
            }
            onVerified(profile)
            result
        } catch (cancelled: CancellationException) {
            tools.invalidateCandidates()
            throw cancelled
        } catch (failure: HeyboxReadFailure) {
            if (failure.code in setOf(HeyboxReadError.LOGIN_REQUIRED, HeyboxReadError.IDENTITY_UNVERIFIED,
                    HeyboxReadError.CHALLENGE, HeyboxReadError.RATE_LIMITED, HeyboxReadError.UNAVAILABLE,
                    HeyboxReadError.WEBVIEW_UNAVAILABLE)
            ) {
                tools.invalidateCandidates()
                failed(failure.code)
            } else if (failure.code in setOf(HeyboxReadError.PRIVATE, HeyboxReadError.SCAN_LIMIT,
                    HeyboxReadError.AUTHOR_MISMATCH, HeyboxReadError.TARGET_MISMATCH)
            ) tools.invalidateCandidates()
            throw failure
        } catch (_: Exception) {
            tools.invalidateCandidates()
            throw HeyboxReadFailure(HeyboxReadError.UNAVAILABLE)
        }
    }

    fun imageAccount(): String? = confirmedProfile?.takeIf {
        running && !closed.get() && stateValue.value.phase == PlatformRuntimePhase.CONNECTED
    }

    private suspend fun <T> exclusive(block: suspend () -> T): T = gate.withLock {
        val job = currentCoroutineContext()[Job]
        activeJob = job
        try { block() } finally { if (activeJob === job) activeJob = null }
    }

    private fun connected(profile: String) {
        if (confirmedProfile != profile) tools.clear()
        confirmedProfile = profile
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = profile.substringAfterLast('/'))
    }

    private fun failed(code: HeyboxReadError) {
        tools.invalidateCandidates()
        stateValue.value = if (code in setOf(HeyboxReadError.LOGIN_REQUIRED, HeyboxReadError.IDENTITY_UNVERIFIED,
                HeyboxReadError.CHALLENGE)
        ) PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN,
            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, retryable = false))
        else PlatformRuntimeState(PlatformRuntimePhase.FAILED,
            failure = PlatformRuntimeFailure(
                when (code) {
                    HeyboxReadError.WEBVIEW_UNAVAILABLE -> PlatformRuntimeFailureReason.STARTUP
                    HeyboxReadError.LOADING, HeyboxReadError.STRUCTURE, HeyboxReadError.NAVIGATION ->
                        PlatformRuntimeFailureReason.PROTOCOL
                    else -> PlatformRuntimeFailureReason.CONNECTION
                },
                retryable = code != HeyboxReadError.RATE_LIMITED && code != HeyboxReadError.WEBVIEW_UNAVAILABLE,
            ))
    }

    override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult =
        PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_SCENE, retryable = false)

    override suspend fun copyMedia(
        reference: MediaResourceReference,
        destination: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult = PlatformMediaReadResult.Unsupported

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running = false
        activeJob?.cancel()
        provider = null
        confirmedProfile = null
        tools.close()
        images.close()
        stateValue.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
    }
}
