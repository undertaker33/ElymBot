package com.elymbot.android.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import com.elymbot.core.contract.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.*

@Entity(
    tableName = "session_continuations",
    foreignKeys = [ForeignKey(
        entity = ConversationEntity::class,
        parentColumns = ["id"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class SessionContinuationEntity(
    @PrimaryKey val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
    val checkpointId: String,
    val suspension: String,
    val platformInboxId: String?,
)

@Entity(
    tableName = "session_continuation_chunks",
    primaryKeys = ["sessionId", "position"],
    foreignKeys = [ForeignKey(
        entity = SessionContinuationEntity::class,
        parentColumns = ["sessionId"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class SessionContinuationChunkEntity(val sessionId: String, val position: Int, val bytes: ByteArray)

@Dao
interface SessionContinuationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(slot: SessionContinuationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun putChunks(chunks: List<SessionContinuationChunkEntity>)

    @Query("SELECT * FROM session_continuations WHERE sessionId = :sessionId")
    suspend fun summary(sessionId: String): SessionContinuationEntity?

    @Query("SELECT * FROM session_continuations")
    suspend fun summaries(): List<SessionContinuationEntity>

    @Query("SELECT * FROM session_continuation_chunks WHERE sessionId = :sessionId ORDER BY position")
    suspend fun chunks(sessionId: String): List<SessionContinuationChunkEntity>

    @Query("DELETE FROM session_continuations WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId AND turnSequence = :turnSequence AND checkpointId = :checkpointId")
    suspend fun remove(sessionId: String, executionId: String, attemptId: String, turnSequence: Long, checkpointId: String): Int
}

data class SessionContinuationSummary(
    val executionKey: AgentExecutionKey,
    val checkpointId: String,
    val suspension: AgentContinuationSuspension,
    val platformInboxId: String?,
)

sealed interface SessionContinuationInputPart {
    data class Text(val value: String) : SessionContinuationInputPart
    data class Image(val resourceId: String, val mediaType: String) : SessionContinuationInputPart
}

/** Frozen request data. Runtime services, credentials and tool authority are supplied afresh by the host. */
data class SessionContinuationInput(
    val historyUpperBoundExclusive: Long,
    val persona: PersonaPrompt,
    val primaryModel: ModelSelection,
    val visionModel: ModelSelection?,
    val toolScope: ToolScope,
    val inputRole: ModelRole,
    val inputParts: List<SessionContinuationInputPart>,
    val inputToolCallId: String?,
    val inputToolCalls: List<ModelToolCall>,
    val inputReasoningContent: String?,
    val inputMessage: AgentMessage?,
    val supplementalContext: List<AgentSupplementalContext>,
    val localTimeZoneId: String?,
    /** Host-only provenance, in supplemental message order. */
    val supplementalInboxIds: List<String> = emptyList(),
) {
    suspend fun restoreCurrentInput(loadImage: suspend (String) -> ByteArray): ModelMessage = ModelMessage(
        inputRole,
        inputParts.map { part ->
            when (part) {
                is SessionContinuationInputPart.Text -> ModelContentPart.Text(part.value)
                is SessionContinuationInputPart.Image -> ModelContentPart.Image(loadImage(part.resourceId), part.mediaType)
            }
        },
        inputToolCallId,
        inputToolCalls,
        inputReasoningContent,
    )
}

internal class RoomSessionContinuationStore(private val database: ElymBotDatabase) : AgentContinuationStore {
    private data class Registration(val input: SessionContinuationInput, val platformInboxId: String?)
    private val registrations = ConcurrentHashMap<AgentExecutionKey, Registration>()
    private val dao get() = database.sessionContinuationDao()

    fun register(
        request: AgentRequest,
        inputImageResourceIds: List<String> = emptyList(),
        platformInboxId: String? = null,
        supplementalInboxIds: List<String> = emptyList(),
    ) {
        require(request.currentInput.content.count { it is ModelContentPart.Image } == inputImageResourceIds.size)
        require(inputImageResourceIds.all(String::isNotBlank))
        require(supplementalInboxIds.size == request.supplementalContext.sumOf { it.messages.size })
        require(supplementalInboxIds.distinct().size == supplementalInboxIds.size)
        val imageIds = inputImageResourceIds.iterator()
        val input = SessionContinuationInput(
            request.historyUpperBoundExclusive, request.persona, request.primaryModel, request.visionModel,
            request.toolScope, request.currentInput.role,
            request.currentInput.content.map { part ->
                when (part) {
                    is ModelContentPart.Text -> SessionContinuationInputPart.Text(part.value)
                    is ModelContentPart.Image -> SessionContinuationInputPart.Image(imageIds.next(), part.mediaType)
                }
            },
            request.currentInput.toolCallId, request.currentInput.toolCalls.toList(),
            request.currentInput.reasoningContent, request.inputMessage, request.supplementalContext.toList(),
            request.localTimeZoneId, supplementalInboxIds.toList(),
        )
        registrations[request.executionKey] = Registration(input, platformInboxId)
    }

    fun unregister(key: AgentExecutionKey) {
        registrations.remove(key)
    }

    override suspend fun commit(checkpoint: AgentContinuationCheckpoint): Boolean {
        val registration = registrations[checkpoint.executionKey] ?: return false
        val bytes = ContinuationCodec.encode(checkpoint, registration.input).toByteArray(Charsets.UTF_8)
        val key = checkpoint.executionKey
        database.withTransaction {
            dao.put(SessionContinuationEntity(
                key.sessionId, key.executionId, key.attemptId, key.turnSequence, checkpoint.checkpointId,
                checkpoint.suspension.name, registration.platformInboxId,
            ))
            dao.putChunks(bytes.asListChunks(key.sessionId))
        }
        return true
    }

    override suspend fun read(executionKey: AgentExecutionKey): AgentContinuationCheckpoint? =
        readEnvelope(executionKey, null)?.first

    suspend fun readInput(key: AgentExecutionKey, checkpointId: String): SessionContinuationInput? =
        readEnvelope(key, checkpointId)?.second

    suspend fun summaries(): List<SessionContinuationSummary> = dao.summaries().map { it.toSummary() }

    suspend fun summary(sessionId: String): SessionContinuationSummary? = dao.summary(sessionId)?.toSummary()

    private suspend fun readEnvelope(key: AgentExecutionKey, id: String?): Pair<AgentContinuationCheckpoint, SessionContinuationInput>? =
        database.withTransaction {
            val slot = dao.summary(key.sessionId) ?: return@withTransaction null
            if (slot.toSummary().executionKey != key || (id != null && slot.checkpointId != id)) return@withTransaction null
            val chunks = dao.chunks(key.sessionId)
            require(chunks.isNotEmpty() && chunks.withIndex().all { (index, chunk) -> index == chunk.position })
            val bytes = java.io.ByteArrayOutputStream().also { out -> chunks.forEach { out.write(it.bytes) } }.toByteArray()
            val result = ContinuationCodec.decode(bytes.toString(Charsets.UTF_8))
            require(result.first.executionKey == key && result.first.checkpointId == slot.checkpointId &&
                result.first.suspension.name == slot.suspension)
            result
        }

    override suspend fun claim(executionKey: AgentExecutionKey, checkpointId: String): Boolean =
        remove(executionKey, checkpointId)

    override suspend fun discard(executionKey: AgentExecutionKey, checkpointId: String): Boolean =
        remove(executionKey, checkpointId)

    private suspend fun remove(key: AgentExecutionKey, id: String): Boolean =
        dao.remove(key.sessionId, key.executionId, key.attemptId, key.turnSequence, id) == 1

    private fun SessionContinuationEntity.toSummary() = SessionContinuationSummary(
        AgentExecutionKey(sessionId, executionId, attemptId, turnSequence), checkpointId,
        AgentContinuationSuspension.valueOf(suspension), platformInboxId,
    )
}

private fun ByteArray.asListChunks(sessionId: String): List<SessionContinuationChunkEntity> {
    val size = 64 * 1024
    return (indices step size).mapIndexed { position, start ->
        SessionContinuationChunkEntity(sessionId, position, copyOfRange(start, minOf(start + size, this.size)))
    }
}

private object ContinuationCodec {
    fun encode(c: AgentContinuationCheckpoint, input: SessionContinuationInput): String = obj(
        "version" to 1,
        "checkpoint" to obj(
            "id" to c.checkpointId,
            "key" to listOf(c.executionKey.sessionId, c.executionKey.executionId, c.executionKey.attemptId, c.executionKey.turnSequence),
            "initiator" to c.turnInitiator?.let { obj("route" to route(it.route), "id" to it.messageId) },
            "fingerprint" to c.requestFingerprint, "suspension" to c.suspension,
            "batches" to c.closedBatches.map { batch -> batch.map(::message) },
            "summary" to c.toolBatchSummary, "modelCount" to c.modelCallCount, "toolCount" to c.toolCallCount,
            "maxModel" to c.maxModelCalls, "maxTool" to c.maxToolCalls, "ordinal" to c.toolStepOrdinal,
            "replyAttempted" to c.replyToolAttempted, "replyCount" to c.acceptedReplyCount,
            "replyTexts" to c.acceptedReplyTextSequences, "replyTailSafe" to c.acceptedReplyTailSafeToClose,
            "replyRejected" to c.unresolvedReplyRejection, "missingCorrection" to c.missingReplyCorrectionUsed,
            "repairCorrection" to c.repairableReplyCorrectionUsed, "replyInstruction" to c.replyCorrectionInstruction,
            "contextRecovery" to c.contextRecoveryUsed, "closeout" to c.closeoutUsed,
            "failureKind" to c.toolCloseoutFailureKind, "consecutiveFailures" to c.consecutiveToolFailures,
            "repeatedBatches" to c.repeatedBatchCount, "failureCorrection" to c.failureCorrectionIssued,
            "stagnationCorrection" to c.stagnationCorrectionIssued, "loopInstruction" to c.toolLoopCorrectionInstruction,
            "recent" to c.recentBatchFingerprints, "unknown" to c.unknownEffectCallFingerprints.toList(),
            "controls" to c.acceptedControlIds, "pendingAsk" to c.pendingAskUserSubmissionId,
            "askConfirmed" to c.pendingAskUserDeliveryConfirmed, "deliveredAsk" to c.lastDeliveredAskUserSubmissionId,
            "askRejected" to c.pendingAskUserReplyRejection, "askCorrection" to c.pendingAskUserReplyCorrectionAllowed,
        ),
        "input" to obj(
            "historyBound" to input.historyUpperBoundExclusive,
            "persona" to listOf(input.persona.personaId, input.persona.name, input.persona.prompt),
            "primary" to selection(input.primaryModel), "vision" to input.visionModel?.let(::selection),
            "scope" to input.toolScope, "role" to input.inputRole,
            "parts" to input.inputParts.map { part ->
                when (part) {
                    is SessionContinuationInputPart.Text -> obj("type" to "text", "value" to part.value)
                    is SessionContinuationInputPart.Image -> obj("type" to "image", "id" to part.resourceId, "media" to part.mediaType)
                }
            },
            "callId" to input.inputToolCallId, "calls" to input.inputToolCalls.map(::call),
            "reasoning" to input.inputReasoningContent, "message" to input.inputMessage?.let(::agentMessage),
            "supplemental" to input.supplementalContext.map { context ->
                obj("label" to context.sourceLabel, "messages" to context.messages.map {
                    listOf(it.authorId, it.text, it.createdAtEpochMillis)
                })
            },
            "supplementalInboxIds" to input.supplementalInboxIds,
            "zone" to input.localTimeZoneId,
        ),
    ).toString()

    fun decode(text: String): Pair<AgentContinuationCheckpoint, SessionContinuationInput> {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root.int("version") == 1)
        val c = root.getValue("checkpoint").jsonObject
        val key = c.array("key")
        val initiator = c.optionalObject("initiator")?.let {
            AgentTurnInitiator(readRoute(it.getValue("route").jsonObject), it.optional("id"))
        }
        val checkpoint = AgentContinuationCheckpoint(
            checkpointId = c.string("id"),
            executionKey = AgentExecutionKey(key[0].jsonPrimitive.content, key[1].jsonPrimitive.content,
                key[2].jsonPrimitive.content, key[3].jsonPrimitive.long),
            turnInitiator = initiator,
            requestFingerprint = c.string("fingerprint"),
            suspension = AgentContinuationSuspension.valueOf(c.string("suspension")),
            closedBatches = c.array("batches").map { batch -> batch.jsonArray.map { readMessage(it.jsonObject) } },
            toolBatchSummary = c.optional("summary"),
            modelCallCount = c.int("modelCount"), toolCallCount = c.int("toolCount"),
            maxModelCalls = c.int("maxModel"), maxToolCalls = c.int("maxTool"), toolStepOrdinal = c.int("ordinal"),
            replyToolAttempted = c.bool("replyAttempted"), acceptedReplyCount = c.int("replyCount"),
            acceptedReplyTextSequences = c.array("replyTexts").map { it.jsonArray.map { value -> value.jsonPrimitive.content } },
            acceptedReplyTailSafeToClose = c.bool("replyTailSafe"), unresolvedReplyRejection = c.bool("replyRejected"),
            missingReplyCorrectionUsed = c.bool("missingCorrection"), repairableReplyCorrectionUsed = c.bool("repairCorrection"),
            replyCorrectionInstruction = c.optional("replyInstruction"), contextRecoveryUsed = c.bool("contextRecovery"),
            closeoutUsed = c.bool("closeout"), toolCloseoutFailureKind = c.optional("failureKind")?.let(AgentFailureKind::valueOf),
            consecutiveToolFailures = c.int("consecutiveFailures"), repeatedBatchCount = c.int("repeatedBatches"),
            failureCorrectionIssued = c.bool("failureCorrection"), stagnationCorrectionIssued = c.bool("stagnationCorrection"),
            toolLoopCorrectionInstruction = c.optional("loopInstruction"), recentBatchFingerprints = c.strings("recent"),
            unknownEffectCallFingerprints = c.strings("unknown").toSet(), acceptedControlIds = c.strings("controls"),
            pendingAskUserSubmissionId = c.optional("pendingAsk"), pendingAskUserDeliveryConfirmed = c.bool("askConfirmed"),
            lastDeliveredAskUserSubmissionId = c.optional("deliveredAsk"), pendingAskUserReplyRejection = c.bool("askRejected"),
            pendingAskUserReplyCorrectionAllowed = c.bool("askCorrection"),
        )
        val i = root.getValue("input").jsonObject
        val persona = i.array("persona")
        val input = SessionContinuationInput(
            historyUpperBoundExclusive = i.getValue("historyBound").jsonPrimitive.long,
            persona = PersonaPrompt(persona[0].jsonPrimitive.content, persona[1].jsonPrimitive.content, persona[2].jsonPrimitive.content),
            primaryModel = readSelection(i.getValue("primary").jsonObject),
            visionModel = i.optionalObject("vision")?.let(::readSelection),
            toolScope = ToolScope.valueOf(i.string("scope")), inputRole = ModelRole.valueOf(i.string("role")),
            inputParts = i.array("parts").map { value ->
                val part = value.jsonObject
                when (part.string("type")) {
                    "text" -> SessionContinuationInputPart.Text(part.string("value"))
                    "image" -> SessionContinuationInputPart.Image(part.string("id"), part.string("media"))
                    else -> error("Unknown continuation input part")
                }
            },
            inputToolCallId = i.optional("callId"), inputToolCalls = i.array("calls").map { readCall(it.jsonObject) },
            inputReasoningContent = i.optional("reasoning"), inputMessage = i.optionalObject("message")?.let(::readAgentMessage),
            supplementalContext = i.array("supplemental").map { value ->
                val context = value.jsonObject
                AgentSupplementalContext(context.string("label"), context.array("messages").map {
                    val m = it.jsonArray
                    AgentSupplementalContextMessage(m[0].jsonPrimitive.content, m[1].jsonPrimitive.content, m[2].jsonPrimitive.long)
                })
            },
            supplementalInboxIds = (i["supplementalInboxIds"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
            localTimeZoneId = i.optional("zone"),
        )
        return checkpoint to input
    }

    private fun route(r: MessageRoute): JsonObject = obj(
        "channel" to r.channelId, "conversation" to r.conversationId, "account" to r.accountId, "actor" to r.actorId,
    )

    private fun readRoute(r: JsonObject) = MessageRoute(r.string("channel"), r.string("conversation"), r.optional("account"), r.optional("actor"))

    private fun call(c: ModelToolCall) = obj("id" to c.callId, "name" to c.name, "args" to c.argumentsJson)
    private fun readCall(c: JsonObject) = ModelToolCall(c.string("id"), c.string("name"), c.string("args"))

    private fun message(m: ModelMessage): JsonObject = obj(
        "role" to m.role, "callId" to m.toolCallId, "calls" to m.toolCalls.map(::call), "reasoning" to m.reasoningContent,
        "parts" to m.content.map {
            when (it) {
                is ModelContentPart.Text -> obj("type" to "text", "value" to it.value)
                is ModelContentPart.Image -> obj("type" to "image", "media" to it.mediaType,
                    "bytes" to java.util.Base64.getEncoder().encodeToString(it.bytes))
            }
        },
    )

    private fun readMessage(m: JsonObject): ModelMessage = ModelMessage(
        ModelRole.valueOf(m.string("role")), m.array("parts").map {
            val part = it.jsonObject
            when (part.string("type")) {
                "text" -> ModelContentPart.Text(part.string("value"))
                "image" -> ModelContentPart.Image(java.util.Base64.getDecoder().decode(part.string("bytes")), part.string("media"))
                else -> error("Unknown continuation message part")
            }
        }, m.optional("callId"), m.array("calls").map { readCall(it.jsonObject) }, m.optional("reasoning"),
    )

    private fun selection(s: ModelSelection): JsonObject = obj(
        "reference" to listOf(s.reference.serviceId, s.reference.modelId),
        "capabilityModel" to listOf(s.capabilities.model.serviceId, s.capabilities.model.modelId),
        "availability" to s.capabilities.availability, "vision" to s.capabilities.vision,
        "tools" to s.capabilities.structuredToolCalls,
        "failures" to s.capabilities.failuresByTarget.map { (target, failure) ->
            obj("target" to target, "kind" to failure.kind, "status" to failure.httpStatusCode, "retryable" to failure.retryable)
        },
    )

    private fun readSelection(s: JsonObject): ModelSelection {
        fun reference(key: String): ModelReference {
            val a = s.array(key)
            return ModelReference(a[0].jsonPrimitive.content, a[1].jsonPrimitive.content)
        }
        return ModelSelection(reference("reference"), ModelCapabilityReport(
            reference("capabilityModel"), CapabilityStatus.valueOf(s.string("availability")),
            CapabilityStatus.valueOf(s.string("vision")), CapabilityStatus.valueOf(s.string("tools")),
            s.array("failures").associate {
                val f = it.jsonObject
                ModelProbeTarget.valueOf(f.string("target")) to ModelProbeFailure(
                    ModelProbeFailureKind.valueOf(f.string("kind")),
                    f.getValue("status").jsonPrimitive.intOrNull, f.bool("retryable"),
                )
            },
        ))
    }

    private fun agentMessage(m: AgentMessage): JsonObject = obj(
        "id" to m.messageId, "created" to m.createdAtEpochMillis, "origin" to route(m.origin),
        "target" to m.target?.let(::route),
        "reference" to m.reference?.let { obj("route" to route(it.route), "id" to it.messageId) },
        "segments" to m.segments.map { segment ->
            when (segment) {
                is AgentMessageSegment.Text -> obj("type" to "text", "value" to segment.value)
                is AgentMessageSegment.Image -> media("image", segment.resource)
                is AgentMessageSegment.Audio -> media("audio", segment.resource)
                is AgentMessageSegment.Video -> media("video", segment.resource)
                is AgentMessageSegment.File -> media("file", segment.resource)
            }
        },
    )

    private fun media(type: String, resource: MediaResourceReference): JsonObject = obj(
        "type" to type, "id" to resource.resourceId, "media" to resource.mediaType,
        "name" to resource.displayName, "size" to resource.sizeBytes,
    )

    private fun readAgentMessage(m: JsonObject): AgentMessage = AgentMessage(
        messageId = m.optional("id"), createdAtEpochMillis = m.getValue("created").jsonPrimitive.longOrNull,
        origin = readRoute(m.getValue("origin").jsonObject), target = m.optionalObject("target")?.let(::readRoute),
        reference = m.optionalObject("reference")?.let { MessageReference(readRoute(it.getValue("route").jsonObject), it.string("id")) },
        segments = m.array("segments").map {
            val s = it.jsonObject
            fun resource() = MediaResourceReference(s.string("id"), s.string("media"), s.optional("name"), s.getValue("size").jsonPrimitive.longOrNull)
            when (s.string("type")) {
                "text" -> AgentMessageSegment.Text(s.string("value"))
                "image" -> AgentMessageSegment.Image(resource())
                "audio" -> AgentMessageSegment.Audio(resource())
                "video" -> AgentMessageSegment.Video(resource())
                "file" -> AgentMessageSegment.File(resource())
                else -> error("Unknown continuation message segment")
            }
        },
    )

    private fun obj(vararg values: Pair<String, Any?>): JsonObject =
        JsonObject(values.associate { (key, value) -> key to element(value) })

    private fun element(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is List<*> -> JsonArray(value.map(::element))
        else -> error("Unsupported continuation value")
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.optional(key: String) = getValue(key).jsonPrimitive.contentOrNull
    private fun JsonObject.optionalObject(key: String) = getValue(key).takeUnless { it is JsonNull }?.jsonObject
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
    private fun JsonObject.array(key: String) = getValue(key).jsonArray
    private fun JsonObject.strings(key: String) = array(key).map { it.jsonPrimitive.content }
}
