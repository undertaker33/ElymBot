package com.elymbot.core.contract

import java.io.IOException

/** Limits applied to tool results before they are sent back to the model. */
data class ToolResultPolicy(
    val inlineThresholdBytes: Int = DEFAULT_INLINE_THRESHOLD_BYTES,
    val previewLimitBytes: Int = DEFAULT_PREVIEW_LIMIT_BYTES,
    val singleResultHardCapBytes: Int = DEFAULT_SINGLE_RESULT_HARD_CAP_BYTES,
    val sessionQuotaBytes: Long = DEFAULT_SESSION_QUOTA_BYTES,
    val readPageLimitBytes: Int = DEFAULT_READ_PAGE_LIMIT_BYTES,
) {
    init {
        require(inlineThresholdBytes >= 0)
        require(previewLimitBytes >= 0)
        require(singleResultHardCapBytes >= inlineThresholdBytes)
        require(sessionQuotaBytes >= 0)
        require(readPageLimitBytes > 0)
    }

    companion object {
        const val DEFAULT_INLINE_THRESHOLD_BYTES = 8 * 1024
        const val DEFAULT_PREVIEW_LIMIT_BYTES = 2 * 1024
        const val DEFAULT_SINGLE_RESULT_HARD_CAP_BYTES = 1024 * 1024
        const val DEFAULT_SESSION_QUOTA_BYTES = 8L * 1024 * 1024
        const val DEFAULT_READ_PAGE_LIMIT_BYTES = 64 * 1024
    }
}

/** Opaque identifier and integrity metadata returned by a host-owned result store. */
data class ToolResultReference(
    val ref: String,
    val sessionId: String,
    val sizeBytes: Long,
    val sha256: String,
)

/** A UTF-8 page read from a result store. Offsets are byte offsets. */
data class ToolResultPage(
    val ref: String,
    val content: String,
    val offset: Long,
    val nextOffset: Long,
    val totalBytes: Long,
    val sha256: String,
    val eof: Boolean,
)

/** Host persistence for complete tool output that is too large to inline. */
interface ToolResultStore {
    suspend fun persist(sessionId: String, content: String): ToolResultReference

    /** Associates a result with its originating turn when the host supports rollback. */
    suspend fun persist(sessionId: String, turnSequence: Long, content: String): ToolResultReference =
        persist(sessionId, content)

    suspend fun readPage(
        sessionId: String,
        ref: String,
        offset: Long,
        limitBytes: Int,
    ): ToolResultPage
}

enum class ToolResultStoreErrorCode {
    RESULT_TOO_LARGE,
    SESSION_QUOTA_EXCEEDED,
    NOT_FOUND,
    INVALID_REFERENCE,
    INVALID_OFFSET,
    INTEGRITY_FAILURE,
    STORAGE_UNAVAILABLE,
    INVALID_CONTENT,
}

/** Typed store failures prevent callers from treating arbitrary I/O as quota exhaustion. */
class ToolResultStoreException(
    val code: ToolResultStoreErrorCode,
    cause: Throwable? = null,
) : IOException("Tool result store operation failed: $code", cause)

enum class ToolResultPersistenceStatus {
    INLINE,
    EXTERNALIZED,
    FAILED,
}

/** A bounded model-facing result plus persistence outcome; it never carries the full source text. */
data class ToolResultMaterialization(
    val modelResult: ToolExecutionResult,
    val persistenceStatus: ToolResultPersistenceStatus,
    val reference: ToolResultReference? = null,
    val failureCode: ToolResultStoreErrorCode? = null,
)

fun interface ToolResultMaterializer {
    suspend fun materialize(
        context: ToolExecutionContext,
        result: ToolExecutionResult,
    ): ToolResultMaterialization
}

/** App and Core share the exact reference grammar used by the host result store. */
object ToolResultReferences {
    const val REF_PATTERN = "[0-9a-f]{32}"
    private val pattern = Regex(REF_PATTERN)

    fun isValid(ref: String): Boolean = pattern.matches(ref)
}
