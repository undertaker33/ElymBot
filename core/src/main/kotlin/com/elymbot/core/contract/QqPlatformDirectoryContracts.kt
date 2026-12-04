package com.elymbot.core.contract

/** A locally observed QQ identity that the App may show when editing policy. */
data class QqDirectoryEntry(
    val id: String,
    val name: String?,
)

sealed interface QqDirectoryResult {
    data class Available(val entries: List<QqDirectoryEntry>) : QqDirectoryResult

    data class Failed(val reason: QqDirectoryFailure) : QqDirectoryResult
}

enum class QqDirectoryFailure {
    NOT_CONNECTED,
    UNSUPPORTED,
    QUERY_FAILED,
}

/** Optional observation sink supplied through the active platform's inbound sink. */
fun interface QqInboundCandidateObservationSink {
    suspend fun observe(observation: QqInboundCandidateObservation)
}

/** Identity metadata from a valid inbound event; message content is deliberately excluded. */
data class QqInboundCandidateObservation(
    val accountId: String,
    val sender: QqDirectoryEntry,
    /** Present for group events; the App can record both the group and this group's member. */
    val group: QqDirectoryEntry? = null,
)
