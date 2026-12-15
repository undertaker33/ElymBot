package com.elymbot.android.session

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.ModelServiceDraft
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.runtime.pluginpackage.comparePluginVersionPrecedence
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device acceptance selectors for the production App scheduler. Run one selector per process
 * lifecycle: prepare, let the system wake the App, check, then clean up.
 */
@RunWith(AndroidJUnit4::class)
class ScheduledTaskNaturalWakeTest {
    @Test
    fun setupFreshUserWithMarketPluginAndCredentialFreeProvider() = runBlocking {
        requireStage("setup")
        val context = targetContext()
        val setupId = requireRunIdOrCreate()
        val file = stateFile(context, setupId)
        assertFalse("Setup only runs in a fresh isolated user; state already exists", file.exists())

        val app = application(context)
        val service = app.uiService
        val personasBefore = withTimeout(30_000L) { service.personas.first() }
        val mainBefore = withTimeout(30_000L) { service.mainSession.first() }
        val modelsBefore = withTimeout(30_000L) { service.models.first() }
        assertTrue("Setup requires a fresh user without existing personas", personasBefore.isEmpty())
        assertNull("Setup requires a fresh user without an existing main session", mainBefore)
        assertTrue("Setup requires a fresh user without configured model services", modelsBefore.services.isEmpty())
        assertNull("Setup requires an unassigned Text model", modelsBefore.text)
        val pluginStateBefore = withTimeout(30_000L) { service.pluginManagement.first { it.restorationComplete } }
        assertTrue("Setup requires the scheduled-task plugin to be absent", pluginStateBefore.installed.none {
            it.pluginId == SCHEDULED_TASKS_PLUGIN_ID
        })

        val modelBaseUrl = InstrumentationRegistry.getArguments()
            .getString(MODEL_BASE_URL_ARGUMENT)
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: DEFAULT_MODEL_BASE_URL
        assertTrue(
            "The synthetic model endpoint must use device loopback; configure the desktop endpoint with adb reverse",
            modelBaseUrl.startsWith("http://127.0.0.1:") && modelBaseUrl.endsWith("/v1"),
        )
        val modelServiceId = "t03-a08-natural-wake-$setupId"
        val modelId = "elymbot-natural-wake-fixture"
        val personaName = "Natural wake probe $setupId"
        val state = JSONObject()
            .put("runId", setupId)
            .put("personaId", "")
            .put("personaName", personaName)
            .put("modelServiceId", modelServiceId)
            .put("modelId", modelId)
            .put("modelBaseUrl", modelBaseUrl)
            .put("previousModelServiceId", JSONObject.NULL)
            .put("previousModelId", JSONObject.NULL)
            .put("previousPersonaId", JSONObject.NULL)
            .put("taskId", JSONObject.NULL)
            .put("setupCompleted", false)
            .put("createdAtEpochMillis", System.currentTimeMillis())
        writeState(file, state)

        val existingTaskPlugin = pluginStateBefore.installed.singleOrNull { it.pluginId == SCHEDULED_TASKS_PLUGIN_ID }
        check(existingTaskPlugin == null)
        service.refreshPluginDirectory()
        val verifiedDirectory = withTimeout(120_000L) { service.pluginManagement.first() }
        assertEquals("The signed official plugin directory must be available", PluginDistributionStatus.Ready, verifiedDirectory.directoryStatus)
        val candidates = verifiedDirectory.releases.filter {
            it.reference.pluginId == SCHEDULED_TASKS_PLUGIN_ID && it.compatible && !it.requiresHostUpdate
        }
        assertTrue("The official directory must advertise a compatible signed scheduled-task plugin", candidates.isNotEmpty())
        val newestAdvertised = verifiedDirectory.releases
            .filter { it.reference.pluginId == SCHEDULED_TASKS_PLUGIN_ID }
            .maxWithOrNull { left, right ->
                comparePluginVersionPrecedence(left.reference.version, right.reference.version)
                    ?: error("The official plugin versions do not have comparable release precedence")
            }
            ?: error("The official directory has no scheduled-task plugin release")
        val candidateVersions = candidates.map { it.reference.version }
        assertTrue("The plugin versions must have comparable release precedence", candidateVersions.all {
            comparePluginVersionPrecedence(it, it) == 0
        })
        val latestRelease = candidates.maxWithOrNull { left, right ->
            comparePluginVersionPrecedence(left.reference.version, right.reference.version)
                ?: error("The official plugin versions do not have comparable release precedence")
        } ?: error("No compatible signed scheduled-task plugin is available")
        state.put("pluginInstallVersion", latestRelease.reference.version)
        writeState(file, state)
        val installResult = service.installPlugin(latestRelease.reference)
        assertEquals("The production marketplace must install the signed plugin", PluginManagementActionResult.Completed, installResult)
        val installed = withTimeout(60_000L) {
            service.pluginManagement.first { state ->
                state.installed.any {
                    it.pluginId == SCHEDULED_TASKS_PLUGIN_ID && it.version == latestRelease.reference.version &&
                        it.enabled && it.availability == PluginRuntimeAvailability.Active
                }
            }.installed.single { it.pluginId == SCHEDULED_TASKS_PLUGIN_ID }
        }
        assertEquals(latestRelease.reference.publisherId, installed.publisherId)
        assertEquals(latestRelease.reference.version, installed.version)
        state.put("pluginPublisherId", installed.publisherId)
        state.put("pluginVersion", installed.version)
        state.put("newestAdvertisedPluginVersion", newestAdvertised.reference.version)
        state.put("latestCompatiblePluginVersion", latestRelease.reference.version)
        writeState(file, state)

        val previousPersona = withTimeout(30_000L) { service.activePersonaId.first() }
        state.put("previousPersonaId", previousPersona ?: JSONObject.NULL)
        writeState(file, state)
        val personaId = service.savePersona(
            PersonaCard(
                name = personaName,
                description = "",
                prompt = "For synthetic acceptance only. Use the reply tool exactly once with the requested marker and then finish.",
            ),
            makeGlobal = true,
        )
        state.put("personaId", personaId)
        writeState(file, state)
        val main = withTimeout(30_000L) { service.mainSession.first { it?.personaId == personaId } }
            ?: error("The new synthetic main persona was not activated")
        state.put("mainSessionId", main.id)
        writeState(file, state)

        val configuredModel = ModelServiceDraft(
            id = modelServiceId,
            provider = OPENAI_COMPATIBLE_PROVIDER,
            name = "Synthetic natural-wake model",
            baseUrl = modelBaseUrl,
            apiKey = "",
            modelId = modelId,
            catalog = listOf(modelId),
        )
        service.saveModelService(configuredModel)
        service.setModel(ModelRole.Text, ModelChoice(modelServiceId, modelId))
        val configured = withTimeout(15_000L) {
            service.models.first { it.text?.serviceId == modelServiceId }
        }
        val provider = configured.services.single { it.id == modelServiceId }
        assertEquals(OPENAI_COMPATIBLE_PROVIDER, provider.provider)
        assertFalse("The synthetic provider must remain credential-free", provider.hasKey)
        val database = ElymBotDatabase.open(context)
        try {
            assertNull("The synthetic provider must not store an API key", database.credentialDao().get(modelServiceId))
        } finally {
            database.close()
        }

        val replyMarker = REPLY_MARKER
        state.put("setupReplyMarker", replyMarker)
        writeState(file, state)
        service.send(
            sessionId = main.id,
            text = "Synthetic provider acceptance $setupId. Use reply exactly once with $replyMarker and finish the turn.",
            image = null,
        )
        val completedSetupTurnStatus = awaitLatestTurnCompletion(context, main.id)
        assertEquals("The configured provider must complete through the normal App agent", "COMPLETED", completedSetupTurnStatus)
        val transcript = withTimeout(15_000L) {
            service.conversation(main.id).first { conversation ->
                conversation.messages.any { message ->
                    message.assistant && replyMarker in message.text && message.deliveryTargets.any { target ->
                        target.kind == "APP_TRANSCRIPT" && target.status == ChatDeliveryStatus.Delivered
                    }
                }
            }
        }
        assertEquals(
            "The provider must deliver exactly one synthetic reply through the normal App path",
            1,
            transcript.messages.count { message ->
                message.assistant && replyMarker in message.text && message.deliveryTargets.any { target ->
                    target.kind == "APP_TRANSCRIPT" && target.status == ChatDeliveryStatus.Delivered
                }
            },
        )
        val freshState = withTimeout(15_000L) { service.pluginManagement.first { it.restorationComplete } }
        assertTrue("The official scheduled-task plugin must remain enabled", freshState.installed.any {
            it.pluginId == SCHEDULED_TASKS_PLUGIN_ID && it.version == installed.version &&
                it.enabled && it.availability == PluginRuntimeAvailability.Active
        })
        val finalDatabase = ElymBotDatabase.open(context)
        try {
            assertNull("The provider must have no saved credential after the actual response", finalDatabase.credentialDao().get(modelServiceId))
        } finally {
            finalDatabase.close()
        }
        state.put("setupCompleted", true)
        state.put("setupCompletedAtEpochMillis", System.currentTimeMillis())
        writeState(file, state)
        println(
            "T03_A08_NATURAL_WAKE_SETUP_COMPLETE id=$setupId " +
                "plugin=${installed.pluginId}@${installed.version} provider=$OPENAI_COMPATIBLE_PROVIDER key=absent reply=$replyMarker",
        )
    }

    @Test
    fun prepareSystemNaturalWakeAfterProcessExit() = runBlocking {
        requireStage("prepare")
        val context = targetContext()
        val runId = requireRunIdOrCreate()
        val stateFile = stateFile(context, runId)
        val setupState = stateFile.takeIf(File::isFile)?.readText(Charsets.UTF_8)?.let(::JSONObject)
        assertTrue("The setup ID must match the natural-wake run ID", setupState == null || setupState.getString("runId") == runId)
        assertTrue(
            "If setup was run, pass the same ID and complete it before preparing the natural-wake task",
            setupState == null || setupState.optBoolean("setupCompleted"),
        )

        val app = application(context)
        val main = withTimeout(30_000L) { app.uiService.mainSession.first { it != null } }
            ?: error("The App main session is unavailable")
        val pluginState = withTimeout(30_000L) { app.uiService.pluginManagement.first { it.restorationComplete } }
        val installedTaskPlugin = pluginState.installed.singleOrNull { it.pluginId == SCHEDULED_TASKS_PLUGIN_ID }
        assertNotNull(
            "Install and enable the formally signed scheduled-tasks plugin before preparing this probe",
            installedTaskPlugin,
        )
        assertTrue("The scheduled-tasks plugin must be enabled and active", installedTaskPlugin?.enabled == true)
        assertEquals("The scheduled-tasks plugin must be active", "Active", installedTaskPlugin?.availability?.name)
        assertTrue(
            "The production App main-session task entrance must be available",
            withTimeout(30_000L) { app.uiService.scheduledTasksAvailable(main.id).first { it } },
        )

        val delaySeconds = InstrumentationRegistry.getArguments()
            .getString(DELAY_SECONDS_ARGUMENT)
            ?.toLongOrNull()
            ?: DEFAULT_DELAY_SECONDS
        require(delaySeconds in MIN_DELAY_SECONDS..MAX_DELAY_SECONDS) {
            "$DELAY_SECONDS_ARGUMENT must be between $MIN_DELAY_SECONDS and $MAX_DELAY_SECONDS"
        }
        val modelBaseUrl = setupState?.optString("modelBaseUrl")?.takeIf(String::isNotBlank)
            ?: InstrumentationRegistry.getArguments()
                .getString(MODEL_BASE_URL_ARGUMENT)
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            ?: DEFAULT_MODEL_BASE_URL
        assertTrue(
            "The synthetic model endpoint must use device loopback; configure the desktop endpoint with adb reverse",
            modelBaseUrl.startsWith("http://127.0.0.1:") && modelBaseUrl.endsWith("/v1"),
        )

        val zone = ZoneId.systemDefault()
        val candidateLocal = LocalDateTime.now(zone).plusSeconds(delaySeconds)
        var dueLocal = candidateLocal.withSecond(0).withNano(0)
        if (candidateLocal.second != 0 || candidateLocal.nano != 0) dueLocal = dueLocal.plusMinutes(1)
        while (zone.rules.getValidOffsets(dueLocal).isEmpty()) dueLocal = dueLocal.plusMinutes(1)
        val dueAt = dueLocal.atZone(zone).toInstant()
        val dueEpochMillis = dueAt.toEpochMilli()
        val taskTitle = "Natural wake probe $runId"
        val taskPrompt = "When triggered, use reply exactly once with $REPLY_MARKER, then finish. No external delivery target is authorized."
        val modelServiceId = setupState?.optString("modelServiceId")?.takeIf(String::isNotBlank)
            ?: "t03-a08-natural-wake-$runId"
        val modelId = setupState?.optString("modelId")?.takeIf(String::isNotBlank)
            ?: "elymbot-natural-wake-fixture"
        val database = ElymBotDatabase.open(context)
        val previousAssignment = if (setupState == null) {
            database.modelConfigurationDao().getAssignment(ModelRole.Text.name)
        } else {
            null
        }
        val state = setupState ?: JSONObject()
            .put("runId", runId)
            .put("mainSessionId", main.id)
            .put("taskId", JSONObject.NULL)
            .put("modelServiceId", modelServiceId)
            .put("modelId", modelId)
            .put("previousModelServiceId", previousAssignment?.serviceId ?: JSONObject.NULL)
            .put("previousModelId", previousAssignment?.modelId ?: JSONObject.NULL)
            .put("previousPersonaId", JSONObject.NULL)
        state.put("taskTitle", taskTitle)
            .put("taskPrompt", taskPrompt)
            .put("dueAtEpochMillis", dueEpochMillis)
            .put("dueLocalDateTime", dueLocal.toString())
            .put("zoneId", zone.id)
            .put("preparedAtEpochMillis", System.currentTimeMillis())
        writeState(stateFile, state)

        try {
            if (setupState == null) {
                database.modelConfigurationDao().upsertService(
                    ModelServiceEntity(
                        id = modelServiceId,
                        provider = OPENAI_COMPATIBLE_PROVIDER,
                        name = "Synthetic natural-wake model",
                        baseUrl = modelBaseUrl,
                        modelId = modelId,
                        catalogValue = "[\"$modelId\"]",
                    ),
                )
                database.modelConfigurationDao().upsertAssignment(
                    ModelAssignmentEntity(ModelRole.Text.name, modelServiceId, modelId),
                )
                withTimeout(15_000L) { app.uiService.models.first { it.text?.serviceId == modelServiceId } }
            }

            val before = app.uiService.scheduledTasksSnapshot(main.id) as? ScheduledTaskSnapshotResult.Visible
                ?: error("The production task snapshot is unavailable")
            assertFalse(
                "The acceptance user must not contain another task due before the synthetic probe",
                before.snapshot.tasks.any { it.enabled && it.nextRunAt?.isBefore(dueAt) == true },
            )
            val created = app.uiService.requestScheduledTaskAction(
                sessionId = main.id,
                requestId = "t03-a08-create-$runId",
                action = ScheduledTaskAction.Create(
                    ScheduledTaskDraft(
                        title = taskTitle,
                        prompt = taskPrompt,
                        startLocalDateTime = dueLocal,
                        timeZoneId = zone.id,
                        repeatRule = ScheduledTaskRepeatRule.Daily,
                        endCondition = ScheduledTaskEndCondition.Never,
                    ),
                ),
            ) as? ScheduledTaskActionResult.Saved
                ?: error("The production App did not persist the synthetic scheduled task")
            state.put("taskId", created.task.id)
            writeState(stateFile, state)

            val persisted = app.uiService.scheduledTasksSnapshot(main.id, created.task.id)
                as? ScheduledTaskSnapshotResult.Visible
                ?: error("The production task snapshot is unavailable after creation")
            val task = persisted.snapshot.tasks.single { it.id == created.task.id }
            assertEquals(dueAt, task.nextRunAt)

            val scheduledWork = awaitEnqueuedWake(context)
            state.put("dueWakeWorkId", scheduledWork.id.toString())
                .put("dueWakeWorkNextScheduleTimeMillis", scheduledWork.nextScheduleTimeMillis)
            assertTrue(
                "The prepared WorkManager wake must be scheduled near the planned task occurrence",
                scheduledWork.nextScheduleTimeMillis in (dueEpochMillis - NEXT_WAKE_SCHEDULE_SKEW_MILLIS)..
                    (dueEpochMillis + NEXT_WAKE_SCHEDULE_SKEW_MILLIS),
            )
            writeState(stateFile, state)
            Log.i(
                LOG_TAG,
                "PREPARED id=$runId task=${created.task.id} dueAt=${dueAt} work=${scheduledWork.id}",
            )
            println("T03_A08_NATURAL_WAKE_PREPARED id=$runId dueAt=$dueAt taskId=${created.task.id}")
        } finally {
            database.close()
        }
    }

    @Test
    fun checkNaturalWakeEvidenceWithoutWaitingOrTriggeringWork() = runBlocking {
        requireStage("check")
        val context = targetContext()
        val runId = requireRunId()
        val state = readState(stateFile(context, runId))
        val checkStartedAt = System.currentTimeMillis()
        val dueAt = Instant.ofEpochMilli(state.getLong("dueAtEpochMillis"))
        val processLeftAt = requireExternalEpochMillis(PROCESS_LEFT_ARGUMENT)
        val checkBeforeAt = requireExternalEpochMillis(CHECK_BEFORE_ARGUMENT)
        assertTrue(
            "The process-exit observation must follow task preparation",
            processLeftAt >= state.getLong("preparedAtEpochMillis"),
        )
        assertTrue(
            "Run check only after the natural-wake observation window (due time + 11 minutes)",
            checkBeforeAt >= dueAt.toEpochMilli() + REQUIRED_CHECK_DELAY_MILLIS,
        )
        assertTrue(
            "Run check before the scheduled-task late-occurrence window closes",
            checkBeforeAt <= dueAt.toEpochMilli() + MAX_CHECK_AFTER_DUE_MILLIS,
        )
        assertTrue(
            "Record target process exit after prepare and before the scheduled occurrence",
            processLeftAt < dueAt.toEpochMilli(),
        )
        val preparedWakeAtMillis = state.getLong("dueWakeWorkNextScheduleTimeMillis")
        assertTrue(
            "The prepared work item must not already be due at the observed process exit",
            preparedWakeAtMillis > processLeftAt,
        )
        assertTrue(
            "The work item captured during prepare must target the planned occurrence, not immediate catch-up",
            preparedWakeAtMillis in (dueAt.toEpochMilli() - NEXT_WAKE_SCHEDULE_SKEW_MILLIS)..
                (dueAt.toEpochMilli() + NEXT_WAKE_SCHEDULE_SKEW_MILLIS),
        )
        assertTrue("The external check timestamp must be before this instrumentation starts", checkBeforeAt <= checkStartedAt)
        assertTrue(
            "Start check instrumentation shortly after recording its external cutoff",
            checkStartedAt - checkBeforeAt <= MAX_CHECK_START_GAP_MILLIS,
        )

        val expectedNext = LocalDateTime.parse(state.getString("dueLocalDateTime"))
            .plusDays(1)
            .atZone(ZoneId.of(state.getString("zoneId")))
            .toInstant()
        val workManager = WorkManager.getInstance(context.applicationContext)
        val dueWakeWorkId = UUID.fromString(state.getString("dueWakeWorkId"))
        val dueWakeWork = workManager.getWorkInfoById(dueWakeWorkId)
            .get(WORK_QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            ?: error("The prepared WorkManager wake ${dueWakeWorkId} is missing")
        assertEquals("The exact WorkManager wake prepared for this task must succeed", WorkInfo.State.SUCCEEDED, dueWakeWork.state)
        assertTrue("The prepared WorkManager wake must succeed on its first attempt", dueWakeWork.runAttemptCount <= 1)

        val workInfos = queryWakeWork(context)
        val nextWakeWork = workInfos.singleOrNull {
            it.id != dueWakeWorkId && it.state == WorkInfo.State.ENQUEUED
        } ?: error("The production scheduler did not register one distinct next wake")
        assertEquals("The next daily WorkManager wake must not have retried", 0, nextWakeWork.runAttemptCount)
        val nextWakeAtMillis = nextWakeWork.nextScheduleTimeMillis
        val expectedNextAtMillis = expectedNext.toEpochMilli()
        assertTrue(
            "The pending WorkManager wake must be scheduled after the external check cutoff, not as immediate catch-up",
            nextWakeAtMillis > checkBeforeAt,
        )
        assertTrue(
            "The pending WorkManager wake must match the next daily plan",
            nextWakeAtMillis in (expectedNextAtMillis - NEXT_WAKE_SCHEDULE_SKEW_MILLIS)..
                (expectedNextAtMillis + NEXT_WAKE_SCHEDULE_SKEW_MILLIS),
        )

        val app = application(context)

        val database = ElymBotDatabase.open(context)
        try {
            val matchingInbox = database.queryScheduledRunsForTask(state.getString("taskId"))
            assertEquals("Exactly one scheduled occurrence should be delivered to the App queue", 1, matchingInbox.size)
            val inbox = matchingInbox.single()
            assertEquals(state.getString("taskId"), inbox.taskId)
            assertEquals(SCHEDULED_ORIGIN, inbox.origin)
            assertEquals("SUCCEEDED", inbox.status)
            assertEquals(state.getString("mainSessionId"), inbox.sessionId)
            val turnSequence = checkNotNull(inbox.turnSequence) { "The scheduled run has no main-session Turn sequence" }
            val completedTurn = checkNotNull(
                database.turnDao().get(state.getString("mainSessionId"), turnSequence),
            ) { "The scheduled run has no associated main-session Turn" }
            val turnFinishedAt = checkNotNull(completedTurn.finishedAt) {
                "The completed main-session Turn has no finish time"
            }
            assertFalse("The scheduled task receipt must be acknowledged", inbox.receiptPending)
            assertTrue(
                "The due occurrence must have been triggered by its planned time",
                inbox.triggeredAtEpochMillis >= dueAt.toEpochMilli() - MAX_TRIGGER_EARLY_SKEW_MILLIS,
            )
            assertTrue("The scheduled run must follow the externally observed App process exit", inbox.triggeredAtEpochMillis >= processLeftAt)
            assertTrue("The scheduled run must predate the check command", inbox.triggeredAtEpochMillis <= checkBeforeAt)
            assertTrue(
                "The queue receipt must be persisted before the check command",
                inbox.updatedAtEpochMillis <= checkBeforeAt,
            )
            assertTrue(
                "The scheduled run must have left the pending App queue",
                database.scheduledTaskRunInboxDao().queued().none { it.taskId == inbox.taskId },
            )

            assertEquals("COMPLETED", completedTurn.status)
            assertTrue("The main-session Turn must start after the observed process exit", completedTurn.startedAt >= processLeftAt)
            assertTrue("The main-session Turn must complete before the check command", turnFinishedAt <= checkBeforeAt)

            val appDeliveryReceipts = database.openHelper.readableDatabase.query(
                """
                    SELECT m.id, rd.updatedAtEpochMillis
                    FROM reply_deliveries rd
                    JOIN messages m ON m.id = rd.messageId
                    WHERE m.sessionId = ? AND m.turnSequence = ? AND m.text = ?
                        AND rd.targetKind = 'APP_TRANSCRIPT' AND rd.status = 'DELIVERED'
                """.trimIndent(),
                arrayOf<Any>(state.getString("mainSessionId"), turnSequence, REPLY_MARKER),
            ).use { cursor ->
                buildList {
                    val messageIdIndex = cursor.getColumnIndexOrThrow("id")
                    val deliveredAtIndex = cursor.getColumnIndexOrThrow("updatedAtEpochMillis")
                    while (cursor.moveToNext()) add(cursor.getString(messageIdIndex) to cursor.getLong(deliveredAtIndex))
                }
            }
            assertEquals("The synthetic reply must have one App transcript delivery receipt", 1, appDeliveryReceipts.size)
            assertTrue("The App transcript delivery receipt must follow the observed process exit", appDeliveryReceipts.single().second >= processLeftAt)
            assertTrue("The App transcript delivery receipt must predate the check", appDeliveryReceipts.single().second <= checkBeforeAt)
            state.put("lastDeliveredReplyMessageId", appDeliveryReceipts.single().first)
            writeState(stateFile(context, runId), state)

            val snapshot = app.uiService.scheduledTasksSnapshot(state.getString("mainSessionId"), state.getString("taskId"))
                as? ScheduledTaskSnapshotResult.Visible
                ?: error("The production scheduled-task snapshot is unavailable")
            val task = snapshot.snapshot.tasks.single { it.id == state.getString("taskId") }
            val nextRunAt = checkNotNull(task.nextRunAt) { "The repeating task has no persisted next daily plan" }
            assertEquals("The repeating task must persist the next daily plan", expectedNext, nextRunAt)
            assertTrue("The next daily plan must remain after the completed occurrence", nextRunAt.isAfter(dueAt))
            val run = snapshot.snapshot.runs.single { it.runId == inbox.runId }
            assertEquals("SUCCEEDED", run.status.name)
            assertEquals(dueAt, run.plannedAt)
            assertTrue("The plugin run receipt must follow the observed App process exit", run.updatedAt.toEpochMilli() >= processLeftAt)
            assertTrue("The plugin run receipt must predate the check command", run.updatedAt.toEpochMilli() <= checkBeforeAt)
        } finally {
            database.close()
        }

        val transcript = app.uiService.conversation(state.getString("mainSessionId")).first()
        val deliveredReplies = transcript.messages.filter { message ->
            message.id == state.optString("lastDeliveredReplyMessageId") &&
                message.assistant && REPLY_MARKER in message.text && message.deliveryTargets.any { target ->
                    target.kind == "APP_TRANSCRIPT" && target.status == ChatDeliveryStatus.Delivered
                }
        }
        assertEquals("The synthetic model reply must be delivered once to the App transcript", 1, deliveredReplies.size)
        Log.i(LOG_TAG, "CHECKED id=$runId processLeftAt=$processLeftAt checkBeforeAt=$checkBeforeAt dueAt=$dueAt")
        println("T03_A08_NATURAL_WAKE_CHECKED id=$runId result=SUCCEEDED nextAt=${LocalDateTime.parse(state.getString("dueLocalDateTime")).plusDays(1)}")
    }

    @Test
    fun cleanupNaturalWakeProbeAndRestoreModelAssignment() = runBlocking {
        requireStage("cleanup")
        val context = targetContext()
        val runId = requireRunId()
        val stateFile = stateFile(context, runId)
        if (!stateFile.isFile) {
            println("T03_A08_NATURAL_WAKE_CLEANED id=$runId")
            return@runBlocking
        }
        val state = readState(stateFile)
        val app = application(context)
        val service = app.uiService
        val mainSessionId = state.optString("mainSessionId").takeUnless { it == "null" || it.isBlank() }
        val taskId = state.optString("taskId").takeUnless { it == "null" || it.isBlank() }
        if (taskId != null) {
            val sessionId = checkNotNull(mainSessionId) { "The synthetic task has no recorded main session" }
            val snapshot = service.scheduledTasksSnapshot(sessionId, taskId)
            if (snapshot is ScheduledTaskSnapshotResult.Visible && snapshot.snapshot.tasks.any { it.id == taskId }) {
                val task = snapshot.snapshot.tasks.single { it.id == taskId }
                val deleted = service.requestScheduledTaskAction(
                    sessionId = sessionId,
                    requestId = "t03-a08-delete-$runId",
                    action = ScheduledTaskAction.Delete(taskId, task.revision),
                )
                check(deleted is ScheduledTaskActionResult.Deleted) { "The synthetic scheduled task could not be deleted" }
            }
        }

        val pluginVersion = state.optString("pluginInstallVersion").takeIf(String::isNotBlank)
            ?: state.optString("pluginVersion").takeIf(String::isNotBlank)
        if (pluginVersion != null) {
            val installed = withTimeout(30_000L) {
                service.pluginManagement.first { it.restorationComplete }.installed
                    .singleOrNull { it.pluginId == SCHEDULED_TASKS_PLUGIN_ID }
            }
            if (installed != null) {
                check(installed.version == pluginVersion) { "The installed plugin differs from the synthetic setup" }
                val result = service.uninstallPlugin(SCHEDULED_TASKS_PLUGIN_ID, deleteData = true)
                assertEquals("Cleanup must remove the market plugin and its task data", PluginManagementActionResult.Completed, result)
            }
        }

        val database = ElymBotDatabase.open(context)
        try {
            val previousModelServiceId = state.optString("previousModelServiceId")
                .takeUnless { it == "null" || it.isBlank() }
            val previousModelId = state.optString("previousModelId").takeUnless { it == "null" || it.isBlank() }
            if (previousModelServiceId != null && previousModelId != null) {
                service.setModel(
                    ModelRole.Text,
                    ModelChoice(previousModelServiceId, previousModelId),
                )
            } else {
                service.setModel(ModelRole.Text, null)
            }
            service.deleteModelService(state.getString("modelServiceId"))
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM scheduled_task_run_inbox WHERE taskId = ?",
                arrayOf(taskId ?: ""),
            )
        } finally {
            database.close()
        }

        val previousServiceId = state.optString("previousModelServiceId").takeUnless { it == "null" || it.isBlank() }
        val previousModelId = state.optString("previousModelId").takeUnless { it == "null" || it.isBlank() }
        val expectedText = if (previousServiceId != null && previousModelId != null) {
            ModelChoice(previousServiceId, previousModelId)
        } else {
            null
        }
        assertEquals(
            "The App Text model assignment must be restored",
            expectedText,
            withTimeout(15_000L) { app.uiService.models.first { it.text?.serviceId != state.getString("modelServiceId") }.text },
        )
        stateFile.delete()
        stateFile.parentFile?.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        Log.i(LOG_TAG, "CLEANED id=$runId taskId=${taskId ?: "none"}")
        println("T03_A08_NATURAL_WAKE_CLEANED id=$runId")
    }

    private suspend fun awaitEnqueuedWake(context: Context): WorkInfo {
        val deadline = SystemClock.elapsedRealtime() + WORK_ENQUEUE_TIMEOUT_MILLIS
        var current = queryWakeWork(context)
        while (current.none { it.state == WorkInfo.State.ENQUEUED } && SystemClock.elapsedRealtime() < deadline) {
            delay(WORK_POLL_INTERVAL_MILLIS)
            current = queryWakeWork(context)
        }
        val enqueued = current.filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals("The production scheduler must register one current task wake", 1, enqueued.size)
        return enqueued.single()
    }

    private fun queryWakeWork(context: Context): List<WorkInfo> = WorkManager.getInstance(context.applicationContext)
        .getWorkInfosForUniqueWork(WAKE_WORK_NAME)
        .get(WORK_QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)

    private suspend fun awaitLatestTurnCompletion(context: Context, sessionId: String): String = withTimeout(120_000L) {
        val database = ElymBotDatabase.open(context)
        try {
            while (true) {
                val turn = database.turnDao().latest(sessionId)
                if (turn != null && turn.status != "RUNNING") return@withTimeout turn.status
                delay(WORK_POLL_INTERVAL_MILLIS)
            }
            error("unreachable")
        } finally {
            database.close()
        }
    }

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun application(context: Context): ElymBotApplication =
        context.applicationContext as? ElymBotApplication
            ?: error("The target package is not running ElymBotApplication")

    private fun requireStage(expected: String) {
        val actual = InstrumentationRegistry.getArguments().getString(STAGE_ARGUMENT)
        if (actual == null) {
            assumeTrue("Run this device selector with -e $STAGE_ARGUMENT $expected", false)
        }
        require(actual == expected) {
            "Run this selector with -e $STAGE_ARGUMENT $expected"
        }
    }

    private fun requireRunIdOrCreate(): String = InstrumentationRegistry.getArguments()
        .getString(RUN_ID_ARGUMENT)
        ?.trim()
        ?.takeIf { it.matches(RUN_ID_PATTERN) }
        ?: "a08-${UUID.randomUUID().toString().substringBefore('-')}"

    private fun requireRunId(): String = InstrumentationRegistry.getArguments()
        .getString(RUN_ID_ARGUMENT)
        ?.trim()
        ?.takeIf { it.matches(RUN_ID_PATTERN) }
        ?: error("Pass -e $RUN_ID_ARGUMENT <id printed by prepare>")

    private fun requireExternalEpochMillis(argument: String): Long = InstrumentationRegistry.getArguments()
        .getString(argument)
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: error("Pass -e $argument <epoch milliseconds observed by the controller>")

    private fun stateFile(context: Context, runId: String): File {
        require(runId.matches(RUN_ID_PATTERN)) { "Invalid natural-wake run id" }
        return File(File(context.filesDir, STATE_DIRECTORY), "$runId.json")
    }

    private fun writeState(file: File, state: JSONObject) {
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "Cannot create natural-wake state directory" }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(state.toString(), Charsets.UTF_8)
        check(temporary.renameTo(file) || run {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }) { "Cannot persist natural-wake state" }
    }

    private fun readState(file: File): JSONObject = checkNotNull(file.takeIf(File::isFile)) {
        "Natural-wake state is missing; run prepare first or clean the isolated Android user"
    }.readText(Charsets.UTF_8).let(::JSONObject)

    private fun ElymBotDatabase.queryScheduledRunsForTask(taskId: String) =
        openHelper.readableDatabase.query(
            "SELECT * FROM scheduled_task_run_inbox WHERE taskId = ? ORDER BY triggeredAtEpochMillis, runId",
            arrayOf<Any>(taskId),
        ).use { cursor ->
            val runIdIndex = cursor.getColumnIndexOrThrow("runId")
            val taskIdIndex = cursor.getColumnIndexOrThrow("taskId")
            val originIndex = cursor.getColumnIndexOrThrow("origin")
            val statusIndex = cursor.getColumnIndexOrThrow("status")
            val sessionIdIndex = cursor.getColumnIndexOrThrow("sessionId")
            val turnSequenceIndex = cursor.getColumnIndexOrThrow("turnSequence")
            val receiptPendingIndex = cursor.getColumnIndexOrThrow("receiptPending")
            val triggeredAtIndex = cursor.getColumnIndexOrThrow("triggeredAtEpochMillis")
            val updatedAtIndex = cursor.getColumnIndexOrThrow("updatedAtEpochMillis")
            val values = mutableListOf<ScheduledRunInboxProbe>()
            while (cursor.moveToNext()) {
                values += ScheduledRunInboxProbe(
                    runId = cursor.getString(runIdIndex),
                    taskId = cursor.getString(taskIdIndex),
                    origin = cursor.getString(originIndex),
                    status = cursor.getString(statusIndex),
                    sessionId = cursor.getString(sessionIdIndex),
                    turnSequence = if (cursor.isNull(turnSequenceIndex)) null else cursor.getLong(turnSequenceIndex),
                    receiptPending = cursor.getInt(receiptPendingIndex) != 0,
                    triggeredAtEpochMillis = cursor.getLong(triggeredAtIndex),
                    updatedAtEpochMillis = cursor.getLong(updatedAtIndex),
                )
            }
            values
        }

    private data class ScheduledRunInboxProbe(
        val runId: String,
        val taskId: String,
        val origin: String,
        val status: String,
        val sessionId: String?,
        val turnSequence: Long?,
        val receiptPending: Boolean,
        val triggeredAtEpochMillis: Long,
        val updatedAtEpochMillis: Long,
    )

    private companion object {
        const val STAGE_ARGUMENT = "t03A08NaturalWakeStage"
        const val RUN_ID_ARGUMENT = "t03A08NaturalWakeId"
        const val DELAY_SECONDS_ARGUMENT = "t03A08NaturalWakeDelaySeconds"
        const val MODEL_BASE_URL_ARGUMENT = "t03A08NaturalWakeModelBaseUrl"
        const val PROCESS_LEFT_ARGUMENT = "t03A08NaturalWakeProcessLeftAtEpochMillis"
        const val CHECK_BEFORE_ARGUMENT = "t03A08NaturalWakeCheckBeforeEpochMillis"
        const val DEFAULT_DELAY_SECONDS = 180L
        const val MIN_DELAY_SECONDS = 90L
        const val MAX_DELAY_SECONDS = 900L
        const val REQUIRED_CHECK_DELAY_MILLIS = 11 * 60 * 1_000L
        const val MAX_CHECK_AFTER_DUE_MILLIS = 14 * 60 * 1_000L
        const val MAX_CHECK_START_GAP_MILLIS = 2 * 60 * 1_000L
        const val MAX_TRIGGER_EARLY_SKEW_MILLIS = 5_000L
        const val WORK_ENQUEUE_TIMEOUT_MILLIS = 15_000L
        const val WORK_POLL_INTERVAL_MILLIS = 100L
        const val WORK_QUERY_TIMEOUT_SECONDS = 5L
        const val NEXT_WAKE_SCHEDULE_SKEW_MILLIS = 5 * 60 * 1_000L
        const val WAKE_WORK_NAME = "scheduled-task-next-due"
        const val SCHEDULED_TASKS_PLUGIN_ID = "scheduled-tasks"
        const val OPENAI_COMPATIBLE_PROVIDER = "openai-compatible"
        const val SCHEDULED_ORIGIN = "SCHEDULED"
        const val DEFAULT_MODEL_BASE_URL = "http://127.0.0.1:18463/v1"
        const val STATE_DIRECTORY = "t03-a08-natural-wake"
        const val REPLY_MARKER = "T03_A08_NATURAL_WAKE_OK"
        const val LOG_TAG = "T03NaturalWake"
        val RUN_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,80}")
    }
}
