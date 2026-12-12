package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginManagementFailure
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.PluginRuntimeAvailability
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfficialPluginDistributionRepositoryTest {
    @Test
    fun appManagementInstallsAndReenablesFromThePublishedScheduledTaskPackage() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("t02ScheduleUiProbe") == "true")
        val probe = File(targetContext().cacheDir, "t02-scheduled-ui-probe")
        val packageBytes = File(probe, "scheduled-tasks-ui-probe-final.elymbot-plugin").readBytes()
        val publisherKey = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(File(probe, "final-probe-publisher-public.der").readBytes()),
        )
        val reference = PluginReleaseReference("scheduled-tasks", "synthetic.elymbot.tests", "0.0.2-ui-probe")
        val hostApi = "host-api-test-1"
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val rootKey = newKeyPair()
                val configuration = configuration(rootKey, server.port).copy(hostApi = hostApi)
                val indexProvider = releaseIndexProvider(context, rootKey, server.port, pluginConfiguration = configuration)
                val published = PluginDefinition(
                    version = reference.version,
                    publisherKey = publisherKey,
                    packageBytes = packageBytes,
                    githubUrl = "http://localhost:${server.port}/tasks",
                    giteeUrl = null,
                    pluginId = reference.pluginId,
                    publisherId = reference.publisherId,
                    hostApi = hostApi,
                )
                val directory = signedDirectory(rootKey, listOf(published))
                server.respond("/latest", 200, releaseApi(server.port, directory))
                server.respond("/directory", 200, directory.bytes)
                server.respond("/signature", 200, directory.signature)
                server.respond("/tasks", 200, packageBytes)

                // Drive the public actions explicitly; the test uses only this local directory transport.
                val manualScope = CoroutineScope(Job().apply { cancel() } + Dispatchers.IO)
                val manager = PluginRuntimeManager(context)
                val service = AppHostManagementUiService(
                    context,
                    manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(configuration),
                    OfficialPluginDistributionRepository(context, configuration, indexProvider),
                    OfficialAppUpdateService(context, releaseIndexProvider = indexProvider),
                    manualScope,
                )
                service.restorePlugins()
                service.refreshPluginDirectory()
                assertEquals(reference, service.pluginManagement.value.releases.single().reference)
                assertTrue(service.pluginManagement.value.releases.single().compatible)
                assertEquals(PluginManagementActionResult.Completed, service.installPlugin(reference))
                assertEquals(PluginRuntimeAvailability.Active, service.pluginManagement.value.installed.single().availability)
                assertEquals(1, server.requestCount("/tasks"))

                assertEquals(PluginManagementActionResult.Completed, service.disablePlugin(reference.pluginId))
                assertEquals(PluginRuntimeAvailability.Disabled, service.pluginManagement.value.installed.single().availability)
                assertEquals(PluginManagementActionResult.Completed, service.enablePlugin(reference.pluginId))
                assertEquals(PluginRuntimeAvailability.Active, service.pluginManagement.value.installed.single().availability)
                assertEquals(1, server.requestCount("/tasks"))
                assertEquals(PluginManagementActionResult.Completed, service.uninstallPlugin(reference.pluginId, deleteData = true))
                assertTrue(service.pluginManagement.value.installed.isEmpty())
            }
        }
    }

    @Test
    fun pluginTransferProgressIsKeyedByReleaseAndClearedAfterCancellation() = runBlocking<Unit> {
        val dexBytes = readTestDex()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val firstReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")
        val secondReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.1.0")
        val firstPackage = signedDexPackage(publisherKey, firstReference.version, dexBytes)
        val secondPackage = signedDexPackage(publisherKey, secondReference.version, dexBytes)

        LocalHttpServer().use { server ->
            val releases = listOf(
                release(
                    firstReference.version,
                    publisherKey,
                    firstPackage,
                    "http://localhost:${server.port}/plugin/${firstReference.version}",
                ),
                release(
                    secondReference.version,
                    publisherKey,
                    secondPackage,
                    "http://localhost:${server.port}/plugin/${secondReference.version}",
                ),
            )
            val directory = signedDirectory(rootKey, releases)
            server.respond("/latest", 200, releaseApi(server.port, directory))
            server.respond("/directory", 200, directory.bytes)
            server.respond("/signature", 200, directory.signature)
            val transferResponseGate = server.respondUntilReleased(
                "/plugin/${firstReference.version}",
                200,
                firstPackage,
            )
            server.respond("/plugin/${secondReference.version}", 200, secondPackage)

            isolatedContext().use { context ->
                val configuration = configuration(rootKey, server.port)
                val indexProvider = releaseIndexProvider(context, rootKey, server.port)
                val manager = PluginRuntimeManager(context)
                val service = AppHostManagementUiService(
                    context,
                    manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(configuration),
                    OfficialPluginDistributionRepository(context, configuration, indexProvider),
                    OfficialAppUpdateService(context, releaseIndexProvider = indexProvider),
                    CoroutineScope(Job().apply { cancel() } + Dispatchers.IO),
                )
                service.restorePlugins()
                service.refreshPluginDirectory()
                assertEquals(PluginDistributionStatus.Ready, service.pluginManagement.value.directoryStatus)
                assertEquals(
                    setOf(firstReference, secondReference),
                    service.pluginManagement.value.releases.map(PluginReleaseOption::reference).toSet(),
                )

                val installation = async(Dispatchers.IO) { service.installPlugin(firstReference) }
                try {
                    withTimeout(5_000) {
                        while (server.requestCount("/plugin/${firstReference.version}") == 0 && !installation.isCompleted) {
                            delay(10)
                        }
                    }
                    val earlyResult = if (installation.isCompleted) runCatching { installation.await() }.toString() else null
                    assertFalse("Install ended before the fixture transfer was held: $earlyResult", installation.isCompleted)
                    assertEquals(1, server.requestCount("/plugin/${firstReference.version}"))
                    val progress = service.pluginManagement.value.transferProgress
                    assertEquals(setOf(firstReference), progress.keys)
                    assertEquals(ArtifactTransferPhase.Downloading, progress[firstReference]?.phase)
                    assertEquals(0L, progress[firstReference]?.downloadedBytes)
                    assertEquals(firstPackage.size.toLong(), progress[firstReference]?.totalBytes)
                    assertFalse(progress[firstReference]?.resumed ?: true)
                    assertNull(progress[secondReference])
                    assertEquals(
                        PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed),
                        service.installPlugin(secondReference),
                    )
                    assertEquals(0, server.requestCount("/plugin/${secondReference.version}"))

                    installation.cancel()
                    transferResponseGate.countDown()
                    withTimeout(5_000) { installation.join() }
                    assertTrue(installation.isCancelled)
                    assertTrue(service.pluginManagement.value.transferProgress.isEmpty())
                } finally {
                    installation.cancel()
                    transferResponseGate.countDown()
                    withTimeout(5_000) { installation.join() }
                }
            }
        }
    }

    @Test
    fun officialDistributionUpgradesSignedDexAndRejectedCandidatesKeepPreviousActiveVersion() = runBlocking<Unit> {
        System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
        System.setProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY, "0")
        val dexBytes = readTestDex()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val versions = listOf("1.0.0", "1.1.0", "1.2.0", "1.3.0")
        val packages = versions.map { version -> signedDexPackage(publisherKey, version, dexBytes) }

        LocalHttpServer().use { server ->
            val releases = packages.mapIndexed { index, packageBytes ->
                val version = versions[index]
                release(
                    version = version,
                    publisherKey = publisherKey,
                    packageBytes = packageBytes,
                    githubUrl = "http://localhost:${server.port}/plugin/$version",
                )
            }
            val directory = signedDirectory(rootKey, releases)
            server.respond("/latest", 200, releaseApi(server.port, directory))
            server.respond("/directory", 200, directory.bytes)
            server.respond("/signature", 200, directory.signature)
            packages.forEachIndexed { index, packageBytes ->
                val path = "/plugin/${versions[index]}"
                val response = if (index == 3) packageBytes.copyOf(packageBytes.size - 1) else packageBytes
                server.respond(path, 200, response)
            }

            isolatedContext().use { context ->
                val configuration = configuration(rootKey, server.port)
                val indexProvider = releaseIndexProvider(context, rootKey, server.port)
                val manager = PluginRuntimeManager(context)
                val service = AppHostManagementUiService(
                    context,
                    manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(configuration),
                    OfficialPluginDistributionRepository(context, configuration, indexProvider),
                    OfficialAppUpdateService(context, releaseIndexProvider = indexProvider),
                    CoroutineScope(Job().apply { cancel() } + Dispatchers.IO),
                )

                try {
                    service.restorePlugins()
                    service.refreshPluginDirectory()
                    assertEquals(4, service.pluginManagement.value.releases.size)

                    val firstReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")
                    val secondReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.1.0")
                    val failedInitializationReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.2.0")
                    val truncatedReference = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "1.3.0")

                    assertEquals(PluginManagementActionResult.Completed, service.installPlugin(firstReference))
                    val firstInstall = manager.statusSnapshot().single()
                    assertEquals("1.0.0", firstInstall.version)
                    assertEquals(PluginInstanceAvailability.ACTIVE, firstInstall.availability)
                    assertEquals("1", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))

                    assertEquals(PluginManagementActionResult.Completed, service.installPlugin(secondReference))
                    val upgraded = manager.statusSnapshot().single()
                    assertEquals("1.1.0", upgraded.version)
                    assertEquals(PluginInstanceAvailability.ACTIVE, upgraded.availability)
                    assertFalse(manager.isActive(firstInstall.installationIdentity))
                    assertTrue(manager.isActive(upgraded.installationIdentity))
                    assertEquals("synthetic.runtime-tool", manager.activeRegistrations().single().source.definition.id)
                    assertEquals("2", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))

                    System.setProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY, "true")
                    assertEquals(
                        PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed),
                        service.installPlugin(failedInitializationReference),
                    )
                    val afterInitializationFailure = manager.statusSnapshot().single()
                    assertEquals("1.1.0", afterInitializationFailure.version)
                    assertEquals(upgraded.installationIdentity, afterInitializationFailure.installationIdentity)
                    assertEquals(PluginInstanceAvailability.ACTIVE, afterInitializationFailure.availability)
                    assertTrue(manager.isActive(upgraded.installationIdentity))
                    assertEquals("3", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))

                    System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                    assertEquals(
                        PluginManagementActionResult.Rejected(PluginManagementFailure.InstallFailed),
                        service.installPlugin(truncatedReference),
                    )
                    val afterTruncatedDownload = manager.statusSnapshot().single()
                    assertEquals("1.1.0", afterTruncatedDownload.version)
                    assertEquals(upgraded.installationIdentity, afterTruncatedDownload.installationIdentity)
                    assertEquals(PluginInstanceAvailability.ACTIVE, afterTruncatedDownload.availability)
                    assertTrue(manager.isActive(upgraded.installationIdentity))
                    assertEquals("3", System.getProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY))
                    assertEquals(1, server.requestCount("/plugin/1.3.0"))
                } finally {
                    System.clearProperty(SYNTHETIC_PREPARE_FAIL_PROPERTY)
                    runCatching {
                        runBlocking {
                            if (manager.isRestorationComplete) manager.uninstall(PLUGIN_ID, deleteData = true)
                        }
                    }
                    System.clearProperty(SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY)
                }
            }
        }
    }

    @Test
    fun missingTrustConfigurationIsObservableAndDoesNotFetch() = runBlocking {
        val context = isolatedContext()
        try {
            val repository = OfficialPluginDistributionRepository(context, configuration = null)
            val snapshot = repository.refreshPluginDirectory()
            assertEquals(PluginDirectoryStatus.NOT_CONFIGURED, snapshot.status)
            assertNull(repository.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
        } finally {
            context.close()
        }
    }

    @Test
    fun signedDirectoryResolvesHistoryAndLastGoodCacheSurvivesNetworkFailure() = runBlocking {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val packageBytes = "synthetic signed plugin bytes".toByteArray(UTF_8)
        val older = release("1.0.0", publisherKey, packageBytes, "http://localhost:1/plugin-old")
        val newer = release("1.1.0", publisherKey, packageBytes, "http://localhost:1/plugin-new")
        val directory = signedDirectory(rootKey, listOf(older, newer))
        val server = LocalHttpServer()
        server.respond("/latest", 200, releaseApi(server.port, directory))
        server.respond("/directory", 200, directory.bytes)
        server.respond("/signature", 200, directory.signature)
        val configuration = configuration(rootKey, server.port)

        try {
            val first = OfficialPluginDistributionRepository(context, configuration, releaseIndexProvider(context, rootKey, server.port))
            val firstSnapshot = first.refreshPluginDirectory()
            assertEquals("snapshot=$firstSnapshot", PluginDirectoryStatus.READY, firstSnapshot.status)
            assertNotNull(first.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
            assertNotNull(first.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.1.0")))
            val requestsBeforeRestart = server.requestCount("/latest")
            server.close()

            val offline = OfficialPluginDistributionRepository(context, configuration, releaseIndexProvider(context, rootKey, server.port))
            assertNotNull(offline.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
            assertEquals(requestsBeforeRestart, server.requestCount("/latest"))
            val snapshot = offline.refreshPluginDirectory()
            assertEquals(PluginDirectoryStatus.NETWORK_ERROR, snapshot.status)
            assertTrue(snapshot.usingLastGoodDirectory)
            assertNotNull(offline.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt() = runBlocking {
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val rootKey = newKeyPair()
                val otherRootKey = newKeyPair()
                val publisherKey = newKeyPair()
                val packageBytes = "synthetic signed plugin bytes".toByteArray(UTF_8)
                val directory = signedDirectory(
                    rootKey,
                    listOf(release("1.0.0", publisherKey, packageBytes, "http://localhost:1/plugin")),
                )
                val config = configuration(rootKey, server.port)
                val provider = releaseIndexProvider(context, rootKey, server.port, pluginConfiguration = config)
                val repository = OfficialPluginDistributionRepository(context, config, provider)
                val owner = repository.directoryIndexCacheCleanupOwner()
                val cacheDirectory = File(context.filesDir, "plugin-distribution")

                assertEquals(CacheOwnerUsage(0, 0, 0, 0), owner.inspect(emptySet()))
                assertFalse("Inspect must not create the cache directory", cacheDirectory.exists())

                val legacyFile = writeLegacyDirectoryCache(context, directory)
                val legacyBytes = legacyFile.length()
                assertEquals(CacheOwnerUsage(0, 0, 1, legacyBytes), owner.inspect(emptySet()))
                assertEquals(CacheCleanupResult(protectedItems = 1), owner.clean(emptySet()))
                assertTrue(legacyFile.isFile)

                val refreshGate = server.respondUntilReleased("/latest", 200, releaseApi(server.port, directory))
                val pendingRefresh = async(Dispatchers.IO) { repository.refreshPluginDirectory() }
                try {
                    withTimeout(5_000) {
                        while (server.requestCount("/latest") == 0) delay(10)
                    }
                    assertEquals(CacheOwnerUsage(0, 0, 1, legacyBytes), owner.inspect(emptySet()))
                    assertEquals(CacheCleanupResult(protectedItems = 1), owner.clean(emptySet()))
                    assertTrue(legacyFile.isFile)
                } finally {
                    refreshGate.countDown()
                }
                assertEquals(PluginDirectoryStatus.READY, pendingRefresh.await().status)

                val mismatchedRootRepository = OfficialPluginDistributionRepository(
                    context,
                    configuration(otherRootKey, server.port),
                    provider,
                )
                assertEquals(
                    CacheOwnerUsage(0, 0, 1, legacyBytes),
                    mismatchedRootRepository.directoryIndexCacheCleanupOwner().inspect(emptySet()),
                )

                val wrongChannelProvider = releaseIndexProvider(
                    context,
                    rootKey,
                    server.port,
                    OfficialReleaseChannel.ALPHA,
                    config,
                )
                val wrongChannelRepository = OfficialPluginDistributionRepository(context, config, wrongChannelProvider)
                assertEquals(
                    CacheOwnerUsage(0, 0, 1, legacyBytes),
                    wrongChannelRepository.directoryIndexCacheCleanupOwner().inspect(emptySet()),
                )

                assertEquals(CacheOwnerUsage(1, legacyBytes, 0, 0), owner.inspect(emptySet()))
                assertEquals(CacheCleanupResult(removedItems = 1, reclaimedBytes = legacyBytes), owner.clean(emptySet()))
                assertFalse(legacyFile.exists())
                assertTrue(File(cacheDirectory, "verified-release-index-v1.bin").isFile)

                val requestCount = server.requestCount("/latest")
                server.close()
                val offlineRepository = OfficialPluginDistributionRepository(
                    context,
                    config,
                    releaseIndexProvider(
                        context,
                        rootKey,
                        server.port,
                        OfficialReleaseChannel.STABLE,
                        config,
                    ),
                )
                assertNotNull(offlineRepository.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
                assertEquals(requestCount, server.requestCount("/latest"))
            }
        }
    }

    @Test
    fun signedAlphaIndexUsesVerifiedMirrorCoalescesRefreshAndStaysOutOfStable() = runBlocking {
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val trustedRoot = newKeyPair()
                val otherRoot = newKeyPair()
                val publisherKey = newKeyPair()
                val definition = release(
                    version = "1.0.0-alpha.1",
                    publisherKey = publisherKey,
                    packageBytes = "alpha package".toByteArray(UTF_8),
                    githubUrl = "http://localhost:${server.port}/plugin-alpha",
                )
                val trustedAlphaIndex = releaseApi(
                    server.port,
                    signedDirectory(trustedRoot, listOf(definition)),
                    channel = "alpha",
                )
                val untrustedAlphaIndex = releaseApi(
                    server.port,
                    signedDirectory(otherRoot, listOf(definition)),
                    channel = "alpha",
                )
                server.respond("/latest", 200, untrustedAlphaIndex)
                server.respond("/mirror-index", 200, trustedAlphaIndex, delayMillis = 250)

                val alphaProvider = releaseIndexProvider(context, trustedRoot, server.port, OfficialReleaseChannel.ALPHA)
                val first = async(Dispatchers.IO) { alphaProvider.load(forceRefresh = true) }
                delay(50)
                val second = async(Dispatchers.IO) { alphaProvider.load(forceRefresh = true) }
                val results = listOf(first.await(), second.await())
                assertTrue(results.all { it.failure == null })
                assertTrue(results.all { it.source == OfficialReleaseIndexSource.GITEE })
                assertTrue(results.all { it.index?.pluginDirectoryJson != null })
                assertEquals(1, server.requestCount("/latest"))
                assertEquals(1, server.requestCount("/mirror-index"))

                val stableProvider = releaseIndexProvider(context, trustedRoot, server.port, OfficialReleaseChannel.STABLE)
                val stable = stableProvider.load(forceRefresh = true)
                assertNull(stable.failure)
                assertNull(stable.index?.app)
                assertNull(stable.index?.pluginDirectoryJson)

                server.replace("/latest", 200, untrustedAlphaIndex)
                server.replace("/mirror-index", 200, untrustedAlphaIndex)
                isolatedContext().use { rejectedContext ->
                    val rejected = releaseIndexProvider(
                        rejectedContext,
                        trustedRoot,
                        server.port,
                        OfficialReleaseChannel.ALPHA,
                    ).load(forceRefresh = true)
                    assertEquals(OfficialReleaseIndexFailure.INVALID, rejected.failure)
                    assertNull(rejected.index)
                }
            }
        }
    }

    @Test
    fun giteeusercontentRedirectLoadsRootSignedIndex() = runBlocking {
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val rootKey = newKeyPair()
                val plugin = release(
                    version = "1.0.0",
                    publisherKey = newKeyPair(),
                    packageBytes = "signed plugin fixture".toByteArray(UTF_8),
                    githubUrl = "https://github.com/undertaker33/ElymBot/releases/download/v0.1.0/synthetic-plugin.elymbot-plugin",
                )
                val signedDirectory = signedDirectory(rootKey, listOf(plugin))
                val signedIndex = releaseApi(server.port, signedDirectory)
                server.respond("/latest", 503, ByteArray(0))
                server.redirect(
                    "/mirror-index",
                    "https://raw.giteeusercontent.com/untarz/elymbot-plugin-download/raw/main/release-index.json",
                )
                server.respond("/signed-index", 200, signedIndex)

                val pluginConfiguration = configuration(rootKey, server.port)
                val validationRepository = OfficialPluginDistributionRepository(context, pluginConfiguration)
                val provider = OfficialReleaseIndexProvider(
                    context = context,
                    trustedRootKey = rootKey.public,
                    settings = OfficialReleaseIndexSettings(
                        channel = OfficialReleaseChannel.STABLE,
                        githubIndexUrl = "http://localhost:${server.port}/latest",
                        giteeIndexUrl = "http://localhost:${server.port}/mirror-index",
                        allowInsecureLocalhostForTests = true,
                    ),
                    pluginDirectoryValidator = validationRepository::validateDirectoryForIndex,
                    connectionFactory = { url ->
                        if (url.host == "raw.giteeusercontent.com") {
                            URL("http://localhost:${server.port}/signed-index").openConnection() as HttpURLConnection
                        } else {
                            url.openConnection() as HttpURLConnection
                        }
                    },
                )

                val result = provider.load(forceRefresh = true)

                assertNull(result.failure)
                assertEquals(OfficialReleaseIndexSource.GITEE, result.source)
                assertNotNull(result.index?.pluginDirectoryJson)
                assertEquals(1, server.requestCount("/latest"))
                assertEquals(1, server.requestCount("/mirror-index"))
                assertEquals(1, server.requestCount("/signed-index"))
            }
        }
    }

    @Test
    fun giteeusercontentIsNotAllowedForSignedAppArtifact() = runBlocking {
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val rootKey = newKeyPair()
                val signedDirectory = signedDirectory(rootKey, emptyList())
                val signedIndex = releaseApi(
                    server.port,
                    signedDirectory,
                    appGiteeUrl = "https://raw.giteeusercontent.com/untarz/elymbot-plugin-download/releases/download/v0.2.0-alpha.2/ElymBot-v0.2.0-alpha.2.apk",
                )
                server.respond("/latest", 200, signedIndex)
                server.respond("/mirror-index", 200, signedIndex)

                val pluginConfiguration = configuration(rootKey, server.port)
                val validationRepository = OfficialPluginDistributionRepository(context, pluginConfiguration)
                val provider = OfficialReleaseIndexProvider(
                    context = context,
                    trustedRootKey = rootKey.public,
                    settings = OfficialReleaseIndexSettings(
                        channel = OfficialReleaseChannel.STABLE,
                        githubIndexUrl = "http://localhost:${server.port}/latest",
                        giteeIndexUrl = "http://localhost:${server.port}/mirror-index",
                        allowInsecureLocalhostForTests = true,
                    ),
                    pluginDirectoryValidator = validationRepository::validateDirectoryForIndex,
                )

                val result = provider.load(forceRefresh = true)

                assertEquals(OfficialReleaseIndexFailure.INVALID, result.failure)
                assertNull(result.index)
                assertEquals(1, server.requestCount("/latest"))
                assertEquals(1, server.requestCount("/mirror-index"))
            }
        }
    }

    @Test
    fun giteeIsUsedOnlyAfterGithubTransferFailureAndMustMatchSignedDigest() = runBlocking {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val packageBytes = "exact package bytes".toByteArray(UTF_8)
        val server = LocalHttpServer()
        val definition = release(
            version = "1.0.0",
            publisherKey = publisherKey,
            packageBytes = packageBytes,
            githubUrl = "http://localhost:${server.port}/primary",
            giteeUrl = "http://localhost:${server.port}/mirror",
        )
        val signed = signedDirectory(rootKey, listOf(definition))
        server.respond("/latest", 200, releaseApi(server.port, signed))
        server.respond("/directory", 200, signed.bytes)
        server.respond("/signature", 200, signed.signature)
        server.respond("/primary", 503, "temporarily unavailable".toByteArray(UTF_8))
        server.respond("/mirror", 200, packageBytes)

        try {
            val repository = OfficialPluginDistributionRepository(
                context,
                configuration(rootKey, server.port),
                releaseIndexProvider(context, rootKey, server.port),
            )
            assertEquals(PluginDirectoryStatus.READY, repository.refreshPluginDirectory().status)
            val download = repository.downloadPlugin(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0"))
            try {
                assertArrayEquals(packageBytes, download.packageFile.readBytes())
                assertTrue(download.packageFile.canRead())
                assertFalse(download.packageFile.canWrite())
            } finally {
                val file = download.packageFile
                download.close()
                assertFalse(file.exists())
            }
            assertEquals(1, server.requestCount("/primary"))
            assertEquals(1, server.requestCount("/mirror"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun primaryIntegrityFailureIsRejectedWithoutTryingGitee() = runBlocking {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val expectedPackage = "expected package".toByteArray(UTF_8)
        val alteredPackage = "altered package!".toByteArray(UTF_8)
        assertEquals(expectedPackage.size, alteredPackage.size)
        val server = LocalHttpServer()
        val definition = release(
            version = "1.0.0",
            publisherKey = publisherKey,
            packageBytes = expectedPackage,
            githubUrl = "http://localhost:${server.port}/primary",
            giteeUrl = "http://localhost:${server.port}/mirror",
        )
        val signed = signedDirectory(rootKey, listOf(definition))
        server.respond("/latest", 200, releaseApi(server.port, signed))
        server.respond("/directory", 200, signed.bytes)
        server.respond("/signature", 200, signed.signature)
        server.respond("/primary", 200, alteredPackage)
        server.respond("/mirror", 200, expectedPackage)

        try {
            val repository = OfficialPluginDistributionRepository(
                context,
                configuration(rootKey, server.port),
                releaseIndexProvider(context, rootKey, server.port),
            )
            assertEquals(PluginDirectoryStatus.READY, repository.refreshPluginDirectory().status)
            val failure = runCatching {
                repository.downloadPlugin(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0"))
            }.exceptionOrNull()
            assertNotNull("A digest mismatch must reject the package", failure)
            assertEquals(0, server.requestCount("/mirror"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun invalidDirectorySignatureDoesNotReplaceLastGoodSnapshot() = runBlocking {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val packageBytes = "synthetic package".toByteArray(UTF_8)
        val release = release("1.0.0", publisherKey, packageBytes, "http://localhost:1/plugin")
        val validDirectory = signedDirectory(rootKey, listOf(release))
        val invalidDirectory = signedDirectory(newKeyPair(), listOf(release))
        val server = LocalHttpServer()
        server.respond("/latest", 200, releaseApi(server.port, validDirectory))
        server.respond("/directory", 200, validDirectory.bytes)
        server.respond("/signature", 200, validDirectory.signature)
        val config = configuration(rootKey, server.port)

        try {
            val repository = OfficialPluginDistributionRepository(context, config, releaseIndexProvider(context, rootKey, server.port))
            assertEquals(PluginDirectoryStatus.READY, repository.refreshPluginDirectory().status)
            assertNotNull(repository.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))

            server.replace("/latest", 200, releaseApi(server.port, invalidDirectory))
            server.replace("/directory", 200, invalidDirectory.bytes)
            server.replace("/signature", 200, invalidDirectory.signature)
            val invalidSnapshot = repository.refreshPluginDirectory()

            assertEquals(PluginDirectoryStatus.INVALID_DIRECTORY, invalidSnapshot.status)
            assertTrue(invalidSnapshot.usingLastGoodDirectory)
            assertNotNull(repository.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun rootSignedMalformedDirectoryFallsBackAndDoesNotReplaceRestartCache() = runBlocking {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val packageBytes = "verified package".toByteArray(UTF_8)
        val release = release("1.0.0", publisherKey, packageBytes, "http://localhost:1/plugin")
        val validDirectory = signedDirectory(rootKey, listOf(release))
        val malformedDirectory = SignedDirectory(
            "{\"formatVersion\":1,\"plugins\":[]}".toByteArray(UTF_8),
            byteArrayOf(),
            rootKey,
        )
        val server = LocalHttpServer()
        server.respond("/latest", 200, releaseApi(server.port, validDirectory))
        val config = configuration(rootKey, server.port)

        try {
            val firstProvider = releaseIndexProvider(context, rootKey, server.port)
            val firstRepository = OfficialPluginDistributionRepository(context, config, firstProvider)
            assertEquals(PluginDirectoryStatus.READY, firstRepository.refreshPluginDirectory().status)
            val oldIndexRequests = server.requestCount("/latest")

            server.replace("/latest", 200, releaseApi(server.port, malformedDirectory))
            val invalidSnapshot = firstRepository.refreshPluginDirectory(forceRefresh = true)
            assertEquals(PluginDirectoryStatus.INVALID_DIRECTORY, invalidSnapshot.status)
            assertTrue(invalidSnapshot.usingLastGoodDirectory)
            assertNotNull(firstRepository.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
            assertEquals(1, server.requestCount("/mirror-index"))

            val requestsBeforeRestart = server.requestCount("/latest")
            val restarted = OfficialPluginDistributionRepository(
                context,
                config,
                releaseIndexProvider(context, rootKey, server.port),
            )
            assertNotNull(restarted.resolveExpectation(PluginPackageReference(PLUGIN_ID, PUBLISHER_ID, "1.0.0")))
            assertEquals(requestsBeforeRestart, server.requestCount("/latest"))
            assertTrue(requestsBeforeRestart > oldIndexRequests)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun directoryRequiresCodeForPresentMinHostNameAndRejectsNonIntegerNumberSyntax() {
        val context = isolatedContext()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val packageBytes = "synthetic package".toByteArray(UTF_8)
        val config = configuration(rootKey, port = 1)
        val repository = OfficialPluginDistributionRepository(
            context,
            config,
            releaseIndexProvider(context, rootKey, port = 1, pluginConfiguration = config),
        )

        try {
            val legacyDirectory = signedDirectory(
                rootKey,
                listOf(release("1.0.0", publisherKey, packageBytes, "http://localhost:1/plugin")),
            )
            repository.validateDirectoryForIndex(legacyDirectory.bytes)

            val nullNameWithoutCode = JSONObject(legacyDirectory.bytes.toString(UTF_8))
            nullNameWithoutCode.getJSONArray("plugins").getJSONObject(0)
                .put("minHostVersionName", JSONObject.NULL)
            val missingCodeFailure = runCatching {
                repository.validateDirectoryForIndex(nullNameWithoutCode.toString().toByteArray(UTF_8))
            }.exceptionOrNull()
            assertNotNull("An explicit minHostVersionName requires minHostVersionCode even when null", missingCodeFailure)

            val versionedDirectory = signedDirectory(
                rootKey,
                listOf(
                    release(
                        "1.0.0",
                        publisherKey,
                        packageBytes,
                        "http://localhost:1/plugin",
                        minHostVersionCode = 2L,
                        minHostVersionName = "0.2.0",
                    ),
                ),
            )
            val versionedJson = versionedDirectory.bytes.toString(UTF_8)
            for (numberToken in listOf("2.0", "2e0")) {
                val invalidJson = versionedJson.replace(
                    "\"minHostVersionCode\":2",
                    "\"minHostVersionCode\":$numberToken",
                )
                assertFalse("The test must alter the numeric token", invalidJson == versionedJson)
                val failure = runCatching {
                    repository.validateDirectoryForIndex(invalidJson.toByteArray(UTF_8))
                }.exceptionOrNull()
                assertNotNull("minHostVersionCode token $numberToken must be rejected", failure)
            }

            val nullNameWithCode = JSONObject(versionedDirectory.bytes.toString(UTF_8))
            nullNameWithCode.getJSONArray("plugins").getJSONObject(0)
                .put("minHostVersionName", JSONObject.NULL)
            repository.validateDirectoryForIndex(nullNameWithCode.toString().toByteArray(UTF_8))
        } finally {
            context.close()
        }
    }

    @Test
    fun hostVersionCodeGateBlocksAlpha1AllowsAlpha2AndKeepsLegacyOnNewerApk() = runBlocking<Unit> {
        val dexBytes = readTestDex()
        val rootKey = newKeyPair()
        val publisherKey = newKeyPair()
        val alpha1Ref = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "0.1.0-alpha.1")
        val alpha2Ref = PluginReleaseReference(PLUGIN_ID, PUBLISHER_ID, "0.1.0-alpha.2")
        val alpha1Package = signedDexPackage(publisherKey, alpha1Ref.version, dexBytes)
        val alpha2Package = signedDexPackage(publisherKey, alpha2Ref.version, dexBytes)

        LocalHttpServer().use { server ->
            val directory = signedDirectory(
                rootKey,
                listOf(
                    release(
                        version = alpha1Ref.version,
                        publisherKey = publisherKey,
                        packageBytes = alpha1Package,
                        githubUrl = "http://localhost:${server.port}/plugin/alpha1",
                        minHostVersionCode = 2L,
                        minHostVersionName = "0.2.0-alpha.1",
                    ),
                    release(
                        version = alpha2Ref.version,
                        publisherKey = publisherKey,
                        packageBytes = alpha2Package,
                        githubUrl = "http://localhost:${server.port}/plugin/alpha2",
                        minHostVersionCode = 3L,
                        minHostVersionName = "0.2.0-alpha.2",
                    ),
                ),
            )
            server.respond("/latest", 200, releaseApi(server.port, directory, channel = "alpha"))
            server.respond("/plugin/alpha1", 200, alpha1Package)
            server.respond("/plugin/alpha2", 200, alpha2Package)

            // Alpha.1 host (versionCode = 2): can install alpha.1 plugin, cannot install alpha.2 plugin, no update badge.
            isolatedContext().use { alpha1Context ->
                val alpha1Config = configuration(rootKey, server.port, hostVersionCode = 2L)
                val alpha1Provider = releaseIndexProvider(alpha1Context, rootKey, server.port, OfficialReleaseChannel.ALPHA, alpha1Config)
                val alpha1Manager = PluginRuntimeManager(alpha1Context)
                val alpha1Service = AppHostManagementUiService(
                    alpha1Context,
                    alpha1Manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(alpha1Config),
                    OfficialPluginDistributionRepository(alpha1Context, alpha1Config, alpha1Provider),
                    OfficialAppUpdateService(alpha1Context, releaseIndexProvider = alpha1Provider),
                    CoroutineScope(Job().apply { cancel() } + Dispatchers.IO),
                )
                try {
                    alpha1Service.restorePlugins()
                    alpha1Service.refreshPluginDirectory()
                    val v1Option = alpha1Service.pluginManagement.value.releases.single { it.reference == alpha1Ref }
                    val v2Option = alpha1Service.pluginManagement.value.releases.single { it.reference == alpha2Ref }
                    assertTrue(v1Option.compatible)
                    assertFalse(v1Option.requiresHostUpdate)
                    assertFalse(v2Option.compatible)
                    assertTrue(v2Option.requiresHostUpdate)
                    assertEquals(3L, v2Option.minHostVersionCode)
                    assertEquals("0.2.0-alpha.2", v2Option.minHostVersionName)

                    assertEquals(PluginManagementActionResult.Completed, alpha1Service.installPlugin(alpha1Ref))
                    assertNull(alpha1Service.pluginManagement.value.installed.single().availableUpdate)
                    assertFalse(alpha1Service.pluginManagement.value.hasAvailableUpdates)
                    assertEquals(
                        PluginManagementActionResult.Rejected(PluginManagementFailure.IncompatibleRelease),
                        alpha1Service.installPlugin(alpha2Ref),
                    )
                    assertEquals(0, server.requestCount("/plugin/alpha2"))
                } finally {
                    runCatching { if (alpha1Manager.isRestorationComplete) alpha1Manager.uninstall(PLUGIN_ID, deleteData = true) }
                }
            }

            // Alpha.2 host (versionCode = 3): can install alpha.2 plugin.
            isolatedContext().use { alpha2Context ->
                val alpha2Config = configuration(rootKey, server.port, hostVersionCode = 3L)
                val alpha2Provider = releaseIndexProvider(alpha2Context, rootKey, server.port, OfficialReleaseChannel.ALPHA, alpha2Config)
                val alpha2Manager = PluginRuntimeManager(alpha2Context)
                val alpha2Service = AppHostManagementUiService(
                    alpha2Context,
                    alpha2Manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(alpha2Config),
                    OfficialPluginDistributionRepository(alpha2Context, alpha2Config, alpha2Provider),
                    OfficialAppUpdateService(alpha2Context, releaseIndexProvider = alpha2Provider),
                    CoroutineScope(Job().apply { cancel() } + Dispatchers.IO),
                )
                try {
                    alpha2Service.restorePlugins()
                    alpha2Service.refreshPluginDirectory()
                    assertTrue(alpha2Service.pluginManagement.value.releases.all(PluginReleaseOption::compatible))
                    assertEquals(PluginManagementActionResult.Completed, alpha2Service.installPlugin(alpha2Ref))
                    assertEquals(alpha2Ref.version, alpha2Service.pluginManagement.value.installed.single().version)
                } finally {
                    runCatching { if (alpha2Manager.isRestorationComplete) alpha2Manager.uninstall(PLUGIN_ID, deleteData = true) }
                }
            }

            // Subsequent APK-only bump (versionCode = 4): older plugins remain compatible and installable as-is.
            isolatedContext().use { alpha3Context ->
                val alpha3Config = configuration(rootKey, server.port, hostVersionCode = 4L)
                val alpha3Provider = releaseIndexProvider(alpha3Context, rootKey, server.port, OfficialReleaseChannel.ALPHA, alpha3Config)
                val alpha3Manager = PluginRuntimeManager(alpha3Context)
                val alpha3Service = AppHostManagementUiService(
                    alpha3Context,
                    alpha3Manager,
                    OfficialPluginDistributionConfigurationLoad.Ready(alpha3Config),
                    OfficialPluginDistributionRepository(alpha3Context, alpha3Config, alpha3Provider),
                    OfficialAppUpdateService(alpha3Context, releaseIndexProvider = alpha3Provider),
                    CoroutineScope(Job().apply { cancel() } + Dispatchers.IO),
                )
                try {
                    alpha3Service.restorePlugins()
                    alpha3Service.refreshPluginDirectory()
                    assertTrue(alpha3Service.pluginManagement.value.releases.all(PluginReleaseOption::compatible))
                    assertEquals(PluginManagementActionResult.Completed, alpha3Service.installPlugin(alpha1Ref))
                    assertEquals(alpha2Ref, alpha3Service.pluginManagement.value.installed.single().availableUpdate)
                    assertTrue(alpha3Service.pluginManagement.value.hasAvailableUpdates)
                } finally {
                    runCatching { if (alpha3Manager.isRestorationComplete) alpha3Manager.uninstall(PLUGIN_ID, deleteData = true) }
                }
            }
        }
    }

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun isolatedContext(): TestStorageContext = TestStorageContext(targetContext())

    private fun readTestDex(): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(PLUGIN_FIXTURE_DEX_ASSET).use { it.readBytes() }

    private fun configuration(rootKey: KeyPair, port: Int, hostVersionCode: Long = 1L): PluginDistributionConfiguration =
        PluginDistributionConfiguration(
            trustedDirectoryKey = rootKey.public,
            hostApi = HOST_API,
            supportedAbis = setOf("x86_64"),
            hostVersionCode = hostVersionCode,
            allowInsecureLocalhostForTests = true,
        )

    private fun releaseIndexProvider(
        context: Context,
        rootKey: KeyPair,
        port: Int,
        channel: OfficialReleaseChannel = OfficialReleaseChannel.STABLE,
        pluginConfiguration: PluginDistributionConfiguration = configuration(rootKey, port),
    ): OfficialReleaseIndexProvider {
        val validationRepository = OfficialPluginDistributionRepository(context, pluginConfiguration)
        return OfficialReleaseIndexProvider(
            context = context,
            trustedRootKey = rootKey.public,
            settings = OfficialReleaseIndexSettings(
                channel = channel,
                githubIndexUrl = "http://localhost:$port/latest",
                giteeIndexUrl = "http://localhost:$port/mirror-index",
                allowInsecureLocalhostForTests = true,
            ),
            pluginDirectoryValidator = validationRepository::validateDirectoryForIndex,
        )
    }

    private fun writeLegacyDirectoryCache(context: Context, directory: SignedDirectory): File {
        val cacheDirectory = File(context.filesDir, "plugin-distribution")
        check(cacheDirectory.mkdirs() || cacheDirectory.isDirectory)
        val file = File(cacheDirectory, "verified-directory.bin")
        DataOutputStream(FileOutputStream(file)).use { output ->
            output.writeInt(LEGACY_DIRECTORY_CACHE_MAGIC)
            output.writeInt(LEGACY_DIRECTORY_CACHE_VERSION)
            output.writeInt(directory.bytes.size)
            output.writeInt(directory.signature.size)
            output.write(directory.bytes)
            output.write(directory.signature)
        }
        return file
    }

    private fun signedDexPackage(publisherKey: KeyPair, version: String, dexBytes: ByteArray): ByteArray {
        val pluginJar = createPluginJar(dexBytes)
        val manifest = JSONObject()
            .put("formatVersion", 1)
            .put("publisherId", PUBLISHER_ID)
            .put("pluginId", PLUGIN_ID)
            .put("version", version)
            .put("hostApi", HOST_API)
            .put("abis", JSONArray().put("x86_64"))
            .put("entryClass", SYNTHETIC_ENTRY_CLASS)
            .put(
                "files",
                JSONArray().put(
                    JSONObject()
                        .put("path", PLUGIN_JAR_PATH)
                        .put("size", pluginJar.size)
                        .put("sha256", sha256(pluginJar)),
                ),
            )
            .toString()
            .toByteArray(UTF_8)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(publisherKey.private)
            update(manifest)
            sign()
        }
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { archive ->
                archive.writeEntry("manifest.json", manifest)
                archive.writeEntry("signature.bin", signature)
                archive.writeEntry("payload/$PLUGIN_JAR_PATH", pluginJar)
            }
        }.toByteArray()
    }

    private fun createPluginJar(dexBytes: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { archive ->
            val crc = CRC32().apply { update(dexBytes) }
            archive.putNextEntry(
                ZipEntry("classes.dex").apply {
                    method = ZipEntry.STORED
                    size = dexBytes.size.toLong()
                    compressedSize = dexBytes.size.toLong()
                    this.crc = crc.value
                },
            )
            archive.write(dexBytes)
            archive.closeEntry()
        }
    }.toByteArray()

    private fun ZipOutputStream.writeEntry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private data class PluginDefinition(
        val version: String,
        val publisherKey: PublicKey,
        val packageBytes: ByteArray,
        val githubUrl: String,
        val giteeUrl: String?,
        val pluginId: String = PLUGIN_ID,
        val publisherId: String = PUBLISHER_ID,
        val hostApi: String = HOST_API,
        val minHostVersionCode: Long? = null,
        val minHostVersionName: String? = null,
    )

    private data class SignedDirectory(val bytes: ByteArray, val signature: ByteArray, val rootKey: KeyPair)

    private fun release(
        version: String,
        publisherKey: KeyPair,
        packageBytes: ByteArray,
        githubUrl: String,
        giteeUrl: String? = null,
        minHostVersionCode: Long? = null,
        minHostVersionName: String? = null,
    ) = PluginDefinition(
        version = version,
        publisherKey = publisherKey.public,
        packageBytes = packageBytes,
        githubUrl = githubUrl,
        giteeUrl = giteeUrl,
        minHostVersionCode = minHostVersionCode,
        minHostVersionName = minHostVersionName,
    )

    private fun signedDirectory(rootKey: KeyPair, releases: List<PluginDefinition>): SignedDirectory {
        val ordered = releases.sortedBy(PluginDefinition::version)
        val plugins = JSONArray()
        for (release in ordered) {
            val packageMetadata = JSONObject()
                .put("size", release.packageBytes.size)
                .put("sha256", sha256(release.packageBytes))
                .put("githubUrl", release.githubUrl)
            release.giteeUrl?.let { packageMetadata.put("giteeUrl", it) }
            val pluginObject = JSONObject()
                .put("publisherId", release.publisherId)
                .put("pluginId", release.pluginId)
                .put("version", release.version)
                .put("hostApi", release.hostApi)
                .put("abis", JSONArray().put("x86_64"))
                .put("publisherPublicKey", Base64.getEncoder().encodeToString(release.publisherKey.encoded))
                .put("package", packageMetadata)
            release.minHostVersionCode?.let { pluginObject.put("minHostVersionCode", it) }
            release.minHostVersionName?.let { pluginObject.put("minHostVersionName", it) }
            plugins.put(pluginObject)
        }
        val json = JSONObject().put("formatVersion", 1).put("plugins", plugins).toString().toByteArray(UTF_8)
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(rootKey.private)
        signer.update(json)
        return SignedDirectory(json, signer.sign(), rootKey)
    }

    private fun releaseApi(
        port: Int,
        directory: SignedDirectory,
        channel: String = "stable",
        appGiteeUrl: String? = null,
    ): ByteArray {
        val channelIndex = JSONObject().put("pluginDirectory", JSONObject(directory.bytes.toString(UTF_8)))
        appGiteeUrl?.let { url ->
            channelIndex.put(
                "app",
                JSONObject()
                    .put("packageName", "com.elymbot.android")
                    .put("versionCode", 1)
                    .put("versionName", "0.1.0")
                    .put("size", 1)
                    .put("sha256", "0".repeat(64))
                    .put("githubUrl", "https://github.com/undertaker33/ElymBot/releases/download/v0.1.0/ElymBot.apk")
                    .put("giteeUrl", url),
            )
        }
        val payload = JSONObject()
            .put(
                "channels",
                JSONObject().put(channel, channelIndex),
            )
            .put("formatVersion", 1)
            .toString()
            .toByteArray(UTF_8)
        val rootSignature = Signature.getInstance("SHA256withRSA").run {
            initSign(directory.rootKey.private)
            update(payload)
            sign()
        }
        return JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(payload))
            .put("signature", Base64.getEncoder().encodeToString(rootSignature))
            .toString()
            .toByteArray(UTF_8)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(size * 2)
        forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xff
            chars[index * 2] = digits[value ushr 4]
            chars[index * 2 + 1] = digits[value and 0x0f]
        }
        return String(chars)
    }

    private companion object {
        const val PLUGIN_ID = "synthetic-plugin"
        const val PUBLISHER_ID = "synthetic-publisher"
        const val HOST_API = "elymbot-plugin-api-v1"
        const val PLUGIN_JAR_PATH = "plugin.jar"
        const val PLUGIN_FIXTURE_DEX_ASSET = "plugin-fixtures/signed-dex-plugin.dex"
        const val SYNTHETIC_ENTRY_CLASS = "com.elymbot.testfixture.SignedDexPluginEntrypoint"
        const val SYNTHETIC_PREPARE_ATTEMPTS_PROPERTY = "elymbot.test.dex.prepare-attempts"
        const val SYNTHETIC_PREPARE_FAIL_PROPERTY = "elymbot.test.dex.fail-prepare"
        const val LEGACY_DIRECTORY_CACHE_MAGIC = 0x454C5044
        const val LEGACY_DIRECTORY_CACHE_VERSION = 1
    }

    private class LocalHttpServer : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "plugin-distribution-http-fixture").apply { isDaemon = true }
        }
        private val responses = ConcurrentHashMap<String, Response>()
        private val requests = ConcurrentHashMap<String, AtomicInteger>()
        @Volatile private var closed = false
        val port: Int = server.localPort

        init {
            executor.execute {
                while (!closed) {
                    try {
                        server.accept().use(::respond)
                    } catch (_: Exception) {
                        if (!closed) continue
                    }
                }
            }
        }

        fun respond(path: String, status: Int, body: ByteArray, delayMillis: Long = 0L) {
            responses[path] = Response(status, body, delayMillis)
        }

        fun redirect(path: String, location: String) {
            responses[path] = Response(status = 302, body = ByteArray(0), headers = mapOf("Location" to location))
        }

        fun replace(path: String, status: Int, body: ByteArray, delayMillis: Long = 0L) {
            responses[path] = Response(status, body, delayMillis)
        }

        fun respondUntilReleased(path: String, status: Int, body: ByteArray): CountDownLatch {
            val gate = CountDownLatch(1)
            responses[path] = Response(status, body, responseGate = gate)
            return gate
        }

        fun requestCount(path: String): Int = requests[path]?.get() ?: 0

        private fun respond(socket: Socket) {
            socket.soTimeout = 5_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
            while (readLine(input)?.isNotEmpty() == true) Unit
            requests.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            val response = responses[path] ?: Response(404, byteArrayOf())
            if (response.delayMillis > 0) Thread.sleep(response.delayMillis)
            response.responseGate?.await()
            val reason = when (response.status) {
                200 -> "OK"
                302 -> "Found"
                503 -> "Service Unavailable"
                else -> "Not Found"
            }
            val output = BufferedOutputStream(socket.getOutputStream())
            output.write("HTTP/1.1 ${response.status} $reason\r\n".toByteArray(UTF_8))
            output.write("Content-Length: ${response.body.size}\r\n".toByteArray(UTF_8))
            output.write("Content-Type: application/octet-stream\r\n".toByteArray(UTF_8))
            response.headers.forEach { (name, value) ->
                output.write("$name: $value\r\n".toByteArray(UTF_8))
            }
            output.write("Connection: close\r\n\r\n".toByteArray(UTF_8))
            output.write(response.body)
            output.flush()
        }

        private fun readLine(input: BufferedInputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val value = input.read()
                if (value < 0) return if (bytes.size() == 0) null else bytes.toString(UTF_8.name())
                if (value == '\n'.code) break
                if (value != '\r'.code) bytes.write(value)
                if (bytes.size() > 8_192) return null
            }
            return bytes.toString(UTF_8.name())
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
            executor.shutdownNow()
        }

        private data class Response(
            val status: Int,
            val body: ByteArray,
            val delayMillis: Long = 0L,
            val responseGate: CountDownLatch? = null,
            val headers: Map<String, String> = emptyMap(),
        )
    }

    private class TestStorageContext(base: Context) : ContextWrapper(base), Closeable {
        private val root = File(base.cacheDir, "plugin-distribution-test-${UUID.randomUUID()}").apply {
            check(mkdirs() || isDirectory)
        }
        private val isolatedFiles = File(root, "files").apply { check(mkdirs() || isDirectory) }
        private val isolatedCache = File(root, "cache").apply { check(mkdirs() || isDirectory) }

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = isolatedFiles
        override fun getCacheDir(): File = isolatedCache

        override fun close() {
            check(root.deleteRecursively())
        }
    }

}
