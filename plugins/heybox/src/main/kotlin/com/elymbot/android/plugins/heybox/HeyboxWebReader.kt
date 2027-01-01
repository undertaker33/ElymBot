package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.PlatformWebRestriction
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebSession
import com.elymbot.core.contract.PlatformWebSessionProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class HeyboxNotificationLocation(val url: String, val root: String, val comment: String)
internal data class HeyboxNotificationBatch(
    val keys: List<String>, val anchor: String?, val complete: Boolean, val limited: Boolean,
    val firstKey: String? = null,
)
private data class HeyboxNotificationSnapshot(val keys: List<String>, val end: Boolean)

/** Site-specific navigation and fixed page operations. No page supplies executable code. */
internal class HeyboxWebReader(private val host: PlatformWebSessionProvider) {
    suspend fun <T> session(anonymous: Boolean = false, block: suspend Page.() -> T): T {
        val session = host.openWebSession(HeyboxSite.ORIGIN, mapOf(
            HeyboxDom.OPERATION_ID to HeyboxDom.operationScript,
            "heybox.community" to communityScript,
        ), anonymous)
        try {
            return Page(session).block()
        } finally {
            withContext(NonCancellable) { session.close() }
        }
    }

    private val communityScript: String by lazy {
        requireNotNull(HeyboxWebReader::class.java.getResourceAsStream("/heybox/community.js"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    class Page(private val session: PlatformWebSession) {
        private var currentUrl: String? = null
        // Image waiting is shared by all details in this sequential session.
        private var imageWaitRemainingNanos = 3_000_000_000L
        private fun check(result: PlatformWebResult): String? = when (result) {
            PlatformWebResult.Ready -> null
            is PlatformWebResult.Data -> result.json
            is PlatformWebResult.Restricted -> throw HeyboxReadFailure(when (result.reason) {
                PlatformWebRestriction.AUTHENTICATION_REQUIRED -> HeyboxReadError.LOGIN_REQUIRED
                PlatformWebRestriction.VERIFICATION_REQUIRED -> HeyboxReadError.CHALLENGE
                PlatformWebRestriction.RATE_LIMITED -> HeyboxReadError.RATE_LIMITED
                PlatformWebRestriction.DENIED -> HeyboxReadError.PRIVATE
                PlatformWebRestriction.UNAVAILABLE -> HeyboxReadError.WEBVIEW_UNAVAILABLE
                PlatformWebRestriction.FAILED -> HeyboxReadError.UNAVAILABLE
            })
        }

        suspend fun navigate(url: String) {
            if (currentUrl == url) return
            if (withTimeoutOrNull(45_000) { check(session.navigate(url)); true } != true) {
                throw HeyboxReadFailure(HeyboxReadError.UNAVAILABLE)
            }
            currentUrl = url
        }

        private suspend fun evaluate(arguments: String, timeoutMillis: Long = 30_000, operation: String = HeyboxDom.OPERATION_ID): JsonObject {
            val raw = withTimeoutOrNull(timeoutMillis) { check(session.evaluate(operation, arguments)) }
                ?: throw HeyboxReadFailure(HeyboxReadError.UNAVAILABLE)
            return HeyboxDom.result(raw)
        }

        suspend fun interaction(
            op: String, url: String, account: String, root: String?, comment: String?,
            author: String?, body: String?, text: String,
        ): JsonObject = evaluate(buildJsonObject {
            put("op", op); put("url", url); put("account", account); put("text", text)
            if (root != null) put("root", root)
            if (comment != null) put("comment", comment)
            if (author != null) put("author", author)
            if (body != null) put("body", body)
        }.toString(), operation = "heybox.community")

        suspend fun openPost(url: String) = navigate(url)

        /** Retry only a still-loading page, never a challenge, denial, or rate limit. */
        private suspend fun await(arguments: String, navigation: Boolean = false): JsonObject {
            repeat(40) { attempt ->
                try {
                    return evaluate(arguments)
                } catch (failure: HeyboxReadFailure) {
                    if (failure.code != HeyboxReadError.LOADING &&
                        !(navigation && failure.code == HeyboxReadError.NAVIGATION)) throw failure
                }
                if (attempt < 39) delay(300)
            }
            throw HeyboxReadFailure(HeyboxReadError.LOADING)
        }

        private suspend fun accountSnapshot(opening: Boolean = false): String {
            var menuRequestPending = opening
            var loginSamples = 0
            repeat(12) { attempt ->
                try {
                    if (menuRequestPending) {
                        // A LOADING reply has not clicked. After a successful request only poll.
                        val opened = evaluate(HeyboxDom.openAccountMenuArguments())
                        if (opened["kind"]?.toString() != "\"menu_opened\"") {
                            throw HeyboxReadFailure(HeyboxReadError.IDENTITY_UNVERIFIED)
                        }
                        menuRequestPending = false
                    }
                    return HeyboxDom.account(evaluate(HeyboxDom.accountArguments()))
                } catch (failure: HeyboxReadFailure) {
                    when (failure.code) {
                        HeyboxReadError.LOGIN_REQUIRED -> {
                            loginSamples++
                            if (loginSamples >= 3) throw failure
                        }
                        HeyboxReadError.LOADING -> loginSamples = 0
                        HeyboxReadError.MENU_CLOSED -> {
                            if (!opening) throw failure
                            loginSamples = 0
                        }
                        else -> throw failure
                    }
                }
                if (attempt < 11) delay(200)
            }
            throw HeyboxReadFailure(HeyboxReadError.LOADING)
        }

        suspend fun account(): String {
            navigate(HeyboxSite.HOME)
            return currentAccount()
        }

        /** Verify the visible account menu without navigating away from the current post. */
        suspend fun currentAccount(): String {
            try {
                return accountSnapshot()
            } catch (failure: HeyboxReadFailure) {
                if (failure.code != HeyboxReadError.MENU_CLOSED) throw failure
            }
            return accountSnapshot(opening = true)
        }

        /** Must be called directly in the foreground refreshLogin coroutine. */
        suspend fun showLogin() {
            val result = session.showLogin(HeyboxSite.HOME)
            check(result)
        }

        suspend fun sections(): HeyboxSections {
            navigate(HeyboxSite.HOME)
            return HeyboxDom.sections(await(HeyboxDom.sectionsArguments()))
        }

        private suspend fun notificationSnapshot(tab: String): HeyboxNotificationSnapshot {
            if (tab !in setOf("comment", "at")) throw HeyboxReadFailure(HeyboxReadError.INVALID)
            navigate("${HeyboxSite.ORIGIN}/message/home/$tab")
            val data = await(buildJsonObject { put("op", "notifications"); put("tab", tab) }.toString(), navigation = true)
            if ((data["kind"] as? JsonPrimitive)?.content != "notifications") throw HeyboxReadFailure(HeyboxReadError.STRUCTURE)
            val keys = (data["keys"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(String::isNotBlank)
            }
            return HeyboxNotificationSnapshot(keys, (data["end"] as? JsonPrimitive)?.content == "true")
        }

        private suspend fun scrollNotifications(tab: String) {
            val data = evaluate(buildJsonObject { put("op", "scrollNotifications"); put("tab", tab) }.toString())
            if ((data["kind"] as? JsonPrimitive)?.content != "notificationScroll") {
                throw HeyboxReadFailure(HeyboxReadError.STRUCTURE)
            }
        }

        /** Stop at the previous verified watermark, enough work for this poll, or the visible end. */
        suspend fun scanNotifications(
            tab: String, watermark: String?, processed: Set<String>, budget: Int, limitedFirst: String? = null,
        ): HeyboxNotificationBatch {
            require(budget in 1..4)
            var previousCount = -1
            var unchanged = 0
            repeat(8) { page ->
                val snapshot = notificationSnapshot(tab)
                val duplicateKeys = snapshot.keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                val keys = snapshot.keys.filterNot { it in duplicateKeys }
                val anchor = watermark?.takeIf { it in keys }
                val beforeAnchor = if (anchor == null) keys else keys.take(keys.indexOf(anchor))
                if (anchor != null || snapshot.end) {
                    return HeyboxNotificationBatch(beforeAnchor, anchor, complete = duplicateKeys.isEmpty(),
                        limited = duplicateKeys.isNotEmpty(), firstKey = keys.firstOrNull())
                }
                if (beforeAnchor.count { it !in processed } >= budget) {
                    return HeyboxNotificationBatch(beforeAnchor, null, complete = false, limited = false,
                        firstKey = keys.firstOrNull())
                }
                if ((page == 0 && limitedFirst != null && keys.firstOrNull() == limitedFirst) ||
                    snapshot.keys.size >= 160 || page == 7 || unchanged >= 2
                ) {
                    return HeyboxNotificationBatch(beforeAnchor, null, complete = false, limited = true,
                        firstKey = keys.firstOrNull())
                }
                if (snapshot.keys.size == previousCount) unchanged++ else unchanged = 0
                previousCount = snapshot.keys.size
                scrollNotifications(tab)
                delay(900)
            }
            return HeyboxNotificationBatch(emptyList(), null, complete = false, limited = true)
        }

        suspend fun openNotification(tab: String, key: String): HeyboxNotificationLocation {
            // Recreate the bounded visible range before clicking the unique row.
            var found = false
            for (page in 0 until 8) {
                val snapshot = notificationSnapshot(tab)
                if (snapshot.keys.count { it == key } == 1) { found = true; break }
                if (snapshot.end || snapshot.keys.size >= 160 || page == 7) break
                scrollNotifications(tab)
                delay(900)
            }
            if (!found) throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
            HeyboxDom.navigation(evaluate(buildJsonObject {
                put("op", "openNotification"); put("tab", tab); put("key", key)
            }.toString()))
            currentUrl = null
            val data = await("""{"op":"notificationLocation"}""", navigation = true)
            if ((data["kind"] as? JsonPrimitive)?.content != "notificationLocation") {
                throw HeyboxReadFailure(HeyboxReadError.STRUCTURE)
            }
            val url = HeyboxSite.post((data["url"] as? JsonPrimitive)?.content)
                ?: throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
            val root = (data["root"] as? JsonPrimitive)?.content.orEmpty()
            val comment = (data["comment"] as? JsonPrimitive)?.content.orEmpty()
            if (!Regex("[1-9][0-9]{0,19}").matches(root) || !Regex("[1-9][0-9]{0,19}").matches(comment)) {
                throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
            }
            // The official SPA has already navigated to this post with its locator query.
            currentUrl = url
            return HeyboxNotificationLocation(url, root, comment)
        }

        suspend fun focusedDetail(location: HeyboxNotificationLocation, history: Boolean = false): HeyboxPost {
            val target = HeyboxReadTarget(HeyboxCandidate(location.url, "", "", emptyList(), null,
                HeyboxVisibility.UNKNOWN), null)
            suspend fun sample() = HeyboxDom.post(target, await(HeyboxDom.detailArguments(
                target, comments = true, rootId = location.root, commentId = location.comment, history = history,
            )))
            var post = sample()
            if (post.comments.any { it.id == location.comment && it.rootId == location.root }) return post
            // Expand only the identified root, at most once. A missing control is a failed lookup.
            HeyboxDom.navigation(evaluate(buildJsonObject {
                put("op", "expandComment"); put("rootId", location.root)
            }.toString()))
            repeat(6) {
                delay(350)
                post = sample()
                if (post.comments.any { it.id == location.comment && it.rootId == location.root }) return post
            }
            throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
        }

        private suspend fun openSection(name: String): HeyboxReadSource.Section {
            val visible = sections()
            if (name !in visible.visibleNames) throw HeyboxReadFailure(HeyboxReadError.INVALID)
            HeyboxDom.navigation(evaluate(HeyboxDom.openSectionArguments(name)))
            val url = HeyboxDom.sectionLocation(await(HeyboxDom.sectionLocationArguments()))
            currentUrl = url
            return HeyboxReadSource.Section(name, url)
        }

        suspend fun listing(source: HeyboxReadSource, anonymous: Boolean): HeyboxListing {
            val bound = when (source) {
                is HeyboxReadSource.Search -> {
                    if (anonymous) {
                        // The public session opens the same official search route as the signed-in search.
                        navigate(HeyboxSite.searchPage(HeyboxDom.searchQuery(source)))
                    } else {
                        navigate(HeyboxSite.HOME)
                        HeyboxDom.navigation(evaluate(HeyboxDom.openSearchArguments(source)))
                        currentUrl = null
                    }
                    source
                }
                is HeyboxReadSource.Section -> {
                    val url = HeyboxSite.topic(source.url) ?: throw HeyboxReadFailure(HeyboxReadError.INVALID)
                    if (anonymous) {
                        // The URL was obtained from the authenticated session's exact button click.
                        navigate(url)
                        source.copy(url = url)
                    } else {
                        val opened = openSection(source.name)
                        if (url != opened.url) throw HeyboxReadFailure(HeyboxReadError.NAVIGATION)
                        opened
                    }
                }
                is HeyboxReadSource.Author -> {
                    val url = HeyboxSite.profile(source.profileUrl) ?: throw HeyboxReadFailure(HeyboxReadError.INVALID)
                    navigate(url)
                    HeyboxReadSource.Author(url)
                }
            }
            return HeyboxDom.listing(bound, await(HeyboxDom.listingArguments(bound, anonymous), navigation = true))
        }

        /** Bind the topic URL only to this exact visible button click. */
        suspend fun sectionListing(name: String, anonymous: Boolean): HeyboxListing {
            val source = openSection(name)
            return HeyboxDom.listing(source, await(HeyboxDom.listingArguments(source, anonymous), navigation = true))
        }

        suspend fun detail(target: HeyboxReadTarget, comments: Boolean, images: Boolean): HeyboxPost {
            navigate(target.candidate.url)
            val first = HeyboxDom.post(target, await(HeyboxDom.detailArguments(
                target, comments, images, scrollImage = images && imageWaitRemainingNanos >= 800_000_000L,
            )))
            if (!images || first.imageState != HeyboxImageState.NOT_READY || imageWaitRemainingNanos < 800_000_000L) return first
            // Bind every subsequent sample to the first verified post and author. The initial
            // sample is the only one allowed to scroll, and its safe text remains the result.
            val bound = target.copy(candidate = target.candidate.copy(title = first.title), expectedAuthor = first.authorUrl)
            var last = first
            var lastSampleVerified = true
            val started = System.nanoTime()
            fun remainingMillis() = (imageWaitRemainingNanos - (System.nanoTime() - started)) / 1_000_000
            try {
                repeat(3) { attempt ->
                    if (remainingMillis() < 800) {
                        if (!lastSampleVerified) throw HeyboxReadFailure(HeyboxReadError.LOADING)
                        return last
                    }
                    delay(500)
                    val timeout = minOf(1_200L, remainingMillis())
                    if (timeout <= 0) throw HeyboxReadFailure(HeyboxReadError.UNAVAILABLE)
                    val sample = try {
                        HeyboxDom.post(bound, evaluate(HeyboxDom.detailArguments(bound, comments, images = true), timeout))
                    } catch (failure: HeyboxReadFailure) {
                        if (failure.code == HeyboxReadError.LOADING && attempt < 2) {
                            lastSampleVerified = false
                            return@repeat
                        }
                        throw failure
                    }
                    if (sample.imageState == HeyboxImageState.NONE || sample.imageState == HeyboxImageState.REJECTED) {
                        throw HeyboxReadFailure(HeyboxReadError.STRUCTURE)
                    }
                    lastSampleVerified = true
                    val collected = (last.imageUrls + sample.imageUrls).distinct().take(4)
                    last = first.copy(imageUrls = collected, imageState = sample.imageState)
                    if (sample.imageState != HeyboxImageState.NOT_READY || collected.size >= 4) return last
                }
                return last
            } finally {
                imageWaitRemainingNanos -= (System.nanoTime() - started).coerceAtMost(imageWaitRemainingNanos)
            }
        }
    }
}
