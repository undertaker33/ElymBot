package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class TelegramMessagesTest {
    private val account = TelegramAccount("12345:abcdefghijklmnopqrstuvwxyz", "12345", "Bot", "ExampleBot")
    private val messages = TelegramMessages(ToolInstallationIdentity("telegram", "test")).apply { reset(account) }
    private fun parse(raw: String) = messages.parse(account, Json.parseToJsonElement(raw).jsonObject)

    @Test fun privateMessageAndReplyAreScoped() {
        val result = parse("""{"message":{"message_id":7,"date":100,"chat":{"id":42,"type":"private"},"from":{"id":42,"is_bot":false,"first_name":"User"},"text":"hello","reply_to_message":{"message_id":6,"chat":{"id":42}}}}""")!!
        assertEquals("42", result.message.origin.actorId)
        assertEquals("42", result.message.target?.conversationId)
        assertEquals("6", result.message.reference?.messageId)
        assertTrue(messages.routeFor("7", result.message.target!!))
        assertNull(parse("""{"message":{"message_id":8,"chat":{"id":42,"type":"private"},"from":{"id":43,"is_bot":false},"text":"bad"}}"""))
    }

    @Test fun topicAndDirectedCommandKeepOriginalRoute() {
        val result = parse("""{"message":{"message_id":11,"message_thread_id":9,"chat":{"id":-10042,"type":"supergroup","title":"Group"},"from":{"id":42,"is_bot":false,"first_name":"User"},"text":"/ask@ExampleBot hi","entities":[{"type":"bot_command","offset":0,"length":15}]}}""")!!
        assertEquals("9", result.message.origin.threadId)
        assertTrue(result.message.segments.any { it == AgentMessageSegment.Mention("12345") })
        assertTrue(messages.directory().any { it.kind == PlatformDirectoryKind.TOPIC && it.parentId == "-10042" })
        assertFalse(messages.routeFor("11", result.message.target!!.copy(threadId = "10")))
    }

    @Test fun channelIsContextOnlyAndAnonymousGroupIsRejected() {
        val result = parse("""{"channel_post":{"message_id":12,"chat":{"id":-10043,"type":"channel","title":"Channel"},"text":"post"}}""")!!
        assertEquals(PlatformInboundProcessing.CONTEXT_ONLY, result.processing)
        assertEquals(PlatformMessageScene.CHANNEL, result.message.origin.scene)
        assertNull(result.message.origin.actorId)
        assertNull(parse("""{"message":{"message_id":13,"chat":{"id":-10042,"type":"supergroup"},"from":{"id":42,"is_bot":false},"sender_chat":{"id":-10042},"text":"anonymous"}}"""))
    }

    @Test fun tokenAndIdsAreBounded() {
        assertTrue(validTelegramToken(account.token))
        assertFalse(validTelegramToken("https://example.org"))
        assertFalse(validTelegramToken(account.token + "/getMe"))
        assertFalse(telegramId("0"))
        assertFalse(telegramId("999999999999999999999999"))
    }
}
