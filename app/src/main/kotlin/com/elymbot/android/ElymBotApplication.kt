package com.elymbot.android

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.elymbot.android.data.AppReadOnlyTextFileRootResolver
import com.elymbot.android.data.AppMainWorkspaceAccess
import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.tool.ReadOnlyTextFileRootResolver
import com.elymbot.core.tool.ReadFileToolSource
import com.elymbot.core.tool.GlobToolSource
import com.elymbot.core.tool.GrepToolSource
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TimeAwarenessPreferences
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.android.diagnostics.AndroidCacheSettingsHost
import com.elymbot.android.diagnostics.AndroidDiagnosticExportService
import com.elymbot.android.diagnostics.AndroidDiagnosticService
import com.elymbot.android.diagnostics.AndroidDiagnosticSnapshotProvider
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.DiagnosticTextModelProvider
import com.elymbot.android.diagnostics.LocalDiagnosticConclusion
import com.elymbot.android.diagnostics.ProcessCrashDiagnosticHandler
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStores
import com.elymbot.android.diagnostics.selectedDiagnosticTextModel
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsHost
import com.elymbot.android.runtime.background.PlatformForegroundRuntimeController
import com.elymbot.android.runtime.background.PlatformMessageNotificationHost
import com.elymbot.android.runtime.background.PlatformNotificationActivityVisibilityTracker
import com.elymbot.android.runtime.background.SharedPreferencesPlatformMessageNotificationPreferenceStore
import com.elymbot.android.runtime.background.foregroundRuntimeRequirement
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.OfficialAppUpdateService
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfiguration
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfigurationLoad
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionRepository
import com.elymbot.android.runtime.pluginpackage.OfficialReleaseIndexProvider
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.runtime.pluginpackage.ResumableArtifactTransfer
import com.elymbot.android.session.ScheduledTaskHost
import com.elymbot.android.session.ScheduledTaskSystemScheduler
import com.elymbot.android.session.AppToolAccessPolicy
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.session.AppAuthorizedHistoryReader
import com.elymbot.android.session.AppReplyTargetSnapshotProvider
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.model.OpenAiCompatibleModelGateway
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ElymBotApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notificationActivityVisibility = PlatformNotificationActivityVisibilityTracker()
    @Volatile private var foregroundController: PlatformForegroundRuntimeController? = null

    override fun onCreate() {
        super.onCreate()
        ProcessCrashDiagnosticHandler.install(RuntimeDiagnosticLogStores.forCacheDirectory(cacheDir))
        val controller = PlatformForegroundRuntimeController(
            context = applicationContext,
            diagnosticLog = RuntimeDiagnosticLogStores.forCacheDirectory(cacheDir),
            scope = applicationScope,
        )
        foregroundController = controller
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                if (notificationActivityVisibility.onActivityStarted(activity)) {
                    updateNotificationVisibility()
                }
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                if (notificationActivityVisibility.onActivityStopped(activity)) {
                    updateNotificationVisibility()
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (notificationActivityVisibility.onActivityStopped(activity)) {
                    updateNotificationVisibility()
                }
            }

            override fun onActivityResumed(activity: Activity) {
                controller.retryLatest()
            }
        })
        applicationScope.launch {
            observePlatformRuntime()
                .map { it.foregroundRuntimeRequirement() }
                .distinctUntilChanged()
                .collect { requirement ->
                    controller.update(requirement)
                }
        }
        applicationScope.launch {
            val graph = appGraph
            graph.repository.initialize()
            graph.repository.materialArchive.start(applicationScope)
            graph.sessionService.viewedConversation.collect {
                updateNotificationVisibility(graph)
            }
        }
    }

    private fun updateNotificationVisibility(graph: AppGraph = appGraph) {
        notificationActivityVisibility.publishCurrentVisibility(
            viewedConversationId = { graph.sessionService.viewedConversation.value },
            publish = graph.platformMessageNotificationHost::updateForegroundVisibility,
        )
    }

    internal fun onForegroundRuntimeServiceChanged() {
        foregroundController?.serviceStateChanged()
    }

    internal fun recordNotificationDiagnostic(
        severity: DiagnosticSeverity,
        event: DiagnosticEventCode,
    ) {
        applicationScope.launch {
            runCatching {
                RuntimeDiagnosticLogStores.forCacheDirectory(cacheDir).record(
                    severity,
                    DiagnosticComponent.NOTIFICATION,
                    event,
                )
            }
        }
    }

    private val pluginRuntimeManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PluginRuntimeManager(applicationContext)
    }
    private val pluginDistributionConfigurationLoad by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OfficialPluginDistributionConfiguration.load(applicationContext)
    }
    private val releaseIndexProvider: OfficialReleaseIndexProvider by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val trustedRootKey = (pluginDistributionConfigurationLoad as? OfficialPluginDistributionConfigurationLoad.Ready)
            ?.configuration?.trustedDirectoryKey
        OfficialReleaseIndexProvider(
            context = applicationContext,
            trustedRootKey = trustedRootKey,
            pluginDirectoryValidator = { directory ->
                pluginDistributionRepository.validateDirectoryForIndex(directory)
            },
        )
    }
    private val pluginDistributionRepository: OfficialPluginDistributionRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val configuration = when (val load = pluginDistributionConfigurationLoad) {
            is OfficialPluginDistributionConfigurationLoad.Ready -> load.configuration
            OfficialPluginDistributionConfigurationLoad.NotConfigured,
            is OfficialPluginDistributionConfigurationLoad.Invalid -> null
        }
        OfficialPluginDistributionRepository(applicationContext, configuration, releaseIndexProvider)
    }
    private val appHostManagementUiService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppHostManagementUiService(
            context = applicationContext,
            runtimeManager = pluginRuntimeManager,
            configurationLoad = pluginDistributionConfigurationLoad,
            distributionRepository = pluginDistributionRepository,
            appUpdateService = OfficialAppUpdateService(applicationContext, releaseIndexProvider = releaseIndexProvider),
            scope = applicationScope,
        )
    }

    private val appGraph: AppGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val timeAwarenessPreferences = TimeAwarenessPreferences(applicationContext)
        val toolPermissionStore = AppToolPermissionStore(applicationContext)
        val historyStore = JsonlSessionHistoryStore(File(applicationContext.filesDir, SESSION_HISTORY_DIRECTORY))
        val repository = ElymBotDataRepository(
            context = applicationContext,
            beforeInitialize = {
                appHostManagementUiService.restorePlugins()
            },
            historyStore = historyStore,
        )
        val connectionProvider = RoomModelServiceConnectionProvider(repository)
        val modelGateway = OpenAiCompatibleModelGateway(connectionProvider)
        lateinit var sessionService: ElymBotSessionService
        val historyReader = AppAuthorizedHistoryReader(historyStore) { request ->
            sessionService.readAuthorizedHistoryImage(request)
        }
        val contextBudgetProvider = DefaultModelContextBudgetProvider()
        val contextCompiler = ContextCompiler(historyReader, historyStore, modelGateway, contextBudgetProvider)
        val agentRuntime = ReActAgentRuntime(modelGateway, contextCompiler, historyReader, continuationStore = repository.continuationStore)
        val cleanupCoordinator = CacheCleanupCoordinator()
        val toolResultFileStore = repository.toolResultFileStore
        val workspaceAccess = AppMainWorkspaceAccess(repository.database) { context ->
            sessionService.authorizePlatformWorkspace(context)
        }
        val readOnlyTextFileRootResolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = applicationContext.filesDir,
            sessionExists = { sessionId -> repository.database.conversationDao().get(sessionId) != null },
            isWorkspaceAuthorized = workspaceAccess::allows,
        )
        fun permissionAwareResolver(toolId: String) = ReadOnlyTextFileRootResolver { context ->
            val roots = readOnlyTextFileRootResolver.resolve(context)
            val source = when (context.scheduledTaskManagementOrigin) {
                com.elymbot.core.contract.ScheduledTaskManagementOrigin.APP_MAIN -> ToolPermissionSource.APP_MAIN
                com.elymbot.core.contract.ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE -> ToolPermissionSource.PLATFORM_OWNER
                com.elymbot.core.contract.ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> ToolPermissionSource.PLATFORM_OWNER
                null -> null
            }
            if (source != null && !context.isScheduledTurn &&
                toolPermissionStore.effective(ToolPermissionKey(toolId, source,
                    platformId = context.inputMessage?.origin?.installationIdentity?.pluginId
                        .takeIf { source == ToolPermissionSource.PLATFORM_OWNER })) == ToolPermissionLevel.ALLOW
            ) roots else roots.copy(mainWorkspaceRoot = null).let { restricted ->
                roots.toolResultTextRoot?.let { restricted.withToolResultTextRoot(it.directory) } ?: restricted
            }
        }
        val readOnlyTextFileRegistrations = listOf(
            ToolRegistration(ReadFileToolSource(permissionAwareResolver(ReadFileToolSource.TOOL_ID))),
            ToolRegistration(GlobToolSource(permissionAwareResolver(GlobToolSource.TOOL_ID))),
            ToolRegistration(GrepToolSource(permissionAwareResolver(GrepToolSource.TOOL_ID))),
        )
        val scheduledTaskHost = ScheduledTaskHost(
            repository = repository,
            pluginRuntimeManager = pluginRuntimeManager,
            systemScheduler = ScheduledTaskSystemScheduler(applicationContext),
            checkMonitor = { check -> sessionService.checkPlatformMonitor(check) },
            observeMonitor = { check -> sessionService.observePlatformMonitor(check) },
            authorizeTask = { target, monitor, grants -> sessionService.authorizeScheduledTask(target, monitor, grants) },
        )
        val messageNotificationPreferences = SharedPreferencesPlatformMessageNotificationPreferenceStore(
            applicationContext,
        )
        val platformMessageNotificationHost = PlatformMessageNotificationHost(
            context = applicationContext,
            preferences = messageNotificationPreferences,
        )
        sessionService = ElymBotSessionService(
            context = applicationContext,
            repository = repository,
            historyStore = historyStore,
            contextCompiler = contextCompiler,
            contextBudgetProvider = contextBudgetProvider,
            connectionProvider = connectionProvider,
            modelGateway = modelGateway,
            agentRuntime = agentRuntime,
            commandParser = DefaultSlashCommandParser(),
            scope = applicationScope,
            scheduledTaskHost = scheduledTaskHost,
            appHostManagement = appHostManagementUiService,
            pluginRuntimeManager = pluginRuntimeManager,
            toolPermissionStore = toolPermissionStore,
            replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(
                database = repository.database,
                pluginRuntimeManager = pluginRuntimeManager,
                authorizeScopedTarget = { sessionService.authorizeScopedReply(it) },
                scheduledTarget = { sessionService.authorizedScheduledTarget(it) },
            ),
            toolRegistrations = {
                pluginRuntimeManager.activeRegistrations() +
                    ToolRegistration(appHostManagementUiService.catalogTool) +
                    readOnlyTextFileRegistrations
            },
            toolAccessPolicy = AppToolAccessPolicy(
                pluginRuntimeManager = pluginRuntimeManager,
                permissionStore = toolPermissionStore,
                originVisible = { context, source -> sessionService.toolOriginVisible(context, source) },
                authorizeOrigin = { context, source -> sessionService.authorizeToolPermissionOrigin(context, source) },
                platformToolVisible = { context, declaration -> sessionService.platformToolVisible(context, declaration) },
                platformToolAccess = { context, declaration -> sessionService.platformToolAccess(context, declaration) },
                authorizePlatformAction = { context, declaration -> sessionService.authorizePlatformAction(context, declaration) },
                timeAwarenessEnabled = { timeAwarenessPreferences.enabled.value },
            ),
            toolResultFileStore = toolResultFileStore,
            notificationEventSink = { event -> platformMessageNotificationHost.submit(event) },
            timeAwarenessPreferences = timeAwarenessPreferences,
        )
        val backgroundSettingsHost = AndroidBackgroundSettingsHost(
            context = applicationContext,
            messageNotificationPreferences = messageNotificationPreferences,
        )
        val diagnosticLogStore = RuntimeDiagnosticLogStores.forCacheDirectory(applicationContext.cacheDir)
        val snapshotProvider = AndroidDiagnosticSnapshotProvider(
            repository = repository,
            sessionService = sessionService,
            backgroundSettingsHost = backgroundSettingsHost,
            cleanupCoordinator = cleanupCoordinator,
            logStore = diagnosticLogStore,
        )
        val exportService = AndroidDiagnosticExportService(
            context = applicationContext,
            logStore = diagnosticLogStore,
            cleanupCoordinator = cleanupCoordinator,
            snapshotProvider = snapshotProvider::collect,
            toolResultFileStore = toolResultFileStore,
            registerAdditionalCacheOwners = {
                ResumableArtifactTransfer.registerCacheOwner(applicationContext, cleanupCoordinator)
                cleanupCoordinator.registerOwner(pluginDistributionRepository.directoryIndexCacheCleanupOwner())
                cleanupCoordinator.registerOwner(repository.assetCacheCleanupOwner())
            },
        )
        val cacheSettingsHost = AndroidCacheSettingsHost(cleanupCoordinator) {
            exportService.registerCacheOwner()
        }
        val localDiagnosticConclusion = LocalDiagnosticConclusion(applicationContext)
        val diagnosticService = AndroidDiagnosticService(
            exports = exportService,
            textModelProvider = DiagnosticTextModelProvider {
                selectedDiagnosticTextModel(sessionService.models.first())
            },
            modelGateway = modelGateway,
            localConclusion = localDiagnosticConclusion::build,
            diagnosisLanguage = localDiagnosticConclusion::language,
        )

        AppGraph(
            repository = repository,
            sessionService = sessionService,
            platformMessageNotificationHost = platformMessageNotificationHost,
            diagnosticService = diagnosticService,
            backgroundSettingsHost = backgroundSettingsHost,
            cacheSettingsHost = cacheSettingsHost,
            cleanupCoordinator = cleanupCoordinator,
        )
    }

    val uiService: ElymBotUiService get() = appGraph.sessionService

    /** W06 FAQ diagnostics route. Local read/export methods never call the model. */
    internal val diagnosticService: AndroidDiagnosticService get() = appGraph.diagnosticService

    /** Resolves the real system settings target attached to a diagnostic repair action. */
    internal val backgroundSettingsHost: AndroidBackgroundSettingsHost get() = appGraph.backgroundSettingsHost

    /** Exposes typed cache inspection and cleanup results to the Settings UI. */
    internal val cacheSettingsHost: AndroidCacheSettingsHost get() = appGraph.cacheSettingsHost

    /** The production notification consumer used by Android host integration tests. */
    internal val platformMessageNotificationHost: PlatformMessageNotificationHost
        get() = appGraph.platformMessageNotificationHost

    /** Internal process observation for service lifecycle and diagnostics, independent of UI access. */
    internal fun observePlatformRuntime() = appGraph.sessionService.observePlatformRuntime()

    internal suspend fun processScheduledTaskWake(): Boolean =
        (uiService as? ElymBotSessionService)?.processScheduledTaskWake() ?: false

    private companion object {
        const val SESSION_HISTORY_DIRECTORY = "session-history"
    }

    private data class AppGraph(
        val repository: com.elymbot.android.data.ElymBotDataRepository,
        val sessionService: ElymBotSessionService,
        val platformMessageNotificationHost: PlatformMessageNotificationHost,
        val diagnosticService: AndroidDiagnosticService,
        val backgroundSettingsHost: AndroidBackgroundSettingsHost,
        val cacheSettingsHost: AndroidCacheSettingsHost,
        val cleanupCoordinator: CacheCleanupCoordinator,
    )
}
