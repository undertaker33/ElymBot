package com.elymbot.android.session

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.webkit.WebView
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.contract.PlatformWebRestriction
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebSession
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.selects.select
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * WebView can select its data directory only once, before its first use in a process.
 * Each mode therefore owns a private worker process. A lease ends the worker before another
 * installation can select its directory. The main application never initializes a WebView.
 */
internal object PlatformWebProcess {
    fun initialize(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        val mode = PlatformWebMode.entries.firstOrNull {
            Application.getProcessName() == context.packageName + it.process
        } ?: return false
        val profile = PlatformWebFiles.readSelection(context, mode)
        if (profile != null) {
            try {
                WebView.setDataDirectorySuffix(PlatformWebFiles.suffix(mode, profile))
                initializedProfile = profile
            } catch (_: RuntimeException) {
                initializedProfile = null
            } catch (_: LinkageError) {
                initializedProfile = null
            }
        }
        return true
    }

    @Volatile var initializedProfile: String? = null
        private set
}

internal object PlatformWebFiles {
    private fun selection(context: Context, mode: PlatformWebMode) =
        File(context.noBackupFilesDir, "platform-web-selection-${mode.marker}")

    fun readSelection(context: Context, mode: PlatformWebMode): String? =
        runCatching { selection(context, mode).readText(Charsets.US_ASCII) }
            .getOrNull()?.takeIf(PlatformWebProtocol.profileName::matches)

    fun select(context: Context, mode: PlatformWebMode, profile: String) {
        require(PlatformWebProtocol.profileName.matches(profile))
        val target = selection(context, mode)
        val temporary = File(target.parentFile, "${target.name}.tmp")
        temporary.writeText(profile, Charsets.US_ASCII)
        Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    fun suffix(mode: PlatformWebMode, profile: String): String {
        require(PlatformWebProtocol.profileName.matches(profile))
        return "platform_${mode.marker}_$profile"
    }

    private fun registry(context: Context, pluginId: String) =
        File(context.noBackupFilesDir, "platform-web-profiles/${PlatformWebProtocol.digest(pluginId)}")

    fun remember(context: Context, pluginId: String, profile: String) {
        require(PlatformWebProtocol.profileName.matches(profile))
        val directory = registry(context, pluginId)
        check(directory.isDirectory || directory.mkdirs())
        check(File(directory, profile).isFile || File(directory, profile).createNewFile())
    }

    /** The registry contains only profiles created for this plugin. */
    fun profiles(context: Context, pluginId: String): List<String>? {
        val directory = registry(context, pluginId)
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles() ?: return null
        if (files.any { !it.isFile || !PlatformWebProtocol.profileName.matches(it.name) }) return null
        return files.map { it.name }
    }

    fun hasProfile(context: Context, pluginId: String, profile: String): Boolean {
        require(PlatformWebProtocol.profileName.matches(profile))
        return File(registry(context, pluginId), profile).isFile ||
            PlatformWebMode.entries.any { profileExists(context, it, profile) }
    }

    fun profileExists(context: Context, mode: PlatformWebMode, profile: String): Boolean =
        Files.exists(File(context.applicationInfo.dataDir, "app_webview_${suffix(mode, profile)}").toPath(),
            LinkOption.NOFOLLOW_LINKS)

    /** Called only after both workers have exited and all leases have been revoked. */
    fun removeProfile(context: Context, pluginId: String, profile: String): Boolean {
        val directory = registry(context, pluginId)
        if (!removeProfileAt(File(context.applicationInfo.dataDir), directory, profile)) return false
        return PlatformWebMode.entries.all { mode ->
            val selected = readSelection(context, mode)
            selected != profile || selection(context, mode).delete()
        }
    }

    internal fun removeProfileAt(root: File, directory: File, profile: String): Boolean {
        if (!PlatformWebProtocol.profileName.matches(profile)) return false
        val dataRoot = root.canonicalFile.toPath()
        for (mode in PlatformWebMode.entries) {
            // Android WebView uses app_webview_<data-directory-suffix>.
            val target = dataRoot.resolve("app_webview_${suffix(mode, profile)}").normalize()
            if (target.parent != dataRoot || !deleteTree(target)) return false
        }
        val entry = File(directory, profile)
        if (entry.exists() && (!entry.isFile || !entry.delete())) return false
        if (directory.isDirectory && directory.list()?.isEmpty() == true) directory.delete()
        return true
    }

    private fun deleteTree(root: Path): Boolean {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return true
        return try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Only the foreground UI action can place this single-use permit in the call context. */
internal class PlatformWebLoginPermit(val installation: ToolInstallationIdentity) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PlatformWebLoginPermit>
    private val used = AtomicBoolean(false)
    fun take(identity: ToolInstallationIdentity) = installation == identity && used.compareAndSet(false, true)
    fun takeForLaunch(identity: ToolInstallationIdentity, active: () -> Boolean): Boolean =
        PlatformWebForeground.isVisible() && active() && take(identity)
    fun revoke() { used.set(true) }
}

/** Updated by the main application's activity lifecycle. */
internal object PlatformWebForeground {
    private val resumed = AtomicInteger(0)
    fun onResumed() { resumed.incrementAndGet() }
    fun onPaused() { resumed.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun isVisible(): Boolean = resumed.get() > 0
}

internal class PlatformWebClearPermit(val installation: ToolInstallationIdentity) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PlatformWebClearPermit>
    private val used = AtomicBoolean(false)
    fun take(identity: ToolInstallationIdentity) = installation == identity && used.compareAndSet(false, true)
    fun revoke() { used.set(true) }
}

private fun restricted(reason: PlatformWebRestriction) = PlatformWebResult.Restricted(reason)

/** Manages the two process leases, active-installation checks and data removal. */
internal class AppPlatformWebSessions(
    context: Context,
    private val installations: PluginRuntimeManager,
) {
    private val context = context.applicationContext
    private val gates = PlatformWebMode.entries.associateWith { Mutex() }
    private val lock = Any()
    private val authority = PlatformWebAuthority(installations::isActive, PlatformWebForeground::isVisible)
    private val leases = mutableSetOf<Lease>()
    private val unresolved = mutableMapOf<PlatformWebMode, PlatformWebClient>()
    private val pendingBindings = mutableMapOf<ToolInstallationIdentity, Long>()
    private val updating = mutableSetOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun bind(installation: ToolInstallationIdentity): Binding {
        synchronized(lock) {
            val epoch = authority.epoch(installation.pluginId)
            if (!authority.bind(installation) && installation.pluginId in updating && installations.isActive(installation)) {
                pendingBindings[installation] = epoch
            }
        }
        return Binding(installation)
    }

    /** Reauthorize the existing runtime only from an explicit foreground account action. */
    fun reauthorize(installation: ToolInstallationIdentity): Boolean = authority.reauthorize(installation)

    inner class Binding internal constructor(private val installation: ToolInstallationIdentity) {
        private fun active(epoch: Long): Boolean = authority.valid(installation, epoch)

        suspend fun open(origin: String, operations: Map<String, String>, anonymous: Boolean): PlatformWebSession {
            val normalized = PlatformWebProtocol.origin(origin)
            val scripts = operations.toMap()
            if (Build.VERSION.SDK_INT < 28) return ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)
            val epoch = authority.ticket(installation)
            if (normalized == null || !PlatformWebProtocol.validOperations(scripts) || epoch == null) {
                return ClosedWebSession(PlatformWebRestriction.DENIED)
            }
            val stable = installations.activeInstallationId(installation)
                ?: return ClosedWebSession(PlatformWebRestriction.DENIED)
            val profile = PlatformWebProtocol.profile(installation.pluginId, stable)
            val mode = if (anonymous) PlatformWebMode.PUBLIC else PlatformWebMode.AUTH
            val gate = gates.getValue(mode)
            val owner = Any()
            gate.lock(owner)
            var client: PlatformWebClient? = null
            var transferred = false
            try {
                if (!active(epoch)) return ClosedWebSession(PlatformWebRestriction.DENIED)
                if (!workerStopped(mode)) return ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)
                withContext(Dispatchers.IO) {
                    PlatformWebFiles.remember(context, installation.pluginId, profile)
                    PlatformWebFiles.select(context, mode, profile)
                }
                val connected = connect(mode, profile, installation)
                    ?: return ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)
                client = connected
                val opened = withTimeoutOrNull(15_000) { connected.request(PlatformWebProtocol.OPEN, Bundle().apply {
                    putString(PlatformWebProtocol.ORIGIN, normalized)
                    putString(PlatformWebProtocol.SESSION, connected.sessionId)
                    val unique = scripts.values.distinct()
                    putStringArrayList("scripts", ArrayList(unique))
                    putStringArrayList("names", ArrayList(scripts.keys))
                    putIntArray("indices", scripts.values.map(unique::indexOf).toIntArray())
                }) }
                if (opened?.getString(PlatformWebProtocol.RESULT) != PlatformWebProtocol.READY || !active(epoch)) {
                    return ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)
                }
                val lease = Lease(installation.pluginId, normalized, mode, gate, owner, connected) { active(epoch) }
                val registered = synchronized(lock) {
                    if (active(epoch)) { leases.add(lease); true } else false
                }
                if (!registered) return ClosedWebSession(PlatformWebRestriction.DENIED)
                transferred = true
                lease.expiration = scope.launch { delay(600_000); lease.close() }
                return lease
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)
            } finally {
                if (!transferred) withContext(NonCancellable) {
                    try {
                        client?.let { stopClient(mode, it) }
                    } finally {
                        gate.unlock(owner)
                    }
                }
            }
        }

        suspend fun clear(): PlatformWebResult {
            val permit = currentCoroutineContext()[PlatformWebClearPermit]
            if (!installations.isActive(installation) || permit?.take(installation) != true) {
                return restricted(PlatformWebRestriction.DENIED)
            }
            val stable = installations.activeInstallationId(installation)
                ?: return restricted(PlatformWebRestriction.DENIED)
            return if (clearInstallation(installation.pluginId, stable)) PlatformWebResult.Ready
            else restricted(PlatformWebRestriction.FAILED)
        }
    }

    /** Revokes old runtime bindings even if a plugin retains a reference to one. */
    suspend fun revoke(pluginId: String) = withContext(NonCancellable) {
        authority.revoke(pluginId)
        closeLeases(pluginId)
    }

    private suspend fun closeLeases(pluginId: String) {
        val closing = synchronized(lock) {
            leases.filter { it.pluginId == pluginId }
        }
        closing.forEach { it.close() }
    }

    /**
     * Stop old browser work before the package manager drains the plugin handle. While an
     * update is pending no foreground action can reopen it. A failed update gets a fresh grant
     * only if the exact previous runtime is still active.
     */
    suspend fun <T : Any> updateInstallation(
        pluginId: String,
        previous: ToolInstallationIdentity?,
        update: suspend () -> T,
    ): T? {
        return runPlatformWebUpdate(
            begin = {
                synchronized(lock) {
                    authority.beginUpdate(pluginId, previous)?.also { updating.add(pluginId) }
                }
            },
            cancel = { closeLeases(pluginId) },
            update = update,
            finish = { grant ->
                try {
                    val current = installations.installedInstallationId(pluginId)
                    if (current != null) {
                        // Failed cleanup remains registered for the next update, logout or uninstall.
                        runCatching { clearObsoleteProfiles(pluginId, current) }
                    }
                } finally {
                    synchronized(lock) {
                        authority.endClear(pluginId)
                        grant.previous?.let { authority.bindAtEpoch(it, grant.epoch) }
                        val pending = pendingBindings.filterKeys { it.pluginId == pluginId }
                        pendingBindings.keys.removeAll(pending.keys)
                        pending.forEach { (installation, epoch) -> authority.bindAtEpoch(installation, epoch) }
                        updating.remove(pluginId)
                    }
                }
            },
        )
    }

    /** Keep the installation closed through [afterClear], including an uninstall commit. */
    suspend fun clearInstallation(
        pluginId: String,
        installationId: String,
        afterClear: suspend () -> Unit = {},
    ): Boolean = withContext(NonCancellable) {
        val entered = installations.installedInstallationId(pluginId) == installationId && authority.beginClear(pluginId)
        if (!entered) return@withContext false
        try {
            revoke(pluginId)
            clearWebBeforeCommit(
                current = { installations.installedInstallationId(pluginId) == installationId },
                clear = {
                    val auth = gates.getValue(PlatformWebMode.AUTH)
                    val public = gates.getValue(PlatformWebMode.PUBLIC)
                    val profile = PlatformWebProtocol.profile(pluginId, installationId)
                    val targets = withContext(Dispatchers.IO) {
                        PlatformWebFiles.profiles(context, pluginId)?.let { registered ->
                            (registered + profile).distinct().filter { PlatformWebFiles.hasProfile(context, pluginId, it) }
                        }
                    }
                    if (targets == null) false else try {
                        clearProfilesWhenIdle(pluginId, targets, auth, public)
                    } catch (_: Exception) { false }
                },
                commit = afterClear,
            )
        } finally {
            authority.endClear(pluginId)
        }
    }

    private suspend fun clearObsoleteProfiles(pluginId: String, installationId: String): Boolean {
        if (installations.installedInstallationId(pluginId) != installationId) return false
        val obsolete = withContext(Dispatchers.IO) {
            PlatformWebFiles.profiles(context, pluginId)?.let {
                PlatformWebProtocol.obsoleteProfiles(it, pluginId, installationId)
            }
        } ?: return false
        if (obsolete.isEmpty()) return true
        return clearProfilesWhenIdle(pluginId, obsolete, gates.getValue(PlatformWebMode.AUTH),
            gates.getValue(PlatformWebMode.PUBLIC)) {
            installations.installedInstallationId(pluginId) == installationId
        }
    }

    /** Never wait for another plugin's browser. Unremoved registry entries permit a later retry. */
    private suspend fun clearProfilesWhenIdle(
        pluginId: String,
        profiles: List<String>,
        auth: Mutex,
        public: Mutex,
        current: () -> Boolean = { true },
    ): Boolean {
        if (profiles.isEmpty()) return true
        if (!auth.tryLock()) return false
        try {
            if (!public.tryLock()) return false
            try {
                if (!workerStopped(PlatformWebMode.AUTH) || !workerStopped(PlatformWebMode.PUBLIC)) return false
                for (profile in profiles) {
                    if (!current() || !clearProfile(pluginId, profile)) return false
                }
                return true
            } finally {
                public.unlock()
            }
        } finally {
            auth.unlock()
        }
    }

    /** Both mode gates are held. Clear the provider's cache before removing its private files. */
    private suspend fun clearProfile(pluginId: String, profile: String): Boolean {
        for (mode in PlatformWebMode.entries) {
            if (!withContext(Dispatchers.IO) { PlatformWebFiles.profileExists(context, mode, profile) }) continue
            if (Build.VERSION.SDK_INT < 28) return false
            withContext(Dispatchers.IO) { PlatformWebFiles.select(context, mode, profile) }
            val client = connect(mode, profile, ToolInstallationIdentity(pluginId, "web-cleanup")) ?: return false
            val result = try {
                withTimeoutOrNull(15_000) { client.request(PlatformWebProtocol.CLEAR) }
            } finally {
                stopClient(mode, client)
            }
            if (result?.getString(PlatformWebProtocol.RESULT) != PlatformWebProtocol.READY || !workerStopped(mode)) {
                return false
            }
        }
        return withContext(Dispatchers.IO) {
            runCatching { PlatformWebFiles.removeProfile(context, pluginId, profile) }.getOrDefault(false)
        }
    }

    private inner class Lease(
        val pluginId: String,
        private val origin: String,
        private val mode: PlatformWebMode,
        private val gate: Mutex,
        private val owner: Any,
        private val client: PlatformWebClient,
        private val active: () -> Boolean,
    ) : PlatformWebSession {
        private val closed = AtomicBoolean(false)
        private val operations = Mutex()
        var expiration: kotlinx.coroutines.Job? = null

        private suspend fun call(
            code: Int,
            data: Bundle,
            timeout: Long = 35_000,
            login: LoginLaunch? = null,
        ): PlatformWebResult {
            return try {
                operations.withLock {
                    callLocked(code, data, timeout, login)
                }
            } catch (cancelled: CancellationException) {
                close()
                throw cancelled
            } catch (_: Exception) {
                close()
                restricted(PlatformWebRestriction.UNAVAILABLE)
            }
        }

        private suspend fun callLocked(
            code: Int,
            data: Bundle,
            timeout: Long,
            login: LoginLaunch? = null,
        ): PlatformWebResult {
            if (closed.get() || !active()) return restricted(PlatformWebRestriction.DENIED)
            val response = withTimeoutOrNull(timeout) { client.request(code, data, login) } ?: run {
                close()
                return restricted(PlatformWebRestriction.FAILED)
            }
            if (closed.get() || !active()) return restricted(PlatformWebRestriction.DENIED)
            return when (response.getString(PlatformWebProtocol.RESULT)) {
                PlatformWebProtocol.READY -> PlatformWebResult.Ready
                PlatformWebProtocol.DATA -> response.getString(PlatformWebProtocol.VALUE)
                    ?.takeIf { it.length <= PlatformWebProtocol.MAX_RESULT_CHARS }
                    ?.let(PlatformWebResult::Data) ?: restricted(PlatformWebRestriction.FAILED)
                PlatformWebProtocol.UNAVAILABLE -> restricted(PlatformWebRestriction.UNAVAILABLE)
                PlatformWebProtocol.DENIED -> restricted(PlatformWebRestriction.DENIED)
                PlatformWebProtocol.AUTHENTICATION -> restricted(PlatformWebRestriction.AUTHENTICATION_REQUIRED)
                PlatformWebProtocol.VERIFICATION -> restricted(PlatformWebRestriction.VERIFICATION_REQUIRED)
                PlatformWebProtocol.RATE_LIMITED -> restricted(PlatformWebRestriction.RATE_LIMITED)
                else -> restricted(PlatformWebRestriction.FAILED)
            }
        }

        override suspend fun navigate(url: String): PlatformWebResult {
            if (!PlatformWebProtocol.permits(origin, url)) return restricted(PlatformWebRestriction.DENIED)
            return call(PlatformWebProtocol.NAVIGATE, Bundle().apply { putString(PlatformWebProtocol.URL, url) })
        }

        override suspend fun evaluate(operationId: String, argumentsJson: String): PlatformWebResult {
            if (operationId.length > 80 || argumentsJson.length > PlatformWebProtocol.MAX_ARGUMENT_CHARS ||
                runCatching { JSONObject(argumentsJson) }.isFailure) return restricted(PlatformWebRestriction.DENIED)
            return call(PlatformWebProtocol.EVALUATE, Bundle().apply {
                putString(PlatformWebProtocol.OPERATION, operationId)
                putString(PlatformWebProtocol.ARGUMENTS, argumentsJson)
            })
        }

        override suspend fun showLogin(url: String): PlatformWebResult {
            val permit = currentCoroutineContext()[PlatformWebLoginPermit]
            if (mode != PlatformWebMode.AUTH || !PlatformWebProtocol.permits(origin, url) ||
                !PlatformWebForeground.isVisible() || permit == null || permit.installation != client.installation) {
                return restricted(PlatformWebRestriction.DENIED)
            }
            return try {
                operations.withLock {
                    if (closed.get() || !active() || !PlatformWebForeground.isVisible()) {
                        return@withLock restricted(PlatformWebRestriction.DENIED)
                    }
                    val prepared = withTimeoutOrNull(15_000) {
                        client.request(PlatformWebProtocol.PREPARE_LOGIN, Bundle().apply {
                            putString(PlatformWebProtocol.URL, url)
                        })
                    }
                    val token = prepared?.getString(PlatformWebProtocol.TOKEN)
                    if (prepared?.getString(PlatformWebProtocol.RESULT) != PlatformWebProtocol.READY || token == null) {
                        close()
                        return@withLock restricted(PlatformWebRestriction.FAILED)
                    }
                    val result = callLocked(PlatformWebProtocol.LOGIN, Bundle().apply {
                        putString(PlatformWebProtocol.TOKEN, token)
                    }, 300_000, LoginLaunch(token, permit) { !closed.get() && active() })
                    if (result !is PlatformWebResult.Ready) close()
                    result
                }
            } catch (cancelled: CancellationException) {
                close()
                throw cancelled
            } catch (_: Exception) {
                close()
                restricted(PlatformWebRestriction.UNAVAILABLE)
            }
        }

        override suspend fun close() {
            if (!closed.compareAndSet(false, true)) return
            withContext(NonCancellable) {
                expiration?.cancel()
                try {
                    stopClient(mode, client)
                } finally {
                    synchronized(lock) { leases.remove(this@Lease) }
                    gate.unlock(owner)
                }
            }
        }
    }

    private data class LoginLaunch(
        val token: String,
        val permit: PlatformWebLoginPermit,
        val active: () -> Boolean,
    )

    private inner class PlatformWebClient(
        val installation: ToolInstallationIdentity,
        private val context: Context,
        private val connection: ServiceConnection,
        private val binder: IBinder,
    ) {
        private val remote = Messenger(binder)
        val sessionId: String = java.util.UUID.randomUUID().toString()
        private val dead = CompletableDeferred<Unit>()
        private val unbound = AtomicBoolean(false)

        init {
            try { binder.linkToDeath({ dead.complete(Unit) }, 0) } catch (_: Exception) { dead.complete(Unit) }
        }

        suspend fun request(code: Int, data: Bundle = Bundle(), login: LoginLaunch? = null): Bundle =
            withContext(Dispatchers.Main.immediate) {
                if (dead.isCompleted) throw IllegalStateException("Web worker unavailable")
                // This runs after the operation mutex and main-thread dispatch, immediately before
                // sending and launching. A queued request cannot reuse a backgrounded/revoked permit.
                if (login != null && !login.permit.takeForLaunch(installation, login.active)) {
                    return@withContext Bundle().apply { putString(PlatformWebProtocol.RESULT, PlatformWebProtocol.DENIED) }
                }
                data.putString(PlatformWebProtocol.SESSION, sessionId)
                val result = CompletableDeferred<Bundle>()
                val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
                    result.complete(message.data)
                    true
                })
                remote.send(Message.obtain(null, code).apply { this.data = data; replyTo = receiver })
                if (login != null) {
                    context.startActivity(Intent(context, PlatformWebLoginActivity::class.java)
                        .putExtra(PlatformWebProtocol.SESSION, login.token)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                }
                select {
                    result.onAwait { it }
                    dead.onAwait { throw IllegalStateException("Web worker exited") }
                }
            }

        suspend fun shutdown(): Boolean = withContext(NonCancellable + Dispatchers.Main.immediate) {
            if (unbound.compareAndSet(false, true)) {
                if (!dead.isCompleted) {
                    runCatching { remote.send(Message.obtain(null, PlatformWebProtocol.SHUTDOWN)) }
                }
                runCatching { context.unbindService(connection) }
            }
            awaitDeath()
        }

        suspend fun awaitDeath(): Boolean = withTimeoutOrNull(5_000) { dead.await(); true } == true

        suspend fun hello(): String? = withTimeoutOrNull(8_000) {
            request(PlatformWebProtocol.HELLO).getString(PlatformWebProtocol.PROFILE)
        }
    }

    /** The mode gate is held when these are called. Never delete or reuse a live worker's data. */
    private suspend fun stopClient(mode: PlatformWebMode, client: PlatformWebClient) {
        if (!client.shutdown()) synchronized(lock) { unresolved[mode] = client }
    }

    private suspend fun workerStopped(mode: PlatformWebMode): Boolean {
        val client = synchronized(lock) { unresolved[mode] } ?: return true
        if (!client.awaitDeath()) return false
        synchronized(lock) { if (unresolved[mode] === client) unresolved.remove(mode) }
        return true
    }

    private suspend fun connect(mode: PlatformWebMode, profile: String, identity: ToolInstallationIdentity): PlatformWebClient? {
        repeat(2) {
            val client = connectOnce(mode, profile, identity)
            if (client != null) return client
        }
        return null
    }

    private suspend fun connectOnce(mode: PlatformWebMode, profile: String, identity: ToolInstallationIdentity): PlatformWebClient? =
        withContext(Dispatchers.Main.immediate) {
            val intent = Intent(context, when (mode) {
                PlatformWebMode.AUTH -> AuthenticatedPlatformWebService::class.java
                PlatformWebMode.PUBLIC -> AnonymousPlatformWebService::class.java
            })
            var connection: ServiceConnection? = null
            val binder = try {
                withTimeoutOrNull(8_000) {
                    suspendCancellableCoroutine<IBinder?> { continuation ->
                        val candidate = object : ServiceConnection {
                            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                                if (continuation.isActive) continuation.resume(service)
                            }
                            override fun onServiceDisconnected(name: ComponentName) = Unit
                            override fun onNullBinding(name: ComponentName) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                            override fun onBindingDied(name: ComponentName) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }
                        connection = candidate
                        if (!context.bindService(intent, candidate, Context.BIND_AUTO_CREATE) && continuation.isActive) {
                            continuation.resume(null)
                        }
                    }
                }
            } catch (failure: Throwable) {
                connection?.let { runCatching { context.unbindService(it) } }
                throw failure
            }
            val bound = connection
            if (binder == null || bound == null) {
                if (bound != null) runCatching { context.unbindService(bound) }
                return@withContext null
            }
            val client = PlatformWebClient(identity, context, bound, binder)
            try {
                if (client.hello() == profile) return@withContext client
            } catch (cancelled: CancellationException) {
                stopClient(mode, client)
                throw cancelled
            } catch (_: Exception) {
                // An older process can still be shutting down. Never use its directory.
            }
            stopClient(mode, client)
            null
        }

}

internal class ClosedWebSession(private val reason: PlatformWebRestriction) : PlatformWebSession {
    override suspend fun navigate(url: String) = restricted(reason)
    override suspend fun evaluate(operationId: String, argumentsJson: String) = restricted(reason)
    override suspend fun showLogin(url: String) = restricted(reason)
    override suspend fun close() = Unit
}
