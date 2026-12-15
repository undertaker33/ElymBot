package com.elymbot.android.runtime.background

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStore
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.core.contract.PlatformRuntimePhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal enum class ForegroundRuntimeRequirement {
    UNKNOWN,
    REQUIRED,
    NOT_REQUIRED,
}

internal enum class ForegroundServiceObservation {
    UNKNOWN,
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
}

internal enum class ForegroundWakeLockObservation {
    UNKNOWN,
    HELD,
    NOT_HELD,
}

internal data class ForegroundRuntimeObservation(
    val requirement: ForegroundRuntimeRequirement,
    val service: ForegroundServiceObservation,
    val wakeLock: ForegroundWakeLockObservation,
)

/** Internal platform lifecycle facts, independent of the main-session UI authorization. */
internal data class PlatformRuntimeObservationSnapshot(
    val restorationComplete: Boolean,
    val connections: List<PlatformConnectionState> = emptyList(),
)

private val foregroundActivePhases = setOf(
    PlatformRuntimePhase.PREPARING,
    PlatformRuntimePhase.STARTING,
    PlatformRuntimePhase.WAITING_FOR_LOGIN,
    PlatformRuntimePhase.CONNECTING,
    PlatformRuntimePhase.CONNECTED,
    PlatformRuntimePhase.STOPPING,
)

/** Projects the actual platform lifecycle; STOPPING remains active until the host confirms STOPPED. */
internal fun PlatformConnectionsState.foregroundRuntimeRequirement(): ForegroundRuntimeRequirement {
    return PlatformRuntimeObservationSnapshot(
        restorationComplete = authorized && restorationComplete,
        connections = connections,
    ).foregroundRuntimeRequirement()
}

/** Uses the same phase projection for the service and diagnostics without exposing UI operations. */
internal fun PlatformRuntimeObservationSnapshot.foregroundRuntimeRequirement(): ForegroundRuntimeRequirement {
    if (!restorationComplete) return ForegroundRuntimeRequirement.UNKNOWN
    if (connections.any { connection -> connection.runtime?.phase?.let(foregroundActivePhases::contains) == true }) {
        return ForegroundRuntimeRequirement.REQUIRED
    }
    if (connections.any { connection ->
            connection.availability in setOf(PlatformAvailability.Restoring, PlatformAvailability.Unavailable) ||
                (connection.availability == PlatformAvailability.Active && connection.runtime == null)
        }
    ) return ForegroundRuntimeRequirement.UNKNOWN
    return ForegroundRuntimeRequirement.NOT_REQUIRED
}

/** Serializes desired runtime state with start requests, promotion, and stops. */
internal class PlatformForegroundRuntimeState {
    private var requirement = ForegroundRuntimeRequirement.UNKNOWN
    private var pendingStartRequestId: Long? = null
    private var activeServiceInstanceId: Long? = null
    private var currentServiceInstanceId: Long? = null
    private var observedService = ForegroundServiceObservation.UNKNOWN
    private var observedWakeLock = ForegroundWakeLockObservation.NOT_HELD
    private var startRetryBlocked = false
    private var nextStartRequestId = 1L
    private var nextServiceInstanceId = 1L

    @Synchronized
    fun publish(value: ForegroundRuntimeRequirement) {
        val changed = requirement != value
        requirement = value
        if (value == ForegroundRuntimeRequirement.NOT_REQUIRED ||
            (changed && value == ForegroundRuntimeRequirement.REQUIRED)
        ) {
            startRetryBlocked = false
        }
    }

    @Synchronized
    fun current(): ForegroundRuntimeRequirement = requirement

    @Synchronized
    fun observation(): ForegroundRuntimeObservation {
        val service = when {
            observedService != ForegroundServiceObservation.UNKNOWN -> observedService
            pendingStartRequestId != null -> ForegroundServiceObservation.STARTING
            requirement == ForegroundRuntimeRequirement.UNKNOWN -> ForegroundServiceObservation.UNKNOWN
            else -> ForegroundServiceObservation.STOPPED
        }
        return ForegroundRuntimeObservation(requirement, service, observedWakeLock)
    }

    @Synchronized
    fun shouldRunService(): Boolean = requirement == ForegroundRuntimeRequirement.REQUIRED

    @Synchronized
    fun allocateServiceInstanceId(): Long {
        val instanceId = nextServiceInstanceId++
        currentServiceInstanceId = instanceId
        observedService = ForegroundServiceObservation.STARTING
        observedWakeLock = ForegroundWakeLockObservation.UNKNOWN
        return instanceId
    }

    @Synchronized
    fun serviceWakeLockChanged(serviceInstanceId: Long, isHeld: Boolean?) {
        if (currentServiceInstanceId != serviceInstanceId) return
        observedWakeLock = when (isHeld) {
            true -> ForegroundWakeLockObservation.HELD
            false -> ForegroundWakeLockObservation.NOT_HELD
            null -> ForegroundWakeLockObservation.UNKNOWN
        }
    }

    @Synchronized
    fun serviceIsActive(serviceInstanceId: Long): Boolean = activeServiceInstanceId == serviceInstanceId

    @Synchronized
    fun serviceStopping(serviceInstanceId: Long) {
        if (currentServiceInstanceId == serviceInstanceId) {
            observedService = ForegroundServiceObservation.STOPPING
        }
    }

    @Synchronized
    fun beginStartRequest(): Long? {
        if (requirement != ForegroundRuntimeRequirement.REQUIRED ||
            pendingStartRequestId != null ||
            activeServiceInstanceId != null ||
            startRetryBlocked
        ) {
            return null
        }
        val requestId = nextStartRequestId++
        pendingStartRequestId = requestId
        return requestId
    }

    @Synchronized
    fun isStartRequestCurrent(requestId: Long): Boolean =
        requirement == ForegroundRuntimeRequirement.REQUIRED && pendingStartRequestId == requestId

    @Synchronized
    fun cancelUnsentStartRequest(requestId: Long) {
        if (pendingStartRequestId == requestId) pendingStartRequestId = null
    }

    @Synchronized
    fun expirePendingStartRequest(requestId: Long): Boolean {
        if (pendingStartRequestId != requestId) return false
        pendingStartRequestId = null
        if (requirement == ForegroundRuntimeRequirement.REQUIRED) startRetryBlocked = true
        return true
    }

    @Synchronized
    fun startRequestFailed(requestId: Long) {
        if (pendingStartRequestId == requestId) pendingStartRequestId = null
        if (requirement == ForegroundRuntimeRequirement.REQUIRED) startRetryBlocked = true
    }

    /** Called only after startForeground succeeds; callbacks execute atomically with state updates. */
    @Synchronized
    fun servicePromoted(
        serviceInstanceId: Long,
        requestId: Long,
        keepService: () -> Unit,
        stopStaleService: () -> Boolean,
    ): Boolean {
        if (pendingStartRequestId == requestId) pendingStartRequestId = null
        if (requirement == ForegroundRuntimeRequirement.NOT_REQUIRED) {
            val stopped = stopStaleService()
            if (currentServiceInstanceId == serviceInstanceId) {
                observedService = if (stopped) ForegroundServiceObservation.STOPPING else ForegroundServiceObservation.RUNNING
            }
            if (stopped && activeServiceInstanceId == serviceInstanceId) {
                activeServiceInstanceId = null
            }
            return false
        }

        return try {
            keepService()
            activeServiceInstanceId = serviceInstanceId
            if (currentServiceInstanceId == serviceInstanceId) {
                observedService = ForegroundServiceObservation.RUNNING
            }
            startRetryBlocked = false
            true
        } catch (failure: Throwable) {
            if (requirement == ForegroundRuntimeRequirement.REQUIRED) startRetryBlocked = true
            throw failure
        }
    }

    /** A pending start is never stopped before its Service confirms promotion or failure. */
    @Synchronized
    fun stopServiceIfNotRequired(stopService: () -> Unit): Boolean {
        if (requirement != ForegroundRuntimeRequirement.NOT_REQUIRED || pendingStartRequestId != null) {
            return false
        }
        val activeInstanceId = activeServiceInstanceId ?: return false
        this.activeServiceInstanceId = null
        if (currentServiceInstanceId == activeInstanceId) {
            observedService = ForegroundServiceObservation.STOPPING
        }
        return try {
            stopService()
            true
        } catch (failure: Throwable) {
            if (this.activeServiceInstanceId == null) this.activeServiceInstanceId = activeInstanceId
            if (currentServiceInstanceId == activeInstanceId) {
                observedService = ForegroundServiceObservation.RUNNING
            }
            throw failure
        }
    }

    @Synchronized
    fun serviceDestroyed(serviceInstanceId: Long) {
        if (activeServiceInstanceId == serviceInstanceId) activeServiceInstanceId = null
        if (currentServiceInstanceId == serviceInstanceId) {
            currentServiceInstanceId = null
            observedService = if (pendingStartRequestId != null) {
                ForegroundServiceObservation.STARTING
            } else if (requirement == ForegroundRuntimeRequirement.UNKNOWN) {
                ForegroundServiceObservation.UNKNOWN
            } else {
                ForegroundServiceObservation.STOPPED
            }
        }
    }

    @Synchronized
    fun allowStartRetry() {
        if (requirement == ForegroundRuntimeRequirement.REQUIRED) startRetryBlocked = false
    }
}

internal val platformForegroundRuntimeState = PlatformForegroundRuntimeState()

/** Keeps service-side lifecycle decisions after the required Android promotion call. */
internal fun promoteForegroundBeforeStateDecision(promote: () -> Unit, decide: () -> Unit) {
    promote()
    decide()
}

/** Conflates producer updates and applies them through one serialized IO consumer. */
internal class LatestForegroundRequirementQueue(
    scope: CoroutineScope,
    private val runtimeState: PlatformForegroundRuntimeState = platformForegroundRuntimeState,
    private val apply: suspend (ForegroundRuntimeRequirement) -> Unit,
) {
    private val latest = MutableStateFlow(ForegroundRuntimeRequirement.UNKNOWN)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(Dispatchers.IO) {
            for (ignored in requests) {
                try {
                    apply(latest.value)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // A failed platform request must not terminate later reconciliation.
                }
            }
        }
    }

    fun update(requirement: ForegroundRuntimeRequirement) {
        runtimeState.publish(requirement)
        latest.value = requirement
        requests.trySend(Unit)
    }

    /** Reconciles the current value; callers never pass a cached lifecycle value. */
    fun retryLatest() {
        requests.trySend(Unit)
    }

    fun current(): ForegroundRuntimeRequirement = latest.value
}

/** Starts or stops the silent foreground host from the observed platform runtime projection. */
internal class PlatformForegroundRuntimeController(
    context: Context,
    private val diagnosticLog: RuntimeDiagnosticLogStore,
    private val scope: CoroutineScope,
    private val runtimeState: PlatformForegroundRuntimeState = platformForegroundRuntimeState,
    private val startForeground: (Intent) -> Unit = { intent ->
        ContextCompat.startForegroundService(context.applicationContext, intent)
        Unit
    },
) {
    private val appContext = context.applicationContext
    private val requests = LatestForegroundRequirementQueue(scope, runtimeState, ::reconcile)

    fun update(requirement: ForegroundRuntimeRequirement) = requests.update(requirement)

    fun retryLatest() {
        runtimeState.allowStartRetry()
        requests.retryLatest()
    }

    fun serviceStateChanged() = requests.retryLatest()

    private suspend fun reconcile(requirement: ForegroundRuntimeRequirement): Unit {
        if (runtimeState.current() != requirement) return
        when (requirement) {
            ForegroundRuntimeRequirement.UNKNOWN -> Unit
            ForegroundRuntimeRequirement.REQUIRED -> startServiceIfStillRequired()
            ForegroundRuntimeRequirement.NOT_REQUIRED -> runCatching {
                runtimeState.stopServiceIfNotRequired { appContext.stopService(serviceIntent()) }
            }
        }
    }

    private fun startServiceIfStillRequired() {
        val requestId = runtimeState.beginStartRequest() ?: return
        if (!runtimeState.isStartRequestCurrent(requestId)) {
            runtimeState.cancelUnsentStartRequest(requestId)
            return
        }
        try {
            startForeground(serviceIntent(requestId))
            watchForPromotion(requestId)
        } catch (_: Exception) {
            runtimeState.startRequestFailed(requestId)
            recordStartRejection()
        }
    }

    private fun watchForPromotion(requestId: Long) {
        scope.launch(Dispatchers.IO) {
            delay(START_PROMOTION_TIMEOUT_MILLIS)
            if (runtimeState.expirePendingStartRequest(requestId)) {
                recordStartRejection()
                requests.retryLatest()
            }
        }
    }

    private fun recordStartRejection() {
        runCatching {
            diagnosticLog.record(
                DiagnosticSeverity.WARNING,
                DiagnosticComponent.NOTIFICATION,
                DiagnosticEventCode.FOREGROUND_SERVICE_START_REJECTED,
            )
        }
    }

    private fun serviceIntent(requestId: Long? = null) = Intent(appContext, PlatformForegroundService::class.java)
        .setAction(PlatformForegroundService.ACTION_START)
        .apply {
            if (requestId != null) putExtra(PlatformForegroundService.EXTRA_START_REQUEST_ID, requestId)
        }

    private companion object {
        const val START_PROMOTION_TIMEOUT_MILLIS = 4_000L
    }
}
