package com.elymbot.android.plugins.heybox

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class HeyboxImageRequestsTest {
    @Test fun requestMustPreserveTheExactEncodedPathAndQuery() {
        val url = "https://imgheybox1.max-c.com/bbs/%E4%B8%AD.png?x-oss-process=image"
        val request = HeyboxImageRequests.checked(url)
        assertNotNull(request)
        assertEquals("/bbs/%E4%B8%AD.png", request!!.url.encodedPath)
        assertEquals("x-oss-process=image", request.url.encodedQuery)
        assertNull(HeyboxImageRequests.checked("https://imgheybox1.max-c.com/bbs/中.png"))
        assertNull(HeyboxImageRequests.checked("https://imgheybox1.max-c.com/bbs/a.png?q=中"))
        assertNull(HeyboxImageRequests.checked("https://imgheybox1.max-c.com/bbs/a/../b.png"))
        assertNull(HeyboxImageRequests.checked("https://imgheybox1.max-c.com/bbs/a.png?token=secret"))
    }

    @Test fun noNon200ResponseCanTriggerAnAutomaticFollowUp() {
        val request = Request.Builder().url("https://imgheybox1.max-c.com/bbs/example.png").build()
        fun response(code: Int) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("test").header("Retry-After", "0").header("Location", "https://example.test/")
            .body("body".toResponseBody()).build()
        val ok = response(200)
        assertSame(ok, HeyboxImageRequests.singleResponse(ok))
        ok.close()
        for (code in listOf(301, 302, 401, 407, 408, 421, 429, 503)) {
            try {
                HeyboxImageRequests.singleResponse(response(code))
                fail("Expected rejection")
            } catch (failure: HeyboxImageRequests.Rejected) {
                assertEquals(code, failure.status)
            }
        }
    }

    @Test fun rateLimitRequiresExplicitLoginAndImageBoundsRemainChecked() {
        val limit = HeyboxImageRateLimit()
        limit.observe(503)
        assertFalse(limit.isLimited())
        limit.observe(429)
        assertTrue(limit.isLimited())
        limit.resumeAfterLogin()
        assertFalse(limit.isLimited())
        assertTrue(HeyboxImageRequests.validImage(300, 200, "image/jpeg", "image/jpeg"))
        assertFalse(HeyboxImageRequests.validImage(300, 200, "image/png", "image/jpeg"))
        assertFalse(HeyboxImageRequests.validImage(20, 200, "image/png", "image/png"))
        assertFalse(HeyboxImageRequests.validImage(10_000, 10_000, "image/png", "image/png"))
        assertFalse(HeyboxImageRequests.validImage(300, 200, "application/octet-stream", "image/png"))
    }
}
