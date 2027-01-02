package com.elymbot.android.session

import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.core.contract.*
import java.security.MessageDigest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Resolves history only from current host bindings and the current account policy. */
internal class PlatformHistoryScopeResolver(
    private val identity: ToolInstallationIdentity,
    private val channel: String,
    private val database: ElymBotDatabase,
    private val policies: PlatformAccountPolicyStore,
    private val state: StateFlow<PlatformRuntimeState>,
    private val active: (ToolInstallationIdentity) -> Boolean,
) : PlatformHistoryScopeProvider {
    override suspend fun historyScopeSnapshot(): PlatformHistoryScopeSnapshot {
        val closed = PlatformHistoryScopeSnapshot("", "", emptyList())
        val before = state.value
        val account = before.accountId?.takeIf { it.isNotBlank() } ?: return closed
        if (!active(identity) || before.phase != PlatformRuntimePhase.CONNECTED) return closed
        val policy = policies.read(identity, account) ?: run {
            val startup = policies.read(identity, "") ?: return closed
            policies.save(identity, account, null, startup.settings) ?: policies.read(identity, account) ?: return closed
        }
        val routes = database.platformRouteDao()
        val owner = routes.getOwnerBinding(identity, account)
            ?.verifiedOwnerIdentity(identity, before, true, channel)
            ?.takeIf { policy.settings.type == PlatformAccountType.BOT }
        val scopes = mutableListOf<PlatformHistoryScope>()
        suspend fun add(route: MessageRoute, visibility: PlatformHistoryVisibility) {
            val group = visibility == PlatformHistoryVisibility.GROUP_PUBLIC
            val live = database.replyDeliveryDao().latestDeliveredPlatformReplyBoundaries(
                identity.pluginId, identity.instanceId, channel, account, route.conversationId, route.actorId, group,
            ).mapNotNull { it.remoteMessageId?.takeIf(String::isNotBlank) }.distinct()
            val retired = database.retiredReplyDao().deliveredPlatformReplyReceiptIds(
                identity.pluginId, identity.instanceId, channel, account, route.conversationId, route.actorId, group,
            ).mapNotNull { it.remoteMessageId?.takeIf(String::isNotBlank) }.distinct()
            val boundaries = (live + retired).distinct()
            if (boundaries.size > 1) return
            val boundary = boundaries.singleOrNull()
            scopes += PlatformHistoryScope(route, visibility, route.actorId.takeUnless { group }, boundary)
        }
        val main = database.conversationDao().getMain()
        if (owner != null && main?.id == "main" && main.kind == "MAIN" && database.conversationDao().countMain() == 1) {
            val binding = routes.getOwnerBinding(identity, account) ?: return closed
            if (binding.conversationId.isNotBlank()) {
                add(MessageRoute(channel, binding.conversationId, account, owner.actorId, identity, PlatformMessageScene.PRIVATE),
                    PlatformHistoryVisibility.PRIVATE)
            }
        }
        val bindings = routes.dedicatedHistoryBindings(identity.pluginId, identity.instanceId, channel, account)
        for (binding in bindings) {
            val source = routes.latestScopedSource(binding.sessionId, identity.pluginId, identity.instanceId, account, binding.conversationId) ?: continue
            val origin = source.normalizedRouteJson?.let {
                runCatching { AgentMessageJson.decode(Json.parseToJsonElement(it).jsonObject).origin }.getOrNull()
            } ?: continue
            if (origin.installationIdentity != identity || origin.accountId != account || origin.channelId != channel) continue
            val rules = policy.settings.rules
            when (binding.historyVisibility) {
                PlatformHistoryVisibility.PRIVATE.name -> {
                    val actor = origin.actorId?.takeIf { it.isNotBlank() } ?: continue
                    if (origin.scene != PlatformMessageScene.PRIVATE || binding.actorId != actor) continue
                    if (!rules.whitelistEnabled || actor in rules.users || actor in rules.privateUsers ||
                        rules.administratorPrivateBypass && actor in rules.administrators || owner?.actorId == actor
                    ) add(origin, PlatformHistoryVisibility.PRIVATE)
                }
                PlatformHistoryVisibility.GROUP_PUBLIC.name -> {
                    if (origin.scene != PlatformMessageScene.GROUP || origin.conversationId !in rules.publicGroupHistory ||
                        rules.whitelistEnabled && origin.conversationId !in rules.groups) continue
                    add(origin.copy(actorId = null), PlatformHistoryVisibility.GROUP_PUBLIC)
                }
            }
        }
        if (state.value.phase != PlatformRuntimePhase.CONNECTED || state.value.accountId != account || !active(identity) ||
            policies.read(identity, account)?.revision != policy.revision) return closed
        val ordered = scopes.distinct().sortedBy { it.route.toString() }
        val material = listOf(identity.pluginId, identity.instanceId, channel, account, policy.revision.toString()) +
            ordered.map { it.toString() }
        val digest = MessageDigest.getInstance("SHA-256").digest(material.joinToString("\u001f").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return PlatformHistoryScopeSnapshot(account, "platform-history:$digest", ordered)
    }

    suspend fun permits(origin: MessageRoute, visibility: PlatformHistoryVisibility, revision: String?): Boolean {
        val current = historyScopeSnapshot()
        if (revision == null || revision != current.policyRevision || origin.accountId != current.verifiedAccountId) return false
        val route = if (visibility == PlatformHistoryVisibility.GROUP_PUBLIC) origin.copy(actorId = null) else origin
        return current.scopes.any { it.historyVisibility == visibility && it.route == route }
    }
}
