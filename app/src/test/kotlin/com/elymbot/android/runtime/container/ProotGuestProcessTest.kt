package com.elymbot.android.runtime.container

import com.elymbot.android.diagnostics.BoundedRedactedContainerLogStore
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotGuestProcessTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun actualGuestExitReleasesLeaseDeletesTempDirectoryAndRecordsRedactedOutput() {
        val cacheDirectory = temporaryFolder.newFolder("proot-cache")
        val temporaryLease = ProotTemporaryDirectoryLease.create(cacheDirectory)
        val temporaryDirectory = temporaryLease.directory
        val containerLog = BoundedRedactedContainerLogStore(File(cacheDirectory, "diagnostics/container"))
        val eventLog = RuntimeDiagnosticLogStore(File(cacheDirectory, "diagnostics/events"))
        val process = ControlledProcess()
        val guest = ProotGuestProcess(process, temporaryLease, containerLog, eventLog)

        process.writeError("api_key=guest-secret-marker\naddress: 123 Oak Street\n")
        process.exit(17)

        assertEquals(17, guest.awaitExit(2_000))
        assertFalse(temporaryDirectory.exists())
        assertTrue(eventLog.readRecent().any { it.event == DiagnosticEventCode.GUEST_EXITED })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var log = containerLog.readRecent()
        while (log.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10)
            log = containerLog.readRecent()
        }
        assertFalse(log.contains("guest-secret-marker"))
        assertFalse(log.contains("Oak Street"))
        assertTrue(log.contains("[REDACTED CREDENTIAL]"))
    }

    @Test
    fun staleCleanupSkipsAnActiveLeaseAndRemovesItAfterExit() {
        val cacheDirectory = temporaryFolder.newFolder("proot-stale-cache")
        val activeLease = ProotTemporaryDirectoryLease.create(cacheDirectory)
        val activeDirectory = activeLease.directory
        File(activeDirectory, "guest-data").writeText("guest")
        val unknownDirectory = File(cacheDirectory, "elymbot-proot-unmarked").apply { mkdirs() }
        val owner = ProotTemporaryDirectoryCacheOwner(cacheDirectory)
        val coordinator = CacheCleanupCoordinator()
        runBlocking { coordinator.registerOwner(owner) }
        val resourceLease = runBlocking { coordinator.acquireLease(owner.cleanupOwnerId, activeDirectory.name) }
        val filesBeforeInspection = cacheDirectory.listFiles().orEmpty().associate { file ->
            file.name to (file.length() to file.lastModified())
        }

        val inspection = runBlocking { coordinator.inspectAll().single() }

        assertFalse(inspection.failed)
        assertNull(inspection.usage)
        assertEquals(
            filesBeforeInspection,
            cacheDirectory.listFiles().orEmpty().associate { file -> file.name to (file.length() to file.lastModified()) },
        )

        val whileActive = runBlocking { coordinator.cleanAll().single().result }

        assertEquals(0, whileActive?.removedItems)
        assertEquals(1, whileActive?.protectedItems)
        assertTrue(activeDirectory.exists())
        assertTrue(unknownDirectory.exists())

        activeLease.close()
        runBlocking { resourceLease.release() }
        assertNull(runBlocking { coordinator.inspectAll().single().usage })
        val afterExit = runBlocking { coordinator.cleanAll().single().result }
        assertEquals(1, afterExit?.removedItems)
        assertTrue((afterExit?.reclaimedBytes ?: 0) > 0)
        assertFalse(activeDirectory.exists())
        assertTrue(unknownDirectory.exists())
    }

    @Test
    fun creationAndStaleCleanupShareProtectionAcrossTheDirectoryToLeaseWindow() {
        val cacheDirectory = temporaryFolder.newFolder("proot-create-clean-race")
        val directoryCreated = CountDownLatch(1)
        val allowLeaseAcquisition = CountDownLatch(1)
        val cleanupStarted = CountDownLatch(1)
        val cleanupFinished = CountDownLatch(1)
        val directoryRef = AtomicReference<File?>(null)
        val leaseRef = AtomicReference<ProotTemporaryDirectoryLease?>(null)
        val failureRef = AtomicReference<Throwable?>(null)

        val creator = Thread {
            try {
                ProotTemporaryDirectoryCleaner.withCacheRootLock(cacheDirectory) { cacheRoot ->
                    val directory = Files.createTempDirectory(cacheRoot.toPath(), "elymbot-proot-race-").toFile()
                    directoryRef.set(directory)
                    directoryCreated.countDown()
                    allowLeaseAcquisition.await()
                    leaseRef.set(ProotTemporaryDirectoryLease.tryAcquire(directory))
                }
            } catch (failure: Throwable) {
                failureRef.set(failure)
            }
        }
        creator.start()
        assertTrue(directoryCreated.await(2, TimeUnit.SECONDS))

        val cleaner = Thread {
            cleanupStarted.countDown()
            ProotTemporaryDirectoryCleaner.cleanStale(cacheDirectory)
            cleanupFinished.countDown()
        }
        cleaner.start()
        assertTrue(cleanupStarted.await(2, TimeUnit.SECONDS))
        assertFalse(cleanupFinished.await(100, TimeUnit.MILLISECONDS))

        allowLeaseAcquisition.countDown()
        creator.join(2_000)
        cleaner.join(2_000)

        assertFalse(creator.isAlive)
        assertFalse(cleaner.isAlive)
        assertEquals(null, failureRef.get())
        val activeLease = leaseRef.get() ?: throw AssertionError("directory lease was not acquired")
        val directory = directoryRef.get() ?: throw AssertionError("temporary directory was not created")
        assertTrue(directory.isDirectory)

        activeLease.close()
        ProotTemporaryDirectoryCleaner.cleanStale(cacheDirectory)
        assertFalse(directory.exists())
    }

    private class ControlledProcess : Process() {
        private val errorInput = PipedInputStream(8 * 1024)
        private val errorOutput = PipedOutputStream(errorInput)
        private val finished = CountDownLatch(1)
        private val ignoredOutput = ByteArrayOutputStream()
        @Volatile private var running = true
        @Volatile private var status = 0

        fun writeError(value: String) {
            errorOutput.write(value.toByteArray(Charsets.UTF_8))
            errorOutput.flush()
        }

        fun exit(exitCode: Int) {
            status = exitCode
            running = false
            runCatching { errorOutput.close() }
            finished.countDown()
        }

        override fun getOutputStream(): OutputStream = ignoredOutput

        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun getErrorStream(): InputStream = errorInput

        override fun waitFor(): Int {
            finished.await()
            return status
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = finished.await(timeout, unit)

        override fun exitValue(): Int {
            if (running) throw IllegalThreadStateException("Guest process is still running")
            return status
        }

        override fun destroy() = exit(0)

        override fun destroyForcibly(): Process {
            exit(137)
            return this
        }

        override fun isAlive(): Boolean = running
    }
}
