package com.elymbot.android.session

import androidx.room.withTransaction
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryScope
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformHistoryScopeSnapshot
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.flow.StateFlow

/** Resolves existing, currently authorized QQ routes for a bounded history pull. */
internal class QqHistoryScopeResolver(
    private val identity: ToolInstallationIdentity,
    private val database: ElymBotDatabase,
    private val isInstallationActive: (ToolInstallationIdentity) -> Boolean = { false },
    private val runtimeState: StateFlow<PlatformRuntimeState>,
    private val settingsState: StateFlow<QqPlatformSettingsSnapshot>,
    private val inboundPolicyAllows: (
        conversationId: String,
        actorId: String,
        historyVisibility: String,
        settings: QqPlatformSettings,
    ) -> Boolean = { _, _, _, _ -> false },
) : PlatformHistoryScopeProvider {
    override suspend fun historyScopeSnapshot(): PlatformHistoryScopeSnapshot {
        val before = currentLiveState() ?: return CLOSED_HISTORY_SCOPE_SNAPSHOT
        val roomSnapshot = database.withTransaction {
            readRoomSnapshot(before)
        }
        val after = currentLiveState() ?: return CLOSED_HISTORY_SCOPE_SNAPSHOT
        if (before != after) return CLOSED_HISTORY_SCOPE_SNAPSHOT

        return PlatformHistoryScopeSnapshot(
            verifiedAccountId = before.accountId,
            policyRevision = createPolicyRevision(before, roomSnapshot),
            scopes = roomSnapshot.scopes,
        )
    }

    /** Re-resolves live authorization before accepting a history item fetched from an older snapshot. */
    internal suspend fun verifyBackfillScope(
        origin: MessageRoute,
        historyVisibility: PlatformHistoryVisibility,
        policyRevision: String,
    ): Boolean {
        if (policyRevision.isBlank() || origin.channelId != QQ_PLATFORM_ID) return false
        val current = historyScopeSnapshot()
        if (current.policyRevision != policyRevision || current.verifiedAccountId != origin.accountId) return false

        return current.scopes.any { scope ->
            if (scope.historyVisibility != historyVisibility ||
                scope.route.channelId != origin.channelId ||
                scope.route.accountId != origin.accountId ||
                scope.route.conversationId != origin.conversationId
            ) {
                false
            } else {
                when (historyVisibility) {
                    PlatformHistoryVisibility.PRIVATE ->
                        scope.route.actorId == origin.actorId && origin.actorId?.isCanonicalQqId() == true
                    PlatformHistoryVisibility.GROUP_PUBLIC ->
                        scope.route.actorId.isNullOrBlank() && origin.actorId?.isCanonicalQqId() == true
                    PlatformHistoryVisibility.GROUP_MEMBER -> false
                }
            }
        }
    }

    private suspend fun readRoomSnapshot(live: LiveState): RoomSnapshot {
        val routes = database.platformRouteDao()
        val owner = routes.getOwnerBinding(identity.pluginId)
        val main = database.conversationDao().getMain()
        val mainIsValid = database.conversationDao().countMain() == 1 &&
            main != null && main.id == MAIN_SESSION_ID && main.kind == MAIN_SESSION_KIND &&
            main.mainKey == MAIN_SESSION_KEY
        val dedicatedBindings = routes.dedicatedHistoryBindings(
            pluginId = identity.pluginId,
            installationInstanceId = identity.instanceId,
            channelId = QQ_PLATFORM_ID,
            accountId = live.accountId,
        )

        val candidates = buildList<ScopeCandidate> {
            if (mainIsValid) owner?.toOwnerCandidate(live)?.let { add(it) }
            dedicatedBindings.forEach { binding -> binding.toDedicatedCandidate(live)?.let(::add) }
        }.filter { candidate ->
            !hasStaleAutomaticOwnerGrant(owner, candidate) &&
                inboundPolicyAllows(
                    candidate.route.conversationId,
                    candidate.route.actorId.orEmpty(),
                    candidate.historyVisibility.name,
                    live.settingsSnapshot.settings,
                )
        }

        val uniqueCandidates = linkedMapOf<HistoryEndpoint, ScopeCandidate>()
        candidates.forEach { candidate ->
            uniqueCandidates.putIfAbsent(candidate.endpoint, candidate)
        }
        val scopes = uniqueCandidates.values.map { candidate ->
            candidate.toPlatformScope(latestOwnReplyMessageId(candidate.route))
        }
        return RoomSnapshot(
            ownerBinding = owner,
            dedicatedBindings = dedicatedBindings,
            mainIsValid = mainIsValid,
            scopes = scopes,
        )
    }

    private fun PlatformOwnerBindingEntity.toOwnerCandidate(live: LiveState): ScopeCandidate? {
        if (!ownerBound || pluginId != identity.pluginId || installationInstanceId != identity.instanceId ||
            channelId != QQ_PLATFORM_ID || accountId != live.accountId ||
            !actorId.isCanonicalQqId() || conversationId != "private:$actorId"
        ) return null
        return ScopeCandidate(
            route = MessageRoute(QQ_PLATFORM_ID, conversationId, accountId, actorId),
            historyVisibility = PlatformHistoryVisibility.PRIVATE,
            privatePeerId = actorId,
        )
    }

    private fun PlatformConversationBindingEntity.toDedicatedCandidate(live: LiveState): ScopeCandidate? {
        if (pluginId != identity.pluginId || installationInstanceId != identity.instanceId ||
            channelId != QQ_PLATFORM_ID || accountId != live.accountId
        ) return null

        return when (historyVisibility) {
            PlatformHistoryVisibility.PRIVATE.name -> {
                val peerId = actorId.takeIf { it.isCanonicalQqId() } ?: return null
                if (conversationId != "private:$peerId") return null
                ScopeCandidate(
                    route = MessageRoute(QQ_PLATFORM_ID, conversationId, accountId, peerId),
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    privatePeerId = peerId,
                )
            }
            PlatformHistoryVisibility.GROUP_PUBLIC.name -> {
                if (!actorId.isBlank()) return null
                val groupId = conversationId.removePrefix("group:")
                    .takeIf { conversationId.startsWith("group:") && it.isCanonicalQqId() }
                    ?: return null
                if (groupId !in live.settingsSnapshot.settings.publicGroupHistoryGroupIds) return null
                ScopeCandidate(
                    route = MessageRoute(QQ_PLATFORM_ID, conversationId, accountId, null),
                    historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
                )
            }
            else -> null
        }
    }

    private fun hasStaleAutomaticOwnerGrant(
        owner: PlatformOwnerBindingEntity?,
        candidate: ScopeCandidate,
    ): Boolean {
        val peerId = candidate.privatePeerId ?: return false
        if (owner?.autoGrantedPrivatePermission != true || owner.actorId != peerId) return false
        return !owner.ownerBound || owner.installationInstanceId != identity.instanceId ||
            owner.channelId != candidate.route.channelId || owner.accountId != candidate.route.accountId ||
            owner.conversationId != candidate.route.conversationId
    }

    private suspend fun latestOwnReplyMessageId(route: MessageRoute): String? {
        val accountId = route.accountId ?: return null
        val includeAnyActor = route.actorId == null && route.conversationId.startsWith("group:")
        val liveBoundaries = database.replyDeliveryDao().latestDeliveredPlatformReplyBoundaries(
            pluginId = identity.pluginId,
            installationInstanceId = identity.instanceId,
            channelId = route.channelId,
            accountId = accountId,
            conversationId = route.conversationId,
            actorId = route.actorId,
            includeAnyActor = includeAnyActor,
        )
        val retiredBoundaries = database.retiredReplyDao().deliveredPlatformReplyReceiptIds(
            pluginId = identity.pluginId,
            installationInstanceId = identity.instanceId,
            channelId = route.channelId,
            accountId = accountId,
            conversationId = route.conversationId,
            actorId = route.actorId,
            includeAnyActor = includeAnyActor,
        )
        val liveMessageIds = liveBoundaries.mapNotNull { it.remoteMessageId?.takeIf(String::isNotBlank) }.distinct()
        val retiredMessageIds = retiredBoundaries.mapNotNull { it.remoteMessageId?.takeIf(String::isNotBlank) }
            .distinct()
        val liveMessageId = liveMessageIds.singleOrNull()
        val retiredMessageId = retiredMessageIds.singleOrNull()

        return when {
            liveMessageId != null && retiredMessageIds.isEmpty() -> liveMessageId
            liveMessageId != null && retiredMessageId == liveMessageId -> liveMessageId
            liveMessageIds.isEmpty() -> retiredMessageId
            else -> null
        }
    }

    private fun currentLiveState(): LiveState? {
        if (identity.pluginId != QQ_PLATFORM_ID || identity.instanceId.isBlank() ||
            !isInstallationActive(identity)
        ) return null
        val runtime = runtimeState.value
        if (runtime.phase != PlatformRuntimePhase.CONNECTED) return null
        val accountId = runtime.accountId?.takeIf { it.isCanonicalQqId() } ?: return null
        val settings = settingsState.value
        if (!isInstallationActive(identity)) return null
        return LiveState(accountId = accountId, settingsSnapshot = settings)
    }

    private fun createPolicyRevision(live: LiveState, room: RoomSnapshot): String {
        val material = buildString {
            appendToken("qq-history-scope-v1")
            appendToken(identity.pluginId)
            appendToken(identity.instanceId)
            appendToken(live.accountId)
            appendToken(live.settingsSnapshot.revision.toString())
            appendToken(live.settingsSnapshot.settings.publicGroupHistoryGroupIds.sorted().joinToString(","))
            appendToken(room.mainIsValid.toString())
            appendToken(room.ownerBinding?.stableHistoryFacts() ?: "no-owner-binding")
            room.dedicatedBindings.forEach { binding -> appendToken(binding.stableHistoryFacts()) }
            room.scopes.sortedBy { it.route.historyEndpointSortKey() }.forEach { scope ->
                appendToken(scope.route.historyEndpointSortKey())
                appendToken(scope.historyVisibility.name)
                appendToken(scope.privatePeerId)
                appendToken(scope.lastOwnReplyMessageId)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(StandardCharsets.UTF_8))
            .joinToString(separator = "") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
        return "qqhs1:$digest"
    }

    private data class LiveState(
        val accountId: String,
        val settingsSnapshot: QqPlatformSettingsSnapshot,
    )

    private data class RoomSnapshot(
        val ownerBinding: PlatformOwnerBindingEntity?,
        val dedicatedBindings: List<PlatformConversationBindingEntity>,
        val mainIsValid: Boolean,
        val scopes: List<PlatformHistoryScope>,
    )

    private data class ScopeCandidate(
        val route: MessageRoute,
        val historyVisibility: PlatformHistoryVisibility,
        val privatePeerId: String? = null,
    ) {
        val endpoint = HistoryEndpoint(
            channelId = route.channelId,
            accountId = route.accountId,
            conversationId = route.conversationId,
            actorId = route.actorId,
        )

        fun toPlatformScope(lastOwnReplyMessageId: String?) = PlatformHistoryScope(
            route = route,
            historyVisibility = historyVisibility,
            privatePeerId = privatePeerId,
            lastOwnReplyMessageId = lastOwnReplyMessageId,
            lastOwnReplyMessageSequence = null,
        )
    }

    private data class HistoryEndpoint(
        val channelId: String,
        val accountId: String?,
        val conversationId: String,
        val actorId: String?,
    )

    private fun MessageRoute.historyEndpointSortKey(): String =
        listOf(channelId, accountId.orEmpty(), conversationId, actorId.orEmpty()).joinToString("\u001f")

    private fun PlatformOwnerBindingEntity.stableHistoryFacts(): String = listOf(
        pluginId,
        installationInstanceId,
        channelId,
        accountId,
        conversationId,
        actorId,
        ownerBound.toString(),
        autoGrantedPrivatePermission.toString(),
        updatedAtEpochMillis.toString(),
    ).joinToString("\u001f")

    private fun PlatformConversationBindingEntity.stableHistoryFacts(): String = listOf(
        pluginId,
        installationInstanceId,
        channelId,
        accountId,
        conversationId,
        actorId,
        sessionId,
        historyVisibility,
        createdAtEpochMillis.toString(),
        updatedAtEpochMillis.toString(),
    ).joinToString("\u001f")

    private fun StringBuilder.appendToken(value: String?) {
        if (value == null) {
            append("-1:")
        } else {
            append(value.length).append(':').append(value)
        }
    }

    private fun String.isCanonicalQqId(): Boolean = QQ_ID_PATTERN.matches(this)

    private companion object {
        const val QQ_PLATFORM_ID = "qq"
        const val MAIN_SESSION_ID = "main"
        const val MAIN_SESSION_KIND = "MAIN"
        const val MAIN_SESSION_KEY = "main"
        val QQ_ID_PATTERN = Regex("[0-9]{1,20}")
        val CLOSED_HISTORY_SCOPE_SNAPSHOT = PlatformHistoryScopeSnapshot(
            verifiedAccountId = "",
            policyRevision = "",
            scopes = emptyList(),
        )
    }
}
