package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.ArtifactTransferProgress
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResumableArtifactTransferTest {
    @Test
    fun lowSpeedGithubResumesOnGiteeWithExactRangeAndSignedDigest() = runBlocking {
        val bytes = artifactBytes(80 * 1024)
        val policy = ArtifactTransferLowSpeedPolicy(
            warmupMillis = 150,
            windowMillis = 450,
            minimumAverageBytesPerSecond = 30L * 1024L,
        )
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { github ->
                LocalHttpServer().use { gitee ->
                    github.respond(
                        "/artifact",
                        HttpResponse(200, bytes, chunkBytes = 768, delayBetweenChunksMs = 120),
                    )
                    gitee.handle("/artifact") { request ->
                        val rangeStart = request.headers["range"]
                            ?.removePrefix("bytes=")
                            ?.removeSuffix("-")
                            ?.toInt()
                            ?: error("Gitee resume request did not include Range")
                        HttpResponse(
                            status = 206,
                            body = bytes.copyOfRange(rangeStart, bytes.size),
                            headers = mapOf("Content-Range" to "bytes $rangeStart-${bytes.lastIndex}/${bytes.size}"),
                        )
                    }

                    val output = transferWithSources(
                        context = context,
                        bytes = bytes,
                        sources = listOf(
                            source(github, "/artifact"),
                            source(gitee, "/artifact"),
                        ),
                        lowSpeedPolicy = policy,
                    )
                    try {
                        assertArrayEquals(bytes, output.readBytes())
                        assertEquals(1, github.requestCount("/artifact"))
                        assertEquals(1, gitee.requestCount("/artifact"))
                        val range = gitee.requests("/artifact").single().headers["range"]
                        assertNotNull(range)
                        val rangeStart = range!!.removePrefix("bytes=").removeSuffix("-").toInt()
                        assertTrue(rangeStart in 1 until bytes.size)
                        assertTrue(partFiles(context).isEmpty())
                    } finally {
                        output.delete()
                    }
                    assertTrue(outputFiles(context).isEmpty())
                }
            }
        }
    }

    @Test
    fun slowFinalGiteeCompletesOnceWithLowSpeedPolicyEnabled() = runBlocking {
        val bytes = artifactBytes(16 * 1024, salt = 17)
        val policy = ArtifactTransferLowSpeedPolicy(
            warmupMillis = 150,
            windowMillis = 450,
            minimumAverageBytesPerSecond = 30L * 1024L,
        )
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { github ->
                LocalHttpServer().use { gitee ->
                    github.respond("/artifact", HttpResponse(503, byteArrayOf()))
                    gitee.respond(
                        "/artifact",
                        HttpResponse(200, bytes, chunkBytes = 512, delayBetweenChunksMs = 80),
                    )

                    val output = transferWithSources(
                        context = context,
                        bytes = bytes,
                        sources = listOf(
                            source(github, "/artifact"),
                            source(gitee, "/artifact"),
                        ),
                        lowSpeedPolicy = policy,
                    )
                    try {
                        assertArrayEquals(bytes, output.readBytes())
                        assertEquals(1, github.requestCount("/artifact"))
                        assertEquals(1, gitee.requestCount("/artifact"))
                        assertFalse(gitee.requests("/artifact").single().headers.containsKey("range"))
                        assertTrue(partFiles(context).isEmpty())
                    } finally {
                        output.delete()
                    }
                    assertTrue(outputFiles(context).isEmpty())
                }
            }
        }
    }

    @Test
    fun silentGithubBodyTimesOutToGiteeWithoutReenteringGithub() = runBlocking {
        val bytes = artifactBytes(12 * 1024, salt = 23)
        val policy = ArtifactTransferLowSpeedPolicy(
            warmupMillis = 100,
            windowMillis = 150,
            minimumAverageBytesPerSecond = 30L * 1024L,
        )
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { github ->
                LocalHttpServer().use { gitee ->
                    github.respond("/artifact", HttpResponse(200, bytes, initialDelayMs = 800))
                    gitee.respond("/artifact", HttpResponse(200, bytes))

                    val output = transferWithSources(
                        context = context,
                        bytes = bytes,
                        sources = listOf(
                            source(github, "/artifact"),
                            source(gitee, "/artifact"),
                        ),
                        lowSpeedPolicy = policy,
                    )
                    try {
                        assertArrayEquals(bytes, output.readBytes())
                        assertEquals(1, github.requestCount("/artifact"))
                        assertEquals(1, gitee.requestCount("/artifact"))
                        assertFalse(gitee.requests("/artifact").single().headers.containsKey("range"))
                        assertTrue(partFiles(context).isEmpty())
                    } finally {
                        output.delete()
                    }
                }
            }
        }
    }

    @Test
    fun interruptedTransferResumesWithExact206AndReportsResumedBytes() = runBlocking {
        val bytes = artifactBytes(192 * 1024)
        val partialLength = 64 * 1024
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes, bodyBytesToSend = partialLength))
                val firstFailure = runCatching { transfer(context, server, bytes) }.exceptionOrNull()
                assertNotNull(firstFailure)
                val partial = partFiles(context).single()
                assertEquals(partialLength.toLong(), partial.length())

                server.handle("/artifact") { request ->
                    val rangeStart = request.headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                        ?: error("Resume request did not include Range")
                    HttpResponse(
                        status = 206,
                        body = bytes.copyOfRange(rangeStart, bytes.size),
                        headers = mapOf("Content-Range" to "bytes $rangeStart-${bytes.lastIndex}/${bytes.size}"),
                    )
                }
                val progress = mutableListOf<ArtifactTransferProgress>()
                val output = transfer(context, server, bytes, onProgress = { progress.add(it) })
                try {
                    assertArrayEquals(bytes, output.readBytes())
                    assertEquals("bytes=$partialLength-", server.requests("/artifact").last().headers["range"])
                    assertTrue(progress.any {
                        it.phase == ArtifactTransferPhase.Downloading &&
                            it.downloadedBytes == partialLength.toLong() && it.resumed
                    })
                    assertTrue(progress.any {
                        it.phase == ArtifactTransferPhase.Downloading &&
                            it.downloadedBytes == bytes.size.toLong() && it.resumed
                    })
                    assertEquals(ArtifactTransferPhase.Verifying, progress.last().phase)
                    assertTrue(progress.last().resumed)
                    assertFalse(partial.exists())
                } finally {
                    output.delete()
                }
            }
        }
    }

    @Test
    fun ignoredRangeWith200ResetsThePartAndProgress() = runBlocking {
        val bytes = artifactBytes(160 * 1024)
        val partialLength = 32 * 1024
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes, bodyBytesToSend = partialLength))
                assertNotNull(runCatching { transfer(context, server, bytes) }.exceptionOrNull())
                val partial = partFiles(context).single()
                assertEquals(partialLength.toLong(), partial.length())

                server.respond("/artifact", HttpResponse(200, bytes))
                val progress = mutableListOf<ArtifactTransferProgress>()
                val output = transfer(context, server, bytes, onProgress = { progress.add(it) })
                try {
                    assertArrayEquals(bytes, output.readBytes())
                    assertEquals("bytes=$partialLength-", server.requests("/artifact").last().headers["range"])
                    assertTrue(progress.any {
                        it.phase == ArtifactTransferPhase.Downloading && it.downloadedBytes == 0L && !it.resumed
                    })
                    assertEquals(false, progress.last().resumed)
                    assertEquals(ArtifactTransferPhase.Verifying, progress.last().phase)
                } finally {
                    output.delete()
                }
            }
        }
    }

    @Test
    fun rejected416DiscardsOffsetAndRetriesFullRequestOnlyOnce() = runBlocking {
        val bytes = artifactBytes(144 * 1024)
        val partialLength = 48 * 1024
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes, bodyBytesToSend = partialLength))
                assertNotNull(runCatching { transfer(context, server, bytes) }.exceptionOrNull())
                val partial = partFiles(context).single()

                server.handle("/artifact") { request ->
                    if (request.headers["range"] != null) {
                        HttpResponse(416, byteArrayOf(), headers = mapOf("Content-Range" to "bytes */$partialLength"))
                    } else {
                        HttpResponse(200, bytes)
                    }
                }
                val output = transfer(context, server, bytes)
                try {
                    assertArrayEquals(bytes, output.readBytes())
                    val retryRequests = server.requests("/artifact").drop(1)
                    assertEquals(2, retryRequests.size)
                    assertEquals("bytes=$partialLength-", retryRequests[0].headers["range"])
                    assertFalse(retryRequests[1].headers.containsKey("range"))
                    assertFalse(partial.exists())
                } finally {
                    output.delete()
                }
            }
        }
    }

    @Test
    fun oversized416DeletesCorruptPartWithoutRetry() = runBlocking {
        val bytes = artifactBytes(128 * 1024)
        val partialLength = 48 * 1024
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes, bodyBytesToSend = partialLength))
                assertNotNull(runCatching { transfer(context, server, bytes) }.exceptionOrNull())
                val partial = partFiles(context).single()
                server.respond(
                    "/artifact",
                    HttpResponse(416, byteArrayOf(), headers = mapOf("Content-Range" to "bytes */${bytes.size + 1}")),
                )

                val failure = runCatching { transfer(context, server, bytes) }.exceptionOrNull()
                assertTrue(failure is ArtifactIntegrityFailure)
                assertEquals(2, server.requestCount("/artifact"))
                assertFalse(partial.exists())
                assertTrue(partFiles(context).isEmpty())
            }
        }
    }

    @Test
    fun signedDigestFailureDeletesCompletedPart() = runBlocking {
        val bytes = artifactBytes(80 * 1024)
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes))
                val failure = runCatching {
                    transfer(context, server, bytes, signedSha256 = "0".repeat(64))
                }.exceptionOrNull()

                assertTrue(failure is ArtifactIntegrityFailure)
                assertTrue(partFiles(context).isEmpty())
                assertTrue(outputFiles(context).isEmpty())
            }
        }
    }

    @Test
    fun cancellationKeepsPartialForResume() = runBlocking {
        val bytes = artifactBytes(512 * 1024)
        val partialLength = 64 * 1024L
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes))
                server.respond("/mirror", HttpResponse(503, byteArrayOf()))
                val policy = ArtifactTransferLowSpeedPolicy(
                    warmupMillis = 150,
                    windowMillis = 450,
                    minimumAverageBytesPerSecond = 30L * 1024L,
                )
                lateinit var transferJob: Job
                transferJob = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    transfer(
                        context,
                        server,
                        bytes,
                        sourcePaths = listOf("/artifact", "/mirror"),
                        lowSpeedPolicy = policy,
                        onProgress = { progress ->
                            if (progress.phase == ArtifactTransferPhase.Downloading && progress.downloadedBytes >= partialLength) {
                                transferJob.cancel()
                            }
                        },
                    )
                }
                transferJob.start()
                transferJob.join()

                assertTrue(transferJob.isCancelled)
                val partial = partFiles(context).single()
                assertTrue(partial.length() >= partialLength)
                assertTrue(partial.length() < bytes.size)
                assertEquals(0, server.requestCount("/mirror"))
            }
        }
    }

    @Test
    fun completeCancelledPartIsHashedBeforeAnotherNetworkRequest() = runBlocking {
        val bytes = artifactBytes(128 * 1024)
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes))
                lateinit var transferJob: Job
                transferJob = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    transfer(
                        context,
                        server,
                        bytes,
                        onProgress = { progress ->
                            if (progress.phase == ArtifactTransferPhase.Downloading &&
                                progress.downloadedBytes == bytes.size.toLong()
                            ) {
                                transferJob.cancel()
                            }
                        },
                    )
                }
                transferJob.start()
                transferJob.join()
                assertTrue(transferJob.isCancelled)
                assertEquals(bytes.size.toLong(), partFiles(context).single().length())

                val progress = mutableListOf<ArtifactTransferProgress>()
                val output = transfer(context, server, bytes, onProgress = { progress.add(it) })
                try {
                    assertArrayEquals(bytes, output.readBytes())
                    assertEquals(1, server.requestCount("/artifact"))
                    assertTrue(progress.any { it.phase == ArtifactTransferPhase.Verifying && it.resumed })
                    assertTrue(partFiles(context).isEmpty())
                } finally {
                    output.delete()
                }
            }
        }
    }

    @Test
    fun newerVersionPrunesOnlyInactivePartsForSameArtifactFamily() = runBlocking {
        val oldBytes = artifactBytes(96 * 1024)
        val newBytes = artifactBytes(96 * 1024, salt = 7)
        val otherBytes = artifactBytes(96 * 1024, salt = 11)
        TestStorageContext(targetContext()).use { context ->
            LocalHttpServer().use { server ->
                server.respond("/old", HttpResponse(200, oldBytes, bodyBytesToSend = 24 * 1024))
                server.respond("/other", HttpResponse(200, otherBytes, bodyBytesToSend = 24 * 1024))
                assertNotNull(runCatching {
                    transfer(context, server, oldBytes, path = "/old", signedVersion = "1.0.0")
                }.exceptionOrNull())
                assertNotNull(runCatching {
                    transfer(
                        context,
                        server,
                        otherBytes,
                        path = "/other",
                        familyId = "another-publisher:another-plugin",
                        signedVersion = "9.0.0",
                    )
                }.exceptionOrNull())
                val oldFamilyPart = partFiles(context).single { it.name.contains("1.0.0") }
                val otherFamilyPart = partFiles(context).single { it != oldFamilyPart }

                server.respond("/new", HttpResponse(200, newBytes))
                val output = transfer(context, server, newBytes, path = "/new", signedVersion = "2.0.0")
                output.delete()

                assertFalse(oldFamilyPart.exists())
                assertTrue(otherFamilyPart.exists())
                assertEquals(listOf(otherFamilyPart), partFiles(context))
            }
        }
    }

    @Test
    fun cacheOwnerInspectsOnlyInactivePartsAndProtectsLiveTransferAndHandoff() = runBlocking {
        val bytes = artifactBytes(256 * 1024)
        TestStorageContext(targetContext()).use { context ->
            val coordinator = CacheCleanupCoordinator()
            ResumableArtifactTransfer.registerCacheOwner(context, coordinator)
            val transferDirectory = File(context.cacheDir, "resumable-artifacts")

            assertEquals(CacheOwnerUsage(0, 0, 0, 0), coordinator.inspectAll().single().usage)
            assertFalse(transferDirectory.exists())
            assertTrue(transferDirectory.mkdirs())

            val inactivePart = File(transferDirectory, "inactive.part").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7))
            }
            val inactivePartBytes = inactivePart.length()
            val unrelatedFile = File(transferDirectory, "notes.bin").apply { writeText("not a transfer part") }
            val nonRegularPart = File(transferDirectory, "directory.part").apply { assertTrue(mkdir()) }
            val partReachedPause = CompletableDeferred<Unit>()
            val releaseTransfer = CountDownLatch(1)

            LocalHttpServer().use { server ->
                server.respond("/artifact", HttpResponse(200, bytes, chunkBytes = 64 * 1024))
                var callbackPaused = false
                val transferJob = async(Dispatchers.IO) {
                    transfer(
                        context = context,
                        server = server,
                        bytes = bytes,
                        onProgress = { progress ->
                            if (!callbackPaused && progress.downloadedBytes >= 64 * 1024L) {
                                callbackPaused = true
                                partReachedPause.complete(Unit)
                                releaseTransfer.await(10, TimeUnit.SECONDS)
                            }
                        },
                    )
                }
                var output: File? = null
                try {
                    withTimeout(10_000) { partReachedPause.await() }
                    val activePart = partFiles(context).single {
                        it != inactivePart && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
                    }
                    val outsideFile = File(context.cacheDir, "outside-part-target.bin").apply {
                        writeText("outside target remains unchanged")
                    }
                    val linkedPart = File(transferDirectory, "linked.part")
                    val hasSymlink = runCatching {
                        Files.createSymbolicLink(linkedPart.toPath(), outsideFile.toPath())
                    }.isSuccess
                    val filesBeforeInspection = snapshotPartDirectory(transferDirectory)

                    val inspection = coordinator.inspectAll().single()

                    assertFalse(inspection.failed)
                    assertEquals(
                        CacheOwnerUsage(
                            reclaimableItems = 1,
                            reclaimableBytes = inactivePartBytes,
                            protectedItems = 1,
                            protectedBytes = activePart.length(),
                        ),
                        inspection.usage,
                    )
                    assertEquals(filesBeforeInspection, snapshotPartDirectory(transferDirectory))

                    val cleanup = coordinator.cleanAll().single()

                    assertFalse(cleanup.failed)
                    assertEquals(1, cleanup.result?.removedItems)
                    assertEquals(inactivePartBytes, cleanup.result?.reclaimedBytes)
                    assertEquals(1, cleanup.result?.protectedItems)
                    assertFalse(inactivePart.exists())
                    assertTrue(activePart.isFile)
                    assertTrue(unrelatedFile.isFile)
                    assertTrue(nonRegularPart.isDirectory)
                    if (hasSymlink) {
                        assertTrue(Files.isSymbolicLink(linkedPart.toPath()))
                        assertEquals("outside target remains unchanged", outsideFile.readText())
                    }
                    assertEquals(
                        CacheOwnerUsage(0, 0, 1, activePart.length()),
                        coordinator.inspectAll().single().usage,
                    )

                    releaseTransfer.countDown()
                    val handedOffArtifact = transferJob.await()
                    output = handedOffArtifact

                    assertTrue(handedOffArtifact.isFile)
                    assertEquals(CacheOwnerUsage(0, 0, 0, 0), coordinator.inspectAll().single().usage)
                    assertEquals(0, coordinator.cleanAll().single().result?.removedItems)
                    assertTrue("handed-off artifact is outside the partial cache owner", handedOffArtifact.isFile)
                } finally {
                    releaseTransfer.countDown()
                    transferJob.cancelAndJoin()
                    output?.delete()
                }
            }
        }
    }

    private suspend fun transfer(
        context: Context,
        server: LocalHttpServer,
        bytes: ByteArray,
        path: String = "/artifact",
        kind: ArtifactTransferKind = ArtifactTransferKind.PLUGIN_PACKAGE,
        familyId: String = "test-publisher:test-plugin",
        signedVersion: String = "1.0.0",
        signedSha256: String = sha256(bytes),
        onProgress: (ArtifactTransferProgress) -> Unit = {},
        sourcePaths: List<String> = listOf(path),
        lowSpeedPolicy: ArtifactTransferLowSpeedPolicy = ArtifactTransferLowSpeedPolicy.DEFAULT,
    ): File {
        return transferWithSources(
            context = context,
            bytes = bytes,
            sources = sourcePaths.map { source(server, it) },
            kind = kind,
            familyId = familyId,
            signedVersion = signedVersion,
            signedSha256 = signedSha256,
            onProgress = onProgress,
            lowSpeedPolicy = lowSpeedPolicy,
        )
    }

    private suspend fun transferWithSources(
        context: Context,
        bytes: ByteArray,
        sources: List<ArtifactTransferSource>,
        kind: ArtifactTransferKind = ArtifactTransferKind.PLUGIN_PACKAGE,
        familyId: String = "test-publisher:test-plugin",
        signedVersion: String = "1.0.0",
        signedSha256: String = sha256(bytes),
        onProgress: (ArtifactTransferProgress) -> Unit = {},
        lowSpeedPolicy: ArtifactTransferLowSpeedPolicy = ArtifactTransferLowSpeedPolicy.DEFAULT,
    ): File = ResumableArtifactTransfer.download(
        context = context,
        kind = kind,
        familyId = familyId,
        signedVersion = signedVersion,
        signedSha256 = signedSha256,
        expectedSize = bytes.size.toLong(),
        maxBytes = bytes.size.toLong(),
        sources = sources,
        destinationDirectoryName = "transfer-tests",
        destinationPrefix = "artifact-",
        destinationSuffix = ".bin",
        onProgress = onProgress,
        lowSpeedPolicy = lowSpeedPolicy,
    )

    private fun source(server: LocalHttpServer, path: String): ArtifactTransferSource {
        val prefix = "http://localhost:${server.port}/"
        return ArtifactTransferSource("$prefix${path.removePrefix("/")}") { candidate -> candidate.startsWith(prefix) }
    }

    private fun partFiles(context: Context): List<File> =
        File(context.cacheDir, "resumable-artifacts").listFiles().orEmpty().filter { it.name.endsWith(".part") }

    private fun outputFiles(context: Context): List<File> =
        File(context.cacheDir, "transfer-tests").listFiles().orEmpty().toList()

    private fun snapshotPartDirectory(directory: File): Map<String, PartFileSnapshot> {
        val root = directory.toPath()
        val snapshot = linkedMapOf<String, PartFileSnapshot>()
        Files.walk(root).use { paths ->
            val iterator = paths.iterator()
            while (iterator.hasNext()) {
                val path = iterator.next()
                val attributes = Files.readAttributes(
                    path,
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
                snapshot[root.relativize(path).toString()] = PartFileSnapshot(
                    isDirectory = attributes.isDirectory,
                    sizeBytes = attributes.size(),
                    modifiedMillis = attributes.lastModifiedTime().toMillis(),
                    content = if (attributes.isRegularFile) Files.readAllBytes(path).toList() else null,
                )
            }
        }
        return snapshot
    }

    private data class PartFileSnapshot(
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val modifiedMillis: Long,
        val content: List<Byte>?,
    )

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun artifactBytes(size: Int, salt: Int = 0): ByteArray =
        ByteArray(size) { index -> ((index * 31 + salt) % 251).toByte() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte -> "%02x".format(byte) }

    private data class HttpRequest(val path: String, val headers: Map<String, String>)

    private data class HttpResponse(
        val status: Int,
        val body: ByteArray,
        val headers: Map<String, String> = emptyMap(),
        val bodyBytesToSend: Int = body.size,
        val chunkBytes: Int = 8 * 1024,
        val delayBetweenChunksMs: Long = 0,
        val initialDelayMs: Long = 0,
    )

    private class LocalHttpServer : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "resumable-artifact-http-fixture").apply { isDaemon = true }
        }
        private val handlers = ConcurrentHashMap<String, (HttpRequest) -> HttpResponse>()
        private val seenRequests = ConcurrentHashMap<String, CopyOnWriteArrayList<HttpRequest>>()
        @Volatile private var closed = false
        val port: Int = server.localPort

        init {
            executor.execute {
                while (!closed) {
                    try {
                        server.accept().use(::respond)
                    } catch (_: Exception) {
                        if (!closed) continue
                    }
                }
            }
        }

        fun respond(path: String, response: HttpResponse) {
            handlers[path] = { response }
        }

        fun handle(path: String, handler: (HttpRequest) -> HttpResponse) {
            handlers[path] = handler
        }

        fun requests(path: String): List<HttpRequest> = seenRequests[path]?.toList().orEmpty()

        fun requestCount(path: String): Int = seenRequests[path]?.size ?: 0

        private fun respond(socket: Socket) {
            socket.soTimeout = 5_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator > 0) headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
            }
            val request = HttpRequest(path, headers)
            seenRequests.computeIfAbsent(path) { CopyOnWriteArrayList() }.add(request)
            val response = handlers[path]?.invoke(request) ?: HttpResponse(404, byteArrayOf())
            val reason = when (response.status) {
                200 -> "OK"
                206 -> "Partial Content"
                416 -> "Range Not Satisfiable"
                else -> "Not Found"
            }
            val output = BufferedOutputStream(socket.getOutputStream())
            output.write("HTTP/1.1 ${response.status} $reason\r\n".toByteArray(UTF_8))
            output.write("Content-Length: ${response.body.size}\r\n".toByteArray(UTF_8))
            output.write("Content-Type: application/octet-stream\r\n".toByteArray(UTF_8))
            response.headers.forEach { (name, value) -> output.write("$name: $value\r\n".toByteArray(UTF_8)) }
            output.write("Connection: close\r\n\r\n".toByteArray(UTF_8))
            output.flush()
            if (response.initialDelayMs > 0) Thread.sleep(response.initialDelayMs)
            var sent = 0
            val limit = response.bodyBytesToSend.coerceIn(0, response.body.size)
            while (sent < limit) {
                val next = minOf(limit, sent + response.chunkBytes.coerceAtLeast(1))
                output.write(response.body, sent, next - sent)
                output.flush()
                sent = next
                if (response.delayBetweenChunksMs > 0 && sent < limit) Thread.sleep(response.delayBetweenChunksMs)
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val output = ByteArrayOutputStream()
            while (true) {
                val value = input.read()
                if (value < 0) return if (output.size() == 0) null else output.toString(UTF_8.name())
                if (value == '\n'.code) break
                if (value != '\r'.code) output.write(value)
                if (output.size() > 8_192) return null
            }
            return output.toString(UTF_8.name())
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
            executor.shutdownNow()
        }
    }

    private class TestStorageContext(base: Context) : ContextWrapper(base), Closeable {
        private val root = File(base.cacheDir, "resumable-artifact-test-${UUID.randomUUID()}").apply {
            check(mkdirs() || isDirectory)
        }
        private val cache = File(root, "cache").apply { check(mkdirs() || isDirectory) }

        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cache

        override fun close() {
            check(root.deleteRecursively())
        }
    }
}
