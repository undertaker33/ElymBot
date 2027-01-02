package com.elymbot.android.session

import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.core.contract.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

internal data class PlatformAdmissionSnapshot(
    val policy: PlatformAccountPolicySnapshot,
    val decision: PlatformAdmissionDecision,
    val confirmedParent: ConfirmedCommunityReply?,
)

internal fun isWechatPairedRoute(route: MessageRoute, account: String, peer: String?, owner: PlatformOwnerIdentity?): Boolean =
    peer != null && peer.isNotBlank() && peer != account && owner != null && owner.accountId == account && owner.actorId == peer &&
        route.installationIdentity == owner.installation &&
        route.channelId == "wechat" && route.accountId == account && route.scene == PlatformMessageScene.PRIVATE &&
        route.conversationId == peer && route.actorId == peer

/** Resolves only host-owned policy, live account facts and confirmed delivery receipts. */
internal class PlatformHostAdmission(
    private val database: ElymBotDatabase,
    private val policies: PlatformAccountPolicyStore,
    private val active: (ToolInstallationIdentity) -> Boolean,
) {
    suspend fun evaluate(
        identity: ToolInstallationIdentity,
        handle: PlatformPluginHandle,
        message: AgentMessage,
        authorship: PlatformMessageAuthorship,
        source: PlatformInboundSource,
    ): PlatformAdmissionSnapshot? {
        val runtime = handle.state.value
        val account = runtime.accountId?.takeIf(String::isNotBlank) ?: return null
        if (!active(identity) || runtime.phase != PlatformRuntimePhase.CONNECTED || message.origin.accountId != account ||
            message.origin.channelId != handle.platformId || message.origin.installationIdentity != identity
        ) return null
        val policy = policies.read(identity, account) ?: return null
        val binding = database.platformRouteDao().getOwnerBinding(identity, account)
        val owner = binding?.let { row ->
            row.verifiedOwnerIdentity(identity, runtime, active(identity), handle.platformId)?.takeIf {
                val routeMatches = message.origin.scene != PlatformMessageScene.PRIVATE || row.conversationId.isEmpty() ||
                    row.conversationId == message.origin.conversationId
                val paired = if (identity.pluginId == "wechat") {
                    handle.platformId == "wechat" &&
                        (handle as? PlatformAuthenticatedPeerProvider)?.authenticatedPeerId?.value == row.actorId &&
                        message.origin.scene == PlatformMessageScene.PRIVATE && message.origin.conversationId == row.actorId
                } else true
                routeMatches && paired
            }
        }
        if (identity.pluginId == "wechat" && (handle.platformId != "wechat" || !isWechatPairedRoute(
                message.origin, account, (handle as? PlatformAuthenticatedPeerProvider)?.authenticatedPeerId?.value, owner,
            ))
        ) return null
        val reference = message.reference
        val parent = reference?.let {
            val row = database.platformRouteDao().confirmedReplySource(
                identity.pluginId, identity.instanceId, account, handle.platformId, it.messageId,
            ) ?: return@let null
            val encoded = row.normalizedRouteJson ?: return@let null
            val original = runCatching { AgentMessageJson.decode(Json.parseToJsonElement(encoded).jsonObject) }.getOrNull()
                ?: return@let null
            ConfirmedCommunityReply(
                original.origin, it.messageId, original.reference?.rootMessageId ?: original.messageId ?: return@let null,
                account, row.actorId,
            )
        }
        // Echoes must correspond to a delivered host action on this installation and account.
        val checkedAuthorship = if (authorship == PlatformMessageAuthorship.AGENT_ECHO) {
            val id = message.messageId ?: return null
            val confirmed = database.platformRouteDao().confirmedEchoDeliveries(
                identity.pluginId, identity.instanceId, account, handle.platformId, message.origin.conversationId, id,
            ).any { delivery ->
                val saved = delivery.targetMessageJson?.let { encoded ->
                    runCatching { AgentMessageJson.decode(Json.parseToJsonElement(encoded).jsonObject) }.getOrNull()
                } ?: return@any false
                val target = saved.target ?: return@any false
                message.origin.actorId == account && target.installationIdentity == identity && target.accountId == account &&
                    message.origin.copy(actorId = target.actorId) == target &&
                    (message.target == null || message.target == target) &&
                    (message.reference == null || message.reference == saved.reference)
            }
            if (!confirmed) {
                PlatformMessageAuthorship.SELF_UNCERTAIN
            } else authorship
        } else authorship
        val confirmedBotReply = if (message.origin.scene == PlatformMessageScene.GROUP && reference != null) {
            database.platformRouteDao().confirmedEchoDeliveries(
                identity.pluginId, identity.instanceId, account, handle.platformId,
                message.origin.conversationId, reference.messageId,
            ).any { delivery ->
                val saved = delivery.targetMessageJson?.let { encoded ->
                    runCatching { AgentMessageJson.decode(Json.parseToJsonElement(encoded).jsonObject) }.getOrNull()
                } ?: return@any false
                saved.target?.let { it.copy(actorId = null) == message.origin.copy(actorId = null) } == true &&
                    reference.route.copy(actorId = null) == message.origin.copy(actorId = null)
            }
        } else false
        val facts = PlatformAdmissionFacts(identity, active(identity), runtime, handle.capabilities, policy.settings.type, owner, handle.platformId)
        val decision = platformAdmission(facts, policy.settings.rules, message, checkedAuthorship, source, parent, confirmedBotReply)
        val latest = policies.read(identity, account) ?: return null
        if (latest.revision != policy.revision || !active(identity) || handle.state.value.accountId != account ||
            handle.state.value.phase != PlatformRuntimePhase.CONNECTED
        ) return null
        return PlatformAdmissionSnapshot(policy, decision, parent)
    }
}
