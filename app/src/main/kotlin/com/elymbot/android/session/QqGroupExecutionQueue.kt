package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ToolInstallationIdentity

/** The shared execution lane contains no session history or control authority. */
internal data class QqGroupExecutionScope(
    val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val groupRoute: String,
)

/**
 * Call with the currently authenticated handle identity, account and settings. A null result
 * leaves the member's ordinary session queue in effect.
 */
internal fun qqGroupExecutionScope(
    item: PlatformInboundInboxEntity,
    identity: ToolInstallationIdentity,
    authenticatedAccountId: String?,
    publicGroupHistoryGroupIds: Set<String>,
): QqGroupExecutionScope? {
    if (identity.pluginId != "qq" || item.pluginId != identity.pluginId ||
        item.installationInstanceId != identity.instanceId || item.channelId != "qq" ||
        item.accountId != authenticatedAccountId || item.accountId.isBlank() ||
        item.processing != "TRIGGER_AGENT" || item.historyVisibility != "GROUP_MEMBER"
    ) return null
    val route = QQ_MEMBER_ROUTE.matchEntire(item.conversationId) ?: return null
    val (groupId, memberId) = route.destructured
    if (memberId != item.actorId || groupId !in publicGroupHistoryGroupIds) return null
    return QqGroupExecutionScope(
        item.pluginId, item.installationInstanceId, item.channelId, item.accountId, "group:$groupId",
    )
}

/**
 * The caller reads the scoped rows in host insertion order and claims the head in the same
 * database transaction. A running member blocks all later members of that group.
 */
internal fun canStartQqGroupTrigger(
    item: PlatformInboundInboxEntity,
    pendingInReceiptOrder: List<PlatformInboundInboxEntity>,
): Boolean =
    item.status == "QUEUED" && pendingInReceiptOrder.none { it.status == "RUNNING" } &&
        pendingInReceiptOrder.firstOrNull { it.status == "QUEUED" }?.id == item.id

/**
 * A queue lane never grants control. The caller must recheck live platform authorization and
 * obtain the running inbox from the active execution before submitting a control.
 */
internal fun isAuthorizedQqMemberTurnControl(
    running: PlatformInboundInboxEntity,
    candidate: PlatformInboundInboxEntity,
    initiator: AgentTurnInitiator?,
    identity: ToolInstallationIdentity,
    authenticatedAccountId: String?,
): Boolean {
    if (identity.pluginId != "qq" || running.pluginId != identity.pluginId ||
        running.installationInstanceId != identity.instanceId || running.channelId != "qq" ||
        running.accountId.isBlank() || running.accountId != authenticatedAccountId ||
        running.status != "RUNNING" || candidate.status != "QUEUED" ||
        running.processing != "TRIGGER_AGENT" || candidate.processing != "TRIGGER_AGENT" ||
        running.historyVisibility != "GROUP_MEMBER" || candidate.historyVisibility != "GROUP_MEMBER" ||
        candidate.pluginId != running.pluginId || candidate.installationInstanceId != running.installationInstanceId ||
        candidate.channelId != running.channelId || candidate.accountId != running.accountId ||
        candidate.sessionId != running.sessionId || candidate.conversationId != running.conversationId ||
        candidate.actorId != running.actorId || candidate.id == running.id
    ) return false
    val route = QQ_MEMBER_ROUTE.matchEntire(running.conversationId) ?: return false
    if (route.groupValues[2] != running.actorId) return false
    return initiator?.route == MessageRoute(
        running.channelId, running.conversationId, running.accountId, running.actorId,
    ) && initiator.messageId == running.messageId
}

private val QQ_MEMBER_ROUTE = Regex("group:([0-9]{1,20}):member:([0-9]{1,20})")
