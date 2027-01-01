package com.elymbot.android.session

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformInboundSource
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.ToolInstallationIdentity

/** All identities here come from the host's live installation, binding and event verification. */
internal data class PlatformAdmissionFacts(
    val installation: ToolInstallationIdentity,
    val installationActive: Boolean,
    val runtime: PlatformRuntimeState,
    val capabilities: PlatformCapabilities,
    val accountType: PlatformAccountType,
    val owner: PlatformOwnerIdentity? = null,
    val platformId: String = installation.pluginId,
)

data class PlatformOwnerIdentity(
    val installation: ToolInstallationIdentity,
    val accountId: String,
    val actorId: String,
)

data class PlatformAdmissionRules(
    val whitelistEnabled: Boolean = true,
    val users: Set<String> = emptySet(),
    val privateUsers: Set<String> = emptySet(),
    val groups: Set<String> = emptySet(),
    val groupMembers: Set<PlatformGroupMember> = emptySet(),
    val communityUsers: Set<String> = emptySet(),
    val administrators: Set<String> = emptySet(),
    val administratorPrivateBypass: Boolean = true,
    val administratorGroupBypass: Boolean = true,
    val publicGroupHistory: Set<String> = emptySet(),
    val privateWakeRequired: Boolean = false,
    val wakeWords: List<String> = emptyList(),
    val administratorWakeOnly: Boolean = false,
    val groupMentionTriggers: Boolean = true,
    val mentionOnlyTriggers: Boolean = true,
    val commandsTrigger: Boolean = false,
    val blockedPatterns: List<String> = emptyList(),
    val groupMentionAllTriggers: Boolean = false,
    val privateRateLimit: PlatformRateLimitSettings? = null,
    val groupRateLimit: PlatformRateLimitSettings? = null,
    val commandAliases: Map<String, String> = emptyMap(),
    val commandsAdminOnly: Boolean = true,
    val replyWhenPermissionDenied: Boolean = false,
    /** Optional conversation-specific policy used by platforms with independently configured chats. */
    val privateMode: PlatformPrivateMode? = null,
    val groupRules: Map<String, PlatformGroupRules> = emptyMap(),
    val readOnlyChannels: Set<String> = emptySet(),
)

data class PlatformGroupMember(val groupId: String, val actorId: String)

enum class PlatformPrivateMode { OWNER_ONLY, ALLOWLIST, ALL, DISABLED }
enum class PlatformGroupTrigger { MENTION, REPLY, COMMAND, ALL }

/** Null member/topic sets mean all members/topics of this explicitly enabled group. */
data class PlatformGroupRules(
    val enabled: Boolean = true,
    val memberIds: Set<String>? = null,
    val topicIds: Set<String>? = null,
    val triggers: Set<PlatformGroupTrigger> = setOf(PlatformGroupTrigger.MENTION, PlatformGroupTrigger.REPLY, PlatformGroupTrigger.COMMAND),
)

/** Preserve QQ's existing user, private, group and member grants in the host's route vocabulary. */
internal fun QqPlatformSettings.toPlatformAdmissionRules(): PlatformAdmissionRules = PlatformAdmissionRules(
    whitelistEnabled = whitelistEnabled,
    users = allowedUserIds,
    privateUsers = allowedPrivateUserIds,
    groups = allowedGroupIds.mapTo(mutableSetOf()) { "group:$it" },
    groupMembers = allowedGroupMembers.mapTo(mutableSetOf()) { PlatformGroupMember("group:${it.groupId}", it.userId) },
    administrators = adminUserIds,
    administratorPrivateBypass = adminPrivateBypassWhitelistEnabled,
    administratorGroupBypass = adminGroupBypassWhitelistEnabled,
    publicGroupHistory = publicGroupHistoryGroupIds.mapTo(mutableSetOf()) { "group:$it" },
    privateWakeRequired = privateChatRequiresWakeWord,
    wakeWords = wakeWords + triggerWords,
    administratorWakeOnly = wakeWordsAdminOnlyEnabled,
    mentionOnlyTriggers = replyOnAtOnlyEnabled,
    commandsTrigger = true,
    blockedPatterns = if (keywordDetectionEnabled) keywordPatterns else emptyList(),
    groupMentionAllTriggers = !ignoreAtAllEventEnabled,
    privateRateLimit = privateRateLimit?.toPlatformRateLimit(),
    groupRateLimit = groupRateLimit?.toPlatformRateLimit(),
    commandAliases = commandAliases,
)

private fun QqPlatformRateLimitSettings.toPlatformRateLimit() = PlatformRateLimitSettings(
    windowMillis, maxMessages,
    when (strategy) {
        QqPlatformRateLimitStrategy.DROP -> PlatformRateLimitStrategy.DROP
        QqPlatformRateLimitStrategy.STASH -> PlatformRateLimitStrategy.STASH
    },
    maxStashedMessages, maxStashAgeMillis,
)

internal enum class PlatformActorKind {
    OWNER, ADMINISTRATOR, OTHER, HUMAN, AGENT_ECHO, UNVERIFIED_SELF,
}

/** Read from the host's confirmed delivery records for this exact account and thread. */
internal data class ConfirmedCommunityReply(
    val route: MessageRoute,
    val messageId: String,
    val rootMessageId: String,
    val authorAccountId: String,
    val recipientActorId: String,
)

/** A history item may only supply public context for this exact post and root. */
internal fun communityHistoryMatches(
    trigger: AgentMessage, item: AgentMessage, stable: ToolInstallationIdentity, runtime: ToolInstallationIdentity,
): Boolean {
    val context = trigger.communityContext ?: return false
    val itemContext = item.communityContext ?: return false
    val route = item.origin
    return !item.messageId.isNullOrBlank() && !route.actorId.isNullOrBlank() && route.actorId != trigger.origin.accountId &&
        (route.installationIdentity == null || route.installationIdentity in setOf(stable, runtime)) &&
        route.copy(actorId = null, installationIdentity = null) == trigger.origin.copy(actorId = null, installationIdentity = null) &&
        itemContext.rootCommentId == context.rootCommentId && itemContext.postAuthorId == context.postAuthorId &&
        item.reference?.let { reference ->
            reference.rootMessageId != context.rootCommentId ||
                reference.route.copy(actorId = null, installationIdentity = null) !=
                route.copy(actorId = null, installationIdentity = null)
        } != true
}

internal enum class PlatformAdmissionAction { TRIGGER, CONTEXT_ONLY, HUMAN, ECHO, REJECT }

internal data class PlatformAdmissionDecision(
    val action: PlatformAdmissionAction,
    val actor: PlatformActorKind? = null,
    val useMainSession: Boolean = false,
    val publicGroupHistory: Boolean = false,
)

/**
 * Recheck the live account and policy for every event. Neither text mentions nor plugin
 * processing hints grant access. A backfill can only contribute authorized background.
 */
internal fun platformAdmission(
    facts: PlatformAdmissionFacts,
    rules: PlatformAdmissionRules,
    message: AgentMessage,
    authorship: PlatformMessageAuthorship,
    source: PlatformInboundSource = PlatformInboundSource.REAL_TIME,
    confirmedParent: ConfirmedCommunityReply? = null,
    confirmedBotReply: Boolean = false,
    knownCommunityThread: Boolean = false,
    communityMode: Boolean = false,
): PlatformAdmissionDecision {
    val reject = PlatformAdmissionDecision(PlatformAdmissionAction.REJECT)
    val route = message.origin
    val account = facts.runtime.accountId?.takeIf(String::isNotBlank) ?: return reject
    if (!facts.installationActive || facts.installation.instanceId.isBlank() ||
        facts.runtime.phase != PlatformRuntimePhase.CONNECTED ||
        route.installationIdentity != facts.installation || route.channelId != facts.platformId ||
        route.accountId != account || route.conversationId.isBlank() ||
        facts.accountType !in facts.capabilities.accountTypes ||
        facts.capabilities.scenes[route.scene]?.receive != true
    ) return reject

    // Channel posts may have no individual sender. They are never a trigger or a reply target.
    if (route.scene == PlatformMessageScene.CHANNEL) {
        return if (route.conversationId in rules.readOnlyChannels && authorship == PlatformMessageAuthorship.OTHER)
            PlatformAdmissionDecision(PlatformAdmissionAction.CONTEXT_ONLY, PlatformActorKind.OTHER) else reject
    }
    val actor = route.actorId?.takeIf(String::isNotBlank) ?: return reject

    val self = actor == account
    val kind = when {
        self && authorship == PlatformMessageAuthorship.AGENT_ECHO -> PlatformActorKind.AGENT_ECHO
        self && authorship == PlatformMessageAuthorship.HUMAN && facts.capabilities.identifiesHumanMessages ->
            PlatformActorKind.HUMAN
        self -> PlatformActorKind.UNVERIFIED_SELF
        authorship != PlatformMessageAuthorship.OTHER -> return reject
        facts.accountType == PlatformAccountType.BOT && route.scene != PlatformMessageScene.GROUP &&
            facts.owner?.let { it.installation == facts.installation && it.accountId == account && it.actorId == actor } == true ->
            PlatformActorKind.OWNER
        actor in rules.administrators -> PlatformActorKind.ADMINISTRATOR
        else -> PlatformActorKind.OTHER
    }
    if (kind == PlatformActorKind.AGENT_ECHO) return PlatformAdmissionDecision(PlatformAdmissionAction.ECHO, kind)
    if (kind == PlatformActorKind.UNVERIFIED_SELF) return reject.copy(actor = kind)
    // Human messages are recorded by the host without starting a turn.
    if (kind == PlatformActorKind.HUMAN) {
        return if (source == PlatformInboundSource.REAL_TIME) PlatformAdmissionDecision(PlatformAdmissionAction.HUMAN, kind)
        else reject.copy(actor = kind)
    }
    val admin = actor in rules.administrators
    val owner = kind == PlatformActorKind.OWNER
    val scene = route.scene
    val communityContext = message.communityContext
    val community = scene in setOf(PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION) &&
        (communityMode || communityContext != null)
    // A comment must be tied to a specific public post and root. An incomplete
    // observation cannot select a conversation or a reply destination.
    if (community && (communityContext == null || communityContext.postAuthorId.isBlank() || communityContext.postBody.isBlank() ||
            route.contentId.isNullOrBlank() || route.threadId.isNullOrBlank() ||
            communityContext.rootCommentId != route.threadId ||
            message.reference?.let { reference ->
                reference.rootMessageId != route.threadId || reference.route.copy(actorId = null) != route.copy(actorId = null)
            } == true)
    ) return reject.copy(actor = kind)
    val allowed = when (scene) {
        PlatformMessageScene.PRIVATE -> when (rules.privateMode) {
            PlatformPrivateMode.OWNER_ONLY -> owner
            PlatformPrivateMode.ALLOWLIST -> actor in rules.privateUsers || owner
            PlatformPrivateMode.ALL -> true
            PlatformPrivateMode.DISABLED -> false
            null -> !rules.whitelistEnabled || actor in rules.users || actor in rules.privateUsers || owner ||
                (admin && rules.administratorPrivateBypass)
        }
        PlatformMessageScene.GROUP -> if (rules.privateMode != null) {
            val group = rules.groupRules[route.conversationId]
            group != null && group.enabled && (group.memberIds == null || actor in group.memberIds) &&
                (group.topicIds == null || route.threadId in group.topicIds)
        } else !rules.whitelistEnabled || actor in rules.users || route.conversationId in rules.groups ||
            PlatformGroupMember(route.conversationId, actor) in rules.groupMembers || (admin && rules.administratorGroupBypass)
        PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION ->
            if (community) owner || !rules.whitelistEnabled || actor in rules.communityUsers ||
                knownCommunityThread || (communityContext?.postAuthorId == account && message.messageId == route.threadId)
            else !route.contentId.isNullOrBlank() && !route.threadId.isNullOrBlank() && actor in rules.communityUsers
        else -> false
    }
    if (!allowed) return reject.copy(actor = kind)
    val publicHistory = scene == PlatformMessageScene.GROUP && route.conversationId in rules.publicGroupHistory || community
    val context = PlatformAdmissionDecision(PlatformAdmissionAction.CONTEXT_ONLY, kind, publicGroupHistory = publicHistory)
    if (source == PlatformInboundSource.BACKFILL) {
        return if (scene == PlatformMessageScene.PRIVATE || publicHistory && (!community || knownCommunityThread)) context
            else reject.copy(actor = kind)
    }
    val mentioned = message.segments.any { it is AgentMessageSegment.Mention && !it.all && it.accountId == account }
    val mentionedAll = scene == PlatformMessageScene.GROUP && rules.groupMentionAllTriggers &&
        message.segments.any { it is AgentMessageSegment.Mention && it.all }
    val text = message.segments.filterIsInstance<AgentMessageSegment.Text>().joinToString("") { it.value }
    val command = rules.commandsTrigger && text.trimStart().startsWith("/")
    val hasOtherContent = message.segments.any {
        it !is AgentMessageSegment.Mention && (it !is AgentMessageSegment.Text || it.value.isNotBlank())
    }
    val wake = (!rules.administratorWakeOnly || admin || owner) &&
        rules.wakeWords.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
    val directCommunityReply = confirmedParent?.let { parent ->
        val reference = message.reference
        reference != null && parent.route.installationIdentity == facts.installation &&
            parent.route.channelId == route.channelId && parent.route.accountId == account &&
            parent.route.conversationId == route.conversationId &&
            !route.contentId.isNullOrBlank() && parent.route.contentId == route.contentId &&
            !route.threadId.isNullOrBlank() && parent.route.threadId == route.threadId &&
            parent.authorAccountId == account && parent.recipientActorId == actor &&
            parent.messageId.isNotBlank() && reference.messageId == parent.messageId &&
            !reference.rootMessageId.isNullOrBlank() && reference.rootMessageId == parent.rootMessageId &&
            reference.route.copy(actorId = null) == route.copy(actorId = null)
    } == true
    val trigger = when (scene) {
        PlatformMessageScene.PRIVATE -> !rules.privateWakeRequired || wake || command
        PlatformMessageScene.GROUP -> if (rules.privateMode != null) {
            val triggers = rules.groupRules[route.conversationId]?.triggers.orEmpty()
            PlatformGroupTrigger.ALL in triggers ||
                (PlatformGroupTrigger.COMMAND in triggers && mentioned && text.trimStart().startsWith("/")) ||
                (PlatformGroupTrigger.MENTION in triggers && mentioned && !text.trimStart().startsWith("/")) ||
                (PlatformGroupTrigger.REPLY in triggers && confirmedBotReply)
        } else (rules.groupMentionTriggers && (mentioned || mentionedAll) &&
            (rules.mentionOnlyTriggers || hasOtherContent)) || wake || command
        PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION ->
            if (community) (owner || !rules.whitelistEnabled || actor in rules.communityUsers) &&
                (mentioned || directCommunityReply || confirmedBotReply)
            else mentioned || directCommunityReply
        else -> false
    }
    if (!trigger) {
        return if (scene == PlatformMessageScene.PRIVATE || scene == PlatformMessageScene.GROUP ||
            community && (knownCommunityThread || communityContext?.postAuthorId == account && message.messageId == route.threadId)) context
        else reject.copy(actor = kind)
    }
    if (rules.blockedPatterns.any { pattern ->
            runCatching { Regex(pattern).containsMatchIn(text) }.getOrDefault(true)
        }
    ) return reject.copy(actor = kind)
    return PlatformAdmissionDecision(
        PlatformAdmissionAction.TRIGGER, kind,
        useMainSession = owner && (scene == PlatformMessageScene.PRIVATE ||
            !community && scene in setOf(PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION)),
        publicGroupHistory = publicHistory,
    )
}
