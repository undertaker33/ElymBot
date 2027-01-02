package com.elymbot.android.diagnostics

import android.os.Build
import com.elymbot.android.BuildConfig
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsHost
import com.elymbot.android.runtime.background.PlatformRuntimeObservationSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Reads the current App-owned, redacted runtime surfaces without reading history or message rows. */
internal class AndroidDiagnosticSnapshotProvider(
    private val repository: ElymBotDataRepository,
    private val sessionService: ElymBotSessionService,
    private val backgroundSettingsHost: AndroidBackgroundSettingsHost,
    private val cleanupCoordinator: CacheCleanupCoordinator,
    private val logStore: RuntimeDiagnosticLogStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun collect(): DiagnosticSnapshot {
        repository.initialize()

        val platformState = sessionService.observePlatformRuntime().first()
        val executionSnapshots = sessionService.executionSnapshots.first()
        val settings = backgroundSettingsHost.refresh()
        val recentEvents = cleanupCoordinator.withLease(
            logStore.cleanupOwnerId,
            RuntimeDiagnosticLogStore.READ_RESOURCE_ID,
        ) {
            withContext(Dispatchers.IO) { logStore.readRecent() }
        }

        return projectDiagnosticSnapshot(
            generatedAtEpochMillis = clock().coerceAtLeast(0),
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE.toLong().coerceAtLeast(0),
            releaseChannel = BuildConfig.RELEASE_CHANNEL,
            androidApiLevel = Build.VERSION.SDK_INT,
            backgroundSettings = settings,
            executionSnapshots = executionSnapshots,
            platformConnections = platformState,
            recentEvents = recentEvents,
        )
    }
}

/** Resolves only the selected text assignment and its non-secret configuration state. */
internal fun selectedDiagnosticTextModel(configuration: ModelConfiguration): ModelReference? {
    val choice = configuration.text ?: return null
    if (choice.serviceId.isBlank() || choice.modelId.isBlank()) return null
    val selectedService = configuration.services.firstOrNull { it.id == choice.serviceId } ?: return null
    if (!selectedService.hasKey) return null
    return ModelReference(choice.serviceId, choice.modelId)
}

internal fun projectDiagnosticSnapshot(
    generatedAtEpochMillis: Long,
    appVersionName: String,
    appVersionCode: Long,
    releaseChannel: String,
    androidApiLevel: Int,
    backgroundSettings: AndroidBackgroundSettingsSnapshot,
    executionSnapshots: Map<String, AgentExecutionSnapshot>,
    platformConnections: PlatformRuntimeObservationSnapshot?,
    recentEvents: List<RuntimeDiagnosticRecord>?,
): DiagnosticSnapshot {
    val sessions = SessionDiagnosticSummary(
        idleCount = null,
        runningCount = executionSnapshots.values.count {
            it.phase == AgentExecutionPhase.RUNNING || it.phase == AgentExecutionPhase.STOPPING
        },
        pausedCount = executionSnapshots.values.count { it.phase == AgentExecutionPhase.PAUSED },
        waitingForAnswerCount = executionSnapshots.values.count {
            it.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        },
        failedCount = null,
        queuedInputCount = null,
    )
    val platformSummary = summarizePlatforms(platformConnections)
    val recordedEvents = recentEvents
    val cache = CacheDiagnosticSummary(
        reclaimableBytes = null,
        protectedBytes = null,
        recentCrashCount = recordedEvents?.count { it.event == DiagnosticEventCode.PROCESS_CRASH_RECORDED },
        lastCleanupEpochMillis = recordedEvents
            ?.asSequence()
            ?.filter { it.event == DiagnosticEventCode.CACHE_CLEANUP_COMPLETED }
            ?.maxOfOrNull(RuntimeDiagnosticRecord::timestampEpochMillis),
    )
    val checks = listOf(
        notificationPermissionCheck(backgroundSettings),
        statusCheck(
            id = DiagnosticCheckId.BATTERY_OPTIMIZATION,
            status = backgroundSettings.batteryOptimization,
            attentionStatuses = setOf(BackgroundSystemStatus.BATTERY_OPTIMIZED),
            repairTarget = DiagnosticRepairTarget.BackgroundSettings(
                BackgroundSettingsAction.OPEN_APP_BATTERY,
            ),
        ),
        statusCheck(
            id = DiagnosticCheckId.APP_BACKGROUND_RESTRICTION,
            status = backgroundSettings.appBackgroundRestriction,
            attentionStatuses = setOf(BackgroundSystemStatus.BACKGROUND_RESTRICTED),
            repairTarget = DiagnosticRepairTarget.BackgroundSettings(
                BackgroundSettingsAction.OPEN_APP_DETAILS,
            ),
        ),
        statusCheck(DiagnosticCheckId.VENDOR_AUTO_START, backgroundSettings.vendorAutoStart),
        statusCheck(DiagnosticCheckId.GUEST_PROCESS_LIMIT, backgroundSettings.guestProcessLimit),
        platformRuntimeCheck(platformConnections),
        sessionRuntimeCheck(executionSnapshots),
        DiagnosticCheckResult(DiagnosticCheckId.CACHE_HEALTH, DiagnosticCheckState.UNKNOWN),
    )

    return DiagnosticSnapshot(
        generatedAtEpochMillis = generatedAtEpochMillis.coerceAtLeast(0),
        appVersionName = appVersionName,
        appVersionCode = appVersionCode.coerceAtLeast(0),
        releaseChannel = releaseChannel.toDiagnosticReleaseChannel(),
        androidApiLevel = androidApiLevel.coerceAtLeast(0),
        checks = checks,
        sessions = sessions,
        platforms = platformSummary,
        cache = cache,
    )
}

private fun summarizePlatforms(state: PlatformRuntimeObservationSnapshot?): PlatformDiagnosticSummary {
    if (state == null || !state.restorationComplete) return unknownPlatformSummary()
    val failureReasons = state.connections.asSequence()
        .filter { it.availability == PlatformAvailability.Active && it.runtime?.phase == PlatformRuntimePhase.FAILED }
        .mapNotNull { it.runtime?.failure?.reason }
        .groupingBy { it }
        .eachCount()

    var stopped = 0
    var connecting = 0
    var stopping = 0
    var connected = 0
    var failed = 0
    for (connection in state.connections) {
        when (connection.availability) {
            PlatformAvailability.NotInstalled,
            PlatformAvailability.Disabled -> stopped += 1
            PlatformAvailability.Active -> when (connection.runtime?.phase) {
                PlatformRuntimePhase.STOPPED -> stopped += 1
                PlatformRuntimePhase.PREPARING,
                PlatformRuntimePhase.STARTING,
                PlatformRuntimePhase.WAITING_FOR_LOGIN,
                PlatformRuntimePhase.CONNECTING -> connecting += 1
                PlatformRuntimePhase.STOPPING -> stopping += 1
                PlatformRuntimePhase.CONNECTED -> connected += 1
                PlatformRuntimePhase.FAILED -> failed += 1
                null -> return unknownPlatformSummary(failureReasons)
            }
            PlatformAvailability.Restoring,
            PlatformAvailability.Unavailable -> return unknownPlatformSummary(failureReasons)
        }
    }
    return PlatformDiagnosticSummary(
        stoppedCount = stopped,
        connectingCount = connecting,
        stoppingCount = stopping,
        connectedCount = connected,
        retryingCount = null,
        failedCount = failed,
        failureReasons = failureReasons,
    )
}

private fun unknownPlatformSummary(failureReasons: Map<PlatformRuntimeFailureReason, Int> = emptyMap()) = PlatformDiagnosticSummary(
    stoppedCount = null,
    connectingCount = null,
    stoppingCount = null,
    connectedCount = null,
    retryingCount = null,
    failedCount = null,
    failureReasons = failureReasons,
)

private fun notificationPermissionCheck(
    settings: AndroidBackgroundSettingsSnapshot,
): DiagnosticCheckResult = when {
    settings.notificationPermission == BackgroundSystemStatus.DISABLED ->
        DiagnosticCheckResult(
            DiagnosticCheckId.NOTIFICATION_PERMISSION,
            DiagnosticCheckState.NEEDS_ATTENTION,
            DiagnosticRepairTarget.BackgroundSettings(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
            ),
        )
    settings.appNotifications == BackgroundSystemStatus.DISABLED ->
        DiagnosticCheckResult(
            DiagnosticCheckId.NOTIFICATION_PERMISSION,
            DiagnosticCheckState.NEEDS_ATTENTION,
            DiagnosticRepairTarget.BackgroundSettings(
                BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS,
            ),
        )
    settings.appNotifications == BackgroundSystemStatus.ENABLED &&
        settings.notificationPermission in setOf(
            BackgroundSystemStatus.ENABLED,
            BackgroundSystemStatus.NOT_REQUIRED,
        ) -> DiagnosticCheckResult(DiagnosticCheckId.NOTIFICATION_PERMISSION, DiagnosticCheckState.OK)
    else -> DiagnosticCheckResult(DiagnosticCheckId.NOTIFICATION_PERMISSION, DiagnosticCheckState.UNKNOWN)
}

private fun statusCheck(
    id: DiagnosticCheckId,
    status: BackgroundSystemStatus,
    attentionStatuses: Set<BackgroundSystemStatus> = emptySet(),
    repairTarget: DiagnosticRepairTarget? = null,
): DiagnosticCheckResult = when {
    status in attentionStatuses -> DiagnosticCheckResult(id, DiagnosticCheckState.NEEDS_ATTENTION, repairTarget)
    status in setOf(
        BackgroundSystemStatus.ENABLED,
        BackgroundSystemStatus.NOT_REQUIRED,
        BackgroundSystemStatus.BATTERY_EXEMPT,
        BackgroundSystemStatus.BACKGROUND_UNRESTRICTED,
    ) -> DiagnosticCheckResult(id, DiagnosticCheckState.OK)
    else -> DiagnosticCheckResult(id, DiagnosticCheckState.UNKNOWN)
}

private fun platformRuntimeCheck(state: PlatformRuntimeObservationSnapshot?): DiagnosticCheckResult {
    if (state == null || !state.restorationComplete) {
        return DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.UNKNOWN)
    }
    val phases = state.connections.mapNotNull { connection ->
        if (connection.availability == PlatformAvailability.Active) connection.runtime?.phase else null
    }
    if (phases.any { it == PlatformRuntimePhase.FAILED }) {
        return DiagnosticCheckResult(
            DiagnosticCheckId.PLATFORM_RUNTIME,
            DiagnosticCheckState.NEEDS_ATTENTION,
            DiagnosticRepairTarget.OpenPlatforms,
        )
    }
    if (state.connections.any {
            it.availability == PlatformAvailability.Restoring ||
                it.availability == PlatformAvailability.Unavailable ||
                (it.availability == PlatformAvailability.Active && it.runtime == null)
        }
    ) {
        return DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.UNKNOWN)
    }
    return DiagnosticCheckResult(DiagnosticCheckId.PLATFORM_RUNTIME, DiagnosticCheckState.OK)
}

private fun sessionRuntimeCheck(
    snapshots: Map<String, AgentExecutionSnapshot>,
): DiagnosticCheckResult {
    val failedSessionId = snapshots.values
        .filter {
            it.phase in setOf(AgentExecutionPhase.FAILED, AgentExecutionPhase.TIMED_OUT, AgentExecutionPhase.INTERRUPTED)
        }
        .minByOrNull { it.executionKey.sessionId }
        ?.executionKey
        ?.sessionId
    return if (failedSessionId != null) {
        DiagnosticCheckResult(
            DiagnosticCheckId.SESSION_RUNTIME,
            DiagnosticCheckState.NEEDS_ATTENTION,
            DiagnosticRepairTarget.OpenSession(failedSessionId),
        )
    } else {
        DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK)
    }
}

private fun String.toDiagnosticReleaseChannel(): DiagnosticReleaseChannel = when (lowercase()) {
    "stable" -> DiagnosticReleaseChannel.STABLE
    "alpha" -> DiagnosticReleaseChannel.ALPHA
    else -> DiagnosticReleaseChannel.UNKNOWN
}
