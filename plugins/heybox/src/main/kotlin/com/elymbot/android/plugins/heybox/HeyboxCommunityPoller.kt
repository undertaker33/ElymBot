package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal enum class HeyboxNotificationAction { MENTION, DIRECT_REPLY, IGNORE }

/** The notification category and the exact comment must agree about a mention. */
internal fun heyboxNotificationAction(
    tab: String, account: String, comment: HeyboxComment, parent: HeyboxComment?,
): HeyboxNotificationAction = when {
    comment.authorUrl?.substringAfterLast('/') == account -> HeyboxNotificationAction.IGNORE
    tab == "at" && account in comment.mentionedAccounts -> HeyboxNotificationAction.MENTION
    tab in setOf("at", "comment") && parent != null && parent.id == comment.parentId &&
        parent.rootId == comment.rootId && parent.authorUrl?.substringAfterLast('/') == account ->
        HeyboxNotificationAction.DIRECT_REPLY
    else -> HeyboxNotificationAction.IGNORE
}

internal enum class HeyboxPollDisposition { ACCEPT, SKIP, RETRY, STOP }

internal fun heyboxPollDisposition(result: PlatformInboundResult): HeyboxPollDisposition = when (result) {
    PlatformInboundResult.Accepted, PlatformInboundResult.Duplicate -> HeyboxPollDisposition.ACCEPT
    is PlatformInboundResult.Rejected -> when (result.reason) {
        PlatformInboundRejection.UNAUTHORIZED_ROUTE, PlatformInboundRejection.INVALID_MESSAGE -> HeyboxPollDisposition.SKIP
        PlatformInboundRejection.PERSISTENCE -> HeyboxPollDisposition.RETRY
        PlatformInboundRejection.INACTIVE_INSTANCE -> HeyboxPollDisposition.STOP
    }
}

internal fun heyboxCommunityMessage(
    post: HeyboxPost, root: String, account: String, installation: ToolInstallationIdentity,
    comment: HeyboxComment, mention: Boolean = false,
): AgentMessage? {
    if (comment.rootId != root) return null
    val author = comment.authorUrl?.substringAfterLast('/') ?: return null
    val postId = post.url.substringAfterLast('/')
    val route = MessageRoute("heybox", postId, account, author, installation,
        PlatformMessageScene.COMMENT, postId, root)
    val parent = comment.parentId?.let { id ->
        // Identical duplicate DOM rows do not make the observed parent ambiguous.
        // Conflicting rows with the same ID must never establish a reference.
        post.comments.filter { it.id == id && it.rootId == root }.distinct().singleOrNull()
    }
    val reference = parent?.let {
        MessageReference(route.copy(actorId = null), it.id, root, it.parentId?.takeUnless { p -> p == it.id })
    }
    val segments = buildList {
        if (mention) add(AgentMessageSegment.Mention(account))
        add(AgentMessageSegment.Text(comment.text))
    }
    return AgentMessage(comment.id, origin = route, reference = reference, segments = segments)
        .withCommunityContext(CommunityMessageContext(post.authorUrl.substringAfterLast('/'), post.body, root))
}

internal fun heyboxCommunityHistory(
    post: HeyboxPost, root: String, target: String, account: String, installation: ToolInstallationIdentity,
): List<AgentMessage> {
    if (post.comments.none { it.id == target && it.rootId == root }) return emptyList()
    val prior = post.comments.takeWhile { it.id != target }
        .filter { it.rootId == root && it.authorUrl?.substringAfterLast('/') != account }
        .groupBy { it.id }.values.mapNotNull { it.distinct().singleOrNull() }
    val bounded = if (prior.size <= 23) prior else (prior.take(1) + prior.takeLast(22)).distinctBy { it.id }
    return bounded.mapNotNull { heyboxCommunityMessage(post, root, account, installation, it) }
}

/** Resolves only official visible notifications, with bounded per-item retries and watermarks. */
internal class HeyboxCommunityPoller(
    private val handle: HeyboxPlatformHandle,
    private val installation: ToolInstallationIdentity,
    private val enabled: suspend (String) -> Boolean,
    private val sink: PlatformInboundSink,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Watermark(val key: String, val event: String)
    private val rows = linkedMapOf<String, String?>()
    private val events = linkedSetOf<String>()
    private val retryAfter = linkedMapOf<String, Long>()
    private val watermarks = mutableMapOf<String, Watermark>()
    private val limited = mutableSetOf<String>()
    private val limitedUntil = mutableMapOf<String, Pair<String, Long>>()
    private var activeAccount: String? = null

    suspend fun run() {
        while (true) {
            try {
                val account = handle.state.value.accountId
                if (account != null && enabled(account)) poll(account)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Global authentication, rate-limit and transport failures stop this poll.
            }
            delay(120_000)
        }
    }

    internal suspend fun poll(account: String) {
        if (activeAccount != account) {
            rows.clear(); events.clear(); retryAfter.clear(); watermarks.clear(); limited.clear(); limitedUntil.clear()
            activeAccount = account
        }
        var budget = 4
        for (tab in listOf("at", "comment")) {
            if (budget <= 0 || !enabled(account)) return
            val watermark = watermarks[tab]
            val processed = rows.keys.filter { it.startsWith("$tab/") }.map { it.removePrefix("$tab/") }.toSet()
            val cooling = retryAfter.filterValues { it > now() }.keys.filter { it.startsWith("$tab/") }
                .map { it.removePrefix("$tab/") }.toSet()
            val batch = handle.withAccountReader(installation, account) { _, page, _ ->
                val hold = limitedUntil[tab]?.takeIf { it.second > now() }?.first
                page.scanNotifications(tab, watermark?.key, processed + cooling, budget, hold)
            }
            if (batch.limited) {
                limited += tab
                batch.firstKey?.let { limitedUntil[tab] = it to (now() + 900_000) }
            } else if (batch.complete) {
                limited -= tab
                limitedUntil.remove(tab)
            }
            handle.reportNotificationLimit(account, limited.isNotEmpty())
            for (key in batch.keys) {
                val rowKey = "$tab/$key"
                if (rowKey in rows || (retryAfter[rowKey] ?: 0) > now()) continue
                if (budget-- <= 0 || !enabled(account)) return
                try {
                    val pair = handle.withAccountReader(installation, account) { _, page, _ ->
                        val location = page.openNotification(tab, key)
                        location to page.focusedDetail(location, history = true)
                    }
                    val (location, post) = pair
                    handle.observe(account, listOf(post))
                    val event = "${location.url}/${location.root}/${location.comment}"
                    if (event in events) { remember(rowKey, event); continue }
                    val root = post.comments.singleOrNull { it.id == location.root && it.rootId == location.root }
                    val comment = post.comments.singleOrNull { it.id == location.comment && it.rootId == location.root }
                    val actor = comment?.authorUrl?.substringAfterLast('/')
                    val parent = comment?.parentId?.let { id ->
                        post.comments.singleOrNull { it.id == id && it.rootId == location.root }
                    }
                    if (root == null || comment == null || actor == null || actor == account) {
                        remember(rowKey, event); continue
                    }
                    val action = heyboxNotificationAction(tab, account, comment, parent)
                    val trigger = heyboxCommunityMessage(post, location.root, account, installation, comment,
                        mention = action == HeyboxNotificationAction.MENTION)
                    if (trigger == null) { remember(rowKey, event); continue }
                    // Only earlier, verified rows from this same root. Unverified self
                    // messages are omitted rather than attributed to the Agent or a human.
                    val contextOnly = action == HeyboxNotificationAction.IGNORE
                    val history = if (contextOnly) emptyList() else
                        heyboxCommunityHistory(post, location.root, comment.id, account, installation)
                    val processing = if (contextOnly) PlatformInboundProcessing.CONTEXT_ONLY else PlatformInboundProcessing.TRIGGER_AGENT
                    val envelope = PlatformInboundEnvelope(trigger, processing,
                        PlatformHistoryVisibility.GROUP_PUBLIC, PlatformMessageAuthorship.OTHER)
                        .withCommunityHistory(history)
                    if (!enabled(account)) return
                    when (heyboxPollDisposition(sink.accept(envelope))) {
                        HeyboxPollDisposition.ACCEPT, HeyboxPollDisposition.SKIP ->
                            remember(rowKey, event, dispatched = !contextOnly)
                        HeyboxPollDisposition.RETRY -> retryAfter[rowKey] = now() + 300_000
                        HeyboxPollDisposition.STOP -> return
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: HeyboxReadFailure) {
                    when (failure.code) {
                        HeyboxReadError.TARGET_MISMATCH, HeyboxReadError.PRIVATE,
                        HeyboxReadError.AUTHOR_MISMATCH, HeyboxReadError.INVALID, HeyboxReadError.STRUCTURE ->
                            remember(rowKey, null)
                        HeyboxReadError.LOGIN_REQUIRED, HeyboxReadError.IDENTITY_UNVERIFIED,
                        HeyboxReadError.CHALLENGE, HeyboxReadError.RATE_LIMITED,
                        HeyboxReadError.WEBVIEW_UNAVAILABLE, HeyboxReadError.UNAVAILABLE -> return
                        else -> retryAfter[rowKey] = now() + 300_000
                    }
                } catch (_: Exception) {
                    retryAfter[rowKey] = now() + 300_000
                }
            }
            if (batch.complete && batch.keys.all { "$tab/$it" in rows }) {
                val verifiedAnchor = batch.anchor?.let { key ->
                    val location = try {
                        handle.withAccountReader(installation, account) { _, page, _ -> page.openNotification(tab, key) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    val event = location?.let { "${it.url}/${it.root}/${it.comment}" }
                    event != null && event == watermark?.event
                } ?: true
                if (!verifiedAnchor) {
                    watermarks.remove(tab)
                    // A rendered row may reuse the same text for a different notification.
                    // Re-resolve that row instead of trusting its previous text key.
                    batch.anchor?.let { rows.remove("$tab/$it") }
                    limited += tab
                } else {
                    val next = batch.keys.firstNotNullOfOrNull { key -> rows["$tab/$key"]?.let { Watermark(key, it) } }
                    if (next != null) watermarks[tab] = next
                }
            }
            handle.reportNotificationLimit(account, limited.isNotEmpty())
        }
        while (retryAfter.size > 512) retryAfter.remove(retryAfter.keys.first())
    }

    private fun remember(key: String, event: String?, dispatched: Boolean = false) {
        rows[key] = event
        retryAfter.remove(key)
        if (dispatched && event != null) events += event
        while (rows.size > 1024) rows.remove(rows.keys.first())
        while (events.size > 1024) events.remove(events.first())
    }
}
