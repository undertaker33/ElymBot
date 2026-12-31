package com.elymbot.android.plugins.heybox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeyboxReadSelectionTest {
    private val origin = HeyboxSite.ORIGIN
    private val author = "$origin/app/user/profile/user_1"
    private fun candidate(
        id: String,
        visibility: HeyboxVisibility = HeyboxVisibility.PUBLIC,
        tags: List<String> = emptyList(),
    ) = HeyboxCandidate("$origin/app/bbs/link/$id", "Title $id", "Excerpt", tags, null, visibility)

    private fun post(candidate: HeyboxCandidate, authorUrl: String = author) =
        HeyboxPost(candidate.url, authorUrl, candidate.title, "Body", false, true, emptyList(), emptyList())

    @Test fun canonicalAddressesCannotEscapeTheOfficialSite() {
        val url = "$origin/app/bbs/link/Ab12"
        assertEquals(url, HeyboxSite.post("$url?share=1#comment"))
        assertEquals(author, HeyboxSite.profile(author))
        assertNull(HeyboxSite.post("http://www.xiaoheihe.cn/app/bbs/link/Ab12"))
        assertNull(HeyboxSite.post("https://www.xiaoheihe.cn.evil.test/app/bbs/link/Ab12"))
        assertNull(HeyboxSite.post("https://user@www.xiaoheihe.cn/app/bbs/link/Ab12"))
        assertNull(HeyboxSite.post("$origin:8443/app/bbs/link/Ab12"))
        assertNull(HeyboxSite.post("$origin/app/bbs/link/%41b12"))
        assertNull(HeyboxSite.post("$origin/app/topic/link/Ab12"))
        assertNull(HeyboxSite.profile(url))
    }

    @Test fun onlyExplicitPublicOrSameSourceGuestCandidatesCanBeSelected() {
        val source = HeyboxReadSource.Author(author)
        val public = candidate("A")
        val unknown = candidate("B", HeyboxVisibility.UNKNOWN)
        val restricted = candidate("C", HeyboxVisibility.RESTRICTED)
        val listing = HeyboxListing(source, listOf(public, unknown, restricted, public), false)
        val wrongGuest = HeyboxAnonymousListing.fromGuestPage(
            HeyboxListing(HeyboxReadSource.Author("$origin/app/user/profile/other"), listOf(unknown), false),
        )
        val withoutProof = HeyboxReadSelection.select(listing)
        assertEquals(listOf(public.url), withoutProof.targets.map { it.candidate.url })
        assertEquals(1, withoutProof.unverified)
        assertEquals(1, withoutProof.restricted)
        assertEquals(1, withoutProof.duplicates)
        assertTrue(HeyboxReadSelection.select(listing, wrongGuest).targets.isEmpty())
        val guest = HeyboxAnonymousListing.fromGuestPage(HeyboxListing(source, listOf(public, unknown, restricted), false))
        val selected = HeyboxReadSelection.select(listing, guest)
        assertEquals(listOf(public.url, unknown.url), selected.targets.map { it.candidate.url })
        assertTrue(selected.targets.all { it.expectedAuthor == author })
        assertEquals(listOf(unknown.url), HeyboxReadSelection.select(listing, guest, setOf(public.url))
            .targets.map { it.candidate.url })
    }

    @Test fun aConflictingRestrictedDuplicateCannotBePromoted() {
        val listing = HeyboxListing(
            HeyboxReadSource.Search("theme"),
            listOf(candidate("A"), candidate("A", HeyboxVisibility.RESTRICTED)),
            false,
        )
        val selection = HeyboxReadSelection.select(listing)
        assertTrue(selection.targets.isEmpty())
        assertEquals(1, selection.restricted)
    }

    @Test fun unknownSignedInCardsUseOnlyMetadataFromTheMatchingGuestListing() {
        val source = HeyboxReadSource.Search("theme", "strategy")
        val unknown = candidate("A", HeyboxVisibility.UNKNOWN).copy(title = "", excerpt = "")
        val guest = candidate("A", HeyboxVisibility.UNKNOWN, listOf("Strategy"))
        val listing = HeyboxListing(source, listOf(unknown), false,
            restrictedUrls = setOf("$origin/app/bbs/link/X", "$origin/app/bbs/link/Y"))
        val proof = HeyboxAnonymousListing.fromGuestPage(HeyboxListing(source, listOf(guest), false))
        val selection = HeyboxReadSelection.select(listing, proof)
        assertEquals(2, selection.restricted)
        assertEquals(guest, selection.targets.single().candidate)
    }

    @Test fun eitherSessionCanRestrictEvenAnExplicitlyPublicCandidate() {
        val source = HeyboxReadSource.Search("theme")
        val public = candidate("A")
        val restrictedCandidate = candidate("A", HeyboxVisibility.RESTRICTED)
        for ((signed, guest) in listOf(public to restrictedCandidate, restrictedCandidate to public)) {
            val listing = HeyboxListing(source, listOf(signed), false)
            val proof = HeyboxAnonymousListing.fromGuestPage(HeyboxListing(source, listOf(guest), false))
            val selected = HeyboxReadSelection.select(listing, proof)
            assertTrue(selected.targets.isEmpty())
            assertEquals(1, selected.restricted)
        }
        val listing = HeyboxListing(source, listOf(public), false)
        val proof = HeyboxAnonymousListing.fromGuestPage(
            HeyboxListing(source, emptyList(), true, restrictedUrls = setOf(public.url)),
        )
        assertTrue(HeyboxReadSelection.select(listing, proof).targets.isEmpty())
    }

    @Test fun incompleteVisibilityScanCannotSelectEvenPublicCandidates() {
        val listing = HeyboxListing(HeyboxReadSource.Search("theme"), listOf(candidate("A")), true,
            visibilityScanComplete = false)
        try {
            HeyboxReadSelection.select(listing)
            org.junit.Assert.fail("Expected a scan failure")
        } catch (failure: HeyboxReadFailure) {
            assertEquals(HeyboxReadError.SCAN_LIMIT, failure.code)
        }
        val guest = HeyboxAnonymousListing.fromGuestPage(listing)
        try {
            HeyboxReadSelection.select(listing.copy(visibilityScanComplete = true), guest)
            org.junit.Assert.fail("Expected a guest scan failure")
        } catch (failure: HeyboxReadFailure) {
            assertEquals(HeyboxReadError.SCAN_LIMIT, failure.code)
        }
    }

    @Test fun tagsUseOnlyExplicitPostTagsAndLocalApproximation() {
        assertTrue(HeyboxReadSelection.nearTag("ＡＢＣＤ", "abcd"))
        assertTrue(HeyboxReadSelection.nearTag("策略游戏", "策略"))
        assertTrue(HeyboxReadSelection.nearTag("Elden Ring", "Elden Rng"))
        assertFalse(HeyboxReadSelection.nearTag("Lv. 15", "Elden Ring"))
        assertFalse(HeyboxReadSelection.nearTag("", ""))
        val source = HeyboxReadSource.Search("theme", "策略游戏")
        val listing = HeyboxListing(source, listOf(candidate("A", tags = listOf("策略游戏")), candidate("B")), true)
        val selection = HeyboxReadSelection.select(listing)
        assertEquals(listOf("A"), selection.targets.map { it.candidate.url.substringAfterLast('/') })
        assertEquals(1, selection.tagMismatch)
        assertTrue(selection.truncated)
    }

    @Test fun roundCountsOnlyDistinctVerifiedDetailsAndNeverRetriesFailures() {
        val first = candidate("A")
        val second = candidate("B")
        val targetA = HeyboxReadTarget(first, author)
        val targetB = HeyboxReadTarget(second, author)
        val round = HeyboxReadRound(2)
        assertEquals(HeyboxRoundStatus.CANDIDATES_INSUFFICIENT, round.status)
        assertTrue(round.begin(targetA))
        assertFalse(round.begin(targetB))
        assertFalse(round.finish(post(first, "$origin/app/user/profile/other")))
        assertFalse(round.begin(targetA))
        assertEquals(HeyboxRoundStatus.READ_FAILED, round.status)
        assertTrue(round.begin(targetB))
        assertTrue(round.finish(post(second)))
        assertEquals(1, round.remaining)
        assertEquals(1, round.posts.size)
        assertEquals(1, round.failures)
        val targetC = HeyboxReadTarget(candidate("C"), author)
        assertTrue(round.begin(targetC))
        assertTrue(round.finish(post(targetC.candidate)))
        assertEquals(HeyboxRoundStatus.COMPLETE, round.status)
        assertFalse(round.begin(HeyboxReadTarget(candidate("D"), author)))
    }

    @Test fun roundAcceptsDisplayWhitespaceButRejectsChangedTitle() {
        val first = candidate("A").copy(title = "A  title")
        val second = candidate("B").copy(title = "B title")
        val round = HeyboxReadRound(2)
        assertTrue(round.begin(HeyboxReadTarget(first, author)))
        assertTrue(round.finish(post(first).copy(title = " A\n title ")))
        assertTrue(round.begin(HeyboxReadTarget(second, author)))
        assertFalse(round.finish(post(second).copy(title = "B changed")))
        assertEquals(1, round.posts.size)
    }
}
