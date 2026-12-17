package com.elymbot.core.contract

enum class HistoryDirection {
    OLDEST_TO_NEWEST,
    NEWEST_TO_OLDEST,
}

enum class HistoryMessageStatus {
    COMPLETE,
    STOPPED,
    INTERRUPTED,
}

enum class HistoryRole {
    USER,
    ASSISTANT,
}

data class HistoryTurnRange(
    val fromTurnInclusive: Long,
    val toTurnInclusive: Long,
) {
    init {
        require(fromTurnInclusive <= toTurnInclusive)
    }
}

/** A message position used to continue a page without requiring contiguous turn numbers. */
data class HistoryCursor(
    val turnSequence: Long,
    val messageIndex: Int,
)

data class HistoryReadRequest(
    val sessionId: String,
    val upperBoundExclusive: Long,
    val turnRange: HistoryTurnRange? = null,
    val direction: HistoryDirection = HistoryDirection.NEWEST_TO_OLDEST,
    val cursor: HistoryCursor? = null,
    val pageSize: Int,
    val tokenBudget: Int,
    /** Null requests normal session history; otherwise return only this public scope. */
    val visibilityScopeId: String? = null,
)

data class HistoryRecord(
    val messageId: String,
    val turnSequence: Long,
    val messageIndex: Int,
    val role: HistoryRole,
    val text: String,
    val status: HistoryMessageStatus,
    val truncated: Boolean = false,
    /** Host supplied marker for a successfully completed silent turn's user input. */
    val successfulSilence: Boolean = false,
    /** Reply turn that explicitly covered this failed input during a successful aggregate retry. */
    val answeredByReplyTurnSequence: Long? = null,
    val visibilityScopeId: String? = null,
)

data class HistoryReadPage(
    /** Records are returned in chronological order within each page. */
    val records: List<HistoryRecord>,
    /** Exclusive continuation position in the requested direction. */
    val continuation: HistoryCursor?,
    val hasMore: Boolean,
)

/** Reads only retained messages from the supplied session and turn window. */
fun interface HistoryReader {
    suspend fun read(request: HistoryReadRequest): HistoryReadPage
}

/** Optional host capability. Reauthorize the locator against the current execution on every read. */
interface AuthorizedHistoryImageReader : HistoryReader {
    suspend fun readAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image?
}

/** Public image reads require explicit host support for scope validation. */
interface AuthorizedPublicHistoryImageReader : AuthorizedHistoryImageReader {
    suspend fun readPublicAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image?
}

/** A locator is an opaque host-issued token, never a filesystem path or a session selector. */
data class HistoryImageReadRequest(
    val executionKey: AgentExecutionKey,
    val historyUpperBoundExclusive: Long,
    val locator: String,
    val visibilityScopeId: String? = null,
)

data class HistorySummary(
    val id: String,
    val sessionId: String,
    val fromTurnInclusive: Long,
    val toTurnInclusive: Long,
    val text: String,
    val visibilityScopeId: String? = null,
)

data class HistorySummaryCandidate(
    val sessionId: String,
    val fromTurnInclusive: Long,
    val toTurnInclusive: Long,
    val text: String,
    /** Existing summaries wholly covered by this candidate and atomically replaced. */
    val replacesSummaryIds: Set<String> = emptySet(),
    val visibilityScopeId: String? = null,
)

sealed interface SummaryCommitResult {
    data class Committed(val summary: HistorySummary) : SummaryCommitResult

    data object RejectedStaleCoverage : SummaryCommitResult

    data object RejectedOverlap : SummaryCommitResult
}

/**
 * Stores summaries independently of raw messages. Commit must verify the candidate
 * range against retained history, replace only the explicitly listed summaries
 * wholly covered by the candidate, and reject overlap with any unlisted summary.
 * The raw history is never modified or replaced.
 */
interface HistorySummaryStore {
    suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary>

    suspend fun commit(candidate: HistorySummaryCandidate): SummaryCommitResult
}

/**
 * Optional host storage for independently isolated public summaries. Both operations must
 * constrain reads, replacements, overlap checks and writes to the exact visibility scope.
 * Implementations without this capability never receive a public commit.
 */
interface ScopedHistorySummaryStore : HistorySummaryStore {
    suspend fun readScoped(sessionId: String, upperBoundExclusive: Long, visibilityScopeId: String): List<HistorySummary>

    /** Reject a missing scope or replacements belonging to another scope. */
    suspend fun commitScoped(candidate: HistorySummaryCandidate): SummaryCommitResult
}
