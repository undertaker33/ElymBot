package com.elymbot.android.session

import com.elymbot.android.data.platformConversationScopeId
import com.elymbot.core.contract.*
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityPolicyTest {
    private val installation = ToolInstallationIdentity("community", "installation")
    private val facts = PlatformAdmissionFacts(
        installation, true, PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "bot"),
        PlatformCapabilities(setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT),
            mapOf(PlatformMessageScene.COMMENT to PlatformSceneCapability(receive = true))),
        PlatformAccountType.BOT, PlatformOwnerIdentity(installation, "bot", "owner"),
    )
    private val route = MessageRoute("community", "forum", "bot", "alice", installation,
        PlatformMessageScene.COMMENT, "post", "root")
    private val rules = PlatformAdmissionRules(communityUsers = setOf("alice"))
    private fun message(route: MessageRoute = this.route, segment: AgentMessageSegment = AgentMessageSegment.Text("hello"),
        author: String = "author", id: String = "comment") =
        AgentMessage(id, origin = route, segments = listOf(segment))
            .withCommunityContext(CommunityMessageContext(author, "Post body", route.threadId))

    @Test
    fun onlyVerifiedMentionsOrRepliesTriggerAndEachActorIsChecked() {
        fun decide(message: AgentMessage, known: Boolean = false, confirmed: Boolean = false) =
            platformAdmission(facts, rules, message, PlatformMessageAuthorship.OTHER,
                confirmedBotReply = confirmed, knownCommunityThread = known, communityMode = true)
        assertEquals(PlatformAdmissionAction.REJECT, decide(message(segment = AgentMessageSegment.Text("@bot"))).action)
        assertEquals(PlatformAdmissionAction.TRIGGER, decide(message(segment = AgentMessageSegment.Mention("bot"))).action)
        assertEquals(PlatformAdmissionAction.TRIGGER, decide(message(), confirmed = true).action)
        assertEquals(PlatformAdmissionAction.REJECT, decide(message(route.copy(actorId = "bob")), confirmed = true).action)
        val context = decide(message(route.copy(actorId = "bob")), known = true)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, context.action)
        assertTrue(context.publicGroupHistory)
        assertFalse(context.useMainSession)
        val wrongRoot = message().withCommunityContext(CommunityMessageContext("author", "Post body", "other-root"))
        assertEquals(PlatformAdmissionAction.REJECT, decide(wrongRoot, known = true).action)
        assertEquals(PlatformAdmissionAction.REJECT, decide(AgentMessage("x", origin = route,
            segments = listOf(AgentMessageSegment.Mention("bot")))).action)
    }

    @Test
    fun ownPostRootsCreateIndependentContextAndOwnerNeverUsesMainSession() {
        val root = message(id = "root", author = "bot")
        val decision = platformAdmission(facts, rules, root, PlatformMessageAuthorship.OTHER, communityMode = true)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, decision.action)
        val owner = message(route.copy(actorId = "owner"), AgentMessageSegment.Mention("bot"))
        val result = platformAdmission(facts, rules, owner, PlatformMessageAuthorship.OTHER, communityMode = true)
        assertEquals(PlatformActorKind.OWNER, result.actor)
        assertEquals(PlatformAdmissionAction.TRIGGER, result.action)
        assertFalse(result.useMainSession)
        val shared = platformAdmission(facts.copy(accountType = PlatformAccountType.SHARED), rules, owner,
            PlatformMessageAuthorship.OTHER, communityMode = true)
        assertEquals(PlatformAdmissionAction.REJECT, shared.action)
        assertEquals(platformConversationScopeId(installation, route, true),
            platformConversationScopeId(installation, route.copy(actorId = "bob"), true))
        assertFalse(platformConversationScopeId(installation, route, true) ==
            platformConversationScopeId(installation, route.copy(threadId = "other-root"), true))
    }

    @Test
    fun publicHistoryIncludesOtherAuthorsOnlyWithinTheVerifiedRoot() {
        val trigger = message(segment = AgentMessageSegment.Mention("bot"), id = "trigger")
        val root = message(route.copy(actorId = "bob"), id = "root")
        val earlier = message(route.copy(actorId = "carol"), id = "earlier")
        assertTrue(communityHistoryMatches(trigger, root, installation, installation))
        assertTrue(communityHistoryMatches(trigger, earlier, installation, installation))
        assertFalse(communityHistoryMatches(trigger, message(route.copy(actorId = "bot")), installation, installation))
        assertFalse(communityHistoryMatches(trigger, message(route.copy(threadId = "other-root")), installation, installation))
        assertFalse(communityHistoryMatches(trigger, message(route.copy(contentId = "other-post")), installation, installation))
        assertFalse(communityHistoryMatches(trigger, message(route.copy(accountId = "other-account")), installation, installation))
        assertFalse(communityHistoryMatches(trigger, message(route.copy(installationIdentity =
            ToolInstallationIdentity("community", "other-install"))), installation, installation))
    }

    @Test
    fun mentionWithoutObservableParentRepliesToTheCommentInItsRealRoot() {
        val trigger = message(segment = AgentMessageSegment.Mention("bot"), id = "child")
        assertEquals(MessageReference(route, "child", "root", "child"), communityReplyReference(route, trigger))
        assertEquals(null, communityReplyReference(route.copy(threadId = "wrong"), trigger))
    }

    @Test
    fun automaticSwitchWindowAndSharedLimitAreIndependent() {
        val base = communityPlatformAccountDefaults(PlatformAccountType.SHARED)
        val night = base.copy(
            hosting = PlatformHostingSettings(PlatformHostingMode.TIME_WINDOW, windowStart = LocalTime.of(22, 0),
                windowEnd = LocalTime.of(6, 0), zone = ZoneOffset.UTC),
            rules = base.rules.copy(whitelistEnabled = false), communityReplyLimit = 3,
        )
        fun time(value: String) = Instant.parse("2027-01-01T${value}Z").toEpochMilli()
        assertTrue(communityReplyAvailable(night, time("23:00:00"), 2))
        assertFalse(communityReplyAvailable(night, time("23:00:00"), 3))
        assertFalse(communityReplyAvailable(night, time("06:00:00"), 0))
        assertTrue(communityReplyAvailable(night, time("22:00:00"), 0))
        assertFalse(communityReplyAvailable(night.copy(communityReplyLimit = null), time("23:00:00"), 0))
        val whitelist = night.copy(rules = night.rules.copy(whitelistEnabled = true), communityReplyLimit = null)
        assertTrue(communityReplyAvailable(whitelist, time("02:00:00"), 100))
        assertFalse(communityReplyAvailable(whitelist.copy(hosting = whitelist.hosting.copy(autoReplyEnabled = false)),
            time("02:00:00"), 0))
        assertFalse(communityReplyAvailable(whitelist.copy(hosting = whitelist.hosting.copy(mode = PlatformHostingMode.AFTER_TIMEOUT)),
            time("02:00:00"), 0))
    }
}
