package com.elymbot.android.data

import com.elymbot.core.contract.HistoryCursor
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryMessageStatus
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistoryRecord
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.ScopedHistorySummaryStore
import com.elymbot.core.contract.SummaryCommitResult
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.WritableByteChannel
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.NavigableMap
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** App-private append-only transcript and summary log, partitioned by session. */
internal class JsonlSessionHistoryStore(
    rootDirectory: File,
    private val now: () -> Long = System::currentTimeMillis,
) : HistoryReader, ScopedHistorySummaryStore {
    private val root = rootDirectory.absoluteFile.toPath().normalize()
    private val json = Json
    private val locks = sessionLocks
    private val stateCache = ConcurrentHashMap<String, SessionState>()
    private val sessionRevisions = ConcurrentHashMap<String, MutableStateFlow<Long>>()
    @Volatile internal var archiveListener: ((SessionArchiveChange) -> Unit)? = null

    init {
        require(root != root.root) { "Session history root must not be a filesystem root." }
    }

    /** Appends a stable message once. Repeated writes must describe the same fact. */
    suspend fun appendMessage(message: SessionHistoryMessage): Boolean = withSession(message.sessionId) { path ->
        val state = readState(path, message.sessionId)
        val existing = state.messagesById[message.id]
        if (existing != null) {
            check(existing.hasSameIdentityAndPayload(message)) { "A message ID cannot be reused for different history." }
            return@withSession false
        }
        check(state.messagesByPosition[message.position] == null) { "A history position cannot contain two messages." }
        val atEnd = state.messagesByPosition.isEmpty() || message.position > state.messagesByPosition.lastKey()
        appendEvent(path, message.toEvent())
        state.messagesById[message.id] = message
        state.messagesByPosition[message.position] = message
        if (atEnd && message.isTranscriptMessage() && message.category == CATEGORY_HISTORY) {
            message.attachments.forEach { attachment ->
                state.archiveIndexes[MaterialCategory.ATTACHMENT]?.append(
                    MaterialArchiveKey(message.sessionId, MaterialCategory.ATTACHMENT, attachment.id, message.id),
                )
            }
        } else if (!atEnd) state.archiveIndexes.remove(MaterialCategory.ATTACHMENT)
        state.archiveCounts = null
        refreshStateMetadata(path, state)
        signalChanged(message.sessionId)
        archiveAppend(path, message.sessionId, MaterialCategory.CHAT, message.id)
        if (message.attachments.isNotEmpty()) archiveNotify(SessionArchiveChange.Attachments(message.sessionId, message.id))
        true
    }

    /** Appends a projection update for a message whose durable delivery state changed. */
    suspend fun updateMessage(message: SessionHistoryMessage): Boolean = withSession(message.sessionId) { path ->
        val state = readState(path, message.sessionId)
        val current = state.messagesById[message.id]
            ?: throw IllegalArgumentException("Cannot update a message that is not in session history.")
        check(current.hasSameIdentityAndPayload(message)) { "A message update cannot change its identity or payload." }
        if (current == message) return@withSession false
        appendEvent(path, message.toEvent())
        state.messagesById[message.id] = message
        state.messagesByPosition[message.position] = message
        if (current.isTranscriptMessage() != message.isTranscriptMessage()) {
            state.archiveIndexes.remove(MaterialCategory.ATTACHMENT)
            state.archiveCounts = null
        }
        refreshStateMetadata(path, state)
        signalChanged(message.sessionId)
        archiveNotify(SessionArchiveChange.Rebuild(message.sessionId, setOf(MaterialCategory.CHAT)))
        true
    }

    /** Records the current durable turn state; repeated identical states are idempotent. */
    suspend fun appendTurnState(
        sessionId: String,
        turnSequence: Long,
        status: String,
        successfulSilence: Boolean = false,
        answeredInputTurnSequences: Set<Long> = emptySet(),
    ): Boolean = withSession(sessionId) { path ->
        require(turnSequence >= 0)
        require(status.isNotBlank())
        val state = readState(path, sessionId)
        val previous = state.turnStates[turnSequence]
        val requestedCoverage = if (status == TURN_STATUS_COMPLETED && !successfulSilence) {
            answeredInputTurnSequences.filterTo(sortedSetOf<Long>()) { inputSequence ->
                inputSequence >= 0L && inputSequence < turnSequence &&
                    state.turnStates[inputSequence]?.status?.let { it in COVERABLE_INPUT_TURN_STATUSES } == true &&
                    state.messagesByPosition.values.any { message ->
                        message.turnSequence == inputSequence && message.category == CATEGORY_HISTORY &&
                            message.role == ROLE_USER && message.historyVisible
                    }
            }
        } else {
            emptySet()
        }
        val coverage = if (requestedCoverage.isEmpty() && status == TURN_STATUS_COMPLETED && !successfulSilence &&
            previous?.status == TURN_STATUS_COMPLETED && !previous.successfulSilence
        ) {
            previous.answeredInputTurnSequences
        } else {
            requestedCoverage
        }
        val value = TurnState(turnSequence, status, successfulSilence, coverage)
        if (state.turnStates[turnSequence] == value) return@withSession false
        appendEvent(
            path,
            buildJsonObject {
                put("version", FORMAT_VERSION)
                put("type", EVENT_TURN_STATE)
                put("sessionId", sessionId)
                put("turnSequence", turnSequence)
                put("status", status)
                put("successfulSilence", successfulSilence)
                if (coverage.isNotEmpty()) {
                    put("answeredInputTurnSequences", JsonArray(coverage.map(::JsonPrimitive)))
                }
                put("updatedAtEpochMillis", now())
            },
        )
        state.turnStates[turnSequence] = value
        refreshStateMetadata(path, state)
        signalChanged(sessionId)
        true
    }

    suspend fun appendCheckpoint(checkpoint: SessionHistoryCheckpoint): Boolean =
        withSession(checkpoint.sessionId) { path ->
            require(checkpoint.id.isNotBlank())
            require(checkpoint.displayNumber > 0)
            require(checkpoint.creationOrder > 0)
            require(checkpoint.boundaryTurnSequence >= 0)
            val state = readState(path, checkpoint.sessionId)
            val existing = state.checkpoints[checkpoint.id]
            if (existing != null) {
                check(existing == checkpoint) { "A checkpoint ID cannot be reused for a different boundary." }
                return@withSession false
            }
            check(state.checkpoints.values.none { it.displayNumber == checkpoint.displayNumber }) {
                "A session checkpoint display number must be unique."
            }
            check(state.checkpoints.values.none { it.creationOrder == checkpoint.creationOrder }) {
                "A session checkpoint creation order must be unique."
            }
            appendEvent(
                path,
                buildJsonObject {
                    put("version", FORMAT_VERSION)
                    put("type", EVENT_CHECKPOINT)
                    put("sessionId", checkpoint.sessionId)
                    put("checkpointId", checkpoint.id)
                    put("displayNumber", checkpoint.displayNumber)
                    put("boundaryTurnSequence", checkpoint.boundaryTurnSequence)
                    put("creationOrder", checkpoint.creationOrder)
                    put("createdAtEpochMillis", checkpoint.createdAtEpochMillis)
                },
            )
            state.checkpoints[checkpoint.id] = checkpoint
            state.archiveIndexes[MaterialCategory.CHECKPOINT]?.append(
                MaterialArchiveKey(checkpoint.sessionId, MaterialCategory.CHECKPOINT, checkpoint.id),
            )
            state.archiveCounts = null
            refreshStateMetadata(path, state)
            signalChanged(checkpoint.sessionId)
            archiveAppend(path, checkpoint.sessionId, MaterialCategory.CHECKPOINT, checkpoint.id)
            true
        }

    suspend fun checkpoints(sessionId: String): List<SessionHistoryCheckpoint> =
        withSession(sessionId) { path ->
            readState(path, sessionId).checkpoints.values.sortedBy(SessionHistoryCheckpoint::creationOrder)
        }

    /** Current messages are returned in transcript order for the App projection. */
    suspend fun messages(sessionId: String): List<SessionHistoryMessage> = withSession(sessionId) { path ->
        readState(path, sessionId).messagesByPosition.values.toList()
    }

    /** Reads only the latest transcript page for the App chat window. */
    suspend fun tailTranscriptPage(sessionId: String, pageSize: Int): SessionHistoryTranscriptPage =
        withSession(sessionId) { path ->
            require(pageSize > 0)
            tailTranscriptPage(readState(path, sessionId), pageSize)
        }

    /** Reads the previous page before a stable transcript message ID. */
    suspend fun transcriptPageBefore(
        sessionId: String,
        beforeMessageId: String,
        pageSize: Int,
    ): SessionHistoryTranscriptPage = withSession(sessionId) { path ->
        require(pageSize > 0)
        val state = readState(path, sessionId)
        val anchor = state.messagesById[beforeMessageId]
            ?.takeIf { it.isTranscriptMessage() }
            ?: return@withSession SessionHistoryTranscriptPage(emptyList(), hasMore = false, anchorFound = false)
        val older = state.messagesByPosition.headMap(anchor.position, false).descendingMap().values.asSequence()
            .filter { it.isTranscriptMessage() }
            .take(pageSize + 1)
            .toList()
        SessionHistoryTranscriptPage(
            messages = older.take(pageSize).asReversed(),
            hasMore = older.size > pageSize,
        )
    }

    /** Reads a bounded transcript window around an exact, currently visible message. */
    suspend fun transcriptAround(
        sessionId: String, messageId: String, before: Int, after: Int,
    ): SessionHistoryTranscriptWindow? {
        if (before < 0 || after < 0 || before.toLong() + after + 1 > 200) return null
        return withSession(sessionId) { path ->
            val state = readState(path, sessionId)
            val anchor = state.messagesById[messageId]?.takeIf { it.isTranscriptMessage() }
                ?: return@withSession null
            val older = state.messagesByPosition.headMap(anchor.position, false).descendingMap().values.asSequence()
                .filter { it.isTranscriptMessage() }.take(before + 1).toList()
            val newer = state.messagesByPosition.tailMap(anchor.position, false).values.asSequence()
                .filter { it.isTranscriptMessage() }.take(after + 1).toList()
            SessionHistoryTranscriptWindow(
                older.take(before).asReversed() + anchor + newer.take(after),
                hasBefore = older.size > before, hasAfter = newer.size > after,
            )
        }
    }

    /** Reads the next transcript page after an exact visible message. */
    suspend fun transcriptPageAfter(
        sessionId: String, afterMessageId: String, pageSize: Int,
    ): SessionHistoryTranscriptPage = withSession(sessionId) { path ->
        require(pageSize in 1..200)
        val state = readState(path, sessionId)
        val anchor = state.messagesById[afterMessageId]?.takeIf { it.isTranscriptMessage() }
            ?: return@withSession SessionHistoryTranscriptPage(emptyList(), hasMore = false, anchorFound = false)
        val newer = state.messagesByPosition.tailMap(anchor.position, false).values.asSequence()
            .filter { it.isTranscriptMessage() }.take(pageSize + 1).toList()
        SessionHistoryTranscriptPage(newer.take(pageSize), hasMore = newer.size > pageSize)
    }

    /** Reads the live transcript suffix beginning at a stable message ID. */
    suspend fun transcriptFrom(
        sessionId: String,
        firstMessageId: String,
        fallbackPageSize: Int,
    ): SessionHistoryTranscriptPage =
        withSession(sessionId) { path ->
            val state = readState(path, sessionId)
            require(fallbackPageSize > 0)
            val anchor = state.messagesById[firstMessageId]
                ?.takeIf { it.isTranscriptMessage() }
                ?: return@withSession tailTranscriptPage(state, fallbackPageSize).copy(anchorFound = false)
            val messages = state.messagesByPosition.tailMap(anchor.position, true)
                .values.asSequence()
                .filter { it.isTranscriptMessage() }
                .toList()
            val hasOlder = state.messagesByPosition.headMap(anchor.position, false)
                .values.any { it.isTranscriptMessage() }
            SessionHistoryTranscriptPage(messages, hasMore = hasOlder)
        }

    fun observeTailTranscriptPage(sessionId: String, pageSize: Int): Flow<SessionHistoryTranscriptPage> =
        revisionFor(sessionId).map { tailTranscriptPage(sessionId, pageSize) }.distinctUntilChanged()

    fun observeTranscriptFrom(
        sessionId: String,
        firstMessageId: String,
        fallbackPageSize: Int,
    ): Flow<SessionHistoryTranscriptPage> = revisionFor(sessionId)
        .map { transcriptFrom(sessionId, firstMessageId, fallbackPageSize) }
        .distinctUntilChanged()

    suspend fun message(sessionId: String, messageId: String): SessionHistoryMessage? = withSession(sessionId) { path ->
        readState(path, sessionId).messagesById[messageId]
    }

    /** Changes to retained history invalidate an in-progress material projection. */
    internal fun materialRevision(sessionId: String): Long = revisionFor(sessionId).value

    /** A lightweight invalidation signal for bounded material and transcript windows. */
    internal fun observeMaterialRevision(sessionId: String): Flow<Long> = revisionFor(sessionId)

    suspend fun nextMessageIndex(sessionId: String, turnSequence: Long): Int = withSession(sessionId) { path ->
        (readState(path, sessionId).messagesByPosition.values
            .asSequence()
            .filter { it.turnSequence == turnSequence }
            .maxOfOrNull(SessionHistoryMessage::messageIndex) ?: -1) + 1
    }

    suspend fun highestTurnSequence(sessionId: String): Long? = withSession(sessionId) { path ->
        readState(path, sessionId).messagesByPosition.values.maxOfOrNull(SessionHistoryMessage::turnSequence)
    }

    /** Stores the latest bounded projection of one tool call as a separate history event. */
    suspend fun appendToolTrace(step: SessionToolTraceStep) = withSession(step.sessionId) { path ->
        val state = readState(path, step.sessionId)
        val prior = state.toolTraces[step.id]
        if (prior == step) return@withSession
        appendEvent(path, buildJsonObject {
            put("version", FORMAT_VERSION)
            put("type", EVENT_TOOL_TRACE)
            put("sessionId", step.sessionId)
            put("turnSequence", step.turnSequence)
            put("id", step.id)
            put("executionId", step.executionId)
            put("attemptId", step.attemptId)
            put("stepOrdinal", step.stepOrdinal)
            put("callOrdinal", step.callOrdinal)
            put("toolName", step.toolName)
            put("state", step.state)
            put("createdAt", step.createdAt)
            step.argumentsSummary?.let { put("argumentsSummary", it) }
            step.resultSummary?.let { put("resultSummary", it) }
            step.artifactRefId?.let { put("artifactRefId", it) }
        })
        state.toolTraces[step.id] = step
        if (prior == null) state.archiveIndexes[MaterialCategory.TOOL_RESULT]?.append(
            MaterialArchiveKey(step.sessionId, MaterialCategory.TOOL_RESULT, step.id),
        )
        state.archiveCounts = null
        refreshStateMetadata(path, state)
        signalChanged(step.sessionId)
        if (prior == null) archiveAppend(path, step.sessionId, MaterialCategory.TOOL_RESULT, step.id)
        else archiveNotify(SessionArchiveChange.Rebuild(step.sessionId, setOf(MaterialCategory.TOOL_RESULT)))
    }

    suspend fun toolTraces(sessionId: String): List<SessionToolTraceStep> = withSession(sessionId) { path ->
        readState(path, sessionId).toolTraces.values.toList()
    }

    fun observeToolTraces(sessionId: String): Flow<List<SessionToolTraceStep>> =
        revisionFor(sessionId).map { toolTraces(sessionId) }.distinctUntilChanged()

    fun observeMessages(sessionId: String): Flow<List<SessionHistoryMessage>> =
        revisionFor(sessionId).map { messages(sessionId) }.distinctUntilChanged()

    fun observeCheckpoints(sessionId: String): Flow<List<SessionHistoryCheckpoint>> =
        revisionFor(sessionId).map { checkpoints(sessionId) }.distinctUntilChanged()

    /** Reads every valid session log before returning attachment references for cleanup. */
    suspend fun allAttachmentPaths(): Set<String> {
        val files = withContext(Dispatchers.IO) {
            ensureRoot()
            Files.newDirectoryStream(root).use { entries -> entries.toList() }
        }
        val result = linkedSetOf<String>()
        for (path in files) {
            if (!path.fileName.toString().endsWith(".jsonl")) continue
            result += withPath(path) {
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return@withPath emptySet()
                if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Session history log is not a regular private file.")
                }
                repairTail(path)
                val sessionId = firstSessionId(path) ?: return@withPath emptySet()
                if (sessionPath(sessionId).fileName != path.fileName) {
                    throw IOException("Session history file name does not match its session ID.")
                }
                readState(path, sessionId).messagesByPosition.values
                    .flatMap(SessionHistoryMessage::attachments)
                    .map(SessionHistoryAttachment::privatePath)
                    .toSet()
            }
        }
        return result
    }

    /** Removes all post-boundary transcript, summary, turn-state and checkpoint records atomically. */
    suspend fun truncateAfter(sessionId: String, boundaryTurnInclusive: Long): List<SessionHistoryMessage> =
        withSession(sessionId) { path ->
            val events = readEvents(path, sessionId)
            val discarded = readState(path, sessionId).messagesByPosition.values
                .filter { it.turnSequence > boundaryTurnInclusive }
            val retained = events.filter { it.turnSequence == null || it.turnSequence <= boundaryTurnInclusive }
            replaceEvents(path, retained)
            stateCache.remove(path.toString())
            signalChanged(sessionId)
            archiveNotify(SessionArchiveChange.Rebuild(sessionId, ARCHIVE_CATEGORIES))
            discarded
        }

    suspend fun deleteSession(sessionId: String): Set<String> = withSession(sessionId) { path ->
        val state = readState(path, sessionId)
        val paths = state.messagesByPosition.values
            .flatMap(SessionHistoryMessage::attachments)
            .map(SessionHistoryAttachment::privatePath)
            .toSet()
        Files.deleteIfExists(path)
        stateCache.remove(path.toString())
        signalChanged(sessionId)
        archiveNotify(SessionArchiveChange.Delete(sessionId))
        paths
    }

    suspend fun removeMessages(sessionId: String, messageIds: Set<String>): List<SessionHistoryMessage> =
        withSession(sessionId) { path ->
            if (messageIds.isEmpty()) return@withSession emptyList()
            val events = readEvents(path, sessionId)
            val state = readState(path, sessionId)
            val removed = messageIds.mapNotNull(state.messagesById::get)
            if (removed.isEmpty()) return@withSession emptyList()
            replaceEvents(path, events.filter { it.message?.id !in messageIds })
            stateCache.remove(path.toString())
            signalChanged(sessionId)
            archiveNotify(SessionArchiveChange.Rebuild(sessionId, ARCHIVE_CATEGORIES))
            removed
        }

    suspend fun restoreCheckpoint(
        sessionId: String,
        checkpointId: String,
        excludedMessageIds: Set<String> = emptySet(),
    ): Pair<SessionHistoryCheckpoint, List<SessionHistoryMessage>> =
        withSession(sessionId) { path ->
            val state = readState(path, sessionId)
            val selected = state.checkpoints[checkpointId]
                ?: throw IllegalArgumentException("Checkpoint is not retained in session history.")
            val discarded = state.messagesByPosition.values
                .filter { it.turnSequence > selected.boundaryTurnSequence || it.id in excludedMessageIds }
            val events = readEvents(path, sessionId)
            val retained = events.filter { event ->
                if (event.message?.id?.let(excludedMessageIds::contains) == true) return@filter false
                if (event.type == EVENT_CHECKPOINT) {
                    val checkpoint = event.checkpoint ?: return@filter false
                    checkpoint.creationOrder <= selected.creationOrder
                } else {
                    event.turnSequence == null || event.turnSequence <= selected.boundaryTurnSequence
                }
            }
            replaceEvents(path, retained)
            stateCache.remove(path.toString())
            signalChanged(sessionId)
            archiveNotify(SessionArchiveChange.Rebuild(sessionId, ARCHIVE_CATEGORIES))
            selected to discarded
        }

    override suspend fun read(request: HistoryReadRequest): HistoryReadPage = withSession(request.sessionId) { path ->
        require(request.pageSize > 0)
        require(request.tokenBudget > 0)
        if (request.upperBoundExclusive <= 0) return@withSession HistoryReadPage(emptyList(), null, false)

        val state = readState(path, request.sessionId)
        val answeredByReplyTurnSequence = validAnsweredInputReplies(state)
            .filterValues { it < request.upperBoundExclusive }
        val cursor = request.cursor
        val range = request.turnRange
        val all = state.messagesByPosition.values
            .asSequence()
            .filter { it.category == CATEGORY_HISTORY && it.role in setOf(ROLE_USER, ROLE_ASSISTANT) }
            .filter { it.turnSequence < request.upperBoundExclusive }
            .filter { range == null || it.turnSequence in range.fromTurnInclusive..range.toTurnInclusive }
            .filter { it.historyVisible }
            .filter { request.visibilityScopeId == null || it.visibilityScopeId == request.visibilityScopeId }
            .filter { message ->
                cursor == null || when (request.direction) {
                    HistoryDirection.OLDEST_TO_NEWEST -> message.position > cursor.position()
                    HistoryDirection.NEWEST_TO_OLDEST -> message.position < cursor.position()
                }
            }
            .let { messages ->
                when (request.direction) {
                    HistoryDirection.OLDEST_TO_NEWEST -> messages
                    HistoryDirection.NEWEST_TO_OLDEST -> messages.toList().asReversed().asSequence()
                }
            }
            .toList()
        val hasMoreBeyondPage = all.size > request.pageSize
        val ordered = all.take(request.pageSize)
        val selected = mutableListOf<SessionHistoryMessage>()
        val records = mutableListOf<HistoryRecord>()
        var tokensRemaining = request.tokenBudget
        var nextIndex = 0
        for ((index, message) in ordered.withIndex()) {
            if (selected.size >= request.pageSize) break
            val tokens = estimateTokens(message.text)
            if (tokens <= tokensRemaining) {
                selected += message
                records += message.toHistoryRecord(state.turnStates[message.turnSequence]).copy(
                    answeredByReplyTurnSequence = if (message.role == ROLE_USER) {
                        answeredByReplyTurnSequence[message.turnSequence]
                    } else {
                        null
                    },
                )
                tokensRemaining -= tokens
                nextIndex = index + 1
                continue
            }
            if (selected.isEmpty()) {
                selected += message
                records += message.toHistoryRecord(state.turnStates[message.turnSequence]).copy(
                    text = message.text.takeCodePoints(tokensRemaining * CHARS_PER_TOKEN),
                    truncated = true,
                    answeredByReplyTurnSequence = if (message.role == ROLE_USER) {
                        answeredByReplyTurnSequence[message.turnSequence]
                    } else {
                        null
                    },
                )
                nextIndex = index + 1
            }
            break
        }
        if (selected.isEmpty()) return@withSession HistoryReadPage(emptyList(), null, ordered.isNotEmpty())

        val chronological = records.sortedWith(compareBy({ it.turnSequence }, { it.messageIndex }))
        val continuationPosition = selected.last().position
        HistoryReadPage(
            records = chronological,
            continuation = HistoryCursor(continuationPosition.turnSequence, continuationPosition.messageIndex),
            hasMore = nextIndex < ordered.size || hasMoreBeyondPage,
        )
    }

    override suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary> =
        withSession(sessionId) { path ->
            readState(path, sessionId).summaries.values
                .filter { it.toTurnInclusive < upperBoundExclusive && it.visibilityScopeId == null }
                .sortedBy { it.fromTurnInclusive }
        }

    override suspend fun readScoped(sessionId: String, upperBoundExclusive: Long, visibilityScopeId: String): List<HistorySummary> =
        withSession(sessionId) { path ->
            if (visibilityScopeId.isBlank()) return@withSession emptyList()
            readState(path, sessionId).summaries.values
                .filter { it.toTurnInclusive < upperBoundExclusive && it.visibilityScopeId == visibilityScopeId }
                .sortedBy { it.fromTurnInclusive }
        }

    override suspend fun commit(candidate: HistorySummaryCandidate): SummaryCommitResult =
        if (candidate.visibilityScopeId != null) SummaryCommitResult.RejectedStaleCoverage else commitInScope(candidate)

    override suspend fun commitScoped(candidate: HistorySummaryCandidate): SummaryCommitResult =
        if (candidate.visibilityScopeId.isNullOrBlank()) SummaryCommitResult.RejectedStaleCoverage else commitInScope(candidate)

    private suspend fun commitInScope(candidate: HistorySummaryCandidate): SummaryCommitResult =
        withSession(candidate.sessionId) { path ->
            if (candidate.text.isBlank() || candidate.fromTurnInclusive < 0 ||
                candidate.fromTurnInclusive > candidate.toTurnInclusive || candidate.toTurnInclusive == Long.MAX_VALUE
            ) {
                return@withSession SummaryCommitResult.RejectedStaleCoverage
            }
            val state = readState(path, candidate.sessionId)
            if (candidate.replacesSummaryIds.any { id ->
                    state.summaries[id]?.visibilityScopeId != candidate.visibilityScopeId || id !in state.summaries
                }
            ) return@withSession SummaryCommitResult.RejectedStaleCoverage
            state.summaries.values.firstOrNull { summary ->
                summary.visibilityScopeId == candidate.visibilityScopeId && summary.fromTurnInclusive == candidate.fromTurnInclusive &&
                    summary.toTurnInclusive == candidate.toTurnInclusive &&
                    summary.text == candidate.text
            }?.let { return@withSession SummaryCommitResult.Committed(it) }

            val coveredTurns = state.turnStates.values.filter {
                it.turnSequence in candidate.fromTurnInclusive..candidate.toTurnInclusive
            }.sortedBy(TurnState::turnSequence)
            val answeredByReplyTurnSequence = validAnsweredInputReplies(state)
            if (coveredTurns.isEmpty() ||
                coveredTurns.first().turnSequence != candidate.fromTurnInclusive ||
                coveredTurns.last().turnSequence != candidate.toTurnInclusive ||
                coveredTurns.any { turn ->
                    turn.status != TURN_STATUS_COMPLETED &&
                        answeredByReplyTurnSequence[turn.turnSequence]?.let { replySequence ->
                            replySequence !in candidate.fromTurnInclusive..candidate.toTurnInclusive
                        } != false
                }
            ) {
                return@withSession SummaryCommitResult.RejectedStaleCoverage
            }
            if (candidate.visibilityScopeId != null && coveredTurns.any { turn ->
                    state.messagesByPosition.values.none { it.turnSequence == turn.turnSequence &&
                        it.category == CATEGORY_HISTORY && it.historyVisible && it.visibilityScopeId == candidate.visibilityScopeId }
                }
            ) return@withSession SummaryCommitResult.RejectedStaleCoverage
            if (state.messagesByPosition.values.any { message ->
                    message.turnSequence in candidate.fromTurnInclusive..candidate.toTurnInclusive &&
                        message.category == CATEGORY_HISTORY && (!message.historyVisible ||
                        candidate.visibilityScopeId != null && message.visibilityScopeId != candidate.visibilityScopeId)
                }
            ) {
                return@withSession SummaryCommitResult.RejectedStaleCoverage
            }

            val replacementIds = candidate.replacesSummaryIds
            val replacements = state.summaries.values.filter { it.id in replacementIds }
            if (replacements.size != replacementIds.size || replacements.any {
                    it.visibilityScopeId != candidate.visibilityScopeId ||
                        it.fromTurnInclusive < candidate.fromTurnInclusive || it.toTurnInclusive > candidate.toTurnInclusive
                }
            ) {
                return@withSession SummaryCommitResult.RejectedStaleCoverage
            }
            if (state.summaries.values.any { summary ->
                    summary.visibilityScopeId == candidate.visibilityScopeId && summary.id !in replacementIds &&
                        summary.fromTurnInclusive <= candidate.toTurnInclusive &&
                        summary.toTurnInclusive >= candidate.fromTurnInclusive
                }
            ) {
                return@withSession SummaryCommitResult.RejectedOverlap
            }

            val summary = HistorySummary(
                id = UUID.randomUUID().toString(),
                sessionId = candidate.sessionId,
                fromTurnInclusive = candidate.fromTurnInclusive,
                toTurnInclusive = candidate.toTurnInclusive,
                text = candidate.text,
                visibilityScopeId = candidate.visibilityScopeId,
            )
            appendEvent(
                path,
                buildJsonObject {
                    put("version", FORMAT_VERSION)
                    put("type", EVENT_SUMMARY_COMMIT)
                    put("sessionId", summary.sessionId)
                    put("summaryId", summary.id)
                    put("fromTurnInclusive", summary.fromTurnInclusive)
                    put("toTurnInclusive", summary.toTurnInclusive)
                    put("text", summary.text)
                    summary.visibilityScopeId?.let { put("visibilityScopeId", it) }
                    put("createdAtEpochMillis", now())
                    put("replacesSummaryIds", JsonArray(replacementIds.sorted().map(::JsonPrimitive)))
                },
            )
            replacementIds.forEach(state.summaries::remove)
            state.summaries[summary.id] = summary
            if (replacementIds.isEmpty()) state.archiveIndexes[MaterialCategory.SUMMARY]?.append(
                MaterialArchiveKey(summary.sessionId, MaterialCategory.SUMMARY, summary.id),
            ) else state.archiveIndexes.remove(MaterialCategory.SUMMARY)
            state.archiveCounts = null
            refreshStateMetadata(path, state)
            signalChanged(candidate.sessionId)
            if (replacementIds.isEmpty()) archiveAppend(path, candidate.sessionId, MaterialCategory.SUMMARY, summary.id)
            else archiveNotify(SessionArchiveChange.Rebuild(candidate.sessionId, setOf(MaterialCategory.SUMMARY)))
            SummaryCommitResult.Committed(summary)
        }

    private fun revisionFor(sessionId: String): MutableStateFlow<Long> =
        sessionRevisions.computeIfAbsent(sessionId) { MutableStateFlow(0L) }

    private fun signalChanged(sessionId: String) {
        revisionFor(sessionId).value += 1L
    }

    private fun archiveNotify(change: SessionArchiveChange) { archiveListener?.invoke(change) }

    private fun archiveAppend(path: java.nio.file.Path, session: String, category: MaterialCategory, id: String) {
        if (archiveListener != null) archiveNotify(SessionArchiveChange.Append(session, category, id, Files.size(path)))
    }

    internal suspend fun archiveItems(session: String, category: MaterialCategory): List<MaterialArchiveItem> =
        withSession(session) { path -> archiveRows(readState(path, session), category).map { it.item }.toList() }

    internal suspend fun archiveItemRows(session: String, category: MaterialCategory): List<SessionArchiveRow> =
        withSession(session) { path -> archiveRows(readState(path, session), category).toList() }

    internal suspend fun archiveRow(key: MaterialArchiveKey): SessionArchiveRow? =
        withSession(key.sessionId) { path ->
            archiveRow(readState(path, key.sessionId), key)
        }

    private fun archiveRow(state: SessionState, key: MaterialArchiveKey): SessionArchiveRow? = when (key.category) {
        MaterialCategory.CHAT -> state.messagesById[key.recordId]?.takeIf {
            it.category == CATEGORY_HISTORY && key.messageId == it.id
        }?.let(::archiveMessageRow)
        MaterialCategory.SUMMARY -> state.summaries[key.recordId]?.takeIf { key.messageId == null }?.let(::archiveSummaryRow)
        MaterialCategory.CHECKPOINT -> state.checkpoints[key.recordId]?.takeIf { key.messageId == null }?.let(::archiveCheckpointRow)
        MaterialCategory.TOOL_RESULT -> state.toolTraces[key.recordId]?.takeIf { key.messageId == null }?.let(::archiveToolRow)
        MaterialCategory.ATTACHMENT -> key.messageId?.let(state.messagesById::get)?.let { message ->
            message.attachments.firstOrNull { it.id == key.recordId }?.let { archiveAttachmentRow(message, it) }
        }
        else -> null
    }

    /**
     * Captures only the requested immutable rows under the session lock. Chat uses the existing
     * position tree and ID index. Other categories build a metadata-only index once, then update it
     * with the retained facts. No attachment or tool artifact is opened here.
     */
    internal suspend fun archiveWindow(
        session: String, category: MaterialCategory, cursor: MaterialArchiveCursor?, anchor: String?, limit: Int,
    ): SessionArchiveWindow? = withSession(session) { path ->
        val state = readState(path, session)
        if (cursor != null && (anchor != null || cursor.key.sessionId != session || cursor.key.category != category)) {
            return@withSession null
        }
        val index = if (category == MaterialCategory.CHAT) null else archiveIndex(state, session, category)
        fun chatMessage(key: MaterialArchiveKey): SessionHistoryMessage? =
            state.messagesById[key.recordId]?.takeIf {
                key.messageId == it.id && it.category == CATEGORY_HISTORY && it.isTranscriptMessage()
            }
        fun contains(key: MaterialArchiveKey): Boolean =
            if (index == null) chatMessage(key) != null else index.position(key) != null
        fun near(key: MaterialArchiveKey?, before: Boolean, count: Int): List<MaterialArchiveKey> {
            if (index != null) return index.near(key, before, count)
            val anchorPosition = key?.let(::chatMessage)?.position
            val messages = when {
                anchorPosition == null -> state.messagesByPosition.descendingMap()
                before -> state.messagesByPosition.headMap(anchorPosition, false).descendingMap()
                else -> state.messagesByPosition.tailMap(anchorPosition, false)
            }
            return messages.values.asSequence().filter { it.category == CATEGORY_HISTORY && it.isTranscriptMessage() }
                .take(count).map { MaterialArchiveKey(session, category, it.id, it.id) }.toList()
        }
        val pivot = when {
            cursor != null -> cursor.key.takeIf(::contains) ?: return@withSession null
            anchor != null -> {
                val message = state.messagesById[anchor]?.takeIf {
                    it.category == CATEGORY_HISTORY && it.isTranscriptMessage()
                }
                val key = when (category) {
                    MaterialCategory.CHAT -> message?.let { MaterialArchiveKey(session, category, it.id, it.id) }
                    MaterialCategory.ATTACHMENT -> message?.attachments?.firstOrNull()?.let {
                        MaterialArchiveKey(session, category, it.id, message.id)
                    }
                    else -> null
                }
                key?.takeIf(::contains) ?: return@withSession SessionArchiveWindow(emptyList(), false, false, false, 0)
            }
            else -> null
        }
        val keys: List<MaterialArchiveKey>
        val hasBefore: Boolean
        val hasAfter: Boolean
        val focus: Int
        when {
            anchor != null && pivot != null -> {
                val older = near(pivot, true, limit)
                val newer = near(pivot, false, limit)
                var left = minOf(limit / 2, older.size)
                val right = minOf(limit - 1 - left, newer.size)
                left = minOf(limit - 1 - right, older.size)
                keys = older.take(left).asReversed() + pivot + newer.take(right)
                hasBefore = older.size > left
                hasAfter = newer.size > right
                focus = left
            }
            cursor?.direction == MaterialPageDirection.AFTER -> {
                val newer = near(pivot, false, limit + 1)
                keys = newer.take(limit)
                hasBefore = true
                hasAfter = newer.size > limit
                focus = 0
            }
            else -> {
                val older = near(pivot, true, limit + 1)
                keys = older.take(limit).asReversed()
                hasBefore = older.size > limit
                hasAfter = cursor != null
                focus = (keys.size - 1).coerceAtLeast(0)
            }
        }
        SessionArchiveWindow(keys.mapNotNull { archiveRow(state, it) }, hasBefore, hasAfter, true, focus)
    }

    internal suspend fun archiveCounts(session: String): Map<MaterialCategory, Int> = withSession(session) { path ->
        val state = readState(path, session)
        state.archiveCounts ?: mapOf(
            MaterialCategory.CHAT to state.messagesByPosition.values.count { it.category == CATEGORY_HISTORY && it.isTranscriptMessage() },
            MaterialCategory.SUMMARY to state.summaries.size,
            MaterialCategory.CHECKPOINT to state.checkpoints.size,
            MaterialCategory.TOOL_RESULT to state.toolTraces.size,
            MaterialCategory.ATTACHMENT to archiveIndex(state, session, MaterialCategory.ATTACHMENT).size,
        ).also { state.archiveCounts = it }
    }

    private fun archiveIndex(state: SessionState, session: String, category: MaterialCategory): ArchiveKeyIndex =
        state.archiveIndexes.getOrPut(category) {
            val keys = if (category == MaterialCategory.ATTACHMENT) {
                state.messagesByPosition.values.asSequence().filter { it.category == CATEGORY_HISTORY && it.isTranscriptMessage() }
                    .flatMap { message -> message.attachments.asSequence().map { attachment ->
                        MaterialArchiveKey(session, category, attachment.id, message.id)
                    } }
            } else archiveRows(state, category).map { it.item.key }
            ArchiveKeyIndex().apply { keys.forEach(::append) }
        }

    private class ArchiveKeyIndex {
        private val keys = ArrayList<MaterialArchiveKey>()
        private val positions = HashMap<MaterialArchiveKey, Int>()
        val size: Int get() = keys.size
        fun position(key: MaterialArchiveKey): Int? = positions[key]
        fun append(key: MaterialArchiveKey) {
            if (key !in positions) {
                positions[key] = keys.size
                keys.add(key)
            }
        }
        fun near(key: MaterialArchiveKey?, before: Boolean, count: Int): List<MaterialArchiveKey> {
            val position = if (key == null) { if (before) keys.size else -1 } else positions[key] ?: return emptyList()
            val result = ArrayList<MaterialArchiveKey>(count)
            var i = position + if (before) -1 else 1
            while (i in keys.indices && result.size < count) {
                result.add(keys[i])
                i += if (before) -1 else 1
            }
            return result
        }
    }

    /** Writes a consistent local snapshot while holding only this session's history lock. */
    internal suspend fun archiveSnapshot(
        session: String, category: MaterialCategory, emit: suspend (SessionArchiveRow) -> Unit,
    ): Long {
        // Rows hold immutable facts. Slow provider or tool-result reads must not hold the history lock.
        val (rows, length) = withSession(session) { path ->
            val state = readState(path, session)
            archiveRows(state, category).toList() to if (Files.exists(path)) Files.size(path) else 0L
        }
        for (row in rows) emit(row)
        return length
    }

    private fun archiveRows(state: SessionState, category: MaterialCategory): Sequence<SessionArchiveRow> = when (category) {
        MaterialCategory.CHAT -> state.messagesByPosition.values.asSequence()
            .filter { it.category == CATEGORY_HISTORY }.map(::archiveMessageRow)
        MaterialCategory.SUMMARY -> state.summaries.values.asSequence().map(::archiveSummaryRow)
        MaterialCategory.CHECKPOINT -> state.checkpoints.values.asSequence().map(::archiveCheckpointRow)
        MaterialCategory.TOOL_RESULT -> state.toolTraces.values.asSequence().map(::archiveToolRow)
        MaterialCategory.ATTACHMENT -> state.messagesByPosition.values.asSequence()
            .flatMap { message -> message.attachments.asSequence().map { archiveAttachmentRow(message, it) } }
        else -> emptySequence()
    }

    private fun firstSessionId(path: java.nio.file.Path): String? {
        if (Files.size(path) == 0L) return null
        RandomAccessFile(path.toFile(), "r").use { file ->
            val firstLine = file.readLine() ?: return null
            val bytes = firstLine.toByteArray(StandardCharsets.ISO_8859_1)
            val text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
            val value = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("Session history contains a non-object record.")
            val sessionId = value.string("sessionId")
            if (sessionId.isBlank()) throw IOException("Session history contains an empty session ID.")
            return sessionId
        }
    }

    private suspend fun <T> withSession(sessionId: String, operation: suspend (java.nio.file.Path) -> T): T {
        require(sessionId.isNotBlank())
        val path = sessionPath(sessionId)
        return withPath(path) { operation(path) }
    }

    private suspend fun <T> withPath(path: java.nio.file.Path, operation: suspend () -> T): T {
        require(path.parent == root)
        return locks.computeIfAbsent(path.toString()) { Mutex() }.withLock {
            withContext(Dispatchers.IO) {
                ensureRoot()
                operation()
            }
        }
    }

    private fun readState(path: java.nio.file.Path, sessionId: String): SessionState {
        if (Files.isSymbolicLink(path)) throw IOException("Session history log is not a regular private file.")
        val currentLength = if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.size(path) else 0L
        val currentModified = if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
        } else {
            0L
        }
        val cacheKey = path.toString()
        stateCache[cacheKey]?.let { cached ->
            if (cached.fileLength == currentLength && cached.lastModifiedMillis == currentModified) return cached
        }

        val events = readEvents(path, sessionId)
        val messagesById = linkedMapOf<String, SessionHistoryMessage>()
        val messagesByPosition = TreeMap<SessionHistoryPosition, SessionHistoryMessage>()
        val turns = linkedMapOf<Long, TurnState>()
        val summaries = linkedMapOf<String, HistorySummary>()
        val checkpoints = linkedMapOf<String, SessionHistoryCheckpoint>()
        val toolTraces = linkedMapOf<String, SessionToolTraceStep>()
        for (event in events) {
            when (event.type) {
                EVENT_TOOL_TRACE -> {
                    val step = event.toolTrace ?: continue
                    toolTraces[step.id] = step
                }
                EVENT_MESSAGE -> {
                    val message = event.message ?: continue
                    val existingMessage = messagesById[message.id]
                    check(existingMessage == null || existingMessage.position == message.position) {
                        "A message ID cannot be reused at another history position."
                    }
                    val existingAtPosition = messagesByPosition[message.position]
                    check(existingAtPosition == null || existingAtPosition.id == message.id) {
                        "A history position cannot contain two messages."
                    }
                    messagesById[message.id] = message
                    messagesByPosition[message.position] = message
                }
                EVENT_TURN_STATE -> {
                    val turn = event.turnState ?: continue
                    turns[turn.turnSequence] = turn
                }
                EVENT_CHECKPOINT -> {
                    val checkpoint = event.checkpoint ?: continue
                    val existingCheckpoint = checkpoints[checkpoint.id]
                    check(existingCheckpoint == null || existingCheckpoint == checkpoint) {
                        "A checkpoint ID cannot be reused for a different boundary."
                    }
                    check(checkpoints.values.none {
                        it.id != checkpoint.id &&
                            (it.displayNumber == checkpoint.displayNumber || it.creationOrder == checkpoint.creationOrder)
                    }) { "Session history contains duplicate checkpoint ordering." }
                    checkpoints[checkpoint.id] = checkpoint
                }
                EVENT_SUMMARY_COMMIT -> {
                    event.replacedSummaryIds.forEach(summaries::remove)
                    event.summary?.let { summaries[it.id] = it }
                }
            }
        }
        val state = SessionState(
            messagesById = messagesById,
            messagesByPosition = messagesByPosition,
            turnStates = turns,
            summaries = summaries,
            checkpoints = checkpoints,
            toolTraces = toolTraces,
            fileLength = 0L,
            lastModifiedMillis = 0L,
        )
        refreshStateMetadata(path, state)
        stateCache[cacheKey] = state
        return state
    }

    private fun readEvents(path: java.nio.file.Path, expectedSessionId: String): List<StoredEvent> {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Session history log is not a regular private file.")
        }
        repairTail(path)
        val result = mutableListOf<StoredEvent>()
        RandomAccessFile(path.toFile(), "r").use { file ->
            while (file.filePointer < file.length()) {
                val line = file.readLine() ?: break
                if (line.isEmpty()) throw IOException("Session history contains an empty record.")
                val bytes = line.toByteArray(StandardCharsets.ISO_8859_1)
                val text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
                val value = json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("Session history contains a non-object record.")
                val version = value.long("version")
                if (version != FORMAT_VERSION.toLong()) throw IOException("Unsupported session history record version.")
                val sessionId = value.string("sessionId")
                if (sessionId != expectedSessionId) throw IOException("Session history contains a different session ID.")
                result += parseEvent(bytes, value, sessionId)
            }
        }
        return result
    }

    private fun parseEvent(bytes: ByteArray, value: JsonObject, sessionId: String): StoredEvent {
        val type = value.string("type")
        return when (type) {
            EVENT_MESSAGE -> StoredEvent(
                bytes = bytes,
                type = type,
                turnSequence = value.long("turnSequence"),
                message = value.toMessage(sessionId),
            )
            EVENT_TOOL_TRACE -> {
                val step = SessionToolTraceStep(
                    sessionId = sessionId,
                    turnSequence = value.long("turnSequence"),
                    id = value.string("id"),
                    executionId = value.string("executionId"),
                    attemptId = value.string("attemptId"),
                    stepOrdinal = value.int("stepOrdinal"),
                    callOrdinal = value.int("callOrdinal"),
                    toolName = value.string("toolName"),
                    state = value.string("state"),
                    createdAt = value.long("createdAt"),
                    argumentsSummary = value.optionalString("argumentsSummary"),
                    resultSummary = value.optionalString("resultSummary"),
                    artifactRefId = value.optionalString("artifactRefId"),
                )
                StoredEvent(bytes, type, step.turnSequence, toolTrace = step)
            }
            EVENT_TURN_STATE -> {
                val sequence = value.long("turnSequence")
                StoredEvent(
                    bytes = bytes,
                    type = type,
                    turnSequence = sequence,
                    turnState = TurnState(
                        turnSequence = sequence,
                        status = value.string("status"),
                        successfulSilence = value.boolean("successfulSilence"),
                        answeredInputTurnSequences = value["answeredInputTurnSequences"]?.let { element ->
                            val values = element as? JsonArray
                                ?: throw IOException("Session history has an invalid answered input turn list.")
                            values.mapTo(sortedSetOf<Long>()) { value ->
                                (value as? JsonPrimitive)?.longOrNull
                                    ?: throw IOException("Session history has an invalid answered input turn sequence.")
                            }
                        }.orEmpty(),
                    ),
                )
            }
            EVENT_SUMMARY_COMMIT -> {
                val summary = HistorySummary(
                    id = value.string("summaryId"),
                    sessionId = sessionId,
                    fromTurnInclusive = value.long("fromTurnInclusive"),
                    toTurnInclusive = value.long("toTurnInclusive"),
                    text = value.string("text"),
                    visibilityScopeId = value.optionalString("visibilityScopeId"),
                )
                val replaced = value.array("replacesSummaryIds").map { element ->
                    (element as? JsonPrimitive)?.contentOrNull
                        ?: throw IOException("Session history has an invalid summary replacement ID.")
                }
                StoredEvent(
                    bytes = bytes,
                    type = type,
                    turnSequence = summary.toTurnInclusive,
                    summary = summary,
                    replacedSummaryIds = replaced,
                )
            }
            EVENT_CHECKPOINT -> {
                val checkpoint = SessionHistoryCheckpoint(
                    id = value.string("checkpointId"),
                    sessionId = sessionId,
                    displayNumber = value.int("displayNumber"),
                    boundaryTurnSequence = value.long("boundaryTurnSequence"),
                    creationOrder = value.long("creationOrder"),
                    createdAtEpochMillis = value.long("createdAtEpochMillis"),
                )
                StoredEvent(
                    bytes = bytes,
                    type = type,
                    turnSequence = checkpoint.boundaryTurnSequence,
                    checkpoint = checkpoint,
                )
            }
            else -> StoredEvent(bytes, type, value.optionalLong("turnSequence"))
        }
    }

    private fun appendEvent(path: java.nio.file.Path, value: JsonObject) {
        val encoded = (value.toString() + "\n").toByteArray(StandardCharsets.UTF_8)
        val parent = path.parent ?: throw IOException("Session history log has no parent directory.")
        if (Files.isSymbolicLink(parent) || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Session history directory is not private.")
        }
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
            (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Session history log is not a regular private file.")
        }
        FileChannel.open(
            path,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND,
            LinkOption.NOFOLLOW_LINKS,
        ).use { channel ->
            writeFully(channel, ByteBuffer.wrap(encoded))
            channel.force(true)
        }
    }

    private fun writeFully(channel: WritableByteChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            channel.write(buffer)
        }
    }

    private fun refreshStateMetadata(path: java.nio.file.Path, state: SessionState) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            state.fileLength = 0L
            state.lastModifiedMillis = 0L
            return
        }
        state.fileLength = Files.size(path)
        state.lastModifiedMillis = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
    }

    private fun replaceEvents(path: java.nio.file.Path, events: List<StoredEvent>) {
        Files.createDirectories(path.parent)
        val temporary = path.resolveSibling("${path.fileName}.tmp-${UUID.randomUUID()}")
        try {
            Files.newByteChannel(
                temporary,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            ).use { channel ->
                for (event in events) {
                    writeFully(channel, ByteBuffer.wrap(event.bytes))
                    writeFully(channel, ByteBuffer.wrap(byteArrayOf(LINE_FEED)))
                }
                (channel as? java.nio.channels.FileChannel)?.force(true)
            }
            if (Files.isSymbolicLink(path)) throw IOException("Session history log is not a regular private file.")
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun repairTail(path: java.nio.file.Path) {
        RandomAccessFile(path.toFile(), "rw").use { file ->
            var length = file.length()
            if (length == 0L) return
            file.seek(length - 1)
            if (file.readByte().toInt() == LINE_FEED.toInt()) return
            var position = length - 1
            while (position >= 0) {
                file.seek(position)
                if (file.readByte().toInt() == LINE_FEED.toInt()) {
                    file.setLength(position + 1)
                    file.fd.sync()
                    return
                }
                position -= 1
            }
            file.setLength(0)
            file.fd.sync()
        }
    }

    private fun ensureRoot() {
        Files.createDirectories(root)
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Session history root is not a private directory.")
        }
    }

    private fun sessionPath(sessionId: String): java.nio.file.Path {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sessionId.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        return root.resolve("$digest.jsonl")
    }

    private fun SessionHistoryMessage.toEvent(): JsonObject = buildJsonObject {
        put("version", FORMAT_VERSION)
        put("type", EVENT_MESSAGE)
        put("sessionId", sessionId)
        put("messageId", id)
        put("turnSequence", turnSequence)
        put("messageIndex", messageIndex)
        put("role", role)
        put("category", category)
        put("text", text)
        put("createdAtEpochMillis", createdAtEpochMillis)
        displayedAtEpochMillis?.let { put("displayedAtEpochMillis", it) }
        status?.let { put("status", it) }
        author?.let { put("author", it) }
        scheduledTaskId?.let { put("scheduledTaskId", it) }
        normalizedMessageJson?.let { put("normalizedMessageJson", it) }
        visibilityScopeId?.let { put("visibilityScopeId", it) }
        put("historyVisible", historyVisible)
        put("attachments", buildJsonArray {
            attachments.forEach { attachment ->
                add(
                    buildJsonObject {
                        put("id", attachment.id)
                        put("privatePath", attachment.privatePath)
                        put("mediaType", attachment.mediaType)
                        put("byteSize", attachment.byteSize)
                    },
                )
            }
        })
    }

    private fun JsonObject.toMessage(sessionId: String): SessionHistoryMessage = SessionHistoryMessage(
        id = string("messageId"),
        sessionId = sessionId,
        turnSequence = long("turnSequence"),
        messageIndex = int("messageIndex"),
        role = string("role"),
        category = string("category"),
        text = string("text"),
        createdAtEpochMillis = long("createdAtEpochMillis"),
        displayedAtEpochMillis = optionalLong("displayedAtEpochMillis"),
        status = optionalString("status"),
        author = optionalString("author"),
        scheduledTaskId = optionalString("scheduledTaskId"),
        normalizedMessageJson = optionalString("normalizedMessageJson"),
        historyVisible = optionalBoolean("historyVisible") ?: true,
        visibilityScopeId = optionalString("visibilityScopeId"),
        attachments = array("attachments").map { element ->
            val attachment = element as? JsonObject ?: throw IOException("Session history has an invalid attachment.")
            SessionHistoryAttachment(
                id = attachment.string("id"),
                privatePath = attachment.string("privatePath"),
                mediaType = attachment.string("mediaType"),
                byteSize = attachment.long("byteSize"),
            )
        },
    )

    private fun SessionHistoryMessage.toHistoryRecord(turnState: TurnState?): HistoryRecord {
        val statusValue = if (role == ROLE_USER) null else status ?: turnState?.status
        val historyStatus = when (statusValue) {
            TURN_STATUS_STOPPED -> HistoryMessageStatus.STOPPED
            TURN_STATUS_INTERRUPTED,
            TURN_STATUS_FAILED,
            TURN_STATUS_TIMED_OUT,
            TURN_STATUS_CONTEXT_LIMIT,
            TURN_STATUS_OUTPUT_LIMIT -> HistoryMessageStatus.INTERRUPTED
            else -> HistoryMessageStatus.COMPLETE
        }
        return HistoryRecord(
            messageId = id,
            turnSequence = turnSequence,
            messageIndex = messageIndex,
            role = if (role == ROLE_USER) HistoryRole.USER else HistoryRole.ASSISTANT,
            text = text,
            status = historyStatus,
            visibilityScopeId = visibilityScopeId,
            successfulSilence = role == ROLE_USER && turnState?.let {
                it.status == TURN_STATUS_COMPLETED && it.successfulSilence
            } == true,
        )
    }

    private fun validAnsweredInputReplies(state: SessionState): Map<Long, Long> {
        val historyMessages = state.messagesByPosition.values.filter {
            it.category == CATEGORY_HISTORY && it.historyVisible
        }
        val visibleUserTurns = historyMessages.asSequence()
            .filter { it.role == ROLE_USER }
            .mapTo(hashSetOf(), SessionHistoryMessage::turnSequence)
        val replyTurnsWithHistory = historyMessages.asSequence()
            .filter {
                it.role == ROLE_ASSISTANT && it.text.isNotBlank() &&
                    (it.status == null || it.status == TURN_STATUS_COMPLETED)
            }
            .mapTo(hashSetOf(), SessionHistoryMessage::turnSequence)
        val result = linkedMapOf<Long, Long>()
        state.turnStates.values
            .asSequence()
            .filter { it.status == TURN_STATUS_COMPLETED && !it.successfulSilence }
            .filter { it.turnSequence in replyTurnsWithHistory }
            .sortedBy(TurnState::turnSequence)
            .forEach { reply ->
                reply.answeredInputTurnSequences
                    .asSequence()
                    .filter { inputSequence ->
                        inputSequence < reply.turnSequence &&
                            inputSequence in visibleUserTurns &&
                            state.turnStates[inputSequence]?.status?.let { it in COVERABLE_INPUT_TURN_STATUSES } == true
                    }
                    .forEach { inputSequence -> result.putIfAbsent(inputSequence, reply.turnSequence) }
            }
        return result
    }

    private fun SessionHistoryMessage.isTranscriptMessage(): Boolean =
        historyVisible && !(category == CATEGORY_SCHEDULED_TASK && role == ROLE_USER)

    private fun tailTranscriptPage(state: SessionState, pageSize: Int): SessionHistoryTranscriptPage {
        val tail = state.messagesByPosition.descendingMap().values.asSequence()
            .filter { it.isTranscriptMessage() }
            .take(pageSize + 1)
            .toList()
        return SessionHistoryTranscriptPage(
            messages = tail.take(pageSize).asReversed(),
            hasMore = tail.size > pageSize,
        )
    }

    private fun HistoryCursor.position() = SessionHistoryPosition(turnSequence, messageIndex)

    private fun estimateTokens(text: String): Int =
        ((text.codePointCount(0, text.length) + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN).coerceAtLeast(1)

    private fun String.takeCodePoints(count: Int): String {
        if (count <= 0) return ""
        val codePoints = codePoints().limit(count.toLong()).toArray()
        return buildString { codePoints.forEach(::appendCodePoint) }
    }

    private data class TurnState(
        val turnSequence: Long,
        val status: String,
        val successfulSilence: Boolean,
        val answeredInputTurnSequences: Set<Long> = emptySet(),
    )

    private data class SessionState(
        val messagesById: MutableMap<String, SessionHistoryMessage>,
        val messagesByPosition: NavigableMap<SessionHistoryPosition, SessionHistoryMessage>,
        val turnStates: MutableMap<Long, TurnState>,
        val summaries: MutableMap<String, HistorySummary>,
        val checkpoints: MutableMap<String, SessionHistoryCheckpoint>,
        val toolTraces: MutableMap<String, SessionToolTraceStep>,
        var fileLength: Long,
        var lastModifiedMillis: Long,
        val archiveIndexes: MutableMap<MaterialCategory, ArchiveKeyIndex> = mutableMapOf(),
        var archiveCounts: Map<MaterialCategory, Int>? = null,
    )

    private data class StoredEvent(
        val bytes: ByteArray,
        val type: String,
        val turnSequence: Long?,
        val message: SessionHistoryMessage? = null,
        val turnState: TurnState? = null,
        val summary: HistorySummary? = null,
        val replacedSummaryIds: List<String> = emptyList(),
        val checkpoint: SessionHistoryCheckpoint? = null,
        val toolTrace: SessionToolTraceStep? = null,
    )

    private companion object {
        const val FORMAT_VERSION = 1
        const val EVENT_TOOL_TRACE = "tool_trace"
        const val EVENT_MESSAGE = "message"
        const val EVENT_TURN_STATE = "turn_state"
        const val EVENT_SUMMARY_COMMIT = "summary_commit"
        const val EVENT_CHECKPOINT = "checkpoint"
        const val LINE_FEED: Byte = 0x0a
        const val CHARS_PER_TOKEN = 4
        const val CATEGORY_HISTORY = "HISTORY"
        const val CATEGORY_SCHEDULED_TASK = "SCHEDULED_TASK"
        const val ROLE_USER = "USER"
        const val ROLE_ASSISTANT = "ASSISTANT"
        const val TURN_STATUS_COMPLETED = "COMPLETED"
        const val TURN_STATUS_STOPPED = "STOPPED"
        const val TURN_STATUS_INTERRUPTED = "INTERRUPTED"
        const val TURN_STATUS_FAILED = "FAILED"
        const val TURN_STATUS_TIMED_OUT = "TIMED_OUT"
        const val TURN_STATUS_CONTEXT_LIMIT = "CONTEXT_LIMIT"
        const val TURN_STATUS_OUTPUT_LIMIT = "OUTPUT_LIMIT"
        val COVERABLE_INPUT_TURN_STATUSES = setOf(
            TURN_STATUS_INTERRUPTED,
            TURN_STATUS_FAILED,
            TURN_STATUS_TIMED_OUT,
            TURN_STATUS_CONTEXT_LIMIT,
            TURN_STATUS_OUTPUT_LIMIT,
            TURN_STATUS_STOPPED,
        )
        val sessionLocks = ConcurrentHashMap<String, Mutex>()

    }
}

internal data class SessionHistoryMessage(
    val id: String,
    val sessionId: String,
    val turnSequence: Long,
    val messageIndex: Int,
    val role: String,
    val category: String,
    val text: String,
    val createdAtEpochMillis: Long,
    val status: String? = null,
    val author: String? = null,
    val scheduledTaskId: String? = null,
    val historyVisible: Boolean = true,
    val attachments: List<SessionHistoryAttachment> = emptyList(),
    val displayedAtEpochMillis: Long? = null,
    val visibilityScopeId: String? = null,
    val normalizedMessageJson: String? = null,
) {
    val position: SessionHistoryPosition
        get() = SessionHistoryPosition(turnSequence, messageIndex)

    fun hasSameIdentityAndPayload(other: SessionHistoryMessage): Boolean =
        id == other.id &&
            sessionId == other.sessionId &&
            turnSequence == other.turnSequence &&
            messageIndex == other.messageIndex &&
            role == other.role &&
            category == other.category &&
            text == other.text &&
            createdAtEpochMillis == other.createdAtEpochMillis &&
            author == other.author &&
            scheduledTaskId == other.scheduledTaskId &&
            visibilityScopeId == other.visibilityScopeId &&
            normalizedMessageJson == other.normalizedMessageJson &&
            attachments == other.attachments
}

internal data class SessionHistoryPosition(val turnSequence: Long, val messageIndex: Int) : Comparable<SessionHistoryPosition> {
    override fun compareTo(other: SessionHistoryPosition): Int =
        compareValuesBy(this, other, SessionHistoryPosition::turnSequence, SessionHistoryPosition::messageIndex)
}

internal data class SessionHistoryTranscriptWindow(
    val messages: List<SessionHistoryMessage>,
    val hasBefore: Boolean,
    val hasAfter: Boolean,
)

internal data class SessionHistoryTranscriptPage(
    val messages: List<SessionHistoryMessage>,
    val hasMore: Boolean,
    val anchorFound: Boolean = true,
)

internal data class SessionHistoryAttachment(
    val id: String,
    val privatePath: String,
    val mediaType: String,
    val byteSize: Long,
)

internal data class SessionHistoryCheckpoint(
    val id: String,
    val sessionId: String,
    val displayNumber: Int,
    val boundaryTurnSequence: Long,
    val creationOrder: Long,
    val createdAtEpochMillis: Long,
)

private fun JsonObject.string(key: String): String =
    this[key]?.jsonPrimitiveOrNull()?.contentOrNull ?: throw IOException("Session history is missing $key.")

private fun JsonObject.optionalString(key: String): String? = this[key]?.jsonPrimitiveOrNull()?.contentOrNull

private fun JsonObject.long(key: String): Long =
    this[key]?.jsonPrimitiveOrNull()?.longOrNull ?: throw IOException("Session history has an invalid $key.")

private fun JsonObject.optionalLong(key: String): Long? = this[key]?.jsonPrimitiveOrNull()?.longOrNull

private fun JsonObject.int(key: String): Int =
    long(key).takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        ?: throw IOException("Session history has an invalid $key.")

private fun JsonObject.boolean(key: String): Boolean =
    this[key]?.jsonPrimitiveOrNull()?.booleanOrNull ?: throw IOException("Session history has an invalid $key.")

private fun JsonObject.optionalBoolean(key: String): Boolean? = this[key]?.jsonPrimitiveOrNull()?.booleanOrNull

private fun JsonObject.array(key: String): List<JsonElement> =
    this[key] as? JsonArray ?: throw IOException("Session history has an invalid $key.")

private fun JsonElement.jsonPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

/** Host-owned, bounded tool trace projection. No raw arguments or result bodies are stored. */
internal data class SessionToolTraceStep(
    val sessionId: String,
    val turnSequence: Long,
    val id: String,
    val executionId: String,
    val attemptId: String,
    val stepOrdinal: Int,
    val callOrdinal: Int,
    val toolName: String,
    val state: String,
    val createdAt: Long,
    val argumentsSummary: String? = null,
    val resultSummary: String? = null,
    val artifactRefId: String? = null,
)
