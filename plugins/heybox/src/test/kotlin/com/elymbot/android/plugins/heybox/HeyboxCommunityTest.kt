package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.ScheduledPlatformMentionRequest
import com.elymbot.core.contract.ScheduledPlatformReadRequest
import com.elymbot.core.contract.ScheduledReadingSource
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.PlatformInboundRejection
import com.elymbot.core.contract.PlatformInboundResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeyboxCommunityTest {
    private fun profile(id: String) = "${HeyboxSite.ORIGIN}/app/user/profile/$id"
    private fun comment(
        id: String, root: String, author: String, parent: String? = null, mentions: Set<String> = emptySet(),
    ) = HeyboxComment(id, root, parent, profile(author), "text", "Name $author", mentions)
    private fun post(author: String, comments: List<HeyboxComment>) = HeyboxPost(
        "${HeyboxSite.ORIGIN}/app/bbs/link/123", profile(author), "Title", "Body", false, true, comments, emptyList(),
    )

    @Test fun directoryRequiresCurrentAccountAndActualProfileLinks() {
        val directory = HeyboxDirectory()
        val posts = listOf(post("12", listOf(comment("3", "3", "42"), comment("4", "3", "13"))))
        directory.observe("42", posts)
        assertTrue(directory.snapshot("42").isEmpty())
        directory.activate("42")
        directory.observe("42", posts)
        assertEquals(setOf("12", "13"), directory.snapshot("42").map { it.id }.toSet())
        assertTrue(directory.snapshot("42").all { it.kind == PlatformDirectoryKind.USER && it.parentId == null })
        directory.activate("99")
        directory.observe("42", posts)
        assertTrue(directory.snapshot("99").isEmpty())
        directory.activate(null)
        assertTrue(directory.snapshot("42").isEmpty())
    }

    @Test fun notificationRequiresExactMentionOrVerifiedParent() {
        val root = comment("3", "3", "42")
        val child = comment("4", "3", "13", "3")
        assertEquals(HeyboxNotificationAction.DIRECT_REPLY, heyboxNotificationAction("comment", "42", child, root))
        assertEquals(HeyboxNotificationAction.IGNORE, heyboxNotificationAction("comment", "42", child, root.copy(id = "9")))
        assertEquals(HeyboxNotificationAction.IGNORE, heyboxNotificationAction("comment", "42", root, null))
        assertEquals(HeyboxNotificationAction.IGNORE, heyboxNotificationAction("at", "42", child.copy(parentId = null), null))
        assertEquals(HeyboxNotificationAction.MENTION, heyboxNotificationAction("at", "42",
            child.copy(mentionedAccounts = setOf("42")), null))
        assertEquals(HeyboxNotificationAction.IGNORE, heyboxNotificationAction("comment", "42",
            child.copy(mentionedAccounts = setOf("42"), parentId = null), null))
    }

    @Test fun stoppedOrUnidentifiedAccountCannotReadOrSend() = runBlocking {
        val installation = ToolInstallationIdentity("heybox", "one")
        val handle = HeyboxPlatformHandle(installation)
        try {
            val request = ScheduledPlatformReadRequest(installation, "42", ScheduledReadingSource.Search("game"),
                emptySet(), 1)
            assertTrue(!handle.readScheduledPosts(request).available)
            assertTrue(!handle.readScheduledPosts(request.copy(limit = 0)).available)
            assertTrue(handle.scheduledReadingSections("42").names.isEmpty())
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MENTION, false),
                handle.mentionScheduledPost(ScheduledPlatformMentionRequest(installation, "42", "123",
                    "${HeyboxSite.ORIGIN}/app/bbs/link/123", "13", "operation")))
            val route = MessageRoute("heybox", "123", "42", installationIdentity = installation,
                scene = PlatformMessageScene.COMMENT, contentId = "123")
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false),
                handle.send(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Text("fixture")))))
        } finally {
            handle.close()
        }
    }

    @Test fun dispatchHistoryIsBoundedWithoutForgettingUncertainAttempts() {
        val claims = HeyboxDispatchClaims()
        assertTrue(claims.claim("account-a/first"))
        for (i in 1..1200) claims.claim("account-a/post-$i")
        assertTrue(claims.contains("account-a/first"))
        assertTrue(!claims.claim("account-a/first"))
        assertTrue(claims.claim("account-b/first"))
    }

    @Test fun mixedRejectionsDistinguishPermanentRetryAndStop() {
        val outcomes = listOf(
            PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
            PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
            PlatformInboundResult.Accepted,
            PlatformInboundResult.Duplicate,
            PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE),
            PlatformInboundResult.Rejected(PlatformInboundRejection.INACTIVE_INSTANCE),
        ).map(::heyboxPollDisposition)
        assertEquals(listOf(HeyboxPollDisposition.SKIP, HeyboxPollDisposition.RETRY,
            HeyboxPollDisposition.ACCEPT, HeyboxPollDisposition.ACCEPT, HeyboxPollDisposition.SKIP,
            HeyboxPollDisposition.STOP), outcomes)
    }

    @Test fun historyPreservesAuthorsAndParentsWithinOneRootOnly() {
        val root = comment("10", "10", "12")
        val child = comment("11", "10", "13", "10")
        val own = comment("12", "10", "42", "11")
        val foreign = comment("20", "20", "14")
        val target = comment("13", "10", "15", "11")
        val post = post("12", listOf(root, child, child, own, foreign, target))
        val installation = ToolInstallationIdentity("heybox", "one")
        val history = heyboxCommunityHistory(post, "10", "13", "42", installation)
        assertEquals(listOf("10", "11"), history.map { it.messageId })
        assertEquals(listOf("12", "13"), history.map { it.origin.actorId })
        assertEquals("10", history.last().reference?.messageId)
        assertTrue(history.all { it.origin.threadId == "10" && it.origin.installationIdentity == installation })
        assertTrue(heyboxCommunityHistory(post, "10", "missing", "42", installation).isEmpty())
        val mention = requireNotNull(heyboxCommunityMessage(post, "10", "42", installation, target, mention = true))
        assertEquals("10", mention.communityContext?.rootCommentId)
        assertEquals("11", mention.reference?.messageId)
        assertTrue(mention.segments.first() is AgentMessageSegment.Mention)
        val conflict = post.copy(comments = listOf(root, child, child.copy(authorUrl = profile("99")), target))
        val unresolved = requireNotNull(heyboxCommunityMessage(conflict, "10", "42", installation, target))
        assertEquals(null, unresolved.reference)
        assertEquals(listOf("10"), heyboxCommunityHistory(conflict, "10", "13", "42", installation).map { it.messageId })
    }
}
