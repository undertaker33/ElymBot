package com.elymbot.android.session

import com.elymbot.core.contract.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime

class ScheduledTaskAuthorizationTest {
    private val identity = ToolInstallationIdentity("platform", "install")
    private val route = MessageRoute("platform", "private", "account", installationIdentity = identity,
        scene = PlatformMessageScene.PRIVATE)
    private val target = ScheduledTaskTarget(identity, route)
    private val grant = ScheduledTaskToolGrant(identity, "send", "account", ScheduledTaskGrantOrigin.APP_MAIN)
    private val task = ScheduledTask(
        id = "task", revision = 7, title = "Task", prompt = "Run",
        startLocalDateTime = LocalDateTime.parse("2026-12-21T10:00"), timeZoneId = "UTC",
        repeatRule = ScheduledTaskRepeatRule.Daily, endCondition = ScheduledTaskEndCondition.Never,
        enabled = false, nextRunAt = null, creationSource = ScheduledTaskCreationSource.APP,
        createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, target = target, grants = listOf(grant),
    )

    @Test fun expiredStaleAndRevokedConfirmationsCannotResume() = runBlocking {
        var checks = 0
        val authorize: suspend (ScheduledTaskTarget?, ScheduledTaskMonitor?, List<ScheduledTaskToolGrant>) -> Boolean =
            { checkedTarget, _, checkedGrants ->
                checks++
                assertEquals(target, checkedTarget)
                assertEquals(listOf(grant), checkedGrants)
                false
            }
        val lookup: suspend (String) -> ScheduledTask? = { task.takeIf { _ -> it == task.id } }
        assertFalse(scheduledTaskActionAuthorized(null, lookup = lookup, authorize = authorize))
        assertFalse(scheduledTaskActionAuthorized(ScheduledTaskAction.Resume("task", 6), lookup = lookup, authorize = authorize))
        assertEquals(0, checks)
        assertFalse(scheduledTaskActionAuthorized(ScheduledTaskAction.Resume("task", 7), lookup = lookup, authorize = authorize))
        assertFalse(scheduledTaskActionAuthorized(ScheduledTaskAction.RunNow("task", 7), lookup = lookup, authorize = authorize))
        assertEquals(2, checks)
    }

    @Test fun ordinaryReminderCanResumeWithoutPlatform() = runBlocking {
        val reminder = task.copy(target = null, grants = emptyList())
        assertTrue(scheduledTaskActionAuthorized(ScheduledTaskAction.Resume("task", 7),
            lookup = { reminder }, authorize = { t, m, g -> t == null && m == null && g.isEmpty() }))
    }

    @Test fun runningRevocationStopsOnlyCurrentRun() = runBlocking {
        var checks = 0
        var stopped = 0
        val authorize: suspend () -> Boolean = { checks++; false }
        val stop: suspend () -> Unit = { stopped++ }
        assertFalse(scheduledRunAuthorized(current = { false }, authorize = authorize, onRevoked = stop))
        assertEquals(0, checks)
        assertEquals(0, stopped)
        assertFalse(scheduledRunAuthorized(current = { true }, authorize = authorize, onRevoked = stop))
        assertEquals(1, checks)
        assertEquals(1, stopped)
        assertTrue(scheduledRunAuthorized(current = { true }, authorize = { true }, onRevoked = stop))
        assertEquals(1, stopped)
    }
}