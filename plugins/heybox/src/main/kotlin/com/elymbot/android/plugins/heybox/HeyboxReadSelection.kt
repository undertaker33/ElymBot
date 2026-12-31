package com.elymbot.android.plugins.heybox

/** Evidence must come from a separately confirmed, unauthenticated listing of the same source. */
internal class HeyboxAnonymousListing private constructor(internal val listing: HeyboxListing) {
    companion object {
        fun fromGuestPage(listing: HeyboxListing) = HeyboxAnonymousListing(listing)
    }
}

internal data class HeyboxReadTarget(
    val candidate: HeyboxCandidate,
    val expectedAuthor: String?,
)

internal data class HeyboxSelection(
    val targets: List<HeyboxReadTarget>,
    val restricted: Int,
    val unverified: Int,
    val tagMismatch: Int,
    val duplicates: Int,
    val truncated: Boolean,
)

internal object HeyboxReadSelection {
    fun select(
        listing: HeyboxListing,
        anonymous: HeyboxAnonymousListing? = null,
        excluded: Set<String> = emptySet(),
    ): HeyboxSelection {
        if (!listing.visibilityScanComplete || anonymous?.listing?.visibilityScanComplete == false) {
            throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
        }
        val guest = anonymous?.listing?.takeIf { it.source == listing.source }
        val signedRestricted = listing.restrictedUrls.mapNotNull(HeyboxSite::post).toSet()
        val blocked = signedRestricted + anonymous?.listing?.restrictedUrls.orEmpty().mapNotNull(HeyboxSite::post) +
            (listing.candidates + anonymous?.listing?.candidates.orEmpty())
                .filter { it.visibility == HeyboxVisibility.RESTRICTED }.mapNotNull { HeyboxSite.post(it.url) }
        val guestCandidates = guest?.candidates.orEmpty()
            .mapNotNull { candidate -> HeyboxSite.post(candidate.url)?.let { it to candidate } }
            .groupBy({ it.first }, { it.second })
            .filterValues { group -> group.none { it.visibility == HeyboxVisibility.RESTRICTED } }
            .mapValues { it.value.first() }
        val author = (listing.source as? HeyboxReadSource.Author)?.let { HeyboxSite.profile(it.profileUrl) }
        val invalidAuthor = listing.source is HeyboxReadSource.Author && author == null
        val tag = (listing.source as? HeyboxReadSource.Search)?.tag?.takeIf { it.isNotBlank() }
        var restricted = signedRestricted.size
        var unverified = 0
        var tagMismatch = 0
        var duplicates = 0
        val targets = mutableListOf<HeyboxReadTarget>()
        val groups = listing.candidates.mapNotNull { candidate ->
            HeyboxSite.post(candidate.url)?.let { it to candidate }
        }.groupBy({ it.first }, { it.second })
        for ((url, candidates) in groups) {
            duplicates += candidates.size - 1
            if (url in excluded) {
                duplicates++
                continue
            }
            if (url in blocked || candidates.any { it.visibility == HeyboxVisibility.RESTRICTED }) {
                if (url !in signedRestricted) restricted++
                continue
            }
            val candidate = candidates.first()
            val guestCandidate = guestCandidates[url]
            val authors = (candidates + listOfNotNull(guestCandidate))
                .mapNotNull { HeyboxSite.profile(it.authorUrl) }.distinct()
            if (invalidAuthor || authors.size > 1 || (author != null && authors.any { it != author })) {
                unverified++
                continue
            }
            if ((anonymous != null && guestCandidate == null) ||
                (candidate.visibility != HeyboxVisibility.PUBLIC && guestCandidate == null)
            ) {
                unverified++
                continue
            }
            val visible = if (candidate.visibility == HeyboxVisibility.PUBLIC) candidate
                else requireNotNull(guestCandidate)
            if (tag != null && visible.tags.none { nearTag(it, tag) }) {
                tagMismatch++
                continue
            }
            targets += HeyboxReadTarget(visible.copy(url = url), author ?: authors.singleOrNull())
        }
        return HeyboxSelection(targets, restricted, unverified, tagMismatch, duplicates, listing.truncated)
    }

    fun nearTag(label: String, query: String): Boolean {
        val a = label.heyboxNormalized()
        val b = query.heyboxNormalized()
        if (a.isEmpty() || b.isEmpty() || a.length > 50 || b.length > 50) return false
        if (a == b) return true
        if ((a.contains(b) || b.contains(a)) && minOf(a.length, b.length) >= 2) return true
        if (maxOf(a.length, b.length) < 4 || kotlin.math.abs(a.length - b.length) > 2) return false
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) {
                next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            }
            row = next
        }
        return row[b.length] <= 2
    }
}

internal enum class HeyboxRoundStatus { COMPLETE, CANDIDATES_INSUFFICIENT, READ_FAILED }

/** One sequential reading round. Only a verified detail contributes to the requested count. */
internal class HeyboxReadRound(val requestedCount: Int) {
    init { require(requestedCount > 0) }

    private val attempted = linkedSetOf<String>()
    private val completed = linkedMapOf<String, HeyboxPost>()
    private var inFlight: HeyboxReadTarget? = null
    var failures: Int = 0
        private set

    val attemptedUrls: Set<String> get() = attempted.toSet()
    val posts: List<HeyboxPost> get() = completed.values.toList()
    val remaining: Int get() = requestedCount - completed.size
    val status: HeyboxRoundStatus
        get() = when {
            remaining == 0 -> HeyboxRoundStatus.COMPLETE
            failures > 0 -> HeyboxRoundStatus.READ_FAILED
            else -> HeyboxRoundStatus.CANDIDATES_INSUFFICIENT
        }

    fun begin(target: HeyboxReadTarget): Boolean {
        val url = HeyboxSite.post(target.candidate.url) ?: return false
        if (inFlight != null || remaining == 0 || !attempted.add(url)) return false
        inFlight = target
        return true
    }

    /** Pass null for a failed or interrupted detail read. */
    fun finish(post: HeyboxPost?): Boolean {
        val target = inFlight ?: return false
        inFlight = null
        val url = HeyboxSite.post(target.candidate.url)
        val author = HeyboxSite.profile(post?.authorUrl)
        if (post == null || url == null || HeyboxSite.post(post.url) != url || author == null ||
            (target.expectedAuthor != null && author != target.expectedAuthor) ||
            (target.candidate.title.isNotBlank() &&
                target.candidate.title.heyboxTitleKey() != post.title.heyboxTitleKey()) ||
            post.title.isBlank() || post.body.isBlank()
        ) {
            failures++
            return false
        }
        completed[url] = post
        return true
    }
}
