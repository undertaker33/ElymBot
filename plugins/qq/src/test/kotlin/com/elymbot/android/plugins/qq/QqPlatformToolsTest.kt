package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlatformToolsTest {
    private val installation = ToolInstallationIdentity("qq", "instance")
    private val route = MessageRoute("qq", "private:2000", "1000", "2000", installation, PlatformMessageScene.PRIVATE)

    @Test
    fun shareCardsExtractOnlyDisplayFieldsAndSafeLinks() {
        val card = parseQqShareCard(
            """{"prompt":"Share","meta":{"detail_1":{"title":"Video","desc":"Description","qqdocurl":"https://www.bilibili.com/video/BV123?p=2&token=secret"}}}""",
        ) as AgentMessageSegment.Card
        assertEquals("Video", card.title)
        assertEquals("Description", card.description)
        assertEquals("https://www.bilibili.com/video/BV123?p=2", card.url)
        assertNull((parseQqShareCard("""{"title":"Bad","url":"https://user:pass@example.com/a"}""") as AgentMessageSegment.Card).url)
        assertNull(parseQqShareCard("{invalid"))
        assertNull(parseQqShareCard("x".repeat(65_537)))
    }

    @Test
    fun directoryAndSendRejectUnattestedCallsWithoutPlatformEffects() = runBlocking {
        var account: String? = "1000"
        var effects = 0
        val tools = QqPlatformTools(
            accountId = { account },
            send = { effects++; PlatformDeliveryResult.Delivered() },
            action = { _, _ -> effects++; QqOneBotActionResult.NotConnected },
            installation = installation,
            copyMedia = { _, _, _ -> effects++; PlatformMediaReadResult.Failed },
        )
        val context = ToolExecutionContext(
            sessionId = "main", turnSequence = 1, attemptId = "attempt",
            historyUpperBoundExclusive = 2, scope = ToolScope.MAIN_SESSION,
            inputMessage = AgentMessage("1", origin = route, segments = emptyList()),
            installationIdentity = installation,
        )
        assertEquals(5, tools.sources.size)
        assertEquals(PluginToolAccess.PLATFORM_ACTION, tools.declarations.single { it.toolId == "qq_send" }.access)
        for (id in listOf("qq_friends", "qq_group_members", "qq_send", "qq_share", "qq_resource_read")) {
            val result = tools.sources.single { it.definition.id == id }.execute(ModelToolCall("call", id, "{}"), context) {}
            assertEquals(ToolResultStatus.FAILED, result.status)
        }
        account = null
        val disconnected = tools.sources.first().execute(ModelToolCall("call", "qq_friends", "{}"), context) {}
        assertTrue(disconnected.content.contains("not_connected"))
        assertEquals(0, effects)
    }

    @Test
    fun retainedLocationsRequireAcceptedEventExactRouteAndFreshLifetime() = runBlocking {
        var now = 0L
        val registry = QqMediaSourceRegistry { now }
        val source = OneBotMediaSource("qq:1000:1:0", "image", "file-token", null, null)
        val event = OneBotInboundEvent(
            message = AgentMessage("1", origin = route.copy(installationIdentity = null), segments = emptyList()),
            accountId = "1000", senderId = "2000", senderName = null, groupId = null, groupName = null,
            conversationKind = OneBotConversationKind.PRIVATE, mentionsSelf = false, mentionsAll = false,
            text = "", mediaSources = listOf(source),
        )
        registry.withAcceptedEventSources(event) { PlatformInboundResult.Duplicate }
        assertNull(registry.find(source.resourceId, route))
        registry.withAcceptedEventSources(event) {
            assertEquals(source, registry.find(source.resourceId))
            PlatformInboundResult.Accepted
        }
        assertNull(registry.find(source.resourceId))
        assertEquals(source, registry.find(source.resourceId, route))
        assertNull(registry.find(source.resourceId, route.copy(actorId = "3000")))
        assertNull(registry.find(source.resourceId, route.copy(accountId = "3000")))
        now = 300_000L
        assertNull(registry.find(source.resourceId, route))
        registry.clear()
    }

    @Test
    fun clearingDuringIngestionCannotRestoreOldLocations() = runBlocking {
        val registry = QqMediaSourceRegistry()
        val source = OneBotMediaSource("qq:1000:1:0", "image", "file-token", null, null)
        val event = OneBotInboundEvent(
            message = AgentMessage("1", origin = route, segments = emptyList()),
            accountId = "1000", senderId = "2000", senderName = null, groupId = null, groupName = null,
            conversationKind = OneBotConversationKind.PRIVATE, mentionsSelf = false, mentionsAll = false,
            text = "", mediaSources = listOf(source),
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val ingest = async {
            registry.withAcceptedEventSources(event) {
                entered.complete(Unit)
                release.await()
                PlatformInboundResult.Accepted
            }
        }
        entered.await()
        registry.clear()
        release.complete(Unit)
        ingest.await()
        assertNull(registry.find(source.resourceId, route))
    }
}
