package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.CommunityDispatchResult
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

/** An uncertain dispatch is never retried by this handle. The host also persists delivery state. */
internal class HeyboxInteractions(private val handle: HeyboxPlatformHandle, private val installation: ToolInstallationIdentity) {
    private val claimed = HeyboxDispatchClaims()

    suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
        fun rejected(reason: PlatformDeliveryFailure = PlatformDeliveryFailure.INVALID_TARGET) =
            PlatformDeliveryResult.Failed(reason, retryable = false)
        val target = request.target
        val account = target.accountId ?: return rejected()
        val postId = target.contentId ?: return rejected()
        val url = HeyboxSite.postForId(postId) ?: return rejected()
        val context = request.communityContext ?: return rejected()
        val text = (request.segments.singleOrNull() as? AgentMessageSegment.Text)?.value
            ?.takeIf { it.isNotBlank() && it.length <= 1000 && !it.contains('@') && !it.contains('＠') }
            ?: return rejected(PlatformDeliveryFailure.UNSUPPORTED_SEGMENT)
        if (target.installationIdentity != installation || target.channelId != "heybox" ||
            target.scene != PlatformMessageScene.COMMENT || target.conversationId != postId
        ) return rejected()
        val root = target.threadId
        val comment = request.reference?.messageId
        if (root == null && (comment != null || target.actorId != null || context.rootCommentId != null)) return rejected()
        if (root != null && (comment == null || context.rootCommentId != root ||
                request.reference?.rootMessageId != root)) return rejected()
        val key = listOf(installation.instanceId, account, postId, root.orEmpty(), comment.orEmpty(), text).joinToString("\u0000")
        var dispatched = false
        return try {
            for (attempt in 0 until 3) {
                val outcome = handle.withAccountReader<Any>(installation, account) { _, page, _ ->
                // The account reader serializes competing sends as well as navigation.
                if (claimed.contains(key))
                    return@withAccountReader PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
                page.openPost(url)
                val post = if (root != null && comment != null) {
                    page.focusedDetail(HeyboxNotificationLocation(url, root, comment))
                } else {
                    page.detail(HeyboxReadTarget(HeyboxCandidate(url, "", "", emptyList(), null,
                        HeyboxVisibility.UNKNOWN), null), comments = false, images = false)
                }
                if (post.authorUrl.substringAfterLast('/') != context.postAuthorId || post.body != context.postBody)
                    return@withAccountReader rejected()
                val row = comment?.let { id -> post.comments.singleOrNull { it.id == id && it.rootId == root } }
                val author = row?.authorUrl?.substringAfterLast('/')
                if (comment != null && (row == null || author == null || (target.actorId != null && author != target.actorId)))
                    return@withAccountReader rejected()
                suspend fun stage(op: String): String {
                    val result = page.interaction(op, url, account, root, comment, author, row?.text, text)
                    return (result["stage"] as? JsonPrimitive)?.content.orEmpty()
                }
                if (comment != null) {
                    if (stage("openReply") != "opened") return@withAccountReader rejected()
                    var bound = false
                    for (attempt in 0 until 8) {
                        delay(250)
                        val result = runCatching { stage("bindReply") }.getOrNull()
                        if (result == "bound") { bound = true; break }
                        if (result == "reset") {
                            delay(250)
                            if (stage("reopen") != "reopened") return@withAccountReader rejected()
                        }
                    }
                    if (!bound) return@withAccountReader rejected(PlatformDeliveryFailure.UNSUPPORTED_REPLY)
                }
                if (stage("prepare") != "prepared") return@withAccountReader rejected()
                val dispatch = request.dispatchCommunityAction {
                    if (!claimed.claim(key)) return@dispatchCommunityAction false
                    // Claim before invoking the only operation that may click Send.
                    dispatched = true
                    stage("submit") == "dispatched"
                }
                when (dispatch) {
                    CommunityDispatchResult.Submitted -> Unit
                    CommunityDispatchResult.Rejected -> return@withAccountReader if (dispatched)
                        PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID) else rejected()
                    is CommunityDispatchResult.Busy -> return@withAccountReader dispatch
                }
                repeat(8) {
                    delay(500)
                    val result = page.interaction("audit", url, account, root, comment, author, row?.text, text)
                    if ((result["stage"] as? JsonPrimitive)?.content == "confirmed") {
                        val id = (result["id"] as? JsonPrimitive)?.content
                        if (id != null) return@withAccountReader PlatformDeliveryResult.Delivered(id)
                    }
                }
                PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.RESPONSE_INVALID)
                }
                when (outcome) {
                    is PlatformDeliveryResult -> return outcome
                    is CommunityDispatchResult.Busy -> {
                        // The reader and WebView have been closed before waiting. A busy
                        // authorization never ran the callback, so no submission occurred.
                        if (dispatched) return PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
                        if (attempt == 2 || withTimeoutOrNull(5_000) { outcome.awaitAvailability(); true } != true) {
                            return PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = true)
                        }
                    }
                    else -> return rejected()
                }
            }
            rejected()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (dispatched) PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST) else rejected()
        }
    }
}
