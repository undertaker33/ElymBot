package com.elymbot.android.runtime.container

import android.content.Context
import android.os.Build
import android.os.Process as AndroidProcess
import android.system.Os
import com.elymbot.android.diagnostics.BoundedRedactedContainerLogStore
import com.elymbot.android.diagnostics.ContainerRuntimeLogStores
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStore
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStores
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.lang.Process as JavaProcess
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Starts a fixed guest shell through the native proot packaged with the App. */
internal class ProotGuestLauncher(context: Context) {
    private val appContext = context.applicationContext
    private val containerLogStore = ContainerRuntimeLogStores.forCacheDirectory(appContext.cacheDir)
    private val eventLogStore = RuntimeDiagnosticLogStores.forCacheDirectory(appContext.cacheDir)

    @Throws(IOException::class)
    fun launch(
        pluginPrivateDirectory: File,
        guestRootfsDirectory: File,
        guestEntry: String,
    ): ProotGuestProcess {
        check(AndroidProcess.is64Bit() && Build.SUPPORTED_ABIS.firstOrNull() == ARM64_ABI)

        val pluginDirectory = requireAppPrivateDirectory(pluginPrivateDirectory)
        val rootfsDirectory = requireDirectoryWithin(pluginDirectory, guestRootfsDirectory)
        val guestEntryPath = requireGuestEntry(rootfsDirectory, guestEntry)

        // Read this for each launch because Android can move native libraries on update.
        val nativeLibraryDirectory = File(appContext.applicationInfo.nativeLibraryDir).canonicalFile
        val proot = requireFile(nativeLibraryDirectory, PROOT_BINARY, executable = true)
        val loader = requireFile(nativeLibraryDirectory, PROOT_LOADER, executable = true)
        val talloc = requireFile(nativeLibraryDirectory, TALLOC_BINARY, executable = false)

        val temporaryLease = ProotTemporaryDirectoryLease.create(appContext.cacheDir)
        val temporaryDirectory = temporaryLease.directory
        var guestProcess: JavaProcess? = null
        try {
            val librarySearchDirectory = File(temporaryDirectory, "lib")
            if (!librarySearchDirectory.mkdirs() && !librarySearchDirectory.isDirectory) {
                throw IOException()
            }
            // Keep the lease marker in the parent, outside the path exposed as guest /dev/shm.
            val guestTemporaryDirectory = File(temporaryDirectory, "guest")
            if (!guestTemporaryDirectory.mkdirs() && !guestTemporaryDirectory.isDirectory) {
                throw IOException()
            }
            val tallocLink = File(librarySearchDirectory, TALLOC_SONAME)
            Os.symlink(talloc.absolutePath, tallocLink.absolutePath)

            val guestTempPath = guestTemporaryDirectory.absolutePath
            val command = listOf(
                proot.absolutePath,
                "--kill-on-exit",
                "-0",
                "-r",
                rootfsDirectory.absolutePath,
                "--link2symlink",
                "-b",
                "/dev",
                "-b",
                "/proc",
                "-b",
                "/sys",
                "-b",
                "/system",
                "-b",
                "/apex",
                "-b",
                "$guestTempPath:$guestTempPath",
                "-b",
                "$guestTempPath:/dev/shm",
                "-w",
                "/",
                "/usr/bin/env",
                "-i",
                "HOME=/root",
                "TMPDIR=$guestTempPath",
                "TERM=xterm-256color",
                "LANG=en_US.UTF-8",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "/bin/bash",
                guestEntryPath,
            )
            val processBuilder = ProcessBuilder(command)
            processBuilder.environment().clear()
            processBuilder.environment()["LD_LIBRARY_PATH"] =
                "${librarySearchDirectory.absolutePath}:${nativeLibraryDirectory.absolutePath}"
            processBuilder.environment()["PROOT_LOADER"] = loader.absolutePath
            processBuilder.environment()["PROOT_TMP_DIR"] = guestTempPath
            processBuilder.environment()["TMPDIR"] = guestTempPath
            // Guest stdout can carry protocol data; only bounded, redacted stderr is diagnostic input.
            processBuilder.redirectOutput(File(DISCARD_OUTPUT))

            val launchedProcess = processBuilder.start()
            guestProcess = launchedProcess
            return ProotGuestProcess(
                process = launchedProcess,
                temporaryLease = temporaryLease,
                logStore = containerLogStore,
                eventLogStore = eventLogStore,
            )
        } catch (failure: Throwable) {
            recordStartFailure()
            cleanupFailedLaunch(guestProcess, temporaryLease, temporaryDirectory)
            throw failure
        }
    }

    private fun recordStartFailure() {
        runCatching {
            eventLogStore.record(
                DiagnosticSeverity.ERROR,
                DiagnosticComponent.CONTAINER,
                DiagnosticEventCode.GUEST_START_FAILED,
            )
        }
    }

    private fun cleanupFailedLaunch(
        process: JavaProcess?,
        temporaryLease: ProotTemporaryDirectoryLease,
        temporaryDirectory: File,
    ) {
        if (process == null) {
            temporaryLease.close()
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(temporaryDirectory, appContext.cacheDir)
            return
        }

        runCatching { process.destroyForcibly() }
        runCatching { process.errorStream.close() }
        val stopped = runCatching { process.waitFor(FAILED_LAUNCH_STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            .getOrDefault(!process.isAlive)
        if (stopped || !process.isAlive) {
            temporaryLease.close()
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(temporaryDirectory, appContext.cacheDir)
            return
        }

        Thread({
            try {
                process.waitFor()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                if (!process.isAlive) {
                    temporaryLease.close()
                    ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(temporaryDirectory, appContext.cacheDir)
                }
            }
        }, FAILED_LAUNCH_REAPER_THREAD).apply {
            isDaemon = true
            start()
        }
    }

    private fun requireAppPrivateDirectory(directory: File): File {
        val canonicalDirectory = directory.canonicalFile
        val appFilesPath = appContext.filesDir.canonicalFile.toPath()
        require(canonicalDirectory.isDirectory)
        require(canonicalDirectory.toPath() != appFilesPath)
        require(canonicalDirectory.toPath().startsWith(appFilesPath))
        return canonicalDirectory
    }

    private fun requireDirectoryWithin(parent: File, directory: File): File {
        val canonicalDirectory = directory.canonicalFile
        require(canonicalDirectory.isDirectory)
        require(canonicalDirectory.toPath().startsWith(parent.canonicalFile.toPath()))
        return canonicalDirectory
    }

    private fun requireGuestEntry(rootfsDirectory: File, guestEntry: String): String {
        require(guestEntry.startsWith('/'))
        val segments = guestEntry.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty() && segments.none { it == "." || it == ".." })

        val entryFile = File(rootfsDirectory, segments.joinToString(File.separator)).canonicalFile
        require(entryFile.isFile)
        require(entryFile.toPath().startsWith(rootfsDirectory.canonicalFile.toPath()))
        return "/${segments.joinToString("/")}"
    }

    private fun requireFile(directory: File, name: String, executable: Boolean): File {
        val file = File(directory, name)
        if (!file.isFile || !file.canRead() || (executable && !file.canExecute())) {
            throw IOException()
        }
        return file
    }

    private companion object {
        const val ARM64_ABI = "arm64-v8a"
        const val DISCARD_OUTPUT = "/dev/null"
        const val PROOT_BINARY = "libproot.so"
        const val PROOT_LOADER = "libloader.so"
        const val TALLOC_BINARY = "liblibtalloc.so.2.so"
        const val TALLOC_SONAME = "libtalloc.so.2"
        const val FAILED_LAUNCH_STOP_TIMEOUT_SECONDS = 2L
        const val FAILED_LAUNCH_REAPER_THREAD = "elymbot-proot-reaper"
    }
}

/** Owns the proot process and its temporary native-library search directory. */
internal class ProotGuestProcess internal constructor(
    private val process: JavaProcess,
    private val temporaryLease: ProotTemporaryDirectoryLease,
    private val logStore: BoundedRedactedContainerLogStore,
    private val eventLogStore: RuntimeDiagnosticLogStore,
) : Closeable {
    private val temporaryDirectory = temporaryLease.directory
    private val logProducerLease = logStore.acquireProducer()
    private val cleanupLock = Any()
    private val exitEventRecorded = AtomicBoolean(false)

    init {
        Thread(::collectOutput, OUTPUT_THREAD_NAME).apply {
            isDaemon = true
            start()
        }
    }

    val isAlive: Boolean
        get() = process.isAlive.also { alive -> if (!alive) cleanupAfterExit() }

    fun awaitExit(timeoutMillis: Long): Int? {
        require(timeoutMillis >= 0)
        return if (process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
            cleanupAfterExit()
            process.exitValue()
        } else {
            null
        }
    }

    fun stop(): Boolean {
        if (!process.isAlive) {
            cleanupAfterExit()
            return true
        }

        process.destroy()
        if (process.waitFor(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            cleanupAfterExit()
            return true
        }

        process.destroyForcibly()
        val stopped = process.waitFor(FORCE_STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (stopped) cleanupAfterExit()
        return stopped
    }

    override fun close() {
        stop()
    }

    private fun collectOutput() {
        try {
            BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = readBoundedLine(reader) ?: break
                    logStore.appendLine(line)
                }
            }
        } catch (_: IOException) {
            // Guest diagnostics are best effort and cannot control process lifetime.
        } finally {
            try {
                process.waitFor()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (!process.isAlive) cleanupAfterExit()
        }
    }

    private fun cleanupAfterExit() = synchronized(cleanupLock) {
        if (process.isAlive) return@synchronized
        if (exitEventRecorded.compareAndSet(false, true)) {
            runCatching {
                eventLogStore.record(
                    DiagnosticSeverity.INFO,
                    DiagnosticComponent.CONTAINER,
                    DiagnosticEventCode.GUEST_EXITED,
                )
            }
        }
        logProducerLease.close()
        temporaryLease.close()
        if (temporaryDirectory.exists()) {
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(temporaryDirectory, temporaryLease.cacheRoot)
        }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val line = StringBuilder(MAX_CAPTURED_LINE_CHARACTERS)
        var sawCharacter = false
        while (true) {
            val next = reader.read()
            if (next < 0) return line.toString().takeIf { sawCharacter }
            sawCharacter = true
            if (next == '\n'.code || next == '\r'.code) return line.toString()
            if (line.length < MAX_CAPTURED_LINE_CHARACTERS) line.append(next.toChar())
        }
    }

    private companion object {
        const val STOP_TIMEOUT_SECONDS = 2L
        const val FORCE_STOP_TIMEOUT_SECONDS = 2L
        const val MAX_CAPTURED_LINE_CHARACTERS = 8 * 1024
        const val OUTPUT_THREAD_NAME = "elymbot-proot-output"
    }
}
