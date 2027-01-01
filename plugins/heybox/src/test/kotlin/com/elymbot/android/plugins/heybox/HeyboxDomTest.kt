package com.elymbot.android.plugins.heybox

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HeyboxDomTest {
    private val origin = HeyboxSite.ORIGIN
    private val url = "$origin/app/bbs/link/Test1"
    private val author = "$origin/app/user/profile/test_1"
    private val candidate = HeyboxCandidate(url, "A title", "", emptyList(), null, HeyboxVisibility.PUBLIC)
    private val target = HeyboxReadTarget(candidate, author)

    private fun json(value: String): JsonObject = HeyboxDom.result(value)

    private fun expectError(code: HeyboxReadError, action: () -> Unit) {
        try {
            action()
            fail("Expected a read failure")
        } catch (failure: HeyboxReadFailure) {
            assertEquals(code, failure.code)
        }
    }

    @Test fun operationsUseThePackagedScriptAndSeparateJsonArguments() {
        val query = "quote \" newline \n separator \u2028 end"
        val arguments = HeyboxDom.openSearchArguments(HeyboxReadSource.Search(query))
        assertTrue(HeyboxDom.operationScript.contains("button.bbs-home__topic-item"))
        assertTrue(arguments.contains("\\u2028"))
        assertFalse(arguments.contains("\u2028"))
        assertTrue(HeyboxDom.detailArguments(target).contains(author))
        expectError(HeyboxReadError.INVALID) { HeyboxDom.openSearchArguments(HeyboxReadSource.Search("")) }
        expectError(HeyboxReadError.INVALID) { HeyboxDom.listingArguments(HeyboxReadSource.Author(url)) }
    }

    @Test fun resultsRejectErrorsAndMalformedOrUnexpectedShapes() {
        expectError(HeyboxReadError.CHALLENGE) { json("""{"error":"CHALLENGE"}""") }
        expectError(HeyboxReadError.STRUCTURE) { json("""{"error":"unexpected"}""") }
        expectError(HeyboxReadError.STRUCTURE) { json("null") }
        expectError(HeyboxReadError.STRUCTURE) { HeyboxDom.sections(json("""{"kind":"listing"}""")) }
        val wrapped = JsonPrimitive("""{"kind":"navigation"}""").toString()
        HeyboxDom.navigation(json(wrapped))
        val sections = HeyboxDom.sections(json(
            """{"kind":"sections","sections":["one","one","two"],"truncated":false}""",
        ))
        assertEquals(listOf("one", "two"), sections.visibleNames)
        assertFalse(sections.truncated)
    }

    @Test fun listingDropsForeignLinksAndDoesNotPromoteUnknownVisibility() {
        val listing = HeyboxDom.listing(HeyboxReadSource.Search("theme"), json(
            """{"kind":"listing","truncated":true,"scanComplete":true,"restrictedUrls":[],"posts":[
                {"url":"$url?share=1","title":"A title","excerpt":"Text","tags":["Tag"],"visibility":"UNKNOWN"},
                {"url":"https://other.test/app/bbs/link/Test2","title":"Foreign","visibility":"PUBLIC"},
                {"url":"$origin/app/bbs/link/Test3","title":"Restricted","visibility":"RESTRICTED"}
            ]}""",
        ))
        assertEquals(2, listing.candidates.size)
        assertEquals(url, listing.candidates.first().url)
        assertEquals(listOf("Tag"), listing.candidates.first().tags)
        val selection = HeyboxReadSelection.select(listing)
        assertTrue(selection.targets.isEmpty())
        assertEquals(1, selection.unverified)
        assertEquals(1, selection.restricted)
    }

    @Test fun listingRejectsIncompleteVisibilityEvidence() {
        val source = HeyboxReadSource.Search("theme")
        expectError(HeyboxReadError.SCAN_LIMIT) {
            HeyboxDom.listing(source, json("""{"kind":"listing","scanComplete":false,"posts":[],"restrictedUrls":[]}"""))
        }
        expectError(HeyboxReadError.SCAN_LIMIT) {
            HeyboxDom.listing(source, json("""{"kind":"listing","posts":[],"restrictedUrls":[]}"""))
        }
    }

    @Test fun imageHintsArePositiveOnlyAndImageStatesDoNotExposeRejectedUrls() {
        val listing = HeyboxDom.listing(HeyboxReadSource.Search("theme"), json(
            """{"kind":"listing","scanComplete":true,"restrictedUrls":[],"posts":[
                {"url":"$url","title":"A title","visibility":"PUBLIC","hasPostImage":true},
                {"url":"$origin/app/bbs/link/Test2","visibility":"PUBLIC","hasPostImage":"true"}
            ]}""",
        ))
        assertTrue(listing.candidates[0].hasPostImage)
        assertFalse(listing.candidates[1].hasPostImage)
        val detail = """{"kind":"detail","url":"$url","authorUrl":"$author","title":"A title",
            "body":"Body","comments":[],"images":["https://other.test/bbs/a.png",
            "https://imgheybox1.max-c.com/bbs/a.png?token=x",
            "https://imgheybox1.max-c.com/bbs/1.png","https://imgheybox1.max-c.com/bbs/2.png",
            "https://imgheybox1.max-c.com/bbs/3.png","https://imgheybox1.max-c.com/bbs/4.png"],
            "imageState":"ready"}"""
        val post = HeyboxDom.post(target, json(detail))
        assertEquals(HeyboxImageState.READY, post.imageState)
        assertEquals(4, post.imageUrls.size)
        for ((state, expected) in listOf("not_ready" to HeyboxImageState.NOT_READY, "rejected" to HeyboxImageState.REJECTED,
            "none" to HeyboxImageState.NONE)) {
            val empty = JsonObject(json(detail) + mapOf("images" to kotlinx.serialization.json.JsonArray(emptyList()),
                "imageState" to JsonPrimitive(state)))
            assertEquals(expected, HeyboxDom.post(target, empty).imageState)
        }
    }

    @Test fun detailsBindUrlAuthorTitleAndCommentTreeAndFilterImages() {
        val result = json(
            """{"kind":"detail","url":"$url","authorUrl":"$author","title":"A title","body":"Body",
                "bodyPartial":true,"commentsLoaded":true,"comments":[
                    {"id":"r1","rootId":"r1","parentId":null,"authorUrl":"$author","text":"Root"},
                    {"id":"c1","rootId":"r1","parentId":"r1","text":"Child"},
                    {"id":"c2","rootId":"r1","parentId":"missing","text":"Other child"},
                    {"id":"bad","rootId":"missing","text":"Orphan"}
                ],"images":[
                    "https://imgheybox1.max-c.com/bbs/test.png",
                    "https://imgheybox1.max-c.com/bbs/test.png?token=secret",
                    "https://other.test/bbs/test.png"
                ]}""",
        )
        val post = HeyboxDom.post(target, result)
        assertTrue(post.bodyPartial)
        assertTrue(post.commentsLoaded)
        assertEquals(listOf("r1", "c1", "c2"), post.comments.map { it.id })
        assertEquals("r1", post.comments[1].parentId)
        assertNull(post.comments[2].parentId)
        assertNull(post.comments[1].authorUrl)
        assertEquals(listOf("https://imgheybox1.max-c.com/bbs/test.png"), post.imageUrls)
        val other = JsonObject(result + ("authorUrl" to JsonPrimitive(
            "$origin/app/user/profile/other",
        )))
        expectError(HeyboxReadError.AUTHOR_MISMATCH) { HeyboxDom.post(target, other) }
        val spacedTitle = JsonObject(result + ("title" to JsonPrimitive(" A \n title  ")))
        assertEquals(" A \n title  ", HeyboxDom.post(target, spacedTitle).title)
        val wrongTitle = JsonObject(result + ("title" to JsonPrimitive("Changed")))
        expectError(HeyboxReadError.TARGET_MISMATCH) { HeyboxDom.post(target, wrongTitle) }
    }

    @Test fun duplicateCommentIdsRequireIdenticalEvidence() {
        fun detail(secondAuthor: String) = json("""{"kind":"detail","url":"$url","authorUrl":"$author",
            "title":"A title","body":"Body","comments":[
                {"id":"r1","rootId":"r1","authorUrl":"$author","text":"Root"},
                {"id":"c1","rootId":"r1","parentId":"r1","authorUrl":"$author","text":"Child"},
                {"id":"c1","rootId":"r1","parentId":"r1","authorUrl":"$secondAuthor","text":"Child"}
            ],"images":[]}""")
        val post = HeyboxDom.post(target, detail(author))
        assertEquals(listOf("r1", "c1"), post.comments.map { it.id })
        assertEquals("r1", post.comments.last().parentId)
        expectError(HeyboxReadError.TARGET_MISMATCH) {
            HeyboxDom.post(target, detail("$origin/app/user/profile/other"))
        }
    }
}
