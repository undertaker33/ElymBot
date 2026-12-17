package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlatformPluginHandleRetryTest {
    @Test
    fun guestExitUsesBoundedBackoffAndManualStartResetsBreaker() = runBlocking {
        val directory = Files.createTempDirectory("qq-bounded-recovery").toFile()
        val host = ExitRuntimeHost()
        val delayCalls = CopyOnWriteArrayList<Long>()
        val delayReleases = Channel<Unit>(Channel.UNLIMITED)
        val handle = newRecoveryHandle(directory) { delayMillis ->
            delayCalls += delayMillis
            delayReleases.receive()
        }
        val sink = PlatformInboundSink { PlatformInboundResult.Accepted }

        try {
            handle.start(host, sink)
            awaitProcessCount(host, 1)

            for (completedRestarts in 0..1) {
                host.processes.last().exit(100 + completedRestarts)
                if (completedRestarts == 1) {
                    withTimeout(TEST_TIMEOUT_MILLIS) {
                        handle.state.first { it.phase == PlatformRuntimePhase.FAILED }
                    }
                    break
                }

                withTimeout(TEST_TIMEOUT_MILLIS) {
                    while (delayCalls.size <= completedRestarts) delay(5)
                }
                assertEquals(EXPECTED_RECOVERY_DELAYS_MILLIS[completedRestarts], delayCalls[completedRestarts])
                assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
                assertNull(handle.state.value.accountId)
                assertEquals(completedRestarts + 1, host.processes.size)

                delayReleases.send(Unit)
                awaitProcessCount(host, completedRestarts + 2)
                assertTrue(handle.state.value.phase != PlatformRuntimePhase.CONNECTED)
            }

            assertEquals(listOf(EXPECTED_RECOVERY_DELAYS_MILLIS.first()), delayCalls.toList())
            assertEquals(2, host.processes.size)
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)

            handle.start(host, sink)
            awaitProcessCount(host, 3)
            assertTrue(handle.state.value.phase != PlatformRuntimePhase.CONNECTED)
            handle.stop()
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertEquals(1, host.processes.last().stopCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun failedRecoveryLaunchesCleanProgressAndOpenCircuitAtBound() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-launch-failure").toFile()
        val host = ExitRuntimeHost()
        val delayCalls = CopyOnWriteArrayList<Long>()
        val delayReleases = Channel<Unit>(Channel.UNLIMITED)
        val handle = newRecoveryHandle(directory) { delayMillis ->
            delayCalls += delayMillis
            delayReleases.receive()
        }

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            awaitProcessCount(host, 1)
            host.failingLaunchesRemaining = MAX_AUTOMATIC_RESTARTS
            host.processes.single().exit(137)

            for (index in 0..0) {
                withTimeout(TEST_TIMEOUT_MILLIS) {
                    while (delayCalls.size <= index) delay(5)
                }
                assertEquals(EXPECTED_RECOVERY_DELAYS_MILLIS[index], delayCalls[index])
                assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
                assertNull(handle.state.value.accountId)

                delayReleases.send(Unit)
                if (index == 0) {
                    withTimeout(TEST_TIMEOUT_MILLIS) {
                        handle.state.first { it.phase == PlatformRuntimePhase.FAILED }
                    }
                } else {
                    withTimeout(TEST_TIMEOUT_MILLIS) {
                        while (delayCalls.size <= index + 1) delay(5)
                    }
                    assertNull(handle.state.value.progressPercent)
                    assertNull(handle.state.value.startupStage)
                }
            }

            assertEquals(2, host.launchCalls.get())
            assertEquals(1, host.processes.size)
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)
            assertEquals(PlatformRuntimeFailureReason.STARTUP, handle.state.value.failure?.reason)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun explicitStopCancelsPendingGuestRecovery() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-stop").toFile()
        val host = ExitRuntimeHost()
        val delayEntered = CompletableDeferred<Unit>()
        val delayCancelled = CompletableDeferred<Unit>()
        val releaseDelay = CompletableDeferred<Unit>()
        val handle = newRecoveryHandle(directory) {
            delayEntered.complete(Unit)
            try {
                releaseDelay.await()
            } finally {
                delayCancelled.complete(Unit)
            }
        }

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            awaitProcessCount(host, 1)
            host.processes.single().exit(137)
            withTimeout(TEST_TIMEOUT_MILLIS) { delayEntered.await() }

            handle.stop()
            withTimeout(TEST_TIMEOUT_MILLIS) { delayCancelled.await() }
            delay(25)

            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertEquals(1, host.processes.size)
        } finally {
            releaseDelay.complete(Unit)
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun recoveryLaunchCancelledByStopClosesListenerAndClearsProgress() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-launch-cancel").toFile()
        val port = freeLoopbackPort()
        val host = ExitRuntimeHost()
        val delayEntered = CompletableDeferred<Unit>()
        val releaseDelay = CompletableDeferred<Unit>()
        val launchEntered = CompletableDeferred<Unit>()
        val releaseLaunch = CompletableDeferred<Unit>()
        val handle = newRecoveryHandle(
            directory = directory,
            recoveryDelay = {
                delayEntered.complete(Unit)
                releaseDelay.await()
            },
            oneBotPortOverride = port,
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            oneBotServerStartOverride = null,
        )
        lateinit var stopJob: Job

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            awaitProcessCount(host, 1)
            host.pauseNextLaunch = {
                launchEntered.complete(Unit)
                withContext(NonCancellable) { releaseLaunch.await() }
            }
            host.processes.single().exit(137)
            withTimeout(TEST_TIMEOUT_MILLIS) { delayEntered.await() }
            releaseDelay.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) { launchEntered.await() }

            assertEquals(PlatformRuntimePhase.STARTING, handle.state.value.phase)
            assertTrue(handle.state.value.progressPercent != null)
            assertPortBound(port)

            stopJob = launch { handle.stop() }
            yield()
            releaseLaunch.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) { stopJob.join() }

            assertTrue(stopJob.isCompleted)
            assertEquals(2, host.launchCalls.get())
            assertEquals(2, host.processes.size)
            assertEquals(1, host.processes.last().stopCalls.get())
            assertFalse(host.processes.last().isAlive)
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
            assertPortAvailable(port)
        } finally {
            releaseDelay.complete(Unit)
            releaseLaunch.complete(Unit)
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun disablingAutoLoginWaitsForRecoveryPublicationAndClearsPendingPhase() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-publication-lock").toFile()
        val host = ExitRuntimeHost()
        val publicationEntered = CompletableDeferred<Unit>()
        val releasePublication = CompletableDeferred<Unit>()
        val handle = newRecoveryHandle(
            directory = directory,
            recoveryDelay = { CompletableDeferred<Unit>().await() },
            beforeRecoverySchedule = {
                publicationEntered.complete(Unit)
                releasePublication.await()
            },
        )
        var updateResult: QqAutoLoginSettingsUpdateResult? = null

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            awaitProcessCount(host, 1)
            host.processes.single().exit(137)
            withTimeout(TEST_TIMEOUT_MILLIS) { publicationEntered.await() }
            assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)

            val updateEntered = CompletableDeferred<Unit>()
            val updateJob = launch {
                updateEntered.complete(Unit)
                val snapshot = handle.autoLoginSettings.value
                updateResult = handle.updateAutoLogin(enabled = false, expectedRevision = snapshot.revision)
            }
            withTimeout(TEST_TIMEOUT_MILLIS) { updateEntered.await() }
            yield()
            assertFalse(updateJob.isCompleted)

            releasePublication.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) { updateJob.join() }

            assertTrue(updateResult is QqAutoLoginSettingsUpdateResult.Saved)
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(1, host.processes.size)
        } finally {
            releasePublication.complete(Unit)
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun logoutDuringPendingRecoveryInvalidatesCredentialAndLeavesRetryableState() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-pending-logout").toFile()
        val host = ExitRuntimeHost()
        val authCalls = java.util.concurrent.atomic.AtomicInteger()
        val delayEntered = CompletableDeferred<Unit>()
        val delayCancelled = CompletableDeferred<Unit>()
        val handle = newRecoveryHandle(
            directory = directory,
            loginApi = loggedOutApi(directory, authCalls),
            recoveryDelay = {
                delayEntered.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    delayCancelled.complete(Unit)
                }
            },
        )
        val sink = PlatformInboundSink { PlatformInboundResult.Accepted }

        try {
            handle.start(host, sink)
            awaitProcessCount(host, 1)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (authCalls.get() < 1) delay(5)
            }
            host.processes.single().exit(137)
            withTimeout(TEST_TIMEOUT_MILLIS) { delayEntered.await() }

            handle.logout()
            withTimeout(TEST_TIMEOUT_MILLIS) { delayCancelled.await() }

            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)

            handle.start(host, sink)
            assertEquals(1, host.processes.size)
            handle.refreshLogin()
            awaitProcessCount(host, 2)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (authCalls.get() < 2) delay(5)
            }
            assertEquals(2, authCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun disabledAutoLoginDoesNotScheduleGuestRecoveryAndManualStartStillWorks() = runBlocking {
        val directory = Files.createTempDirectory("qq-recovery-auto-login-disabled").toFile()
        val host = ExitRuntimeHost()
        val delayCalls = CopyOnWriteArrayList<Long>()
        val handle = newRecoveryHandle(directory) { delayMillis -> delayCalls += delayMillis }

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            awaitProcessCount(host, 1)
            val autoLogin = handle.autoLoginSettings.value
            assertTrue(handle.updateAutoLogin(enabled = false, expectedRevision = autoLogin.revision) is
                QqAutoLoginSettingsUpdateResult.Saved
            )
            host.processes.single().exit(137)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.FAILED }
            }
            delay(25)
            assertTrue(delayCalls.isEmpty())
            assertEquals(1, host.processes.size)

            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(1, host.processes.size)

            handle.refreshLogin()
            awaitProcessCount(host, 2)
            assertTrue(host.processes.last().isAlive)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun reconnectCancellationStopsGuestReturnedFromSuspendedLaunch() = runBlocking {
        val directory = Files.createTempDirectory("qq-reconnect-cancel").toFile()
        val host = TestRuntimeHost()
        val handle = newHandle(directory)
        val sink = PlatformInboundSink { PlatformInboundResult.Accepted }
        val launchEntered = CompletableDeferred<Unit>()
        val releaseLaunch = CompletableDeferred<Unit>()
        lateinit var reconnectJob: Job

        try {
            handle.start(host, sink)
            host.pauseNextLaunch = {
                launchEntered.complete(Unit)
                withContext(NonCancellable) { releaseLaunch.await() }
            }

            reconnectJob = launch { handle.reconnect() }
            withTimeout(TEST_TIMEOUT_MILLIS) { launchEntered.await() }
            reconnectJob.cancel(CancellationException("synthetic reconnect cancellation"))
            releaseLaunch.complete(Unit)
            reconnectJob.join()

            assertTrue(reconnectJob.isCancelled)
            assertEquals(2, host.processes.size)
            assertEquals(1, host.processes.last().stopCalls)
            assertFalse(host.processes.last().isAlive)
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun closeDuringLaunchRetainsGuestWhenItsStopFails() = runBlocking {
        val directory = Files.createTempDirectory("qq-close-stop-failure").toFile()
        val host = TestRuntimeHost()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        host.pauseNextLaunch = { entered.complete(Unit); release.await() }
        val handle = newHandle(directory)
        val sink = PlatformInboundSink { PlatformInboundResult.Accepted }
        val starting = async { runCatching { handle.start(host, sink) } }
        try {
            withTimeout(TEST_TIMEOUT_MILLIS) { entered.await() }
            val child = host.processes.single()
            child.stopFailure = IOException("synthetic stop failure")
            handle.close()
            release.complete(Unit)
            assertTrue(starting.await().isFailure)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (child.stopCalls < 3 || handle.state.value.phase != PlatformRuntimePhase.FAILED) delay(10)
            }
            assertTrue(child.isAlive)
            assertEquals(1, host.processes.size)
            child.stopFailure = null
            child.stop()
        } finally {
            release.complete(Unit)
            host.processes.forEach { it.stopFailure = null; it.stop() }
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun stopFailureRetainsGuestAndPreventsDuplicateStartUntilStopSucceeds() = runBlocking {
        val directory = Files.createTempDirectory("qq-stop-failure-progress").toFile()
        val host = TestRuntimeHost()
        val handle = newHandle(directory)

        try {
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            assertEquals(QqStartupProgressTracker.GUEST_START_PERCENT, handle.state.value.progressPercent)
            host.processes.single().stopFailure = IOException("synthetic stop failure")

            val stopFailure = runCatching { handle.stop() }.exceptionOrNull()

            assertTrue(stopFailure is IOException)
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
            assertTrue(host.processes.single().isAlive)
            assertTrue(runCatching { handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted }) }.isFailure)
            assertEquals(1, host.processes.size)
            host.processes.single().stopFailure = null
            handle.start(host, PlatformInboundSink { PlatformInboundResult.Accepted })
            assertEquals(2, host.processes.size)
            assertFalse(host.processes.first().isAlive)
            assertTrue(host.processes.last().isAlive)
            handle.stop()
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
        } finally {
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun legacyStashAndAliasesDoNotInterceptHostManagedMessages() = runBlocking {
        val directory = Files.createTempDirectory("qq-stash-replay").toFile()
        val host = TestRuntimeHost()
        val port = freeLoopbackPort()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "synthetic-instance"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loggedInApi(directory),
            oneBotPortOverride = port,
        )
        val firstSinkMessages = CopyOnWriteArrayList<String>()
        val currentSinkMessages = CopyOnWriteArrayList<Pair<String?, String>>()
        val firstSink = PlatformInboundSink { envelope ->
            firstSinkMessages += envelope.message.messageId.orEmpty()
            PlatformInboundResult.Accepted
        }
        val currentSink = PlatformInboundSink { envelope ->
            val text = envelope.message.segments
                .filterIsInstance<AgentMessageSegment.Text>()
                .joinToString("") { it.value }
            currentSinkMessages += envelope.message.messageId to text
            PlatformInboundResult.Accepted
        }
        var client: QqPlatformRuntimeMonitorTest.TestWebSocketClient? = null
        var responder: Job? = null

        try {
            handle.start(host, firstSink)
            val connection = withContext(Dispatchers.IO) { QqPlatformRuntimeMonitorTest.TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) {
                QqPlatformRuntimeMonitorTest().answerLoginInfoActionsForPolicyTest(connection)
            }
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED } }
            val currentSettings = handle.settings.value
            assertTrue(
                handle.updateCommandSettings(
                    handle.commandSettings.value.revision,
                    QqPlatformCommandSettings(pluginCommandsAdminOnlyEnabled = false),
                ) is QqPlatformCommandSettingsUpdateResult.Saved,
            )
            val save = handle.updateSettings(
                expectedRevision = currentSettings.revision,
                settings = currentSettings.settings.copy(
                    whitelistEnabled = false,
                    privateChatRequiresWakeWord = false,
                    commandAliases = mapOf("alias" to "help"),
                    privateRateLimit = QqPlatformRateLimitSettings(
                        windowMillis = STASH_WINDOW_MILLIS,
                        maxMessages = 1,
                        strategy = QqPlatformRateLimitStrategy.STASH,
                        maxStashedMessages = 2,
                        maxStashAgeMillis = TEST_TIMEOUT_MILLIS,
                    ),
                ),
            )
            assertTrue(save is QqPlatformSettingsUpdateResult.Saved)

            handle.acceptOneBotPayload(privatePayload("1", "first"))
            handle.start(host, currentSink)
            handle.acceptOneBotPayload(privatePayload("2", "/alias argument"))
            assertEquals(listOf("2" to "/alias argument"), currentSinkMessages.toList())
            handle.acceptOneBotPayload(privatePayload("2", "/alias argument"))
            val stashedSettings = handle.settings.value
            val currentRules = stashedSettings.settings.copy(commandAliases = mapOf("alias" to "reset"))
            assertTrue(
                handle.updateSettings(stashedSettings.revision, currentRules) is QqPlatformSettingsUpdateResult.Saved,
            )

            assertEquals(listOf("1"), firstSinkMessages)
            delay(STASH_WINDOW_MILLIS + 100)
            assertEquals(listOf("2" to "/alias argument"), currentSinkMessages.toList())
            assertEquals(listOf("1"), firstSinkMessages)
        } finally {
            client?.close()
            responder?.cancel()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    private fun newHandle(directory: File, loginApi: QqNapCatLoginApi? = null) = QqPlatformPluginHandleImpl(
        context = PluginHostContext(
            installationIdentity = ToolInstallationIdentity("qq", "synthetic-instance"),
            dataDirectory = directory,
        ),
        runtimeAssetPreparationOverride = {},
        oneBotServerStartOverride = {},
        loginApiOverride = loginApi,
    )

    private fun newRecoveryHandle(
        directory: File,
        oneBotPortOverride: Int? = null,
        runtimeAssetPreparationOverride: suspend () -> Unit = {},
        beforeRecoverySchedule: (suspend () -> Unit)? = null,
        oneBotServerStartOverride: (() -> Unit)? = {},
        loginApi: QqNapCatLoginApi = loggedOutApi(directory),
        recoveryDelay: suspend (Long) -> Unit,
    ) = QqPlatformPluginHandleImpl(
        context = PluginHostContext(
            installationIdentity = ToolInstallationIdentity("qq", "synthetic-recovery-instance"),
            dataDirectory = directory,
        ),
        runtimeAssetPreparationOverride = runtimeAssetPreparationOverride,
        oneBotServerStartOverride = oneBotServerStartOverride,
        loginApiOverride = loginApi,
        oneBotPortOverride = oneBotPortOverride,
        recoveryDelayOverride = recoveryDelay,
        beforeRecoveryScheduleOverride = beforeRecoverySchedule,
    )

    private fun loggedOutApi(
        directory: File,
        authCalls: java.util.concurrent.atomic.AtomicInteger? = null,
    ) = QqNapCatLoginApi(
        secretFile = File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n", Charsets.UTF_8)
        },
        connectionFactory = { url ->
            if (url.path == "/api/auth/login") authCalls?.incrementAndGet()
            val body = when (url.path) {
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" ->
                    """{"code":0,"data":{"isLogin":false,"coreReady":false,"qrcodeurl":"synthetic-qr"}}"""
                else -> "{}"
            }
            QqNapCatFixedResponseConnection(url, body)
        },
    )

    private suspend fun awaitProcessCount(host: ExitRuntimeHost, count: Int) {
        withTimeout(TEST_TIMEOUT_MILLIS) {
            while (host.processes.size < count) delay(5)
        }
    }

    private fun writeOneBotToken(directory: File) {
        File(directory, "runtime/rootfs/ubuntu/root/.elymbot/runtime/config/runtime-secrets.env").apply {
            checkNotNull(parentFile).mkdirs()
            writeText("ONEBOT_WS_TOKEN=${"a".repeat(32)}\n", Charsets.UTF_8)
        }
    }

    private fun freeLoopbackPort(): Int = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use {
        it.localPort
    }

    private fun assertPortAvailable(port: Int) {
        ServerSocket().use { socket ->
            socket.reuseAddress = false
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
    }

    private fun assertPortBound(port: Int) {
        val bindFailure = runCatching {
            ServerSocket().use { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            }
        }.exceptionOrNull()
        assertTrue("Expected loopback listener on $port", bindFailure is BindException)
    }

    private fun loggedInApi(directory: File) = QqNapCatLoginApi(
        secretFile = File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n", Charsets.UTF_8)
        },
        connectionFactory = { url ->
            val body = when (url.path) {
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" -> """{"code":0,"data":{"isLogin":true,"coreReady":true}}"""
                "/api/QQLogin/GetQQLoginInfo" -> """{"code":0,"data":{"uin":"1000","online":true}}"""
                else -> "{}"
            }
            QqNapCatFixedResponseConnection(url, body)
        },
    )

    private fun privatePayload(messageId: String, text: String) =
        """{"post_type":"message","message_type":"private","self_id":"1000","user_id":"2000","message_id":"$messageId","message":[{"type":"text","data":{"text":"$text"}}]}"""

    private class TestRuntimeHost : PlatformRuntimeHost {
        val processes = mutableListOf<TestGuestProcess>()
        var pauseNextLaunch: (suspend () -> Unit)? = null

        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess {
            val process = TestGuestProcess()
            processes += process
            pauseNextLaunch?.let { pause ->
                pauseNextLaunch = null
                pause()
            }
            return process
        }
    }

    private class ExitRuntimeHost : PlatformRuntimeHost {
        val processes = CopyOnWriteArrayList<ExitGuestProcess>()
        @Volatile
        var pauseNextLaunch: (suspend () -> Unit)? = null

        @Volatile
        var failingLaunchesRemaining = 0
        val launchCalls = java.util.concurrent.atomic.AtomicInteger()

        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess {
            launchCalls.incrementAndGet()
            if (failingLaunchesRemaining > 0) {
                failingLaunchesRemaining -= 1
                throw IOException("synthetic guest launch failure")
            }
            val process = ExitGuestProcess().also(processes::add)
            pauseNextLaunch?.let { pause ->
                pauseNextLaunch = null
                pause()
            }
            return process
        }
    }

    private class ExitGuestProcess : PlatformGuestProcess {
        private val exitCode = CompletableDeferred<Int>()

        @Volatile
        override var isAlive: Boolean = true
            private set

        val stopCalls = java.util.concurrent.atomic.AtomicInteger()

        fun exit(code: Int) {
            isAlive = false
            exitCode.complete(code)
        }

        override suspend fun awaitExit(timeoutMillis: Long): Int? =
            withTimeoutOrNull(timeoutMillis) { exitCode.await() }

        override suspend fun stop() {
            stopCalls.incrementAndGet()
            isAlive = false
            exitCode.complete(-1)
        }
    }

    private class TestGuestProcess : PlatformGuestProcess {
        @Volatile
        override var isAlive: Boolean = true
            private set

        var stopCalls: Int = 0
            private set

        var stopFailure: Exception? = null

        override suspend fun awaitExit(timeoutMillis: Long): Int? = null

        override suspend fun stop() {
            delay(1)
            stopCalls += 1
            stopFailure?.let { throw it }
            isAlive = false
        }
    }

    private companion object {
        const val STASH_WINDOW_MILLIS = 750L
        const val TEST_TIMEOUT_MILLIS = 5_000L
        const val MAX_AUTOMATIC_RESTARTS = 3
        val EXPECTED_RECOVERY_DELAYS_MILLIS = longArrayOf(1_000L, 3_000L, 8_000L)
    }
}
