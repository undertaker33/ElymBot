package com.elymbot.android.session

import com.elymbot.core.contract.ToolInstallationIdentity
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformWebProtocolTest {
    @Test
    fun onlyExactHttpsOriginsAreAccepted() {
        val origin = requireNotNull(PlatformWebProtocol.origin("https://example.com:443/"))
        assertEquals("https://example.com", origin)
        assertTrue(PlatformWebProtocol.permits(origin, "https://example.com/post?topic=1#section"))
        for (url in listOf(
            "http://example.com/post", "https://example.com.evil.test/post",
            "https://example.com@evil.test/post", "https://user@example.com/post",
            "https://example.com:8443/post", "file:///data/private",
            "javascript:alert(1)", "https://example.com./post", "https://127.0.0.1/post",
        )) assertFalse(url, PlatformWebProtocol.permits(origin, url))
        assertNull(PlatformWebProtocol.origin("https://example.com/path"))
        assertNull(PlatformWebProtocol.origin("https://example.com?query"))
    }

    @Test
    fun onlyBoundedNamedOperationsCanBeRegistered() {
        val script = "(input) => ({value: input.value})"
        assertTrue(PlatformWebProtocol.validOperations(mapOf("read" to script, "list" to script)))
        assertFalse(PlatformWebProtocol.validOperations(emptyMap()))
        assertFalse(PlatformWebProtocol.validOperations(mapOf("../read" to script)))
        assertFalse(PlatformWebProtocol.validOperations(mapOf("read" to " ")))
        assertFalse(PlatformWebProtocol.validOperations(mapOf("read" to "x".repeat(64_001))))
        assertFalse(PlatformWebProtocol.validOperations((1..33).associate { "op$it" to script }))
        assertTrue(PlatformWebProtocol.validOperations((1..20).associate { "op$it" to "x".repeat(64_000) }))
    }

    @Test
    fun profileNamesSeparateInstallationsAndAuthenticationModes() {
        val first = PlatformWebProtocol.digest("plugin-a\u0000installation-a")
        val second = PlatformWebProtocol.digest("plugin-a\u0000installation-b")
        assertTrue(PlatformWebProtocol.profileName.matches(first))
        assertNotEquals(first, second)
        assertNotEquals(PlatformWebFiles.suffix(PlatformWebMode.AUTH, first),
            PlatformWebFiles.suffix(PlatformWebMode.PUBLIC, first))
        assertTrue(runCatching { PlatformWebFiles.suffix(PlatformWebMode.AUTH, "../other") }.isFailure)
    }

    @Test
    fun loginAndClearPermitsAreBoundToOneInstallationAndOneUse() {
        val installation = ToolInstallationIdentity("plugin", "instance")
        val other = ToolInstallationIdentity("plugin", "other")
        val login = PlatformWebLoginPermit(installation)
        assertFalse(login.take(other))
        assertTrue(login.take(installation))
        assertFalse(login.take(installation))
        val revoked = PlatformWebLoginPermit(installation)
        revoked.revoke()
        assertFalse(revoked.take(installation))
        val clear = PlatformWebClearPermit(installation)
        clear.revoke()
        assertFalse(clear.take(installation))
    }

    @Test
    fun removalDeletesOnlyTheSelectedInstallationProfile() {
        val root = Files.createTempDirectory("platform-web-test").toFile()
        try {
            val registry = root.resolve("registry").apply { mkdirs() }
            val profile = PlatformWebProtocol.digest("one")
            val other = PlatformWebProtocol.digest("two")
            registry.resolve(profile).writeText("")
            registry.resolve(other).writeText("")
            val targets = PlatformWebMode.entries.map {
                root.resolve("app_webview_${PlatformWebFiles.suffix(it, profile)}").apply {
                    mkdirs()
                    resolve("cookie").writeText("fixture")
                }
            }
            val untouched = root.resolve("app_webview_${PlatformWebFiles.suffix(PlatformWebMode.AUTH, other)}")
                .apply { mkdirs() }
            assertFalse(PlatformWebFiles.removeProfileAt(root, registry, "../invalid"))
            assertTrue(targets.all { it.exists() })
            assertTrue(PlatformWebFiles.removeProfileAt(root, registry, profile))
            assertTrue(targets.none { it.exists() })
            assertTrue(untouched.exists())
            assertTrue(registry.resolve(other).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun reauthorizationDoesNotReviveOldLeasesOrInactiveInstallations() {
        val installation = ToolInstallationIdentity("plugin", "runtime")
        val replacement = ToolInstallationIdentity("plugin", "replacement")
        var active = installation
        var foreground = true
        val authority = PlatformWebAuthority({ it == active }, { foreground })
        assertTrue(authority.bind(installation))
        val old = requireNotNull(authority.ticket(installation))
        authority.revoke(installation.pluginId)
        assertFalse(authority.valid(installation, old))
        foreground = false
        assertFalse(authority.reauthorize(installation))
        foreground = true
        assertTrue(authority.reauthorize(installation))
        val renewed = requireNotNull(authority.ticket(installation))
        assertFalse(authority.valid(installation, old))
        assertTrue(authority.valid(installation, renewed))
        assertTrue(authority.beginClear(installation.pluginId))
        assertFalse(authority.reauthorize(installation))
        assertFalse(authority.valid(installation, renewed))
        authority.endClear(installation.pluginId)
        active = replacement
        assertFalse(authority.reauthorize(installation))
        assertTrue(authority.reauthorize(replacement))
    }

    @Test
    fun queuedLoginChecksForegroundAndPermitAtLaunch() = runBlocking {
        val installation = ToolInstallationIdentity("plugin", "runtime")
        val permit = PlatformWebLoginPermit(installation)
        val gate = Mutex(locked = true)
        PlatformWebForeground.onResumed()
        try {
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                gate.withLock { permit.takeForLaunch(installation) { true } }
            }
            PlatformWebForeground.onPaused()
            gate.unlock()
            assertFalse(pending.await())
            PlatformWebForeground.onResumed()
            permit.revoke()
            assertFalse(permit.takeForLaunch(installation) { true })
        } finally {
            PlatformWebForeground.onPaused()
        }
    }

    @Test
    fun failedInterruptedOrReplacedCleanupNeverCommitsUninstall() = runBlocking {
        var current = true
        var commits = 0
        assertFalse(clearWebBeforeCommit({ current }, { false }, { commits++ }))
        assertEquals(0, commits)
        assertTrue(runCatching {
            clearWebBeforeCommit({ current }, { throw CancellationException("interrupted") }, { commits++ })
        }.isFailure)
        assertEquals(0, commits)
        assertFalse(clearWebBeforeCommit({ current }, { current = false; true }, { commits++ }))
        assertEquals(0, commits)
        current = true
        assertTrue(clearWebBeforeCommit({ current }, { true }, { commits++ }))
        assertEquals(1, commits)
    }

    @Test
    fun updateCancelsLoginBeforePackageWorkAndRestoresOnlyFreshAuthorityOnFailure() = runBlocking {
        val installation = ToolInstallationIdentity("plugin", "runtime")
        val authority = PlatformWebAuthority({ it == installation }, { true })
        assertTrue(authority.bind(installation))
        val old = requireNotNull(authority.ticket(installation))
        val login = PlatformWebLoginPermit(installation)
        val events = mutableListOf<String>()
        PlatformWebForeground.onResumed()
        val result = try {
            runPlatformWebUpdate(
                begin = { authority.beginUpdate("plugin", installation) },
                cancel = {
                    events += "cancel"
                    assertFalse(authority.valid(installation, old))
                    assertFalse(login.takeForLaunch(installation) { authority.valid(installation, old) })
                    assertFalse(authority.reauthorize(installation))
                },
                update = { events += "update"; "failed" },
                finish = { grant ->
                    events += "finish"
                    authority.endClear("plugin")
                    grant.previous?.let { authority.bindAtEpoch(it, grant.epoch) }
                },
            )
        } finally {
            PlatformWebForeground.onPaused()
        }
        assertEquals("failed", result)
        assertEquals(listOf("cancel", "update", "finish"), events)
        assertFalse(authority.valid(installation, old))
        assertTrue(authority.valid(installation, requireNotNull(authority.ticket(installation))))
    }

    @Test
    fun interruptedUpdateDoesNotRestoreAStoppedOrReplacedRuntime() = runBlocking {
        val installation = ToolInstallationIdentity("plugin", "runtime")
        val replacement = ToolInstallationIdentity("plugin", "replacement")
        var active = installation
        val authority = PlatformWebAuthority({ it == active }, { true })
        assertTrue(authority.bind(installation))
        val old = requireNotNull(authority.ticket(installation))
        var finished = false
        assertTrue(runCatching {
            runPlatformWebUpdate<String>(
                begin = { authority.beginUpdate("plugin", installation) },
                cancel = {},
                update = {
                    // A separate stop revokes the update's restoration ticket.
                    authority.revoke("plugin")
                    throw CancellationException("interrupted")
                },
                finish = { grant ->
                    authority.endClear("plugin")
                    grant.previous?.let { authority.bindAtEpoch(it, grant.epoch) }
                    finished = true
                },
            )
        }.isFailure)
        assertTrue(finished)
        assertFalse(authority.valid(installation, old))
        assertEquals(null, authority.ticket(installation))
        active = replacement
        assertFalse(authority.bindAtEpoch(installation, authority.epoch("plugin")))
        assertTrue(authority.bind(replacement))
    }

    @Test
    fun stableProfileChangesOnlyForAnotherInstallationAndOldCleanupIsRetryable() {
        val root = Files.createTempDirectory("platform-web-update-test").toFile()
        try {
            val registry = root.resolve("registry").apply { mkdirs() }
            val previous = PlatformWebProtocol.profile("plugin", "old")
            val current = PlatformWebProtocol.profile("plugin", "new")
            val other = PlatformWebProtocol.profile("other-plugin", "old")
            assertEquals(previous, PlatformWebProtocol.profile("plugin", "old"))
            assertNotEquals(previous, current)
            assertEquals(emptyList<String>(), PlatformWebProtocol.obsoleteProfiles(listOf(previous), "plugin", "old"))
            assertEquals(listOf(previous), PlatformWebProtocol.obsoleteProfiles(listOf(previous, current), "plugin", "new"))
            for (profile in listOf(previous, current, other)) {
                registry.resolve(profile).writeText("")
                root.resolve("app_webview_${PlatformWebFiles.suffix(PlatformWebMode.AUTH, profile)}").mkdirs()
            }
            // A failed attempt leaves the old registration available for retry.
            assertFalse(PlatformWebFiles.removeProfileAt(root, registry, "../invalid"))
            assertTrue(registry.resolve(previous).exists())
            assertTrue(PlatformWebFiles.removeProfileAt(root, registry, previous))
            assertTrue(PlatformWebFiles.removeProfileAt(root, registry, previous))
            assertTrue(registry.resolve(current).exists())
            assertTrue(registry.resolve(other).exists())
            assertTrue(root.resolve("app_webview_${PlatformWebFiles.suffix(PlatformWebMode.AUTH, current)}").exists())
            assertTrue(root.resolve("app_webview_${PlatformWebFiles.suffix(PlatformWebMode.AUTH, other)}").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
