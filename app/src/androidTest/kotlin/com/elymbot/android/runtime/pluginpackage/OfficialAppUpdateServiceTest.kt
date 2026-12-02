package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.ArtifactTransferProgress
import com.elymbot.android.ui.AppUpdateUiStatus
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfficialAppUpdateServiceTest {
    @Test
    fun appStartupChecksOnceAndManualCheckCanRecoverFromNetworkFailure() = runBlocking<Unit> {
        isolatedContext().use { context ->
            LocalHttpServer().use { server ->
                val app = installedApp(context)
                val rootKey = newKeyPair()
                val indexProvider = releaseIndexProvider(context, rootKey, server.port)
                val job = Job()
                server.respond("/latest", 503, ByteArray(0))
                try {
                    val host = AppHostManagementUiService(
                        context = context,
                        runtimeManager = PluginRuntimeManager(context),
                        configurationLoad = OfficialPluginDistributionConfigurationLoad.NotConfigured,
                        distributionRepository = OfficialPluginDistributionRepository(context, null),
                        appUpdateService = service(context, app, indexProvider),
                        scope = CoroutineScope(job + Dispatchers.IO),
                    )
                    val failure = withTimeout(5_000) {
                        host.appUpdate.first { it.status != AppUpdateUiStatus.Checking }
                    }
                    assertEquals(AppUpdateUiStatus.NetworkError, failure.status)
                    assertEquals(1, server.requestCount("/latest"))
                    assertEquals(1, server.requestCount("/mirror-index"))

                    host.checkForAppUpdate(forceRefresh = false)
                    assertEquals(1, server.requestCount("/latest"))

                    val apk = "unrequested APK fixture".toByteArray(UTF_8)
                    server.replace(
                        "/latest",
                        200,
                        releaseIndex(
                            rootKey,
                            appRecord(
                                packageName = app.packageName,
                                versionCode = app.versionCode + 1,
                                versionName = "0.1.1-test",
                                apkBytes = apk,
                                githubUrl = "http://localhost:${server.port}/app.apk",
                            ),
                        ),
                    )
                    server.respond("/app.apk", 200, apk)
                    host.checkForAppUpdate(forceRefresh = true)
                    assertEquals(AppUpdateUiStatus.UpdateAvailable, host.appUpdate.value.status)
                    assertEquals(2, server.requestCount("/latest"))
                    assertEquals(0, server.requestCount("/app.apk"))
                } finally {
                    job.cancelAndJoin()
                }
            }
        }
    }

    @Test
    fun productionConfigurationSelectsPackageSignerAndReleaseRecordForEachBuild() {
        val stableRelease = OfficialAppUpdateConfiguration.forBuild(debugBuild = false, releaseChannel = "stable")
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_PACKAGE_NAME, stableRelease.packageName)
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_SIGNER_SHA256, stableRelease.trustedSignerSha256)
        assertEquals(false, stableRelease.debugBuild)

        val stableDebug = OfficialAppUpdateConfiguration.forBuild(debugBuild = true, releaseChannel = "stable")
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_PACKAGE_NAME, stableDebug.packageName)
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_SIGNER_SHA256, stableDebug.trustedSignerSha256)
        assertEquals(true, stableDebug.debugBuild)

        val alphaRelease = OfficialAppUpdateConfiguration.forBuild(debugBuild = false, releaseChannel = "alpha")
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_ALPHA_PACKAGE_NAME, alphaRelease.packageName)
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_SIGNER_SHA256, alphaRelease.trustedSignerSha256)
        assertEquals(false, alphaRelease.debugBuild)

        val alphaDebug = OfficialAppUpdateConfiguration.forBuild(debugBuild = true, releaseChannel = "alpha")
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_ALPHA_DEBUG_PACKAGE_NAME, alphaDebug.packageName)
        assertEquals(OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_SIGNER_SHA256, alphaDebug.trustedSignerSha256)
        assertEquals(true, alphaDebug.debugBuild)
    }

    @Test
    fun productionConfigurationUsesTheGeneratedBuildTypeAndChannel() {
        val configuration = OfficialAppUpdateConfiguration.currentBuild()
        val isDebug = BuildConfig.DEBUG
        val expectedChannel = OfficialReleaseChannel.fromWireName(BuildConfig.RELEASE_CHANNEL)
        val expectedPackage = when (expectedChannel) {
            OfficialReleaseChannel.STABLE -> if (isDebug) {
                OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_PACKAGE_NAME
            } else {
                OfficialAppUpdateConfiguration.OFFICIAL_PACKAGE_NAME
            }
            OfficialReleaseChannel.ALPHA -> if (isDebug) {
                OfficialAppUpdateConfiguration.OFFICIAL_ALPHA_DEBUG_PACKAGE_NAME
            } else {
                OfficialAppUpdateConfiguration.OFFICIAL_ALPHA_PACKAGE_NAME
            }
        }
        assertEquals(expectedPackage, configuration.packageName)
        assertEquals(isDebug, configuration.debugBuild)
        assertEquals(expectedChannel, configuration.releaseChannel)
        assertEquals(
            if (isDebug) OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_SIGNER_SHA256
            else OfficialAppUpdateConfiguration.OFFICIAL_SIGNER_SHA256,
            configuration.trustedSignerSha256,
        )
    }

    @Test
    fun signedChannelWithoutAnAppRecordReportsMissingMetadata() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        server.respond(
            "/latest",
            200,
            releaseIndex(rootKey, app = null),
        )
        try {
            val service = service(context, app, releaseIndexProvider(context, rootKey, server.port))
            val result = service.checkForUpdate()
            assertEquals(AppUpdateStatus.METADATA_MISSING, result.status)
            assertNull(result.availableUpdate)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun matchingInstalledDebugSignerSelectsTheDebugRecord() = runBlocking {
        assumeTrue(BuildConfig.RELEASE_CHANNEL == OfficialReleaseChannel.STABLE.wireName)
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val apkBytes = "debug APK fixture".toByteArray(UTF_8)
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey = rootKey,
                app = appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 5,
                    versionName = "0.1.5-release-fixture",
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/release.apk",
                ),
                debugApp = appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 1,
                    versionName = "0.1.1-debug-fixture",
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/debug.apk",
                ),
            ),
        )

        try {
            val configuration = testConfiguration(
                app = app,
                debugBuild = true,
                trustedSignerSha256 = app.signerSha256,
            )
            val result = service(
                context,
                app,
                releaseIndexProvider(context, rootKey, server.port),
                configuration,
            ).checkForUpdate()
            assertEquals(AppUpdateStatus.UPDATE_AVAILABLE, result.status)
            assertEquals(app.versionCode + 1, result.availableUpdate?.versionCode)
            assertEquals("0.1.1-debug-fixture", result.availableUpdate?.versionName)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun otherInstalledDebugSignerIsRejectedBeforeNetwork() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        try {
            val otherSigner = if (app.signerSha256.equals(
                    OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_SIGNER_SHA256,
                    ignoreCase = true,
                )
            ) {
                OfficialAppUpdateConfiguration.OFFICIAL_SIGNER_SHA256
            } else {
                OfficialAppUpdateConfiguration.OFFICIAL_DEBUG_SIGNER_SHA256
            }
            val result = service(
                context,
                app,
                releaseIndexProvider(context, rootKey, server.port),
                testConfiguration(app, debugBuild = true, trustedSignerSha256 = otherSigner),
            ).checkForUpdate()
            assertEquals(AppUpdateStatus.INCOMPATIBLE_INSTALLATION, result.status)
            assertEquals(0, server.requestCount("/latest"))
            assertEquals(0, server.requestCount("/mirror-index"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun debugBuildWithoutDebugRecordReportsMissingMetadataEvenWhenAppRecordExists() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey = rootKey,
                app = appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 1,
                    versionName = "0.1.1-release-fixture",
                    apkBytes = "release APK fixture".toByteArray(UTF_8),
                    githubUrl = "http://localhost:${server.port}/release.apk",
                ),
            ),
        )
        try {
            val result = service(
                context,
                app,
                releaseIndexProvider(context, rootKey, server.port),
                testConfiguration(app, debugBuild = true),
            ).checkForUpdate()
            assertEquals(AppUpdateStatus.METADATA_MISSING, result.status)
            assertNull(result.availableUpdate)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun alphaDebugWithoutDebugRecordReportsMissingMetadata() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey = rootKey,
                app = appRecord(
                    packageName = OfficialAppUpdateConfiguration.OFFICIAL_ALPHA_PACKAGE_NAME,
                    versionCode = app.versionCode + 1,
                    versionName = "0.2.0-alpha-fixture",
                    apkBytes = "alpha APK fixture".toByteArray(UTF_8),
                    githubUrl = "http://localhost:${server.port}/alpha.apk",
                ),
                channel = OfficialReleaseChannel.ALPHA.wireName,
            ),
        )
        try {
            val result = service(
                context,
                app,
                releaseIndexProvider(context, rootKey, server.port, OfficialReleaseChannel.ALPHA),
                testConfiguration(app, debugBuild = true, releaseChannel = OfficialReleaseChannel.ALPHA),
            ).checkForUpdate()
            assertEquals(AppUpdateStatus.METADATA_MISSING, result.status)
            assertNull(result.availableUpdate)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun alphaReleaseUsesAppRecordAndDoesNotOfferLegacyStablePackage() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val alphaApk = "alpha APK fixture".toByteArray(UTF_8)
        val provider = releaseIndexProvider(context, rootKey, server.port, OfficialReleaseChannel.ALPHA)
        val alphaConfiguration = testConfiguration(app, releaseChannel = OfficialReleaseChannel.ALPHA)
        try {
            server.respond(
                "/latest",
                200,
                releaseIndex(
                    rootKey = rootKey,
                    app = appRecord(
                        packageName = app.packageName,
                        versionCode = app.versionCode + 1,
                        versionName = "0.2.0-alpha-fixture",
                        apkBytes = alphaApk,
                        githubUrl = "http://localhost:${server.port}/alpha.apk",
                    ),
                    channel = OfficialReleaseChannel.ALPHA.wireName,
                ),
            )
            val matchingAlpha = service(context, app, provider, alphaConfiguration).checkForUpdate()
            assertEquals(AppUpdateStatus.UPDATE_AVAILABLE, matchingAlpha.status)
            assertEquals(app.versionCode + 1, matchingAlpha.availableUpdate?.versionCode)

            server.replace(
                "/latest",
                200,
                releaseIndex(
                    rootKey = rootKey,
                    app = appRecord(
                        packageName = OfficialAppUpdateConfiguration.OFFICIAL_PACKAGE_NAME,
                        versionCode = app.versionCode + 10,
                        versionName = "0.2.0-alpha-legacy-fixture",
                        apkBytes = alphaApk,
                        githubUrl = "http://localhost:${server.port}/legacy.apk",
                    ),
                    channel = OfficialReleaseChannel.ALPHA.wireName,
                ),
            )
            val legacyAlpha = service(context, app, provider, alphaConfiguration).checkForUpdate(forceRefresh = true)
            assertEquals(AppUpdateStatus.METADATA_MISSING, legacyAlpha.status)
            assertNull(legacyAlpha.availableUpdate)
            assertEquals(0, server.requestCount("/legacy.apk"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun newerNumericVersionIsAvailableWithoutDownloadingApkBeforeConfirmation() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val apkBytes = "synthetic apk transfer fixture".toByteArray(UTF_8)
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey,
                appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 1,
                    versionName = "0.1.1-test",
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/app.apk",
                ),
            ),
        )
        server.respond("/app.apk", 200, apkBytes)

        try {
            val result = service(context, app, releaseIndexProvider(context, rootKey, server.port)).checkForUpdate()
            assertEquals(AppUpdateStatus.UPDATE_AVAILABLE, result.status)
            assertNotNull(result.availableUpdate)
            val offer = requireNotNull(result.availableUpdate)
            assertEquals(app.packageName, offer.packageName)
            assertEquals(app.versionCode + 1, offer.versionCode)
            assertEquals("0.1.1-test", offer.versionName)
            assertEquals(0, server.requestCount("/app.apk"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun appDownloadUsesGiteeOnlyAfterGithubTransferFailure() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val apkBytes = "synthetic APK bytes".toByteArray(UTF_8)
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey,
                appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 1,
                    versionName = "0.1.1-test",
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/github.apk",
                    giteeUrl = "http://localhost:${server.port}/gitee.apk",
                ),
            ),
        )
        server.respond("/github.apk", 503, byteArrayOf())
        server.respond("/gitee.apk", 200, apkBytes)

        try {
            val service = service(context, app, releaseIndexProvider(context, rootKey, server.port))
            val offer = requireNotNull(service.checkForUpdate().availableUpdate)
            assertNotNull(runCatching { service.downloadAndVerify(offer) }.exceptionOrNull())
            assertEquals(1, server.requestCount("/github.apk"))
            assertEquals(1, server.requestCount("/gitee.apk"))
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun wrongPackageIsRejectedAndApkDigestMismatchDoesNotUseMirror() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val apkBytes = "apk".toByteArray(UTF_8)
        val service = service(context, app, releaseIndexProvider(context, rootKey, server.port))
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey,
                appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode + 1,
                    versionName = "0.1.1-test",
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/app.apk",
                    digest = "0".repeat(64),
                    giteeUrl = "http://localhost:${server.port}/mirror.apk",
                ),
            ),
        )
        server.respond("/app.apk", 200, apkBytes)

        try {
            val badDigest = service.checkForUpdate()
            assertEquals(AppUpdateStatus.UPDATE_AVAILABLE, badDigest.status)
            val progress = mutableListOf<ArtifactTransferProgress>()
            val downloadFailure = runCatching {
                service.downloadAndVerify(requireNotNull(badDigest.availableUpdate)) { progress.add(it) }
            }.exceptionOrNull()
            assertNotNull(downloadFailure)
            assertTrue(progress.any { it.phase == ArtifactTransferPhase.Downloading && it.downloadedBytes == apkBytes.size.toLong() })
            assertTrue(progress.any {
                it.phase == ArtifactTransferPhase.Verifying &&
                    it.downloadedBytes == apkBytes.size.toLong() && it.totalBytes == apkBytes.size.toLong()
            })
            assertEquals(1, server.requestCount("/app.apk"))
            assertEquals(0, server.requestCount("/mirror.apk"))

            val wrongPackage = appRecord(
                packageName = "com.example.other",
                versionCode = app.versionCode + 1,
                versionName = "0.1.1-test",
                apkBytes = apkBytes,
                githubUrl = "http://localhost:${server.port}/app.apk",
            )
            server.replace(
                "/latest",
                200,
                releaseIndex(rootKey, wrongPackage),
            )
            val wrongIdentity = service.checkForUpdate(forceRefresh = true)
            assertEquals(AppUpdateStatus.INVALID_RELEASE, wrongIdentity.status)
            assertNull(wrongIdentity.availableUpdate)
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun currentOrOlderNumericVersionIsUpToDate() = runBlocking {
        val context = isolatedContext()
        val server = LocalHttpServer()
        val app = installedApp(context)
        val rootKey = newKeyPair()
        val apkBytes = "unused apk bytes".toByteArray(UTF_8)
        server.respond(
            "/latest",
            200,
            releaseIndex(
                rootKey,
                appRecord(
                    packageName = app.packageName,
                    versionCode = app.versionCode,
                    versionName = app.versionName,
                    apkBytes = apkBytes,
                    githubUrl = "http://localhost:${server.port}/app.apk",
                ),
            ),
        )

        try {
            val service = service(context, app, releaseIndexProvider(context, rootKey, server.port))
            val result = service.checkForUpdate()
            assertEquals(AppUpdateStatus.UP_TO_DATE, result.status)
            assertNull(result.availableUpdate)
            assertEquals(0, server.requestCount("/app.apk"))

            if (app.versionCode > 1L) {
                server.replace(
                    "/latest",
                    200,
                    releaseIndex(
                        rootKey,
                        appRecord(
                            packageName = app.packageName,
                            versionCode = app.versionCode - 1,
                            versionName = "0.1.0-older-fixture",
                            apkBytes = apkBytes,
                            githubUrl = "http://localhost:${server.port}/older.apk",
                        ),
                    ),
                )
                val older = service.checkForUpdate(forceRefresh = true)
                assertEquals(AppUpdateStatus.UP_TO_DATE, older.status)
                assertNull(older.availableUpdate)
                assertEquals(0, server.requestCount("/older.apk"))
            }
        } finally {
            server.close()
            context.close()
        }
    }

    @Test
    fun installerIntentUsesReadOnlyAppUpdateProviderUri() {
        val context = targetContext()
        val app = installedApp(context)
        val service = OfficialAppUpdateService(
            context,
            OfficialAppUpdateConfiguration(
                packageName = app.packageName,
                trustedSignerSha256 = app.signerSha256,
            ),
        )
        val updateDirectory = File(context.cacheDir, "app-updates")
        val createdUpdateDirectory = if (updateDirectory.exists()) {
            false
        } else {
            check(updateDirectory.mkdir())
            true
        }
        val packageFile = File(updateDirectory, "installer-test-${UUID.randomUUID()}.apk")
        val packageBytes = "scoped installer URI fixture".toByteArray(UTF_8)
        var createdPackageFile = false
        var verifiedUpdate: VerifiedAppUpdateApk? = null
        try {
            check(updateDirectory.isDirectory)
            check(!Files.isSymbolicLink(updateDirectory.toPath()))
            check(updateDirectory.canonicalFile.toPath().startsWith(context.cacheDir.canonicalFile.toPath()))
            createdPackageFile = packageFile.createNewFile()
            check(createdPackageFile)
            packageFile.writeBytes(packageBytes)
            check(packageFile.setReadable(false, false))
            check(packageFile.setReadable(true, true))
            check(packageFile.setWritable(false, false))
            assertFalse(packageFile.canWrite())

            // The private owner token keeps production intent creation restricted to service-verified handles.
            val tokenField = OfficialAppUpdateService::class.java.getDeclaredField("serviceToken")
                .apply { isAccessible = true }
            val ownerToken = tokenField.get(service)
            val update = VerifiedAppUpdateApk(
                packageFile = packageFile,
                versionCode = app.versionCode + 1,
                versionName = "0.1.1-test",
                ownerToken = ownerToken,
            )
            verifiedUpdate = update

            val intent = service.installerIntent(context, update)
            assertEquals(Intent.ACTION_INSTALL_PACKAGE, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT, false))

            val uri = requireNotNull(intent.data)
            assertEquals("content", uri.scheme)
            assertEquals("${context.packageName}.updates", uri.authority)
            assertEquals("app_updates", uri.pathSegments.first())
            assertEquals(packageFile.name, uri.lastPathSegment)
            val sharedBytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
            assertArrayEquals(packageBytes, sharedBytes)
        } finally {
            verifiedUpdate?.close()
            if (createdPackageFile && packageFile.exists()) packageFile.delete()
            if (createdUpdateDirectory && updateDirectory.list()?.isEmpty() == true) updateDirectory.delete()
        }
    }

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun isolatedContext(): TestStorageContext = TestStorageContext(targetContext())

    private fun installedApp(context: Context): InstalledApp {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, flags)
        @Suppress("DEPRECATION")
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            info.signatures?.toList().orEmpty()
        }
        return InstalledApp(
            packageName = context.packageName,
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong(),
            versionName = info.versionName.orEmpty(),
            signerSha256 = sha256(signatures.single().toByteArray()),
        )
    }

    private fun service(
        context: Context,
        app: InstalledApp,
        indexProvider: OfficialReleaseIndexProvider,
        configuration: OfficialAppUpdateConfiguration = testConfiguration(app),
    ) = OfficialAppUpdateService(
        context = context,
        configuration = configuration,
        releaseIndexProvider = indexProvider,
    )

    private fun testConfiguration(
        app: InstalledApp,
        debugBuild: Boolean = false,
        releaseChannel: OfficialReleaseChannel = OfficialReleaseChannel.STABLE,
        trustedSignerSha256: String = app.signerSha256,
    ) = OfficialAppUpdateConfiguration(
        packageName = app.packageName,
        trustedSignerSha256 = trustedSignerSha256,
        allowInsecureLocalhostForTests = true,
        releaseChannel = releaseChannel,
        debugBuild = debugBuild,
    )

    private data class InstalledApp(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val signerSha256: String,
    )

    private fun releaseIndexProvider(
        context: Context,
        rootKey: KeyPair,
        port: Int,
        channel: OfficialReleaseChannel = OfficialReleaseChannel.STABLE,
    ) = OfficialReleaseIndexProvider(
        context = context,
        trustedRootKey = rootKey.public,
        settings = OfficialReleaseIndexSettings(
            channel = channel,
            githubIndexUrl = "http://localhost:$port/latest",
            giteeIndexUrl = "http://localhost:$port/mirror-index",
            allowInsecureLocalhostForTests = true,
        ),
    )

    private fun appRecord(
        packageName: String,
        versionCode: Long,
        versionName: String,
        apkBytes: ByteArray,
        githubUrl: String,
        digest: String = sha256(apkBytes),
        giteeUrl: String? = null,
    ): JSONObject = JSONObject()
        .put("packageName", packageName)
        .put("versionCode", versionCode)
        .put("versionName", versionName)
        .put("size", apkBytes.size)
        .put("sha256", digest)
        .put("githubUrl", githubUrl)
        .apply { giteeUrl?.let { put("giteeUrl", it) } }

    private fun releaseIndex(
        rootKey: KeyPair,
        app: JSONObject?,
        channel: String = "stable",
        debugApp: JSONObject? = null,
    ): ByteArray {
        val channelValue = JSONObject()
        app?.let { channelValue.put("app", it) }
        debugApp?.let { channelValue.put("debugApp", it) }
        val payload = JSONObject()
            .put("formatVersion", 1)
            .put("channels", JSONObject().put(channel, channelValue))
            .toString()
            .toByteArray(UTF_8)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(rootKey.private)
            update(payload)
            sign()
        }
        return JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(payload))
            .put("signature", Base64.getEncoder().encodeToString(signature))
            .toString()
            .toByteArray(UTF_8)
    }

    private fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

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

    private class LocalHttpServer : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "app-update-http-fixture").apply { isDaemon = true }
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

        fun respond(path: String, status: Int, body: ByteArray) {
            responses[path] = Response(status, body)
        }

        fun replace(path: String, status: Int, body: ByteArray) {
            responses[path] = Response(status, body)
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
            val reason = if (response.status == 200) "OK" else "Not Found"
            val output = BufferedOutputStream(socket.getOutputStream())
            output.write("HTTP/1.1 ${response.status} $reason\r\n".toByteArray(UTF_8))
            output.write("Content-Length: ${response.body.size}\r\n".toByteArray(UTF_8))
            output.write("Connection: close\r\n\r\n".toByteArray(UTF_8))
            output.write(response.body)
            output.flush()
        }

        private fun readLine(input: BufferedInputStream): String? {
            val output = ByteArrayOutputStream()
            while (true) {
                val value = input.read()
                if (value < 0) return if (output.size() == 0) null else output.toString(UTF_8.name())
                if (value == '\n'.code) break
                if (value != '\r'.code) output.write(value)
                if (output.size() > 8_192) return null
            }
            return output.toString(UTF_8.name())
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
            executor.shutdownNow()
        }

        private data class Response(val status: Int, val body: ByteArray)
    }

    private class TestStorageContext(base: Context) : ContextWrapper(base), Closeable {
        private val root = File(base.cacheDir, "app-update-test-${UUID.randomUUID()}").apply {
            check(mkdirs() || isDirectory)
        }
        private val files = File(root, "files").apply { check(mkdirs() || isDirectory) }
        private val cache = File(root, "cache").apply { check(mkdirs() || isDirectory) }

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache

        override fun close() {
            assertTrue(root.deleteRecursively())
        }
    }
}
