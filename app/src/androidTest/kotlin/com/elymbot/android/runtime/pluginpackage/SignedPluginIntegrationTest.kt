package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformMediaReplyHandle
import com.elymbot.core.contract.PlatformMonitoringHandle
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformSegmentType
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageProvider
import com.elymbot.core.contract.PluginUsageResult
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.ScheduledTasksPluginHandle
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import java.io.File
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in device test of independently signed offline packages. The caller supplies
 * the packages and public key in targetContext.cacheDir/signed-plugin-integration.
 * No platform is started and no credential is configured.
 */
@RunWith(AndroidJUnit4::class)
class SignedPluginIntegrationTest {
    @Test
    fun wechatAlone() = exercise(listOf("wechat"))

    @Test
    fun webSearchAlone() = exercise(listOf("web-search"))

    @Test
    fun qqOfficialAlone() = exercise(listOf("qq-official"))

    @Test
    fun scheduledTasksAlone() = exercise(listOf("scheduled-tasks"))

    @Test
    fun allThreeTogether() = exercise(listOf("wechat", "web-search", "scheduled-tasks"))

    @Test
    fun allSixTogetherOffline() {
        assumeTrue(
            "Six signed offline fixtures were not requested",
            InstrumentationRegistry.getArguments().getString("signedPluginAllSix") == "true",
        )
        exercise(listOf("qq", "qq-official", "wechat", "telegram", "web-search", "scheduled-tasks"))
    }

    private fun exercise(pluginIds: List<String>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(
            "Signed offline fixtures were not requested",
            InstrumentationRegistry.getArguments().getString("signedPluginFixtures") == "true",
        )
        val context = instrumentation.targetContext
        val fixtures = File(context.cacheDir, "signed-plugin-integration")
        val keyFile = File(fixtures, "fixture.der")
        check(keyFile.isFile) { "Missing signed-plugin-integration/fixture.der" }
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyFile.readBytes()))
        val packages = pluginIds.associateWith { pluginId ->
            val file = File(fixtures, "$pluginId.elymbot-plugin")
            check(file.isFile) { "Missing signed-plugin-integration/$pluginId.elymbot-plugin" }
            // Version is checked against this expectation again after signature verification.
            val version = ZipFile(file).use { archive ->
                val entry = requireNotNull(archive.getEntry("manifest.json"))
                require(entry.size in 1L..65536L)
                val manifest = archive.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                JSONObject(manifest).getString("version")
            }
            file to PluginPackageExpectation(
                publisherId = "elymbot",
                pluginId = pluginId,
                version = version,
                hostApi = OfficialPluginDistributionConfiguration.CURRENT_HOST_API,
                supportedAbis = setOf("arm64-v8a"),
                trustedPublisherKey = key,
            )
        }
        val work = File(fixtures, "work-${UUID.randomUUID()}")
        check(work.mkdirs())
        val files = File(work, "files").apply { check(mkdir()) }
        val codeCache = File(work, "code-cache").apply { check(mkdir()) }
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getCodeCacheDir(): File = codeCache
        }
        val managers = mutableListOf<PluginRuntimeManager>()
        fun newManager() = PluginRuntimeManager(isolated).also { managers.add(it) }
        try {
            runBlocking {
                val initial = newManager()
                assertTrue(initial.restore { null }.isEmpty())
                val installed = pluginIds.associateWith { id ->
                    val (file, expectation) = packages.getValue(id)
                    initial.install(file, expectation).also {
                        assertTrue("$id failed to activate", it.enabled)
                        assertEquals(PluginInstanceAvailability.ACTIVE, it.availability)
                        assertTrue(initial.isActive(it.installationIdentity))
                    }
                }
                verifyContributions(initial, pluginIds)
                for (id in pluginIds) {
                    val identity = installed.getValue(id).installationIdentity
                    val disabled = initial.disable(id)
                    assertFalse(disabled.enabled)
                    assertFalse(initial.isActive(identity))
                    assertEquals(PluginToolAccessState.DISABLED, initial.toolAccessState(identity))
                    assertTrue(initial.activeRegistrations().none {
                        it.owner == ToolRegistrationOwner.Plugin(identity)
                    })
                }

                // Restore disabled state, then explicitly enable each package again.
                val resumed = newManager()
                val disabled = resumed.restore { reference -> packages[reference.pluginId]?.second }
                assertEquals(pluginIds.toSet(), disabled.map { it.pluginId }.toSet())
                assertTrue(disabled.all { !it.enabled })
                val enabled = pluginIds.associateWith { id ->
                    resumed.enable(id, packages.getValue(id).second).also {
                        assertEquals(PluginInstanceAvailability.ACTIVE, it.availability)
                        assertNotEquals(installed.getValue(id).installationIdentity, it.installationIdentity)
                    }
                }
                verifyContributions(resumed, pluginIds)

                // Reverify and load enabled packages from persisted state.
                val restored = newManager()
                val restoredStatuses = restored.restore { reference -> packages[reference.pluginId]?.second }
                assertEquals(pluginIds.toSet(), restoredStatuses.map { it.pluginId }.toSet())
                restoredStatuses.forEach {
                    assertEquals(PluginInstanceAvailability.ACTIVE, it.availability)
                    assertEquals(enabled.getValue(it.pluginId).installationIdentity, it.installationIdentity)
                }
                verifyContributions(restored, pluginIds)
                for (id in pluginIds) {
                    val identity = enabled.getValue(id).installationIdentity
                    assertTrue(restored.uninstall(id, deleteData = true))
                    assertFalse(restored.isActive(identity))
                    assertEquals(PluginToolAccessState.UNINSTALLED, restored.toolAccessState(identity))
                }
                assertTrue(restored.statusSnapshot().isEmpty())
                assertTrue(restored.activeRegistrations().isEmpty())
            }
        } finally {
            // Earlier restored handles also need closing. All state is confined to work.
            runBlocking {
                for (manager in managers.asReversed()) {
                    for (status in manager.statusSnapshot()) {
                        runCatching { manager.uninstall(status.pluginId, deleteData = true) }
                    }
                }
            }
            check(work.deleteRecursively()) { "Could not remove isolated plugin test data" }
        }
    }

    private suspend fun verifyContributions(manager: PluginRuntimeManager, pluginIds: List<String>) {
        val statuses = manager.statusSnapshot().associateBy { it.pluginId }
        assertEquals(pluginIds.toSet(), statuses.keys)
        val expected = mapOf(
            "wechat" to emptySet(),
            "web-search" to setOf("web_fetch", "web_search", "web_extract"),
            "scheduled-tasks" to setOf("elymbot.scheduled-tasks"),
            "qq-official" to setOf("qq_official_user_info"),
            "qq" to setOf("qq_friends", "qq_group_members", "qq_send", "qq_share", "qq_resource_read"),
            "telegram" to setOf("telegram_chat", "telegram_member", "telegram_file", "telegram_send"),
        )
        val registrations = manager.activeRegistrations()
        val discovery = manager.pluginToolDiscoverySnapshot()
        assertEquals(pluginIds.flatMap { expected.getValue(it) }.toSet(), registrations.map { it.source.definition.id }.toSet())
        assertEquals(registrations.map { it.source.definition.id }.toSet(), discovery.map { it.definition.id }.toSet())
        assertTrue(discovery.all { it.availability == PluginToolAvailability.AVAILABLE })
        for (id in pluginIds) {
            val identity = statuses.getValue(id).installationIdentity
            assertTrue(manager.isActive(identity))
            val owned = registrations.filter { it.owner == ToolRegistrationOwner.Plugin(identity) }
            assertEquals(expected.getValue(id), owned.map { it.source.definition.id }.toSet())
            when (id) {
                "wechat" -> {
                    assertTrue(manager.isPlatformInstallation(identity))
                    val capabilities = manager.withActivePluginHandle(id, identity, PlatformPluginHandle::class.java) { handle ->
                        assertEquals("wechat", handle.platformId)
                        assertTrue(handle.toolSources.isEmpty())
                        assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
                        assertFalse(handle is PlatformMonitoringHandle)
                        assertTrue(handle is PlatformMediaReplyHandle)
                        handle.capabilities
                    }
                    val scene = requireNotNull(capabilities?.scenes?.get(PlatformMessageScene.PRIVATE))
                    assertTrue(scene.receive && scene.send && scene.reply)
                    assertFalse(scene.history || scene.monitor || scene.nestedReply)
                    assertEquals(setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.AUDIO,
                        PlatformSegmentType.VIDEO, PlatformSegmentType.FILE), scene.segmentTypes)
                }
                "qq-official" -> {
                    assertTrue(manager.isPlatformInstallation(identity))
                    val platform = manager.withActivePluginHandle(id, identity, PlatformPluginHandle::class.java) { handle ->
                        assertEquals("qq-official", handle.platformId)
                        assertTrue(handle is PlatformMediaReplyHandle)
                        assertTrue(handle is com.elymbot.core.contract.PlatformDirectoryHandle)
                        assertTrue(handle is com.elymbot.core.contract.BotSettingsUiHandle)
                        assertFalse(handle is com.elymbot.core.contract.PluginConfigurationHandle)
                        assertFalse(handle is com.elymbot.core.contract.PlatformVerifiedConfigurationHandle)
                        assertFalse(handle is PlatformMonitoringHandle)
                        assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
                        assertFalse(handle.capabilities.identifiesHumanMessages)
                        handle.capabilities
                    }
                    assertEquals(setOf(PlatformAccountType.BOT), platform?.accountTypes)
                    assertEquals(setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP), platform?.scenes?.keys)
                    for (sceneId in setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP)) {
                        val scene = requireNotNull(platform?.scenes?.get(sceneId))
                        assertTrue(scene.receive && scene.send && scene.reply)
                        assertFalse(scene.history || scene.monitor || scene.nestedReply)
                        val expectedSegments = setOf(
                            PlatformSegmentType.TEXT,
                            PlatformSegmentType.IMAGE,
                            PlatformSegmentType.AUDIO,
                            PlatformSegmentType.VIDEO,
                            PlatformSegmentType.FILE,
                        )
                        assertEquals(expectedSegments, scene.segmentTypes)
                    }
                    for (toolId in expected.getValue(id)) {
                        val declaration = requireNotNull(manager.activeToolDeclaration(identity, toolId))
                        assertEquals(PluginToolAccess.ACCOUNT_READ, declaration.access)
                        assertTrue(declaration.requiresAccount && declaration.requiresTarget)
                    }
                }
                "qq", "telegram" -> {
                    assertTrue(manager.isPlatformInstallation(identity))
                    val checked = manager.withActivePluginHandle(id, identity, PlatformPluginHandle::class.java) { handle ->
                        assertEquals(id, handle.platformId)
                        assertEquals(PlatformRuntimePhase.STOPPED, handle.state.value.phase)
                        assertTrue(handle is PlatformMediaReplyHandle)
                        assertFalse(handle is PlatformMonitoringHandle)
                        assertEquals(
                            if (id == "qq") setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT)
                            else setOf(PlatformAccountType.BOT),
                            handle.capabilities.accountTypes,
                        )
                        if (id == "telegram") {
                            assertTrue(handle is com.elymbot.core.contract.PlatformDirectoryHandle)
                            assertTrue(handle is com.elymbot.core.contract.PlatformVerifiedConfigurationHandle)
                        }
                        true
                    }
                    assertEquals(true, checked)
                    for (toolId in expected.getValue(id)) {
                        val declaration = requireNotNull(manager.activeToolDeclaration(identity, toolId))
                        val isSend = toolId == id + "_send"
                        assertEquals(
                            if (isSend) PluginToolAccess.PLATFORM_ACTION else PluginToolAccess.ACCOUNT_READ,
                            declaration.access,
                        )
                        assertTrue(declaration.requiresAccount)
                        assertEquals(isSend, declaration.requiresTarget)
                    }
                }
                "web-search" -> {
                    assertFalse(manager.isPlatformInstallation(identity))
                    assertTrue(manager.isToolConfigured(identity, "web_fetch"))
                    assertFalse(manager.isToolConfigured(identity, "web_search"))
                    assertFalse(manager.isToolConfigured(identity, "web_extract"))
                    val usage = manager.withActivePluginHandle(id, identity, PluginUsageProvider::class.java) { it.queryUsage() }
                    assertEquals(PluginUsageResult.Failure(PluginUsageError.MISSING_KEY), usage)
                    for (tool in owned.filter { it.source.definition.id != "web_fetch" }) {
                        val toolId = tool.source.definition.id
                        val args = if (toolId == "web_search") """{"query":"test"}""" else """{"url":"https://example.com/"}"""
                        val result = tool.source.execute(
                            ModelToolCall("missing-key", toolId, args),
                            ToolExecutionContext("test", 1, "test", 1, ToolScope.MAIN_SESSION, installationIdentity = identity),
                        ) { }
                        assertEquals(ToolResultStatus.FAILED, result.status)
                        assertEquals("missing_key", JSONObject(result.content).getString("status"))
                    }
                }
                "scheduled-tasks" -> {
                    assertFalse(manager.isPlatformInstallation(identity))
                    val empty = manager.withActivePluginHandle(id, identity, ScheduledTasksPluginHandle::class.java) {
                        val now = Instant.now()
                        assertTrue(it.monitorChecks(identity, now).isEmpty())
                        assertTrue(it.activeMonitors(identity).isEmpty())
                        assertNull(it.nextWakeAt(now, identity))
                        true
                    }
                    assertEquals(true, empty)
                }
            }
        }
    }
}
