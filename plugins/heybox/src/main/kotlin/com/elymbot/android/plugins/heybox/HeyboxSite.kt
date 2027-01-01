package com.elymbot.android.plugins.heybox

import java.net.URI
import java.util.Locale

/** Canonical public page addresses used to bind a candidate to its detail. */
internal object HeyboxSite {
    const val HOME = "https://www.xiaoheihe.cn/app/bbs/home"
    const val ORIGIN = "https://www.xiaoheihe.cn"

    private val postPath = Regex("/app/bbs/link/[A-Za-z0-9]{1,32}")
    private val profilePath = Regex("/app/user/profile/[A-Za-z0-9_-]{1,80}")
    private val topicPath = Regex("/app/topic/link/[A-Za-z0-9]{1,32}")
    private val profileId = Regex("[A-Za-z0-9_-]{1,80}")

    fun post(raw: String?): String? = canonical(raw, postPath)
    fun postForId(id: String): String? = id.takeIf { it.matches(Regex("[A-Za-z0-9]{1,32}")) }
        ?.let { "$ORIGIN/app/bbs/link/$it" }
    fun profile(raw: String?): String? = canonical(raw, profilePath)
    fun topic(raw: String?): String? = canonical(raw, topicPath)
    fun profileForId(id: String): String? =
        id.takeIf(profileId::matches)?.let { "$ORIGIN/app/user/profile/$it" }

    fun searchPage(query: String): String =
        "$ORIGIN/app/search/list?q=" + java.net.URLEncoder.encode(query, "UTF-8")

    private fun canonical(raw: String?, path: Regex): String? {
        if (raw == null || raw.length > 2048 || raw.any { it.code < 32 || it.code == 127 || it == '\\' }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("www.xiaoheihe.cn", ignoreCase = true) ||
            uri.rawUserInfo != null || uri.port !in setOf(-1, 443) ||
            !path.matches(uri.rawPath.orEmpty())
        ) return null
        return ORIGIN + uri.rawPath
    }
}

internal enum class HeyboxVisibility { PUBLIC, RESTRICTED, UNKNOWN }

internal data class HeyboxCandidate(
    val url: String,
    val title: String,
    val excerpt: String,
    val tags: List<String>,
    val authorUrl: String?,
    val visibility: HeyboxVisibility,
    val hasPostImage: Boolean = false,
)

internal sealed interface HeyboxReadSource {
    /** The site searches the theme. A tag is matched locally against explicit post tags. */
    data class Search(val theme: String, val tag: String? = null) : HeyboxReadSource
    data class Section(val name: String, val url: String) : HeyboxReadSource
    data class Author(val profileUrl: String) : HeyboxReadSource
}

internal data class HeyboxListing(
    val source: HeyboxReadSource,
    val candidates: List<HeyboxCandidate>,
    /** A page sample is never a complete site or author catalogue. */
    val truncated: Boolean,
    /** All restricted IDs found in the visibility scan, even outside the output sample. */
    val restrictedUrls: Set<String> = emptySet(),
    val visibilityScanComplete: Boolean = true,
)

/** Only the currently visible, selectable buttons. The site catalogue may be larger. */
internal data class HeyboxSections(val visibleNames: List<String>, val truncated: Boolean)

internal data class HeyboxComment(
    val id: String,
    val rootId: String,
    /** Null when the page does not expose an immediate parent for a child. */
    val parentId: String?,
    val authorUrl: String?,
    val text: String,
    val authorName: String? = null,
    val mentionedAccounts: Set<String> = emptySet(),
)

internal data class HeyboxPost(
    val url: String,
    val authorUrl: String,
    val title: String,
    val body: String,
    /** True when the page indicates collapsed text or the local text limit was reached. */
    val bodyPartial: Boolean,
    val commentsLoaded: Boolean,
    val comments: List<HeyboxComment>,
    /** Observed image URLs only. Each must pass the anonymous image policy before use. */
    val imageUrls: List<String>,
    val imageState: HeyboxImageState = HeyboxImageState.NONE,
    val authorName: String? = null,
)

internal enum class HeyboxImageState { NONE, NOT_READY, REJECTED, READY }

internal fun String.heyboxNormalized(): String =
    java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filterNot(Char::isWhitespace)

/** Ignore display whitespace changes while preserving the actual title text. */
internal fun String.heyboxTitleKey(): String = trim().replace(Regex("[\\s\\p{Z}]+"), " ").trim()
