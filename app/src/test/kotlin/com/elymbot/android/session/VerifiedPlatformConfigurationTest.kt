package com.elymbot.android.session

import com.elymbot.core.contract.PlatformVerifiedConfigurationResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedPlatformConfigurationTest {
    @Test
    fun sameAccountKeepsAuthorityAndDifferentAccountRetiresBeforeCommit() = runBlocking {
        val steps = mutableListOf<String>()
        suspend fun replace(candidate: String): Boolean = replaceVerifiedPlatformConfiguration("old",
            verify = { steps += "verify"; PlatformVerifiedConfigurationResult.Saved(candidate) },
            retire = { accounts -> assertEquals(setOf("old", "new"), accounts); steps += "retire" },
            commit = { steps += "commit"; PlatformVerifiedConfigurationResult.Saved(it) },
        )
        assertTrue(replace("old"))
        assertEquals(listOf("verify", "commit"), steps)
        steps.clear()
        assertTrue(replace("new"))
        assertEquals(listOf("verify", "retire", "commit"), steps)
    }

    @Test
    fun failedVerificationOrRetirementNeverCommits() = runBlocking {
        var commits = 0
        val rejected = replaceVerifiedPlatformConfiguration("old",
            verify = { PlatformVerifiedConfigurationResult.Rejected },
            retire = { error("Unexpected retirement") },
            commit = { commits++; PlatformVerifiedConfigurationResult.Saved(it) },
        )
        assertFalse(rejected)
        val interrupted = runCatching {
            replaceVerifiedPlatformConfiguration("old",
                verify = { PlatformVerifiedConfigurationResult.Saved("new") },
                retire = { error("Storage unavailable") },
                commit = { commits++; PlatformVerifiedConfigurationResult.Saved(it) },
            )
        }
        assertTrue(interrupted.isFailure)
        assertEquals(0, commits)
    }
}
