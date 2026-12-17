package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryScope
import com.elymbot.core.contract.PlatformHistoryScopeProvider
import com.elymbot.core.contract.PlatformHistoryScopeSnapshot
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSource
import com.elymbot.core.contract.PlatformInboundSourceAwareSink
import com.elymbot.core.contract.QqGroupMember
import com.elymbot.core.contract.QqPlatformSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOneBotBackfillBridgeTest {
    @Test
    fun sendsOnlyHostAuthorizedPrivateScopeWithBackfillSourceAndCanonicalRoute() = runBlocking {
        val privateRoute = MessageRoute(
            channelId = QQ_PLATFORM_ID,
            conversationId = "private:$PEER_ID",
            accountId = ACCOUNT_ID,
            actorId = PEER_ID,
            scene = PlatformMessageScene.PRIVATE,
        )
        val provider = scopeProvider(
            listOf(
                PlatformHistoryScope(
                    route = privateRoute,
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    privatePeerId = PEER_ID,
                    lastOwnReplyMessageId = "own-anchor",
                    lastOwnReplyMessageSequence = 8,
                ),
                PlatformHistoryScope(
                    route = privateRoute.copy(conversationId = "private:$OTHER_PEER_ID"),
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    privatePeerId = OTHER_PEER_ID,
                ),
                PlatformHistoryScope(
                    route = MessageRoute(
                        channelId = QQ_PLATFORM_ID,
                        conversationId = "group:$GROUP_ID:member:$PEER_ID",
                        accountId = ACCOUNT_ID,
                        actorId = PEER_ID,
                    ),
                    historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
                ),
            ),
        )
        var action: String? = null
        var params: kotlinx.serialization.json.JsonObject? = null
        val bridge = bridge(
            sendAction = { requestedAction, requestedParams ->
                action = requestedAction
                params = requestedParams
                QqOneBotActionResult.Response(historyResponse(listOf(historyMessage("remote-1", PEER_ID))))
            },
            currentAccountProvider = { ACCOUNT_ID },
        )
        val sink = RecordingSourceAwareSink()

        val result = bridge.pullConnectedAccount(ACCOUNT_ID, provider, sink)

        assertEquals("get_friend_msg_history", action)
        assertEquals(PEER_ID, params?.get("user_id")?.toString()?.trim('"'))
        assertEquals("50", params?.get("count")?.toString())
        assertFalse(params?.containsKey("message_seq") == true)
        assertFalse(params?.containsKey("reverse_order") == true)
        assertEquals(1, result.authorizedScopeCount)
        assertEquals(1, result.submittedRecordCount)
        assertEquals(1, sink.messages.size)
        assertEquals(PlatformInboundSource.BACKFILL, sink.sources.single())
        assertEquals(POLICY_REVISION, sink.revisions.single())
        assertEquals(PlatformInboundProcessing.CONTEXT_ONLY, sink.messages.single().processing)
        assertEquals(privateRoute, sink.messages.single().message.origin)
        assertEquals(null, sink.messages.single().message.target)
    }

    @Test
    fun preservesHostPublicGroupIdentityAndAuthenticatedHistorySender() = runBlocking {
        val groupRoute = MessageRoute(
            channelId = QQ_PLATFORM_ID,
            conversationId = "group:$GROUP_ID",
            accountId = ACCOUNT_ID,
            actorId = null,
            scene = PlatformMessageScene.GROUP,
        )
        val bridge = bridge(
            sendAction = { _, _ ->
                QqOneBotActionResult.Response(
                    historyResponse(
                        listOf(
                            historyMessage("group-remote", PEER_ID, GROUP_ID),
                            historyMessage("group-unallowed", OTHER_PEER_ID, GROUP_ID),
                        ),
                    ),
                )
            },
            currentAccountProvider = { ACCOUNT_ID },
            settings = QqPlatformSettings(
                whitelistEnabled = true,
                allowedGroupMembers = setOf(QqGroupMember(userId = PEER_ID, groupId = GROUP_ID)),
                publicGroupHistoryGroupIds = setOf(GROUP_ID),
            ),
        )
        val sink = RecordingSourceAwareSink()

        val result = bridge.pullConnectedAccount(
            ACCOUNT_ID,
            scopeProvider(
                listOf(
                    PlatformHistoryScope(
                        route = groupRoute,
                        historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
                    ),
                ),
            ),
            sink,
        )

        assertEquals(2, result.fetchedRecordCount)
        assertEquals(2, sink.messages.size)
        assertEquals(setOf(PEER_ID, OTHER_PEER_ID), sink.messages.map { it.message.origin.actorId }.toSet())
        assertTrue(sink.messages.all { it.message.origin.copy(actorId = null) == groupRoute })
        assertTrue(sink.messages.all { it.message.target == null })
        assertTrue(sink.messages.all { it.processing == PlatformInboundProcessing.CONTEXT_ONLY })
        assertTrue(sink.messages.all { it.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC })
        assertEquals(List(2) { PlatformInboundSource.BACKFILL }, sink.sources)
        assertEquals(List(2) { POLICY_REVISION }, sink.revisions)
    }

    @Test
    fun missingSourceAwareSinkAndUnverifiedSnapshotNeverStartHistoryQueries() = runBlocking {
        var actions = 0
        val bridge = bridge(
            sendAction = { _, _ ->
                actions += 1
                QqOneBotActionResult.Response(historyResponse(emptyList()))
            },
            currentAccountProvider = { ACCOUNT_ID },
        )
        val route = privateRoute()
        val provider = scopeProvider(
            listOf(
                PlatformHistoryScope(
                    route = route,
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    privatePeerId = PEER_ID,
                ),
            ),
            verifiedAccountId = OTHER_PEER_ID,
        )
        val legacySink = com.elymbot.core.contract.PlatformInboundSink {
            PlatformInboundResult.Accepted
        }

        val missingCapability = bridge.pullConnectedAccount(ACCOUNT_ID, provider, legacySink)
        val unverified = bridge.pullConnectedAccount(ACCOUNT_ID, provider, RecordingSourceAwareSink())

        assertFalse(missingCapability.capabilityAvailable)
        assertEquals(0, unverified.authorizedScopeCount)
        assertEquals(0, actions)
    }

    @Test
    fun accountChangeAfterFetchPreventsBackfillDelivery() = runBlocking {
        var accountId: String? = ACCOUNT_ID
        val bridge = bridge(
            sendAction = { _, _ ->
                accountId = null
                QqOneBotActionResult.Response(historyResponse(listOf(historyMessage("late", PEER_ID))))
            },
            currentAccountProvider = { accountId },
        )
        val sink = RecordingSourceAwareSink()

        val result = bridge.pullConnectedAccount(
            ACCOUNT_ID,
            scopeProvider(
                listOf(
                    PlatformHistoryScope(
                        route = privateRoute(),
                        historyVisibility = PlatformHistoryVisibility.PRIVATE,
                        privatePeerId = PEER_ID,
                    ),
                ),
            ),
            sink,
        )

        assertTrue(result.accountChanged)
        assertTrue(sink.messages.isEmpty())
    }

    private fun bridge(
        sendAction: suspend (String, kotlinx.serialization.json.JsonObject) -> QqOneBotActionResult,
        currentAccountProvider: () -> String?,
        settings: QqPlatformSettings = QqPlatformSettings(whitelistEnabled = false),
    ) = QqOneBotBackfillBridge(
        historyClient = QqOneBotHistoryClient(sendAction = sendAction),
        inboundAdapter = QqOneBotInboundAdapter(),
        currentSettingsProvider = { settings },
        currentAccountProvider = currentAccountProvider,
    )

    private fun scopeProvider(
        scopes: List<PlatformHistoryScope>,
        verifiedAccountId: String = ACCOUNT_ID,
    ) = object : PlatformHistoryScopeProvider {
        override suspend fun historyScopeSnapshot() = PlatformHistoryScopeSnapshot(
            verifiedAccountId = verifiedAccountId,
            policyRevision = POLICY_REVISION,
            scopes = scopes,
        )
    }

    private fun privateRoute() = MessageRoute(
        channelId = QQ_PLATFORM_ID,
        conversationId = "private:$PEER_ID",
        accountId = ACCOUNT_ID,
        actorId = PEER_ID,
        scene = PlatformMessageScene.PRIVATE,
    )

    private fun historyResponse(messages: List<kotlinx.serialization.json.JsonObject>) = buildJsonObject {
        put("status", "ok")
        put("retcode", 0)
        put("data", buildJsonObject { put("messages", JsonArray(messages)) })
    }

    private fun historyMessage(messageId: String, senderId: String, groupId: String? = null) = buildJsonObject {
        put("post_type", "message")
        put("message_type", if (groupId == null) "private" else "group")
        put("self_id", ACCOUNT_ID)
        put("message_id", messageId)
        put("user_id", senderId)
        if (groupId == null) put("peer_id", PEER_ID) else put("group_id", groupId)
        put("sender", buildJsonObject {
            put("user_id", senderId)
            put("nickname", "synthetic")
        })
        put("message", buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("data", buildJsonObject { put("text", "history") })
            })
        })
    }

    private class RecordingSourceAwareSink : PlatformInboundSourceAwareSink {
        val messages = mutableListOf<PlatformInboundEnvelope>()
        val sources = mutableListOf<PlatformInboundSource>()
        val revisions = mutableListOf<String?>()

        override suspend fun accept(
            message: PlatformInboundEnvelope,
            source: PlatformInboundSource,
            policyRevision: String?,
        ): PlatformInboundResult {
            messages += message
            sources += source
            revisions += policyRevision
            return PlatformInboundResult.Accepted
        }
    }

    private companion object {
        const val ACCOUNT_ID = "1000"
        const val PEER_ID = "2000"
        const val OTHER_PEER_ID = "3000"
        const val GROUP_ID = "4000"
        const val POLICY_REVISION = "policy-7"
    }
}
