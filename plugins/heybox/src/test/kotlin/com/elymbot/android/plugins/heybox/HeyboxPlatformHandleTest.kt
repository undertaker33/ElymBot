package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebSession
import com.elymbot.core.contract.PlatformWebSessionProvider
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolResultImageSource
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ScheduledPlatformReadRequest
import com.elymbot.core.contract.ScheduledReadingSource
import com.elymbot.core.contract.CommunityMessageContext
import com.elymbot.core.contract.CommunityDispatchAuthorization
import com.elymbot.core.contract.CommunityDispatchResult
import com.elymbot.core.contract.PlatformInboundRejection
import com.elymbot.core.contract.PlatformInboundEnvelope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeyboxPlatformHandleTest {
    private val installation = ToolInstallationIdentity("heybox", "instance")
    private val post = HeyboxSite.ORIGIN + "/app/bbs/link/Post1"
    private val profile = HeyboxSite.ORIGIN + "/app/user/profile/owner"
    private val context = ToolExecutionContext(
        sessionId = "session", turnSequence = 1, attemptId = "attempt", historyUpperBoundExclusive = 2,
        scope = ToolScope.MAIN_SESSION, executionId = "execution", installationIdentity = installation,
    )
    private val sink = PlatformInboundSink { PlatformInboundResult.Accepted }
    private fun permitDispatch() = CommunityDispatchAuthorization { action ->
        if (action()) CommunityDispatchResult.Submitted else CommunityDispatchResult.Rejected
    }

    private class Images : HeyboxImageFetcher {
        var requests = 0
        var resumes = 0
        var closed = false
        override suspend fun fetch(url: String): HeyboxImageResult {
            requests++
            return HeyboxImageResult.Available(ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/jpeg"))
        }
        override fun resumeAfterLogin() { resumes++ }
        override fun close() { closed = true }
    }

    private inner class Host : PlatformWebSessionProvider {
        var account: String? = profile
        var postAuthor: String = profile
        var loginCount = 0
        var clearCount = 0
        var signedSessions = 0
        var guestSessions = 0
        var rotateAfterDetail = false
        var secondPost = false
        var failSecond = false
        var secondFailure: String? = null
        val accountResults = ArrayDeque<String>()
        val menuResults = ArrayDeque<String>()
        var accountProbes = 0
        var menuOpens = 0
        var menuRequests = 0
        var restriction: com.elymbot.core.contract.PlatformWebRestriction? = null
        val detailCalls = mutableListOf<String>()
        var activeSigned = 0
        val communityOps = mutableListOf<String>()
        var confirmDelivery = true
        var notificationKeys: List<String>? = null
        var notificationKey = ""
        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
            error("Guest processes are not used")

        override suspend fun clearWebSessionData(): PlatformWebResult {
            clearCount++
            account = null
            return PlatformWebResult.Ready
        }

        override suspend fun openWebSession(
            origin: String, operations: Map<String, String>, anonymous: Boolean,
        ): PlatformWebSession {
            assertEquals(HeyboxSite.ORIGIN, origin)
            assertEquals(setOf(HeyboxDom.OPERATION_ID, "heybox.community"), operations.keys)
            if (anonymous) guestSessions++ else {
                signedSessions++
                activeSigned++
                check(activeSigned == 1)
            }
            return object : PlatformWebSession {
                var url = ""
                var closed = false
                override suspend fun navigate(url: String): PlatformWebResult {
                    check(!closed)
                    restriction?.let { return PlatformWebResult.Restricted(it) }
                    this.url = url
                    return PlatformWebResult.Ready
                }
                override suspend fun evaluate(operationId: String, argumentsJson: String): PlatformWebResult {
                    check(!closed)
                    val args = Json.parseToJsonElement(argumentsJson) as JsonObject
                    val op = (args["op"] as JsonPrimitive).content
                    if (operationId == "heybox.community") {
                        communityOps += op
                        val response = buildJsonObject {
                            put("kind", "interaction")
                            put("stage", when (op) {
                                "prepare" -> "prepared"
                                "submit" -> "dispatched"
                                "audit" -> if (confirmDelivery) "confirmed" else "unconfirmed"
                                else -> error("Unexpected community operation")
                            })
                            if (op == "audit" && confirmDelivery) put("id", "55")
                        }
                        return PlatformWebResult.Data(response.toString())
                    }
                    assertEquals(HeyboxDom.OPERATION_ID, operationId)
                    val result = when (op) {
                        "account" -> {
                            accountProbes++
                            val pending = accountResults.removeFirstOrNull()
                            if (pending != null) buildJsonObject { put("error", pending) }
                            else if (account == null || anonymous) buildJsonObject { put("error", "IDENTITY_UNVERIFIED") }
                            else buildJsonObject { put("kind", "account"); put("profileUrl", account!!) }
                        }
                        "openAccountMenu" -> {
                            menuRequests++
                            val pending = menuResults.removeFirstOrNull()
                            if (pending != null) buildJsonObject { put("error", pending) }
                            else {
                                menuOpens++
                                buildJsonObject { put("kind", "menu_opened") }
                            }
                        }
                        "sections" -> buildJsonObject {
                            put("kind", "sections"); put("truncated", false)
                            put("sections", buildJsonArray { add(JsonPrimitive("Games")) })
                        }
                        "openSearch" -> {
                            url = HeyboxSite.searchPage((args["query"] as JsonPrimitive).content)
                            buildJsonObject { put("kind", "navigation") }
                        }
                        "openSection" -> {
                            url = HeyboxSite.ORIGIN + "/app/topic/link/Topic1"
                            buildJsonObject { put("kind", "navigation") }
                        }
                        "sectionLocation" -> buildJsonObject { put("kind", "sectionLocation"); put("url", url) }
                        "notifications" -> buildJsonObject {
                            put("kind", "notifications"); put("end", true)
                            put("keys", buildJsonArray {
                                if ((args["tab"] as JsonPrimitive).content == "at")
                                    notificationKeys.orEmpty().forEach { add(JsonPrimitive(it)) }
                            })
                        }
                        "openNotification" -> {
                            notificationKey = (args["key"] as JsonPrimitive).content
                            buildJsonObject { put("kind", "navigation") }
                        }
                        "notificationLocation" -> buildJsonObject {
                            put("kind", "notificationLocation"); put("url", post); put("root", "10")
                            put("comment", notificationKey)
                        }
                        "search", "section", "profile" -> buildJsonObject {
                            put("kind", "listing"); put("scanComplete", true); put("truncated", false)
                            put("restrictedUrls", buildJsonArray {})
                            put("posts", buildJsonArray {
                                add(buildJsonObject {
                                    put("url", post)
                                    put("title", if (anonymous) "A title" else "")
                                    put("excerpt", if (anonymous) "Public excerpt" else "")
                                    put("tags", buildJsonArray {})
                                    put("visibility", "UNKNOWN")
                                })
                                if (secondPost) add(buildJsonObject {
                                    put("url", post + "B")
                                    put("title", if (anonymous) "B title" else "")
                                    put("excerpt", "")
                                    put("tags", buildJsonArray {})
                                    put("visibility", "UNKNOWN")
                                })
                            })
                        }
                        "detail" -> {
                            val requested = (args["url"] as JsonPrimitive).content
                            detailCalls += requested
                            if (rotateAfterDetail) account = HeyboxSite.ORIGIN + "/app/user/profile/other"
                            if ((failSecond || secondFailure != null) && requested == post + "B")
                                buildJsonObject { put("error", secondFailure ?: "TARGET_MISMATCH") }
                            else buildJsonObject {
                                put("kind", "detail"); put("url", requested); put("authorUrl", postAuthor)
                                put("authorName", "Observed author")
                                put("title", if (requested == post) "A title" else "B title")
                                put("body", "Public body"); put("bodyPartial", false)
                                put("commentsLoaded", true); put("comments", buildJsonArray {
                                    val focus = (args["commentId"] as? JsonPrimitive)?.content
                                    if (focus != null && notificationKeys != null) {
                                        add(buildJsonObject {
                                            put("id", "10"); put("rootId", "10"); put("text", "root")
                                            put("authorUrl", HeyboxSite.ORIGIN + "/app/user/profile/rootAuthor")
                                        })
                                        add(buildJsonObject {
                                            put("id", focus); put("rootId", "10"); put("parentId", "10")
                                            put("text", "message $focus")
                                            put("authorUrl", HeyboxSite.ORIGIN + "/app/user/profile/other")
                                            put("mentionedAccounts", buildJsonArray { add(JsonPrimitive("owner")) })
                                        })
                                    }
                                })
                                put("images", buildJsonArray {
                                    add(JsonPrimitive("https://imgheybox1.max-c.com/bbs/example.png"))
                                })
                            }
                        }
                        else -> error("Unexpected operation")
                    }
                    return PlatformWebResult.Data(result.toString())
                }
                override suspend fun showLogin(url: String): PlatformWebResult {
                    check(!anonymous && !closed)
                    loginCount++
                    account = profile
                    return PlatformWebResult.Ready
                }
                override suspend fun close() {
                    check(!closed)
                    closed = true
                    if (!anonymous) activeSigned--
                }
            }
        }
    }

    private suspend fun execute(handle: HeyboxPlatformHandle, name: String, args: String, ctx: ToolExecutionContext = context,
        callId: String = name): Pair<ModelToolCall, com.elymbot.core.contract.ToolExecutionResult> {
        val call = ModelToolCall(callId, name, args)
        val source = handle.toolSources.single { it.definition.id == name }
        return call to source.execute(call, ctx) {}
    }

    @Test fun scheduledReadingUsesVerifiedAccountAndExcludesPreviouslyReadPosts() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            val request = ScheduledPlatformReadRequest(installation, "owner", ScheduledReadingSource.Search("games"),
                emptySet(), 1)
            val result = handle.readScheduledPosts(request)
            assertTrue(result.available)
            assertEquals(listOf("Post1"), result.posts.map { it.id })
            val calls = host.detailCalls.size
            assertTrue(handle.readScheduledPosts(request.copy(excludedPostIds = setOf("Post1"))).posts.isEmpty())
            val longHistory = (1..5000).map { "Old$it" }.toSet() + "Post1"
            val exhausted = handle.readScheduledPosts(request.copy(excludedPostIds = longHistory))
            assertTrue(exhausted.available)
            assertTrue(exhausted.posts.isEmpty())
            assertFalse(handle.readScheduledPosts(request.copy(accountId = "other")).available)
            assertEquals(calls, host.detailCalls.size)
            assertEquals(listOf("Games"), handle.scheduledReadingSections("owner").names)
            assertTrue(handle.scheduledReadingSections("other").names.isEmpty())
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.UNSUPPORTED_MENTION, false),
                handle.mentionScheduledPost(com.elymbot.core.contract.ScheduledPlatformMentionRequest(
                    installation, "owner", "Post1", post, "other", "operation")))
        } finally {
            handle.close()
        }
    }

    @Test fun scheduledReadFailureReportsOnlyVerifiedCountAndStopsWithoutDeliveringPosts() = runBlocking {
        for (failure in listOf("TARGET_MISMATCH", "CHALLENGE", "RATE_LIMITED", "PRIVATE")) {
            val host = Host().apply { secondPost = true; secondFailure = failure }
            val handle = HeyboxPlatformHandle(installation, Images())
            try {
                handle.start(host, sink)
                val request = ScheduledPlatformReadRequest(installation, "owner", ScheduledReadingSource.Search("games"),
                    emptySet(), 2)
                val result = handle.readScheduledPosts(request)
                assertEquals(com.elymbot.core.contract.ScheduledPlatformReadStatus.FAILED, result.status)
                assertFalse(result.available)
                assertTrue(result.posts.isEmpty())
                assertEquals(1, result.verifiedReadCount)
                assertEquals(listOf(post, post + "B"), host.detailCalls)
            } finally {
                handle.close()
            }
        }
    }

    @Test fun scheduledReadDoesNotCountDetailsIfAccountRecheckFails() = runBlocking {
        val host = Host().apply { rotateAfterDetail = true }
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            val result = handle.readScheduledPosts(ScheduledPlatformReadRequest(
                installation, "owner", ScheduledReadingSource.Search("games"), emptySet(), 1,
            ))
            assertFalse(result.available)
            assertTrue(result.posts.isEmpty())
            assertEquals(0, result.verifiedReadCount)
        } finally {
            handle.close()
        }
    }

    @Test fun uncertainDispatchCannotBeRetriedByTheHandle() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        val target = MessageRoute("heybox", "Post1", "owner", installationIdentity = installation,
            scene = PlatformMessageScene.COMMENT, contentId = "Post1")
        fun request(text: String) = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text(text)))
            .withCommunityContext(CommunityMessageContext("owner", "Public body"))
            .withCommunityDispatchAuthorization(permitDispatch())
        try {
            handle.start(host, sink)
            assertEquals(PlatformDeliveryResult.Delivered("55"), handle.send(request("first")))
            host.confirmDelivery = false
            assertTrue(handle.send(request("second")) is PlatformDeliveryResult.Unknown)
            val submissions = host.communityOps.count { it == "submit" }
            assertEquals(2, submissions)
            assertTrue(handle.send(request("second")) is PlatformDeliveryResult.Unknown)
            assertEquals(submissions, host.communityOps.count { it == "submit" })
        } finally {
            handle.close()
        }
    }

    @Test fun revokedDispatchDoesNotClickOrClaim() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        val target = MessageRoute("heybox", "Post1", "owner", installationIdentity = installation,
            scene = PlatformMessageScene.COMMENT, contentId = "Post1")
        val base = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("fixture")))
            .withCommunityContext(CommunityMessageContext("owner", "Public body"))
        try {
            handle.start(host, sink)
            val denied = base.withCommunityDispatchAuthorization(CommunityDispatchAuthorization { CommunityDispatchResult.Rejected })
            assertTrue(handle.send(denied) is PlatformDeliveryResult.Failed)
            assertFalse("submit" in host.communityOps)
            val permitted = base.withCommunityDispatchAuthorization(permitDispatch())
            assertEquals(PlatformDeliveryResult.Delivered("55"), handle.send(permitted))
            assertEquals(1, host.communityOps.count { it == "submit" })
        } finally {
            handle.close()
        }
    }

    @Test fun busyDispatchReleasesReaderBeforeWaitingAndSubmitsOnlyOnce() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        val target = MessageRoute("heybox", "Post1", "owner", installationIdentity = installation,
            scene = PlatformMessageScene.COMMENT, contentId = "Post1")
        var authorizations = 0
        var waited = false
        val request = PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("fixture")))
            .withCommunityContext(CommunityMessageContext("owner", "Public body"))
            .withCommunityDispatchAuthorization(CommunityDispatchAuthorization { action ->
                authorizations++
                if (authorizations == 1) CommunityDispatchResult.Busy {
                    assertEquals(0, host.activeSigned)
                    assertFalse("submit" in host.communityOps)
                    waited = true
                } else if (action()) CommunityDispatchResult.Submitted else CommunityDispatchResult.Rejected
            })
        try {
            handle.start(host, sink)
            assertEquals(PlatformDeliveryResult.Delivered("55"), handle.send(request))
            assertTrue(waited)
            assertEquals(2, authorizations)
            assertEquals(2, host.communityOps.count { it == "prepare" })
            assertEquals(1, host.communityOps.count { it == "submit" })
        } finally {
            handle.close()
        }
    }

    @Test fun commentToolWithoutHostActionDoesNotOpenTheSite() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            val sessions = host.signedSessions + host.guestSessions
            val result = execute(handle, HeyboxTools.COMMENT, "{}").second
            assertEquals(ToolResultStatus.REJECTED, result.status)
            assertTrue(result.content.contains("not_authorized"))
            assertEquals(sessions, host.signedSessions + host.guestSessions)
            assertTrue(host.communityOps.isEmpty())
        } finally {
            handle.close()
        }
    }

    @Test fun directoryPublishesOnlyAfterAccountRecheckAndClearsOnStop() = runBlocking {
        val host = Host().apply { postAuthor = HeyboxSite.ORIGIN + "/app/user/profile/other" }
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            execute(handle, HeyboxTools.SEARCH, """{"theme":"games"}""")
            execute(handle, HeyboxTools.READ, """{"urls":["$post"]}""")
            assertEquals(listOf("other"), handle.observedDirectory().map { it.id })
            assertEquals("Observed author", handle.observedDirectory().single().title)
            handle.stop()
            assertTrue(handle.observedDirectory().isEmpty())
        } finally {
            handle.close()
        }
        val changed = Host().apply {
            postAuthor = HeyboxSite.ORIGIN + "/app/user/profile/other"
            rotateAfterDetail = true
        }
        val second = HeyboxPlatformHandle(installation, Images())
        try {
            second.start(changed, sink)
            execute(second, HeyboxTools.SEARCH, """{"theme":"games"}""")
            execute(second, HeyboxTools.READ, """{"urls":["$post"]}""")
            assertTrue(second.observedDirectory().isEmpty())
        } finally {
            second.close()
        }
    }

    @Test fun mixedNotificationsContinuePastDenialsAndRetryOnlyPersistenceFailures() = runBlocking {
        val host = Host().apply { notificationKeys = listOf("11", "12", "13") }
        val handle = HeyboxPlatformHandle(installation, Images())
        val received = mutableListOf<PlatformInboundEnvelope>()
        var time = 0L
        val poller = HeyboxCommunityPoller(handle, installation, { true }, PlatformInboundSink { envelope ->
            received += envelope
            when (envelope.message.messageId) {
                "11" -> PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE)
                "12" -> if (received.count { it.message.messageId == "12" } == 1)
                    PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE) else PlatformInboundResult.Accepted
                else -> PlatformInboundResult.Accepted
            }
        }, now = { time })
        try {
            handle.start(host, sink)
            poller.poll("owner")
            assertEquals(listOf("11", "12", "13"), received.map { it.message.messageId })
            assertEquals(listOf("10"), received.last().communityHistory.map { it.messageId })
            assertEquals("rootAuthor", received.last().communityHistory.single().origin.actorId)
            poller.poll("owner")
            assertEquals(3, received.size)
            time = 300_001
            poller.poll("owner")
            assertEquals(listOf("11", "12", "13", "12"), received.map { it.message.messageId })
        } finally {
            handle.close()
        }
    }

    @Test fun loginIsForegroundOnlyAndStopPreservesTheSession() = runBlocking {
        val host = Host().apply { account = null }
        val images = Images()
        val handle = HeyboxPlatformHandle(installation, images)
        try {
            handle.start(host, sink)
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(0, host.loginCount)
            handle.refreshLogin()
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)
            assertEquals(1, host.loginCount)
            assertEquals(1, images.resumes)
            handle.stop()
            assertEquals(0, host.clearCount)
            handle.start(host, sink)
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)
            host.account = HeyboxSite.ORIGIN + "/app/user/profile/other"
            handle.reconnect()
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(1, host.loginCount)
            handle.logout()
            assertEquals(1, host.clearCount)
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
        } finally {
            handle.close()
        }
        assertTrue(images.closed)
    }

    @Test fun onlyIssuedCandidatesInTheSameScopeCanReadAndProjectImages() = runBlocking {
        val host = Host()
        val images = Images()
        val handle = HeyboxPlatformHandle(installation, images)
        try {
            handle.start(host, sink)
            val args = """{"urls":["$post"],"images":true,"comments":true}"""
            assertEquals(ToolResultStatus.REJECTED, execute(handle, HeyboxTools.READ, args).second.status)
            val search = execute(handle, HeyboxTools.SEARCH, """{"theme":"games"}""").second
            assertEquals(ToolResultStatus.SUCCESS, search.status)
            assertTrue(search.content.contains("A title"))
            assertEquals(1, host.guestSessions)
            val other = context.copy(sessionId = "other")
            assertEquals(ToolResultStatus.REJECTED, execute(handle, HeyboxTools.READ, args, other).second.status)
            val (call, result) = execute(handle, HeyboxTools.READ, args)
            assertEquals(ToolResultStatus.SUCCESS, result.status)
            assertTrue(result.content.contains("Public body"))
            // This fixture's post author is the logged-in account and must not be selectable.
            assertTrue(handle.observedDirectory().isEmpty())
            assertFalse(result.content.contains("imgheybox"))
            assertEquals(1, images.requests)
            val source = handle.toolSources.single { it.definition.id == HeyboxTools.READ } as ToolResultImageSource
            assertTrue(source.hasToolImages(call, context))
            assertFalse(source.hasToolImages(call, other))
            assertEquals(1, source.readToolImages(call, context).size)
            assertTrue(source.readToolImages(call.copy(callId = "other"), context).isEmpty())
            assertTrue(source.readToolImages(call.copy(argumentsJson = "{}"), context).isEmpty())
            assertTrue(source.readToolImages(call, other).isEmpty())
            handle.stop()
            assertTrue(handle.observedDirectory().isEmpty())
            assertFalse(source.hasToolImages(call, context))
            assertTrue(source.readToolImages(call, context).isEmpty())
        } finally {
            handle.close()
        }
    }

    @Test fun accountChangeDuringReadPreventsResultAndImageProjection() = runBlocking {
        val host = Host()
        val images = Images()
        val handle = HeyboxPlatformHandle(installation, images)
        try {
            handle.start(host, sink)
            execute(handle, HeyboxTools.SEARCH, """{"theme":"games"}""")
            host.rotateAfterDetail = true
            val (call, result) = execute(handle, HeyboxTools.READ, """{"urls":["$post"],"images":true}""")
            assertFalse(result.status == ToolResultStatus.SUCCESS)
            assertFalse(result.content.contains("Public body"))
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            val source = handle.toolSources.single { it.definition.id == HeyboxTools.READ } as ToolResultImageSource
            assertTrue(source.readToolImages(call, context).isEmpty())
        } finally {
            handle.close()
        }
    }

    @Test fun failedTargetReturnsVerifiedPrefixWithoutImagesOrRetryingPosts() = runBlocking {
        val host = Host().apply { secondPost = true; failSecond = true }
        val images = Images()
        val handle = HeyboxPlatformHandle(installation, images)
        try {
            handle.start(host, sink)
            execute(handle, HeyboxTools.SEARCH, """{"theme":"games"}""")
            val second = post + "B"
            val args = """{"urls":["$post","$second"],"images":true}"""
            val first = execute(handle, HeyboxTools.READ, args).second
            assertEquals(ToolResultStatus.SUCCESS, first.status)
            assertTrue(first.content.contains("target_mismatch"))
            assertTrue(first.content.contains("\"status\":\"partial\""))
            assertTrue(first.content.contains("\"read\":1"))
            assertTrue(first.content.contains("\"totalRead\":1"))
            assertTrue(first.content.contains("Public body"))
            assertTrue(first.content.contains("\"preparedImageCount\":0"))
            val listedAgain = execute(handle, HeyboxTools.SEARCH, """{"theme":"games"}""").second
            assertTrue(listedAgain.content.contains("\"candidates\":[]"))
            val repeated = execute(handle, HeyboxTools.READ, args).second
            assertEquals(ToolResultStatus.SUCCESS, repeated.status)
            assertTrue(repeated.content.contains("already_attempted"))
            assertTrue(repeated.content.contains("\"read\":0"))
            assertTrue(repeated.content.contains("\"totalRead\":1"))
            assertTrue(repeated.content.contains("\"imageStatus\":\"not_read_again\""))
            assertFalse(repeated.content.contains("no_visible_image"))
            assertEquals(0, images.requests)
            assertEquals(listOf(post, second), host.detailCalls)
        } finally {
            handle.close()
        }
    }

    @Test fun declarationsRequireAccountAndInvalidWritesNeverOpenTheSite() = runBlocking {
        val host = Host().apply { account = null }
        val images = Images()
        val handle = HeyboxPlatformHandle(installation, images)
        try {
            assertEquals(setOf(HeyboxTools.SECTIONS, HeyboxTools.SEARCH, HeyboxTools.LIST, HeyboxTools.READ, HeyboxTools.COMMENT),
                handle.toolDeclarations.map { it.toolId }.toSet())
            assertEquals(5, handle.toolDeclarations.size)
            assertTrue(handle.toolDeclarations.filterNot { it.toolId == HeyboxTools.COMMENT }
                .all { it.access == PluginToolAccess.PUBLIC_READ && it.requiresAccount })
            assertEquals(PluginToolAccess.PLATFORM_ACTION, handle.toolDeclarations.single { it.toolId == HeyboxTools.COMMENT }.access)
            assertTrue(handle.toolSources.all {
                it.definition.scopes == setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION)
            })
            handle.start(host, sink)
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            val sessionsBefore = host.signedSessions + host.guestSessions
            val calls = listOf(
                HeyboxTools.SECTIONS to "{}",
                HeyboxTools.SEARCH to """{"theme":"games"}""",
                HeyboxTools.LIST to """{"author":"owner"}""",
                HeyboxTools.READ to """{"urls":["$post"]}""",
            )
            for ((name, args) in calls) {
                val result = execute(handle, name, args).second
                assertEquals(ToolResultStatus.REJECTED, result.status)
                assertTrue(result.content.contains("login_required"))
            }
            val delivery = handle.send(PlatformOutboundMessage(
                MessageRoute("heybox", "post", scene = PlatformMessageScene.COMMENT),
                listOf(AgentMessageSegment.Text("test")),
            ))
            assertEquals(PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false), delivery)
            assertEquals(sessionsBefore, host.signedSessions + host.guestSessions)
            assertEquals(0, host.loginCount)
            assertEquals(0, images.requests)
            assertTrue(host.detailCalls.isEmpty())
        } finally {
            handle.close()
        }
    }

    @Test fun webViewAndNetworkRestrictionsHaveDifferentRuntimeStates() = runBlocking {
        val host = Host()
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            host.restriction = com.elymbot.core.contract.PlatformWebRestriction.UNAVAILABLE
            handle.start(host, sink)
            assertEquals(com.elymbot.core.contract.PlatformRuntimeFailureReason.STARTUP, handle.state.value.failure?.reason)
            assertEquals(false, handle.state.value.failure?.retryable)
            host.restriction = com.elymbot.core.contract.PlatformWebRestriction.FAILED
            handle.reconnect()
            assertEquals(com.elymbot.core.contract.PlatformRuntimeFailureReason.CONNECTION, handle.state.value.failure?.reason)
            assertEquals(true, handle.state.value.failure?.retryable)
            host.restriction = com.elymbot.core.contract.PlatformWebRestriction.RATE_LIMITED
            handle.reconnect()
            assertEquals(false, handle.state.value.failure?.retryable)
            host.restriction = com.elymbot.core.contract.PlatformWebRestriction.AUTHENTICATION_REQUIRED
            handle.reconnect()
            assertEquals(PlatformRuntimePhase.WAITING_FOR_LOGIN, handle.state.value.phase)
            assertEquals(com.elymbot.core.contract.PlatformRuntimeFailureReason.AUTHENTICATION, handle.state.value.failure?.reason)
            assertEquals(0, host.loginCount)
        } finally {
            handle.close()
        }
    }

    @Test fun accountInitializationIsBoundedAndNeverReopensTheMenu() = runBlocking {
        val host = Host().apply {
            accountResults.addAll(listOf("LOADING", "LOGIN_REQUIRED", "LOADING", "MENU_CLOSED", "MENU_CLOSED", "LOADING"))
            menuResults.add("LOADING")
        }
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            assertEquals(PlatformRuntimePhase.CONNECTED, handle.state.value.phase)
            assertEquals(7, host.accountProbes)
            assertEquals(2, host.menuRequests)
            assertEquals(1, host.menuOpens)
            assertEquals(0, host.loginCount)
        } finally {
            handle.close()
        }
    }

    @Test fun aRestrictedPageStopsTheMenuRequestWithoutRetrying() = runBlocking {
        for (restriction in listOf("CHALLENGE", "RATE_LIMITED")) {
            val host = Host().apply {
                accountResults.add("MENU_CLOSED")
                menuResults.add(restriction)
            }
            val handle = HeyboxPlatformHandle(installation, Images())
            try {
                handle.start(host, sink)
                assertTrue(handle.state.value.phase != PlatformRuntimePhase.CONNECTED)
                assertEquals(1, host.menuRequests)
                assertEquals(0, host.menuOpens)
                assertEquals(1, host.accountProbes)
            } finally {
                handle.close()
            }
        }
    }

    @Test fun persistentLoginAndAmbiguousOrRestrictedAccountsStopWithoutOpeningMenus() = runBlocking {
        val cases = listOf(
            listOf("LOGIN_REQUIRED", "LOGIN_REQUIRED", "LOGIN_REQUIRED") to 3,
            listOf("IDENTITY_UNVERIFIED") to 1,
            listOf("CHALLENGE") to 1,
            listOf("RATE_LIMITED") to 1,
        )
        for ((results, probes) in cases) {
            val host = Host().apply { accountResults.addAll(results) }
            val handle = HeyboxPlatformHandle(installation, Images())
            try {
                handle.start(host, sink)
                assertTrue(handle.state.value.phase != PlatformRuntimePhase.CONNECTED)
                assertEquals(probes, host.accountProbes)
                assertEquals(0, host.menuOpens)
                assertEquals(0, host.loginCount)
            } finally {
                handle.close()
            }
        }
    }

    @Test fun anUnrenderedAccountNavigationStopsAtThePollingLimit() = runBlocking {
        val host = Host().apply { accountResults.addAll(List(12) { "LOADING" }) }
        val handle = HeyboxPlatformHandle(installation, Images())
        try {
            handle.start(host, sink)
            assertEquals(PlatformRuntimePhase.FAILED, handle.state.value.phase)
            assertEquals(PlatformRuntimeFailureReason.PROTOCOL, handle.state.value.failure?.reason)
            assertEquals(12, host.accountProbes)
            assertEquals(0, host.menuOpens)
            assertEquals(0, host.loginCount)
        } finally {
            handle.close()
        }
    }
}
