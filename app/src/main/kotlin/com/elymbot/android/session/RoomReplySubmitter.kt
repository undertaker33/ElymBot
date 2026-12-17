package com.elymbot.android.session

import androidx.room.withTransaction
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.MessageEntity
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
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolInstallationIdentity
import java.util.UUID
import kotlinx.coroutines.CancellationException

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
) : ReplySubmitter, AskUserReplyDeliveryLookup {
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

    override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult {
        if (!submission.isValid()) return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)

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
                if (!currentTargets.isValid()) {
                    return@withTransaction ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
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
                    val delayMillis = reply.plannedDelayMillis(isInitialMessage = previousPlannedAt == null && ordinal == 0)
                    val plannedAt = Math.addExact(previousPlannedAt ?: acceptedAt, delayMillis)
                    val availableAt = if (ordinal == 0) maxOf(acceptedAt, plannedAt) else plannedAt
                    val messageId = stableReplyMessageId(context, ordinal)
                    val messageIndex = database.messageDao().nextIndex(context.sessionId, context.turnSequence)
                    database.messageDao().insert(
                        MessageEntity(
                            id = messageId,
                            sessionId = context.sessionId,
                            turnSequence = context.turnSequence,
                            messageIndex = messageIndex,
                            role = MESSAGE_ROLE_ASSISTANT,
                            text = reply.text,
                            category = MESSAGE_CATEGORY_OUTBOX,
                            status = null,
                            author = turn.personaName,
                        ),
                    )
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
        submission: ReplySubmission,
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
            if (message.text != requested.text || record.suggestedDelayMillis != requested.suggestedDelayMillis) {
                return ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST)
            }
        }
        return ReplySubmissionResult.Accepted(stored.map(ReplySubmissionEntity::messageId))
    }

    private fun ReplySubmission.isValid(): Boolean {
        val context = context
        return context.sessionId.isNotBlank() && context.executionId.isNotBlank() && context.attemptId.isNotBlank() &&
            context.turnSequence > 0 && context.toolStepOrdinal >= 0 && context.toolCallOrdinal >= 0 &&
            context.toolCallId.isNotBlank() && messages.isNotEmpty() &&
            messages.all { it.text.isNotBlank() && it.suggestedDelayMillis >= 0 }
    }

    private fun ReplyMessage.plannedDelayMillis(isInitialMessage: Boolean): Long {
        if (isInitialMessage) return suggestedDelayMillis.coerceAtMost(MAX_REPLY_SEGMENT_DELAY_MILLIS)

        val typingBaseline = typingBaselineMillis(text)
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
        targetMessageJson = route?.let {
            com.elymbot.android.data.AgentMessageJson.encode(
                com.elymbot.core.contract.AgentMessage(origin = it, target = it, reference = reference,
                    segments = mentionAccountId?.let { account -> listOf(com.elymbot.core.contract.AgentMessageSegment.Mention(account)) }.orEmpty()),
            ).toString()
        },
    )

    private companion object {
        const val RUNNING = "RUNNING"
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
