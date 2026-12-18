package com.elymbot.android.session

import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformInboundSource
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolInstallationIdentity
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformHostingPolicyTest {
    @Test
    fun accountPauseBlocksOldWorkAfterExpiryAndEarlyResume() {
        val paused = PlatformAccountHostingPause(cutoffAt = 100, pausedUntil = 200)
        assertTrue(paused.blocksAutomatic(90, 150))
        assertTrue(paused.blocksAutomatic(150, 250))
        assertFalse(paused.blocksAutomatic(201, 250))
        val resumed = PlatformAccountHostingPause(cutoffAt = 150, pausedUntil = null)
        assertTrue(resumed.blocksAutomatic(120, 160))
        assertFalse(resumed.blocksAutomatic(151, 160))
    }

    private class TestClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
        override fun instant(): Instant = now
        fun advanceSeconds(seconds: Long) { now = now.plusSeconds(seconds) }
    }

    private val clock = TestClock(Instant.parse("2026-12-17T12:00:00Z"))
    private val policy = PlatformHostingPolicy(clock)
    private val key = PlatformHostingKey(ToolInstallationIdentity("platform", "instance"), "account", "private:a")
    private val initial = PlatformHostingState(key)
    private val settings = PlatformHostingSettings(PlatformHostingMode.AFTER_TIMEOUT)

    @Test
    fun qqMasterSwitchPreservesModesAndMigratesManualSettings() {
        val defaults = platformAccountDefaults(PlatformAccountType.SHARED, qq = true)
        assertFalse(defaults.hosting.autoReplyEnabled)
        assertTrue(platformAccountDefaults(PlatformAccountType.BOT, qq = true).hosting.autoReplyEnabled)
        for (enabled in listOf(false, true)) {
            val legacy = defaults.copy(hosting = PlatformHostingSettings(PlatformHostingMode.MANUAL, manualEnabled = enabled))
            val migrated = normalizeQqHosting(legacy).hosting
            assertEquals(PlatformHostingMode.ALWAYS, migrated.mode)
            assertEquals(enabled, migrated.autoReplyEnabled)
            assertEquals(if (enabled) PlatformHostingAction.RESPOND else PlatformHostingAction.RECORD,
                policy.onTrigger(initial, migrated, PlatformInboundSource.REAL_TIME).action)
        }
        val pending = policy.onTrigger(initial, settings, PlatformInboundSource.REAL_TIME).state
        val off = settings.copy(autoReplyEnabled = false)
        val stopped = policy.onDue(pending, off)
        assertEquals(PlatformHostingAction.RECORD, stopped.action)
        assertTrue(stopped.cancelUnsent)
        assertNull(stopped.state.firstUnansweredAt)
        val reopened = off.copy(autoReplyEnabled = true)
        assertEquals(settings, reopened)
        assertEquals(PlatformHostingAction.WAIT, policy.onTrigger(stopped.state, reopened, PlatformInboundSource.REAL_TIME).action)
    }

    @Test
    fun firstTriggerOwnsDeadlineAcrossRestartAndOtherConversations() {
        val first = policy.onTrigger(initial, settings, PlatformInboundSource.REAL_TIME)
        assertEquals(PlatformHostingAction.WAIT, first.action)
        val due = first.dueAt
        clock.advanceSeconds(8 * 60)
        val second = policy.onTrigger(first.state, settings, PlatformInboundSource.REAL_TIME)
        assertEquals(due, second.dueAt)
        val other = policy.onTrigger(PlatformHostingState(key.copy(conversationId = "private:b")), settings, PlatformInboundSource.REAL_TIME)
        assertTrue(other.dueAt!! > due!!)
        clock.advanceSeconds(2 * 60)
        val restarted = PlatformHostingPolicy(clock)
        assertEquals(PlatformHostingAction.RESPOND, restarted.onDue(second.state, settings).action)
        assertEquals(PlatformHostingAction.WAIT, restarted.onDue(other.state, settings).action)
        assertNull(restarted.onDelivered(second.state).firstUnansweredAt)
    }

    @Test
    fun humanTakeoverPausesSharedAndDoesNotReplayPausedOrBackfilledMessages() {
        val pending = policy.onTrigger(initial, settings, PlatformInboundSource.REAL_TIME).state
        val human = policy.onHuman(pending, settings, PlatformAccountType.SHARED, manualTakeover = false)
        assertTrue(human.cancelUnsent)
        assertNull(human.state.firstUnansweredAt)
        assertEquals(clock.millis() + settings.humanPauseMillis, human.state.pausedUntil)
        clock.advanceSeconds(60)
        val paused = policy.onTrigger(human.state, settings, PlatformInboundSource.REAL_TIME)
        assertEquals(PlatformHostingAction.RECORD, paused.action)
        clock.advanceSeconds(29 * 60)
        val resumed = policy.onDue(paused.state, settings)
        assertEquals(PlatformHostingAction.RECORD, resumed.action)
        assertNull(resumed.state.pausedUntil)
        val old = policy.onTrigger(resumed.state, settings, PlatformInboundSource.BACKFILL)
        assertNull(old.state.firstUnansweredAt)
        assertEquals(PlatformHostingAction.WAIT, policy.onTrigger(old.state, settings, PlatformInboundSource.REAL_TIME).action)
        val bot = policy.onHuman(pending, settings, PlatformAccountType.BOT, manualTakeover = false)
        assertFalse(bot.cancelUnsent)
        assertEquals(pending, bot.state)
        assertTrue(policy.onHuman(pending, settings, PlatformAccountType.BOT, manualTakeover = true).cancelUnsent)
    }

    @Test
    fun windowCrossesMidnightAndEndIsExclusive() {
        val window = settings.copy(
            mode = PlatformHostingMode.TIME_WINDOW, windowStart = LocalTime.of(22, 0),
            windowEnd = LocalTime.of(6, 0), zone = ZoneOffset.UTC,
        )
        clock.now = Instant.parse("2026-12-17T23:59:00Z")
        assertEquals(PlatformHostingAction.RESPOND, policy.onTrigger(initial, window, PlatformInboundSource.REAL_TIME).action)
        clock.now = Instant.parse("2026-12-18T05:59:00Z")
        val pending = policy.onTrigger(initial, window, PlatformInboundSource.REAL_TIME).state
        clock.now = Instant.parse("2026-12-18T06:00:00Z")
        val closed = policy.onDue(pending, window)
        assertEquals(PlatformHostingAction.RECORD, closed.action)
        assertTrue(closed.cancelUnsent)
        assertNull(closed.state.firstUnansweredAt)
        assertEquals(PlatformHostingAction.RECORD, policy.onTrigger(initial, window, PlatformInboundSource.REAL_TIME).action)
    }

    @Test
    fun typeSwitchPreservesCustomRulesAndHostingAcrossBothDirections() {
        val shared = platformAccountDefaults(PlatformAccountType.SHARED).copy(
            rules = PlatformAdmissionRules(users = setOf("friend")),
            persona = PlatformPersonaSelection.Persona("persona"),
            hosting = settings,
        )
        assertEquals(PlatformHostingAction.RECORD, policy.onTrigger(initial,
            platformAccountDefaults(PlatformAccountType.SHARED).hosting, PlatformInboundSource.REAL_TIME).action)
        val switched = requireNotNull(switchPlatformAccountType(PlatformAccountType.entries.toSet(), shared, PlatformAccountType.BOT))
        assertEquals(shared.rules, switched.rules)
        assertEquals(shared.hosting, switched.hosting)
        assertEquals(shared.persona, switched.persona)
        assertEquals(shared, switchPlatformAccountType(PlatformAccountType.entries.toSet(), switched, PlatformAccountType.SHARED))
        assertNull(switchPlatformAccountType(setOf(PlatformAccountType.SHARED), shared, PlatformAccountType.BOT))
    }

    @Test
    fun publicContextRequiresConfirmationAndCurrentOwnerForEveryUse() {
        val owner = PlatformOwnerIdentity(key.installation, key.accountId, "owner")
        val route = MessageRoute("platform", "comment", key.accountId, "owner", key.installation,
            PlatformMessageScene.COMMENT, "post", "thread")
        val settings = platformAccountDefaults(PlatformAccountType.SHARED)
        assertFalse(allowsFullPublicContext(settings, route, owner))
        assertEquals(settings, confirmFullPublicContext(settings, owner, explicitlyConfirmed = false))
        val confirmed = confirmFullPublicContext(settings, owner, explicitlyConfirmed = true)
        assertTrue(allowsFullPublicContext(confirmed, route, owner))
        assertFalse(allowsFullPublicContext(confirmed, route.copy(actorId = "other"), owner))
        assertFalse(allowsFullPublicContext(confirmed, route.copy(scene = PlatformMessageScene.PRIVATE), owner))
        val changed = owner.copy(accountId = "new")
        assertFalse(allowsFullPublicContext(confirmed, route, changed))
        val restricted = restrictPublicContextForIdentity(confirmed, changed)
        assertFalse(allowsFullPublicContext(restricted, route, owner))
        val reinstalled = owner.copy(installation = ToolInstallationIdentity("platform", "new"))
        assertFalse(allowsFullPublicContext(confirmed, route, reinstalled))
        val switched = requireNotNull(switchPlatformAccountType(PlatformAccountType.entries.toSet(), confirmed, PlatformAccountType.BOT))
        assertFalse(allowsFullPublicContext(switched, route, owner))
    }

    @Test
    fun stoppedEditsPreserveOnlyExistingConfirmationAndReconnectRechecksIdentity() {
        val owner = PlatformOwnerIdentity(key.installation, key.accountId, "owner")
        val route = MessageRoute("platform", "comment", key.accountId, "owner", key.installation,
            PlatformMessageScene.COMMENT, "post", "thread")
        val restricted = platformAccountDefaults(PlatformAccountType.SHARED)
        val confirmed = confirmFullPublicContext(restricted, owner, true)
        val draft = confirmed.copy(persona = PlatformPersonaSelection.Persona("persona"))
        val saved = resolvePlatformPublicContext(draft, confirmed, key.installation, key.accountId,
            verifiedOwner = null, stoppedEdit = true, confirmPublicFull = false)
        assertEquals(draft, saved)
        assertFalse(allowsFullPublicContext(saved, route, null))
        assertEquals(saved, restrictPublicContextForIdentity(saved, owner))
        assertTrue(allowsFullPublicContext(saved, route, owner))
        val changedOwner = owner.copy(accountId = "other")
        val afterReconnect = restrictPublicContextForIdentity(saved, changedOwner)
        assertEquals(PlatformPublicContext.Restricted, afterReconnect.publicContext)
        assertFalse(allowsFullPublicContext(afterReconnect, route, owner))
        val offlineExpansion = resolvePlatformPublicContext(draft, restricted, key.installation, key.accountId,
            verifiedOwner = null, stoppedEdit = true, confirmPublicFull = true)
        assertEquals(PlatformPublicContext.Restricted, offlineExpansion.publicContext)
        val wrongAccount = resolvePlatformPublicContext(draft, confirmed, key.installation, "other",
            verifiedOwner = null, stoppedEdit = true, confirmPublicFull = false)
        assertEquals(PlatformPublicContext.Restricted, wrongAccount.publicContext)
        val wrongInstall = resolvePlatformPublicContext(draft, confirmed, key.installation.copy(instanceId = "other"), key.accountId,
            verifiedOwner = null, stoppedEdit = true, confirmPublicFull = false)
        assertEquals(PlatformPublicContext.Restricted, wrongInstall.publicContext)
    }

    @Test
    fun humanTakeoverDoesNotRevokeIndependentTaskManagementAuthorization() {
        val app = MessageRoute("app", "main", actorId = "local-user")
        val paused = policy.onHuman(initial, settings, PlatformAccountType.SHARED, manualTakeover = true)
        assertTrue(paused.cancelUnsent)
        assertTrue(scheduledTaskRouteAllows(
            ToolScope.MAIN_SESSION, "main", app, AgentTurnInitiator(app, "message"),
            ScheduledTaskManagementOrigin.APP_MAIN,
        ))
        assertEquals(PlatformHostingAction.RECORD, policy.onDue(paused.state, settings).action)
    }
}
