package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformLoginException.Reason
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.QqAutoLoginSettingsHandle
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqAutoLoginSettingsTest {
    @Test
    fun disabledAutoLoginWaitsUntilTheUserStartsLoginAndKeepsSavedStatusAvailable() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-manual-start").toFile()
        val host = TestRuntimeHost()
        val (loginApi, statusCalls) = fixedLoginApi(directory, loggedIn = true)
        val handle = newHandle(directory, loginApi)
        try {
            val autoLoginHandle: QqAutoLoginSettingsHandle = handle
            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), autoLoginHandle.autoLoginSettings.value)
            assertEquals(
                QqAutoLoginSettingsUpdateResult.Saved(QqAutoLoginSettingsSnapshot(1, enabled = false)),
                autoLoginHandle.updateAutoLogin(enabled = false, expectedRevision = 0),
            )

            handle.start(host, acceptingSink())

            assertTrue(host.processes.isEmpty())
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.loginChallenge)
            assertEquals(0, statusCalls.get())

            handle.refreshLogin()
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTING }
            }

            assertEquals(1, host.processes.size)
            assertTrue("manual login may use the existing stored login state", statusCalls.get() > 0)
            assertFalse(autoLoginHandle.autoLoginSettings.value.enabled)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun missingPreferenceKeepsLegacyAutomaticStartBehavior() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-default-start").toFile()
        val host = TestRuntimeHost()
        val (loginApi, _) = fixedLoginApi(directory, loggedIn = false)
        val handle = newHandle(directory, loginApi)
        try {
            handle.start(host, acceptingSink())

            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), handle.autoLoginSettings.value)
            assertEquals(1, host.processes.size)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun stopInvalidatesManualWaitingStateSoRefreshCannotRestartGuest() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-stop-refresh").toFile()
        val host = TestRuntimeHost()
        val (loginApi, statusCalls) = fixedLoginApi(directory, loggedIn = true)
        val handle = newHandle(directory, loginApi)
        try {
            assertEquals(
                QqAutoLoginSettingsUpdateResult.Saved(QqAutoLoginSettingsSnapshot(1, enabled = false)),
                handle.updateAutoLogin(enabled = false, expectedRevision = 0),
            )
            handle.start(host, acceptingSink())
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)

            handle.stop()
            val refreshFailure = runCatching { handle.refreshLogin() }.exceptionOrNull()

            assertEquals(Reason.NOT_READY, (refreshFailure as? PlatformLoginException)?.reason)
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertTrue(host.processes.isEmpty())
            assertEquals(0, statusCalls.get())
        } finally {
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun manualStartFailureClosesOneBotServerAndPublishesFailedState() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-start-failure").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost().apply {
            launchFailure = IOException("synthetic guest launch failure")
        }
        val (loginApi, _) = fixedLoginApi(directory, loggedIn = true)
        val handle = newHandle(
            directory = directory,
            loginApi = loginApi,
            assetPreparation = { writeOneBotToken(directory) },
            serverStartOverride = null,
            oneBotPortOverride = port,
        )
        try {
            handle.updateAutoLogin(enabled = false, expectedRevision = 0)
            handle.start(host, acceptingSink())

            val startFailure = runCatching { handle.refreshLogin() }.exceptionOrNull()

            assertTrue(startFailure is IOException)
            assertEquals("synthetic guest launch failure", startFailure?.message)
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)
            assertTrue(handle.state.value.failure?.retryable == true)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
            assertPortAvailable(port)
        } finally {
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun cancellingManualStartStopsCreatedGuestAndClosesOneBotServer() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-start-cancel").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val launchEntered = CompletableDeferred<Unit>()
        val releaseLaunch = CompletableDeferred<Unit>()
        host.pauseNextLaunch = {
            launchEntered.complete(Unit)
            withContext(NonCancellable) { releaseLaunch.await() }
        }
        val (loginApi, _) = fixedLoginApi(directory, loggedIn = true)
        val handle = newHandle(
            directory = directory,
            loginApi = loginApi,
            assetPreparation = { writeOneBotToken(directory) },
            serverStartOverride = null,
            oneBotPortOverride = port,
        )
        lateinit var refreshJob: Job
        try {
            handle.updateAutoLogin(enabled = false, expectedRevision = 0)
            handle.start(host, acceptingSink())
            refreshJob = launch { handle.refreshLogin() }
            withTimeout(TEST_TIMEOUT_MILLIS) { launchEntered.await() }

            refreshJob.cancel(CancellationException("synthetic manual startup cancellation"))
            releaseLaunch.complete(Unit)
            refreshJob.join()

            assertTrue(refreshJob.isCancelled)
            assertEquals(1, host.processes.size)
            assertEquals(1, host.processes.single().stopCalls)
            assertFalse(host.processes.single().isAlive)
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            assertNull(handle.state.value.progressPercent)
            assertNull(handle.state.value.startupStage)
            assertPortAvailable(port)
        } finally {
            releaseLaunch.complete(Unit)
            handle.close()
            directory.deleteRecursively()
        }
    }

    private fun newHandle(
        directory: File,
        loginApi: QqNapCatLoginApi,
        assetPreparation: suspend () -> Unit = {},
        serverStartOverride: (() -> Unit)? = {},
        oneBotPortOverride: Int? = null,
    ) = QqPlatformPluginHandleImpl(
        context = PluginHostContext(
            installationIdentity = ToolInstallationIdentity("qq", "synthetic-instance"),
            dataDirectory = directory,
        ),
        runtimeAssetPreparationOverride = assetPreparation,
        oneBotServerStartOverride = serverStartOverride,
        loginApiOverride = loginApi,
        oneBotPortOverride = oneBotPortOverride,
    )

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

    private fun fixedLoginApi(directory: File, loggedIn: Boolean): Pair<QqNapCatLoginApi, AtomicInteger> {
        val statusCalls = AtomicInteger()
        val api = QqNapCatLoginApi(
            secretFile = File(directory, "secrets.env").apply {
                writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n", Charsets.UTF_8)
            },
            connectionFactory = { url ->
                if (url.path == "/api/QQLogin/CheckLoginStatus") statusCalls.incrementAndGet()
                val body = when (url.path) {
                    "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                    "/api/QQLogin/CheckLoginStatus" ->
                        """{"code":0,"data":{"isLogin":$loggedIn,"coreReady":$loggedIn,"qrcodeurl":"synthetic-qr","uin":"1000"}}"""
                    else -> "{}"
                }
                QqNapCatFixedResponseConnection(url, body)
            },
        )
        return api to statusCalls
    }

    private fun acceptingSink() = PlatformInboundSink { PlatformInboundResult.Accepted }

    private class TestRuntimeHost : PlatformRuntimeHost {
        val processes = mutableListOf<TestGuestProcess>()
        var pauseNextLaunch: (suspend () -> Unit)? = null
        var launchFailure: Exception? = null

        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess {
            launchFailure?.let { failure ->
                launchFailure = null
                throw failure
            }
            val process = TestGuestProcess().also(processes::add)
            pauseNextLaunch?.let { pause ->
                pauseNextLaunch = null
                pause()
            }
            return process
        }
    }

    private class TestGuestProcess : PlatformGuestProcess {
        override var isAlive: Boolean = true
            private set

        var stopCalls = 0
            private set

        override suspend fun awaitExit(timeoutMillis: Long): Int? = null

        override suspend fun stop() {
            stopCalls += 1
            isAlive = false
        }
    }

    private companion object {
        const val TEST_TIMEOUT_MILLIS = 5_000L
    }
}
