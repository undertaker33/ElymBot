package com.elymbot.core.contract

/** Optional capabilities. Older independently installed plugins need not implement them. */
interface ScheduledPlatformReadingHandle : PluginHandle {
    val scheduledReadingToolId: String
    val scheduledMentionToolId: String? get() = null
    fun requiredScheduledReadTools(source: ScheduledReadingSource): Set<String>
    suspend fun readScheduledPosts(request: ScheduledPlatformReadRequest): ScheduledPlatformReadResult
    suspend fun mentionScheduledPost(request: ScheduledPlatformMentionRequest): PlatformDeliveryResult
    suspend fun scheduledReadingSections(accountId: String): ScheduledReadingSections = ScheduledReadingSections(emptyList(), false)
}

sealed interface ScheduledReadingSource {
    data class Search(val theme: String, val tag: String? = null) : ScheduledReadingSource
    data class Section(val name: String) : ScheduledReadingSource
    data class Author(val profileUrl: String) : ScheduledReadingSource
}

data class ScheduledPlatformReadRequest(
    val installationIdentity: ToolInstallationIdentity,
    val accountId: String,
    val source: ScheduledReadingSource,
    val excludedPostIds: Set<String>,
    val limit: Int,
)

data class ScheduledPlatformPost(val id: String, val url: String, val title: String, val body: String)
enum class ScheduledPlatformReadStatus { COMPLETE, INSUFFICIENT, FAILED }

data class ScheduledPlatformReadResult(
    val posts: List<ScheduledPlatformPost>,
    val available: Boolean,
    val status: ScheduledPlatformReadStatus = if (available) ScheduledPlatformReadStatus.COMPLETE else ScheduledPlatformReadStatus.FAILED,
    /** On failure only the count of verified, fully read posts may be returned. */
    val verifiedReadCount: Int = posts.size,
)
data class ScheduledReadingSections(val names: List<String>, val complete: Boolean)
data class ScheduledPlatformMentionRequest(
    val installationIdentity: ToolInstallationIdentity,
    val accountId: String,
    val postId: String,
    val postUrl: String,
    val mentionAccountId: String,
    val operationId: String,
)

enum class ScheduledReadingKind { DAILY_BROWSING, DELEGATION }

sealed interface ScheduledReadingDelivery {
    data object None : ScheduledReadingDelivery
    data object AppLink : ScheduledReadingDelivery
    data class PublicMention(val accountId: String, val writeGrant: ScheduledTaskToolGrant) : ScheduledReadingDelivery
}

data class ScheduledTaskReadingPlan(
    val kind: ScheduledReadingKind,
    val readGrant: ScheduledTaskToolGrant,
    val source: ScheduledReadingSource,
    val postsPerRun: Int,
    val delivery: ScheduledReadingDelivery = ScheduledReadingDelivery.None,
)

/** Optional extension keeps the original task and draft ABI intact for installed plugins. */
interface ScheduledTasksReadingHandle : PluginHandle {
    suspend fun pendingReadingPlan(confirmationId: String): ScheduledTaskReadingPlan?
    suspend fun pendingReadingPlans(): Map<String, ScheduledTaskReadingPlan>
    suspend fun discardReadingConfirmation(confirmationId: String)
    suspend fun readingPlans(activeIdentity: ToolInstallationIdentity): Map<String, ScheduledTaskReadingPlan>
    suspend fun requestReadingAction(
        access: ScheduledTaskAccessContext,
        requestId: String,
        action: ScheduledTaskAction,
        plan: ScheduledTaskReadingPlan,
    ): ScheduledTaskActionResult
    suspend fun readingRunCounts(activeIdentity: ToolInstallationIdentity): Map<String, ScheduledReadingRunCounts>
    suspend fun readingRun(activeIdentity: ToolInstallationIdentity, taskId: String, runId: String): ScheduledReadingRunState?
    suspend fun recordReadingPosts(
        activeIdentity: ToolInstallationIdentity,
        taskId: String,
        runId: String,
        postIds: Set<String>,
        matchedPostIds: Set<String>?,
        counts: ScheduledReadingRunCounts,
    ): Boolean
    suspend fun claimReadingNotifications(
        activeIdentity: ToolInstallationIdentity, taskId: String, runId: String, postIds: Set<String>,
    ): ScheduledReadingNotificationClaim
    suspend fun releaseReadingNotifications(
        activeIdentity: ToolInstallationIdentity, taskId: String, runId: String, postIds: Set<String>,
    )
}

sealed interface ScheduledReadingNotificationClaim {
    /** An empty set means all requested posts were already claimed or delivered. */
    data class Claimed(val postIds: Set<String>) : ScheduledReadingNotificationClaim
    data object Unavailable : ScheduledReadingNotificationClaim
    data object StorageFailed : ScheduledReadingNotificationClaim
}

data class ScheduledReadingRunState(val plan: ScheduledTaskReadingPlan, val excludedPostIds: Set<String>)

enum class ScheduledReadingRunStatus { COMPLETE, INSUFFICIENT, READ_FAILED, SELECTION_FAILED, SUMMARY_FAILED }

data class ScheduledReadingRunCounts(
    val readCount: Int,
    val matchCount: Int?,
    val status: ScheduledReadingRunStatus = ScheduledReadingRunStatus.COMPLETE,
    val summary: String? = null,
)
