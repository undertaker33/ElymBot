package com.elymbot.android.heyboxqa

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.data.AppToolPermissionMatrix
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.ToolPermissionSourceSnapshot
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ToolScope
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit, disposable APP_PERSONA reads against the normally installed and logged-in plugin. */
@RunWith(AndroidJUnit4::class)
class HeyboxQaInstalledPersonaTest {
    @Test fun installedPersonaPreflight() = runBlocking { runStage(Stage.PREFLIGHT, null) }

    @Test fun readOnceInPersona() = runBlocking { runStage(Stage.SEARCH, HeyboxQaReadMode.SEARCH) }

    @Test fun readSectionOnceInPersona() = runBlocking { runStage(Stage.SECTION, HeyboxQaReadMode.SECTION) }

    private suspend fun runStage(stage: Stage, mode: HeyboxQaReadMode?) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Installed persona QA is opt-in", args.getString("t04HeyboxQa") == stage.argument)
        val progress = Progress()
        try {
            if (args.getString("t04HeyboxQaUserAction") != stage.action ||
                args.getString("t04HeyboxQaVersion") != VERSION
            ) fail(Phase.ARGUMENTS)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            if (context.packageName != PACKAGE || !BuildConfig.DEBUG || BuildConfig.RELEASE_CHANNEL != "alpha") {
                fail(Phase.APPLICATION)
            }
            @Suppress("DEPRECATION")
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            if (packageInfo.versionName != VERSION || packageInfo.versionCode != 13) fail(Phase.APPLICATION)
            val application = context.applicationContext as? ElymBotApplication ?: fail(Phase.APPLICATION)
            val ui = application.uiService
            if (mode == null) {
                inspect(ui, args.getString("t04HeyboxQaAllowStart") == "true", progress)
                log(Phase.READY)
            } else {
                try {
                    val ready = inspect(ui, args.getString("t04HeyboxQaAllowStart") == "true", progress)
                    readOnce(context, ui, ready, mode, progress)
                } finally {
                    withContext(NonCancellable) {
                        try {
                            HeyboxQaModelInput.discard(context)
                        } catch (_: Throwable) {
                            progress.cleanup.add(CleanupPhase.INPUT)
                        }
                    }
                }
                if (progress.cleanup.isNotEmpty()) fail(Phase.CLEANUP)
                log(Phase.READ_COMPLETE)
            }
        } catch (failure: QaFailure) {
            reportFailure(failure.phase, progress)
        } catch (_: Throwable) {
            reportFailure(progress.phase, progress)
        }
    }

    private fun reportFailure(phase: Phase, progress: Progress): Nothing {
        log(phase)
        progress.cleanup.forEach { Log.i(TAG, "CLEANUP_${it.name}") }
        val cleanup = progress.cleanup.joinToString("_") { it.name }
        throw AssertionError("HEYBOX_QA_${phase.name}" + if (cleanup.isEmpty()) "" else "_CLEANUP_$cleanup")
    }

    private data class Ready(
        val mainId: String,
        val personaId: String,
        val mainMessageIds: List<String>,
        val account: ToolPermissionSourceSnapshot,
    )

    private suspend fun inspect(ui: ElymBotUiService, allowStart: Boolean, progress: Progress): Ready =
        withTimeout(INSPECT_TIMEOUT) {
            progress.phase = Phase.RESTORATION
            val plugins = ui.pluginManagement.first { it.restorationComplete }
            val installed = plugins.installed.singleOrNull() ?: fail(Phase.PLUGINS)
            if (installed.pluginId != PLUGIN || !installed.enabled || !installed.isActivePlatform ||
                installed.availability != PluginRuntimeAvailability.Active || installed.cleanupPending
            ) fail(Phase.PLUGINS)

            progress.phase = Phase.MAIN
            val main = ui.mainSession.first { it != null } ?: fail(Phase.MAIN)
            if (main.id != "main" || main.personaId.isBlank() || ui.activePersonaId.first() != main.personaId ||
                ui.personas.first().none { it.id == main.personaId }
            ) fail(Phase.MAIN)
            progress.phase = Phase.ACTIVITY
            checkLocalIdleState(ui, main)

            progress.phase = Phase.CONFIGURATION
            val models = ui.models.first()
            if (models.services.isNotEmpty() || models.text != null || models.vision != null ||
                ui.toolPermissions.first().isNotEmpty()
            ) fail(Phase.CONFIGURATION)
            progress.phase = Phase.PERMISSIONS
            // This also checks the persisted permission store and platform switches are empty.
            HeyboxQaPermissionRollback.create(applicationContext(), ui)

            progress.phase = Phase.PLATFORM
            var platform = awaitStablePlatform(ui, main.id, Phase.PLATFORM)
            if (platform.policy?.settings?.type != PlatformAccountType.SHARED || platform.capabilities.scenes.isNotEmpty()) {
                fail(Phase.PLATFORM)
            }
            if (platform.runtime.phase != PlatformRuntimePhase.CONNECTED) {
                if (!allowStart || platform.runtime.phase != PlatformRuntimePhase.STOPPED) {
                    fail(Phase.START_REQUIRED)
                }
                checkLocalIdleState(ui, main)
                progress.phase = Phase.START
                if (ui.startPlatform(main.id, PLUGIN) != PlatformUiActionResult.Completed) fail(Phase.START)
                platform = awaitStablePlatform(ui, main.id, Phase.START)
                if (platform.runtime.phase != PlatformRuntimePhase.CONNECTED) fail(Phase.START)
            }
            progress.phase = Phase.AUTHORITY
            val account = ui.toolPermissionSourceSnapshots.first()[PLUGIN] ?: fail(Phase.AUTHORITY)
            if (platform.accountId.isNullOrBlank() || platform.accountId != account.accountId ||
                platform.installation.instanceId != account.installationId || account.ownerActorId != null ||
                platform.policy?.settings?.type != PlatformAccountType.SHARED || platform.capabilities.scenes.isNotEmpty()
            ) fail(Phase.AUTHORITY)
            checkCatalog(ui, account)
            val mainConversation = ui.conversation(main.id).first()
            Ready(main.id, main.personaId, mainConversation.messages.map { it.id }, account)
        }

    private suspend fun awaitStablePlatform(
        ui: ElymBotUiService, mainId: String, failure: Phase,
    ): PlatformAccountUiState = withTimeout(15_000) {
        combine(ui.platformConnections(mainId), ui.platformAccountSettings(mainId, PLUGIN)) { connections, settings ->
            if (!connections.authorized || !connections.restorationComplete) return@combine null
            val connection = connections.connections.singleOrNull { it.pluginId == PLUGIN } ?: fail(failure)
            if (!connection.enabled || connection.availability != PlatformAvailability.Active ||
                connection.verificationRequired
            ) fail(failure)
            val runtime = connection.runtime ?: fail(failure)
            when (runtime.phase) {
                PlatformRuntimePhase.PREPARING, PlatformRuntimePhase.STARTING,
                PlatformRuntimePhase.CONNECTING, PlatformRuntimePhase.STOPPING -> null
                PlatformRuntimePhase.STOPPED -> settings?.takeIf { it.runtime.phase == runtime.phase }
                PlatformRuntimePhase.CONNECTED -> {
                    val account = runtime.accountId?.takeIf(String::isNotBlank) ?: fail(failure)
                    // The host publishes settings only after its live account verification completes.
                    settings?.takeIf { it.runtime.phase == runtime.phase && it.accountId == account }
                }
                PlatformRuntimePhase.WAITING_FOR_LOGIN, PlatformRuntimePhase.FAILED -> fail(failure)
            }
        }.first { it != null } ?: fail(failure)
    }

    private suspend fun checkLocalIdleState(ui: ElymBotUiService, main: ConversationSummary) {
        if (main.running || main.readOnly || main.platformChannelId != null || main.externalConversationId != null ||
            main.externalConversationKind != null || ui.executionSnapshots.first().isNotEmpty()
        ) fail(Phase.ACTIVITY)
        val connections = ui.platformConnections(main.id).first { it.restorationComplete && it.authorized }
        if (connections.connections.filter { it.enabled && it.availability == PlatformAvailability.Active }
                .map { it.pluginId }.toSet() != setOf(PLUGIN)
        ) fail(Phase.PLUGINS)
        when (val tasks = ui.scheduledTasksSnapshot(main.id)) {
            is ScheduledTaskSnapshotResult.Visible -> if (tasks.snapshot.tasks.isNotEmpty() || tasks.snapshot.runs.isNotEmpty()) {
                fail(Phase.ACTIVITY)
            }
            is ScheduledTaskSnapshotResult.Rejected -> if (tasks.reason != ScheduledTaskRejection.INACTIVE_INSTALLATION) {
                fail(Phase.ACTIVITY)
            }
        }
        val personas = ui.personas.first()
        val sessions = listOf(main) + personas.flatMap { ui.sessions(it.id).first() }
        for (session in sessions.distinctBy { it.id }) {
            if (session.running || session.readOnly || session.platformChannelId != null ||
                session.externalConversationId != null || session.externalConversationKind != null
            ) fail(Phase.ACTIVITY)
            val conversation = ui.conversation(session.id).first()
            if (conversation.generating || conversation.compacting || conversation.toolProgressActive || conversation.readOnly ||
                conversation.platformChannelId != null || conversation.externalConversationId != null ||
                conversation.externalConversationKind != null || conversation.pendingDeliveries.isNotEmpty() ||
                conversation.detachedDeliveryReceipts.isNotEmpty() ||
                conversation.messages.any { message -> message.deliveryTargets.any { it.kind != "APP_TRANSCRIPT" } }
            ) fail(Phase.ACTIVITY)
        }
    }

    private suspend fun checkCatalog(ui: ElymBotUiService, account: ToolPermissionSourceSnapshot) {
        val scope = ToolPermissionAccountScope(PLUGIN, account.installationId, account.accountId)
        val tools = ui.toolPermissionCatalog.first().filter { it.availability == PluginToolAvailability.AVAILABLE }
        if (tools.map { it.toolId }.toSet() != ALL_TOOLS || tools.size != ALL_TOOLS.size ||
            tools.any { it.availability != PluginToolAvailability.AVAILABLE || it.access != PluginToolAccess.PUBLIC_READ ||
                !it.requiresAccount || !it.accountEnabled || it.accountScope != scope || ToolScope.PERSONA_SESSION !in it.scopes }
        ) fail(Phase.TOOLS)
    }

    private suspend fun readOnce(
        context: Context,
        ui: ElymBotUiService,
        ready: Ready,
        mode: HeyboxQaReadMode,
        progress: Progress,
    ) {
        progress.phase = Phase.PERMISSIONS
        val rollback = HeyboxQaPermissionRollback.create(context, ui)
        val repository = (context.applicationContext as? ElymBotApplication)?.heyboxQaRepository() ?: fail(Phase.APPLICATION)
        progress.phase = Phase.MODEL_INPUT
        val input = HeyboxQaModelInput.consume(context)
        var failure: QaFailure? = null
        var sessionId: String? = null
        progress.phase = Phase.MODEL_SETUP
        try {
            input.withModel(ui, onCleanupFailure = { progress.cleanup.add(CleanupPhase.MODEL) }) {
                try {
                    progress.phase = Phase.PERMISSIONS
                    val scope = ToolPermissionAccountScope(PLUGIN, ready.account.installationId, ready.account.accountId)
                    val allowed = mode.tools.map { ToolPermissionKey(it, ToolPermissionSource.APP_PERSONA, scope) }
                    AppToolPermissionMatrix.builtInCatalog().filter { ToolScope.PERSONA_SESSION in it.scopes }.forEach {
                        val key = ToolPermissionKey(it.toolId, ToolPermissionSource.APP_PERSONA)
                        rollback.own(key, ToolPermissionLevel.DENY)
                        ui.setToolPermission(key, ToolPermissionLevel.DENY)
                    }
                    allowed.forEach { key ->
                        rollback.own(key, ToolPermissionLevel.ALLOW)
                        ui.setPlatformToolPermission(key, ToolPermissionLevel.ALLOW, ready.account)
                    }
                    val permissions = ui.toolPermissions.first()
                    if (permissions.filterValues { it != ToolPermissionLevel.DENY } !=
                        allowed.associateWith { ToolPermissionLevel.ALLOW } ||
                        permissions.keys.any { it.source != ToolPermissionSource.APP_PERSONA }
                    ) fail(Phase.PERMISSIONS)

                    progress.phase = Phase.SESSION_CREATE
                    // The UI summary omits unnamed drafts. Read all dedicated IDs directly.
                    val existing = repository.database.conversationDao().getAllDedicated().map { it.id }.toSet() + ready.mainId
                    withContext(NonCancellable) {
                        try {
                            val candidate = ui.newSession(ready.personaId)
                            if (candidate in existing) fail(Phase.SESSION_CREATE_UNCERTAIN)
                            sessionId = candidate
                        } catch (_: Throwable) {
                            fail(Phase.SESSION_CREATE_UNCERTAIN)
                        }
                    }
                    val created = sessionId ?: fail(Phase.SESSION_CREATE)
                    val record = repository.localQaRecord(created, ready.personaId) ?: fail(Phase.SESSION_CREATE)
                    if (record.title != null || record.nextTurnSequence != 1L ||
                        ui.resolveSessionOwner(created) != ready.personaId
                    ) fail(Phase.SESSION_CREATE)
                    val empty = ui.conversation(created).first()
                    if (empty.messages.isNotEmpty() || empty.readOnly || empty.platformChannelId != null ||
                        empty.externalConversationId != null || empty.externalConversationKind != null
                    ) fail(Phase.SESSION_CREATE)

                    progress.phase = Phase.AUTHORITY
                    if (ui.toolPermissionSourceSnapshots.first()[PLUGIN] != ready.account) fail(Phase.AUTHORITY)
                    val main = ui.mainSession.first { it != null } ?: fail(Phase.MAIN)
                    if (main.id != ready.mainId || main.personaId != ready.personaId) fail(Phase.MAIN)
                    checkLocalIdleState(ui, main)
                    checkCatalog(ui, ready.account)
                    progress.phase = Phase.TURN
                    withTimeout(READ_TIMEOUT) {
                        ui.send(created, mode.prompt, null)
                        progress.phase = Phase.TRACE
                        awaitHeyboxQaReadTrace(ui, created, mode) { safeTools -> Log.i(TAG, "TOOLS_$safeTools") }
                    }
                } catch (caught: Throwable) {
                    failure = caught as? QaFailure ?: QaFailure(progress.phase)
                } finally {
                    progress.phase = Phase.CLEANUP
                    withContext(NonCancellable) {
                        try {
                            rollback.restore()
                        } catch (_: Throwable) {
                            progress.cleanup.add(CleanupPhase.PERMISSIONS)
                        }
                        sessionId?.let { created ->
                            try {
                                withTimeout(CLEANUP_TIMEOUT) {
                                    cleanupSession(context, ui, repository, ready, created, progress)
                                }
                            } catch (_: Throwable) {
                                progress.cleanup.add(CleanupPhase.SESSION_DELETE)
                            }
                        }
                    }
                }
            }
        } catch (caught: Throwable) {
            if (failure == null) failure = caught as? QaFailure ?: QaFailure(progress.phase)
        }
        progress.phase = Phase.VERIFY_RESTORED
        try {
            withContext(NonCancellable) {
                withTimeout(INSPECT_TIMEOUT) {
                    val main = ui.mainSession.first { it != null } ?: fail(Phase.VERIFY_RESTORED)
                    val conversation = ui.conversation(ready.mainId).first()
                    if (main.id != ready.mainId || main.personaId != ready.personaId ||
                        conversation.messages.map { it.id } != ready.mainMessageIds || ui.toolPermissions.first().isNotEmpty()
                    ) fail(Phase.VERIFY_RESTORED)
                    val models = ui.models.first()
                    if (models.services.isNotEmpty() || models.text != null || models.vision != null ||
                        ui.toolPermissionSourceSnapshots.first()[PLUGIN] != ready.account ||
                        ui.platformAccountSettings(ready.mainId, PLUGIN).first()?.runtime?.phase != PlatformRuntimePhase.CONNECTED
                    ) fail(Phase.VERIFY_RESTORED)
                }
            }
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.VERIFY_RESTORED)
        }
        failure?.let { throw it }
        if (progress.cleanup.isNotEmpty()) fail(Phase.CLEANUP)
    }

    private suspend fun cleanupSession(
        context: Context,
        ui: ElymBotUiService,
        repository: com.elymbot.android.data.ElymBotDataRepository,
        ready: Ready,
        created: String,
        progress: Progress,
    ) {
        try {
            if (repository.localQaRecord(created, ready.personaId) == null ||
                ui.resolveSessionOwner(created) != ready.personaId
            ) error("QA ownership changed")
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.SESSION_OWNERSHIP)
            return
        }
        try {
            ui.stop(created)
            ui.conversation(created).first { !it.generating && !it.compacting }
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.SESSION_STOP)
            return
        }
        try {
            ui.deleteSessions(ready.personaId, setOf(created))
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.SESSION_DELETE)
        }
        try {
            if (repository.database.conversationDao().get(created) != null) error("QA session remains")
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.SESSION_VERIFY)
            return
        }
        try {
            JsonlSessionHistoryStore(File(context.filesDir, "session-history")).deleteSession(created)
            ToolResultFileStore(context.filesDir, sessionExists = { false },
                trustedDataDirectory = context.applicationInfo.dataDir?.let(::File))
                .withDeletedSessions { Unit to listOf(created) }
        } catch (_: Throwable) {
            progress.cleanup.add(CleanupPhase.SESSION_FILES)
        }
    }

    private fun applicationContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private enum class Stage(val argument: String, val action: String) {
        PREFLIGHT("installed-persona-preflight", "preflight"),
        SEARCH("installed-persona-read", "search-once"),
        SECTION("installed-persona-section", "section-once"),
    }

    private enum class Phase {
        ARGUMENTS, APPLICATION, RESTORATION, PLUGINS, MAIN, ACTIVITY, CONFIGURATION, PERMISSIONS,
        PLATFORM, START_REQUIRED, START, AUTHORITY, TOOLS, MODEL_INPUT, MODEL_SETUP, SESSION_CREATE, SESSION_CREATE_UNCERTAIN,
        TURN, TRACE, CLEANUP, VERIFY_RESTORED, READY, READ_COMPLETE,
    }

    private enum class CleanupPhase {
        INPUT, MODEL, PERMISSIONS, SESSION_OWNERSHIP, SESSION_STOP, SESSION_DELETE, SESSION_VERIFY, SESSION_FILES,
        VERIFY_RESTORED,
    }

    private class Progress(var phase: Phase = Phase.ARGUMENTS, val cleanup: MutableSet<CleanupPhase> = linkedSetOf())
    private class QaFailure(val phase: Phase) : RuntimeException()
    private fun fail(phase: Phase): Nothing = throw QaFailure(phase)
    private fun log(phase: Phase) { Log.i(TAG, phase.name) }

    private companion object {
        const val TAG = "T04.45-HeyboxPersonaQA"
        const val PACKAGE = "com.elymbot.android.alpha.debug.qa45b"
        const val VERSION = "0.4.0-alpha.5.local.45c-debug"
        const val PLUGIN = "heybox"
        const val INSPECT_TIMEOUT = 90_000L
        const val READ_TIMEOUT = 300_000L
        const val CLEANUP_TIMEOUT = 60_000L
        val ALL_TOOLS = setOf("heybox_sections", "heybox_search", "heybox_list", "heybox_read")
    }
}
