package com.elymbot.android

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStores
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.PlatformForegroundRuntimeController
import com.elymbot.android.runtime.background.foregroundRuntimeRequirement
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.OfficialAppUpdateService
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfiguration
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfigurationLoad
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionRepository
import com.elymbot.android.runtime.pluginpackage.OfficialReleaseIndexProvider
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.session.ScheduledTaskHost
import com.elymbot.android.session.ScheduledTaskSystemScheduler
import com.elymbot.android.session.AppToolAccessPolicy
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.session.AppReplyTargetSnapshotProvider
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.model.OpenAiCompatibleModelGateway
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ElymBotApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var foregroundController: PlatformForegroundRuntimeController? = null

    override fun onCreate() {
        super.onCreate()
        val controller = PlatformForegroundRuntimeController(
            context = applicationContext,
            diagnosticLog = RuntimeDiagnosticLogStores.forCacheDirectory(cacheDir),
            scope = applicationScope,
        )
        foregroundController = controller
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit

            override fun onActivityResumed(activity: Activity) {
                controller.retryLatest()
            }
        })
        applicationScope.launch {
            uiService.mainSession
                .map { it?.id }
                .distinctUntilChanged()
                .flatMapLatest { sessionId ->
                    if (sessionId == null) {
                        flowOf(ForegroundRuntimeRequirement.UNKNOWN)
                    } else {
                        uiService.platformConnections(sessionId)
                            .map { it.foregroundRuntimeRequirement() }
                    }
                }
                .distinctUntilChanged()
                .collect { requirement ->
                    controller.update(requirement)
                }
        }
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

    val uiService: ElymBotUiService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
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
        val contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway)
        val agentRuntime = ReActAgentRuntime(modelGateway, contextCompiler, historyStore)
        val scheduledTaskHost = ScheduledTaskHost(
            repository = repository,
            pluginRuntimeManager = pluginRuntimeManager,
            systemScheduler = ScheduledTaskSystemScheduler(applicationContext),
        )

        ElymBotSessionService(
            context = applicationContext,
            repository = repository,
            historyStore = historyStore,
            connectionProvider = connectionProvider,
            modelGateway = modelGateway,
            agentRuntime = agentRuntime,
            commandParser = DefaultSlashCommandParser(),
            scope = applicationScope,
            scheduledTaskHost = scheduledTaskHost,
            appHostManagement = appHostManagementUiService,
            pluginRuntimeManager = pluginRuntimeManager,
            replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(
                database = repository.database,
                pluginRuntimeManager = pluginRuntimeManager,
            ),
            toolRegistrations = {
                pluginRuntimeManager.activeRegistrations() + ToolRegistration(appHostManagementUiService.catalogTool)
            },
            toolAccessPolicy = AppToolAccessPolicy(pluginRuntimeManager),
        )
    }

    internal suspend fun processScheduledTaskWake(): Boolean =
        (uiService as? ElymBotSessionService)?.processScheduledTaskWake() ?: false

    private companion object {
        const val SESSION_HISTORY_DIRECTORY = "session-history"
    }
}
