package com.elymbot.android.diagnostics

import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.ForegroundServiceObservation
import com.elymbot.android.runtime.background.ForegroundWakeLockObservation
import com.elymbot.android.runtime.background.PlatformRuntimeObservationSnapshot
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.android.ui.ModelServiceItem
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSnapshotProjectionTest {
    @Test
    fun knownFailureReasonsRemainVisibleWhenAnotherPlatformIsUnavailable() {
        val failed = connection("private-account-marker", PlatformRuntimePhase.FAILED).copy(
            runtime = PlatformRuntimeState(
                PlatformRuntimePhase.FAILED,
                accountId = "private-account-marker",
                failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, false),
            ),
        )
        val snapshot = snapshot(
            platforms = PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(
                    failed,
                    PlatformConnectionState("unavailable", true, PlatformAvailability.Unavailable),
                ),
            ),
        )
        assertNull(snapshot.platforms.failedCount)
        assertEquals(mapOf(PlatformRuntimeFailureReason.AUTHENTICATION to 1), snapshot.platforms.failureReasons)
        val report = DiagnosticReportBuilder.markdown(snapshot, emptyList())
        assertTrue(report.contains("AUTHENTICATION=1"))
        assertFalse(report.contains("private-account-marker"))
    }

    @Test
    fun projectsOnlyCurrentSessionPlatformAndSystemFactsAndLeavesUnownedCountsUnknown() {
        val snapshot = snapshot(
            background = backgroundSettings(
                notificationPermission = BackgroundSystemStatus.DISABLED,
                appNotifications = BackgroundSystemStatus.DISABLED,
                batteryOptimization = BackgroundSystemStatus.BATTERY_OPTIMIZED,
                appBackgroundRestriction = BackgroundSystemStatus.BACKGROUND_RESTRICTED,
            ),
            executions = mapOf(
                "session-1" to execution("session-1", AgentExecutionPhase.RUNNING),
                "session-2" to execution("session-2", AgentExecutionPhase.PAUSED),
                "session-3" to execution("session-3", AgentExecutionPhase.WAITING_FOR_ANSWER),
                "session-4" to execution("session-4", AgentExecutionPhase.FAILED),
            ),
            platforms = PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(
                    connection("connected", PlatformRuntimePhase.CONNECTED),
                    connection("connecting", PlatformRuntimePhase.STARTING),
                    connection("stopping", PlatformRuntimePhase.STOPPING),
                    connection("failed", PlatformRuntimePhase.FAILED),
                    PlatformConnectionState(
                        pluginId = "disabled",
                        enabled = false,
                        availability = PlatformAvailability.Disabled,
                    ),
                ),
            ),
            events = null,
        )

        assertEquals(DiagnosticReleaseChannel.ALPHA, snapshot.releaseChannel)
        assertEquals(null, snapshot.sessions.idleCount)
        assertEquals(1, snapshot.sessions.runningCount)
        assertEquals(1, snapshot.sessions.pausedCount)
        assertEquals(1, snapshot.sessions.waitingForAnswerCount)
        assertNull(snapshot.sessions.failedCount)
        assertNull(snapshot.sessions.queuedInputCount)
        assertEquals(1, snapshot.platforms.connectedCount)
        assertEquals(1, snapshot.platforms.connectingCount)
        assertEquals(1, snapshot.platforms.stoppingCount)
        assertEquals(1, snapshot.platforms.stoppedCount)
        assertEquals(1, snapshot.platforms.failedCount)
        assertNull(snapshot.platforms.retryingCount)
        assertNull(snapshot.cache.reclaimableBytes)
        assertNull(snapshot.cache.protectedBytes)
        assertNull(snapshot.cache.recentCrashCount)

        assertEquals(
            DiagnosticRepairTarget.BackgroundSettings(BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION),
            snapshot.check(DiagnosticCheckId.NOTIFICATION_PERMISSION).repairTarget,
        )
        assertEquals(
            DiagnosticRepairTarget.BackgroundSettings(BackgroundSettingsAction.OPEN_APP_BATTERY),
            snapshot.check(DiagnosticCheckId.BATTERY_OPTIMIZATION).repairTarget,
        )
        assertEquals(
            DiagnosticRepairTarget.BackgroundSettings(BackgroundSettingsAction.OPEN_APP_DETAILS),
            snapshot.check(DiagnosticCheckId.APP_BACKGROUND_RESTRICTION).repairTarget,
        )
        assertEquals(DiagnosticRepairTarget.OpenPlatforms, snapshot.check(DiagnosticCheckId.PLATFORM_RUNTIME).repairTarget)
        assertEquals(
            DiagnosticRepairTarget.OpenSession("session-4"),
            snapshot.check(DiagnosticCheckId.SESSION_RUNTIME).repairTarget,
        )
    }

    @Test
    fun unavailableSourcesAndUnsupportedStatesRemainUnknownInsteadOfZero() {
        val snapshot = snapshot(
            channel = "future-channel",
            background = backgroundSettings(
                notificationPermission = BackgroundSystemStatus.UNKNOWN,
                appNotifications = BackgroundSystemStatus.UNKNOWN,
                batteryOptimization = BackgroundSystemStatus.UNKNOWN,
                appBackgroundRestriction = BackgroundSystemStatus.UNKNOWN,
            ),
            executions = emptyMap(),
            platforms = null,
            events = null,
        )

        assertEquals(DiagnosticReleaseChannel.UNKNOWN, snapshot.releaseChannel)
        assertNull(snapshot.platforms.connectedCount)
        assertNull(snapshot.platforms.stoppedCount)
        assertEquals(DiagnosticCheckState.UNKNOWN, snapshot.check(DiagnosticCheckId.NOTIFICATION_PERMISSION).state)
        assertEquals(DiagnosticCheckState.UNKNOWN, snapshot.check(DiagnosticCheckId.PLATFORM_RUNTIME).state)
        assertEquals(DiagnosticCheckState.UNKNOWN, snapshot.check(DiagnosticCheckId.CACHE_HEALTH).state)

        val markdown = DiagnosticReportBuilder.markdown(snapshot, emptyList())
        val modelInput = DiagnosticReportBuilder.smartDiagnosisInput(snapshot, null)
        assertTrue(markdown.contains("空闲 未知"))
        assertTrue(markdown.contains("已连接 未知"))
        assertTrue(markdown.contains("可回收 未知 bytes"))
        assertTrue(modelInput.contains("idle=UNKNOWN"))
        assertTrue(modelInput.contains("connected=UNKNOWN"))
        assertFalse(markdown.contains("可回收 0 bytes"))
    }

    @Test
    fun restoredEmptyProcessObservationIsKnownStoppedWithoutMainSessionUiState() {
        val snapshot = snapshot(
            executions = emptyMap(),
            platforms = PlatformRuntimeObservationSnapshot(restorationComplete = true),
        )

        assertEquals(0, snapshot.platforms.connectedCount)
        assertEquals(0, snapshot.platforms.stoppedCount)
        assertEquals(DiagnosticCheckState.OK, snapshot.check(DiagnosticCheckId.PLATFORM_RUNTIME).state)
    }

    @Test
    fun unavailablePlatformKeepsProcessDiagnosticUnknownAfterRestoration() {
        val snapshot = snapshot(
            platforms = PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(
                    PlatformConnectionState(
                        pluginId = "unavailable-platform",
                        enabled = true,
                        availability = PlatformAvailability.Unavailable,
                    ),
                ),
            ),
        )

        assertNull(snapshot.platforms.stoppedCount)
        assertEquals(DiagnosticCheckState.UNKNOWN, snapshot.check(DiagnosticCheckId.PLATFORM_RUNTIME).state)
    }

    @Test
    fun recordedCacheEventsAreCountedWithoutRunningDestructiveCleanup() {
        val events = listOf(
            RuntimeDiagnosticRecord(100, DiagnosticSeverity.INFO, DiagnosticComponent.APP, DiagnosticEventCode.APP_STARTED),
            RuntimeDiagnosticRecord(110, DiagnosticSeverity.ERROR, DiagnosticComponent.APP, DiagnosticEventCode.PROCESS_CRASH_RECORDED),
            RuntimeDiagnosticRecord(120, DiagnosticSeverity.INFO, DiagnosticComponent.CACHE, DiagnosticEventCode.CACHE_CLEANUP_COMPLETED),
            RuntimeDiagnosticRecord(130, DiagnosticSeverity.ERROR, DiagnosticComponent.CACHE, DiagnosticEventCode.PROCESS_CRASH_RECORDED),
        )
        val snapshot = snapshot(events = events)

        assertEquals(2, snapshot.cache.recentCrashCount)
        assertEquals(120L, snapshot.cache.lastCleanupEpochMillis)
        assertNull(snapshot.cache.reclaimableBytes)
        assertNull(snapshot.cache.protectedBytes)
    }

    @Test
    fun onlyCurrentSelectedTextModelWithConfiguredCredentialIsAvailable() {
        val service = ModelServiceItem(
            id = "text-service",
            provider = "provider",
            name = "Text service",
            baseUrl = "https://example.invalid/v1",
            modelId = "default-model",
            hasKey = true,
        )
        val configured = ModelConfiguration(
            services = listOf(service),
            text = ModelChoice("text-service", "selected-model"),
        )

        assertEquals(
            com.elymbot.core.contract.ModelReference("text-service", "selected-model"),
            selectedDiagnosticTextModel(configured),
        )
        assertNull(selectedDiagnosticTextModel(configured.copy(text = null)))
        assertNull(selectedDiagnosticTextModel(configured.copy(services = listOf(service.copy(hasKey = false)))))
        assertNull(selectedDiagnosticTextModel(configured.copy(text = ModelChoice("missing", "model"))))
        assertNull(selectedDiagnosticTextModel(configured.copy(text = ModelChoice("text-service", " "))))
    }

    private fun snapshot(
        channel: String = "alpha",
        background: AndroidBackgroundSettingsSnapshot = backgroundSettings(),
        executions: Map<String, AgentExecutionSnapshot> = emptyMap(),
        platforms: PlatformRuntimeObservationSnapshot? = PlatformRuntimeObservationSnapshot(restorationComplete = true),
        events: List<RuntimeDiagnosticRecord>? = emptyList(),
    ) = projectDiagnosticSnapshot(
        generatedAtEpochMillis = 50,
        appVersionName = "0.3.0-alpha.1",
        appVersionCode = 12,
        releaseChannel = channel,
        androidApiLevel = 35,
        backgroundSettings = background,
        executionSnapshots = executions,
        platformConnections = platforms,
        recentEvents = events,
    )

    private fun backgroundSettings(
        notificationPermission: BackgroundSystemStatus = BackgroundSystemStatus.ENABLED,
        appNotifications: BackgroundSystemStatus = BackgroundSystemStatus.ENABLED,
        messageNotificationChannel: BackgroundSystemStatus = BackgroundSystemStatus.ENABLED,
        messageNotificationsEnabled: Boolean? = true,
        batteryOptimization: BackgroundSystemStatus = BackgroundSystemStatus.BATTERY_EXEMPT,
        appBackgroundRestriction: BackgroundSystemStatus = BackgroundSystemStatus.BACKGROUND_UNRESTRICTED,
    ) = AndroidBackgroundSettingsSnapshot(
        notificationPermission = notificationPermission,
        appNotifications = appNotifications,
        messageNotificationChannel = messageNotificationChannel,
        messageNotificationsEnabled = messageNotificationsEnabled,
        batteryOptimization = batteryOptimization,
        appBackgroundRestriction = appBackgroundRestriction,
        vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
        guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
        foregroundRuntimeRequirement = ForegroundRuntimeRequirement.UNKNOWN,
        foregroundService = ForegroundServiceObservation.UNKNOWN,
        wakeLock = ForegroundWakeLockObservation.UNKNOWN,
        wakeLockEnabled = null,
    )

    private fun execution(sessionId: String, phase: AgentExecutionPhase) = AgentExecutionSnapshot(
        executionKey = AgentExecutionKey(sessionId, "execution", "attempt", 1L),
        phase = phase,
    )

    private fun connection(pluginId: String, phase: PlatformRuntimePhase) = PlatformConnectionState(
        pluginId = pluginId,
        enabled = true,
        availability = PlatformAvailability.Active,
        runtime = PlatformRuntimeState(phase),
    )

    private fun DiagnosticSnapshot.check(id: DiagnosticCheckId) = checks.single { it.id == id }
}
