package com.elymbot.android.diagnostics

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.R
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidDiagnosticExportServiceTest {
    @Test
    @Suppress("DEPRECATION")
    fun sharedExportSurvivesHandleReleaseAndCleanupForDelayedProviderRead() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val logDirectory = File(context.cacheDir, "diagnostics/test-log-${UUID.randomUUID()}")
        val coordinator = CacheCleanupCoordinator()
        val exports = AndroidDiagnosticExportService(
            context = context,
            logStore = RuntimeDiagnosticLogStore(logDirectory),
            cleanupCoordinator = coordinator,
            snapshotProvider = { sampleSnapshot() },
        )
        val service = AndroidDiagnosticService(
            exports = exports,
            textModelProvider = DiagnosticTextModelProvider { null },
            modelGateway = NoModelGateway,
        )
        var handle: DiagnosticExportHandle? = null

        try {
            assertProviderAuthorities(context)
            assertUpdateProviderCanReadItsOwnedCacheFile(context)
            service.registerCacheOwner()
            val export = service.createExport()
            handle = export
            val shareIntent = service.createShareIntent(export)

            assertEquals(Intent.ACTION_SEND, shareIntent.action)
            assertEquals("application/zip", shareIntent.type)
            assertEquals(export.uri, shareIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertTrue(shareIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(export.uri, shareIntent.clipData?.getItemAt(0)?.uri)

            export.release()
            val cleanup = coordinator.cleanAll().single { it.ownerId == DiagnosticExportCacheOwner.OWNER_ID }
            assertFalse(cleanup.failed)
            assertTrue(export.sourceFile().isFile)

            assertEquals(
                export.markdown,
                service.previewExportFile(export, DiagnosticExportWriter.REPORT_ENTRY_NAME),
            )
            val entryNames = withContext(Dispatchers.IO) {
                val stream = requireNotNull(context.contentResolver.openInputStream(export.uri))
                ZipInputStream(stream).use { zip ->
                    buildSet {
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            add(entry.name)
                        }
                    }
                }
            }
            assertTrue(DiagnosticExportWriter.REPORT_ENTRY_NAME in entryNames)
            assertTrue(DiagnosticExportWriter.LOG_ENTRY_NAME in entryNames)
        } finally {
            handle?.let { export ->
                export.release()
                val archive = export.sourceFile()
                val archiveName = archive.name
                archive.delete()
                archive.parentFile?.listFiles().orEmpty()
                    .filter { file ->
                        DiagnosticExportShareLeaseFiles.archiveResourceIdFromMarker(file.name) == archiveName ||
                            DiagnosticExportShareLeaseFiles.archiveResourceIdFromTemporary(file.name) == archiveName
                    }
                    .forEach(File::delete)
            }
            logDirectory.deleteRecursively()
        }
    }

    private fun assertProviderAuthorities(context: android.content.Context) {
        val pathMetadata = "android.support.FILE_PROVIDER_PATHS"
        val diagnosticProvider = requireNotNull(
            context.packageManager.resolveContentProvider(
                "${context.packageName}.diagnostics",
                PackageManager.GET_META_DATA,
            ),
        )
        val updateProvider = requireNotNull(
            context.packageManager.resolveContentProvider(
                "${context.packageName}.updates",
                PackageManager.GET_META_DATA,
            ),
        )

        assertEquals(AndroidDiagnosticFileProvider::class.java.name, diagnosticProvider.name)
        assertEquals(FileProvider::class.java.name, updateProvider.name)
        assertEquals(R.xml.app_diagnostic_paths, diagnosticProvider.metaData?.getInt(pathMetadata))
        assertEquals(R.xml.app_update_paths, updateProvider.metaData?.getInt(pathMetadata))
    }

    private fun assertUpdateProviderCanReadItsOwnedCacheFile(context: android.content.Context) {
        val updateDirectory = File(context.cacheDir, "app-updates")
        assertTrue(updateDirectory.mkdirs() || updateDirectory.isDirectory)
        val file = File(updateDirectory, "provider-${UUID.randomUUID()}.txt")
        file.writeText("update-provider")

        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.updates",
                file,
            )
            val content = requireNotNull(context.contentResolver.openInputStream(uri))
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            assertEquals("update-provider", content)
        } finally {
            file.delete()
            updateDirectory.delete()
        }
    }

    private object NoModelGateway : ModelGateway {
        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.UNKNOWN,
            vision = CapabilityStatus.UNKNOWN,
            structuredToolCalls = CapabilityStatus.UNKNOWN,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse =
            error("The export test must not call a model")
    }

    private fun sampleSnapshot() = DiagnosticSnapshot(
        generatedAtEpochMillis = 100,
        appVersionName = "0.2.0-alpha.2",
        appVersionCode = 3,
        releaseChannel = DiagnosticReleaseChannel.ALPHA,
        androidApiLevel = android.os.Build.VERSION.SDK_INT,
        checks = listOf(DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK)),
        sessions = SessionDiagnosticSummary(0, 1, 0, 0, 0, 0),
        platforms = PlatformDiagnosticSummary(0, 0, 0, 0, 0, 0),
        cache = CacheDiagnosticSummary(0, 0, 0, null),
    )
}
