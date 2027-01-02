package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.contract.*
import java.io.File
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic platform responses through the production task host and signed task plugin. */
@RunWith(AndroidJUnit4::class)
class T04ScheduleMonitorIntegrationTest {
    private val platform = ToolInstallationIdentity("synthetic-platform", "account-install")
    private val source = MessageRoute("synthetic-platform", "author", "account", "author", platform, PlatformMessageScene.CONTENT)
    private val target = ScheduledTaskTarget(platform, MessageRoute("synthetic-platform", "comments", "account",
        installationIdentity = platform, scene = PlatformMessageScene.COMMENT), mentionAccountId = "recipient")
    private val monitor = ScheduledTaskMonitor(source, ScheduledTaskToolGrant(platform, "check", "account"),
        ScheduledTaskToolGrant(platform, "comment", "account"), ScheduledTaskMonitorMode.EVERY_CHANGE, target)

    @Test
    fun signalsPollingAndPartialFailureUseTheSameDurableRun() = runBlocking {
        withFixture { fixture ->
            val draft = fixture.draft().copy(monitor = monitor, grants = listOf(monitor.checkTool, monitor.actionTool))
            val task = fixture.create(draft)
            val old = item("old")
            fixture.result.set(PlatformMonitorResult.Changes(listOf(old), "baseline"))
            assertTrue(fixture.ready().isEmpty())
            assertEquals(1, fixture.checkCount.get())
            withTimeout(10_000) { fixture.signals.subscriptionCount.first { it > 0 } }

            fixture.result.set(PlatformMonitorResult.NoChange)
            assertTrue(fixture.ready().isEmpty())
            // An event is a hint to recheck the durable source, using the same path as polling.
            fixture.result.set(PlatformMonitorResult.Changes(listOf(item("new"), item("wrong", "other")), "next"))
            fixture.signals.emit(Unit)
            withTimeout(10_000) {
                while (fixture.snapshot(task.id).runs.isEmpty()) delay(20)
            }
            val event = fixture.ready().single()
            assertEquals("new", event.contentId)
            assertEquals("new", event.target?.route?.contentId)
            assertEquals("recipient", event.target?.mentionAccountId)
            assertEquals(ScheduledRunClaimResult.Claimed, fixture.host.claimRun(event))

            // The scheduled check observes the same content again while its run is in flight.
            fixture.clock.set(fixture.start.plusSeconds(1))
            assertTrue(fixture.ready().isEmpty())
            val actions = listOf(
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "sent"),
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.UNKNOWN, PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST), "unknown"),
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.FAILED, PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true), "retry"),
            )
            assertTrue(fixture.host.settleRunReceipt(event, ScheduledTaskRunStatus.FAILED, actionReceipts = actions))
            fixture.result.set(PlatformMonitorResult.NoChange)
            fixture.clock.set(fixture.start.plusSeconds(3601))
            val retry = fixture.ready().single()
            assertEquals(setOf("retry"), retry.retryActionIds)
            assertEquals("new", retry.contentId)
            assertEquals(ScheduledRunClaimResult.Claimed, fixture.host.claimRun(retry))
            assertTrue(fixture.host.settleRunReceipt(retry, ScheduledTaskRunStatus.SUCCEEDED, actionReceipts = listOf(
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("retry-remote"), "retry"),
            )))
            val runs = fixture.snapshot(task.id).runs
            assertEquals(2, runs.size)
            assertTrue(runs.any { run -> run.actionReceipts.any { it.actionId == "unknown" && it.status == ScheduledTaskActionStatus.UNKNOWN } })

            fixture.result.set(null)
            fixture.clock.set(fixture.start.plusSeconds(7201))
            assertTrue(fixture.ready().isEmpty())
            assertEquals(ScheduledTaskState.DEPENDENCY_MISSING, fixture.snapshot(task.id).tasks.single().state)
            fixture.result.set(PlatformMonitorResult.NoChange)
            fixture.clock.set(fixture.start.plusSeconds(8102))
            fixture.ready()
            assertEquals(ScheduledTaskState.RUNNING, fixture.snapshot(task.id).tasks.single().state)
        }
    }

    @Test
    fun manualAppReminderAndScheduledWakeRemainSeparate() = runBlocking {
        withFixture { fixture ->
            val task = fixture.create(fixture.draft().copy(repeatRule = ScheduledTaskRepeatRule.Once))
            assertTrue(fixture.ready().isEmpty())
            assertTrue(fixture.schedules.any { it.first == fixture.start && it.second == ScheduledTaskScheduleMode.REPLACE })
            val manual = fixture.host.requestMainAction(fixture.mainId, UUID.randomUUID().toString(),
                ScheduledTaskAction.RunNow(task.id, task.revision)) as ScheduledTaskActionResult.RunQueued
            assertEquals(ScheduledTaskRunOrigin.MANUAL, manual.run.origin)
            assertNull(manual.run.target)
            assertEquals(ScheduledRunClaimResult.Claimed, fixture.host.claimRun(manual.run))
            assertTrue(fixture.host.settleRunReceipt(manual.run, ScheduledTaskRunStatus.FAILED))
            assertEquals(ScheduledTaskState.RUNNING, fixture.snapshot(task.id).tasks.single().state)

            // Simulates the worker callback. Device-level natural wake is a separate test.
            fixture.clock.set(fixture.start.plusSeconds(1))
            val scheduled = fixture.ready(fromWorker = true).single()
            assertEquals(ScheduledTaskRunOrigin.SCHEDULED, scheduled.origin)
            assertNull(scheduled.target)
            assertTrue(fixture.schedules.any { it.second == ScheduledTaskScheduleMode.APPEND })
            assertEquals(ScheduledRunClaimResult.Claimed, fixture.host.claimRun(scheduled))
            assertTrue(fixture.host.settleRunReceipt(scheduled, ScheduledTaskRunStatus.SUCCEEDED))
            assertEquals(ScheduledTaskState.COMPLETED, fixture.snapshot(task.id).tasks.single().state)
        }
    }

    @Test
    fun explicitTargetManualCompletionAndResumePreserveHistory() = runBlocking {
        withFixture { fixture ->
            val grant = ScheduledTaskToolGrant(platform, "comment", "account")
            val task = fixture.create(fixture.draft().copy(target = target, grants = listOf(grant)))
            val manual = fixture.host.requestMainAction(fixture.mainId, UUID.randomUUID().toString(),
                ScheduledTaskAction.RunNow(task.id, task.revision)) as ScheduledTaskActionResult.RunQueued
            assertEquals(target, manual.run.target)
            assertEquals(ScheduledTaskGrantOrigin.APP_MAIN, manual.run.grants.single().authorizationOrigin)
            assertEquals(ScheduledRunClaimResult.Claimed, fixture.host.claimRun(manual.run))
            val receipt = ScheduledTaskActionReceipt(null, ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "action")
            assertTrue(fixture.host.settleRunReceipt(manual.run, ScheduledTaskRunStatus.SUCCEEDED, actionReceipts = listOf(receipt)))
            val completed = fixture.host.requestMainAction(fixture.mainId, UUID.randomUUID().toString(),
                ScheduledTaskAction.Complete(task.id, task.revision)) as ScheduledTaskActionResult.Saved
            assertEquals(ScheduledTaskState.COMPLETED, completed.task.state)
            val rejected = fixture.host.requestMainAction(fixture.mainId, UUID.randomUUID().toString(),
                ScheduledTaskAction.Resume(task.id, completed.task.revision)) as ScheduledTaskActionResult.Rejected
            assertEquals(ScheduledTaskRejection.INVALID_INPUT, rejected.reason)
            val resumed = fixture.host.requestMainAction(fixture.mainId, UUID.randomUUID().toString(),
                ScheduledTaskAction.Resume(task.id, completed.task.revision, fixture.draft().copy(
                    startLocalDateTime = fixture.draft().startLocalDateTime.plusDays(1), target = target, grants = listOf(grant),
                ))) as ScheduledTaskActionResult.Saved
            assertEquals(ScheduledTaskState.RUNNING, resumed.task.state)
            assertEquals(receipt, fixture.snapshot(task.id).runs.single().actionReceipts.single())
        }
    }

    private fun item(id: String, actor: String = "author") = PlatformMonitorItem(
        source.copy(conversationId = "video-$id", actorId = actor, contentId = id), id, null,
    )

    private class Fixture(val host: ScheduledTaskHost, val mainId: String, val start: Instant,
        val clock: AtomicReference<Instant>, val result: AtomicReference<PlatformMonitorResult?>,
        val signals: MutableSharedFlow<Unit>, val checkCount: AtomicInteger,
        val schedules: CopyOnWriteArrayList<Pair<Instant?, ScheduledTaskScheduleMode>>) {
        fun draft() = ScheduledTaskDraft("Probe", "Synthetic task", LocalDateTime.ofInstant(start, ZoneOffset.UTC),
            "UTC", ScheduledTaskRepeatRule.IntervalHours(1), ScheduledTaskEndCondition.Never)
        suspend fun create(draft: ScheduledTaskDraft) = (host.requestMainAction(mainId, UUID.randomUUID().toString(),
            ScheduledTaskAction.Create(draft)) as ScheduledTaskActionResult.Saved).task
        suspend fun snapshot(id: String) = (host.snapshotMain(mainId, id) as ScheduledTaskSnapshotResult.Visible).snapshot
        suspend fun ready(fromWorker: Boolean = false) = (host.collectPendingRuns(fromWorker) as ScheduledRunCollection.Ready).requests
    }

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("t04ScheduleProbe") == "true")
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val isolated = File(base.cacheDir, "t04-task-test-${UUID.randomUUID()}")
        check(isolated.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = isolated
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("$name-${isolated.name}", mode)
        }
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).allowMainThreadQueries().build()
        val manager = PluginRuntimeManager(context)
        var host: ScheduledTaskHost? = null
        try {
            val artifacts = File(base.cacheDir, "t04-scheduled-probe")
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(File(artifacts, "probe-publisher-public.der").readBytes()))
            manager.restore { null }
            val version = requireNotNull(InstrumentationRegistry.getArguments().getString("t04ScheduleVersion"))
            check(version == "0.3.0-t04.3") { "Unexpected scheduled task probe version." }
            manager.install(File(artifacts, "scheduled-tasks-probe.elymbot-plugin"), PluginPackageExpectation(
                "elymbot", "scheduled-tasks", version, "elymbot-plugin-api-v2",
                setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"), key,
            ))
            val repository = ElymBotDataRepository(context, database)
            database.personaDao().insert(PersonaEntity("t04-probe", "Probe", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            repository.initialize()
            val mainId = requireNotNull(database.conversationDao().getMain()).id
            val initial = Instant.now().truncatedTo(ChronoUnit.MINUTES)
            val start = initial.plusSeconds(300)
            val clock = AtomicReference(initial)
            val result = AtomicReference<PlatformMonitorResult?>(PlatformMonitorResult.NoChange)
            val signals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            val checks = AtomicInteger()
            val schedules = CopyOnWriteArrayList<Pair<Instant?, ScheduledTaskScheduleMode>>()
            val scheduler = ScheduledTaskWakeScheduler { next, mode -> schedules += next to mode }
            val taskHost = ScheduledTaskHost(repository, manager, scheduler, { clock.get() },
                checkMonitor = { checks.incrementAndGet(); result.get() },
                observeMonitor = { signals.map { PlatformMonitorResult.NoChange } })
            host = taskHost
            block(Fixture(taskHost, mainId, start, clock, result, signals, checks, schedules))
        } finally {
            runCatching { manager.uninstall("scheduled-tasks", deleteData = true) }
            host?.refreshSchedule()
            database.close()
            isolated.deleteRecursively()
        }
    }
}
