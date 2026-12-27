package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundSegmentEntity
import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.AgentSupplementalContext
import com.elymbot.core.contract.AuthorizedHistoryImageReader
import com.elymbot.core.contract.AuthorizedPublicHistoryImageReader
import com.elymbot.core.contract.HistoryImageReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRole
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The host resolves this token against authorized records. It never contains a path. */
internal fun historyImageLocator(inboxId: String, segmentIndex: Int): String =
    MessageDigest.getInstance("SHA-256")
        .digest("elymbot-history-image-v1\u0000$inboxId\u0000$segmentIndex".toByteArray(Charsets.UTF_8))
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal class AppAuthorizedHistoryReader(
    private val history: HistoryReader,
    private val readImage: suspend (HistoryImageReadRequest) -> ModelContentPart.Image?,
) : AuthorizedPublicHistoryImageReader, HistoryReader by history {
    override suspend fun readAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image? =
        readImage(request)

    override suspend fun readPublicAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image? =
        if (request.visibilityScopeId.isNullOrBlank()) null else readImage(request)
}

/** Reauthorize frozen supplemental messages without requesting new descriptions. */
internal fun matchFrozenHistoryContext(
    label: String,
    rows: List<PlatformInboundInboxEntity>,
    contexts: List<AgentSupplementalContext>,
    savedIds: List<String>,
): List<String>? {
    if (contexts.isEmpty()) return emptyList<String>().takeIf { savedIds.isEmpty() }
    if (contexts.size != 1 || contexts.single().sourceLabel != label) return null
    val messages = contexts.single().messages
    if (savedIds.isNotEmpty() && (savedIds.size != messages.size || savedIds.distinct().size != savedIds.size)) return null
    val matched = mutableListOf<String>()
    var previousIndex = -1
    for ((index, message) in messages.withIndex()) {
        val candidates = rows.withIndex().filter { (_, row) ->
            row.actorId == message.authorId && row.receivedAtEpochMillis == message.createdAtEpochMillis &&
                if (savedIds.isEmpty()) row.text == message.text else row.id == savedIds[index]
        }
        val candidate = candidates.singleOrNull() ?: return null
        if (candidate.index <= previousIndex) return null
        previousIndex = candidate.index
        matched += candidate.value.id
    }
    return matched
}

/** Projects each attachment in place. Failed descriptions retain the host-issued locator. */
internal suspend fun projectHistorySegments(
    segments: List<PlatformInboundSegmentEntity>,
    modelInbox: PlatformInboundInboxEntity? = null,
    modelMessage: AgentMessage? = null,
    describe: suspend (PlatformInboundSegmentEntity) -> String?,
): String = buildString {
    for (segment in segments.sortedBy { it.segmentIndex }) {
        when (segment.kind) {
            "TEXT" -> append(segment.textValue.orEmpty())
            "STRUCTURED" -> segment.textValue?.let {
                val decoded = AgentMessageJson.decodeSegment(Json.parseToJsonElement(it).jsonObject)
                val projected = if (modelMessage == null) decoded else {
                    projectQqOfficialSelfMentionForModel(
                        modelInbox,
                        modelMessage.copy(segments = listOf(decoded)),
                    ).segments.single()
                }
                append(AgentMessageJson.describe(projected))
            }
            "IMAGE" -> {
                if (segment.privatePath == null || segment.mediaType?.startsWith("image/", ignoreCase = true) != true) {
                    append("[Image unavailable]")
                    continue
                }
                val locator = historyImageLocator(segment.inboxId, segment.segmentIndex)
                val description = describe(segment)?.trim()?.take(2000)?.takeIf(String::isNotEmpty)
                append("[Image locator=").append(locator)
                if (description != null) append("; description: ").append(description)
                append(']')
            }
        }
    }
}

internal suspend fun describeHistoryImage(
    gateway: ModelGateway,
    model: ModelReference?,
    image: ModelContentPart.Image?,
): String? {
    if (model == null || image == null) return null
    return try {
        val response = gateway.complete(
            ModelRequest(
                model = model,
                messages = listOf(
                    ModelMessage(ModelRole.SYSTEM, listOf(ModelContentPart.Text("Describe the attached image objectively and concisely."))),
                    ModelMessage(ModelRole.USER, listOf(ModelContentPart.Image(image.bytes, image.mediaType))),
                ),
                maxOutputTokens = 512,
            ),
        )
        response.text.trim().take(2000).takeIf {
            response.finishReason == ModelFinishReason.STOP && response.toolCalls.isEmpty() && it.isNotEmpty()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
