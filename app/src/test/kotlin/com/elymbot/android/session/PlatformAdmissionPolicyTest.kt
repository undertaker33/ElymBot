package com.elymbot.android.session

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformInboundSource
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAdmissionPolicyTest {
    private val installation = ToolInstallationIdentity("platform", "install-1")
    private val facts = PlatformAdmissionFacts(
        installation, true, PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account"),
        PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT),
            scenes = PlatformMessageScene.entries.associateWith { PlatformSceneCapability(receive = true) },
            identifiesHumanMessages = true,
        ),
        PlatformAccountType.BOT,
        PlatformOwnerIdentity(installation, "account", "owner"),
    )
    private val rules = PlatformAdmissionRules(
        users = setOf("friend"), groups = setOf("group"), communityUsers = setOf("owner", "friend", "other"),
        administrators = setOf("admin"),
    )

    private fun route(scene: PlatformMessageScene, actor: String = "friend") = MessageRoute(
        "platform", "group", "account", actor, installation, scene,
        contentId = if (scene == PlatformMessageScene.COMMENT) "post" else null,
        threadId = if (scene == PlatformMessageScene.COMMENT) "thread" else null,
    )

    private fun message(route: MessageRoute, vararg segments: AgentMessageSegment) =
        AgentMessage("message", origin = route, segments = segments.toList())

    @Test
    fun accountBindingIsIndependentOfAdministratorAndInvalidatedByIdentityChanges() {
        val owner = message(route(PlatformMessageScene.PRIVATE, "owner"), AgentMessageSegment.Text("hello"))
        val accepted = platformAdmission(facts, rules, owner, PlatformMessageAuthorship.OTHER)
        assertEquals(PlatformActorKind.OWNER, accepted.actor)
        assertTrue(accepted.useMainSession)
        val admin = message(route(PlatformMessageScene.PRIVATE, "admin"), AgentMessageSegment.Text("hello"))
        val adminResult = platformAdmission(facts, rules, admin, PlatformMessageAuthorship.OTHER)
        assertEquals(PlatformActorKind.ADMINISTRATOR, adminResult.actor)
        assertFalse(adminResult.useMainSession)
        val group = owner.copy(origin = route(PlatformMessageScene.GROUP, "owner"),
            segments = listOf(AgentMessageSegment.Mention("account")))
        val groupDecision = platformAdmission(facts, rules, group, PlatformMessageAuthorship.OTHER)
        assertFalse(groupDecision.useMainSession)
        assertEquals(PlatformActorKind.OTHER, groupDecision.actor)
        val shared = platformAdmission(facts.copy(accountType = PlatformAccountType.SHARED), rules, owner, PlatformMessageAuthorship.OTHER)
        assertEquals(PlatformActorKind.OTHER, shared.actor)
        assertFalse(shared.useMainSession)
        val changed = facts.copy(runtime = facts.runtime.copy(accountId = "new"))
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(changed, rules, owner, PlatformMessageAuthorship.OTHER).action)
        val reinstalled = facts.copy(installation = ToolInstallationIdentity("platform", "install-2"))
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(reinstalled, rules, owner, PlatformMessageAuthorship.OTHER).action)
        val newOwner = owner.copy(origin = owner.origin.copy(accountId = "new"))
        assertFalse(platformAdmission(changed, rules, newOwner, PlatformMessageAuthorship.OTHER).useMainSession)
    }

    @Test
    fun groupUsesRealMentionsAndScopedAllowListsAndBackfillNeverTriggers() {
        val group = route(PlatformMessageScene.GROUP)
        val text = message(group, AgentMessageSegment.Text("@account"))
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(facts, rules, text, PlatformMessageAuthorship.OTHER).action)
        val mention = message(group, AgentMessageSegment.Mention("account"))
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, rules, mention, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules, mention, PlatformMessageAuthorship.OTHER, PlatformInboundSource.BACKFILL).action)
        val publicRules = rules.copy(publicGroupHistory = setOf("group"))
        val backfill = platformAdmission(facts, publicRules, mention, PlatformMessageAuthorship.OTHER, PlatformInboundSource.BACKFILL)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, backfill.action)
        assertTrue(backfill.publicGroupHistory)
        val memberRules = rules.copy(users = emptySet(), groups = emptySet(), groupMembers = setOf(PlatformGroupMember("group", "friend")))
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, memberRules, mention, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, memberRules, mention.copy(origin = group.copy(actorId = "stranger")), PlatformMessageAuthorship.OTHER).action)
    }

    @Test
    fun openGroupMemberPolicyStillRequiresMentionToTrigger() {
        val openGroup = rules.copy(
            privateMode = PlatformPrivateMode.OWNER_ONLY,
            groupRules = mapOf("group" to PlatformGroupRules(
                memberIds = null,
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        )
        val group = route(PlatformMessageScene.GROUP, "unselected-member")

        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(
            facts, openGroup, message(group, AgentMessageSegment.Mention("account")), PlatformMessageAuthorship.OTHER,
        ).action)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(
            facts, openGroup, message(group, AgentMessageSegment.Text("ordinary group text")), PlatformMessageAuthorship.OTHER,
        ).action)
    }

    @Test
    fun communityContinuationRequiresSameAuthorContentThreadAndConfirmedParent() {
        val route = route(PlatformMessageScene.COMMENT)
        val first = message(route, AgentMessageSegment.Mention("account"))
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, rules, first, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules.copy(communityUsers = emptySet()), first, PlatformMessageAuthorship.OTHER).action)
        val reference = MessageReference(route, "bot-reply", "root")
        val followUp = message(route, AgentMessageSegment.Text("more")).copy(reference = reference)
        val parent = ConfirmedCommunityReply(route, "bot-reply", "root", "account", "friend")
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, rules, followUp, PlatformMessageAuthorship.OTHER, confirmedParent = parent).action)
        val third = followUp.copy(origin = route.copy(actorId = "other"))
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules, third, PlatformMessageAuthorship.OTHER, confirmedParent = parent).action)
        val independent = third.copy(segments = listOf(AgentMessageSegment.Mention("account")))
        val independentResult = platformAdmission(facts, rules, independent, PlatformMessageAuthorship.OTHER, confirmedParent = parent)
        assertEquals(PlatformAdmissionAction.TRIGGER, independentResult.action)
        assertEquals(PlatformActorKind.OTHER, independentResult.actor)
        assertFalse(independentResult.useMainSession)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules, followUp, PlatformMessageAuthorship.OTHER, confirmedParent = parent.copy(route = route.copy(contentId = "other-post"))).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules, followUp, PlatformMessageAuthorship.OTHER, confirmedParent = parent.copy(authorAccountId = "other")).action)
    }

    @Test
    fun selfEventsRequireVerifiedAuthorship() {
        val own = message(route(PlatformMessageScene.PRIVATE, "account"), AgentMessageSegment.Text("hello"))
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, rules, own, PlatformMessageAuthorship.UNKNOWN).action)
        assertEquals(PlatformAdmissionAction.ECHO, platformAdmission(facts, rules, own, PlatformMessageAuthorship.AGENT_ECHO).action)
        assertEquals(PlatformAdmissionAction.HUMAN, platformAdmission(facts, rules, own, PlatformMessageAuthorship.HUMAN).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts.copy(capabilities = facts.capabilities.copy(identifiesHumanMessages = false)), rules, own, PlatformMessageAuthorship.HUMAN).action)
    }

    @Test
    fun conversationRulesKeepOwnersMembersTopicsAndTriggersSeparate() {
        val groupScope = PlatformGroupRules(
            memberIds = setOf("friend"), topicIds = setOf("topic-1"),
            triggers = setOf(PlatformGroupTrigger.REPLY),
        )
        val scoped = rules.copy(
            privateMode = PlatformPrivateMode.OWNER_ONLY,
            groupRules = mapOf(
                "group" to groupScope,
                "other-group" to groupScope,
            ),
            readOnlyChannels = setOf("channel"),
        )
        val private = message(route(PlatformMessageScene.PRIVATE), AgentMessageSegment.Text("hello"))
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, scoped, private, PlatformMessageAuthorship.OTHER).action)
        val owner = private.copy(origin = private.origin.copy(actorId = "owner"))
        assertTrue(platformAdmission(facts, scoped, owner, PlatformMessageAuthorship.OTHER).useMainSession)
        val group = message(route(PlatformMessageScene.GROUP).copy(threadId = "topic-1"), AgentMessageSegment.Mention("account"))
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(facts, scoped, group, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, scoped, group, PlatformMessageAuthorship.OTHER,
            confirmedBotReply = true).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, scoped,
            group.copy(origin = group.origin.copy(threadId = "topic-2")), PlatformMessageAuthorship.OTHER, confirmedBotReply = true).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, scoped,
            group.copy(origin = group.origin.copy(actorId = "stranger")), PlatformMessageAuthorship.OTHER, confirmedBotReply = true).action)
        val disabledRules = scoped.copy(
            groupRules = scoped.groupRules + ("group" to groupScope.copy(enabled = false)),
        )
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(
            facts, disabledRules, group, PlatformMessageAuthorship.OTHER, confirmedBotReply = true,
        ).action)
        val otherGroup = group.copy(origin = group.origin.copy(conversationId = "other-group"))
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(
            facts, disabledRules, otherGroup, PlatformMessageAuthorship.OTHER, confirmedBotReply = true,
        ).action)
        assertTrue(platformAdmission(facts, disabledRules, owner, PlatformMessageAuthorship.OTHER).useMainSession)
        val channel = message(route(PlatformMessageScene.CHANNEL).copy(conversationId = "channel", actorId = null), AgentMessageSegment.Text("post"))
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(facts, scoped, channel, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.REJECT, platformAdmission(facts, scoped,
            channel.copy(origin = channel.origin.copy(conversationId = "other")), PlatformMessageAuthorship.OTHER).action)
    }

    @Test
    fun directedCommandsAndMentionsUseSeparateTriggers() {
        val scoped = rules.copy(privateMode = PlatformPrivateMode.ALLOWLIST,
            groupRules = mapOf("group" to PlatformGroupRules(triggers = setOf(PlatformGroupTrigger.COMMAND))))
        val group = route(PlatformMessageScene.GROUP)
        val command = message(group, AgentMessageSegment.Text("/help@bot"), AgentMessageSegment.Mention("account"))
        assertEquals(PlatformAdmissionAction.TRIGGER, platformAdmission(facts, scoped, command, PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(facts, scoped,
            message(group, AgentMessageSegment.Mention("account")), PlatformMessageAuthorship.OTHER).action)
        assertEquals(PlatformAdmissionAction.CONTEXT_ONLY, platformAdmission(facts, scoped,
            message(group, AgentMessageSegment.Text("/help@bot")), PlatformMessageAuthorship.OTHER).action)
    }
}
