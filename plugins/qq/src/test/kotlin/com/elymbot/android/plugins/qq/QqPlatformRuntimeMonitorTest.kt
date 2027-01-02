package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformLoginException.Reason
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlatformRuntimeMonitorTest {
    @Test
    fun occupiedOneBotPortDoesNotLaunchGuestAndCanBeRetried() = runBlocking {
        val directory = Files.createTempDirectory("qq-occupied-onebot").toFile()
        val occupied = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val host = TestRuntimeHost()
        val api = QqNapCatLoginApi(File(directory, "unused")) { throw IOException("synthetic unavailable") }
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "occupied-onebot"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = occupied.localPort,
        )
        try {
            val failure = runCatching { handle.start(host, acceptingSink()) }.exceptionOrNull()
            assertTrue(failure is java.net.BindException)
            assertEquals(0, host.processes.size)
            occupied.close()
            handle.start(host, acceptingSink())
            assertEquals(1, host.processes.size)
        } finally {
            occupied.close()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun initialEmptyWaitingPhaseDoesNotSpendRefreshBeforeNaturalQr() = runBlocking {
        val directory = Files.createTempDirectory("qq-natural-qr").toFile()
        val refreshCalls = AtomicInteger()
        val api = loginApi(
            directory, AtomicInteger(),
            refreshQrResponse = {
                refreshCalls.incrementAndGet()
                """{"code":0,"data":{"qrcodeurl":"synthetic-updated"}}"""
            },
            statusResponse = { count ->
                if (count <= 3) """{"code":0,"data":{"isLogin":false,"coreReady":false,"loginPhase":"waiting_qrcode","qrcodeurl":""}}"""
                else loggedOutStatus("synthetic-natural")
            },
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "natural-qr"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
        )
        try {
            handle.start(TestRuntimeHost(), acceptingSink())
            withTimeout(30_000) {
                handle.state.first { it.loginChallenge?.qrMatrix == QqLoginQrEncoder.encode("synthetic-natural") }
            }
            assertEquals(0, refreshCalls.get())
            handle.refreshLogin()
            assertEquals(1, refreshCalls.get())
            val duplicate = runCatching { handle.refreshLogin() }.exceptionOrNull()
            assertEquals(Reason.COOLDOWN, (duplicate as? PlatformLoginException)?.reason)
            assertEquals(1, refreshCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun nativeInitializationWaitsForNaturalQrAndHasAnAbsoluteBound() = runBlocking {
        val directory = Files.createTempDirectory("qq-native-init").toFile()
        val clock = AtomicLong(0)
        val status = AtomicReference("""{"code":0,"data":{"loginPhase":"initializing"}}""")
        val statusCalls = AtomicInteger()
        val refreshCalls = AtomicInteger()
        val host = TestRuntimeHost()
        val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }) { url ->
            val body = when (url.path) {
                "/" -> "{}"
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" -> status.get().also { statusCalls.incrementAndGet() }
                "/api/QQLogin/RefreshQRcode" -> "{}".also { refreshCalls.incrementAndGet() }
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, body)
        }
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "native-init"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
            preparationNowNanos = clock::get,
            loginNowNanos = clock::get,
        )
        suspend fun nextStatus() {
            val before = statusCalls.get()
            clock.addAndGet(2_000_000_000L)
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { while (statusCalls.get() <= before) delay(10) }
            delay(100)
        }
        try {
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            withTimeout(TEST_TIMEOUT_MILLIS) { while (statusCalls.get() == 0) delay(10) }
            delay(100)
            status.set("""{"code":0,"data":{"isLogin":false,"isOffline":true,"loginPhase":"reconnecting"}}""")
            nextStatus()
            status.set("""{"code":0,"data":{"isLogin":false,"isOffline":false,"coreReady":false,"loginPhase":"initializing"}}""")
            clock.set(90_000_000_000L)
            nextStatus()
            assertEquals(PlatformRuntimePhase.STARTING, handle.state.value.phase)
            assertNull(handle.state.value.failure)
            assertEquals(0, refreshCalls.get())
            status.set("""{"code":0,"data":{"isLogin":false,"isOffline":false,"coreReady":false,"loginPhase":"generating_qrcode"}}""")
            nextStatus()
            assertEquals(0, refreshCalls.get())
            status.set(loggedOutStatus("synthetic-natural-qr"))
            nextStatus()
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && it.loginChallenge != null }
            }
            assertEquals(0, refreshCalls.get())

            handle.stop()
            status.set("""{"code":0,"data":{"isLogin":false,"isOffline":false,"loginPhase":"initializing"}}""")
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.STARTING } }
            nextStatus()
            clock.addAndGet(5 * 60_000_000_000L)
            nextStatus()
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.FAILED } }
            assertEquals(0, refreshCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun guestPreparationHasIdleAndAbsoluteBoundsAndCannotReopenAfterLaunch() {
        val window = QqGuestPreparationWindow()
        val minute = 60_000_000_000L
        window.begin(0)
        assertEquals(QqGuestPreparationWindow.Decision.INITIAL, window.observe(0, null))
        assertEquals(QqGuestPreparationWindow.Decision.WAIT, window.observe(0, 65))
        assertEquals(QqGuestPreparationWindow.Decision.WAIT, window.observe(7 * minute, 65))
        assertEquals(QqGuestPreparationWindow.Decision.EXHAUSTED, window.observe(10 * minute, 65))
        window.begin(0)
        for (step in 0..6) {
            assertEquals(QqGuestPreparationWindow.Decision.WAIT, window.observe(step * 7 * minute, 60 + step))
        }
        assertEquals(QqGuestPreparationWindow.Decision.EXHAUSTED, window.observe(45 * minute, 67))
        window.begin(0)
        assertEquals(QqGuestPreparationWindow.Decision.WAIT, window.observe(0, 90))
        assertEquals(QqGuestPreparationWindow.Decision.NOT_PREPARING, window.observe(minute, 96))
        assertEquals(QqGuestPreparationWindow.Decision.NOT_PREPARING, window.observe(2 * minute, 65))
    }

    @Test
    fun slowFirstPreparationWaitsForServiceAndNetworkRecoveryThenShowsQr() = runBlocking {
        val directory = Files.createTempDirectory("qq-slow-preparation").toFile()
        val clock = AtomicLong(0)
        val reachable = AtomicBoolean(false)
        val checks = AtomicInteger()
        val progress = File(directory, "runtime/rootfs/ubuntu/root/.elymbot/runtime/run/napcat_progress")
        val host = TestRuntimeHost {
            checkNotNull(progress.parentFile).mkdirs()
            progress.writeText("65")
        }
        val api = QqNapCatLoginApi(
            secretFile = File(directory, "secrets.env").apply {
                writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-webui-secret\n")
            },
            connectionFactory = { url ->
                if (!reachable.get()) {
                    checks.incrementAndGet()
                    throw IOException("synthetic service starting")
                }
                val response = when (url.path) {
                    "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                    "/api/QQLogin/CheckLoginStatus" -> loggedOutStatus("synthetic-ready-qr")
                    else -> "{}"
                }
                QqNapCatFixedResponseConnection(url, response)
            },
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "slow-preparation"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
            preparationNowNanos = clock::get,
        )
        try {
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            withTimeout(TEST_TIMEOUT_MILLIS) { while (checks.get() == 0) delay(10) }
            clock.set(7 * 60_000_000_000L)
            val before = checks.get()
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { while (checks.get() <= before) delay(10) }
            assertEquals(PlatformRuntimePhase.STARTING, handle.state.value.phase)
            assertNull(handle.state.value.failure)
            progress.writeText("96")
            reachable.set(true)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && it.loginChallenge != null }
            }
            handle.stop()
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(0) }
            assertTrue(host.emitNetworkRestored())
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)

            // A stalled preparation fails within the idle bound and can be retried.
            reachable.set(false)
            val previousChecks = checks.get()
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.STARTING && it.progressPercent == 81 }
            }
            withTimeout(TEST_TIMEOUT_MILLIS) { while (checks.get() <= previousChecks) delay(10) }
            delay(100)
            clock.addAndGet(11 * 60_000_000_000L)
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.FAILED } }
            val failedGuestCount = host.processes.size
            reachable.set(true)
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && it.loginChallenge != null }
            }
            assertEquals(failedGuestCount + 1, host.processes.size)
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun outboundRequiresTheVerifiedConnectionForRepliesAndManagement() = runBlocking {
        val directory = Files.createTempDirectory("qq-verified-send").toFile()
        val port = freeLoopbackPort()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(installationIdentity = ToolInstallationIdentity("qq", "verified-send"), dataDirectory = directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loginApi(directory, AtomicInteger()),
            oneBotPortOverride = port,
        )
        val sends = AtomicInteger()
        val heldVerification = CompletableDeferred<Unit>()
        val releaseVerification = CompletableDeferred<Unit>()
        val heldSend = CompletableDeferred<Unit>()
        val holdNextSend = AtomicBoolean(false)
        val received = CompletableDeferred<Unit>()
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        fun respond(connection: TestWebSocketClient, holdVerification: Boolean) = launch(Dispatchers.IO) {
            while (currentCoroutineContext().isActive) {
                val payload = runCatching { connection.readServerText() }.getOrNull() ?: break
                val request = Json.parseToJsonElement(payload).jsonObject
                val action = request["action"]?.jsonPrimitive?.contentOrNull ?: continue
                val echo = request["echo"]?.jsonPrimitive?.contentOrNull ?: continue
                if (action == "get_login_info" && holdVerification) {
                    heldVerification.complete(Unit)
                    launch {
                        releaseVerification.await()
                        connection.sendText(buildJsonObject {
                            put("status", "ok")
                            put("retcode", 0)
                            put("data", buildJsonObject { put("user_id", TEST_ACCOUNT_ID.toLong()) })
                            put("echo", echo)
                        }.toString())
                    }
                    continue
                }
                val data = if (action == "get_login_info") buildJsonObject { put("user_id", TEST_ACCOUNT_ID.toLong()) }
                else {
                    sends.incrementAndGet()
                    if (holdNextSend.compareAndSet(true, false)) {
                        heldSend.complete(Unit)
                        continue
                    }
                    buildJsonObject { put("message_id", "123") }
                }
                connection.sendText(buildJsonObject {
                    put("status", "ok")
                    put("retcode", 0)
                    put("data", data)
                    put("echo", echo)
                }.toString())
            }
        }
        try {
            handle.start(TestRuntimeHost(), PlatformInboundSink {
                received.complete(Unit)
                PlatformInboundResult.Accepted
            })
            val first = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = first
            responder = respond(first, false)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            val settings = handle.settings.value
            handle.updateSettings(settings.revision, settings.settings.copy(allowedPrivateUserIds = setOf("2000"), adminUserIds = setOf("2000")))
            val request = PlatformOutboundMessage(
                MessageRoute("qq", "private:2000", TEST_ACCOUNT_ID, "2000", scene = PlatformMessageScene.PRIVATE),
                listOf(AgentMessageSegment.Text("synthetic")),
            )
            assertTrue(handle.send(request) is PlatformDeliveryResult.Delivered)
            first.sendText("""{"post_type":"message","message_type":"private","self_id":"$TEST_ACCOUNT_ID","user_id":"2000","message_id":"99","message":[{"type":"text","data":{"text":"/op 3000"}}]}""")
            withTimeout(TEST_TIMEOUT_MILLIS) { received.await() }
            assertEquals(1, sends.get())
            holdNextSend.set(true)
            val uncertain = async { handle.send(request) }
            withTimeout(TEST_TIMEOUT_MILLIS) { heldSend.await() }
            val second = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = second
            assertTrue(withTimeout(TEST_TIMEOUT_MILLIS) { uncertain.await() } is PlatformDeliveryResult.Unknown)
            responder.cancelAndJoin()
            responder = respond(second, true)
            withTimeout(TEST_TIMEOUT_MILLIS) { heldVerification.await() }
            assertTrue(handle.send(request) is PlatformDeliveryResult.Failed)
            delay(150)
            assertEquals(2, sends.get())
            releaseVerification.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            delay(150)
            assertEquals(2, sends.get())
            assertTrue(handle.send(request) is PlatformDeliveryResult.Delivered)
            assertEquals(3, sends.get())
        } finally {
            releaseVerification.complete(Unit)
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun realChildExitRecoversTheSavedAccountWithOneQuickLogin() = runBlocking {
        val directory = Files.createTempDirectory("qq-real-child-recovery").toFile()
        val port = freeLoopbackPort()
        val loggedIn = AtomicBoolean(true)
        val quickCalls = AtomicInteger()
        val children = CopyOnWriteArrayList<Process>()
        val host = object : PlatformRuntimeHost {
            override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess {
                val java = File(System.getProperty("java.home"), "bin/java" + if (File.separatorChar == '\\') ".exe" else "")
                val classPath = listOf(GuestChild::class.java, Unit::class.java).joinToString(File.pathSeparator) {
                    File(it.protectionDomain.codeSource.location.toURI()).absolutePath
                }
                val process = ProcessBuilder(java.absolutePath, "-cp", classPath, GuestChild::class.java.name).start()
                children.add(process)
                return object : PlatformGuestProcess {
                    override val isAlive: Boolean get() = process.isAlive
                    override suspend fun awaitExit(timeoutMillis: Long): Int? = runInterruptible(Dispatchers.IO) {
                        if (process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) process.exitValue() else null
                    }
                    override suspend fun stop() = runInterruptible(Dispatchers.IO) {
                        process.outputStream.close()
                        if (!process.waitFor(2, TimeUnit.SECONDS)) {
                            process.destroyForcibly()
                            check(process.waitFor(2, TimeUnit.SECONDS))
                        }
                        Unit
                    }
                }
            }
        }
        val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }) { url ->
            val response = when (url.path) {
                "/" -> "{}"
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" -> if (loggedIn.get()) LOGGED_IN_STATUS else
                    """{"code":0,"data":{"isLogin":false,"coreReady":false,"loginPhase":"waiting_qrcode","qrcodeurl":""}}"""
                "/api/QQLogin/GetQuickLoginList" -> """{"code":0,"data":["$TEST_ACCOUNT_ID"]}"""
                "/api/QQLogin/SetQuickLogin" -> {
                    quickCalls.incrementAndGet()
                    loggedIn.set(true)
                    """{"code":0,"data":null}"""
                }
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, response)
        }
        val recoveryDelay = CompletableDeferred<Long>()
        val releaseRecovery = CompletableDeferred<Unit>()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(installationIdentity = ToolInstallationIdentity("qq", "real-child"), dataDirectory = directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = port,
            recoveryDelayOverride = { recoveryDelay.complete(it); releaseRecovery.await() },
        )
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        try {
            handle.start(host, acceptingSink())
            val first = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = first
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(first) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertEquals(TEST_ACCOUNT_ID, QqSavedLoginAccount(directory).read())
            loggedIn.set(false)
            children.single().destroyForcibly()
            assertEquals(1_000L, withTimeout(TEST_TIMEOUT_MILLIS) { recoveryDelay.await() })
            assertEquals(1, children.size)
            first.close()
            responder.cancelAndJoin()
            releaseRecovery.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) { while (children.size < 2) delay(20) }
            val second = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = second
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(second) }
            withTimeout(QR_POLL_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertEquals(1, quickCalls.get())
            assertEquals(2, children.size)
        } finally {
            releaseRecovery.complete(Unit)
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            children.filter { it.isAlive }.forEach { it.destroyForcibly() }
            directory.deleteRecursively()
        }
    }

    object GuestChild {
        @JvmStatic fun main(args: Array<String>) { System.`in`.read() }
    }

    @Test
    fun verifiedLoginSurvivesStopAndCanBeManuallyResumedWhenAutoLoginIsDisabled() = runBlocking {
        val directory = Files.createTempDirectory("qq-saved-login").toFile()
        val port = freeLoopbackPort()
        val loggedIn = AtomicBoolean(false)
        val quickCalls = AtomicInteger()
        val listCalls = AtomicInteger()
        val emptyLists = AtomicInteger()
        val loseSetResponse = AtomicBoolean(false)
        val blockList = AtomicBoolean(false)
        val wallClock = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val listEntered = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        val api = QqNapCatLoginApi(
            secretFile = File(directory, "secrets.env").apply {
                writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
            },
            connectionFactory = { url ->
                val response = when (url.path) {
                    "/" -> "{}"
                    "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                    "/api/QQLogin/CheckLoginStatus" ->
                        if (loggedIn.get()) LOGGED_IN_STATUS else loggedOutStatus("synthetic-qr")
                    "/api/QQLogin/GetQuickLoginList" -> {
                        listCalls.incrementAndGet()
                        if (blockList.get()) {
                            listEntered.countDown()
                            check(releaseList.await(8, TimeUnit.SECONDS))
                        }
                        if (emptyLists.getAndDecrement() > 0) """{"code":0,"data":[]}"""
                        else """{"code":0,"data":["$TEST_ACCOUNT_ID"]}"""
                    }
                    "/api/QQLogin/SetQuickLogin" -> {
                        quickCalls.incrementAndGet()
                        if (loseSetResponse.get()) {
                            return@QqNapCatLoginApi object : QqNapCatFixedResponseConnection(url, "{}") {
                                override fun getResponseCode(): Int = throw IOException("synthetic lost response")
                            }
                        }
                        loggedIn.set(true)
                        """{"code":0,"data":null}"""
                    }
                    else -> error("Unexpected endpoint")
                }
                QqNapCatFixedResponseConnection(url, response)
            },
        )
        fun newHandle(): QqPlatformPluginHandleImpl {
            wallClock.addAndGet(61_000)
            return QqPlatformPluginHandleImpl(
            context = PluginHostContext(installationIdentity = ToolInstallationIdentity("qq", "synthetic-login"), dataDirectory = directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = port,
            loginThrottleOverride = QqLoginThrottle(directory) { wallClock.get() },
            )
        }
        var handle = newHandle()
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        try {
            val firstHost = TestRuntimeHost()
            handle.updateAutoLogin(false, handle.autoLoginSettings.value.revision)
            handle.start(firstHost, acceptingSink())
            handle.refreshLogin()
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && it.loginChallenge != null }
            }
            loggedIn.set(true)
            var connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertEquals(TEST_ACCOUNT_ID, QqSavedLoginAccount(directory).read())
            withTimeout(TEST_TIMEOUT_MILLIS) { firstHost.awaitNetworkListeners(1) }
            loggedIn.set(false)
            assertTrue(firstHost.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN }
            }
            assertEquals(0, quickCalls.get())
            loggedIn.set(true)
            assertTrue(firstHost.emitNetworkRestored())
            val recovery = withTimeoutOrNull(20_000) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertNotNull("recovery phase=" + handle.state.value.phase + " listCalls=" + listCalls.get(), recovery)
            handle.updateAutoLogin(true, handle.autoLoginSettings.value.revision)
            handle.updateAutoLogin(false, handle.autoLoginSettings.value.revision)
            loggedIn.set(false)
            withTimeout(TEST_TIMEOUT_MILLIS) { firstHost.awaitNetworkListeners(1) }
            assertTrue(firstHost.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN }
            }
            assertEquals(0, quickCalls.get())
            handle.stop()
            connection.close()
            responder.cancelAndJoin()
            handle.close()

            loggedIn.set(false)
            handle = newHandle()
            handle.updateAutoLogin(false, handle.autoLoginSettings.value.revision)
            handle.start(TestRuntimeHost(), acceptingSink())
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(0, quickCalls.get())
            handle.refreshLogin()
            connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            val activeConnection = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(activeConnection) }
            withTimeout(QR_POLL_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertEquals(1, quickCalls.get())
            handle.stop()
            connection.close()
            responder.cancelAndJoin()
            handle.close()

            loggedIn.set(false)
            emptyLists.set(1)
            val previousListCalls = listCalls.get()
            handle = newHandle()
            handle.updateAutoLogin(true, handle.autoLoginSettings.value.revision)
            handle.start(TestRuntimeHost(), acceptingSink())
            connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            val automaticConnection = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(automaticConnection) }
            withTimeout(QR_POLL_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertEquals(2, quickCalls.get())
            assertEquals(previousListCalls + 2, listCalls.get())
            handle.stop()
            connection.close()
            responder.cancelAndJoin()
            handle.close()

            loggedIn.set(false)
            emptyLists.set(100)
            handle = newHandle()
            val emptyStart = listCalls.get()
            handle.start(TestRuntimeHost(), acceptingSink())
            withTimeout(QR_POLL_TIMEOUT_MILLIS) {
                while (listCalls.get() < emptyStart + 3) delay(20)
            }
            delay(2_300)
            assertEquals(emptyStart + 3, listCalls.get())
            assertEquals(2, quickCalls.get())
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            handle.stop()
            handle.close()

            emptyLists.set(0)
            blockList.set(true)
            handle = newHandle()
            handle.start(TestRuntimeHost(), acceptingSink())
            assertTrue(withContext(Dispatchers.IO) { listEntered.await(8, TimeUnit.SECONDS) })
            val stop = launch(start = CoroutineStart.UNDISPATCHED) { handle.stop() }
            releaseList.countDown()
            stop.join()
            assertEquals(2, quickCalls.get())
            assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
            handle.close()

            blockList.set(false)
            loseSetResponse.set(true)
            handle = newHandle()
            handle.start(TestRuntimeHost(), acceptingSink())
            withTimeout(QR_POLL_TIMEOUT_MILLIS) {
                while (quickCalls.get() < 3) delay(20)
            }
            delay(2_300)
            assertEquals(3, quickCalls.get())
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)
            handle.stop()
            handle.logout()
            assertNull(QqSavedLoginAccount(directory).read())
            assertTrue(QqSavedLoginAccount(directory).requiresManual())
        } finally {
            releaseList.countDown()
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun networkRecoveryTriggersOneLoginAndAccountRecheckAndStopsWithRuntime() = runBlocking {
        val directory = Files.createTempDirectory("qq-network-recovery-monitor").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val statusCalls = AtomicInteger()
        val loginInfoCalls = AtomicInteger()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(
                installationIdentity = ToolInstallationIdentity("qq", "network-recovery-monitor"),
                dataDirectory = directory,
            ),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loginApi(directory, statusCalls),
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var actionResponder: Job? = null
        try {
            handle.start(host, acceptingSink())
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            val activeClient = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = activeClient
            actionResponder = launch(Dispatchers.IO) {
                answerLoginInfoActions(activeClient, loginInfoCalls = loginInfoCalls)
            }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            delay(150)

            val baselineStatusCalls = statusCalls.get()
            val baselineLoginInfoCalls = loginInfoCalls.get()
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() == baselineStatusCalls) delay(10)
                while (loginInfoCalls.get() == baselineLoginInfoCalls) delay(10)
            }
            assertEquals(baselineStatusCalls + 1, statusCalls.get())
            assertEquals(baselineLoginInfoCalls + 1, loginInfoCalls.get())
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)
            assertEquals(TEST_ACCOUNT_ID, handle.state.value.accountId)

            val stableStatusCalls = statusCalls.get()
            val stableLoginInfoCalls = loginInfoCalls.get()
            delay(STABLE_CONNECTION_OBSERVATION_MILLIS)
            assertEquals(stableStatusCalls, statusCalls.get())
            assertEquals(stableLoginInfoCalls, loginInfoCalls.get())

            handle.stop()
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(0) }
            val stoppedStatusCalls = statusCalls.get()
            val stoppedLoginInfoCalls = loginInfoCalls.get()
            assertTrue(host.emitNetworkRestored())
            delay(150)
            assertEquals(stoppedStatusCalls, statusCalls.get())
            assertEquals(stoppedLoginInfoCalls, loginInfoCalls.get())
        } finally {
            client?.close()
            actionResponder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun connectedMonitorUsesHeartbeatDisconnectAndGuestExitEventsInsteadOfLoginPolling() = runBlocking {
        val recoveryInfoCalls = AtomicInteger()
        val directory = Files.createTempDirectory("qq-runtime-monitor").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val statusCalls = AtomicInteger()
        val recoveryDelayReached = CompletableDeferred<Long>()
        val releaseRecoveryDelay = CompletableDeferred<Unit>()
        val loginApi = loginApi(directory, statusCalls)
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(
                installationIdentity = ToolInstallationIdentity("qq", "monitor-instance"),
                dataDirectory = directory,
            ),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            oneBotServerStartOverride = null,
            loginApiOverride = loginApi,
            oneBotPortOverride = port,
            recoveryDelayOverride = { delayMillis ->
                recoveryDelayReached.complete(delayMillis)
                releaseRecoveryDelay.await()
            },
        )
        var client: TestWebSocketClient? = null
        var actionResponder: Job? = null
        try {
            handle.start(host, acceptingSink())
            val activeClient = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = activeClient
            actionResponder = launch(Dispatchers.IO) { answerLoginInfoActions(activeClient, loginInfoCalls = recoveryInfoCalls) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }

            val connectedStatusCalls = statusCalls.get()
            activeClient.sendText(HEALTHY_HEARTBEAT)
            delay(STABLE_CONNECTION_OBSERVATION_MILLIS)
            assertEquals("steady heartbeats must not cause REST login polling", connectedStatusCalls, statusCalls.get())
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)

            activeClient.sendText(OFFLINE_HEARTBEAT)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTING && it.accountId == null }
            }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() == connectedStatusCalls) delay(10)
            }
            val degradedStatusCalls = statusCalls.get()
            assertEquals(connectedStatusCalls + 1, degradedStatusCalls)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() <= degradedStatusCalls) delay(10)
            }
            val retryStatusCalls = statusCalls.get()

            activeClient.sendText(HEALTHY_HEARTBEAT)
            val recovery = withTimeoutOrNull(20_000) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            assertNotNull("heartbeat recovery phase=" + handle.state.value.phase + " checks=" + statusCalls.get() +
                " info=" + recoveryInfoCalls.get() + " failure=" + handle.state.value.failure?.reason, recovery)
            val recoveredStatusCalls = statusCalls.get()
            assertTrue(recoveredStatusCalls > retryStatusCalls)
            delay(STABLE_CONNECTION_OBSERVATION_MILLIS)
            assertEquals("recovered connection stops login polling", recoveredStatusCalls, statusCalls.get())

            activeClient.close()
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTING && it.accountId == null }
            }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() == recoveredStatusCalls) delay(10)
            }
            val disconnectedStatusCalls = statusCalls.get()
            assertEquals(recoveredStatusCalls + 1, disconnectedStatusCalls)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() <= disconnectedStatusCalls) delay(10)
            }

            host.processes.single().exit(17)
            assertFalse(host.processes.single().isAlive)
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(0) }
            awaitListenerClosed(port)
            assertEquals(1_000L, withTimeout(TEST_TIMEOUT_MILLIS) { recoveryDelayReached.await() })
            assertEquals("the first recovery waits before launching a replacement", 1, host.processes.size)
            assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
            assertNullProgress(handle)

            releaseRecoveryDelay.complete(Unit)
            val recoveredClient = withTimeout(TEST_TIMEOUT_MILLIS) {
                while (true) {
                    val candidate = runCatching {
                        withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
                    }.getOrNull()
                    if (candidate != null) return@withTimeout candidate
                    delay(25)
                }
                error("OneBot listener did not restart")
            }
            client = recoveredClient
            actionResponder?.cancelAndJoin()
            actionResponder = launch(Dispatchers.IO) { answerLoginInfoActions(recoveredClient) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            assertEquals("one guest is relaunched after the exit", 2, host.processes.size)
            assertTrue(host.processes[1].isAlive)
            delay(STABLE_CONNECTION_OBSERVATION_MILLIS)
            assertEquals("a stable replacement is not launched again", 2, host.processes.size)
        } finally {
            releaseRecoveryDelay.complete(Unit)
            client?.close()
            actionResponder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun unhealthyHeartbeatDuringPendingLoginInfoCannotCommitConnectedState() = runBlocking {
        val directory = Files.createTempDirectory("qq-monitor-stale-login-info").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val statusCalls = AtomicInteger()
        val holdNextLoginInfo = AtomicReference<LoginInfoGate?>()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(
                installationIdentity = ToolInstallationIdentity("qq", "monitor-stale-account"),
                dataDirectory = directory,
            ),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loginApi(directory, statusCalls),
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var actionResponder: Job? = null
        var refresh: Job? = null
        try {
            handle.start(host, acceptingSink())
            val activeClient = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = activeClient
            actionResponder = launch(Dispatchers.IO) { answerLoginInfoActions(activeClient, holdNextLoginInfo) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }

            val callsBeforeRefresh = statusCalls.get()
            val gate = LoginInfoGate()
            holdNextLoginInfo.set(gate)
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { gate.entered.await() }

            activeClient.sendText(OFFLINE_HEARTBEAT)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTING && it.accountId == null }
            }
            gate.release.complete(Unit)
            withTimeout(TEST_TIMEOUT_MILLIS) {
                while (statusCalls.get() < callsBeforeRefresh + 2) delay(10)
            }
            delay(100)

            assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
            assertNull(handle.state.value.accountId)
        } finally {
            holdNextLoginInfo.get()?.release?.complete(Unit)
            refresh?.cancelAndJoin()
            client?.close()
            actionResponder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun connectedAccountDoesNotRefreshQrOnManualClick() = runBlocking {
        val directory = Files.createTempDirectory("qq-monitor-qr-polling").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val statusCalls = AtomicInteger()
        val refreshQrCalls = AtomicInteger()
        val quickCalls = AtomicInteger()
        val loginApi = loginApi(
            directory = directory,
            statusCalls = statusCalls,
            refreshQrResponse = {
                if (refreshQrCalls.getAndIncrement() == 0) {
                    """{"code":1,"data":{}}"""
                } else {
                    """{"code":0,"data":{}}"""
                }
            },
            statusResponse = { LOGGED_IN_STATUS },
            quickCalls = quickCalls,
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(
                installationIdentity = ToolInstallationIdentity("qq", "monitor-qr-polling"),
                dataDirectory = directory,
            ),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loginApi,
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var actionResponder: Job? = null
        try {
            handle.start(host, acceptingSink())
            val activeClient = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = activeClient
            actionResponder = launch(Dispatchers.IO) { answerLoginInfoActions(activeClient) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == TEST_ACCOUNT_ID }
            }

            val baseline = statusCalls.get()
            val failure = runCatching { handle.refreshLogin() }.exceptionOrNull()
            assertEquals(Reason.NOT_READY, (failure as? PlatformLoginException)?.reason)
            assertEquals(0, refreshQrCalls.get())
            assertEquals(baseline, statusCalls.get())
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)
        } finally {
            client?.close()
            actionResponder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun expiredSavedLoginWaitsForCurrentNaturalQrWithoutRepeatingSubmission() = runBlocking {
        val directory = Files.createTempDirectory("qq-expired-saved").toFile()
        QqSavedLoginAccount(directory).save(TEST_ACCOUNT_ID)
        val submissions = AtomicInteger()
        val refreshes = AtomicInteger()
        val checks = AtomicInteger()
        val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }) { url ->
            val body = when (url.path) {
                "/" -> "{}"
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic"}}"""
                "/api/QQLogin/CheckLoginStatus" -> when (checks.incrementAndGet()) {
                    1 -> loggedOutStatus("old")
                    2 -> """{"code":0,"data":{"isLogin":false,"qrcodeurl":"old","loginError":"synthetic"}}"""
                    else -> loggedOutStatus("current")
                }
                "/api/QQLogin/GetQuickLoginList" -> """{"code":0,"data":["$TEST_ACCOUNT_ID"]}"""
                "/api/QQLogin/SetQuickLogin" -> """{"code":-1,"message":"synthetic"}""".also { submissions.incrementAndGet() }
                "/api/QQLogin/RefreshQRcode" -> "{}".also { refreshes.incrementAndGet() }
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, body)
        }
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "expired-saved"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
        )
        try {
            handle.updateAutoLogin(false, handle.autoLoginSettings.value.revision)
            handle.start(TestRuntimeHost(), acceptingSink())
            assertEquals(0, submissions.get())
            handle.refreshLogin()
            val observed = withTimeout(25_000) {
                handle.state.first { it.loginChallenge != null || it.phase == PlatformRuntimePhase.FAILED }
            }
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, observed.phase)
            assertEquals(QqLoginQrEncoder.encode("current"), observed.loginChallenge?.qrMatrix)
            assertEquals(1, submissions.get())
            assertEquals(0, refreshes.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun quickLoginRechecksListAfterTransportChangesBeforeSubmission() = runBlocking {
        val directory = Files.createTempDirectory("qq-quick-transport-change").toFile()
        QqSavedLoginAccount(directory).save(TEST_ACCOUNT_ID)
        val port = freeLoopbackPort()
        val listEntered = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        val lists = AtomicInteger()
        val submissions = AtomicInteger()
        val loggedIn = AtomicBoolean(false)
        val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }) { url ->
            val body = when (url.path) {
                "/" -> "{}"
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic"}}"""
                "/api/QQLogin/CheckLoginStatus" -> if (loggedIn.get()) LOGGED_IN_STATUS else loggedOutStatus("synthetic-qr")
                "/api/QQLogin/GetQuickLoginList" -> {
                    if (lists.incrementAndGet() == 1) {
                        listEntered.countDown()
                        check(releaseList.await(8, TimeUnit.SECONDS))
                    }
                    """{"code":0,"data":["$TEST_ACCOUNT_ID"]}"""
                }
                "/api/QQLogin/SetQuickLogin" -> {
                    submissions.incrementAndGet()
                    loggedIn.set(true)
                    """{"code":0,"data":null}"""
                }
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, body)
        }
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "quick-transport-change"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        try {
            handle.start(TestRuntimeHost(), acceptingSink())
            assertTrue(withContext(Dispatchers.IO) { listEntered.await(8, TimeUnit.SECONDS) })
            val connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTING }
            }
            releaseList.countDown()
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED }
            }
            assertEquals(2, lists.get())
            assertEquals(1, submissions.get())
        } finally {
            releaseList.countDown()
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun restartingQrResponseWaitsForTheExistingChallengeWithoutResubmission() = runBlocking {
        val directory = Files.createTempDirectory("qq-qr-restarting-response").toFile()
        val refreshCalls = AtomicInteger()
        val api = loginApi(
            directory, AtomicInteger(),
            refreshQrResponse = {
                refreshCalls.incrementAndGet()
                """{"code":0,"data":{"qrcodeurl":"","restarting":true}}"""
            },
            statusResponse = {
                if (refreshCalls.get() > 0) loggedOutStatus("synthetic-ready-qr")
                else """{"code":0,"data":{"isLogin":false,"coreReady":false,"qrcodeurl":""}}"""
            },
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "qr-restarting-response"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
        )
        try {
            handle.start(TestRuntimeHost(), acceptingSink())
            withTimeout(30_000) {
                handle.state.first {
                    it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN &&
                        it.loginChallenge?.qrMatrix == QqLoginQrEncoder.encode("synthetic-ready-qr")
                }
            }
            assertEquals(1, refreshCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun startupWaitsThroughReconnectingWithoutSpendingQrAttempts() = runBlocking {
        val directory = Files.createTempDirectory("qq-startup-reconnecting").toFile()
        val refreshCalls = AtomicInteger()
        val api = loginApi(
            directory, AtomicInteger(),
            refreshQrResponse = {
                refreshCalls.incrementAndGet()
                """{"code":0,"data":{"qrcodeurl":"","restarting":true}}"""
            },
            statusResponse = { count ->
                if (count <= 2) """{"code":0,"data":{"isLogin":false,"isOffline":false,"coreReady":false,"loginPhase":"reconnecting","qrcodeurl":""}}"""
                else loggedOutStatus("synthetic-ready-qr")
            },
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "startup-reconnecting"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = freeLoopbackPort(),
        )
        try {
            handle.start(TestRuntimeHost(), acceptingSink())
            withTimeout(15_000) {
                handle.state.first {
                    it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && it.loginChallenge != null
                }
            }
            assertEquals(0, refreshCalls.get())
        } finally {
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun remoteLogoutAfterConnectionRequestsQrAndResumesPolling() = checkRemoteLogout(false)

    @Test
    fun kickedOfflineRecreatesGuestOnceForNaturalQrWithoutQuickLogin() = checkRemoteLogout(true)

    @Test
    fun explicitStopDuringKickPreventsReplacementGuest() = checkRemoteLogout(true, stopDuringKick = true)

    @Test
    fun guestExitBeforeScanCannotRetryTheKickedAccount() = checkRemoteLogout(true, exitBeforeScan = true)

    private fun checkRemoteLogout(
        kicked: Boolean,
        stopDuringKick: Boolean = false,
        exitBeforeScan: Boolean = false,
    ) = runBlocking {
        val directory = Files.createTempDirectory("qq-monitor-remote-logout").toFile()
        val port = freeLoopbackPort()
        val statusCalls = AtomicInteger()
        val refreshCalls = AtomicInteger()
        val loggedOut = AtomicBoolean(false)
        val stopping = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val recreated = AtomicBoolean(false)
        val recovered = AtomicBoolean(false)
        val host = TestRuntimeHost { launch ->
            if (launch == 2) recreated.set(true)
            if (launch == 3) recovered.set(true)
        }
        val quickCalls = AtomicInteger()
        val api = loginApi(
            directory, statusCalls,
            refreshQrResponse = {
                refreshCalls.incrementAndGet()
                """{"code":0,"data":{"qrcodeurl":"synthetic-remote-qr"}}"""
            },
            quickCalls = quickCalls,
            statusResponse = {
                when {
                    !loggedOut.get() -> LOGGED_IN_STATUS
                    recovered.get() -> loggedOutStatus("synthetic-after-exit")
                    !kicked || recreated.get() -> loggedOutStatus("synthetic-remote-qr")
                    else -> """{"code":0,"data":{"isLogin":false,"isOffline":false,"loginPhase":"offline","qrcodeurl":"","loginError":"[KickedOffLine] synthetic"}}"""
                }
            },
        )
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "monitor-remote-logout"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        try {
            handle.start(host, acceptingSink())
            val connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED }
            }
            if (stopDuringKick) host.processes.single().beforeStop = {
                stopping.complete(Unit)
                releaseStop.await()
            }
            loggedOut.set(true)
            if (stopDuringKick) {
                // Detect the kick while the original WebSocket still appears healthy.
                withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
                assertTrue(host.emitNetworkRestored())
            } else if (kicked) {
                connection.sendText(OFFLINE_HEARTBEAT)
            } else {
                connection.close()
                client = null
            }
            if (stopDuringKick) {
                withTimeout(TEST_TIMEOUT_MILLIS) { stopping.await() }
                assertNull(handle.state.value.accountId)
                assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
                val stop = launch(start = CoroutineStart.UNDISPATCHED) { handle.stop() }
                releaseStop.complete(Unit)
                withTimeout(TEST_TIMEOUT_MILLIS) { stop.join() }
                assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
                assertFalse(host.processes.single().isAlive)
                assertEquals(0, refreshCalls.get())
                assertEquals(0, quickCalls.get())
                return@runBlocking
            }
            withTimeout(TEST_TIMEOUT_MILLIS + 7_000) {
                handle.state.first {
                    it.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN &&
                        it.loginChallenge?.qrMatrix == QqLoginQrEncoder.encode("synthetic-remote-qr")
                }
            }
            assertEquals(if (kicked) 2 else 1, host.processes.size)
            if (exitBeforeScan) {
                host.processes.last().exit(137)
                withTimeout(TEST_TIMEOUT_MILLIS) {
                    handle.state.first {
                        it.loginChallenge?.qrMatrix == QqLoginQrEncoder.encode("synthetic-after-exit")
                    }
                }
                assertEquals(3, host.processes.size)
            }
            assertEquals(!kicked, host.processes.first().isAlive)
            assertTrue(host.processes.last().isAlive)
            assertEquals(0, refreshCalls.get())
            assertEquals(0, quickCalls.get())
        } finally {
            releaseStop.complete(Unit)
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun offlineDoesNotRequestQrAndFailedQrRefreshIsNotRepeated() = runBlocking {
        for (offline in listOf(true, false)) {
            val directory = Files.createTempDirectory("qq-monitor-offline").toFile()
            val port = freeLoopbackPort()
            val statusCalls = AtomicInteger()
            val refreshCalls = AtomicInteger()
            val quickCalls = AtomicInteger()
            val disconnected = AtomicBoolean(false)
            val qrReady = AtomicBoolean(false)
            val api = loginApi(
                directory, statusCalls,
                refreshQrResponse = {
                    refreshCalls.incrementAndGet()
                    """{"code":1,"data":{}}"""
                },
                quickCalls = quickCalls,
                statusResponse = {
                    if (!disconnected.get()) LOGGED_IN_STATUS
                    else if (qrReady.get()) loggedOutStatus("synthetic-late-qr")
                    else """{"code":0,"data":{"isLogin":false,"isOffline":$offline,"qrcodeurl":""}}"""
                },
            )
            val handle = QqPlatformPluginHandleImpl(
                context = PluginHostContext(ToolInstallationIdentity("qq", "monitor-offline"), directory),
                runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
                loginApiOverride = api,
                oneBotPortOverride = port,
            )
            var client: TestWebSocketClient? = null
            var responder: Job? = null
            try {
                handle.start(TestRuntimeHost(), acceptingSink())
                val connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
                client = connection
                responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection) }
                withTimeout(TEST_TIMEOUT_MILLIS) {
                    handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED }
                }
                val baseline = statusCalls.get()
                disconnected.set(true)
                connection.close()
                client = null
                if (offline) {
                    withTimeout(TEST_TIMEOUT_MILLIS) {
                        while (statusCalls.get() <= baseline) delay(20)
                    }
                    delay(STABLE_CONNECTION_OBSERVATION_MILLIS)
                    assertEquals(0, refreshCalls.get())
                    assertEquals(PlatformRuntimePhase.CONNECTING, handle.state.value.phase)
                } else {
                    withTimeout(25_000) { while (refreshCalls.get() < 1) delay(20) }
                    assertEquals(1, refreshCalls.get())
                    withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.FAILED } }
                    qrReady.set(true)
                    assertEquals(1, refreshCalls.get())
                }
                assertEquals(0, quickCalls.get())
            } finally {
                client?.close()
                responder?.cancelAndJoin()
                handle.stop()
                handle.close()
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun differentAccountCannotReplaceVerifiedSelectionWithoutLogout() = runBlocking {
        val directory = Files.createTempDirectory("qq-unselected-account").toFile()
        val port = freeLoopbackPort()
        val account = AtomicReference(TEST_ACCOUNT_ID)
        val host = TestRuntimeHost()
        val api = loginApi(directory, AtomicInteger(), statusResponse = {
            """{"code":0,"data":{"isLogin":true,"coreReady":true,"uin":"${account.get()}"}}"""
        })
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "unselected-account"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = api,
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        try {
            handle.start(host, acceptingSink())
            val connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection, accountId = account::get) }
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED } }
            account.set("2000")
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { handle.state.first { it.phase == PlatformRuntimePhase.FAILED } }
            assertEquals(com.elymbot.core.contract.PlatformRuntimeFailureReason.AUTHENTICATION, handle.state.value.failure?.reason)
            assertNull(handle.state.value.accountId)
            assertEquals(TEST_ACCOUNT_ID, QqSavedLoginAccount(directory).read())
        } finally {
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun confirmedLogoutFencesPendingMonitorAccountVerification() = runBlocking {
        val directory = Files.createTempDirectory("qq-monitor-logout-fence").toFile()
        val port = freeLoopbackPort()
        val host = TestRuntimeHost()
        val gate = LoginInfoGate()
        val hold = AtomicReference<LoginInfoGate?>(null)
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(ToolInstallationIdentity("qq", "monitor-logout-fence"), directory),
            runtimeAssetPreparationOverride = { writeOneBotToken(directory) },
            loginApiOverride = loginApi(directory, AtomicInteger()),
            oneBotPortOverride = port,
        )
        var client: TestWebSocketClient? = null
        var responder: Job? = null
        var refresh: Job? = null
        try {
            handle.start(host, acceptingSink())
            val connection = withContext(Dispatchers.IO) { TestWebSocketClient.connect(port) }
            client = connection
            responder = launch(Dispatchers.IO) { answerLoginInfoActions(connection, hold) }
            withTimeout(TEST_TIMEOUT_MILLIS) {
                handle.state.first { it.phase == PlatformRuntimePhase.CONNECTED }
            }
            hold.set(gate)
            withTimeout(TEST_TIMEOUT_MILLIS) { host.awaitNetworkListeners(1) }
            assertTrue(host.emitNetworkRestored())
            withTimeout(TEST_TIMEOUT_MILLIS) { gate.entered.await() }
            handle.logout()
            gate.release.complete(Unit)
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertNull(handle.state.value.accountId)
            assertNull(QqSavedLoginAccount(directory).read())
            handle.stop()
            handle.start(TestRuntimeHost(), acceptingSink())
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
        } finally {
            gate.release.complete(Unit)
            refresh?.cancelAndJoin()
            client?.close()
            responder?.cancelAndJoin()
            handle.stop()
            handle.close()
            directory.deleteRecursively()
        }
    }
    internal suspend fun answerLoginInfoActionsForPolicyTest(client: TestWebSocketClient) =
        answerLoginInfoActions(client)

    private suspend fun answerLoginInfoActions(
        client: TestWebSocketClient,
        holdNextLoginInfo: AtomicReference<LoginInfoGate?> = AtomicReference(null),
        loginInfoCalls: AtomicInteger? = null,
        accountId: () -> String = { TEST_ACCOUNT_ID },
    ) {
        while (currentCoroutineContext().isActive) {
            val requestText = try {
                withContext(Dispatchers.IO) { client.readServerText() }
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            val request = runCatching { Json.parseToJsonElement(requestText).jsonObject }.getOrNull() ?: continue
            if (request["action"]?.jsonPrimitive?.contentOrNull != "get_login_info") continue
            loginInfoCalls?.incrementAndGet()
            val echo = request["echo"]?.jsonPrimitive?.contentOrNull ?: continue
            holdNextLoginInfo.getAndSet(null)?.let { gate ->
                gate.entered.complete(Unit)
                gate.release.await()
            }
            try {
                client.sendText(
                    buildJsonObject {
                        put("status", "ok")
                        put("retcode", 0)
                        put("data", buildJsonObject { put("user_id", accountId().toLong()) })
                        put("echo", echo)
                    }.toString(),
                )
            } catch (_: IOException) {
                return
            }
        }
    }

    private fun loginApi(
        directory: File,
        statusCalls: AtomicInteger,
        refreshQrResponse: () -> String = { """{"code":0,"data":{}}""" },
        quickCalls: AtomicInteger? = null,
        statusResponse: (Int) -> String = { LOGGED_IN_STATUS },
    ) = QqNapCatLoginApi(
        secretFile = File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-webui-secret\n", Charsets.UTF_8)
        },
        connectionFactory = { url ->
            val response = when (url.path) {
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" -> {
                    statusResponse(statusCalls.incrementAndGet())
                }
                "/api/QQLogin/RefreshQRcode" -> refreshQrResponse()
                "/api/QQLogin/SetQuickLogin" -> {
                    quickCalls?.incrementAndGet()
                    """{"code":0,"data":null}"""
                }
                "/api/QQLogin/GetQuickLoginList" -> """{"code":0,"data":["$TEST_ACCOUNT_ID"]}"""
                else -> "{}"
            }
            QqNapCatFixedResponseConnection(url, response)
        },
    )

    private fun loggedOutStatus(qrContent: String): String =
        """{"code":0,"data":{"isLogin":false,"coreReady":false,"qrcodeurl":"$qrContent"}}"""

    private fun loggedInStatus(coreReady: Boolean): String =
        """{"code":0,"data":{"isLogin":true,"coreReady":$coreReady,"uin":"$TEST_ACCOUNT_ID"}}"""

    private fun writeOneBotToken(directory: File) {
        File(directory, "runtime/rootfs/ubuntu/root/.elymbot/runtime/config/runtime-secrets.env").apply {
            checkNotNull(parentFile).mkdirs()
            writeText("ONEBOT_WS_TOKEN=${"a".repeat(32)}\n", Charsets.UTF_8)
        }
    }

    private fun freeLoopbackPort(): Int = ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_HOST)).use {
        it.localPort
    }

    private suspend fun awaitListenerClosed(port: Int) {
        withTimeout(TEST_TIMEOUT_MILLIS) {
            while (true) {
                val refused = try {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(InetAddress.getByName(LOOPBACK_HOST), port), 250)
                    }
                    false
                } catch (_: ConnectException) {
                    true
                }
                if (refused) return@withTimeout
                delay(25)
            }
        }
    }

    private fun acceptingSink() = PlatformInboundSink { PlatformInboundResult.Accepted }

    private class LoginInfoGate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    private fun assertNullProgress(handle: QqPlatformPluginHandleImpl) {
        assertNull(handle.state.value.progressPercent)
        assertNull(handle.state.value.startupStage)
    }

    private class TestRuntimeHost(
        private val beforeLaunch: suspend (Int) -> Unit = {},
    ) : PlatformRuntimeHost, PlatformNetworkRecoveryProvider {
        private val networkRestored = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val processes = mutableListOf<TestGuestProcess>()

        override fun networkRestoredEvents() = networkRestored

        fun emitNetworkRestored(): Boolean = networkRestored.tryEmit(Unit)

        suspend fun awaitNetworkListeners(expectedCount: Int) {
            networkRestored.subscriptionCount.first { it == expectedCount }
        }

        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess {
            beforeLaunch(processes.size + 1)
            return TestGuestProcess().also(processes::add)
        }
    }

    private class TestGuestProcess : PlatformGuestProcess {
        private val exitCode = CompletableDeferred<Int>()

        @Volatile
        override var isAlive: Boolean = true
            private set

        override suspend fun awaitExit(timeoutMillis: Long): Int? = withTimeoutOrNull(timeoutMillis) {
            exitCode.await()
        }

        fun exit(code: Int) {
            isAlive = false
            exitCode.complete(code)
        }

        @Volatile var beforeStop: suspend () -> Unit = {}

        override suspend fun stop() {
            beforeStop()
            isAlive = false
            exitCode.complete(0)
        }
    }

    internal class TestWebSocketClient private constructor(
        private val socket: Socket,
        private val input: java.io.BufferedInputStream,
    ) : AutoCloseable {
        @Synchronized
        fun sendText(text: String) {
            val payload = text.toByteArray(Charsets.UTF_8)
            val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)
            val output = socket.getOutputStream()
            output.write(0x81)
            when {
                payload.size < 126 -> output.write(0x80 or payload.size)
                payload.size <= 0xffff -> {
                    output.write(0x80 or 126)
                    output.write(payload.size ushr 8)
                    output.write(payload.size)
                }
                else -> throw IllegalArgumentException("Synthetic websocket test payload is too large")
            }
            output.write(mask)
            payload.indices.forEach { index ->
                output.write(payload[index].toInt() xor mask[index % mask.size].toInt())
            }
            output.flush()
        }

        fun readServerText(): String {
            val first = input.read().takeIf { it >= 0 } ?: throw EOFException("WebSocket closed before action")
            val second = input.read().takeIf { it >= 0 } ?: throw EOFException("WebSocket action ended early")
            assertEquals(0x81, first and 0xff)
            assertEquals(0, second and 0x80)
            var length = second and 0x7f
            if (length == 126) length = (requiredByte() shl 8) or requiredByte()
            if (length == 127) throw IOException("Synthetic test action exceeded frame limit")
            val payload = ByteArray(length)
            var offset = 0
            while (offset < payload.size) {
                val count = input.read(payload, offset, payload.size - offset)
                if (count < 0) throw EOFException("WebSocket action ended early")
                offset += count
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun requiredByte(): Int = input.read().takeIf { it >= 0 }
            ?: throw EOFException("WebSocket action ended early")

        override fun close() {
            socket.close()
        }

        companion object {
            fun connect(port: Int): TestWebSocketClient {
                val socket = Socket(LOOPBACK_HOST, port).apply { soTimeout = SOCKET_TIMEOUT_MILLIS }
                val input = java.io.BufferedInputStream(socket.getInputStream())
                val request = "GET /ws HTTP/1.1\r\n" +
                    "Host: $LOOPBACK_HOST:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                    "Authorization: Bearer ${"a".repeat(32)}\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val response = ByteArrayOutputStream()
                while (!response.toString(Charsets.US_ASCII.name()).endsWith("\r\n\r\n")) {
                    val next = input.read()
                    if (next < 0) throw EOFException("WebSocket handshake ended early")
                    response.write(next)
                    if (response.size() > MAX_HANDSHAKE_BYTES) throw IOException("WebSocket handshake too large")
                }
                assertTrue(response.toString(Charsets.US_ASCII.name()).startsWith("HTTP/1.1 101"))
                return TestWebSocketClient(socket, input)
            }
        }
    }

    private companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val TEST_ACCOUNT_ID = "1000"
        const val TEST_TIMEOUT_MILLIS = 45_000L
        const val QR_POLL_TIMEOUT_MILLIS = 30_000L
        const val LOGOUT_TEST_TIMEOUT_MILLIS = 10_000L
        const val STABLE_CONNECTION_OBSERVATION_MILLIS = 2_250L
        const val SHORT_TEST_HEARTBEAT_INTERVAL_MILLIS = 300L
        const val SOCKET_TIMEOUT_MILLIS = 10_000
        const val MAX_HANDSHAKE_BYTES = 16 * 1024
        const val HEALTHY_HEARTBEAT =
            """{"self_id":1000,"post_type":"meta_event","meta_event_type":"heartbeat","status":{"online":true,"good":true},"interval":30000}"""
        const val OFFLINE_HEARTBEAT =
            """{"self_id":1000,"post_type":"meta_event","meta_event_type":"heartbeat","status":{"online":false,"good":false},"interval":30000}"""
        const val LOGGED_IN_STATUS =
            """{"code":0,"data":{"isLogin":true,"coreReady":true,"uin":"$TEST_ACCOUNT_ID"}}"""
    }
}
