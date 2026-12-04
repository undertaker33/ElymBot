package com.elymbot.android.runtime.pluginpackage

import org.junit.Assert.fail
import org.junit.Test

class OfficialReleaseIndexSettingsTest {
    @Test
    fun acceptsGiteeusercontentRootAndRawSubdomain() {
        allowedSettings("https://gitee.com/untarz/elymbot-plugin-download/raw/main/release-index.json")
        allowedSettings("https://giteeusercontent.com/owner/repository/raw/index.json")
        allowedSettings("https://raw.giteeusercontent.com/owner/repository/raw/index.json")
        allowedSettings("https://raw.giteeusercontent.com:443/owner/repository/raw/index.json")
    }

    @Test
    fun rejectsGiteeusercontentLookalikeHosts() {
        rejectedSettings("https://evil-giteeusercontent.com/index.json")
        rejectedSettings("https://giteeusercontent.com.evil.com/index.json")
    }

    @Test
    fun preservesHttpsPortUserInfoAndFragmentChecks() {
        rejectedSettings("http://raw.giteeusercontent.com/index.json")
        rejectedSettings("https://raw.giteeusercontent.com:8443/index.json")
        rejectedSettings("https://user@raw.giteeusercontent.com/index.json")
        rejectedSettings("https://raw.giteeusercontent.com/index.json#fragment")
    }

    private fun allowedSettings(giteeIndexUrl: String) {
        OfficialReleaseIndexSettings(
            channel = OfficialReleaseChannel.STABLE,
            githubIndexUrl = "http://localhost:1234/github-index",
            giteeIndexUrl = giteeIndexUrl,
            allowInsecureLocalhostForTests = true,
        )
    }

    private fun rejectedSettings(giteeIndexUrl: String) {
        try {
            allowedSettings(giteeIndexUrl)
        } catch (_: IllegalArgumentException) {
            return
        }
        fail("Expected URL to be rejected: $giteeIndexUrl")
    }
}
