package com.elymbot.android.session

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.runtime.pluginpackage.comparePluginVersionPrecedence
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.core.contract.PlatformRuntimePhase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run one stage per instrumentation invocation in a fresh, disposable Android user.
 * For hold stages, wait for the ready file, then write "stop" to the command file
 * or force-stop the target externally. Instrumentation must remain alive during a hold.
 */
@RunWith(AndroidJUnit4::class)
class PlatformManualStartIntegrationTest {
    @Test
    fun manualPlatformLifecycle(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("platformManualStage").orEmpty()
        assumeTrue("Select a disposable-user probe stage", stage in STAGES)
        val runId = args.getString("platformManualRunId")
            ?: error("A unique platformManualRunId is required")
        require(UUID.fromString(runId).toString() == runId)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = (context.applicationContext as ElymBotApplication).uiService
        val marker = context.getSharedPreferences("platform-manual-probe", Context.MODE_PRIVATE)
        val directory = File(context.filesDir, "platform-manual-probe")
        val ready = File(directory, "$runId.ready")
        val command = File(directory, "$runId.command")
        val personaId = "platform-probe-$runId"
        val mainId = if (stage == "setup") null else marker.getString("main", null)

        suspend fun connection() = withTimeout(30_000L) {
            val id = checkNotNull(mainId)
            service.platformConnections(id).first {
                it.authorized && it.restorationComplete &&
                    it.connections.any { connection ->
                        connection.pluginId == QQ && connection.availability == PlatformAvailability.Active
                    }
            }.connections.single { it.pluginId == QQ }
        }

        suspend fun cleanupOwnedProbe() {
            check(marker.getString("run", null) == runId && marker.getString("persona", null) == personaId) {
                "The selected probe does not own this user"
            }
            val recordedMain = marker.getString("main", null)
            val database = ElymBotDatabase.open(context)
            var uninstallResult: Result<PluginManagementActionResult>? = null
            try {
                val main = database.conversationDao().getMain()
                if (main != null) {
                    check((recordedMain == null || main.id == recordedMain) && main.personaId == personaId &&
                        database.turnDao().latest(main.id) == null) { "The main session is not an empty probe session" }
                }
                val installed = withTimeout(30_000L) {
                    service.pluginManagement.first { it.restorationComplete }.installed.singleOrNull { it.pluginId == QQ }
                }
                if (installed != null) {
                    check(installed.version == marker.getString("version", null) &&
                        installed.publisherId == marker.getString("publisher", null))
                    uninstallResult = runCatching {
                        if (recordedMain != null) service.stopPlatform(recordedMain, QQ)
                        service.uninstallPlugin(QQ, deleteData = true)
                    }
                }
                if (main != null) {
                    JsonlSessionHistoryStore(File(context.filesDir, "session-history")).deleteSession(main.id)
                }
                database.withTransaction {
                    if (main != null) database.conversationDao().delete(listOf(main.id))
                    database.personaDao().delete(personaId)
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM platform_launch_selection WHERE `key` = 1 AND (pluginIds = ? OR pluginIds = '')",
                        arrayOf<Any>(QQ),
                    )
                }
            } finally {
                database.close()
                ready.delete()
                command.delete()
            }
            context.getSharedPreferences("platform_runtime", Context.MODE_PRIVATE).edit()
                .remove("stopped:$QQ").remove("running-installation:$QQ").commit()
            directory.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
            check(marker.edit().clear().commit())
            uninstallResult?.let { assertEquals(PluginManagementActionResult.Completed, it.getOrThrow()) }
        }

        when (stage) {
            "setup" -> {
                val personas = withTimeout(30_000L) { service.personas.first() }
                val main = withTimeout(30_000L) { service.mainSession.first() }
                val models = withTimeout(30_000L) { service.models.first() }
                val plugins = withTimeout(30_000L) { service.pluginManagement.first { it.restorationComplete } }
                val database = ElymBotDatabase.open(context)
                try {
                    assertNull(database.platformLaunchSelectionDao().observe().first())
                } finally {
                    database.close()
                }
                check(marker.all.isEmpty() && !ready.exists() && !command.exists())
                check(personas.isEmpty() && main == null && models.services.isEmpty() && models.text == null)
                check(plugins.installed.isEmpty()) { "Setup requires a fresh isolated user" }
                try {
                    check(marker.edit().putString("run", runId).putString("persona", personaId).commit())
                    val created = service.savePersona(PersonaCard(id = personaId, name = "Platform probe $runId"), makeGlobal = true)
                    assertEquals(personaId, created)
                    val newMain = withTimeout(30_000L) { service.mainSession.first { it?.personaId == personaId } }
                        ?: error("Main session was not created")
                    check(marker.edit().putString("main", newMain.id).commit())
                    assertEquals(PlatformUiActionResult.Completed, service.setSelectedLaunchPlatformIds(newMain.id, emptySet()))
                    service.refreshPluginDirectory()
                    val directoryState = withTimeout(180_000L) {
                        service.pluginManagement.first { it.directoryStatus == PluginDistributionStatus.Ready }
                    }
                    val release = directoryState.releases.filter {
                        it.reference.pluginId == QQ && it.compatible && !it.requiresHostUpdate
                    }.maxWithOrNull { a, b ->
                        comparePluginVersionPrecedence(a.reference.version, b.reference.version)
                            ?: error("Incomparable QQ release versions")
                    } ?: error("No compatible signed market QQ release")
                    check(marker.edit().putString("version", release.reference.version)
                        .putString("publisher", release.reference.publisherId).commit())
                    assertEquals(PluginManagementActionResult.Completed, withTimeout(600_000L) { service.installPlugin(release.reference) })
                    withTimeout(120_000L) {
                        service.pluginManagement.first { state ->
                            state.installed.any { it.pluginId == QQ && it.version == release.reference.version &&
                                it.publisherId == release.reference.publisherId && it.enabled &&
                                it.availability == PluginRuntimeAvailability.Active }
                        }
                    }
                    assertEquals(PlatformUiActionResult.Completed, service.setSelectedLaunchPlatformIds(newMain.id, setOf(QQ)))
                    assertEquals(setOf(QQ), withTimeout(15_000L) { service.selectedLaunchPlatformIds.first() })
                    val selected = withTimeout(30_000L) {
                        service.platformConnections(newMain.id).first { it.authorized && it.restorationComplete &&
                            it.connections.any { connection -> connection.pluginId == QQ && connection.availability == PlatformAvailability.Active } }
                    }
                    assertEquals(PlatformRuntimePhase.STOPPED, selected.connections.single { it.pluginId == QQ }.runtime?.phase)
                } catch (failure: Throwable) {
                    withContext(NonCancellable) {
                        if (marker.getString("run", null) == runId && marker.getString("persona", null) == personaId) {
                            try {
                                cleanupOwnedProbe()
                            } catch (cleanupFailure: Throwable) {
                                failure.addSuppressed(cleanupFailure)
                            }
                        }
                    }
                    throw failure
                }
            }
            else -> {
                check(marker.getString("run", null) == runId && marker.getString("persona", null) == personaId) {
                    "The selected probe does not own this user"
                }
                when (stage) {
                    "after-force-stop", "after-stop" -> {
                        try {
                            if (stage == "after-stop") {
                                assertTrue("An explicit stop must persist the stopped intent",
                                    context.getSharedPreferences("platform_runtime", Context.MODE_PRIVATE)
                                        .getBoolean("stopped:$QQ", false))
                            }
                            withTimeout(60_000L) {
                                connection()
                                val stableUntil = SystemClock.elapsedRealtime() + 10_000L
                                do {
                                    val runtime = connection().runtime
                                    assertEquals(PlatformRuntimePhase.STOPPED, runtime?.phase)
                                    assertTrue("The stopped runtime must have no account or challenge",
                                        runtime?.accountId == null && runtime?.loginChallenge == null)
                                    delay(250L)
                                } while (SystemClock.elapsedRealtime() < stableUntil)
                            }
                            assertEquals(setOf(QQ), withTimeout(15_000L) { service.selectedLaunchPlatformIds.first() })
                        } finally {
                            ready.delete()
                            command.delete()
                        }
                    }
                    "start-hold", "restart-hold", "system-kill-hold" -> {
                        val id = checkNotNull(mainId)
                        val permission = args.getString("platformManualNotifications")
                        require(permission in setOf("granted", "denied")) { "Specify expected notification permission" }
                        if (Build.VERSION.SDK_INT >= 33) {
                            assertEquals(permission == "granted", context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                        }
                        ActivityScenario.launch(MainActivity::class.java).use {
                            try {
                                assertEquals(PlatformRuntimePhase.STOPPED, connection().runtime?.phase)
                                val result = withTimeout(600_000L) { service.startSelectedPlatforms(id) }
                                assertTrue(result.outcomes.contains(PlatformBatchActionOutcome.Succeeded(QQ)))
                                val waiting = withTimeout(600_000L) {
                                    service.platformConnections(id).first { state ->
                                        state.authorized && state.connections.any {
                                            it.pluginId == QQ && it.runtime?.let { runtime ->
                                                runtime.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN &&
                                                    runtime.accountId == null && runtime.loginChallenge != null
                                            } == true
                                        }
                                    }
                                }
                                val runtime = waiting.connections.single { it.pluginId == QQ }.runtime
                                assertTrue("The probe must remain signed out", runtime?.accountId == null)
                                assertTrue("A login challenge must be available", runtime?.loginChallenge != null)
                                val models = withTimeout(30_000L) { service.models.first() }
                                assertTrue("The probe must have no configured model credentials",
                                    models.services.isEmpty() && models.text == null)
                                check(directory.mkdirs() || directory.isDirectory)
                                check(!ready.exists() && !command.exists())
                                ready.writeText(stage)
                                withTimeout(300_000L) {
                                    while (!command.isFile) delay(250L)
                                }
                                check(command.readText().trim() == "stop")
                                val stopped = service.stopSelectedPlatforms(id)
                                assertTrue(stopped.outcomes.contains(PlatformBatchActionOutcome.Succeeded(QQ)))
                                withTimeout(30_000L) {
                                    service.platformConnections(id).first { state ->
                                        state.connections.any { it.pluginId == QQ && it.runtime?.phase == PlatformRuntimePhase.STOPPED }
                                    }
                                }
                            } finally {
                                withContext(NonCancellable) {
                                    try {
                                        service.stopPlatform(id, QQ)
                                    } finally {
                                        ready.delete()
                                        command.delete()
                                    }
                                }
                            }
                        }
                    }
                    "after-system-kill" -> {
                        // The controller starts MainActivity normally after the process kill.
                        // Use --no-restart for this optional selector to preserve the recovered process.
                        check(args.getString("platformManualNoRestart") == "true")
                        assumeTrue(Build.VERSION.SDK_INT >= 30)
                        try {
                            val manager = context.getSystemService(ActivityManager::class.java)
                            val exit = manager.getHistoricalProcessExitReasons(context.packageName, 0, 0)
                                .filter { it.processName == Application.getProcessName() }
                                .maxByOrNull { it.timestamp }
                            assertTrue("The previous process must have ended without a user stop",
                                exit?.reason == ApplicationExitInfo.REASON_SIGNALED ||
                                    exit?.reason == ApplicationExitInfo.REASON_LOW_MEMORY)
                            val id = checkNotNull(mainId)
                            withTimeout(600_000L) {
                                service.platformConnections(id).first { state ->
                                    state.authorized && state.connections.any {
                                        it.pluginId == QQ && it.runtime?.let { runtime ->
                                            runtime.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN &&
                                                runtime.accountId == null && runtime.loginChallenge != null
                                        } == true
                                    }
                                }
                            }
                            assertEquals(false, context.getSharedPreferences("platform_runtime", Context.MODE_PRIVATE)
                                .getBoolean("stopped:$QQ", true))
                            val stopped = service.stopSelectedPlatforms(id)
                            assertTrue(stopped.outcomes.contains(PlatformBatchActionOutcome.Succeeded(QQ)))
                            withTimeout(30_000L) {
                                service.platformConnections(id).first { state ->
                                    state.connections.any { it.pluginId == QQ && it.runtime?.phase == PlatformRuntimePhase.STOPPED }
                                }
                            }
                        } finally {
                            withContext(NonCancellable) {
                                try {
                                    mainId?.let { runCatching { service.stopPlatform(it, QQ) } }
                                } finally {
                                    ready.delete()
                                    command.delete()
                                }
                            }
                        }
                    }
                    "cleanup" -> cleanupOwnedProbe()
                    else -> error("Unknown probe stage")
                }
            }
        }
    }

    private companion object {
        const val QQ = "qq"
        val STAGES = setOf(
            "setup", "start-hold", "after-force-stop", "restart-hold", "after-stop",
            "system-kill-hold", "after-system-kill", "cleanup",
        )
    }
}
