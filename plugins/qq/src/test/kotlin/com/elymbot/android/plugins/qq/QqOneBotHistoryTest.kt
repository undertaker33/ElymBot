package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformHistoryVisibility
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class QqOneBotHistoryTest {
    @Test
    fun fetchesAtMostFiftyChronologicalItemsAfterTheLatestOwnReplyWithoutTimeCutoff() = runBlocking {
        var requestedAction: String? = null
        var requestedParams: JsonObject? = null
        val descendingItems = (53 downTo 1).map { sequence ->
            historyMessage(
                id = if (sequence == 50) "own-50" else "message-$sequence",
                sequence = sequence,
                senderId = if (sequence == 50) ACCOUNT_ID else PEER_ID,
                timeSeconds = 1,
            )
        }
        val client = QqOneBotHistoryClient { action, params ->
            requestedAction = action
            requestedParams = params
            QqOneBotActionResult.Response(historyResponse(descendingItems))
        }

        val result = client.fetch(
            OneBotHistoryScope(
                accountId = ACCOUNT_ID,
                conversationKind = OneBotConversationKind.PRIVATE,
                conversationId = PEER_ID,
                historyVisibility = PlatformHistoryVisibility.PRIVATE,
                lastOwnReplyMessageSequence = 40,
            ),
        )

        assertEquals("get_friend_msg_history", requestedAction)
        assertEquals(PEER_ID, requestedParams?.get("user_id")?.jsonPrimitive?.content)
        assertEquals("50", requestedParams?.get("count")?.jsonPrimitive?.content)
        assertFalse("latest-window request must not pass an anchor sequence", requestedParams?.containsKey("message_seq") == true)
        assertFalse("latest-window request must preserve the pinned default ordering", requestedParams?.containsKey("reverse_order") == true)
        assertFalse("legacy reverseOrder spelling is not sent alongside the canonical field", requestedParams?.containsKey("reverseOrder") == true)
        assertTrue(result is QqOneBotHistoryResult.Fetched)
        val fetched = result as QqOneBotHistoryResult.Fetched
        assertTrue(fetched.trimmedThroughOwnReply)
        assertEquals(listOf("message-51", "message-52", "message-53"), fetched.records.map { it.event.message.messageId })
        assertEquals(listOf(51L, 52L, 53L), fetched.records.map { it.messageSequence })
        assertTrue(fetched.records.all { it.event.senderId == PEER_ID })
        assertTrue(fetched.records.all { it.event.message.createdAtEpochMillis == 1_000L })
    }

    @Test
    fun usesOwnRemoteMessageIdAsBoundaryWhenHistoryItemsHaveNoSequence() = runBlocking {
        val client = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                historyResponse(
                    listOf(
                        historyMessage("older", null, PEER_ID, 100),
                        historyMessage("own-boundary", null, ACCOUNT_ID, 101),
                        historyMessage("newer", null, PEER_ID, 102),
                    ),
                ),
            )
        }

        val result = client.fetch(
            OneBotHistoryScope(
                accountId = ACCOUNT_ID,
                conversationKind = OneBotConversationKind.PRIVATE,
                conversationId = PEER_ID,
                historyVisibility = PlatformHistoryVisibility.PRIVATE,
                lastOwnReplyMessageId = "own-boundary",
            ),
        ) as QqOneBotHistoryResult.Fetched

        assertEquals(listOf("newer"), result.records.map { it.event.message.messageId })
        assertTrue(result.trimmedThroughOwnReply)
    }

    @Test
    fun fallsBackToOwnReplyIdWhenHostSequenceIsMissingFromReturnedWindow() = runBlocking {
        val client = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                historyResponse(
                    listOf(
                        historyMessage("older", null, PEER_ID, 100),
                        historyMessage("own-boundary", null, ACCOUNT_ID, 101),
                        historyMessage("newer", null, PEER_ID, 102),
                    ),
                ),
            )
        }

        val result = client.fetch(
            privateScope().copy(
                lastOwnReplyMessageId = "own-boundary",
                lastOwnReplyMessageSequence = 987_654,
            ),
        ) as QqOneBotHistoryResult.Fetched

        assertEquals(listOf("newer"), result.records.map { it.event.message.messageId })
        assertTrue(result.trimmedThroughOwnReply)
    }

    @Test
    fun requestsPublicGroupHistoryAndAcceptsArrayResponseShape() = runBlocking {
        var requestedAction: String? = null
        var requestedParams: JsonObject? = null
        val client = QqOneBotHistoryClient { action, params ->
            requestedAction = action
            requestedParams = params
            QqOneBotActionResult.Response(
                buildJsonObject {
                    put("status", "ok")
                    put("retcode", 0)
                    put("data", buildJsonArray {
                        add(historyMessage("g-1", 1, PEER_ID, 1))
                    })
                },
            )
        }

        val result = client.fetch(
            OneBotHistoryScope(
                accountId = ACCOUNT_ID,
                conversationKind = OneBotConversationKind.GROUP,
                conversationId = GROUP_ID,
                historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
            ),
        ) as QqOneBotHistoryResult.Fetched

        assertEquals("get_group_msg_history", requestedAction)
        assertEquals(GROUP_ID, requestedParams?.get("group_id")?.jsonPrimitive?.content)
        assertEquals("50", requestedParams?.get("count")?.jsonPrimitive?.content)
        assertFalse(requestedParams?.containsKey("message_seq") == true)
        assertFalse(requestedParams?.containsKey("reverse_order") == true)
        assertEquals(1, result.records.size)
        assertEquals("group:$GROUP_ID", result.records.single().canonicalConversationId)
        assertEquals(OneBotInboundSource.BACKFILL, result.records.single().source)
    }

    @Test
    fun preservesResponseOrderWhenSequenceIsAbsentEvenIfTimestampsDiffer() = runBlocking {
        val client = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                historyResponse(
                    listOf(
                        historyMessage("newest", null, PEER_ID, 30),
                        historyMessage("middle", null, PEER_ID, 20),
                        historyMessage("oldest", null, PEER_ID, 10),
                    ),
                ),
            )
        }

        val result = client.fetch(privateScope()) as QqOneBotHistoryResult.Fetched

        assertEquals(listOf("newest", "middle", "oldest"), result.records.map { it.event.message.messageId })
    }

    @Test
    fun preservesResponseOrderForSameSecondMessagesWithoutSequence() = runBlocking {
        val client = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                historyResponse(
                    listOf(
                        historyMessage("response-first", null, PEER_ID, 30),
                        historyMessage("response-second", null, PEER_ID, 30),
                        historyMessage("response-third", null, PEER_ID, 30),
                    ),
                ),
            )
        }

        val result = client.fetch(privateScope()) as QqOneBotHistoryResult.Fetched

        assertEquals(
            listOf("response-first", "response-second", "response-third"),
            result.records.map { it.event.message.messageId },
        )
    }

    @Test
    fun sentHistoryTrimsBothScopesWithoutRequiringAPrivatePeerField() = runBlocking {
        for (scope in listOf(privateScope(), groupScope())) {
            val sent = sentMessage(scope)
            val client = QqOneBotHistoryClient { _, _ ->
                QqOneBotActionResult.Response(historyResponse(listOf(
                    historyMessage("older", 1, PEER_ID, 100),
                    sent,
                    historyMessage("newer", 3, PEER_ID, 100),
                )))
            }
            val result = client.fetch(scope) as QqOneBotHistoryResult.Fetched
            assertTrue(result.trimmedThroughOwnReply)
            assertEquals(listOf("newer"), result.records.map { it.event.message.messageId })
            val live = OneBotMessageParser().parse(sent.toString())
            if (scope.conversationKind == OneBotConversationKind.GROUP) {
                assertTrue(live is OneBotPayloadParseResult.Message)
            } else {
                assertEquals(OneBotPayloadParseResult.Ignored, live)
            }
        }
    }

    @Test
    fun sentHistoryRejectsMissingOrConflictingAccountSenderAndConversation() {
        val parser = OneBotMessageParser()
        val scope = privateScope()
        val sent = sentMessage(scope)
        fun invalid(row: JsonObject, target: OneBotHistoryScope = scope) =
            assertEquals(OneBotHistoryItemParseResult.Invalid, parser.parseHistoryItem(row, target))
        for (field in listOf("self_id", "user_id", "sender", "message_type")) {
            invalid(JsonObject(sent - field))
        }
        for (field in listOf("self_id", "account_id", "user_id", "sender_id", "target_id", "peer_id", "group_id")) {
            invalid(JsonObject(sent + (field to JsonPrimitive(GROUP_ID))))
        }
        invalid(JsonObject(sent + ("sender" to buildJsonObject { put("user_id", PEER_ID) })))
        val group = sentMessage(groupScope())
        invalid(JsonObject(group - "group_id"), groupScope())
        invalid(JsonObject(group + ("group_id" to JsonPrimitive(PEER_ID))), groupScope())
        invalid(group)
        invalid(sent, groupScope())
    }

    private fun groupScope() = OneBotHistoryScope(
        accountId = ACCOUNT_ID,
        conversationKind = OneBotConversationKind.GROUP,
        conversationId = GROUP_ID,
        historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
    )

    private fun sentMessage(scope: OneBotHistoryScope) = buildJsonObject {
        put("post_type", "message_sent")
        put("message_type", if (scope.conversationKind == OneBotConversationKind.GROUP) "group" else "private")
        if (scope.conversationKind == OneBotConversationKind.GROUP) put("group_id", GROUP_ID.toLong())
        put("self_id", ACCOUNT_ID.toLong())
        put("user_id", ACCOUNT_ID.toLong())
        put("sender", buildJsonObject { put("user_id", ACCOUNT_ID.toLong()) })
        put("message_id", "own")
        put("real_seq", "2")
        put("raw_message", "synthetic")
    }

    @Test
    fun skipsSystemRowsButRejectsForeignIdentityAndMalformedRows() = runBlocking {
        val parser = OneBotMessageParser()
        val scope = privateScope()
        val system = historyMessage("system", null, PEER_ID, 100).toMutableMap().also {
            it["post_type"] = kotlinx.serialization.json.JsonPrimitive("notice")
        }.let(::JsonObject)
        val foreignPeer = historyMessage("foreign", null, PEER_ID, 101).toMutableMap().also {
            it["peer_id"] = kotlinx.serialization.json.JsonPrimitive(GROUP_ID)
        }.let(::JsonObject)
        val malformed = buildJsonObject { put("message_id", "missing-sender") }
        val records = listOf(
            parser.parseHistoryItem(system, scope),
            parser.parseHistoryItem(foreignPeer, scope),
            parser.parseHistoryItem(malformed, scope),
        )

        assertEquals(OneBotHistoryItemParseResult.Ignored, records[0])
        assertEquals(OneBotHistoryItemParseResult.Invalid, records[1])
        assertEquals(OneBotHistoryItemParseResult.Invalid, records[2])

        val skipsSystem = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                historyResponse(listOf(system, historyMessage("valid", null, PEER_ID, 102))),
            )
        }
        val skipped = skipsSystem.fetch(scope) as QqOneBotHistoryResult.Fetched
        assertEquals(listOf("valid"), skipped.records.map { it.event.message.messageId })

        val rejectsForeignBatch = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(historyResponse(listOf(historyMessage("valid", null, PEER_ID, 102), foreignPeer)))
        }
        assertEquals(
            QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_RESPONSE),
            rejectsForeignBatch.fetch(scope),
        )
    }

    @Test
    fun rejectsMalformedAndUnauthorizedScopesBeforeCallingOneBot() = runBlocking {
        var actionCalls = 0
        val client = QqOneBotHistoryClient { _, _ ->
            actionCalls += 1
            QqOneBotActionResult.Response(historyResponse(emptyList()))
        }
        val mismatchedScope = privateScope().copy(canonicalConversationId = "private:$GROUP_ID")
        val wrongGroupVisibility = OneBotHistoryScope(
            accountId = ACCOUNT_ID,
            conversationKind = OneBotConversationKind.GROUP,
            conversationId = GROUP_ID,
            historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
        )

        assertEquals(
            QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_SCOPE),
            client.fetch(mismatchedScope),
        )
        assertEquals(
            QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_SCOPE),
            client.fetch(wrongGroupVisibility),
        )
        assertEquals(0, actionCalls)
    }

    @Test
    fun reportsSafeFailureKindsForUnavailableOrRejectedAction() = runBlocking {
        val notConnected = QqOneBotHistoryClient { _, _ -> QqOneBotActionResult.NotConnected }
        val rejected = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(
                buildJsonObject {
                    put("status", "failed")
                    put("retcode", 100)
                    put("message", "sensitive server detail")
                },
            )
        }
        val malformed = QqOneBotHistoryClient { _, _ ->
            QqOneBotActionResult.Response(buildJsonObject { put("status", "ok"); put("retcode", 0) })
        }

        assertEquals(QqOneBotHistoryFailure.NOT_CONNECTED, (notConnected.fetch(privateScope()) as QqOneBotHistoryResult.Failed).reason)
        assertEquals(QqOneBotHistoryFailure.REMOTE_REJECTED, (rejected.fetch(privateScope()) as QqOneBotHistoryResult.Failed).reason)
        assertEquals(QqOneBotHistoryFailure.INVALID_RESPONSE, (malformed.fetch(privateScope()) as QqOneBotHistoryResult.Failed).reason)
    }

    private fun privateScope() = OneBotHistoryScope(
        accountId = ACCOUNT_ID,
        conversationKind = OneBotConversationKind.PRIVATE,
        conversationId = PEER_ID,
        historyVisibility = PlatformHistoryVisibility.PRIVATE,
    )

    private fun historyResponse(messages: List<JsonObject>) = buildJsonObject {
        put("status", "ok")
        put("retcode", 0)
        put("data", buildJsonObject {
            put("messages", JsonArray(messages))
        })
    }

    private fun historyMessage(
        id: String,
        sequence: Int?,
        senderId: String,
        timeSeconds: Long,
    ) = buildJsonObject {
        put("message_id", id)
        sequence?.let { put("message_seq", it) }
        put("time", timeSeconds)
        put("user_id", senderId)
        put("sender", buildJsonObject {
            put("user_id", senderId)
            put("nickname", "synthetic")
        })
        put("message", buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("data", buildJsonObject { put("text", "message $id") })
            })
        })
    }

    private companion object {
        const val ACCOUNT_ID = "1000"
        const val PEER_ID = "2000"
        const val GROUP_ID = "3000"
    }
}
