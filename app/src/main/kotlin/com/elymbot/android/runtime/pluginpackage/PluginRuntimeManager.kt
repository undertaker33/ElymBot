package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginConfigurationHandle
import com.elymbot.core.contract.PluginConfigurationField
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolScope
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Discards all values, and rejects ambiguous configuration metadata. */
internal fun configuredFieldNames(fields: List<PluginConfigurationField>): Set<String> {
    if (fields.any { it.key.isBlank() } || fields.map { it.key }.distinct().size != fields.size) return emptySet()
    return fields.filter { it.configured }.mapTo(mutableSetOf()) { it.key }
}

internal data class PluginPackageReference(
    val pluginId: String,
    val publisherId: String,
    val version: String,
)

internal enum class PluginInstanceAvailability {
    RESTORING,
    ACTIVE,
    UNAVAILABLE,
    INVALIDATED,
}

internal data class PluginRuntimeStatus(
    val pluginId: String,
    val publisherId: String,
    val version: String,
    val enabled: Boolean,
    val installationIdentity: ToolInstallationIdentity,
    val availability: PluginInstanceAvailability,
    val cleanupPending: Boolean = false,
)

internal data class PluginToolRuntimeSnapshot(
    val definition: ToolDefinition,
    val installationIdentity: ToolInstallationIdentity?,
    val availability: PluginToolAvailability,
)

internal enum class PluginToolAccessState {
    RESTORING,
    ACTIVE,
    DISABLED,
    UNINSTALLED,
    REPLACED,
    UNAVAILABLE,
}

/** Read-only runtime facts used by the host tool policy. */
internal interface ToolRuntimeAccess {
    fun pluginToolDiscoverySnapshot(): List<PluginToolRuntimeSnapshot>
    fun toolAccessState(identity: ToolInstallationIdentity): PluginToolAccessState
    fun activeToolDeclaration(identity: ToolInstallationIdentity, toolId: String): PluginToolDeclaration?
    fun isToolConfigured(identity: ToolInstallationIdentity, toolId: String): Boolean
    fun isPlatformInstallation(identity: ToolInstallationIdentity): Boolean
    fun activePlatformPermissionScope(identity: ToolInstallationIdentity): ToolPermissionAccountScope?
}

/** Host-owned install, activation and revocation boundary for verified plugin runtimes. */
internal class PluginRuntimeManager(context: Context) : ToolRuntimeAccess {
    private val appContext = context.applicationContext
    private val packageStager = PluginPackageStager(appContext)
    private val runtimeLoader = PluginRuntimeLoader(appContext)
    private val directoryCleaner = PluginOwnedDirectoryCleaner(appContext.filesDir)
    private val stateLock = Any()
    private val restoreLock = Mutex()
    private val operationLocks = ConcurrentHashMap<String, Mutex>()
    private val handleLocks = ConcurrentHashMap<String, Mutex>()
    private val retiring = mutableSetOf<ToolInstallationIdentity>()
    private val installed = LinkedHashMap<String, InstalledPlugin>()
    private val active = LinkedHashMap<String, LoadedPluginRuntime>()
    private val lastKnownToolDefinitions = LinkedHashMap<String, KnownToolDefinitions>()

    @Volatile
    var isRestorationComplete: Boolean = false
        private set

    /** Loads the persisted active instances before App delivery recovery or Agent requests begin. */
    suspend fun restore(
        resolveExpectation: suspend (PluginPackageReference) -> PluginPackageExpectation?,
    ): List<PluginRuntimeStatus> = restoreLock.withLock {
        if (isRestorationComplete) return@withLock statusSnapshot()

        val persisted = readPersistedState()
        val restoredInstalled = persisted.associateByTo(LinkedHashMap()) { it.pluginId }
        val restoredActive = LinkedHashMap<String, LoadedPluginRuntime>()
        var committed = false
        try {
            for (record in persisted) {
                if (!record.enabled) continue
                currentCoroutineContext().ensureActive()
                val expectation = try {
                    resolveExpectation(PluginPackageReference(record.pluginId, record.publisherId, record.version))
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    null
                } ?: continue
                if (!expectationMatchesRecord(expectation, record)) continue

                try {
                    val verified = packageStager.verifyInstalledPackage(record.packageDirectory, expectation)
                    val runtime = loadCandidate(verified, record.installationIdentity, record.installationId)
                    restoredInstalled[record.pluginId] = record.copy(
                        expectation = expectation,
                        manifest = verified.manifest,
                    )
                    restoredActive[record.pluginId] = runtime
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    // Persisted identity remains current but unavailable until an explicit repair/update.
                }
            }
            currentCoroutineContext().ensureActive()
            synchronized(stateLock) {
                installed.clear()
                installed.putAll(restoredInstalled)
                active.clear()
                active.putAll(restoredActive)
                lastKnownToolDefinitions.clear()
                restoredInstalled.forEach { (pluginId, record) ->
                    val definitions = restoredActive[pluginId]
                        ?.registrations
                        ?.map { it.source.definition }
                        ?.takeIf { it.isNotEmpty() }
                        ?: record.toolDefinitions
                    if (definitions.isNotEmpty()) {
                        lastKnownToolDefinitions[pluginId] = KnownToolDefinitions(
                            version = record.version,
                            definitions = definitions,
                        )
                    }
                }
                isRestorationComplete = true
            }
            committed = true
            restoredActive.clear()
            statusSnapshot()
        } finally {
            if (!committed) {
                for (runtime in restoredActive.values) closeUncommittedRuntime(runtime)
            }
        }
    }

    /** First installation enables automatically; updates preserve the prior enabled choice. */
    suspend fun install(
        packageFile: File,
        expectation: PluginPackageExpectation,
    ): PluginRuntimeStatus {
        requireRestored()
        val pluginId = expectation.pluginId
        require(isPluginId(pluginId))
        require(expectation.hostApi == OfficialPluginDistributionConfiguration.CURRENT_HOST_API)
        return operationLock(pluginId).withLock {
            val previous = synchronized(stateLock) { installed[pluginId] }
            val shouldEnable = previous?.enabled ?: true
            val packageId = UUID.randomUUID().toString()
            // Reuse data only after the previous package is verified with this release's publisher key and host API.
            val installationId = if (previous != null && previous.publisherId == expectation.publisherId) {
                try {
                    packageStager.verifyInstalledPackage(
                        previous.packageDirectory,
                        expectation.copy(version = previous.version),
                    )
                    previous.installationId
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    packageId
                }
            } else {
                packageId
            }
            val staged = packageStager.stage(packageFile, expectation)
            val instanceId = UUID.randomUUID().toString()
            val identity = ToolInstallationIdentity(pluginId, instanceId)
            var destination: File? = null
            var candidateRuntime: LoadedPluginRuntime? = null
            var committed = false
            try {
                val packageDirectory = installedPackageDirectory(pluginId, packageId)
                destination = packageDirectory
                moveStagedPackage(staged.directory, packageDirectory)
                val installedPackage = staged.copy(directory = packageDirectory)
                if (shouldEnable) {
                    try {
                        candidateRuntime = loadCandidate(installedPackage, identity, installationId)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        if (previous != null) throw failure
                        // A valid first release stays installed and can be retried after prepare fails.
                    }
                }
                currentCoroutineContext().ensureActive()

                val next = InstalledPlugin(
                    pluginId = pluginId,
                    publisherId = staged.manifest.publisherId,
                    version = staged.manifest.version,
                    packageId = packageId,
                    installationId = installationId,
                    installationIdentity = identity,
                    packageDirectory = packageDirectory,
                    enabled = shouldEnable,
                    expectation = expectation,
                    manifest = staged.manifest,
                    toolDefinitions = candidateRuntime?.registrations?.map { it.source.definition }
                        ?: previous?.toolDefinitions.orEmpty(),
                )
                val readyRuntime = candidateRuntime
                val previousRuntime = withRetiringRuntime(synchronized(stateLock) { active[pluginId] }) {
                    persistState(next)
                    val oldRuntime = synchronized(stateLock) {
                        val previousRuntime = active[pluginId]
                        installed[pluginId] = next
                        if (readyRuntime != null) {
                            active[pluginId] = readyRuntime
                            rememberToolDefinitions(
                                pluginId,
                                readyRuntime.manifest.version,
                                readyRuntime.registrations.map { it.source.definition },
                            )
                        } else {
                            active.remove(pluginId)
                            if (shouldEnable) {
                                lastKnownToolDefinitions.remove(pluginId)
                            } else {
                                rememberToolDefinitions(pluginId, next.version, next.toolDefinitions)
                            }
                        }
                        previousRuntime
                    }
                    candidateRuntime = null
                    committed = true
                    oldRuntime
                }

                val cleanupPending = retirePrevious(previousRuntime, previous)
                val final = if (cleanupPending) next.copy(cleanupPending = true) else next
                if (cleanupPending) synchronized(stateLock) { installed[pluginId] = final }
                status(final)
            } finally {
                if (!committed) {
                    candidateRuntime?.let { closeUncommittedRuntime(it) }
                    withContext(NonCancellable + Dispatchers.IO) {
                        destination?.let { directoryCleaner.deletePackage(pluginId, packageId, it) }
                        if (installationId == packageId) directoryCleaner.deleteInstallationData(pluginId, installationId)
                        staged.directory.deleteRecursively()
                    }
                }
            }
        }
    }

    /** Re-enabling an explicitly disabled plugin creates a fresh host installation identity. */
    suspend fun enable(
        pluginId: String,
        expectation: PluginPackageExpectation,
    ): PluginRuntimeStatus {
        requireRestored()
        require(isPluginId(pluginId) && expectation.pluginId == pluginId)
        return operationLock(pluginId).withLock {
            val previous = synchronized(stateLock) { installed[pluginId] }
                ?: throw PluginRuntimeManagerException("Plugin is not installed")
            if (previous.enabled && synchronized(stateLock) { active[pluginId]?.installationIdentity == previous.installationIdentity }) {
                return@withLock status(previous)
            }
            if (!expectationMatchesRecord(expectation, previous)) {
                throw PluginRuntimeManagerException("Trusted release does not match the installed plugin")
            }

            val verified = packageStager.verifyInstalledPackage(previous.packageDirectory, expectation)
            val identity = if (previous.enabled) previous.installationIdentity else {
                ToolInstallationIdentity(pluginId, UUID.randomUUID().toString())
            }
            var candidateRuntime: LoadedPluginRuntime? = null
            var committed = false
            try {
                val readyRuntime = loadCandidate(verified, identity, previous.installationId)
                candidateRuntime = readyRuntime
                currentCoroutineContext().ensureActive()
                val next = previous.copy(
                    installationIdentity = identity,
                    enabled = true,
                    expectation = expectation,
                    manifest = verified.manifest,
                    toolDefinitions = readyRuntime.registrations.map { it.source.definition },
                    cleanupPending = false,
                )
                val previousRuntime = withRetiringRuntime(synchronized(stateLock) { active[pluginId] }) {
                    if (identity != previous.installationIdentity || !previous.enabled) persistState(next)
                    val oldRuntime = synchronized(stateLock) {
                        val previousRuntime = active[pluginId]
                        installed[pluginId] = next
                        active[pluginId] = readyRuntime
                        rememberToolDefinitions(pluginId, readyRuntime.manifest.version, next.toolDefinitions)
                        previousRuntime
                    }
                    candidateRuntime = null
                    committed = true
                    oldRuntime
                }
                val cleanupPending = retirePrevious(previousRuntime, null)
                val final = if (cleanupPending) next.copy(cleanupPending = true) else next
                if (cleanupPending) synchronized(stateLock) { installed[pluginId] = final }
                status(final)
            } finally {
                if (!committed) candidateRuntime?.let { closeUncommittedRuntime(it) }
            }
        }
    }

    /** Removes authority before closing the runtime; the verified package and data stay installed. */
    suspend fun disable(pluginId: String): PluginRuntimeStatus {
        requireRestored()
        require(isPluginId(pluginId))
        return operationLock(pluginId).withLock {
            val previous = synchronized(stateLock) { installed[pluginId] }
                ?: throw PluginRuntimeManagerException("Plugin is not installed")
            if (!previous.enabled) return@withLock status(previous)

            val toolDefinitions = synchronized(stateLock) {
                active[pluginId]?.registrations?.map { it.source.definition }
                    ?.takeIf { it.isNotEmpty() }
                    ?: previous.toolDefinitions
            }
            val disabled = previous.copy(
                enabled = false,
                toolDefinitions = toolDefinitions,
                cleanupPending = false,
            )
            currentCoroutineContext().ensureActive()
            val previousRuntime = withRetiringRuntime(synchronized(stateLock) { active[pluginId] }) {
                persistState(disabled)
                synchronized(stateLock) {
                    installed[pluginId] = disabled
                    val previousRuntime = active.remove(pluginId)
                    rememberToolDefinitions(pluginId, disabled.version, disabled.toolDefinitions)
                    previousRuntime
                }
            }
            val cleanupPending = retirePrevious(previousRuntime, null)
            val final = if (cleanupPending) disabled.copy(cleanupPending = true) else disabled
            if (cleanupPending) synchronized(stateLock) { installed[pluginId] = final }
            status(final)
        }
    }

    /** Removes installation identity; callers choose whether plugin-owned business data is retained. */
    suspend fun uninstall(pluginId: String, deleteData: Boolean): Boolean {
        requireRestored()
        require(isPluginId(pluginId))
        return operationLock(pluginId).withLock {
            val previous = synchronized(stateLock) { installed[pluginId] } ?: return@withLock true
            currentCoroutineContext().ensureActive()
            val previousRuntime = withRetiringRuntime(synchronized(stateLock) { active[pluginId] }) {
                deletePersistedState(pluginId)
                synchronized(stateLock) {
                    installed.remove(pluginId)
                    active.remove(pluginId)
                }
            }
            var cleanupPending = retirePrevious(previousRuntime, previous)
            if (deleteData) {
                val deleted = withContext(NonCancellable + Dispatchers.IO) {
                    directoryCleaner.deleteInstallationData(pluginId, previous.installationId)
                }
                cleanupPending = cleanupPending || !deleted
            }
            !cleanupPending
        }
    }

    /** A fresh host-owned snapshot for the next Agent request. */
    fun activeRegistrations(): List<ToolRegistration> = synchronized(stateLock) {
        if (!isRestorationComplete) return@synchronized emptyList()
        active.values.filter { it.installationIdentity !in retiring }.flatMap { it.registrations }
    }

    fun isActive(identity: ToolInstallationIdentity): Boolean = synchronized(stateLock) {
        isRestorationComplete && identity !in retiring && active[identity.pluginId]?.installationIdentity == identity
    }

    fun instanceAvailability(identity: ToolInstallationIdentity): PluginInstanceAvailability = synchronized(stateLock) {
        if (!isRestorationComplete) return@synchronized PluginInstanceAvailability.RESTORING
        val record = installed[identity.pluginId]
        when {
            identity in retiring -> PluginInstanceAvailability.UNAVAILABLE
            record == null || !record.enabled || record.installationIdentity != identity ->
                PluginInstanceAvailability.INVALIDATED
            active[identity.pluginId]?.installationIdentity == identity -> PluginInstanceAvailability.ACTIVE
            else -> PluginInstanceAvailability.UNAVAILABLE
        }
    }

    /** Resolves exact plugin ownership and lifecycle state without consulting tool names. */
    override fun toolAccessState(identity: ToolInstallationIdentity): PluginToolAccessState = synchronized(stateLock) {
        if (!isRestorationComplete) return@synchronized PluginToolAccessState.RESTORING
        val record = installed[identity.pluginId] ?: return@synchronized PluginToolAccessState.UNINSTALLED
        when {
            identity in retiring -> PluginToolAccessState.UNAVAILABLE
            record.installationIdentity != identity -> PluginToolAccessState.REPLACED
            !record.enabled -> PluginToolAccessState.DISABLED
            active[identity.pluginId]?.installationIdentity == identity -> PluginToolAccessState.ACTIVE
            else -> PluginToolAccessState.UNAVAILABLE
        }
    }

    /** Rebuilds an exact-name catalog from active host-verified sources and retained lifecycle metadata. */
    override fun pluginToolDiscoverySnapshot(): List<PluginToolRuntimeSnapshot> = synchronized(stateLock) {
        if (!isRestorationComplete) return@synchronized emptyList()

        buildList {
            for (record in installed.values) {
                val runtime = active[record.pluginId]
                    ?.takeIf { it.installationIdentity == record.installationIdentity }
                val known = runtime?.let {
                    KnownToolDefinitions(
                        version = it.manifest.version,
                        definitions = it.registrations.map { registration -> registration.source.definition },
                    )
                } ?: lastKnownToolDefinitions[record.pluginId]
                    ?.takeIf { !record.enabled || it.version == record.version }
                    ?: record.toolDefinitions.takeIf { it.isNotEmpty() }
                        ?.let { KnownToolDefinitions(record.version, it) }
                    ?: continue
                val definitions = known.definitions
                if (definitions.isEmpty()) continue
                val availability = when {
                    known.version != record.version -> PluginToolAvailability.INSTALLATION_UNAVAILABLE
                    !record.enabled -> PluginToolAvailability.DISABLED
                    runtime != null -> PluginToolAvailability.AVAILABLE
                    else -> PluginToolAvailability.INSTALLATION_UNAVAILABLE
                }
                definitions.forEach { definition ->
                    add(
                        PluginToolRuntimeSnapshot(
                            definition = definition,
                            installationIdentity = record.installationIdentity,
                            availability = availability,
                        ),
                    )
                }
            }

            val installedPluginIds = installed.keys
            for ((pluginId, known) in lastKnownToolDefinitions) {
                if (pluginId in installedPluginIds) continue
                known.definitions.forEach { definition ->
                    add(
                        PluginToolRuntimeSnapshot(
                            definition = definition,
                            installationIdentity = null,
                            availability = PluginToolAvailability.UNINSTALLED,
                        ),
                    )
                }
            }
        }
    }

    /** Returns the loader-resolved private directory only while this exact instance is active. */
    fun activePluginDataDirectory(identity: ToolInstallationIdentity): File? = synchronized(stateLock) {
        val runtime = active[identity.pluginId]
            ?.takeIf { it.installationIdentity == identity && identity !in retiring }
            ?: return@synchronized null
        val directory = runtime.dataDirectory
        val canonical = runCatching { directory.canonicalFile }.getOrNull()
            ?: return@synchronized null
        val appFiles = appContext.filesDir.canonicalFile.toPath()
        val record = installed[identity.pluginId] ?: return@synchronized null
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath()) ||
            canonical.name != record.installationId || canonical.parentFile?.name != identity.pluginId ||
            !canonical.toPath().startsWith(appFiles)
        ) {
            null
        } else {
            canonical
        }
    }

    /** Returns the stable installed ID even while disabled, without granting runtime authority. */
    fun installedInstallationId(pluginId: String): String? = synchronized(stateLock) {
        if (!isRestorationComplete) return@synchronized null
        installed[pluginId]?.installationId
    }

    /** Stable only for this installation; a replacement or reinstall receives a new ID. */
    fun activeInstallationId(identity: ToolInstallationIdentity): String? = synchronized(stateLock) {
        val runtime = active[identity.pluginId]
        if (!isRestorationComplete || identity in retiring || runtime?.installationIdentity != identity) {
            return@synchronized null
        }
        installed[identity.pluginId]?.installationId
    }

    /** Resolves a persisted installation to its current runtime identity after revalidation. */
    fun activeIdentity(pluginId: String, installationId: String): ToolInstallationIdentity? = synchronized(stateLock) {
        if (!isRestorationComplete || installed[pluginId]?.installationId != installationId) return@synchronized null
        val identity = active[pluginId]?.installationIdentity ?: return@synchronized null
        identity.takeUnless { it in retiring }
    }

    /** Returns only the declaration captured from the current verified runtime. */
    override fun activeToolDeclaration(identity: ToolInstallationIdentity, toolId: String): PluginToolDeclaration? = synchronized(stateLock) {
        if (!isRestorationComplete || identity in retiring) return@synchronized null
        val runtime = active[identity.pluginId]?.takeIf { it.installationIdentity == identity } ?: return@synchronized null
        runtime.toolDeclarations[toolId]
    }

    /** Only field names and configured flags cross this boundary. */
    fun updateConfiguredKeys(identity: ToolInstallationIdentity, keys: Set<String>) {
        synchronized(stateLock) {
            active[identity.pluginId]?.takeIf { it.installationIdentity == identity && identity !in retiring }
                ?.configuredKeys = keys.toSet()
        }
    }

    override fun isToolConfigured(identity: ToolInstallationIdentity, toolId: String): Boolean = synchronized(stateLock) {
        if (!isRestorationComplete || identity in retiring) return@synchronized false
        val runtime = active[identity.pluginId]?.takeIf { it.installationIdentity == identity } ?: return@synchronized false
        val declaration = runtime.toolDeclarations[toolId] ?: return@synchronized false
        runtime.configuredKeys.containsAll(declaration.configurationKeys)
    }

    override fun isPlatformInstallation(identity: ToolInstallationIdentity): Boolean = synchronized(stateLock) {
        isRestorationComplete && identity !in retiring &&
            active[identity.pluginId]?.takeIf { it.installationIdentity == identity }?.pluginHandle is PlatformPluginHandle
    }

    /** The account grant belongs to this installed package and authenticated account. */
    override fun activePlatformPermissionScope(identity: ToolInstallationIdentity): ToolPermissionAccountScope? = synchronized(stateLock) {
        if (!isRestorationComplete || identity in retiring) return@synchronized null
        val runtime = active[identity.pluginId]?.takeIf { it.installationIdentity == identity } ?: return@synchronized null
        val platform = runtime.pluginHandle as? PlatformPluginHandle ?: return@synchronized null
        val state = platform.state.value
        val account = state.accountId?.takeIf { it.isNotBlank() } ?: return@synchronized null
        val installation = installed[identity.pluginId]?.installationId ?: return@synchronized null
        if (state.phase != PlatformRuntimePhase.CONNECTED) return@synchronized null
        ToolPermissionAccountScope(identity.pluginId, installation, account)
    }

    fun statusSnapshot(): List<PluginRuntimeStatus> = synchronized(stateLock) {
        installed.values.map(::statusLocked)
    }

    /** Read live platform state without waiting on the lock used by platform I/O. */
    internal fun activePlatformHandleSnapshot(identity: ToolInstallationIdentity): PlatformPluginHandle? = synchronized(stateLock) {
        if (!isRestorationComplete || identity in retiring) return@synchronized null
        val runtime = active[identity.pluginId]?.takeIf { it.installationIdentity == identity }
        runtime?.pluginHandle as? PlatformPluginHandle
    }

    /** Serializes a feature-specific action against disable, replacement and uninstall. */
    suspend fun <T : PluginHandle, Result> withActivePluginHandle(
        pluginId: String,
        installationIdentity: ToolInstallationIdentity,
        handleType: Class<T>,
        action: suspend (T) -> Result,
    ): Result? {
        if (!isRestorationComplete || pluginId != installationIdentity.pluginId) return null
        if (synchronized(stateLock) { installationIdentity in retiring }) return null
        return handleLock(pluginId).withLock {
            val runtime = synchronized(stateLock) {
                active[pluginId]?.takeIf { it.installationIdentity == installationIdentity && installationIdentity !in retiring }
            } ?: return@withLock null
            if (!handleType.isInstance(runtime.pluginHandle)) return@withLock null
            val handle = handleType.cast(runtime.pluginHandle) ?: return@withLock null
            action(handle)
        }
    }

    private suspend fun <T> withRetiringRuntime(runtime: LoadedPluginRuntime?, action: suspend () -> T): T {
        val identity = runtime?.installationIdentity
        if (identity == null) {
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) { action() }
        }
        synchronized(stateLock) { retiring.add(identity) }
        try {
            // Drain existing actions. New callbacks see the marker and return without waiting for stop.
            handleLock(identity.pluginId).withLock { }
            stopPlatformBeforeRetirement(runtime)
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) { action() }
        } finally {
            synchronized(stateLock) { retiring.remove(identity) }
        }
    }

    private suspend fun loadCandidate(
        verifiedPackage: StagedPluginPackage,
        identity: ToolInstallationIdentity,
        installationId: String,
    ): LoadedPluginRuntime {
        val pending = AtomicReference<LoadedPluginRuntime?>(null)
        try {
            val runtime = withContext(Dispatchers.IO) {
                runtimeLoader.prepare(verifiedPackage, identity, installationId).also { candidate ->
                    pending.set(candidate)
                    val handle = candidate.pluginHandle as? PluginConfigurationHandle
                    if (handle != null) {
                        candidate.configuredKeys = try {
                            configuredFieldNames(handle.configuration())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptySet()
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            pending.set(null)
            return runtime
        } catch (failure: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    pending.getAndSet(null)?.close()
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            throw failure
        }
    }

    private suspend fun retirePrevious(
        runtime: LoadedPluginRuntime?,
        record: InstalledPlugin?,
    ): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        if (runtime != null) {
            try {
                runtime.close()
            } catch (_: Exception) {
                return@withContext true
            }
        }
        if (record != null && !directoryCleaner.deletePackage(record.pluginId, record.packageId, record.packageDirectory)) {
            return@withContext true
        }
        false
    }

    /** The per-plugin operation lock stays held until the live platform confirms its stop. */
    private suspend fun stopPlatformBeforeRetirement(runtime: LoadedPluginRuntime?) {
        val platform = runtime?.pluginHandle as? PlatformPluginHandle ?: return
        withContext(Dispatchers.IO) {
            try {
                if (platform.state.value.phase != PlatformRuntimePhase.STOPPED) platform.stop()
                if (platform.state.value.phase != PlatformRuntimePhase.STOPPED) {
                    throw PluginPlatformStopException()
                }
            } catch (failure: PluginPlatformStopException) {
                throw failure
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw PluginPlatformStopException(failure)
            }
        }
    }

    private suspend fun closeUncommittedRuntime(runtime: LoadedPluginRuntime) {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { runtime.close() }
        }
    }

    private suspend fun persistState(record: InstalledPlugin) {
        withContext(NonCancellable + Dispatchers.IO) {
            val stateDirectory = stateDirectoryOnIo()
            val destination = File(stateDirectory, "${record.pluginId}$STATE_EXTENSION")
            val temporary = File(stateDirectory, "${record.pluginId}-${UUID.randomUUID()}$TEMP_EXTENSION")
            val values = Properties().apply {
                setProperty("formatVersion", STATE_FORMAT_VERSION.toString())
                setProperty("pluginId", record.pluginId)
                setProperty("publisherId", record.publisherId)
                setProperty("version", record.version)
                setProperty("packageId", record.packageId)
                setProperty("installationId", record.installationId)
                setProperty("instanceId", record.installationIdentity.instanceId)
                setProperty("enabled", record.enabled.toString())
                val toolDefinitions = encodeToolDefinitions(record.toolDefinitions)
                if (toolDefinitions.isNotEmpty()) setProperty("toolDefinitions", toolDefinitions)
            }
            try {
                FileOutputStream(temporary).use { values.store(it, null) }
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (failure: Exception) {
                temporary.delete()
                throw PluginRuntimeManagerException("Plugin install state could not be saved", failure)
            }
        }
    }

    private suspend fun deletePersistedState(pluginId: String) {
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                Files.deleteIfExists(File(stateDirectoryOnIo(), "$pluginId$STATE_EXTENSION").toPath())
            } catch (failure: Exception) {
                throw PluginRuntimeManagerException("Plugin install state could not be removed", failure)
            }
        }
    }

    private suspend fun readPersistedState(): List<InstalledPlugin> = withContext(Dispatchers.IO) {
        val directory = stateDirectoryOnIo()
        if (!directory.exists()) return@withContext emptyList()
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath())) {
            throw PluginRuntimeManagerException("Plugin state directory is invalid")
        }
        val stateFiles = directory.listFiles()?.filter { file ->
            file.isFile && !Files.isSymbolicLink(file.toPath()) && file.name.endsWith(STATE_EXTENSION)
        }.orEmpty()
        stateFiles.mapNotNull { file ->
            if (file.length() > MAX_STATE_FILE_BYTES) return@mapNotNull null
            val properties = Properties()
            try {
                FileInputStream(file).use(properties::load)
                val pluginId = properties.getProperty("pluginId") ?: return@mapNotNull null
                val publisherId = properties.getProperty("publisherId") ?: return@mapNotNull null
                val version = properties.getProperty("version") ?: return@mapNotNull null
                val packageId = properties.getProperty("packageId") ?: return@mapNotNull null
                val installationId = properties.getProperty("installationId") ?: packageId
                val instanceId = properties.getProperty("instanceId") ?: return@mapNotNull null
                val enabled = properties.getProperty("enabled")?.toBooleanStrictOrNull() ?: return@mapNotNull null
                if (properties.getProperty("formatVersion") != STATE_FORMAT_VERSION.toString() ||
                    !isPluginId(pluginId) || file.name != "$pluginId$STATE_EXTENSION" ||
                    !IDENTIFIER_PATTERN.matches(publisherId) || !TOKEN_PATTERN.matches(version) ||
                    !UUID_PATTERN.matches(packageId) || !UUID_PATTERN.matches(installationId) || !UUID_PATTERN.matches(instanceId)
                ) {
                    return@mapNotNull null
                }
                InstalledPlugin(
                    pluginId = pluginId,
                    publisherId = publisherId,
                    version = version,
                    packageId = packageId,
                    installationId = installationId,
                    installationIdentity = ToolInstallationIdentity(pluginId, instanceId),
                    packageDirectory = installedPackageDirectoryOnIo(pluginId, packageId),
                    enabled = enabled,
                    expectation = null,
                    manifest = null,
                    toolDefinitions = decodeToolDefinitions(properties.getProperty("toolDefinitions")),
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun moveStagedPackage(stageDirectory: File, destination: File) {
        withContext(Dispatchers.IO) {
            ensureDirectory(destination.parentFile ?: throw IOException())
            if (destination.exists()) throw PluginRuntimeManagerException("Plugin package instance path already exists")
            Files.move(stageDirectory.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private suspend fun installedPackageDirectory(pluginId: String, packageId: String): File =
        withContext(Dispatchers.IO) { installedPackageDirectoryOnIo(pluginId, packageId) }

    private fun installedPackageDirectoryOnIo(pluginId: String, packageId: String): File {
        val installedRoot = File(appContext.filesDir, "$PACKAGE_ROOT_NAME/$INSTALLED_DIRECTORY_NAME")
        val pluginDirectory = File(installedRoot, pluginId)
        ensureDirectory(pluginDirectory)
        val directory = File(pluginDirectory, packageId).canonicalFile
        if (!directory.toPath().startsWith(installedRoot.canonicalFile.toPath())) {
            throw PluginRuntimeManagerException("Plugin package path escapes private storage")
        }
        return directory
    }

    private fun stateDirectoryOnIo(): File {
        val directory = File(appContext.filesDir, "$PACKAGE_ROOT_NAME/$STATE_DIRECTORY_NAME")
        ensureDirectory(directory)
        return directory.canonicalFile
    }

    private fun ensureDirectory(directory: File) {
        val appFiles = appContext.filesDir.canonicalFile
        val target = directory.absoluteFile
        if (!target.exists() && !target.mkdirs() && !target.isDirectory) {
            throw IOException("Unable to create App-private plugin directory")
        }
        if (!target.isDirectory || Files.isSymbolicLink(target.toPath()) ||
            !target.canonicalFile.toPath().startsWith(appFiles.toPath())
        ) {
            throw PluginRuntimeManagerException("Plugin path escapes App-private storage")
        }
    }

    private fun status(record: InstalledPlugin): PluginRuntimeStatus = synchronized(stateLock) {
        statusLocked(record)
    }

    private fun statusLocked(record: InstalledPlugin): PluginRuntimeStatus {
        val availability = when {
            !isRestorationComplete -> PluginInstanceAvailability.RESTORING
            !record.enabled -> PluginInstanceAvailability.INVALIDATED
            active[record.pluginId]?.installationIdentity == record.installationIdentity ->
                PluginInstanceAvailability.ACTIVE
            else -> PluginInstanceAvailability.UNAVAILABLE
        }
        return PluginRuntimeStatus(
            pluginId = record.pluginId,
            publisherId = record.publisherId,
            version = record.version,
            enabled = record.enabled,
            installationIdentity = record.installationIdentity,
            availability = availability,
            cleanupPending = record.cleanupPending,
        )
    }

    private fun expectationMatchesRecord(expectation: PluginPackageExpectation, record: InstalledPlugin): Boolean =
        expectation.pluginId == record.pluginId &&
            expectation.publisherId == record.publisherId &&
            expectation.version == record.version &&
            expectation.hostApi == OfficialPluginDistributionConfiguration.CURRENT_HOST_API

    private fun rememberToolDefinitions(pluginId: String, version: String, definitions: List<ToolDefinition>) {
        if (definitions.isEmpty()) {
            lastKnownToolDefinitions.remove(pluginId)
        } else {
            lastKnownToolDefinitions[pluginId] = KnownToolDefinitions(version, definitions)
        }
    }

    private fun encodeToolDefinitions(definitions: List<ToolDefinition>): String {
        if (definitions.isEmpty() || definitions.size > MAX_DISCOVERY_TOOL_COUNT) return ""
        val encoded = JSONArray().apply {
            definitions.forEach { definition ->
                put(
                    JSONObject()
                        .put("id", definition.id)
                        .put("name", definition.name)
                        .put("description", definition.description)
                        .put("schema", definition.parametersJsonSchema)
                        .put("scopes", JSONArray().apply {
                            definition.scopes.forEach { scope -> put(scope.name) }
                        }),
                )
            }
        }.toString()
        return encoded.takeIf {
            it.toByteArray(Charsets.UTF_8).size <= MAX_DISCOVERY_METADATA_BYTES
        }.orEmpty()
    }

    private fun decodeToolDefinitions(encoded: String?): List<ToolDefinition> {
        if (encoded.isNullOrEmpty() ||
            encoded.toByteArray(Charsets.UTF_8).size > MAX_DISCOVERY_METADATA_BYTES
        ) {
            return emptyList()
        }
        return runCatching {
            val values = JSONArray(encoded)
            if (values.length() !in 1..MAX_DISCOVERY_TOOL_COUNT) return emptyList()
            buildList {
                for (index in 0 until values.length()) {
                    val value = values.getJSONObject(index)
                    val scopesJson = value.getJSONArray("scopes")
                    val scopes = buildSet {
                        for (scopeIndex in 0 until scopesJson.length()) {
                            add(ToolScope.valueOf(scopesJson.getString(scopeIndex)))
                        }
                    }
                    val definition = ToolDefinition(
                        id = value.getString("id"),
                        name = value.getString("name"),
                        description = value.getString("description"),
                        parametersJsonSchema = value.getString("schema"),
                        scopes = scopes,
                    )
                    require(definition.id.isNotBlank() && definition.name.isNotBlank() && scopes.isNotEmpty())
                    require(definition.name.length <= MAX_TOOL_NAME_CHARACTERS)
                    require(definition.description.length <= MAX_TOOL_DESCRIPTION_CHARACTERS)
                    require(definition.parametersJsonSchema.length <= MAX_TOOL_SCHEMA_CHARACTERS)
                    add(definition)
                }
            }.takeIf { definitions ->
                definitions.map(ToolDefinition::id).distinct().size == definitions.size
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun operationLock(pluginId: String): Mutex = operationLocks.computeIfAbsent(pluginId) { Mutex() }

    private fun handleLock(pluginId: String): Mutex = handleLocks.computeIfAbsent(pluginId) { Mutex() }

    private fun requireRestored() {
        check(isRestorationComplete) { "Plugin runtime restoration has not completed" }
    }

    private fun isPluginId(value: String): Boolean = PLUGIN_ID_PATTERN.matches(value)

    private data class InstalledPlugin(
        val pluginId: String,
        val publisherId: String,
        val version: String,
        val packageId: String,
        val installationId: String,
        val installationIdentity: ToolInstallationIdentity,
        val packageDirectory: File,
        val enabled: Boolean,
        val expectation: PluginPackageExpectation?,
        val manifest: PluginPackageManifest?,
        val toolDefinitions: List<ToolDefinition> = emptyList(),
        val cleanupPending: Boolean = false,
    )

    private data class KnownToolDefinitions(
        val version: String,
        val definitions: List<ToolDefinition>,
    )

    private companion object {
        const val PACKAGE_ROOT_NAME = "plugin-packages"
        const val INSTALLED_DIRECTORY_NAME = "installed"
        const val DATA_DIRECTORY_NAME = "data"
        const val STATE_DIRECTORY_NAME = "state"
        const val STATE_EXTENSION = ".properties"
        const val TEMP_EXTENSION = ".tmp"
        const val STATE_FORMAT_VERSION = 1
        const val MAX_STATE_FILE_BYTES = 384 * 1024L
        const val MAX_DISCOVERY_METADATA_BYTES = 48 * 1024
        const val MAX_DISCOVERY_TOOL_COUNT = 64
        const val MAX_TOOL_NAME_CHARACTERS = 128
        const val MAX_TOOL_DESCRIPTION_CHARACTERS = 2_048
        const val MAX_TOOL_SCHEMA_CHARACTERS = 16_384
        val PLUGIN_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        val IDENTIFIER_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        val TOKEN_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}")
        val UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}

internal class PluginRuntimeManagerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class PluginPlatformStopException(cause: Throwable? = null) :
    Exception("Platform resources could not be confirmed stopped", cause)
