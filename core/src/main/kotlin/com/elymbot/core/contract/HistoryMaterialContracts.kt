package com.elymbot.core.contract

/** Host-projected session metadata. The host includes only sessions visible to this invocation. */
data class HistoryMaterialSession(val id: String, val title: String?)

/** An attachment is addressed by its original message as well as its session. */
data class HistoryAttachmentKey(val sessionId: String, val messageId: String, val attachmentId: String, val page: Int? = null)

data class HistoryAttachmentInfo(val id: String, val mediaType: String, val byteSize: Long)

data class HistoryMaterialPage(
    val page: HistoryReadPage,
    val upperBoundExclusive: Long,
    val attachments: Map<String, List<HistoryAttachmentInfo>> = emptyMap(),
    val attachmentCounts: Map<String, Int> = emptyMap(),
)

data class HistoryAttachmentPage(val items: List<HistoryAttachmentInfo>, val nextOffset: Int?)

/** Optional capability. Every method rechecks the live execution and effective history visibility. */
interface AuthorizedHistoryMaterialReader : HistoryReader {
    suspend fun listHistorySessions(context: ToolExecutionContext): List<HistoryMaterialSession>

    /** A null result means the target is unavailable or unauthorized. */
    suspend fun readHistoryMaterial(context: ToolExecutionContext, request: HistoryReadRequest): HistoryMaterialPage?

    suspend fun listHistoryAttachments(
        context: ToolExecutionContext, sessionId: String, messageId: String, offset: Int, limit: Int,
    ): HistoryAttachmentPage?

    /** Returns bounded UTF-8 text or image bytes for this exact, currently visible attachment. */
    suspend fun readHistoryAttachment(context: ToolExecutionContext, key: HistoryAttachmentKey): ModelContentPart?
}
