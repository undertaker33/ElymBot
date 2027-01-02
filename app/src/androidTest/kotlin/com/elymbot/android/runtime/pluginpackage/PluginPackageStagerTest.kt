package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PluginPackageStagerTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun configurationReadinessIsScopedToTheActiveInstanceAndEachDeclaration() = withPackageFixture { fixture ->
        val manager = PluginRuntimeManager(context)
        runBlocking {
            manager.restore { null }
            val identity = manager.install(fixture.createPackage(readTestDex()), fixture.expectation()).installationIdentity
            val probe = ProbePlatformHandle()
            val declarations = listOf(
                PluginToolDeclaration("web_fetch", PluginToolAccess.PUBLIC_READ),
                PluginToolDeclaration("web_search", PluginToolAccess.PUBLIC_READ, configurationKeys = setOf("search_key")),
                PluginToolDeclaration("web_extract", PluginToolAccess.PUBLIC_READ, configurationKeys = setOf("extract_key")),
            )
            replaceActiveHandleForTest(manager, identity, probe, declarations)
            try {
                assertTrue(manager.isToolConfigured(identity, "web_fetch"))
                assertFalse(manager.isToolConfigured(identity, "web_search"))
                assertFalse(manager.isToolConfigured(identity, "web_extract"))
                manager.updateConfiguredKeys(identity, setOf("search_key", "extract_key"))
                assertTrue(manager.isToolConfigured(identity, "web_search"))
                assertTrue(manager.isToolConfigured(identity, "web_extract"))
                manager.updateConfiguredKeys(identity, setOf("extract_key"))
                assertFalse(manager.isToolConfigured(identity, "web_search"))
                assertTrue(manager.isToolConfigured(identity, "web_extract"))
                val replaced = identity.copy(instanceId = "other-instance")
                manager.updateConfiguredKeys(replaced, setOf("search_key"))
                assertFalse(manager.isToolConfigured(replaced, "web_search"))
                assertFalse(manager.isToolConfigured(identity, "web_search"))
                manager.updateConfiguredKeys(identity, emptySet())
                assertFalse(manager.isToolConfigured(identity, "web_extract"))
                assertTrue(manager.isToolConfigured(identity, "web_fetch"))
            } finally {
                probe.state.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
                manager.uninstall(PLUGIN_ID, deleteData = true)
            }
        }
    }

    @Test
    fun platformStopMustSucceedBeforeReplacementDisableOrUninstall() = withPackageFixture { fixture ->
        val packageFile = fixture.createPackage(readTestDex())
        val update = fixture.createPackage(readTestDex(), version = "2.0.0")
        val manager = PluginRuntimeManager(context)
        runBlocking {
            manager.restore { null }
            val installed = manager.install(packageFile, fixture.expectation())
            val identity = installed.installationIdentity
            val probe = ProbePlatformHandle()
            replaceActiveHandleForTest(manager, identity, probe)
            val marker = File(requireNotNull(manager.activePluginDataDirectory(identity)), "retained-marker").apply { writeText("synthetic") }
            try {
                for (throws in listOf(false, true)) {
                    probe.throws = throws
                    for (operation in listOf<suspend () -> Unit>(
                        { manager.install(update, fixture.expectation(version = "2.0.0")); Unit },
                        { manager.disable(PLUGIN_ID); Unit },
                        { manager.uninstall(PLUGIN_ID, deleteData = true); Unit },
                    )) {
                        probe.state.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED)
                        val failure = runCatching { operation() }.exceptionOrNull()
                        assertTrue(failure is PluginPlatformStopException)
                        assertTrue(manager.isActive(identity))
                        assertEquals(identity, manager.statusSnapshot().single { it.pluginId == PLUGIN_ID }.installationIdentity)
                        assertTrue(marker.isFile)
                        assertFalse(probe.closed)
                    }
                }
                probe.throws = false
                probe.stopGate = CompletableDeferred()
                probe.stopEntered = CompletableDeferred()
                val cancelledUninstall = async { manager.uninstall(PLUGIN_ID, deleteData = true) }
                withTimeout(5_000) { probe.stopEntered.await() }
                cancelledUninstall.cancelAndJoin()
                assertTrue(manager.isActive(identity))
                assertEquals(identity, manager.statusSnapshot().single { it.pluginId == PLUGIN_ID }.installationIdentity)
                assertTrue(marker.isFile)
                assertFalse(probe.closed)
                probe.stopGate = CompletableDeferred()
                probe.stopEntered = CompletableDeferred()
                val disabling = async { manager.disable(PLUGIN_ID) }
                withTimeout(5_000) { probe.stopEntered.await() }
                assertFalse(manager.isActive(identity))
                assertEquals(null, withTimeout(5_000) {
                    manager.withActivePluginHandle(PLUGIN_ID, identity, PlatformPluginHandle::class.java) { true }
                })
                probe.stopGate?.complete(Unit)
                val disabled = disabling.await()
                assertFalse(disabled.enabled)
                assertTrue(probe.closed)
                assertTrue(marker.isFile)
            } finally {
                probe.stopGate?.complete(Unit)
                runCatching { manager.uninstall(PLUGIN_ID, deleteData = true) }
            }
        }
    }

    private fun replaceActiveHandleForTest(
        manager: PluginRuntimeManager,
        identity: ToolInstallationIdentity,
        handle: PlatformPluginHandle,
        declarations: List<PluginToolDeclaration> = emptyList(),
    ) {
        val field = PluginRuntimeManager::class.java.getDeclaredField("active").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val active = field.get(manager) as MutableMap<String, LoadedPluginRuntime>
        val original = requireNotNull(active[identity.pluginId])
        val replacement = LoadedPluginRuntime(
            manifest = original.manifest, installationIdentity = identity,
            packageDirectory = original.packageDirectory, dataDirectory = original.dataDirectory,
            registrations = emptyList(), pluginHandle = handle, classLoader = original.classLoader,
            optimizedDirectory = File(context.cacheDir, "synthetic-platform-optimized"),
            toolDeclarations = declarations.associateBy { it.toolId },
        )
        original.close()
        active[identity.pluginId] = replacement
    }

    private class ProbePlatformHandle : PlatformPluginHandle {
        override val platformId = PLUGIN_ID
        override val toolSources: List<ToolSource> = emptyList()
        override val state = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.CONNECTED))
        var throws = false
        var closed = false
        var stopGate: CompletableDeferred<Unit>? = null
        var stopEntered = CompletableDeferred<Unit>()
        override suspend fun stop() {
            stopEntered.complete(Unit)
            stopGate?.await()
            if (throws) throw IllegalStateException("Synthetic stop failure")
            state.value = PlatformRuntimeState(if (stopGate == null) PlatformRuntimePhase.FAILED else PlatformRuntimePhase.STOPPED)
        }
        override fun close() { closed = true }
        override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) = error("Unexpected start")
        override suspend fun refreshLogin() = error("Unexpected login")
        override suspend fun reconnect() = error("Unexpected reconnect")
        override suspend fun logout() = error("Unexpected logout")
        override suspend fun send(request: com.elymbot.core.contract.PlatformOutboundMessage): com.elymbot.core.contract.PlatformDeliveryResult = error("Unexpected send")
        override suspend fun copyMedia(reference: com.elymbot.core.contract.MediaResourceReference, destination: java.io.OutputStream, maxBytes: Long): com.elymbot.core.contract.PlatformMediaReadResult = error("Unexpected media")
    }

    @Test
    fun legacySignedInstallationCannotRestoreOrDonateDataToV2() = withPackageFixture { fixture ->
        val legacy = fixture.createPackage(readTestDex(), hostApi = "elymbot-plugin-api-v1")
        val current = fixture.createPackage(readTestDex(), version = "2.0.0")
        val packageId = UUID.randomUUID().toString()
        val instanceId = UUID.randomUUID().toString()
        val root = File(context.filesDir, "plugin-packages")
        val state = File(root, "state/$PLUGIN_ID.properties")
        val installed = File(root, "installed/$PLUGIN_ID/$packageId")
        val oldData = File(root, "data/$PLUGIN_ID/$packageId")
        check(!state.exists() && !installed.exists() && !oldData.exists())
        val manager = PluginRuntimeManager(context)
        runBlocking {
            try {
                val staged = PluginPackageStager(context).stage(legacy, fixture.expectation(hostApi = "elymbot-plugin-api-v1"))
                Files.createDirectories(installed.parentFile!!.toPath())
                Files.move(staged.directory.toPath(), installed.toPath())
                Files.createDirectories(state.parentFile!!.toPath())
                val properties = java.util.Properties().apply {
                    setProperty("formatVersion", "1")
                    setProperty("pluginId", PLUGIN_ID)
                    setProperty("publisherId", PUBLISHER_ID)
                    setProperty("version", VERSION)
                    setProperty("packageId", packageId)
                    setProperty("instanceId", instanceId)
                    setProperty("enabled", "true")
                }
                state.outputStream().use { properties.store(it, null) }
                assertTrue(oldData.mkdirs())
                File(oldData, "legacy-marker").writeText("synthetic")
                val restored = manager.restore { fixture.expectation(version = it.version) }.single { it.pluginId == PLUGIN_ID }
                assertEquals(PluginInstanceAvailability.UNAVAILABLE, restored.availability)
                assertTrue(runCatching { manager.enable(PLUGIN_ID, fixture.expectation()) }.isFailure)
                assertTrue(runCatching { manager.install(legacy, fixture.expectation()) }.isFailure)
                val updated = manager.install(current, fixture.expectation(version = "2.0.0"))
                assertTrue(manager.activeInstallationId(updated.installationIdentity) != packageId)
                assertFalse(requireNotNull(manager.activePluginDataDirectory(updated.installationIdentity)).resolve("legacy-marker").exists())
            } finally {
                runCatching { manager.uninstall(PLUGIN_ID, deleteData = true) }
                PluginOwnedDirectoryCleaner(context.filesDir).deleteInstallationData(PLUGIN_ID, packageId)
            }
        }
    }

    @Test
    fun compatibleUpdateRetainsInstallationDataAndRejectsInvalidCandidates() = withPackageFixture { fixture ->
        val manager = PluginRuntimeManager(context)
        val firstPackage = fixture.createPackage(readTestDex())
        val update = fixture.createPackage(readTestDex(), version = "2.0.0")
        val invalid = fixture.createPackage(readTestDex(), version = "2.0.0", signatureTransform = {
            it.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        })
        runBlocking {
            manager.restore { null }
            try {
                val first = manager.install(firstPackage, fixture.expectation())
                val installationId = requireNotNull(manager.activeInstallationId(first.installationIdentity))
                val data = requireNotNull(manager.activePluginDataDirectory(first.installationIdentity))
                val marker = File(data, "synthetic-update-marker").apply { writeText("retained") }
                assertTrue(runCatching { manager.install(invalid, fixture.expectation(version = "2.0.0")) }.isFailure)
                System.setProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY, "true")
                try {
                    assertTrue(runCatching { manager.install(update, fixture.expectation(version = "2.0.0")) }.isFailure)
                } finally {
                    System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                }
                assertTrue(manager.isActive(first.installationIdentity))
                assertEquals(installationId, manager.activeInstallationId(first.installationIdentity))
                assertEquals("retained", marker.readText())
                val updated = manager.install(update, fixture.expectation(version = "2.0.0"))
                assertFalse(manager.isActive(first.installationIdentity))
                assertEquals(installationId, manager.activeInstallationId(updated.installationIdentity))
                assertEquals(data, manager.activePluginDataDirectory(updated.installationIdentity))
                val restored = PluginRuntimeManager(context)
                val status = restored.restore { fixture.expectation(version = it.version) }.single { it.pluginId == PLUGIN_ID }
                assertEquals(installationId, restored.activeInstallationId(status.installationIdentity))
                assertEquals("retained", requireNotNull(restored.activePluginDataDirectory(status.installationIdentity)).resolve(marker.name).readText())
                assertTrue(restored.uninstall(PLUGIN_ID, deleteData = true))
                assertFalse(data.exists())
            } finally {
                System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                runCatching { manager.uninstall(PLUGIN_ID, deleteData = true) }
            }
        }
    }

    @Test
    fun rejectsLegacyHostApiAndIsolatesReinstallationData() = withPackageFixture { fixture ->
        val manager = PluginRuntimeManager(context)
        val packageFile = fixture.createPackage(readTestDex())
        runBlocking {
            manager.restore { null }
            try {
                val legacy = runCatching {
                    manager.install(packageFile, fixture.expectation(hostApi = "elymbot-plugin-api-v1"))
                }.exceptionOrNull()
                assertTrue(legacy is IllegalArgumentException)
                val first = manager.install(packageFile, fixture.expectation())
                val installationId = requireNotNull(manager.activeInstallationId(first.installationIdentity))
                val restored = PluginRuntimeManager(context)
                val legacyExpectation = fixture.expectation(hostApi = "elymbot-plugin-api-v1")
                val restoredStatus = restored.restore { legacyExpectation }.single { it.pluginId == PLUGIN_ID }
                assertEquals(PluginInstanceAvailability.UNAVAILABLE, restoredStatus.availability)
                assertFalse(restored.isActive(first.installationIdentity))
                assertTrue(runCatching { restored.enable(PLUGIN_ID, legacyExpectation) }.isFailure)
                val directory = requireNotNull(manager.activePluginDataDirectory(first.installationIdentity))
                val marker = File(directory, "synthetic-marker").apply { writeText("synthetic") }
                assertTrue(manager.uninstall(PLUGIN_ID, deleteData = false))
                assertEquals(null, manager.activeIdentity(PLUGIN_ID, installationId))
                val next = manager.install(packageFile, fixture.expectation())
                assertTrue(installationId != manager.activeInstallationId(next.installationIdentity))
                assertFalse(requireNotNull(manager.activePluginDataDirectory(next.installationIdentity)).resolve("synthetic-marker").exists())
                assertTrue(marker.isFile)
                assertTrue(PluginOwnedDirectoryCleaner(context.filesDir).deleteInstallationData(PLUGIN_ID, installationId))
            } finally {
                manager.uninstall(PLUGIN_ID, deleteData = true)
            }
        }
    }

    @Test
    fun stagesSignedReleaseIntoPrivateDirectory() = withPackageFixture { fixture ->
        val declaredPayload = "synthetic dex bytes".toByteArray(StandardCharsets.UTF_8)
        val packageFile = fixture.createPackage(declaredPayload)

        val staged = runBlocking { PluginPackageStager(context).stage(packageFile, fixture.expectation()) }
        try {
            assertEquals(PLUGIN_ID, staged.manifest.pluginId)
            assertEquals(VERSION, staged.manifest.version)
            assertEquals(PUBLISHER_ID, staged.manifest.publisherId)
            assertEquals(SYNTHETIC_ENTRY_CLASS, staged.manifest.entryClass)
            assertTrue(staged.directory.canonicalPath.startsWith(context.filesDir.canonicalPath))
            val pluginJar = File(staged.directory, "payload/plugin.jar")
            assertFalse(pluginJar.canWrite())
            ZipFile(pluginJar).use { jar ->
                assertArrayEquals(declaredPayload, jar.getInputStream(jar.getEntry("classes.dex")).use { it.readBytes() })
            }
            assertTrue(File(staged.directory, "manifest.json").isFile)
            assertTrue(File(staged.directory, "signature.bin").isFile)
        } finally {
            staged.directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsPayloadDigestMismatchAndPreservesActiveVersion() = withPackageFixture { fixture ->
        val declaredPayload = "signed content".toByteArray(StandardCharsets.UTF_8)
        val tamperedPayload = "faked content!".toByteArray(StandardCharsets.UTF_8)
        val packageFile = fixture.createPackage(declaredPayload, actualPayload = tamperedPayload)
        val activeMarker = fixture.createActiveVersionMarker()
        val oldBytes = activeMarker.readBytes()
        try {
            val failure = assertRejected(packageFile, fixture.expectation())

            assertEquals("Package payload integrity check failed", failure.message)
            assertArrayEquals(oldBytes, activeMarker.readBytes())
            assertTrue(activeMarker.exists())
            assertNoStagedPackage()
        } finally {
            activeMarker.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun rejectsWrongRequestedIdentityOrVersionBeforeStaging() = withPackageFixture { fixture ->
        val packageFile = fixture.createPackage("plugin".toByteArray(StandardCharsets.UTF_8))

        assertRejected(packageFile, fixture.expectation(pluginId = "other-plugin"))
        assertRejected(packageFile, fixture.expectation(version = "2.0.0"))
        assertNoStagedPackage()
    }

    @Test
    fun rejectsHostApiAndAbiMismatchBeforeStaging() = withPackageFixture { fixture ->
        val packageFile = fixture.createPackage("plugin".toByteArray(StandardCharsets.UTF_8))

        assertRejected(packageFile, fixture.expectation(hostApi = "different-host"))
        assertRejected(packageFile, fixture.expectation(supportedAbis = setOf("x86_64")))
        assertNoStagedPackage()
    }

    @Test
    fun rejectsTamperedManifestSignatureAndUnsafePayloadPath() = withPackageFixture { fixture ->
        val payload = "plugin".toByteArray(StandardCharsets.UTF_8)
        val tamperedSignaturePackage = fixture.createPackage(
            payload = payload,
            signatureTransform = { it.copyOf().apply { this[0] = (this[0].toInt() xor 0x01).toByte() } },
        )
        assertRejected(tamperedSignaturePackage, fixture.expectation())

        val unsafePathPackage = fixture.createPackage(payload = payload, path = "../escape.dex")
        assertRejected(unsafePathPackage, fixture.expectation())
        assertFalse(File(fixture.root, "escape.dex").exists())
        assertNoStagedPackage()
    }

    @Test
    fun unavailableInstalledPluginCanBeReplacedByVerifiedUpdate() = withPackageFixture { fixture ->
        val manager = PluginRuntimeManager(context)
        try {
            runBlocking {
                manager.restore { null }
                System.setProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY, "true")
                val initial = manager.install(fixture.createPackage(readTestDex()), fixture.expectation())
                assertEquals(PluginInstanceAvailability.UNAVAILABLE, initial.availability)
                System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                val update = fixture.createPackage(readTestDex(), version = "2.0.0")
                val installed = manager.install(update, fixture.expectation(version = "2.0.0"))
                assertEquals(PluginInstanceAvailability.ACTIVE, installed.availability)
                assertEquals("2.0.0", installed.version)
                assertTrue(installed.installationIdentity != initial.installationIdentity)
                assertTrue(manager.isActive(installed.installationIdentity))
            }
        } finally {
            System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
            runBlocking { if (manager.isRestorationComplete) manager.uninstall(PLUGIN_ID, deleteData = true) }
        }
    }

    @Test
    fun loadsRealDexRetriesUnavailableFirstInstallAndRestoresHostIdentity() = withPackageFixture { fixture ->
        System.clearProperty(SYNTHETIC_CLOSED_INSTANCE_PROPERTY)
        System.clearProperty(SYNTHETIC_PREPARED_INSTANCE_PROPERTY)
        System.clearProperty(SYNTHETIC_DATA_DIRECTORY_PROPERTY)
        System.setProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY, "0")
        System.setProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY, "true")
        val packageFile = fixture.createPackage(readTestDex())
        val manager = PluginRuntimeManager(context)
        var recoveredManager: PluginRuntimeManager? = null

        try {
            runBlocking {
                manager.restore { null }
                val unavailable = manager.install(packageFile, fixture.expectation())
                val originalIdentity = unavailable.installationIdentity
                assertEquals(PluginInstanceAvailability.UNAVAILABLE, unavailable.availability)
                assertTrue(unavailable.enabled)
                assertFalse(manager.isActive(originalIdentity))
                assertTrue(manager.activeRegistrations().isEmpty())
                assertEquals("1", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))
                assertTrue(File(context.filesDir, "plugin-packages/installed/$PLUGIN_ID").listFiles().orEmpty().isNotEmpty())

                val installedPackage = File(context.filesDir, "plugin-packages/installed/$PLUGIN_ID")
                    .listFiles().orEmpty().single()
                val payloadRoot = File(installedPackage, "payload")
                val signedManifest = File(installedPackage, "manifest.json").readBytes()
                val signedSignature = File(installedPackage, "signature.bin").readBytes()
                val signedPluginJar = File(payloadRoot, PLUGIN_JAR_PATH).readBytes()
                val artProfile = File(payloadRoot, LEGACY_ART_PROFILE_PATH)
                val artProfileBytes = byteArrayOf(0x70, 0x72, 0x6f, 0x66)
                Files.createDirectories(artProfile.parentFile!!.toPath())
                PluginPackageStager(context).verifyInstalledPackage(installedPackage, fixture.expectation())
                artProfile.writeBytes(artProfileBytes)

                val unsignedPayload = File(artProfile.parentFile, "unsigned.bin").apply {
                    writeBytes(byteArrayOf(0x01))
                }
                val unsignedPayloadFailure = runCatching {
                    manager.enable(PLUGIN_ID, fixture.expectation())
                }.exceptionOrNull()
                assertTrue("Unrelated installed files must remain rejected", unsignedPayloadFailure is PluginPackageException)
                assertTrue(unsignedPayload.delete())

                assertTrue(artProfile.delete())
                val profileTarget = File(fixture.root, "profile-target.prof").apply { writeBytes(artProfileBytes) }
                Files.createSymbolicLink(artProfile.toPath(), profileTarget.toPath())
                val symbolicProfileFailure = runCatching {
                    manager.enable(PLUGIN_ID, fixture.expectation())
                }.exceptionOrNull()
                assertTrue("Symbolic ART profiles must remain rejected", symbolicProfileFailure is PluginPackageException)
                Files.delete(artProfile.toPath())
                artProfile.writeBytes(artProfileBytes)

                System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                val retried = manager.enable(PLUGIN_ID, fixture.expectation())
                assertEquals(PluginInstanceAvailability.ACTIVE, retried.availability)
                assertEquals(originalIdentity, retried.installationIdentity)
                assertTrue(manager.isActive(originalIdentity))
                assertEquals("2", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))
                assertEquals(originalIdentity.instanceId, System.getProperty(SYNTHETIC_PREPARED_INSTANCE_PROPERTY))
                assertRuntimeJarCopy(signedPluginJar, originalIdentity.instanceId)
                assertArrayEquals(signedManifest, File(installedPackage, "manifest.json").readBytes())
                assertArrayEquals(signedSignature, File(installedPackage, "signature.bin").readBytes())
                assertArrayEquals(signedPluginJar, File(payloadRoot, PLUGIN_JAR_PATH).readBytes())
                assertArrayEquals(artProfileBytes, artProfile.readBytes())

                val registration = manager.activeRegistrations()
                    .single { it.owner == ToolRegistrationOwner.Plugin(originalIdentity) }
                assertEquals("synthetic.runtime-tool", registration.source.definition.id)
                assertEquals("synthetic_runtime_tool", registration.source.definition.name)
                assertEquals(ToolRegistrationOwner.Plugin(originalIdentity), registration.owner)
                val installationId = requireNotNull(manager.activeInstallationId(originalIdentity))
                val expectedDataDirectory = File(context.filesDir, "plugin-packages/data/$PLUGIN_ID/$installationId").canonicalPath
                assertEquals(expectedDataDirectory, System.getProperty(SYNTHETIC_DATA_DIRECTORY_PROPERTY))

                val disabled = manager.disable(PLUGIN_ID)
                assertEquals(PluginInstanceAvailability.INVALIDATED, disabled.availability)
                assertEquals(originalIdentity.instanceId, System.getProperty(SYNTHETIC_CLOSED_INSTANCE_PROPERTY))
                val reenabled = manager.enable(PLUGIN_ID, fixture.expectation())
                assertTrue(reenabled.installationIdentity.instanceId != originalIdentity.instanceId)
                assertEquals(null, manager.activeInstallationId(originalIdentity))
                assertEquals(installationId, manager.activeInstallationId(reenabled.installationIdentity))
                assertEquals(reenabled.installationIdentity, manager.activeIdentity(PLUGIN_ID, installationId))
                assertEquals(PluginInstanceAvailability.ACTIVE, reenabled.availability)
                assertEquals("3", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))
                assertEquals(
                    reenabled.installationIdentity.instanceId,
                    System.getProperty(SYNTHETIC_PREPARED_INSTANCE_PROPERTY),
                )
                assertRuntimeJarCopy(signedPluginJar, reenabled.installationIdentity.instanceId)

                val invalidUpdate = fixture.createPackage(
                    payload = readTestDex(),
                    version = "2.0.0",
                    entryClass = "com.elymbot.android.runtime.pluginpackage.MissingEntrypoint",
                )
                val updateFailure = runCatching {
                    manager.install(invalidUpdate, fixture.expectation(version = "2.0.0"))
                }.exceptionOrNull()
                assertTrue("Invalid candidate should fail preparation", updateFailure is PluginRuntimeLoadException)
                assertTrue(manager.isActive(reenabled.installationIdentity))
                assertEquals("1.2.3", manager.statusSnapshot().single { it.pluginId == PLUGIN_ID }.version)

                val restored = PluginRuntimeManager(context)
                recoveredManager = restored
                val restoredStatuses = restored.restore { reference ->
                    if (reference.pluginId == PLUGIN_ID) {
                        fixture.expectation(pluginId = reference.pluginId, version = reference.version)
                    } else {
                        null
                    }
                }
                val restoredStatus = restoredStatuses.single { it.pluginId == PLUGIN_ID }
                assertEquals(reenabled.installationIdentity, restoredStatus.installationIdentity)
                assertEquals(PluginInstanceAvailability.ACTIVE, restoredStatus.availability)
                assertTrue(restored.isActive(reenabled.installationIdentity))
                assertEquals(
                    ToolRegistrationOwner.Plugin(reenabled.installationIdentity),
                    restored.activeRegistrations()
                        .single { it.owner == ToolRegistrationOwner.Plugin(reenabled.installationIdentity) }
                        .owner,
                )
                assertEquals("4", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))
                assertEquals(
                    reenabled.installationIdentity.instanceId,
                    System.getProperty(SYNTHETIC_PREPARED_INSTANCE_PROPERTY),
                )
                assertRuntimeJarCopy(signedPluginJar, reenabled.installationIdentity.instanceId)
                assertArrayEquals(signedManifest, File(installedPackage, "manifest.json").readBytes())
                assertArrayEquals(signedSignature, File(installedPackage, "signature.bin").readBytes())
                assertArrayEquals(signedPluginJar, File(payloadRoot, PLUGIN_JAR_PATH).readBytes())
                assertArrayEquals(artProfileBytes, artProfile.readBytes())
            }
        } finally {
            System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
            runCatching {
                runBlocking { recoveredManager?.uninstall(PLUGIN_ID, deleteData = true) }
            }
            runCatching {
                runBlocking {
                    if (manager.isRestorationComplete) manager.uninstall(PLUGIN_ID, deleteData = true)
                }
            }
            System.clearProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY)
            System.clearProperty(SYNTHETIC_DATA_DIRECTORY_PROPERTY)
            System.clearProperty(SYNTHETIC_PREPARED_INSTANCE_PROPERTY)
            System.clearProperty(SYNTHETIC_CLOSED_INSTANCE_PROPERTY)
        }
    }

    private fun assertRejected(
        packageFile: File,
        expectation: PluginPackageExpectation,
    ): PluginPackageException {
        val failure = runCatching {
            runBlocking { PluginPackageStager(context).stage(packageFile, expectation) }
        }.exceptionOrNull()
        assertTrue("Expected an invalid plugin package to be rejected", failure is PluginPackageException)
        return failure as PluginPackageException
    }

    private fun assertNoStagedPackage() {
        val stagingRoot = File(context.filesDir, "plugin-packages/staging")
        assertTrue(stagingRoot.listFiles().orEmpty().isEmpty())
    }

    private fun assertRuntimeJarCopy(expectedJar: ByteArray, instanceId: String) {
        val runtimeJar = File(context.codeCacheDir, "plugin-runtime/$PLUGIN_ID/$instanceId/$PLUGIN_JAR_PATH")
        assertTrue("Runtime jar copy should exist in host code cache", runtimeJar.isFile)
        assertFalse("Runtime jar copy should be read-only", runtimeJar.canWrite())
        assertArrayEquals(expectedJar, runtimeJar.readBytes())
        ZipFile(runtimeJar).use { jar ->
            assertArrayEquals(
                ROOTFS_FIXTURE_CONTENT.toByteArray(StandardCharsets.UTF_8),
                jar.getInputStream(jar.getEntry(ROOTFS_FIXTURE_ENTRY)).use { it.readBytes() },
            )
        }
    }

    private fun readTestDex(): ByteArray {
        return InstrumentationRegistry.getInstrumentation().context.assets
            .open(PLUGIN_FIXTURE_DEX_ASSET)
            .use { it.readBytes() }
    }

    private fun withPackageFixture(block: (PackageFixture) -> Unit) {
        val cacheDirectory = context.cacheDir
        Files.createDirectories(cacheDirectory.toPath())
        val root = Files.createTempDirectory(cacheDirectory.toPath(), "t02-plugin-package-").toFile()
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val fixture = PackageFixture(root, keyPair)
        try {
            block(fixture)
        } finally {
            root.deleteRecursively()
        }
    }

    private inner class PackageFixture(
        val root: File,
        private val keyPair: KeyPair,
    ) {
        fun expectation(
            pluginId: String = PLUGIN_ID,
            version: String = VERSION,
            hostApi: String = HOST_API,
            supportedAbis: Set<String> = setOf(ABI),
        ) = PluginPackageExpectation(
            publisherId = PUBLISHER_ID,
            pluginId = pluginId,
            version = version,
            hostApi = hostApi,
            supportedAbis = supportedAbis,
            trustedPublisherKey = keyPair.public,
        )

        fun createPackage(
            payload: ByteArray,
            actualPayload: ByteArray = payload,
            path: String = PLUGIN_JAR_PATH,
            signatureTransform: ((ByteArray) -> ByteArray)? = null,
            version: String = VERSION,
            entryClass: String = SYNTHETIC_ENTRY_CLASS,
            hostApi: String = HOST_API,
        ): File {
            val declaredPluginJar = createPluginJar(payload)
            val actualPluginJar = createPluginJar(actualPayload)
            val manifest = manifest(declaredPluginJar, path, version, entryClass, hostApi)
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(keyPair.private)
                update(manifest.toByteArray(StandardCharsets.UTF_8))
                sign()
            }
            val packagedSignature = signatureTransform?.invoke(signature) ?: signature
            val packageFile = File(root, "${UUID.randomUUID()}.elymbot-plugin")
            ZipOutputStream(FileOutputStream(packageFile)).use { output ->
                output.writeEntry("manifest.json", manifest.toByteArray(StandardCharsets.UTF_8))
                output.writeEntry("signature.bin", packagedSignature)
                output.writeEntry("payload/$path", actualPluginJar)
            }
            return packageFile
        }

        fun createActiveVersionMarker(): File {
            val active = File(context.filesDir, "plugin-packages/active/test-${UUID.randomUUID()}")
            assertTrue(active.mkdirs())
            return File(active, "version.marker").apply { writeText("old-active-version") }
        }

        private fun manifest(pluginJar: ByteArray, path: String, version: String, entryClass: String, hostApi: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(pluginJar).toHex()
            return """
                {
                  "formatVersion": 1,
                  "publisherId": "$PUBLISHER_ID",
                  "pluginId": "$PLUGIN_ID",
                  "version": "$version",
                  "hostApi": "$hostApi",
                  "abis": ["$ABI"],
                  "entryClass": "$entryClass",
                  "files": [{"path": "$path", "size": ${pluginJar.size}, "sha256": "$digest"}]
                }
            """.trimIndent()
        }

        private fun createPluginJar(dexBytes: ByteArray): ByteArray {
            val outputBytes = ByteArrayOutputStream()
            ZipOutputStream(outputBytes).use { output ->
                val crc = CRC32().apply { update(dexBytes) }
                val entry = ZipEntry("classes.dex").apply {
                    method = ZipEntry.STORED
                    size = dexBytes.size.toLong()
                    compressedSize = dexBytes.size.toLong()
                    this.crc = crc.value
                }
                output.putNextEntry(entry)
                output.write(dexBytes)
                output.closeEntry()
                output.putNextEntry(ZipEntry(ROOTFS_FIXTURE_ENTRY))
                output.write(ROOTFS_FIXTURE_CONTENT.toByteArray(StandardCharsets.UTF_8))
                output.closeEntry()
            }
            return outputBytes.toByteArray()
        }

        private fun ByteArray.toHex(): String = joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun ZipOutputStream.writeEntry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private companion object {
        const val PUBLISHER_ID = "official.example"
        const val PLUGIN_ID = "sample-plugin"
        const val VERSION = "1.2.3"
        const val HOST_API = "elymbot-plugin-api-v2"
        const val ABI = "arm64-v8a"
        const val PLUGIN_JAR_PATH = "plugin.jar"
        const val LEGACY_ART_PROFILE_PATH = "oat/plugin.jar.cur.prof"
        const val ROOTFS_FIXTURE_ENTRY = "rootfs/etc/fixture.txt"
        const val ROOTFS_FIXTURE_CONTENT = "fixture rootfs resource"
        const val PLUGIN_FIXTURE_DEX_ASSET = "plugin-fixtures/signed-dex-plugin.dex"
        const val SYNTHETIC_ENTRY_CLASS = "com.elymbot.testfixture.SignedDexPluginEntrypoint"
    }
}

private const val SYNTHETIC_PREPARED_INSTANCE_PROPERTY = "elymbot.test.dex.prepared-instance"
private const val SYNTHETIC_CLOSED_INSTANCE_PROPERTY = "elymbot.test.dex.closed-instance"
private const val SYNTHETIC_DATA_DIRECTORY_PROPERTY = "elymbot.test.dex.data-directory"
private const val SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY = "elymbot.test.dex.prepare-attempts"
private const val SYNTHETIC_PREPARE_FAIL_PROPERTY = "elymbot.test.dex.fail-prepare"
