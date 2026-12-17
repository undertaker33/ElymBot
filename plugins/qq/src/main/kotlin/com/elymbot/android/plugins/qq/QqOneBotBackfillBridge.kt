package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryScope
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundRejection
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformInboundSourceAwareSink
import com.elymbot.core.contract.QqPlatformSettings

/** Bridges host-authorized canonical routes to the QQ adapter's raw peer/group query IDs. */
internal class QqOneBotBackfillBridge(
    private val historyClient: QqOneBotHistoryClient,
    private val inboundAdapter: QqOneBotInboundAdapter,
    private val currentSettingsProvider: () -> QqPlatformSettings,
    private val currentAccountProvider: () -> String?,
) {
    suspend fun pullConnectedAccount(
        connectedAccountId: String,
        scopeProvider: PlatformHistoryScopeProvider?,
        inboundSink: PlatformInboundSink?,
    ): QqOneBotBackfillSummary {
        if (!QQ_ID_PATTERN.matches(connectedAccountId) || currentAccountProvider() != connectedAccountId) {
            return QqOneBotBackfillSummary(accountChanged = true)
        }
        val provider = scopeProvider ?: return QqOneBotBackfillSummary(capabilityAvailable = false)
        val sourceAwareSink = inboundSink as? PlatformInboundSourceAwareSink
            ?: return QqOneBotBackfillSummary(capabilityAvailable = false)
        val snapshot = provider.historyScopeSnapshot()
        if (snapshot.verifiedAccountId != connectedAccountId || snapshot.policyRevision.isBlank() ||
            currentAccountProvider() != connectedAccountId
        ) return QqOneBotBackfillSummary(accountChanged = currentAccountProvider() != connectedAccountId)

        val mappedScopes = snapshot.scopes.mapNotNull { hostScope ->
            hostScope.toOneBotScope(connectedAccountId)?.let { it }
        }.groupBy { it.scope.canonicalConversationId }
            .values
            .filter { it.size == 1 }
            .map { it.single() }

        var fetchedRecordCount = 0
        var submittedRecordCount = 0
        var failedScopeCount = 0
        for (mapped in mappedScopes) {
            if (currentAccountProvider() != connectedAccountId) {
                return QqOneBotBackfillSummary(
                    capabilityAvailable = true,
                    authorizedScopeCount = mappedScopes.size,
                    fetchedRecordCount = fetchedRecordCount,
                    submittedRecordCount = submittedRecordCount,
                    failedScopeCount = failedScopeCount,
                    accountChanged = true,
                )
            }
            when (val result = historyClient.fetch(mapped.scope)) {
                is QqOneBotHistoryResult.Failed -> failedScopeCount += 1
                is QqOneBotHistoryResult.Fetched -> {
                    fetchedRecordCount += result.records.size
                    val scopedSink = sourceAwareSinkFor(
                        connectedAccountId = connectedAccountId,
                        policyRevision = snapshot.policyRevision,
                        canonicalRoute = mapped.canonicalRoute,
                        sink = sourceAwareSink,
                    )
                    for (record in result.records) {
                        if (currentAccountProvider() != connectedAccountId) {
                            return QqOneBotBackfillSummary(
                                capabilityAvailable = true,
                                authorizedScopeCount = mappedScopes.size,
                                fetchedRecordCount = fetchedRecordCount,
                                submittedRecordCount = submittedRecordCount,
                                failedScopeCount = failedScopeCount,
                                accountChanged = true,
                            )
                        }
                        inboundAdapter.acceptHistory(
                            record = record,
                            scope = mapped.scope,
                            fallbackConfiguration = currentSettingsProvider(),
                            sink = scopedSink,
                            hostAuthorized = true,
                        )
                        submittedRecordCount += 1
                    }
                }
            }
        }
        return QqOneBotBackfillSummary(
            capabilityAvailable = true,
            authorizedScopeCount = mappedScopes.size,
            fetchedRecordCount = fetchedRecordCount,
            submittedRecordCount = submittedRecordCount,
            failedScopeCount = failedScopeCount,
        )
    }

    private fun sourceAwareSinkFor(
        connectedAccountId: String,
        policyRevision: String,
        canonicalRoute: MessageRoute,
        sink: PlatformInboundSourceAwareSink,
    ) = PlatformInboundSink { envelope ->
        val parsedOrigin = envelope.message.origin
        val deliveryOrigin = when (envelope.historyVisibility) {
            PlatformHistoryVisibility.PRIVATE -> canonicalRoute.takeIf { route ->
                route.channelId == QQ_PLATFORM_ID &&
                    route.accountId == connectedAccountId &&
                    route.actorId?.let(QQ_ID_PATTERN::matches) == true &&
                    route.conversationId == "private:${route.actorId}"
            }
            PlatformHistoryVisibility.GROUP_PUBLIC -> {
                val groupId = canonicalRoute.conversationId.removePrefix("group:")
                    .takeIf {
                        canonicalRoute.conversationId.startsWith("group:") && QQ_ID_PATTERN.matches(it)
                    }
                val senderId = parsedOrigin.actorId?.takeIf(QQ_ID_PATTERN::matches)
                if (groupId != null && senderId != null &&
                    canonicalRoute.channelId == QQ_PLATFORM_ID &&
                    canonicalRoute.accountId == connectedAccountId &&
                    canonicalRoute.actorId?.isNotBlank() != true &&
                    parsedOrigin.channelId == canonicalRoute.channelId &&
                    parsedOrigin.conversationId == canonicalRoute.conversationId &&
                    parsedOrigin.accountId == connectedAccountId
                ) {
                    canonicalRoute.copy(actorId = senderId)
                } else {
                    null
                }
            }
            PlatformHistoryVisibility.GROUP_MEMBER -> null
        }
        when {
            currentAccountProvider() != connectedAccountId ->
                PlatformInboundResult.Rejected(PlatformInboundRejection.INACTIVE_INSTANCE)
            envelope.processing != PlatformInboundProcessing.CONTEXT_ONLY ||
                deliveryOrigin == null ->
                PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE)
            else -> sink.acceptBackfill(
                envelope.copy(
                    message = envelope.message.copy(
                        origin = deliveryOrigin,
                        target = null,
                    ),
                ),
                policyRevision,
            )
        }
    }

    private fun PlatformHistoryScope.toOneBotScope(accountId: String): MappedHistoryScope? {
        val route = this.route
        if (route.channelId != QQ_PLATFORM_ID || route.accountId != accountId ||
            lastOwnReplyMessageSequence?.let { it < 0 } == true ||
            lastOwnReplyMessageId?.isBlank() == true
        ) return null
        return when (historyVisibility) {
            PlatformHistoryVisibility.PRIVATE -> {
                val peerId = privatePeerId?.takeIf(QQ_ID_PATTERN::matches) ?: return null
                if (route.conversationId != "private:$peerId" || route.actorId != peerId) return null
                MappedHistoryScope(
                    scope = OneBotHistoryScope(
                        accountId = accountId,
                        conversationKind = OneBotConversationKind.PRIVATE,
                        conversationId = peerId,
                        canonicalConversationId = route.conversationId,
                        historyVisibility = historyVisibility,
                        lastOwnReplyMessageId = lastOwnReplyMessageId,
                        lastOwnReplyMessageSequence = lastOwnReplyMessageSequence,
                    ),
                    canonicalRoute = route,
                )
            }
            PlatformHistoryVisibility.GROUP_PUBLIC -> {
                if (privatePeerId != null || route.actorId?.isNotBlank() == true) return null
                val groupId = route.conversationId.removePrefix("group:")
                    .takeIf { route.conversationId.startsWith("group:") && QQ_ID_PATTERN.matches(it) }
                    ?: return null
                MappedHistoryScope(
                    scope = OneBotHistoryScope(
                        accountId = accountId,
                        conversationKind = OneBotConversationKind.GROUP,
                        conversationId = groupId,
                        canonicalConversationId = route.conversationId,
                        historyVisibility = historyVisibility,
                        lastOwnReplyMessageId = lastOwnReplyMessageId,
                        lastOwnReplyMessageSequence = lastOwnReplyMessageSequence,
                    ),
                    canonicalRoute = route,
                )
            }
            PlatformHistoryVisibility.GROUP_MEMBER -> null
        }
    }

    private data class MappedHistoryScope(
        val scope: OneBotHistoryScope,
        val canonicalRoute: MessageRoute,
    )
}

internal data class QqOneBotBackfillSummary(
    val capabilityAvailable: Boolean = true,
    val authorizedScopeCount: Int = 0,
    val fetchedRecordCount: Int = 0,
    val submittedRecordCount: Int = 0,
    val failedScopeCount: Int = 0,
    val accountChanged: Boolean = false,
)
