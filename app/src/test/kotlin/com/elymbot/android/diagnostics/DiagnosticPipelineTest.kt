package com.elymbot.android.diagnostics

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticPipelineTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun redactsCredentialsAddressesNetworkIdentifiersAndPrivatePaths() {
        val redacted = DiagnosticTextRedactor.redact(
            listOf(
                "api_key=credential-marker-123",
                "Bearer bearer-marker-1234567890",
                "user=private-marker@example.test",
                "phone=13812345678 ip=203.0.113.17 location=31.230400,121.473700",
                "address: 123 Oak Street, apartment 4",
                "地址：北京市朝阳区望京路 88 号",
                "path C:\\Users\\PrivateName\\app\\logs",
                "private /data/user/0/com.example.app/files/secret.json",
                "install /data/app/~~private-install/com.example.private-abc/base.apk",
                "endpoint http://203.0.113.17:8080/v1/private/path",
            ).joinToString("\n"),
        )

        listOf(
            "credential-marker-123",
            "bearer-marker-1234567890",
            "private-marker@example.test",
            "13812345678",
            "203.0.113.17",
            "31.230400,121.473700",
            "123 Oak Street",
            "北京市朝阳区望京路",
            "C:\\Users\\PrivateName",
            "/data/user/0/com.example.app",
            "private-install",
            "com.example.private-abc",
            "203.0.113.17",
            "8080",
            "/v1/private/path",
        ).forEach { marker -> assertFalse("redaction missed $marker", redacted.contains(marker)) }
        assertTrue(redacted.contains("[REDACTED CREDENTIAL]"))
        assertTrue(redacted.contains("[REDACTED ADDRESS]"))
    }

    @Test
    fun redactsQuotedJsonBasicAndPrefixedCredentialsWebsocketUrlsAndPathVariants() {
        val redacted = DiagnosticTextRedactor.redact(
            listOf(
                "{\"token\":\"json-secret-marker\",\"password\":\"json-password-marker\"}",
                "Authorization: Basic YmFzaWMtY3JlZGVudGlhbC1tYXJrZXI=",
                "OpenAI sk-proj-prefixed-secret-marker-12345",
                "GitHub ghp_github-secret-marker-123456",
                "socket wss://private.example.test/path?token=url-secret-marker",
                "Windows C:/Users/PrivateName/diagnostics/report.zip",
                "Android /data/user_de/0/com.example.private/files/key.json",
            ).joinToString("\n"),
        )

        listOf(
            "json-secret-marker",
            "json-password-marker",
            "YmFzaWMtY3JlZGVudGlhbC1tYXJrZXI=",
            "sk-proj-prefixed-secret-marker-12345",
            "ghp_github-secret-marker-123456",
            "private.example.test",
            "url-secret-marker",
            "C:/Users/PrivateName",
            "/data/user_de/0/com.example.private",
        ).forEach { marker -> assertFalse("redaction missed $marker", redacted.contains(marker)) }
    }

    @Test
    fun redactorBoundsInputAndOutput() {
        assertEquals("abcde", DiagnosticTextRedactor.redact("abcdefghij", maxCharacters = 5))
        assertTrue(DiagnosticTextRedactor.redact("x".repeat(20_000)).length <= DiagnosticTextRedactor.DEFAULT_MAX_CHARACTERS)
    }

    @Test
    fun runtimeLogRotatesWithinTheConfiguredBoundAndIgnoresInvalidLines() {
        val root = temporaryFolder.newFolder("logs")
        var now = 1L
        val store = RuntimeDiagnosticLogStore(root, clock = { now++ }, maxFileBytes = 160)

        repeat(8) {
            store.record(DiagnosticSeverity.WARNING, DiagnosticComponent.CONTAINER, DiagnosticEventCode.GUEST_EXITED)
        }

        val current = File(root, "app-runtime.log")
        val previous = File(root, "app-runtime.log.1")
        assertTrue(current.length() <= 160)
        assertTrue(previous.length() <= 160)
        assertTrue(store.readRecent().isNotEmpty())
        assertTrue(store.readRecent().all { it.event == DiagnosticEventCode.GUEST_EXITED })

        current.appendText("untrusted-marker api_key=secret\n")
        assertFalse(store.readRecent().any { it.encode().contains("untrusted-marker") || it.encode().contains("secret") })
    }

    @Test
    fun runtimeLogCacheOwnerProtectsAnExportReadAndRemovesBothRotatedFiles() = runBlocking {
        val root = temporaryFolder.newFolder("runtime-log-cleanup")
        val store = RuntimeDiagnosticLogStore(root, maxFileBytes = 160)
        repeat(8) {
            store.record(DiagnosticSeverity.WARNING, DiagnosticComponent.APP, DiagnosticEventCode.APP_STARTED)
        }
        val coordinator = CacheCleanupCoordinator()
        coordinator.registerOwner(store)
        val readLease = coordinator.acquireLease(store.cleanupOwnerId, RuntimeDiagnosticLogStore.READ_RESOURCE_ID)

        val whileReading = coordinator.cleanAll().single().result

        assertEquals(0, whileReading?.removedItems)
        assertEquals(2, whileReading?.protectedItems)
        assertTrue(File(root, "app-runtime.log").isFile)
        assertTrue(File(root, "app-runtime.log.1").isFile)

        readLease.release()
        val afterRead = coordinator.cleanAll().single().result
        assertEquals(2, afterRead?.removedItems)
        assertTrue((afterRead?.reclaimedBytes ?: 0) > 0)
        assertFalse(File(root, "app-runtime.log").exists())
        assertFalse(File(root, "app-runtime.log.1").exists())
    }

    @Test
    fun reportAndZipContainOnlyTypedLocalFactsAndRedactedUserSymptom() {
        val root = temporaryFolder.newFolder("exports")
        val snapshot = sampleSnapshot()
        val events = listOf(
            RuntimeDiagnosticRecord(42, DiagnosticSeverity.ERROR, DiagnosticComponent.PLATFORM, DiagnosticEventCode.PLATFORM_START_FAILED),
        )
        val archive = DiagnosticExportWriter(root).write(
            snapshot = snapshot,
            recentEvents = events,
            symptom = "address: 123 Oak Street\napi_key=report-secret-marker\nerror after restart",
            containerLog = "api_key=container-secret-marker\naddress: 123 Oak Street",
        )

        assertTrue(archive.file.isFile)
        assertTrue(archive.manifest.archiveSizeBytes <= DiagnosticExportWriter.MAX_ARCHIVE_BYTES)
        assertEquals(
            setOf("diagnostics.md", "runtime.log", "container.log"),
            archive.manifest.files.map { it.name }.toSet(),
        )
        assertFalse(archive.markdown.contains("Oak Street"))
        assertFalse(archive.markdown.contains("report-secret-marker"))

        ZipFile(archive.file).use { zip ->
            val report = zip.getInputStream(zip.getEntry("diagnostics.md")).bufferedReader().use { it.readText() }
            val log = zip.getInputStream(zip.getEntry("runtime.log")).bufferedReader().use { it.readText() }
            val containerLog = zip.getInputStream(zip.getEntry("container.log")).bufferedReader().use { it.readText() }
            assertTrue(report.contains("等待回答 1"))
            assertFalse(report.contains("report-secret-marker"))
            assertFalse(log.contains("report-secret-marker"))
            assertFalse(log.contains("Oak Street"))
            assertFalse(containerLog.contains("container-secret-marker"))
            assertFalse(containerLog.contains("Oak Street"))
        }
    }

    @Test
    fun containerOutputIsRedactedBoundedAndProtectedWhileProducerIsActive() = runBlocking {
        val directory = temporaryFolder.newFolder("container-log-cache")
        val store = BoundedRedactedContainerLogStore(directory, maxFileBytes = 256)
        val producer = store.acquireProducer()

        repeat(20) { index ->
            store.appendLine("api_key=container-secret-marker-$index address: 123 Oak Street")
        }

        val files = directory.listFiles().orEmpty().filter(File::isFile)
        assertTrue(files.isNotEmpty())
        assertTrue(files.all { it.length() <= 256 })
        val log = store.readRecent()
        assertFalse(log.contains("container-secret-marker"))
        assertFalse(log.contains("Oak Street"))
        assertTrue(store.clean(emptySet()).protectedItems > 0)

        producer.close()
        val cleaned = store.clean(emptySet())
        assertTrue(cleaned.removedItems > 0)
        assertEquals("", store.readRecent())
    }

    @Test
    fun issueBodyIsCompactWhileCopyReportKeepsTheFullRedactedReport() {
        val snapshot = sampleSnapshot()
        val symptom = "address: 123 Oak Street\n" + "startup detail ".repeat(500)
        val events = listOf(
            RuntimeDiagnosticRecord(42, DiagnosticSeverity.ERROR, DiagnosticComponent.PLATFORM, DiagnosticEventCode.PLATFORM_START_FAILED),
        )

        val fullReport = DiagnosticReportBuilder.markdown(snapshot, events, symptom)
        val issueBody = DiagnosticReportBuilder.compactIssueBody(snapshot, symptom)

        assertTrue(fullReport.length > issueBody.length)
        assertTrue(issueBody.length <= DiagnosticReportBuilder.MAX_ISSUE_BODY_CHARACTERS)
        assertTrue(issueBody.contains("Sessions:"))
        assertFalse(issueBody.contains("Oak Street"))
        assertFalse(issueBody.contains("startup detail ".repeat(41)))
    }

    @Test
    fun issueLinkRequiresCanonicalGitHubRepositoryAndBoundsPrefill() {
        val longTitle = "title ".repeat(80)
        val longBody = "issue detail ".repeat(400)
        val result = DiagnosticIssueLink.build("https://github.com/owner/repository/issues/new", longTitle, longBody)
        val uri = URI(result)
        val query = uri.rawQuery.split('&').associate { part ->
            part.substringBefore('=') to URLDecoder.decode(part.substringAfter('='), StandardCharsets.UTF_8)
        }

        assertEquals("github.com", uri.host)
        assertTrue(query.getValue("title").length in 1..120)
        assertTrue(query.getValue("body").length <= DiagnosticReportBuilder.MAX_ISSUE_BODY_CHARACTERS)
        listOf(
            "http://github.com/owner/repository/issues/new",
            "https://user@github.com/owner/repository/issues/new",
            "https://github.com:443/owner/repository/issues/new",
            "https://github.com/owner/repository/issues/new?template=bug",
            "https://github.com/owner/repository/issues/new#top",
            "https://github.com//repository/issues/new",
            "https://github.com/owner//issues/new",
            "https://example.test/owner/repository/issues/new",
        ).forEach { invalid ->
            assertTrue("accepted noncanonical URL $invalid", runCatching { DiagnosticIssueLink.build(invalid, "title", "body") }.isFailure)
        }
    }

    @Test
    fun cleanupSkipsLeasedResourcesAndRemovesThemAfterRelease() = runBlocking {
        val owner = MutableCacheOwner("test_owner", setOf("active", "idle"))
        val coordinator = CacheCleanupCoordinator().apply { registerOwner(owner) }
        val lease = coordinator.acquireLease("test_owner", "active")

        val first = coordinator.cleanAll().single()
        assertFalse(first.failed)
        assertEquals(setOf("active"), owner.resources)
        assertEquals(1, first.result?.protectedItems)

        lease.release()
        coordinator.cleanAll()
        assertTrue(owner.resources.isEmpty())
    }

    @Test
    fun diagnosticExportCleanupRemovesAllInactiveOwnedFilesAndKeepsPinnedFiles() = runBlocking {
        val directory = temporaryFolder.newFolder("diagnostic-cache")
        val pinned = File(directory, "diagnostic-00000000-0000-0000-0000-000000000001.zip").apply {
            writeText("pinned")
        }
        val inactive = File(directory, "diagnostic-00000000-0000-0000-0000-000000000002.zip").apply {
            writeText("inactive")
        }
        val unrelated = File(directory, "other.zip").apply {
            writeText("unrelated")
        }
        val owner = DiagnosticExportCacheOwner(directory)

        val protected = owner.clean(setOf(pinned.name))
        assertEquals(1, protected.protectedItems)
        assertEquals(1, protected.removedItems)
        assertTrue(pinned.exists())
        assertFalse(inactive.exists())
        assertTrue(unrelated.exists())

        val cleaned = owner.clean(emptySet())
        assertEquals(1, cleaned.removedItems)
        assertFalse(pinned.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun cancellingDuringArchiveWriteDeletesPublishedArchiveWithoutFailureEvent() = runBlocking {
        val directory = temporaryFolder.newFolder("cancel-writing")
        val owner = DiagnosticExportCacheOwner(directory)
        val coordinator = CacheCleanupCoordinator().apply { registerOwner(owner) }
        val transaction = DiagnosticExportTransaction(coordinator)
        val archiveWriter = DiagnosticExportWriter(directory)
        val writeStarted = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        val events = mutableListOf<DiagnosticEventCode>()
        var completedArchive: DiagnosticExportArchive? = null
        val job = launch {
            transaction.create(
                write = {
                    archiveWriter.write(sampleSnapshot(), emptyList()).also { archive ->
                        completedArchive = archive
                        writeStarted.complete(Unit)
                        finishWrite.await()
                    }
                },
                publish = { archive, _ -> archive.file },
                record = events::add,
            )
        }

        writeStarted.await()
        val whileWriting = coordinator.cleanAll().single()
        assertEquals(1, whileWriting.result?.protectedItems)
        job.cancel()
        finishWrite.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(requireNotNull(completedArchive).file.exists())
        assertFalse(events.contains(DiagnosticEventCode.DIAGNOSTIC_EXPORT_FAILED))
        assertEquals(0, coordinator.cleanAll().single().result?.protectedItems)
    }

    @Test
    fun cancellingWhilePublishingDeletesCompletedArchiveAndReleasesItsLease() = runBlocking {
        val directory = temporaryFolder.newFolder("cancel-publishing")
        val owner = DiagnosticExportCacheOwner(directory)
        val coordinator = CacheCleanupCoordinator().apply { registerOwner(owner) }
        val transaction = DiagnosticExportTransaction(coordinator)
        val writing = CompletableDeferred<Unit>()
        val finishPublish = CompletableDeferred<Unit>()
        val events = mutableListOf<DiagnosticEventCode>()
        var completedArchive: DiagnosticExportArchive? = null
        val job = launch {
            transaction.create(
                write = { DiagnosticExportWriter(directory).write(sampleSnapshot(), emptyList()).also { completedArchive = it } },
                publish = { archive, _ ->
                    writing.complete(Unit)
                    finishPublish.await()
                    archive.file
                },
                record = events::add,
            )
        }

        writing.await()
        val whilePublishing = coordinator.cleanAll().single()
        assertEquals(1, whilePublishing.result?.protectedItems)
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(requireNotNull(completedArchive).file.exists())
        assertFalse(events.contains(DiagnosticEventCode.DIAGNOSTIC_EXPORT_FAILED))
        assertEquals(0, coordinator.cleanAll().single().result?.protectedItems)
    }

    @Test
    fun cleanupCancellationPropagatesAndStopsBeforeTheNextOwner() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var laterOwnerWasCalled = false
        val firstOwner = object : CacheCleanupOwner {
            override val cleanupOwnerId = "first_owner"

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
                return CacheCleanupResult()
            }
        }
        val laterOwner = object : CacheCleanupOwner {
            override val cleanupOwnerId = "later_owner"

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                laterOwnerWasCalled = true
                return CacheCleanupResult()
            }
        }
        val coordinator = CacheCleanupCoordinator().apply {
            registerOwner(firstOwner)
            registerOwner(laterOwner)
        }
        val job = launch { coordinator.cleanAll() }

        started.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(laterOwnerWasCalled)
    }

    @Test
    fun leaseReleaseCompletesEvenWhenCallerIsCancelledBehindCleanup() = runBlocking {
        val cleanupStarted = CompletableDeferred<Unit>()
        val finishCleanup = CompletableDeferred<Unit>()
        val owner = MutableCacheOwner("release_owner", setOf("active"))
        val blockingOwner = object : CacheCleanupOwner {
            override val cleanupOwnerId = "blocking_owner"

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                cleanupStarted.complete(Unit)
                finishCleanup.await()
                return CacheCleanupResult()
            }
        }
        val coordinator = CacheCleanupCoordinator().apply {
            registerOwner(owner)
            registerOwner(blockingOwner)
        }
        val lease = coordinator.acquireLease("release_owner", "active")
        val cleaning = launch { coordinator.cleanAll() }
        cleanupStarted.await()
        val releasing = launch { lease.release() }
        delay(25)
        releasing.cancel()
        finishCleanup.complete(Unit)
        cleaning.join()
        releasing.join()

        assertTrue(releasing.isCancelled)
        assertEquals(setOf("active"), owner.resources)
        coordinator.cleanAll()
        assertTrue(owner.resources.isEmpty())
    }

    @Test
    fun resourceLeaseCannotRaceAnOwnerCleanup() = runBlocking {
        val cleanupStarted = CompletableDeferred<Unit>()
        val finishCleanup = CompletableDeferred<Unit>()
        val owner = object : CacheCleanupOwner {
            override val cleanupOwnerId = "blocking_owner"

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                cleanupStarted.complete(Unit)
                finishCleanup.await()
                return CacheCleanupResult()
            }
        }
        val coordinator = CacheCleanupCoordinator().apply { registerOwner(owner) }
        val cleaning = async { coordinator.cleanAll() }
        cleanupStarted.await()
        val acquiring = async { coordinator.acquireLease("blocking_owner", "new_resource") }
        delay(25)
        assertFalse("lease acquisition must wait until cleanup completes", acquiring.isCompleted)

        finishCleanup.complete(Unit)
        cleaning.await()
        acquiring.await().release()
    }

    private fun sampleSnapshot() = DiagnosticSnapshot(
        generatedAtEpochMillis = 100,
        appVersionName = "0.2.0-alpha.2",
        appVersionCode = 3,
        androidApiLevel = 35,
        checks = listOf(DiagnosticCheckResult(DiagnosticCheckId.SESSION_RUNTIME, DiagnosticCheckState.OK)),
        sessions = SessionDiagnosticSummary(0, 1, 0, 1, 0, 2),
        platforms = PlatformDiagnosticSummary(0, 0, 1, 0, 0),
        cache = CacheDiagnosticSummary(0, 0, 0, null),
    )

    private class MutableCacheOwner(
        override val cleanupOwnerId: String,
        initialResources: Set<String>,
    ) : CacheCleanupOwner {
        val resources = initialResources.toMutableSet()

        override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
            val removable = resources - protectedResourceIds
            resources.removeAll(removable)
            return CacheCleanupResult(
                removedItems = removable.size,
                reclaimedBytes = removable.size.toLong(),
                protectedItems = resources.size,
            )
        }
    }
}
