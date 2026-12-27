package com.elymbot.android.session

import androidx.room.withTransaction
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.data.ReplyDeliveryEntity
import com.elymbot.android.data.ReplyDeliveryStatus
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.data.ReplySubmissionEntity
import com.elymbot.android.data.MESSAGE_CATEGORY_PROJECTED_REPLY
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.ReplyFailureCode
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MediaReplyMessage
import com.elymbot.core.contract.MediaReplySubmission
import com.elymbot.core.contract.MediaReplySubmitter
import com.elymbot.core.contract.ReplyMediaKind
import com.elymbot.core.contract.ReplyMediaOption
import com.elymbot.core.contract.ReplyMediaSegment
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

data class ReplyDeliveryTarget(
    val targetKey: String,
    val kind: ReplyDeliveryTargetKind,
    val route: MessageRoute? = null,
    val installationIdentity: ToolInstallationIdentity? = null,
    val reference: MessageReference? = null,
    val mentionAccountId: String? = null,
)

data class ReplyTargetSnapshot(
    val targets: List<ReplyDeliveryTarget>,
    val historyVisibilityTargetKey: String,
)

fun interface ReplyTargetSnapshotProvider {
    suspend fun snapshot(context: ReplySubmissionContext): ReplyTargetSnapshot
}

internal const val APP_TRANSCRIPT_TARGET_KEY = "app:transcript"

internal class ReplyTargetAuthorizationException : Exception()

internal data class ResolvedReplyMedia(
    val resource: MediaResourceReference,
    val attachment: SessionHistoryAttachment,
    val kind: ReplyMediaKind,
)

internal class RoomReplySubmitter(
    private val database: ElymBotDatabase,
    private val targetSnapshotProvider: ReplyTargetSnapshotProvider = ReplyTargetSnapshotProvider {
        ReplyTargetSnapshot(
            targets = listOf(
                ReplyDeliveryTarget(
                    targetKey = APP_TRANSCRIPT_TARGET_KEY,
                    kind = ReplyDeliveryTargetKind.APP_TRANSCRIPT,
                ),
            ),
            historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
        )
    },
    private val now: () -> Long = System::currentTimeMillis,
    private val availableMedia: suspend (AgentExecutionKey) -> List<ReplyMediaOption> = { emptyList() },
    private val resolveForSubmission: suspend (ReplySubmissionContext, String) -> ResolvedReplyMedia? = { _, _ -> null },
    private val retainMediaLease: (String) -> AutoCloseable? = { null },
) : MediaReplySubmitter, AskUserReplyDeliveryLookup {
    override suspend fun availableMedia(key: AgentExecutionKey): List<ReplyMediaOption> =
        offeredMedia(key) ?: emptyList()

    private suspend fun offeredMedia(key: AgentExecutionKey): List<ReplyMediaOption>? {
        val options = availableMedia.invoke(key)
        if (options.any { it.token.isBlank() } || options.map { it.token }.distinct().size != options.size) return null
        return options
    }
    override suspend fun isReplyDelivered(
        executionKey: AgentExecutionKey,
        submissionMessageId: String,
    ): Boolean = database.withTransaction {
        val submission = database.replySubmissionDao().get(submissionMessageId) ?: return@withTransaction false
        if (submission.sessionId != executionKey.sessionId ||
            submission.executionId != executionKey.executionId ||
            submission.attemptId != executionKey.attemptId ||
            submission.turnSequence != executionKey.turnSequence
        ) {
            return@withTransaction false
        }
        val turn = database.turnDao().get(submission.sessionId, submission.turnSequence)
            ?: return@withTransaction false
        if (turn.executionId != executionKey.executionId || turn.attemptId != executionKey.attemptId ||
            turn.status != RUNNING ||
            database.retiredReplyDao().isRetired(submission.sessionId, submission.executionId, submission.attemptId)
        ) {
            return@withTransaction false
        }
        val message = database.messageDao().get(submissionMessageId) ?: return@withTransaction false
        if (message.sessionId != executionKey.sessionId ||
            message.turnSequence != executionKey.turnSequence ||
            message.role != MESSAGE_ROLE_ASSISTANT ||
            message.category != MESSAGE_CATEGORY_PROJECTED_REPLY
        ) {
            return@withTransaction false
        }
        val gate = database.replyDeliveryDao().forMessage(submissionMessageId)
            .singleOrNull { it.historyVisibilityGate } ?: return@withTransaction false
        if (gate.targetKey != submission.historyVisibilityTargetKey ||
            gate.status != ReplyDeliveryStatus.DELIVERED.name
        ) return@withTransaction false
        val route = database.platformRouteDao().getTurnRoute(executionKey.sessionId, executionKey.turnSequence)
        if (route != null) {
            return@withTransaction gate.targetKind == ReplyDeliveryTargetKind.PLATFORM.name &&
                gate.pluginId == route.pluginId && gate.installationInstanceId == route.installationInstanceId &&
                gate.channelId == route.targetChannelId && gate.conversationId == route.targetConversationId &&
                gate.accountId == route.targetAccountId && gate.actorId.orEmpty() == route.targetActorId
        }
        true
    }

    override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult =
        enqueue(MediaReplySubmission(submission.context, submission.messages.map {
            MediaReplyMessage(listOf(ReplyMediaSegment.Text(it.text)), it.suggestedDelayMillis)
        }))

    override suspend fun submitMedia(submission: MediaReplySubmission): ReplySubmissionResult {
        if (submission.messages.none { message -> message.segments.any { it is ReplyMediaSegment.Existing } }) {
            return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
        }
        return enqueue(submission)
    }

    private suspend fun enqueue(submission: MediaReplySubmission): ReplySubmissionResult {
        if (!submission.isValid()) return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)

        val leases = mutableListOf<AutoCloseable>()
        return try {
            // The provider may acquire the platform handle lock. Resolve it before opening
            // the Room transaction, as platform delivery also writes to Room.
            val context = submission.context
            val alreadyStored = database.replySubmissionDao().forCall(
                context.sessionId, context.executionId, context.attemptId, context.turnSequence,
                context.toolStepOrdinal, context.toolCallOrdinal,
            ).isNotEmpty()
            if (!alreadyStored) {
                if (database.conversationDao().get(context.sessionId) == null) {
                    return ReplySubmissionResult.Rejected(ReplyRejectionCode.SESSION_NOT_AVAILABLE)
                }
                val turn = database.turnDao().get(context.sessionId, context.turnSequence)
                    ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                if (turn.executionId != context.executionId || turn.attemptId != context.attemptId ||
                    turn.status != RUNNING ||
                    database.retiredReplyDao().isRetired(context.sessionId, context.executionId, context.attemptId)
                ) {
                    return ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                }
            }
            val targets = if (alreadyStored) null else targetSnapshotProvider.snapshot(context)
            val tokens = submission.messages.flatMap { it.segments }
                .filterIsInstance<ReplyMediaSegment.Existing>().map { it.token }
            if (!alreadyStored && tokens.isNotEmpty() && targets?.targets?.size != 1) {
                return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
            }
            // Resolve only host-issued tokens, before opening Room. Replays use the stored
            // payload and never require the original file to remain available.
            val resolved = if (alreadyStored || tokens.isEmpty()) emptyMap() else {
                val key = AgentExecutionKey(context.sessionId, context.executionId, context.attemptId, context.turnSequence)
                val options = offeredMedia(key)?.associateBy { it.token }
                    ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                val media = mutableMapOf<String, ResolvedReplyMedia>()
                for (token in tokens) {
                    val option = options[token] ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    val item = resolveForSubmission(context, token)
                        ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    if (item.kind != option.kind || item.resource.resourceId.isBlank() ||
                        item.attachment.privatePath.isBlank() || item.attachment.byteSize <= 0 ||
                        item.resource.sizeBytes?.let { it <= 0 || it != item.attachment.byteSize } == true
                    ) return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    val lease = retainMediaLease(item.attachment.privatePath)
                        ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    leases += lease
                    media[token] = item
                }
                media
            }
            database.withTransaction {
                val session = database.conversationDao().get(context.sessionId)
                    ?: return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.SESSION_NOT_AVAILABLE)
                val turn = database.turnDao().get(context.sessionId, context.turnSequence)
                    ?: return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                if (turn.executionId != context.executionId || turn.attemptId != context.attemptId) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                }
                if (database.retiredReplyDao().isRetired(context.sessionId, context.executionId, context.attemptId)) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                }

                val existing = database.replySubmissionDao().forCall(
                    sessionId = context.sessionId,
                    executionId = context.executionId,
                    attemptId = context.attemptId,
                    turnSequence = context.turnSequence,
                    toolStepOrdinal = context.toolStepOrdinal,
                    toolCallOrdinal = context.toolCallOrdinal,
                )
                if (existing.isNotEmpty()) return@withTransaction replayResult(existing, submission)

                if (turn.status != RUNNING) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                }
                if (session.id != turn.sessionId) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.SESSION_NOT_AVAILABLE)
                }

                val currentTargets = targets
                    ?: return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
                if (tokens.isNotEmpty() && resolved.size != tokens.size) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                }
                if (!currentTargets.isValid()) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
                }
                if (tokens.isNotEmpty()) {
                    val target = currentTargets.targets.single()
                    val route = target.route
                    if (target.kind == ReplyDeliveryTargetKind.PLATFORM &&
                        (route == null || target.installationIdentity == null ||
                            (route.installationIdentity != null && route.installationIdentity != target.installationIdentity))
                    ) return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    val originalRoute = route?.copy(installationIdentity = target.installationIdentity)
                        ?: appReplyMediaRoute(context.sessionId)
                    if (resolved.values.any { it.resource.scope != originalRoute }) {
                        return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                    }
                }
                if (!matchesStoredRoutes(context, currentTargets)) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
                }

                var previousPlannedAt = database.replySubmissionDao().lastHistoryGateAvailableAtForExecution(
                    sessionId = context.sessionId,
                    turnSequence = context.turnSequence,
                    executionId = context.executionId,
                    attemptId = context.attemptId,
                )
                val acceptedAt = now()
                val messageIds = mutableListOf<String>()
                submission.messages.forEachIndexed { ordinal, reply ->
                    val text = reply.segments.filterIsInstance<ReplyMediaSegment.Text>().joinToString("") { it.text }
                    val delayMillis = reply.plannedDelayMillis(isInitialMessage = previousPlannedAt == null && ordinal == 0)
                    val plannedAt = Math.addExact(previousPlannedAt ?: acceptedAt, delayMillis)
                    val availableAt = if (ordinal == 0) maxOf(acceptedAt, plannedAt) else plannedAt
                    val messageId = stableReplyMessageId(context, ordinal)
                    val content = reply.segments.map { segment ->
                        when (segment) {
                            is ReplyMediaSegment.Text -> AgentMessageSegment.Text(segment.text)
                            is ReplyMediaSegment.Existing -> resolved.getValue(segment.token).toSegment()
                        }
                    }
                    val gate = currentTargets.targets.single { it.targetKey == currentTargets.historyVisibilityTargetKey }
                    val historyRoute = gate.route?.let {
                        if (tokens.isNotEmpty()) it.copy(installationIdentity = gate.installationIdentity) else it
                    }
                    val historyMessage = if (tokens.isEmpty()) null else AgentMessage(
                        messageId = messageId,
                        origin = historyRoute ?: appReplyMediaRoute(context.sessionId),
                        target = historyRoute,
                        reference = gate.reference?.let { ref ->
                            if (historyRoute != null) ref.copy(route = ref.route.copy(installationIdentity = gate.installationIdentity)) else ref
                        },
                        segments = content,
                    )
                    val messageIndex = database.messageDao().nextIndex(context.sessionId, context.turnSequence)
                    database.messageDao().insert(
                        MessageEntity(
                            id = messageId,
                            sessionId = context.sessionId,
                            turnSequence = context.turnSequence,
                            messageIndex = messageIndex,
                            role = MESSAGE_ROLE_ASSISTANT,
                            text = text,
                            category = MESSAGE_CATEGORY_OUTBOX,
                            status = null,
                            author = turn.personaName,
                            normalizedMessageJson = historyMessage?.let { encodeReplyHistory(it, reply) },
                        ),
                    )
                    val attachments = reply.segments.mapIndexedNotNull { index, segment ->
                        val item = (segment as? ReplyMediaSegment.Existing)?.let { resolved.getValue(it.token) }
                            ?: return@mapIndexedNotNull null
                        AttachmentEntity(
                            id = "$messageId:$index",
                            messageId = messageId,
                            privatePath = item.attachment.privatePath,
                            mediaType = item.attachment.mediaType,
                            byteSize = item.attachment.byteSize,
                        )
                    }
                    if (attachments.isNotEmpty()) database.attachmentDao().insertAll(attachments)
                    database.replySubmissionDao().insert(
                        ReplySubmissionEntity(
                            messageId = messageId,
                            sessionId = context.sessionId,
                            turnSequence = context.turnSequence,
                            executionId = context.executionId,
                            attemptId = context.attemptId,
                            toolStepOrdinal = context.toolStepOrdinal,
                            toolCallOrdinal = context.toolCallOrdinal,
                            messageOrdinal = ordinal,
                            toolCallId = context.toolCallId,
                            suggestedDelayMillis = reply.suggestedDelayMillis,
                            historyVisibilityTargetKey = currentTargets.historyVisibilityTargetKey,
                            acceptedAtEpochMillis = acceptedAt,
                        ),
                    )
                    database.replyDeliveryDao().insertAll(
                        currentTargets.targets.map { target ->
                            target.toEntity(
                                messageId = messageId,
                                historyVisibilityGate = target.targetKey == currentTargets.historyVisibilityTargetKey,
                                availableAtEpochMillis = availableAt,
                                updatedAtEpochMillis = acceptedAt,
                                segments = content,
                                stampMediaTarget = tokens.isNotEmpty(),
                            )
                        },
                    )
                    messageIds += messageId
                    previousPlannedAt = availableAt
                }
                ReplySubmissionResult.Accepted(messageIds)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ReplyTargetAuthorizationException) {
            ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED)
        } catch (_: ArithmeticException) {
            ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
        } catch (_: Exception) {
            ReplySubmissionResult.Failed(ReplyFailureCode.PERSISTENCE)
        } finally {
            leases.asReversed().forEach { lease -> runCatching { lease.close() } }
        }
    }

    /** Recheck durable route changes after the live handle was inspected outside Room. */
    private suspend fun matchesStoredRoutes(context: ReplySubmissionContext, snapshot: ReplyTargetSnapshot): Boolean {
        val routes = database.platformRouteDao()
        val route = routes.getTurnRoute(context.sessionId, context.turnSequence)
        if (route != null) {
            val target = snapshot.targets.singleOrNull() ?: return false
            val inbound = routes.getTriggeredInboundForTurn(context.sessionId, context.turnSequence)
            if (inbound?.routeScopeId?.startsWith("legacy:") == false) {
                val message = inbound.normalizedRouteJson?.let {
                    runCatching { com.elymbot.android.data.AgentMessageJson.decode(kotlinx.serialization.json.Json.parseToJsonElement(it).let { value -> value as kotlinx.serialization.json.JsonObject }) }.getOrNull()
                } ?: return false
                return target.kind == ReplyDeliveryTargetKind.PLATFORM &&
                    target.installationIdentity == ToolInstallationIdentity(inbound.pluginId, inbound.installationInstanceId) &&
                    target.route == message.target
            }
            return target.kind == ReplyDeliveryTargetKind.PLATFORM &&
                target.installationIdentity == ToolInstallationIdentity(route.pluginId, route.installationInstanceId) &&
                target.route == route.toPlatformTargetRoute()
        }
        if (context.sessionId == "main") {
            val owner = routes.activeOwnerTakeover(context.sessionId, context.turnSequence, context.executionId, context.attemptId)
            if (owner != null) {
                val binding = routes.getOwnerBinding(owner.pluginId, owner.installationInstanceId, owner.accountId) ?: return false
                val target = snapshot.targets.singleOrNull() ?: return false
                if (owner.routeScopeId?.startsWith("legacy:") == false) {
                    val ownerMessage = owner.normalizedRouteJson?.let { encoded ->
                        runCatching { AgentMessageJson.decode(Json.parseToJsonElement(encoded).jsonObject) }.getOrNull()
                    } ?: return false
                    val installation = ToolInstallationIdentity(owner.pluginId, owner.installationInstanceId)
                    val origin = ownerMessage.origin
                    val inboundTarget = ownerMessage.target ?: return false
                    val messageId = owner.messageId.takeIf(String::isNotBlank) ?: return false
                    val expectedReference = if (owner.pluginId == QQ_OFFICIAL_PLUGIN_ID) {
                        MessageReference(inboundTarget, messageId)
                    } else {
                        null
                    }
                    return binding.ownerBound && binding.pluginId == owner.pluginId &&
                        binding.installationInstanceId == owner.installationInstanceId &&
                        binding.channelId == owner.channelId && binding.accountId == owner.accountId &&
                        binding.conversationId == owner.conversationId && binding.actorId == owner.actorId &&
                        origin.scene == PlatformMessageScene.PRIVATE && origin.installationIdentity == installation &&
                        origin.channelId == owner.channelId && origin.conversationId == owner.conversationId &&
                        origin.accountId == owner.accountId && origin.actorId == owner.actorId &&
                        ownerMessage.messageId == messageId && inboundTarget == origin &&
                        target.kind == ReplyDeliveryTargetKind.PLATFORM && target.installationIdentity == installation &&
                        target.route == inboundTarget && target.reference == expectedReference
                }
                val origin = MessageRoute(owner.channelId, owner.conversationId, owner.accountId, owner.actorId)
                return binding.ownerBound && binding.installationInstanceId == owner.installationInstanceId &&
                    binding.channelId == owner.channelId && binding.accountId == owner.accountId &&
                    binding.conversationId == owner.conversationId && binding.actorId == owner.actorId &&
                    target.kind == ReplyDeliveryTargetKind.PLATFORM &&
                    target.installationIdentity == ToolInstallationIdentity(owner.pluginId, owner.installationInstanceId) &&
                    target.route == origin
            }
            if (routes.ownerTakeover(context.sessionId, context.turnSequence, context.executionId, context.attemptId) != null) {
                return snapshot.targets.singleOrNull()?.kind == ReplyDeliveryTargetKind.APP_TRANSCRIPT
            }
        }
        return true
    }

    private suspend fun replayResult(
        stored: List<ReplySubmissionEntity>,
        submission: MediaReplySubmission,
    ): ReplySubmissionResult {
        if (stored.size != submission.messages.size ||
            stored.map(ReplySubmissionEntity::messageOrdinal) != submission.messages.indices.toList() ||
            stored.any { it.toolCallId != submission.context.toolCallId }
        ) {
            return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
        }
        for ((index, record) in stored.withIndex()) {
            val message = database.messageDao().get(record.messageId)
                ?: return ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT)
            val requested = submission.messages[index]
            val fingerprint = message.normalizedMessageJson?.let { encoded ->
                runCatching { Json.parseToJsonElement(encoded).jsonObject[REPLY_FINGERPRINT]?.jsonPrimitive?.contentOrNull }
                    .getOrNull()
            }
            val sameContent = if (fingerprint != null) {
                fingerprint == requested.fingerprint()
            } else {
                requested.segments.size == 1 && requested.segments.single() == ReplyMediaSegment.Text(message.text)
            }
            if (!sameContent || record.suggestedDelayMillis != requested.suggestedDelayMillis) {
                return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
            }
        }
        return ReplySubmissionResult.Accepted(stored.map(ReplySubmissionEntity::messageId))
    }

    private fun MediaReplySubmission.isValid(): Boolean {
        val context = context
        val tokens = messages.flatMap { it.segments }.filterIsInstance<ReplyMediaSegment.Existing>().map { it.token }
        return context.sessionId.isNotBlank() && context.executionId.isNotBlank() && context.attemptId.isNotBlank() &&
            context.turnSequence > 0 && context.toolStepOrdinal >= 0 && context.toolCallOrdinal >= 0 &&
            context.toolCallId.isNotBlank() && messages.isNotEmpty() &&
            tokens.all(String::isNotBlank) && tokens.distinct().size == tokens.size &&
            messages.all { message ->
                message.suggestedDelayMillis >= 0 && message.segments.isNotEmpty() && message.segments.all {
                    when (it) {
                        is ReplyMediaSegment.Text -> it.text.isNotBlank()
                        is ReplyMediaSegment.Existing -> it.token.isNotBlank()
                    }
                }
            }
    }

    private fun MediaReplyMessage.plannedDelayMillis(isInitialMessage: Boolean): Long {
        if (isInitialMessage) return suggestedDelayMillis.coerceAtMost(MAX_REPLY_SEGMENT_DELAY_MILLIS)

        val typingBaseline = typingBaselineMillis(segments.filterIsInstance<ReplyMediaSegment.Text>().joinToString("") { it.text })
        val suggestedPause = suggestedDelayMillis.coerceAtMost(MAX_REPLY_SEGMENT_DELAY_MILLIS - typingBaseline)
        return typingBaseline + suggestedPause
    }

    private fun stableReplyMessageId(context: com.elymbot.core.contract.ReplySubmissionContext, ordinal: Int): String {
        val value = "${context.sessionId}:${context.executionId}:${context.attemptId}:${context.turnSequence}:" +
            "${context.toolStepOrdinal}:${context.toolCallOrdinal}:${context.toolCallId}:$ordinal"
        return UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
    }

    private fun typingBaselineMillis(text: String): Long {
        var hanCharacters = 0L
        var westernWords = 0L
        var inWesternWord = false
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (codePoint.isHanIdeograph()) {
                hanCharacters += 1
                inWesternWord = false
            } else if (Character.isLetterOrDigit(codePoint)) {
                if (!inWesternWord) westernWords += 1
                inWesternWord = true
            } else {
                inWesternWord = false
            }
            index += Character.charCount(codePoint)
        }

        val estimatedMillis = hanCharacters * HAN_TYPING_MILLIS_PER_CHARACTER +
            westernWords * WESTERN_TYPING_MILLIS_PER_WORD
        return estimatedMillis.coerceIn(MIN_TYPING_BASELINE_MILLIS, MAX_TYPING_BASELINE_MILLIS)
    }

    private fun Int.isHanIdeograph(): Boolean =
        this in 0x3400..0x4DBF ||
            this in 0x4E00..0x9FFF ||
            this in 0xF900..0xFAFF ||
            this in 0x20000..0x323AF

    private fun ReplyTargetSnapshot.isValid(): Boolean {
        if (targets.isEmpty() || historyVisibilityTargetKey.isBlank()) return false
        if (targets.map(ReplyDeliveryTarget::targetKey).any(String::isBlank) ||
            targets.map(ReplyDeliveryTarget::targetKey).distinct().size != targets.size
        ) {
            return false
        }
        if (targets.count { it.targetKey == historyVisibilityTargetKey } != 1) return false
        if (targets.count { it.kind == ReplyDeliveryTargetKind.APP_TRANSCRIPT } > 1) return false
        return targets.all { target ->
            when (target.kind) {
                ReplyDeliveryTargetKind.APP_TRANSCRIPT -> target.targetKey == APP_TRANSCRIPT_TARGET_KEY &&
                    target.route == null && target.installationIdentity == null
                ReplyDeliveryTargetKind.PLATFORM -> target.route?.let { route ->
                    route.channelId.isNotBlank() && route.conversationId.isNotBlank()
                } == true && target.installationIdentity?.let { identity ->
                    identity.pluginId.isNotBlank() && identity.instanceId.isNotBlank()
                } == true
            }
        }
    }

    private fun ReplyDeliveryTarget.toEntity(
        messageId: String,
        historyVisibilityGate: Boolean,
        availableAtEpochMillis: Long,
        updatedAtEpochMillis: Long,
        segments: List<AgentMessageSegment>,
        stampMediaTarget: Boolean,
    ) = ReplyDeliveryEntity(
        id = UUID.randomUUID().toString(),
        messageId = messageId,
        targetKey = targetKey,
        targetKind = kind.name,
        channelId = route?.channelId,
        conversationId = route?.conversationId,
        accountId = route?.accountId,
        actorId = route?.actorId,
        pluginId = installationIdentity?.pluginId,
        installationInstanceId = installationIdentity?.instanceId,
        status = ReplyDeliveryStatus.PENDING.name,
        historyVisibilityGate = historyVisibilityGate,
        availableAtEpochMillis = availableAtEpochMillis,
        remoteMessageId = null,
        failureCode = null,
        updatedAtEpochMillis = updatedAtEpochMillis,
        targetMessageJson = route?.let { original ->
            val target = if (stampMediaTarget) original.copy(installationIdentity = installationIdentity) else original
            com.elymbot.android.data.AgentMessageJson.encode(
                AgentMessage(origin = target, target = target, reference = reference?.let { ref ->
                    if (stampMediaTarget) ref.copy(route = ref.route.copy(installationIdentity = installationIdentity)) else ref
                },
                    segments = mentionAccountId?.let { account -> listOf(AgentMessageSegment.Mention(account)) }.orEmpty() + segments),
            ).toString()
        },
    )

    private fun ResolvedReplyMedia.toSegment(): AgentMessageSegment = when (kind) {
        ReplyMediaKind.IMAGE -> AgentMessageSegment.Image(resource)
        ReplyMediaKind.AUDIO -> AgentMessageSegment.Audio(resource)
        ReplyMediaKind.VIDEO -> AgentMessageSegment.Video(resource)
        ReplyMediaKind.FILE -> AgentMessageSegment.File(resource)
    }

    private fun encodeReplyHistory(message: AgentMessage, request: MediaReplyMessage): String =
        buildJsonObject {
            AgentMessageJson.encode(message).forEach { (key, value) -> put(key, value) }
            put(REPLY_FINGERPRINT, request.fingerprint())
        }.toString()

    private fun MediaReplyMessage.fingerprint(): String {
        val payload = buildJsonArray {
            segments.forEach { segment ->
                add(buildJsonObject {
                    when (segment) {
                        is ReplyMediaSegment.Text -> put("text", segment.text)
                        is ReplyMediaSegment.Existing -> put("token", segment.token)
                    }
                })
            }
        }.toString()
        return MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val RUNNING = "RUNNING"
        const val REPLY_FINGERPRINT = "replyRequestFingerprint"
        const val MESSAGE_ROLE_ASSISTANT = "ASSISTANT"
        const val MESSAGE_CATEGORY_HISTORY = "HISTORY"
        const val MESSAGE_CATEGORY_OUTBOX = "OUTBOX"
        const val MAX_REPLY_SEGMENT_DELAY_MILLIS = 30_000L
        const val MIN_TYPING_BASELINE_MILLIS = 180L
        const val HAN_TYPING_MILLIS_PER_CHARACTER = 55L
        const val WESTERN_TYPING_MILLIS_PER_WORD = 160L
        const val MAX_TYPING_BASELINE_MILLIS = 3_200L
    }
}
