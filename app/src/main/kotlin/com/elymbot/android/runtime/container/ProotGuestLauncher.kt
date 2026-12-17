package com.elymbot.android.runtime.container

import android.content.Context
import android.os.Build
import android.os.Process as AndroidProcess
import android.system.Os
import android.system.OsConstants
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
import java.nio.file.Files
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
        val processIdentityFile = File(temporaryDirectory, GUEST_PROCESS_IDENTITY_FILE)
        var guestProcess: JavaProcess? = null
        var guestProcessIdentity: ProotProcessIdentity? = null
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
            val x11SocketDirectory = prepareProotX11SocketDirectory(temporaryDirectory, rootfsDirectory)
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
                "-b",
                "${x11SocketDirectory.absolutePath}:/tmp/.X11-unix",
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
            val processBuilder = ProcessBuilder(
                listOf(
                    ANDROID_SHELL,
                    "-c",
                    PROCESS_IDENTITY_WRAPPER_SCRIPT,
                    PROCESS_IDENTITY_WRAPPER_NAME,
                    processIdentityFile.absolutePath,
                ) + command,
            )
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
            val processIdentity = awaitProcessIdentity(launchedProcess, processIdentityFile)
                ?: throw IOException("Unable to verify the started guest process")
            guestProcessIdentity = processIdentity
            runCatching { processIdentityFile.delete() }
            releaseGuestExec(launchedProcess, processIdentity)
            return ProotGuestProcess(
                process = launchedProcess,
                processIdentity = processIdentity,
                temporaryLease = temporaryLease,
                logStore = containerLogStore,
                eventLogStore = eventLogStore,
            )
        } catch (failure: Throwable) {
            recordStartFailure()
            cleanupFailedLaunch(guestProcess, guestProcessIdentity, temporaryLease, temporaryDirectory)
            throw failure
        }
    }

    private fun awaitProcessIdentity(process: JavaProcess, identityFile: File): ProotProcessIdentity? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(PROCESS_IDENTITY_TIMEOUT_SECONDS)
        while (process.isAlive && System.nanoTime() < deadline) {
            val pid = runCatching { identityFile.readText(StandardCharsets.US_ASCII).trim().toIntOrNull() }
                .getOrNull()
            val identity = pid?.let(ProotProcessIdentity::read)
            if (identity != null && identity.parentPid == AndroidProcess.myPid() && process.isAlive &&
                ProotProcessIdentity.read(identity.pid) == identity
            ) {
                return identity
            }
            Thread.sleep(PROCESS_IDENTITY_POLL_MILLIS)
        }
        return null
    }

    private fun releaseGuestExec(process: JavaProcess, identity: ProotProcessIdentity) {
        if (!isCurrentGuestProcess(process, identity)) {
            throw IOException("Unable to confirm the started guest process")
        }
        process.outputStream.write("$PROCESS_IDENTITY_CONFIRMATION\n".toByteArray(StandardCharsets.US_ASCII))
        process.outputStream.flush()
        if (!isCurrentGuestProcess(process, identity)) {
            throw IOException("Unable to confirm the started guest process")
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
        processIdentity: ProotProcessIdentity?,
        temporaryLease: ProotTemporaryDirectoryLease,
        temporaryDirectory: File,
    ) {
        if (process == null) {
            temporaryLease.close()
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(temporaryDirectory, appContext.cacheDir)
            return
        }

        runCatching { process.outputStream.close() }
        if (processIdentity != null) {
            runCatching {
                stopProotProcess(process, processIdentity, FAILED_LAUNCH_STOP_TIMEOUT_MILLIS)
            }
        } else {
            runCatching { process.destroy() }
        }
        runCatching { process.errorStream.close() }
        val stopped = runCatching { process.waitFor(FAILED_LAUNCH_STOP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS) }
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
        const val ANDROID_SHELL = "/system/bin/sh"
        const val GUEST_PROCESS_IDENTITY_FILE = "guest-process.pid"
        const val PROCESS_IDENTITY_WRAPPER_NAME = "elymbot-proot-exec"
        const val PROCESS_IDENTITY_WRAPPER_SCRIPT =
            "printf '%s\\n' \"\$\$\" > \"\$1\" || exit 125; " +
                "IFS= read -r confirmation || exit 125; " +
                "[ \"\$confirmation\" = \"ELymBotExec\" ] || exit 125; shift; exec \"\$@\""
        const val PROCESS_IDENTITY_CONFIRMATION = "ELymBotExec"
        const val PROCESS_IDENTITY_TIMEOUT_SECONDS = 2L
        const val PROCESS_IDENTITY_POLL_MILLIS = 10L
        const val FAILED_LAUNCH_STOP_TIMEOUT_SECONDS = 2L
        const val FAILED_LAUNCH_STOP_TIMEOUT_MILLIS = FAILED_LAUNCH_STOP_TIMEOUT_SECONDS * 1_000L
        const val FAILED_LAUNCH_REAPER_THREAD = "elymbot-proot-reaper"
    }
}

/** Bind only this short, per-launch directory to X11. The lease marker stays private. */
internal fun prepareProotX11SocketDirectory(temporaryDirectory: File, rootfsDirectory: File): File {
    val socketDirectory = File(temporaryDirectory, "x")
    // Linux sockaddr_un.sun_path holds 108 bytes including its terminating NUL.
    val socketPathBytes = File(socketDirectory, "X1").absolutePath.toByteArray(StandardCharsets.UTF_8).size
    if (socketPathBytes > 107) throw IOException("X11 socket path is too long")
    if (!socketDirectory.mkdir()) throw IOException("Unable to create X11 socket directory")

    // PRoot requires an existing destination. Keep it inside this installation's rootfs.
    val root = rootfsDirectory.canonicalFile
    val guestTmp = File(root, "tmp").canonicalFile
    if (!guestTmp.isDirectory || !guestTmp.toPath().startsWith(root.toPath()) || guestTmp == root) {
        throw IOException("Guest temporary directory is unavailable")
    }
    val guestTarget = File(guestTmp, ".X11-unix")
    if (Files.isSymbolicLink(guestTarget.toPath()) ||
        (!guestTarget.mkdir() && !guestTarget.isDirectory) || guestTarget.canonicalFile.parentFile != guestTmp
    ) {
        throw IOException("Guest X11 directory is unavailable")
    }
    return socketDirectory
}

/** Identity bound to the shell process that immediately execs this guest. */
internal data class ProotProcessIdentity(
    val pid: Int,
    val parentPid: Int,
    val startTimeTicks: Long,
) {
    init {
        require(pid > 0)
        require(parentPid > 0)
        require(startTimeTicks >= 0)
    }

    internal companion object {
        fun read(pid: Int): ProotProcessIdentity? {
            if (pid <= 0) return null
            val stat = try {
                File("/proc/$pid/stat").readText(StandardCharsets.US_ASCII)
            } catch (_: Exception) {
                return null
            }
            return parse(pid, stat)
        }

        internal fun parse(pid: Int, stat: String): ProotProcessIdentity? {
            if (pid <= 0) return null
            val openParen = stat.indexOf('(')
            val closeParen = stat.lastIndexOf(')')
            if (openParen <= 0 || closeParen <= openParen ||
                stat.substring(0, openParen).trim().toIntOrNull() != pid
            ) {
                return null
            }

            val fields = stat.substring(closeParen + 1).trim().split(Regex("\\s+"))
            val parentPid = fields.getOrNull(1)?.toIntOrNull() ?: return null
            val startTimeTicks = fields.getOrNull(19)?.toLongOrNull() ?: return null
            return if (parentPid > 0 && startTimeTicks >= 0) {
                ProotProcessIdentity(pid, parentPid, startTimeTicks)
            } else {
                null
            }
        }
    }
}

private fun isCurrentGuestProcess(process: JavaProcess, identity: ProotProcessIdentity): Boolean =
    process.isAlive &&
        identity.parentPid == AndroidProcess.myPid() &&
        ProotProcessIdentity.read(identity.pid) == identity &&
        process.isAlive

internal enum class ProotProcessSignal {
    QUIT,
    KILL,
}

private fun signalProotProcess(pid: Int, signal: ProotProcessSignal) {
    val osSignal = when (signal) {
        ProotProcessSignal.QUIT -> OsConstants.SIGQUIT
        ProotProcessSignal.KILL -> OsConstants.SIGKILL
    }
    Os.kill(pid, osSignal)
}

internal fun stopProotProcess(
    process: JavaProcess,
    identity: ProotProcessIdentity,
    timeoutMillis: Long,
    identityMatches: (ProotProcessIdentity) -> Boolean = { expected ->
        isCurrentGuestProcess(process, expected)
    },
    signalProcess: (pid: Int, signal: ProotProcessSignal) -> Unit = ::signalProotProcess,
): Boolean {
    require(timeoutMillis >= 0)
    if (!process.isAlive) return true

    fun signalIfStillOwned(signal: ProotProcessSignal): Boolean {
        if (!process.isAlive || !identityMatches(identity)) return false
        return try {
            signalProcess(identity.pid, signal)
            true
        } catch (_: Exception) {
            false
        }
    }

    if (!signalIfStillOwned(ProotProcessSignal.QUIT)) return !process.isAlive
    if (waitForGuestExit(process, timeoutMillis)) return true
    if (!signalIfStillOwned(ProotProcessSignal.KILL)) return !process.isAlive
    return waitForGuestExit(process, timeoutMillis)
}

private fun waitForGuestExit(process: JavaProcess, timeoutMillis: Long): Boolean {
    if (!process.isAlive) return true
    return try {
        process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS) || !process.isAlive
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        !process.isAlive
    }
}

/** Owns the proot process and its temporary native-library search directory. */
internal class ProotGuestProcess internal constructor(
    private val process: JavaProcess,
    private val processIdentity: ProotProcessIdentity,
    private val temporaryLease: ProotTemporaryDirectoryLease,
    private val logStore: BoundedRedactedContainerLogStore,
    private val eventLogStore: RuntimeDiagnosticLogStore,
    private val identityMatches: (ProotProcessIdentity) -> Boolean = { expected ->
        isCurrentGuestProcess(process, expected)
    },
    private val signalProcess: (pid: Int, signal: ProotProcessSignal) -> Unit = ::signalProotProcess,
    private val stopTimeoutMillis: Long = STOP_TIMEOUT_MILLIS,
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
        val stopped = stopProotProcess(
            process = process,
            identity = processIdentity,
            timeoutMillis = stopTimeoutMillis,
            identityMatches = identityMatches,
            signalProcess = signalProcess,
        )
        if (stopped) cleanupAfterExit()
        return stopped
    }

    override fun close() {
        check(stop()) { "Guest process is still alive; its resources remain leased" }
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
        const val STOP_TIMEOUT_MILLIS = 2_000L
        const val MAX_CAPTURED_LINE_CHARACTERS = 8 * 1024
        const val OUTPUT_THREAD_NAME = "elymbot-proot-output"
    }
}
