package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.QqPlatformSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOneBotHistoryAdapterTest {
    @Test
    fun privateBackfillIsContextOnlyAndNeverRunsSlashCommandsOrWakeWordPolicy() = runBlocking {
        val scope = privateScope()
        val record = parseHistory(scope, "cmd-1", PEER_ID, "/reset")
        val adapter = QqOneBotInboundAdapter()
        val received = mutableListOf<PlatformInboundEnvelope>()
        val sink = PlatformInboundSink { envelope ->
            received += envelope
            PlatformInboundResult.Accepted
        }

        val result = adapter.acceptHistory(
            record,
            scope,
            configuration(privateChatRequiresWakeWord = true),
            sink,
        )

        assertTrue(result is QqOneBotIngressResult.Forwarded)
        val envelope = received.single()
        assertEquals(PlatformInboundProcessing.CONTEXT_ONLY, envelope.processing)
        assertEquals(PlatformHistoryVisibility.PRIVATE, envelope.historyVisibility)
        assertEquals("private:$PEER_ID", envelope.message.origin.conversationId)
        assertEquals(PEER_ID, envelope.message.origin.actorId)
        assertNull(envelope.message.target)
        assertEquals("/reset", envelope.message.segments.filterIsInstance<AgentMessageSegment.Text>().single().value)
    }

    @Test
    fun publicGroupBackfillUsesSharedGroupRouteAndRequiresCurrentPublicHistorySetting() = runBlocking {
        val scope = groupScope()
        val record = parseHistory(scope, "group-1", PEER_ID, "context")
        val adapter = QqOneBotInboundAdapter()
        val received = mutableListOf<PlatformInboundEnvelope>()
        val sink = PlatformInboundSink { envelope ->
            received += envelope
            PlatformInboundResult.Accepted
        }

        val allowed = adapter.acceptHistory(
            record,
            scope,
            configuration(publicGroupHistoryGroupIds = setOf(GROUP_ID)),
            sink,
        )
        val rejected = adapter.acceptHistory(
            parseHistory(scope, "group-2", PEER_ID, "context"),
            scope,
            configuration(),
            sink,
        )

        assertTrue(allowed is QqOneBotIngressResult.Forwarded)
        assertEquals(PlatformInboundProcessing.CONTEXT_ONLY, received.single().processing)
        assertEquals(PlatformHistoryVisibility.GROUP_PUBLIC, received.single().historyVisibility)
        assertEquals("group:$GROUP_ID", received.single().message.origin.conversationId)
        assertEquals(null, received.single().message.target)
        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.NOT_ALLOWED), rejected)
        assertEquals(1, received.size)
    }

    @Test
    fun historicalMediaLocatorExistsOnlyDuringHostAccept() = runBlocking {
        val scope = privateScope()
        val mediaSources = QqMediaSourceRegistry()
        val adapter = QqOneBotInboundAdapter(mediaSources = mediaSources)
        val record = parseHistory(scope, "image-1", PEER_ID, "photo", includeImage = true)
        var availableDuringAccept = false
        val sink = PlatformInboundSink { envelope ->
            val resourceId = envelope.message.segments.filterIsInstance<AgentMessageSegment.Image>()
                .single().resource.resourceId
            availableDuringAccept = mediaSources.find(resourceId) != null
            PlatformInboundResult.Accepted
        }

        adapter.acceptHistory(record, scope, configuration(), sink)

        val resourceId = record.event.message.segments.filterIsInstance<AgentMessageSegment.Image>()
            .single().resource.resourceId
        assertTrue(availableDuringAccept)
        assertNull(mediaSources.find(resourceId))
    }

    @Test
    fun overlappingMediaLeasesForTheSameResourceDoNotReleaseEachOther() = runBlocking {
        val registry = QqMediaSourceRegistry()
        val firstSource = mediaSource("same-resource", "first-locator")
        val secondSource = mediaSource("same-resource", "second-locator")
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val first = async {
            registry.withEventSources(listOf(firstSource)) {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }
        withTimeout(3_000) { firstEntered.await() }

        registry.withEventSources(listOf(secondSource)) {
            assertEquals(secondSource, registry.find("same-resource"))
        }

        assertEquals(firstSource, registry.find("same-resource"))
        releaseFirst.complete(Unit)
        withTimeout(3_000) { first.await() }
        assertNull(registry.find("same-resource"))
    }

    @Test
    fun liveBackfillRaceUsesSameRemoteIdentityAndLiveWinsEitherArrivalOrder() = runBlocking {
        suspend fun runRace(historyFirst: Boolean): RaceResult {
            val scope = privateScope()
            val adapter = QqOneBotInboundAdapter()
            val stored = linkedMapOf<String, PlatformInboundEnvelope>()
            val triggered = mutableSetOf<String>()
            var accepts = 0
            val sink = PlatformInboundSink { envelope ->
                accepts += 1
                val id = requireNotNull(envelope.message.messageId)
                val previous = stored[id]
                when {
                    previous == null -> stored[id] = envelope
                    previous.processing == PlatformInboundProcessing.CONTEXT_ONLY &&
                        envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT -> stored[id] = envelope
                }
                if (envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT) triggered += id
                PlatformInboundResult.Accepted
            }
            val history = parseHistory(scope, "shared-1", PEER_ID, "same message")
            val live = privateLivePayload("shared-1", "same message")
            if (historyFirst) {
                adapter.acceptHistory(history, scope, configuration(), sink)
                adapter.accept(live, configuration(), sink)
            } else {
                adapter.accept(live, configuration(), sink)
                adapter.acceptHistory(history, scope, configuration(), sink)
            }
            return RaceResult(accepts, stored.values.single().message.messageId.orEmpty(), triggered.size, stored.values.single().processing)
        }

        val historyFirst = runRace(historyFirst = true)
        val liveFirst = runRace(historyFirst = false)

        assertEquals(RaceResult(2, "shared-1", 1, PlatformInboundProcessing.TRIGGER_AGENT), historyFirst)
        assertEquals(RaceResult(1, "shared-1", 1, PlatformInboundProcessing.TRIGGER_AGENT), liveFirst)
    }

    @Test
    fun liveArrivalDuringBackfillAcceptPromotesOnceAndKeepsCanonicalMessage() = runBlocking {
        val scope = privateScope()
        val adapter = QqOneBotInboundAdapter()
        val backfillEntered = CompletableDeferred<Unit>()
        val releaseBackfill = CompletableDeferred<Unit>()
        val stored = linkedMapOf<String, PlatformInboundEnvelope>()
        val triggered = mutableSetOf<String>()
        var accepts = 0
        val sink = PlatformInboundSink { envelope ->
            accepts += 1
            val messageId = requireNotNull(envelope.message.messageId)
            val previous = stored[messageId]
            if (previous == null || previous.processing == PlatformInboundProcessing.CONTEXT_ONLY &&
                envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT
            ) stored[messageId] = envelope
            if (envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT) triggered += messageId
            if (envelope.processing == PlatformInboundProcessing.CONTEXT_ONLY) {
                backfillEntered.complete(Unit)
                releaseBackfill.await()
            }
            PlatformInboundResult.Accepted
        }

        val history = async {
            adapter.acceptHistory(parseHistory(scope, "shared-concurrent", PEER_ID, "same message"), scope, configuration(), sink)
        }
        withTimeout(3_000) { backfillEntered.await() }
        val live = adapter.accept(
            privateLivePayload("shared-concurrent", "same message"),
            configuration(),
            sink,
        )
        releaseBackfill.complete(Unit)
        withTimeout(3_000) { history.await() }

        assertTrue(live is QqOneBotIngressResult.Forwarded)
        assertEquals(2, accepts)
        assertEquals(setOf("shared-concurrent"), triggered)
        assertEquals(1, stored.size)
        assertEquals(PlatformInboundProcessing.TRIGGER_AGENT, stored.values.single().processing)
        assertEquals("private:$PEER_ID", stored.values.single().message.origin.conversationId)
    }

    @Test
    fun backfillNeverPromotesWhenLiveMessageFailsCurrentTriggerPolicy() = runBlocking {
        val scope = privateScope()
        val adapter = QqOneBotInboundAdapter()
        val received = mutableListOf<PlatformInboundEnvelope>()
        val sink = PlatformInboundSink { envelope ->
            received += envelope
            PlatformInboundResult.Accepted
        }
        val restrictive = configuration(privateChatRequiresWakeWord = true)

        adapter.acceptHistory(parseHistory(scope, "shared-2", PEER_ID, "ordinary"), scope, restrictive, sink)
        val live = adapter.accept(privateLivePayload("shared-2", "ordinary"), restrictive, sink)

        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.WAKE_WORD_REQUIRED), live)
        assertEquals(listOf(PlatformInboundProcessing.CONTEXT_ONLY), received.map(PlatformInboundEnvelope::processing))
    }

    @Test
    fun activeSettingsAreRecheckedBeforeBackfillDispatch() = runBlocking {
        val scope = privateScope()
        val adapter = QqOneBotInboundAdapter(
            currentSettingsProvider = { configuration(whitelistEnabled = true) },
        )
        var sinkCalls = 0
        val sink = PlatformInboundSink {
            sinkCalls += 1
            PlatformInboundResult.Accepted
        }

        val result = adapter.acceptHistory(
            parseHistory(scope, "revoked-1", PEER_ID, "context"),
            scope,
            configuration(),
            sink,
        )

        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.NOT_ALLOWED), result)
        assertEquals(0, sinkCalls)
    }

    private fun parseHistory(
        scope: OneBotHistoryScope,
        messageId: String,
        senderId: String,
        text: String,
        includeImage: Boolean = false,
    ): OneBotHistoryRecord {
        val message = buildJsonObject {
            put("message_id", messageId)
            put("time", 1)
            put("user_id", senderId)
            put("sender", buildJsonObject {
                put("user_id", senderId)
                put("nickname", "synthetic")
            })
            put("message", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("data", buildJsonObject { put("text", text) })
                })
                if (includeImage) {
                    add(buildJsonObject {
                        put("type", "image")
                        put("data", buildJsonObject {
                            put("file", "private-image-locator")
                            put("url", "https://media.invalid/private-image")
                            put("name", "synthetic.png")
                        })
                    })
                }
            })
        }
        return requireNotNull(OneBotMessageParser().parseHistoryMessage(message, scope))
    }

    private fun privateScope() = OneBotHistoryScope(
        accountId = ACCOUNT_ID,
        conversationKind = OneBotConversationKind.PRIVATE,
        conversationId = PEER_ID,
        historyVisibility = PlatformHistoryVisibility.PRIVATE,
    )

    private fun mediaSource(resourceId: String, locator: String) = OneBotMediaSource(
        resourceId = resourceId,
        segmentType = "image",
        fileToken = locator,
        downloadUrl = null,
        displayName = null,
    )

    private fun groupScope() = OneBotHistoryScope(
        accountId = ACCOUNT_ID,
        conversationKind = OneBotConversationKind.GROUP,
        conversationId = GROUP_ID,
        historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
    )

    private fun configuration(
        privateChatRequiresWakeWord: Boolean = false,
        whitelistEnabled: Boolean = false,
        allowedPrivateUserIds: Set<String> = emptySet(),
        publicGroupHistoryGroupIds: Set<String> = emptySet(),
    ) = QqPlatformSettings(
        privateChatRequiresWakeWord = privateChatRequiresWakeWord,
        whitelistEnabled = whitelistEnabled,
        allowedPrivateUserIds = allowedPrivateUserIds,
        publicGroupHistoryGroupIds = publicGroupHistoryGroupIds,
    )

    private fun privateLivePayload(messageId: String, text: String) =
        """{"post_type":"message","message_type":"private","self_id":"$ACCOUNT_ID","user_id":"$PEER_ID","message_id":"$messageId","message":[{"type":"text","data":{"text":"$text"}}]}"""

    private data class RaceResult(
        val sinkCalls: Int,
        val messageId: String,
        val triggeredMessageCount: Int,
        val storedProcessing: PlatformInboundProcessing,
    )

    private companion object {
        const val ACCOUNT_ID = "1000"
        const val PEER_ID = "2000"
        const val GROUP_ID = "3000"
    }
}
