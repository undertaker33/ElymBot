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

/** Site-specific navigation and fixed page operations. No page supplies executable code. */
internal class HeyboxWebReader(private val host: PlatformWebSessionProvider) {
    suspend fun <T> session(anonymous: Boolean = false, block: suspend Page.() -> T): T {
        val session = host.openWebSession(HeyboxSite.ORIGIN, mapOf(HeyboxDom.OPERATION_ID to HeyboxDom.operationScript), anonymous)
        try {
            return Page(session).block()
        } finally {
            withContext(NonCancellable) { session.close() }
        }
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

        private suspend fun evaluate(arguments: String, timeoutMillis: Long = 30_000): JsonObject {
            val raw = withTimeoutOrNull(timeoutMillis) { check(session.evaluate(HeyboxDom.OPERATION_ID, arguments)) }
                ?: throw HeyboxReadFailure(HeyboxReadError.UNAVAILABLE)
            return HeyboxDom.result(raw)
        }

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
