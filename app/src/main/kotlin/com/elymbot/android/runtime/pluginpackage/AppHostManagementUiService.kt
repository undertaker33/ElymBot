package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.Intent
import android.os.Build
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.ArtifactTransferProgress
import com.elymbot.android.ui.AppUpdateCandidate
import com.elymbot.android.ui.AppUpdateInstallFailure
import com.elymbot.android.ui.AppUpdateInstallResult
import com.elymbot.android.ui.AppUpdateInstallTicket
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.AppUpdateUiFailure
import com.elymbot.android.ui.AppUpdateUiStatus
import com.elymbot.android.ui.InstalledPluginSummary
import com.elymbot.android.ui.PluginDistributionFailure
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginManagementFailure
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.ui.PluginTrustConfigurationFailure
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App-owned workflows for trusted plugin distribution and user-confirmed APK installation. */
internal class AppHostManagementUiService(
    context: Context,
    private val runtimeManager: PluginRuntimeManager,
    private val configurationLoad: OfficialPluginDistributionConfigurationLoad,
    private val distributionRepository: OfficialPluginDistributionRepository,
    private val appUpdateService: OfficialAppUpdateService,
    scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val stateLock = Any()
    private val updateCheckLock = Mutex()
    private val directoryLock = Mutex()
    private val pluginManagementPublishLock = Mutex()
    private val activePluginInstallIds = mutableSetOf<String>()
    private val activePluginTransferProgress = mutableMapOf<PluginReleaseReference, ArtifactTransferProgress>()
    private val updateOffers = mutableMapOf<String, AppUpdateOffer>()
    private val verifiedUpdates = mutableMapOf<String, VerifiedAppUpdateApk>()
    private val updateTickets = appContext.getSharedPreferences(UPDATE_TICKETS_PREFERENCES, Context.MODE_PRIVATE)
    private var directorySnapshot: PluginDirectorySnapshot? = null
    private var completedUpdateCheck = false
    private var appUpdateDownloadOwner: String? = null

    private val mutablePluginManagement = MutableStateFlow(initialPluginManagementState())
    val pluginManagement: StateFlow<PluginManagementState> = mutablePluginManagement.asStateFlow()

    private val mutableAppUpdate = MutableStateFlow(AppUpdateState())
    val appUpdate: StateFlow<AppUpdateState> = mutableAppUpdate.asStateFlow()

    val catalogTool: ToolSource = OfficialPluginCatalogToolSource(pluginManagement) {
        refreshPluginDirectory()
    }

    init {
        scope.launch { checkForAppUpdate(forceRefresh = false) }
        if (configurationLoad is OfficialPluginDistributionConfigurationLoad.Ready) {
            scope.launch { refreshPluginDirectory(forceRefresh = false) }
        }
    }

    suspend fun restorePlugins() {
        try {
            runtimeManager.restore(distributionRepository::resolveExpectation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An unavailable optional package must not prevent the base App database from opening.
        } finally {
            publishPluginManagementState()
        }
    }

    suspend fun refreshPluginDirectory(forceRefresh: Boolean = true) {
        directoryLock.withLock {
            val refreshed = distributionRepository.refreshPluginDirectory(forceRefresh)
            synchronized(stateLock) { directorySnapshot = refreshed }
            publishPluginManagementState()
        }
    }

    suspend fun installPlugin(reference: PluginReleaseReference): PluginManagementActionResult {
        if (!runtimeManager.isRestorationComplete) {
            return PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)
        }
        val packageReference = reference.toPackageReference()
        val expectation = when (val resolved = distributionRepository.resolveInstallExpectation(packageReference)) {
            is PluginInstallExpectationResolution.Ready -> resolved.expectation
            PluginInstallExpectationResolution.Incompatible ->
                return PluginManagementActionResult.Rejected(PluginManagementFailure.IncompatibleRelease)
            PluginInstallExpectationResolution.NotFound ->
                return PluginManagementActionResult.Rejected(PluginManagementFailure.ReleaseNotVerified)
        }
        if (!startPluginTransfer(reference)) {
            return PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed)
        }
        var latestProgress = ArtifactTransferProgress(
            phase = ArtifactTransferPhase.Downloading,
            downloadedBytes = 0,
            totalBytes = null,
        )
        val result = try {
            distributionRepository.downloadPlugin(packageReference) { progress ->
                latestProgress = progress
                publishPluginTransferProgress(reference, progress)
            }.use { download ->
                latestProgress = latestProgress.copy(phase = ArtifactTransferPhase.Installing)
                publishPluginTransferProgress(reference, latestProgress)
                runtimeManager.install(download.packageFile, expectation)
            }
            PluginManagementActionResult.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed)
        } finally {
            finishPluginTransfer(reference)
        }
        publishPluginManagementState()
        return result
    }

    suspend fun enablePlugin(pluginId: String): PluginManagementActionResult {
        val installed = runtimeManager.statusSnapshot().singleOrNull { it.pluginId == pluginId }
            ?: return PluginManagementActionResult.Rejected(PluginManagementFailure.PluginNotInstalled)
        val expectation = distributionRepository.resolveExpectation(
            PluginPackageReference(installed.pluginId, installed.publisherId, installed.version),
        ) ?: return PluginManagementActionResult.Rejected(PluginManagementFailure.ReleaseNotVerified)
        return try {
            runtimeManager.enable(pluginId, expectation)
            publishPluginManagementState()
            PluginManagementActionResult.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            publishPluginManagementState()
            PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)
        }
    }

    suspend fun disablePlugin(pluginId: String): PluginManagementActionResult = try {
        runtimeManager.disable(pluginId)
        publishPluginManagementState()
        PluginManagementActionResult.Completed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: PluginPlatformStopException) {
        publishPluginManagementState()
        PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)
    } catch (_: Exception) {
        PluginManagementActionResult.Rejected(PluginManagementFailure.PluginNotInstalled)
    }

    suspend fun uninstallPlugin(
        pluginId: String,
        deleteData: Boolean,
    ): PluginManagementActionResult = try {
        val cleaned = runtimeManager.uninstall(pluginId, deleteData)
        publishPluginManagementState()
        if (cleaned) PluginManagementActionResult.Completed
        else PluginManagementActionResult.Rejected(PluginManagementFailure.UninstallCleanupPending)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: PluginPlatformStopException) {
        publishPluginManagementState()
        PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)
    } catch (_: Exception) {
        PluginManagementActionResult.Rejected(PluginManagementFailure.PluginNotInstalled)
    }

    suspend fun checkForAppUpdate(forceRefresh: Boolean) {
        updateCheckLock.withLock {
            if (completedUpdateCheck && !forceRefresh) return
            mutableAppUpdate.value = AppUpdateState()
            updateOffers.clear()
            val snapshot = appUpdateService.checkForUpdate(forceRefresh)
            val candidate = snapshot.availableUpdate?.let { offer ->
                val id = UUID.randomUUID().toString()
                updateOffers[id] = offer
                AppUpdateCandidate(id, offer.versionCode, offer.versionName)
            }
            mutableAppUpdate.value = snapshot.toUiState(candidate)
            completedUpdateCheck = true
        }
    }

    fun canRequestAppUpdateInstall(): Boolean = appUpdateService.hasInstallerPermission(appContext)

    fun appUpdatePermissionSettingsIntent(): Intent = appUpdateService.installerPermissionSettingsIntent(appContext)

    suspend fun prepareAppUpdateInstall(offerId: String): AppUpdateInstallResult {
        if (!canRequestAppUpdateInstall()) return AppUpdateInstallResult.InstallerPermissionRequired
        val claimed = synchronized(stateLock) {
            if (appUpdateDownloadOwner != null) {
                false
            } else {
                appUpdateDownloadOwner = offerId
                true
            }
        }
        if (!claimed) return AppUpdateInstallResult.Rejected(AppUpdateInstallFailure.DownloadFailed)

        return try {
            updateCheckLock.withLock {
                val offer = updateOffers[offerId]
                    ?: return@withLock AppUpdateInstallResult.Rejected(AppUpdateInstallFailure.OfferExpired)
                publishAppUpdateTransferProgress(
                    offerId,
                    ArtifactTransferProgress(
                        phase = ArtifactTransferPhase.Downloading,
                        downloadedBytes = 0,
                        totalBytes = offer.downloadSize.takeIf { it > 0 },
                    ),
                )
                var verified: VerifiedAppUpdateApk? = null
                try {
                    val downloaded = appUpdateService.downloadAndVerify(offer) { progress ->
                        publishAppUpdateTransferProgress(offerId, progress)
                    }
                    verified = downloaded
                    val ticketId = UUID.randomUUID().toString()
                    val intent = appUpdateService.installerIntent(appContext, downloaded)
                    synchronized(stateLock) { verifiedUpdates[ticketId] = downloaded }
                    updateTickets.edit()
                        .putString(ticketId, "${downloaded.versionCode}|${downloaded.packageFile.name}")
                        .commit()
                    AppUpdateInstallResult.Ready(
                        AppUpdateInstallTicket(ticketId, intent, downloaded.versionCode, downloaded.versionName),
                    )
                } catch (cancelled: CancellationException) {
                    verified?.close()
                    throw cancelled
                } catch (_: Exception) {
                    verified?.close()
                    AppUpdateInstallResult.Rejected(AppUpdateInstallFailure.DownloadFailed)
                }
            }
        } finally {
            finishAppUpdateTransfer(offerId)
        }
    }

    suspend fun finishAppUpdateInstall(ticketId: String) {
        val expectedVersionCode = withContext(Dispatchers.IO) {
            val verified = synchronized(stateLock) { verifiedUpdates.remove(ticketId) }
            val ticketRecord = updateTickets.getString(ticketId, null)
            val expectedVersion = verified?.versionCode
                ?: ticketRecord?.substringBefore('|')?.toLongOrNull()
            verified?.close() ?: deleteTicketFile(ticketId)
            updateTickets.edit().remove(ticketId).apply()
            expectedVersion
        }
        val installed = withContext(Dispatchers.IO) { readInstalledAppVersion() }

        updateCheckLock.withLock {
            val updatedState = appUpdateStateAfterInstall(
                current = mutableAppUpdate.value,
                ticketVersionCode = expectedVersionCode,
                installedVersionCode = installed?.versionCode,
                installedVersionName = installed?.versionName,
            ) ?: return@withLock
            updateOffers.clear()
            mutableAppUpdate.value = updatedState
            completedUpdateCheck = true
        }
    }

    private suspend fun publishPluginManagementState() = pluginManagementPublishLock.withLock {
        val restorationComplete = runtimeManager.isRestorationComplete
        val installed = runtimeManager.statusSnapshot().map { status ->
            InstalledPluginSummary(
                pluginId = status.pluginId,
                publisherId = status.publisherId,
                version = status.version,
                enabled = status.enabled,
                availability = status.availability.toUiAvailability(),
                cleanupPending = status.cleanupPending,
                isActivePlatform = status.availability == PluginInstanceAvailability.ACTIVE &&
                    runtimeManager.isPlatformInstallation(status.installationIdentity),
            )
        }
        val snapshot = synchronized(stateLock) { directorySnapshot }
        val releases = snapshot?.releases.orEmpty().map { release ->
            PluginReleaseOption(
                reference = PluginReleaseReference(release.pluginId, release.publisherId, release.version),
                compatible = release.compatible,
                minHostVersionCode = release.minHostVersionCode,
                minHostVersionName = release.minHostVersionName,
                requiresHostUpdate = release.requiresHostUpdate,
                packageSizeBytes = release.packageSizeBytes,
            )
        }
        val installedWithUpdates = findAvailablePluginUpdates(
            installed = installed,
            releases = releases,
            trustConfigurationReady = configurationLoad is OfficialPluginDistributionConfigurationLoad.Ready,
        )
        synchronized(stateLock) {
            mutablePluginManagement.value = mutablePluginManagement.value.copy(
                restorationComplete = restorationComplete,
                directoryStatus = snapshot?.status?.toUiStatus()
                    ?: initialDirectoryStatus(configurationLoad),
                directoryFailure = snapshot?.failure?.toUiFailure(),
                usingLastGoodDirectory = snapshot?.usingLastGoodDirectory ?: false,
                releases = releases,
                installed = installedWithUpdates,
                transferProgress = activePluginTransferProgress.toMap(),
            )
        }
    }

    private fun startPluginTransfer(reference: PluginReleaseReference): Boolean = synchronized(stateLock) {
        if (!activePluginInstallIds.add(reference.pluginId)) return@synchronized false
        activePluginTransferProgress[reference] = ArtifactTransferProgress(
            phase = ArtifactTransferPhase.Downloading,
            downloadedBytes = 0,
            totalBytes = null,
        )
        mutablePluginManagement.value = mutablePluginManagement.value.copy(
            transferProgress = activePluginTransferProgress.toMap(),
        )
        true
    }

    private fun publishPluginTransferProgress(
        reference: PluginReleaseReference,
        progress: ArtifactTransferProgress,
    ) {
        synchronized(stateLock) {
            if (reference !in activePluginTransferProgress) return
            activePluginTransferProgress[reference] = progress
            mutablePluginManagement.value = mutablePluginManagement.value.copy(
                transferProgress = activePluginTransferProgress.toMap(),
            )
        }
    }

    private fun finishPluginTransfer(reference: PluginReleaseReference) {
        synchronized(stateLock) {
            activePluginInstallIds.remove(reference.pluginId)
            activePluginTransferProgress.remove(reference)
            mutablePluginManagement.value = mutablePluginManagement.value.copy(
                transferProgress = activePluginTransferProgress.toMap(),
            )
        }
    }

    private fun publishAppUpdateTransferProgress(offerId: String, progress: ArtifactTransferProgress) {
        synchronized(stateLock) {
            if (appUpdateDownloadOwner != offerId) return
            mutableAppUpdate.value = mutableAppUpdate.value.copy(transferProgress = progress)
        }
    }

    private fun finishAppUpdateTransfer(offerId: String) {
        synchronized(stateLock) {
            if (appUpdateDownloadOwner != offerId) return
            appUpdateDownloadOwner = null
            mutableAppUpdate.value = mutableAppUpdate.value.copy(transferProgress = null)
        }
    }

    private fun initialPluginManagementState(): PluginManagementState {
        val trustStatus: PluginTrustConfigurationStatus
        val trustFailure: PluginTrustConfigurationFailure?
        when (val result = configurationLoad) {
            OfficialPluginDistributionConfigurationLoad.NotConfigured -> {
                trustStatus = PluginTrustConfigurationStatus.NotConfigured
                trustFailure = null
            }
            is OfficialPluginDistributionConfigurationLoad.Ready -> {
                trustStatus = PluginTrustConfigurationStatus.Ready
                trustFailure = null
            }
            is OfficialPluginDistributionConfigurationLoad.Invalid -> {
                trustStatus = PluginTrustConfigurationStatus.Invalid
                trustFailure = result.failure.toUiFailure()
            }
        }
        return PluginManagementState(
            trustConfigurationStatus = trustStatus,
            trustConfigurationFailure = trustFailure,
            restorationComplete = runtimeManager.isRestorationComplete,
            directoryStatus = initialDirectoryStatus(configurationLoad),
        )
    }

    private fun deleteTicketFile(ticketId: String) {
        if (!UUID_PATTERN.matches(ticketId)) return
        val record = updateTickets.getString(ticketId, null) ?: return
        val fileName = record.substringAfter('|', "")
        if (!UPDATE_FILE_PATTERN.matches(fileName)) return
        val cacheRoot = appContext.cacheDir.canonicalFile.toPath()
        val updateRoot = File(appContext.cacheDir, UPDATE_DIRECTORY).canonicalFile
        if (!updateRoot.toPath().startsWith(cacheRoot)) return
        val file = File(updateRoot, fileName).canonicalFile
        if (file.parentFile == updateRoot) file.delete()
    }

    private fun readInstalledAppVersion(): InstalledAppVersion? = try {
        @Suppress("DEPRECATION")
        val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        InstalledAppVersion(versionCode, packageInfo.versionName.orEmpty())
    } catch (_: Exception) {
        null
    }

    private fun PluginInstanceAvailability.toUiAvailability(): PluginRuntimeAvailability = when (this) {
        PluginInstanceAvailability.RESTORING -> PluginRuntimeAvailability.Restoring
        PluginInstanceAvailability.ACTIVE -> PluginRuntimeAvailability.Active
        PluginInstanceAvailability.UNAVAILABLE -> PluginRuntimeAvailability.Unavailable
        PluginInstanceAvailability.INVALIDATED -> PluginRuntimeAvailability.Disabled
    }

    private fun PluginDirectoryStatus.toUiStatus(): PluginDistributionStatus = when (this) {
        PluginDirectoryStatus.NOT_CONFIGURED -> PluginDistributionStatus.NotConfigured
        PluginDirectoryStatus.READY -> PluginDistributionStatus.Ready
        PluginDirectoryStatus.DIRECTORY_MISSING -> PluginDistributionStatus.DirectoryMissing
        PluginDirectoryStatus.NETWORK_ERROR -> PluginDistributionStatus.NetworkError
        PluginDirectoryStatus.INVALID_DIRECTORY -> PluginDistributionStatus.InvalidDirectory
    }

    private fun PluginDirectoryFailure.toUiFailure(): PluginDistributionFailure = when (this) {
        PluginDirectoryFailure.TRANSFER -> PluginDistributionFailure.Transfer
        PluginDirectoryFailure.INVALID_METADATA -> PluginDistributionFailure.InvalidMetadata
        PluginDirectoryFailure.PRIVATE_STORAGE -> PluginDistributionFailure.PrivateStorage
        PluginDirectoryFailure.INTERNAL -> PluginDistributionFailure.Internal
    }

    private fun OfficialPluginDistributionConfigurationLoad.Failure.toUiFailure(): PluginTrustConfigurationFailure = when (this) {
        OfficialPluginDistributionConfigurationLoad.Failure.EMPTY_KEY -> PluginTrustConfigurationFailure.EmptyKey
        OfficialPluginDistributionConfigurationLoad.Failure.KEY_TOO_LARGE -> PluginTrustConfigurationFailure.KeyTooLarge
        OfficialPluginDistributionConfigurationLoad.Failure.INVALID_RSA_KEY -> PluginTrustConfigurationFailure.InvalidRsaKey
        OfficialPluginDistributionConfigurationLoad.Failure.UNSUPPORTED_ABI -> PluginTrustConfigurationFailure.UnsupportedAbi
        OfficialPluginDistributionConfigurationLoad.Failure.READ_FAILED -> PluginTrustConfigurationFailure.ReadFailed
    }

    private fun AppUpdateSnapshot.toUiState(candidate: AppUpdateCandidate?): AppUpdateState = AppUpdateState(
        status = when (status) {
            AppUpdateStatus.UP_TO_DATE -> AppUpdateUiStatus.UpToDate
            AppUpdateStatus.UPDATE_AVAILABLE -> AppUpdateUiStatus.UpdateAvailable
            AppUpdateStatus.METADATA_MISSING -> AppUpdateUiStatus.MetadataMissing
            AppUpdateStatus.NETWORK_ERROR -> AppUpdateUiStatus.NetworkError
            AppUpdateStatus.INVALID_RELEASE -> AppUpdateUiStatus.InvalidRelease
            AppUpdateStatus.INCOMPATIBLE_PACKAGE -> AppUpdateUiStatus.IncompatiblePackage
            AppUpdateStatus.INCOMPATIBLE_INSTALLATION -> AppUpdateUiStatus.IncompatibleInstallation
        },
        installedVersionCode = installedVersionCode,
        installedVersionName = installedVersionName,
        availableUpdate = candidate,
        failure = failure?.let {
            when (it) {
                AppUpdateFailure.NETWORK -> AppUpdateUiFailure.Network
                AppUpdateFailure.RELEASE_METADATA -> AppUpdateUiFailure.ReleaseMetadata
                AppUpdateFailure.RELEASE_ASSET_DIGEST -> AppUpdateUiFailure.ReleaseAssetDigest
                AppUpdateFailure.INSTALLED_PACKAGE -> AppUpdateUiFailure.InstalledPackage
            }
        },
    )

    private fun PluginReleaseReference.toPackageReference() =
        PluginPackageReference(pluginId = pluginId, publisherId = publisherId, version = version)

    private fun initialDirectoryStatus(
        configuration: OfficialPluginDistributionConfigurationLoad,
    ): PluginDistributionStatus = when (configuration) {
        OfficialPluginDistributionConfigurationLoad.NotConfigured -> PluginDistributionStatus.NotConfigured
        is OfficialPluginDistributionConfigurationLoad.Invalid -> PluginDistributionStatus.NotConfigured
        is OfficialPluginDistributionConfigurationLoad.Ready -> PluginDistributionStatus.Loading
    }

    private companion object {
        const val UPDATE_TICKETS_PREFERENCES = "official-app-update-tickets"
        const val UPDATE_DIRECTORY = "app-updates"
        val UUID_PATTERN = Regex("[0-9a-fA-F-]{36}")
        val UPDATE_FILE_PATTERN = Regex("elymbot-update-[A-Za-z0-9_-]+\\.apk")
    }
}

private data class InstalledAppVersion(val versionCode: Long, val versionName: String)

internal class OfficialPluginCatalogToolSource(
    private val pluginManagement: StateFlow<PluginManagementState>,
    private val refreshDirectory: suspend () -> Unit,
) : ToolSource {
    override val definition = ToolDefinition(
        id = "official_plugin_catalog",
        name = "official_plugin_catalog",
        description = "Read the verified official plugin catalog and host compatibility. Use uninstalledCompatibleReleases for recommendations. This tool is read-only and cannot install or change plugins.",
        parametersJsonSchema = "{}",
        scopes = setOf(ToolScope.MAIN_SESSION),
    )

    override suspend fun execute(
        call: com.elymbot.core.contract.ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (com.elymbot.core.contract.ToolProgress) -> Unit,
    ): ToolExecutionResult {
        if (context.scope != ToolScope.MAIN_SESSION) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Plugin recommendations are only available in the App main session.")
        }
        return try {
            refreshDirectory()
            val state = pluginManagement.value
            val status = if (state.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready) {
                ToolResultStatus.SUCCESS
            } else {
                ToolResultStatus.REJECTED
            }
            ToolExecutionResult(call.callId, status, state.toOfficialPluginCatalogContent())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "The verified plugin directory is unavailable.")
        }
    }
}

private fun PluginManagementState.toOfficialPluginCatalogContent(): String = buildString {
    append("directoryStatus=").append(directoryStatus.name)
    append("; usingLastGoodDirectory=").append(usingLastGoodDirectory)
    append("; trust=").append(trustConfigurationStatus.name)
    append("; releases=")
    append(releases.filter(PluginReleaseOption::compatible).joinToString { release ->
        "${release.reference.pluginId}@${release.reference.version}"
    }.ifEmpty { "none" })
    if (!restorationComplete) {
        append("; installationStatus=Restoring")
        append("; uninstalledCompatibleReleases=unavailable")
        return@buildString
    }

    append("; installationStatus=Ready")
    if (directoryStatus != PluginDistributionStatus.Ready && !usingLastGoodDirectory) {
        append("; uninstalledCompatibleReleases=unavailable")
        return@buildString
    }

    val installedPluginIds = installed.mapTo(hashSetOf()) { it.pluginId }
    val candidates = releases.asSequence()
        .filter { it.compatible && it.reference.pluginId !in installedPluginIds }
        .map(PluginReleaseOption::reference)
        .distinct()
        .toList()
    append("; uninstalledCompatibleReleases=")
    append(candidates.joinToString(separator = " | ") { reference ->
        "pluginId=${reference.pluginId}, publisherId=${reference.publisherId}, version=${reference.version}"
    }.ifEmpty { "none" })
}
