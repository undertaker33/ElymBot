package com.elymbot.android

import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.diagnostics.AndroidCacheSettingsHost
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.runtime.container.ProotTemporaryDirectoryCacheOwner
import com.elymbot.android.runtime.container.ProotTemporaryDirectoryLease
import com.elymbot.android.ui.CacheSettingsPage
import com.elymbot.android.ui.ElymBotTheme
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CacheSettingsPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun settingsOpensCacheAndReturnsWithoutCleaning() {
        val activity = compose.activity
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
            hasText(activity.getString(R.string.elym_settings))
        val entry = hasText(activity.getString(R.string.cache_title)) and hasClickAction()
        compose.waitUntil(5_000) { compose.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(tab).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onNode(entry).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(activity.getString(R.string.cache_total)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(activity.getString(R.string.elym_back)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun cleanupRechecksLeaseAndRefreshesAfterSuccess() = verifyCleanup(R.string.cache_done)

    @Test
    fun partialCleanupRefreshesAndClearsFeedbackOnRetry() = verifyCleanup(R.string.cache_some_failed)

    @Test
    fun failedCleanupRetainsReclaimableUsage() = verifyCleanup(R.string.cache_clean_failed)

    @Test
    fun unknownOnlyProotCleanupSkipsLiveDirectoryAndRemovesStaleDirectory() {
        val activity = compose.activity
        val root = Files.createTempDirectory(activity.cacheDir.toPath(), "cache-page-").toFile()
        try {
            ProotTemporaryDirectoryLease.create(root).use { live ->
                val stale = ProotTemporaryDirectoryLease.create(root).use { lease ->
                    lease.directory.resolve("payload").writeBytes(ByteArray(1024))
                    lease.directory
                }
                val coordinator = CacheCleanupCoordinator()
                runBlocking { coordinator.registerOwner(ProotTemporaryDirectoryCacheOwner(root)) }
                val host = AndroidCacheSettingsHost(coordinator) {}
                compose.runOnIdle {
                    activity.setContent {
                        ElymBotTheme(dark = false) { CacheSettingsPage(back = {}, host = host) }
                    }
                }
                awaitLabel(activity.getString(R.string.cache_unavailable))
                val clean = activity.getString(R.string.cache_clean)
                compose.onNodeWithText(clean).assertIsEnabled().performClick()
                awaitLabel(activity.getString(R.string.cache_done, Formatter.formatFileSize(activity, 1024L)))
                awaitIdleCache()
                assertFalse(stale.exists())
                assertTrue(live.directory.isDirectory)
                live.close()
                compose.onNodeWithText(clean).assertIsEnabled().performClick()
                awaitLabel(Formatter.formatFileSize(activity, 0L))
                awaitIdleCache()
                assertFalse(live.directory.exists())
                compose.onNodeWithText(clean).assertIsNotEnabled()
            }
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    private fun awaitIdleCache() {
        val busy = compose.activity.getString(R.string.cache_busy)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(busy).fetchSemanticsNodes().isEmpty() }
    }

    private fun awaitLabel(label: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun verifyCleanup(expected: Int) {
        val coordinator = CacheCleanupCoordinator()
        val files = mutableMapOf("free" to 1024L, "pinned" to 512L)
        val lease = runBlocking {
            coordinator.registerOwner(object : CacheCleanupOwner {
                override val cleanupOwnerId = "media-assets"

                override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage {
                    val protected = files.filterKeys { it in protectedResourceIds }
                    val free = files.filterKeys { it !in protectedResourceIds }
                    return CacheOwnerUsage(free.size, free.values.sum(), protected.size, protected.values.sum())
                }

                override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                    if (expected == R.string.cache_clean_failed) error("clean")
                    val removable = files.filterKeys { it !in protectedResourceIds }
                    files.keys.removeAll(removable.keys)
                    return CacheCleanupResult(removable.size, removable.values.sum(), files.size)
                }
            })
            if (expected == R.string.cache_some_failed) {
                coordinator.registerOwner(object : CacheCleanupOwner {
                    override val cleanupOwnerId = "tool-results"
                    override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage = error("inspect")
                    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult = error("clean")
                })
                coordinator.registerOwner(object : CacheCleanupOwner {
                    override val cleanupOwnerId = "proot_temp"
                    override suspend fun clean(protectedResourceIds: Set<String>) = CacheCleanupResult()
                })
            }
            coordinator.acquireLease("media-assets", "pinned")
        }
        try {
            val host = AndroidCacheSettingsHost(coordinator) {}
            val activity = compose.activity
            compose.runOnIdle {
                activity.setContent {
                    ElymBotTheme(dark = false) { CacheSettingsPage(back = {}, host = host) }
                }
            }
            val clean = activity.getString(R.string.cache_clean)
            val pinned = activity.getString(R.string.cache_count, 1, Formatter.formatFileSize(activity, 512L))
            awaitLabel(pinned)
            if (expected == R.string.cache_some_failed) {
                awaitLabel(activity.getString(R.string.cache_measure_failed))
                awaitLabel(activity.getString(R.string.cache_unavailable))
            }
            compose.onNodeWithText(clean).assertIsEnabled().performClick()
            val feedback = activity.getString(expected, Formatter.formatFileSize(activity, 1024L))
            awaitLabel(feedback)
            awaitIdleCache()
            awaitLabel(pinned)
            assertEquals(512L, files.getValue("pinned"))
            if (expected == R.string.cache_clean_failed) {
                compose.onNodeWithText(clean).assertIsEnabled()
                awaitLabel(Formatter.formatFileSize(activity, 1024L))
                assertEquals(1024L, files.getValue("free"))
            } else {
                if (expected == R.string.cache_some_failed) {
                    compose.onNodeWithText(clean).assertIsEnabled()
                } else {
                    compose.onNodeWithText(clean).assertIsNotEnabled()
                }
                assertEquals(setOf("pinned"), files.keys)
            }
            if (expected == R.string.cache_some_failed) {
                awaitLabel(activity.getString(R.string.cache_partial, Formatter.formatFileSize(activity, 0L)))
                compose.onNodeWithText(activity.getString(R.string.cache_retry)).performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText(feedback).fetchSemanticsNodes().isEmpty() }
                awaitIdleCache()
                compose.onNodeWithText(feedback).assertDoesNotExist()
            }
        } finally {
            runBlocking { lease.release() }
        }
    }
}
