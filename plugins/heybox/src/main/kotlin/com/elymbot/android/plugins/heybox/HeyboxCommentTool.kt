package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.CommunityMessageContext
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A host-authorized new comment on one verified public post. */
internal class HeyboxCommentTool(
    private val installation: ToolInstallationIdentity,
    private val handle: () -> HeyboxPlatformHandle,
) : ToolSource {
    override val definition = ToolDefinition(
        HeyboxTools.COMMENT, HeyboxTools.COMMENT,
        "在明确授权的小黑盒帖子下开启一级评论。target 的 conversationId 与 contentId 均为帖子 ID。",
        """{"type":"object","properties":{"target":{"type":"object","properties":{"channelId":{"type":"string"},"accountId":{"type":"string"},"conversationId":{"type":"string"},"scene":{"type":"string","enum":["COMMENT"]},"contentId":{"type":"string"},"threadId":{"type":"string"}},"required":["channelId","accountId","conversationId","scene","contentId"],"additionalProperties":false},"text":{"type":"string","minLength":1,"maxLength":1000}},"required":["target","text"],"additionalProperties":false}""",
        setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        fun failure(status: String) = ToolExecutionResult(call.callId, ToolResultStatus.REJECTED,
            buildJsonObject { put("status", status) }.toString())
        val approved = context.authorizedPlatformAction ?: return failure("not_authorized")
        val target = approved.target
        val account = target.accountId ?: return failure("invalid_target")
        val id = target.contentId ?: return failure("invalid_target")
        val url = HeyboxSite.postForId(id) ?: return failure("invalid_target")
        if (call.name != HeyboxTools.COMMENT || context.installationIdentity != installation ||
            target.installationIdentity != installation || target.channelId != "heybox" ||
            target.scene != PlatformMessageScene.COMMENT || target.conversationId != id ||
            (target.threadId != null && !target.threadId!!.matches(Regex("[1-9][0-9]{0,19}"))) ||
            target.actorId != null || approved.text.length > 1000
        ) return failure("invalid_target")
        return try {
            val platform = handle()
            val post = platform.withReader(context) { reader, page, current ->
                if (current.substringAfterLast('/') != account) throw HeyboxReadFailure(HeyboxReadError.IDENTITY_UNVERIFIED)
                val candidate = HeyboxReadTarget(HeyboxCandidate(url, "", "", emptyList(), null, HeyboxVisibility.UNKNOWN), null)
                val signed = target.threadId?.let { root ->
                    page.openPost(url)
                    page.focusedDetail(HeyboxNotificationLocation(url, root, root))
                } ?: page.detail(candidate, comments = false, images = false)
                val guest = reader.session(anonymous = true) { detail(candidate, comments = false, images = false) }
                if (signed.authorUrl != guest.authorUrl || signed.body != guest.body || signed.bodyPartial || guest.bodyPartial)
                    throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
                if (target.threadId != null && (signed.authorUrl.substringAfterLast('/') != account ||
                        signed.comments.none { it.id == target.threadId && it.rootId == target.threadId }))
                    throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
                signed
            }
            val community = CommunityMessageContext(post.authorUrl.substringAfterLast('/'), post.body, target.threadId)
            val reference = target.threadId?.let { MessageReference(target, it, it) }
            val delivery = platform.send(PlatformOutboundMessage(target,
                listOf(AgentMessageSegment.Text(approved.text)), reference).withCommunityContext(community)
                .withCommunityDispatch(context))
            val status = when (delivery) {
                is PlatformDeliveryResult.Delivered -> "delivered"
                is PlatformDeliveryResult.Failed -> delivery.reason.name.lowercase()
                is PlatformDeliveryResult.Unknown -> "outcome_unknown_verify_before_retry"
            }
            ToolExecutionResult(call.callId,
                if (delivery is PlatformDeliveryResult.Delivered) ToolResultStatus.SUCCESS else ToolResultStatus.FAILED,
                buildJsonObject { put("status", status) }.toString()).withCommunityDelivery(delivery, community)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure("unavailable")
        }
    }
}
