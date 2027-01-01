package com.elymbot.android.session

import android.content.Context
import com.elymbot.android.runtime.container.ProotGuestLauncher
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformCommunityPolicyProvider
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformHistoryScopeSnapshot
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformWebSessionProvider
import com.elymbot.core.contract.PlatformWebSession
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebRestriction
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Runtime capability bound to one active installation and its loader-resolved private directory. */
internal class AppPlatformRuntimeHost(
    private val installation: ToolInstallationIdentity,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val guestLauncher: ProotGuestLauncher,
    private val historyScopeProvider: PlatformHistoryScopeProvider? = null,
    networkRecoveryContext: Context? = null,
    webSessions: AppPlatformWebSessions? = null,
    private val communityPolicy: (suspend (String) -> Boolean)? = null,
) : PlatformWebSessionProvider, PlatformHistoryScopeProvider, PlatformNetworkRecoveryProvider, PlatformCommunityPolicyProvider {
    private val networkRecoveryEvents = networkRecoveryContext?.let { AppPlatformNetworkRecoveryEvents(it) }
    private val webBinding = webSessions?.bind(installation)

    override suspend fun openWebSession(
        origin: String,
        operations: Map<String, String>,
        anonymous: Boolean,
    ): PlatformWebSession = webBinding?.open(origin, operations, anonymous)
        ?: ClosedWebSession(PlatformWebRestriction.UNAVAILABLE)

    override suspend fun clearWebSessionData(): PlatformWebResult =
        webBinding?.clear() ?: PlatformWebResult.Restricted(PlatformWebRestriction.UNAVAILABLE)

    override suspend fun historyScopeSnapshot(): PlatformHistoryScopeSnapshot =
        historyScopeProvider?.historyScopeSnapshot() ?: CLOSED_HISTORY_SCOPE_SNAPSHOT

    override suspend fun communityPollingEnabled(accountId: String): Boolean =
        pluginRuntimeManager.isActive(installation) && communityPolicy?.invoke(accountId) == true

    override fun networkRestoredEvents(): Flow<Unit> =
        networkRecoveryEvents?.networkRestoredEvents() ?: emptyFlow()

    override suspend fun launchGuest(
        rootfsRelativePath: String,
        guestEntry: String,
    ): PlatformGuestProcess = handoffPlatformResource(
        launch = { registerPending ->
            withContext(Dispatchers.IO) {
                check(pluginRuntimeManager.isActive(installation)) { "Platform installation is inactive" }
                val pluginDirectory = pluginRuntimeManager.activePluginDataDirectory(installation)
                    ?: throw IllegalStateException("Platform data directory is unavailable")
                val rootfs = resolveRootfs(pluginDirectory, rootfsRelativePath)
                val process = guestLauncher.launch(pluginDirectory, rootfs, guestEntry)
                val guest = AppPlatformGuestProcess(process)
                registerPending(guest)
                check(pluginRuntimeManager.isActive(installation)) { "Platform installation changed during startup" }
                guest
            }
        },
        cleanup = PlatformGuestProcess::stop,
    )

    private fun resolveRootfs(pluginDirectory: File, relativePath: String): File {
        require(relativePath.isNotBlank() && '\u0000' !in relativePath)
        val relative = Paths.get(relativePath)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." || it.toString() == "." })
        val base = pluginDirectory.canonicalFile.toPath()
        val candidate = pluginDirectory.resolve(relativePath).canonicalFile.toPath()
        require(candidate != base && candidate.startsWith(base) && Files.isDirectory(candidate))
        var current = base
        for (segment in relative) {
            current = current.resolve(segment)
            require(!Files.isSymbolicLink(current))
        }
        return candidate.toFile()
    }

    private companion object {
        val CLOSED_HISTORY_SCOPE_SNAPSHOT = PlatformHistoryScopeSnapshot(
            verifiedAccountId = "",
            policyRevision = "",
            scopes = emptyList(),
        )
    }
}

internal suspend fun <Resource : Any> handoffPlatformResource(
    launch: suspend (registerPending: (Resource) -> Unit) -> Resource,
    cleanup: suspend (Resource) -> Unit,
): Resource {
    val pending = AtomicReference<Resource?>(null)
    try {
        val resource = launch(pending::set)
        pending.compareAndSet(resource, null)
        return resource
    } catch (failure: Throwable) {
        try {
            withContext(NonCancellable) {
                val resource = pending.getAndSet(null)
                if (resource != null) cleanup(resource)
            }
        } catch (cleanupFailure: Throwable) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}

private class AppPlatformGuestProcess(
    private val delegate: com.elymbot.android.runtime.container.ProotGuestProcess,
) : PlatformGuestProcess {
    override val isAlive: Boolean
        get() = delegate.isAlive

    override suspend fun awaitExit(timeoutMillis: Long): Int? = runInterruptible(Dispatchers.IO) {
        delegate.awaitExit(timeoutMillis)
    }

    override suspend fun stop() {
        withContext(NonCancellable + Dispatchers.IO) {
            if (!delegate.stop()) {
                throw IOException("Platform guest process is still alive; its resources remain leased")
            }
        }
    }
}
