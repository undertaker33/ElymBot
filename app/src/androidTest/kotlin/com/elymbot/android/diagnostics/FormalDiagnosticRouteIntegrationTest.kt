package com.elymbot.android.diagnostics

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.ModelServiceDraft
import com.elymbot.android.ui.formatTransferBytes
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Uses the installed MainActivity, Application graph, production diagnostics services and model
 * gateway. All model traffic terminates at this device's loopback MockWebServer.
 */
@RunWith(AndroidJUnit4::class)
class FormalDiagnosticRouteIntegrationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun officialDiagnosticsEntryKeepsPrecheckOfflineAndRunsAllExportsAndSmartDiagnosisLocally() {
        val server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val application = compose.activity.application as ElymBotApplication
        val uiService = application.uiService
        val previousTextModel = runBlocking { uiService.models.first().text }
        val temporaryServiceId = "diagnostic-integration-${UUID.randomUUID()}"
        val serverResponse = """
            {"id":"local-diagnostic-response","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"Synthetic local diagnosis conclusion."},"finish_reason":"stop"}]}
        """.trimIndent()
        val destination = createTemporaryDestination(compose.activity)
        val monitor = DiagnosticExternalActionMonitor(destination.first)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = compose.activity.applicationContext
        val exportDirectory = File(targetContext.cacheDir, "diagnostics/exports")
        val exportNamesBefore = exportDirectory.list()?.toSet().orEmpty()
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        val clipboardBefore = clipboard.primaryClip
        var temporaryModelSaved = false
        var symptomEntered = false

        instrumentation.addMonitor(monitor)
        try {
            // Preserve the existing choice for teardown, then run the precheck with no selected model.
            runBlocking { uiService.setModel(ModelRole.Text, null) }
            openDiagnosticsFromOfficialSettingsFaqEntry()

            val symptomInput = compose.onNode(
                hasContentDescription(label(R.string.elym_diag_symptom_hint)) and hasSetTextAction(),
            )
            symptomInput.performScrollTo().performTextInput(SYNTHETIC_SYMPTOM)
            symptomEntered = true

            val modelMissing = label(R.string.elym_diag_check_model_missing)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(modelMissing)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(modelMissing).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText(label(R.string.elym_diag_smart_run)) and hasClickAction())
                .performScrollTo()
                .assertIsNotEnabled()
            assertEquals("Local precheck made an HTTP request without a selected model", 0, server.requestCount)
            assertNull("No-model precheck must not send an HTTP request", server.takeRequest(100, TimeUnit.MILLISECONDS))

            val sessionHistoryBefore = sessionHistorySnapshot(targetContext)

            // Action 1 of 4: copy uses the real export service and the app clipboard.
            compose.onNode(hasText(label(R.string.elym_diag_export_copy_md)) and hasClickAction())
                .performScrollTo()
                .performClick()
            waitForToastAndDismiss(R.string.elym_diag_export_copied)
            val copiedMarkdown = clipboard.primaryClip?.getItemAt(0)?.coerceToText(compose.activity)?.toString().orEmpty()
            assertTrue("Copy action did not copy the synthetic report symptom", copiedMarkdown.contains(SYNTHETIC_SYMPTOM))
            assertTrue(copiedMarkdown.contains("# ElymBot 诊断报告"))
            assertFalse(copiedMarkdown.contains(SYNTHETIC_INVALID_MARKER))

            // Action 2 of 4: the prefilled issue intent is captured and never opened in a browser.
            compose.onNode(hasText(label(R.string.elym_diag_export_prefill_issue)) and hasClickAction())
                .performScrollTo()
                .performClick()
            compose.waitUntil(5_000) { monitor.issueIntents.isNotEmpty() }
            val issueIntent = monitor.issueIntents.single()
            val issueUri = requireNotNull(issueIntent.data)
            assertEquals(Intent.ACTION_VIEW, issueIntent.action)
            assertEquals("https", issueUri.scheme)
            assertEquals("github.com", issueUri.host)
            val issueBody = issueUri.getQueryParameter("body").orEmpty()
            assertTrue(issueBody.contains(SYNTHETIC_SYMPTOM))
            assertFalse(issueBody.contains(SYNTHETIC_INVALID_MARKER))

            // Action 3 of 4: capture the production FileProvider share intent before any chooser opens.
            openExportManifest()
            val shareManifest = captureVisibleManifest()
            compose.onNode(hasText(label(R.string.elym_diag_export_share)) and hasClickAction())
                .performScrollTo()
                .performClick()
            compose.waitUntil(5_000) { monitor.chooserIntents.isNotEmpty() }
            val chooser = monitor.chooserIntents.single()
            val shareIntent = sendIntentFromChooser(chooser)
            assertEquals(Intent.ACTION_SEND, shareIntent.action)
            assertEquals("application/zip", shareIntent.type)
            assertTrue((shareIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            val shareUri = requireNotNull(shareIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals(shareUri, shareIntent.clipData?.getItemAt(0)?.uri)
            val sharedZip = requireNotNull(targetContext.contentResolver.openInputStream(shareUri)).use { it.readBytes() }
            assertZipMatchesVisibleManifest(shareManifest, sharedZip)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(label(R.string.elym_diag_export_save_zip)) and hasClickAction())
                    .fetchSemanticsNodes().isEmpty()
            }

            // Action 4 of 4: exercise the real CreateDocument launcher and production ZIP copy path.
            openExportManifest()
            val saveManifest = captureVisibleManifest()
            compose.onNode(hasText(label(R.string.elym_diag_export_save_zip)) and hasClickAction())
                .performScrollTo()
                .performClick()
            compose.waitUntil(5_000) { monitor.createDocumentIntents.isNotEmpty() }
            val createDocumentIntent = monitor.createDocumentIntents.single()
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, createDocumentIntent.action)
            assertEquals("application/zip", createDocumentIntent.type)
            assertTrue(createDocumentIntent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().endsWith(".zip"))
            waitForToastAndDismiss(R.string.elym_diag_export_saved)
            val savedZip = destination.second.readBytes()
            assertZipMatchesVisibleManifest(saveManifest, savedZip)
            val uriBytes = requireNotNull(targetContext.contentResolver.openInputStream(monitor.destinationUri))
                .use { it.readBytes() }
            assertTrue(savedZip.contentEquals(uriBytes))

            assertEquals("Precheck and export actions must remain offline", 0, server.requestCount)
            assertNull("No-model export must not send an HTTP request", server.takeRequest(100, TimeUnit.MILLISECONDS))
            assertEquals("Issue and share actions were intercepted before any external app opened", 1, monitor.issueIntents.size)
            assertEquals("Share action must not launch a recipient", 1, monitor.chooserIntents.size)
            assertEquals(sessionHistoryBefore, sessionHistorySnapshot(targetContext))

            // The model uses a synthetic invalid marker and points only at this process's loopback server.
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(serverResponse)
                    .build(),
            )
            runBlocking {
                uiService.saveModelService(
                    ModelServiceDraft(
                        id = temporaryServiceId,
                        provider = "openai-compatible",
                        name = "Local diagnostic test model",
                        baseUrl = server.url("/v1").toString().trimEnd('/'),
                        apiKey = SYNTHETIC_INVALID_MARKER,
                        modelId = SYNTHETIC_MODEL_ID,
                    ),
                )
                temporaryModelSaved = true
                val choice = ModelChoice(temporaryServiceId, SYNTHETIC_MODEL_ID)
                uiService.setModel(ModelRole.Text, choice)
                val config = uiService.models.first { it.text == choice }
                assertTrue(config.services.single { it.id == temporaryServiceId }.hasKey)
            }

            // Re-enter via the same Settings -> FAQ -> Diagnostics route so the page refreshes real model state.
            compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
            waitForHeading(R.string.elym_faq)
            openDiagnosticPageFromFaq()
            val smartAction = compose.onNode(hasText(label(R.string.elym_diag_smart_run)) and hasClickAction())
            compose.waitUntil(10_000) {
                runCatching { smartAction.assertIsEnabled(); true }.getOrDefault(false)
            }
            assertEquals("Configured local model must still be idle before explicit user action", 0, server.requestCount)
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))

            smartAction.performScrollTo().performClick()
            val conclusion = "Synthetic local diagnosis conclusion."
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(conclusion)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(conclusion).performScrollTo().assertIsDisplayed()

            val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) {
                "Explicit smart diagnosis did not reach the local MockWebServer"
            }
            assertEquals("POST", request.method)
            assertEquals("/v1/chat/completions", request.url.encodedPath)
            assertTrue(
                "The synthetic credential marker must be confined to the authentication header",
                request.headers["Authorization"] == "Bearer $SYNTHETIC_INVALID_MARKER",
            )
            val requestJson = JSONObject(request.body?.utf8().orEmpty())
            assertEquals(SYNTHETIC_MODEL_ID, requestJson.getString("model"))
            assertFalse("Smart diagnosis request must not include tools", requestJson.has("tools"))
            val messages = requestJson.getJSONArray("messages")
            assertEquals("The final HTTP request must contain only the fixed prompt and one symptom", 2, messages.length())
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals("user", messages.getJSONObject(1).getString("role"))
            assertEquals(
                DiagnosticReportBuilder.smartDiagnosisSystemPrompt(),
                messages.getJSONObject(0).getString("content"),
            )
            val sentUserMessage = messages.getJSONObject(1).getString("content")
            val usedSnapshot = requireNotNull(application.diagnosticService.state.value.snapshot)
            assertEquals(
                "The user message must equal the current diagnostic snapshot plus the explicit symptom",
                DiagnosticReportBuilder.smartDiagnosisInput(
                    usedSnapshot, SYNTHETIC_SYMPTOM, LocalDiagnosticConclusion(targetContext).language(),
                ),
                sentUserMessage,
            )
            assertTrue(sentUserMessage.contains(SYNTHETIC_SYMPTOM))
            assertFalse(request.body?.utf8().orEmpty().contains(SYNTHETIC_INVALID_MARKER))
            assertNull("One explicit click must produce exactly one model request", server.takeRequest(100, TimeUnit.MILLISECONDS))

            // A bare uncertain reply uses the real localized local findings without another request.
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"id":"uncertain","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"目前无法判断"},"finish_reason":"stop"}]}""")
                    .build(),
            )
            compose.onNode(hasContentDescription(label(R.string.elym_diag_symptom_hint)) and hasSetTextAction())
                .performScrollTo()
                .performTextClearance()
            compose.onNode(hasContentDescription(label(R.string.elym_diag_symptom_hint)) and hasSetTextAction())
                .performTextInput("智能诊断提示目前无法判断")
            smartAction.performScrollTo().performClick()
            val localSource = label(R.string.elym_diag_local_source)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(localSource, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasText(localSource, substring = true)).performScrollTo().assertIsDisplayed()
            val uncertainRequest = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertTrue(uncertainRequest.body?.utf8().orEmpty().contains("智能诊断提示目前无法判断"))
            assertEquals(2, server.requestCount)
            assertNull("Local fallback must not make a second request", server.takeRequest(100, TimeUnit.MILLISECONDS))
            assertEquals("Smart diagnosis must not append to or rewrite session history", sessionHistoryBefore, sessionHistorySnapshot(targetContext))
        } finally {
            instrumentation.removeMonitor(monitor)
            if (symptomEntered) {
                runCatching {
                    compose.onNode(hasContentDescription(label(R.string.elym_diag_symptom_hint)) and hasSetTextAction())
                        .performScrollTo()
                        .performTextClearance()
                }
            }
            runCatching { runBlocking { uiService.setModel(ModelRole.Text, previousTextModel) } }
            if (temporaryModelSaved) {
                runCatching { runBlocking { uiService.deleteModelService(temporaryServiceId) } }
            }
            runCatching {
                if (clipboardBefore == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(clipboardBefore)
            }
            destination.second.delete()
            deleteNewDiagnosticExports(exportDirectory, exportNamesBefore)
            server.close()
        }
    }

    private fun openDiagnosticsFromOfficialSettingsFaqEntry() {
        compose.waitUntil(10_000) {
            compose.onAllNodes(tabMatcher() and hasText(label(R.string.elym_settings)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(tabMatcher() and hasText(label(R.string.elym_settings))).performClick()
        waitForHeading(R.string.elym_settings)
        compose.onNode(hasText(label(R.string.elym_faq)) and hasClickAction() and !hasSetTextAction())
            .performScrollTo()
            .performClick()
        waitForHeading(R.string.elym_faq)
        openDiagnosticPageFromFaq()
    }

    private fun openDiagnosticPageFromFaq() {
        compose.onNode(hasText(label(R.string.elym_diag_title)) and hasClickAction())
            .performClick()
        waitForHeading(R.string.elym_diag_title)
    }

    private fun openExportManifest() {
        compose.onNode(hasText(label(R.string.elym_diag_export_bundle)) and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("diagnostics.md") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun captureVisibleManifest(): VisibleManifest {
        val fileNames = listOf("diagnostics.md", "runtime.log", "container.log")
            .filter { name ->
                compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
            }
            .toSet()
        assertTrue("ZIP manifest must include diagnostics.md", "diagnostics.md" in fileNames)
        assertTrue("ZIP manifest must include runtime.log", "runtime.log" in fileNames)
        val fileSizes = fileNames.associateWith { name ->
            val row = compose.onNode(hasText(name) and hasClickAction()).performScrollTo().assertIsDisplayed()
            val rowTexts = row.fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
            requireNotNull(rowTexts.firstOrNull { it != name }) {
                "Visible manifest row for $name did not expose its byte size"
            }
        }
        val visibleTexts = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
            .toSet()
        assertTrue(
            "Manifest must expose the total ZIP size in its sheet title",
            visibleTexts.any { it.startsWith("${label(R.string.elym_diag_export_bundle)}（") },
        )
        return VisibleManifest(fileSizes, visibleTexts)
    }

    private fun assertZipMatchesVisibleManifest(manifest: VisibleManifest, bytes: ByteArray) {
        assertTrue("Exported ZIP must not be empty", bytes.isNotEmpty())
        val entries = unzipEntries(bytes)
        assertEquals("ZIP rows must match the visible manifest names", manifest.fileSizes.keys, entries.keys)
        entries.forEach { (name, content) ->
            assertFalse(
                "Synthetic credential marker must not enter exported files",
                content.toString(Charsets.UTF_8).contains(SYNTHETIC_INVALID_MARKER),
            )
            assertEquals(
                "Manifest size for $name must match the uncompressed ZIP entry",
                formatTransferBytes(content.size.toLong()),
                manifest.fileSizes[name],
            )
        }
        val archiveSize = formatTransferBytes(bytes.size.toLong())
        assertTrue("Visible archive total must match the actual ZIP byte count", archiveSize in manifest.visibleTexts)
        assertTrue(
            "Sheet title must report the same archive total as the actual ZIP",
            label(R.string.elym_diag_export_sheet_title_with_size, archiveSize) in manifest.visibleTexts,
        )
    }

    private fun unzipEntries(bytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    assertFalse("ZIP entry names must be unique", containsKey(entry.name))
                    val content = zip.readBytes()
                    assertEquals("ZIP entry size must match the manifest payload", content.size.toLong(), entry.size)
                    put(entry.name, content)
                    zip.closeEntry()
                }
            }
        }

    private fun waitForToastAndDismiss(resourceId: Int) {
        val toast = label(resourceId)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(toast)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(toast).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(toast)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForHeading(resourceId: Int) {
        val title = label(resourceId)
        val heading = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        compose.waitUntil(10_000) { compose.onAllNodes(heading).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(heading).assertIsDisplayed()
    }

    private fun tabMatcher(): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun label(resourceId: Int, vararg arguments: Any): String =
        compose.activity.getString(resourceId, *arguments)

    private fun createTemporaryDestination(context: Context): Pair<Uri, File> {
        val directory = File(context.cacheDir, "diagnostics/exports")
        check(directory.isDirectory || directory.mkdirs()) { "Unable to create a diagnostics destination directory" }
        val destination = File(directory, ".a09-destination-${UUID.randomUUID()}.zip")
        check(destination.createNewFile()) { "Unable to create a temporary diagnostics destination" }
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", destination) to destination
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        }
    }

    private fun sessionHistorySnapshot(context: Context): Map<String, String> {
        val directory = File(context.filesDir, "session-history")
        if (!directory.isDirectory) return emptyMap()
        return directory.walkTopDown()
            .filter(File::isFile)
            .associate { file ->
                file.relativeTo(directory).invariantSeparatorsPath to sha256(file.readBytes())
            }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun deleteNewDiagnosticExports(directory: File, namesBefore: Set<String>) {
        directory.listFiles().orEmpty()
            .filter { file -> file.name !in namesBefore }
            .filter { file ->
                file.name.startsWith("diagnostic-") && file.name.endsWith(".zip") ||
                    DiagnosticExportShareLeaseFiles.archiveResourceIdFromMarker(file.name) != null ||
                    DiagnosticExportShareLeaseFiles.archiveResourceIdFromTemporary(file.name) != null
            }
            .forEach(File::delete)
    }

    @Suppress("DEPRECATION")
    private fun sendIntentFromChooser(chooser: Intent): Intent =
        requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)) {
            "Chooser did not contain the underlying share intent"
        }

    private data class VisibleManifest(
        val fileSizes: Map<String, String>,
        val visibleTexts: Set<String>,
    )

    private class DiagnosticExternalActionMonitor(uri: Uri) : Instrumentation.ActivityMonitor() {
        val issueIntents = CopyOnWriteArrayList<Intent>()
        val chooserIntents = CopyOnWriteArrayList<Intent>()
        val createDocumentIntents = CopyOnWriteArrayList<Intent>()
        val destinationUri: Uri = uri

        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? = when {
            intent.action == Intent.ACTION_CREATE_DOCUMENT -> {
                createDocumentIntents += Intent(intent)
                Instrumentation.ActivityResult(
                    Activity.RESULT_OK,
                    Intent().setData(destinationUri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
                )
            }
            intent.action == Intent.ACTION_CHOOSER -> {
                chooserIntents += Intent(intent)
                Instrumentation.ActivityResult(Activity.RESULT_CANCELED, Intent())
            }
            intent.action == Intent.ACTION_VIEW && intent.data?.host == "github.com" -> {
                issueIntents += Intent(intent)
                Instrumentation.ActivityResult(Activity.RESULT_CANCELED, Intent())
            }
            else -> null
        }

    }

    private companion object {
        const val SYNTHETIC_SYMPTOM = "Synthetic diagnostic route symptom 27"
        const val SYNTHETIC_INVALID_MARKER = "A09-SYNTHETIC-INVALID-LOCAL-ONLY-MARKER"
        const val SYNTHETIC_MODEL_ID = "synthetic-local-diagnostic-model"
    }
}
