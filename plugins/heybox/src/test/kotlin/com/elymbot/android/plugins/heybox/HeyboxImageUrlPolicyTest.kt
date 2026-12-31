package com.elymbot.android.plugins.heybox

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HeyboxImageUrlPolicyTest {
    @Test fun acceptsOnlyPublicImageServiceAddresses() {
        assertNull(HeyboxImageUrlPolicy.inspect("https://imgheybox1.max-c.com/bbs/example.png").reason)
        assertNull(HeyboxImageUrlPolicy.inspect("https://images.max-c.com/bbs/example.png?x-oss-process=image").reason)
        listOf(
            "http://imgheybox1.max-c.com/bbs/example.png",
            "https://imgheybox1.max-c.com.evil.test/bbs/example.png",
            "https://user@imgheybox1.max-c.com/bbs/example.png",
            "https://imgheybox1.max-c.com:8443/bbs/example.png",
            "https://imgheybox1.max-c.com/bbs/example.png?token=secret",
            "https://imgheybox1.max-c.com/bbs/example.png?next=https%3A%2F%2Fexample.test",
            "https://imgheybox1.max-c.com/bbs/%252e%252e/example.png",
            "https://imgheybox1.max-c.com/bbs/example.png#fragment",
            "https://imgheybox1.max-c.com/app/user/avatar.png",
            "https://static.max-c.com/bbs/example.png",
        ).forEach { assertNotNull(it, HeyboxImageUrlPolicy.inspect(it).reason) }
    }
}
