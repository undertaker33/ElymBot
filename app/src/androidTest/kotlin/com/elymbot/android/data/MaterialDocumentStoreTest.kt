package com.elymbot.android.data

import android.Manifest
import android.content.Context
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual DocumentsProvider contract with isolated, disposable documents. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class MaterialDocumentStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun currentTreeIdentityAndAuthorizationAreRechecked() = runBlocking {
        fixture { provider, permissions, space, a, b ->
            val files = space.documents
            assertEquals(MaterialResult.NoDirectory, files.root())
            space.selectTree(a, FLAGS)
            val root = files.root().value()
            val ordinary = files.createFile(root.ref, "notes.txt", "text/plain", 20, { true }) {
                it.write("first".toByteArray())
            }.value()
            assertEquals(MaterialCategory.USER_FILE, ordinary.category)
            assertEquals("first", files.read(ordinary.ref, 20, { true }) { it.reader().readText() }.value())
            assertEquals(MaterialResult.Denied, files.modify(ordinary.ref, 20, { false }) { it.write(1) })
            assertEquals("first", provider.text(ordinary.ref.documentIds.last()))

            val conflict = files.createFile(root.ref, "notes.txt", "text/plain", 20, { true }) { it.write(2) }
            assertEquals(MaterialResult.Conflict, conflict)
            val changed = files.modify(ordinary.ref, 20, {
                provider.write(ordinary.ref.documentIds.last(), "other")
                true
            }) { it.write("second".toByteArray()) }
            assertEquals(MaterialResult.Conflict, changed)
            assertEquals("other", provider.text(ordinary.ref.documentIds.last()))

            assertEquals(MaterialResult.Conflict, files.inspect(ordinary.ref))
            val current = files.resolve(listOf("notes.txt")).value()
            val folder = files.createDirectory(root.ref, "folder", { true }).value()
            val moved = files.move(current.ref, files.inspect(folder.ref).value().ref, { true }).value()
            assertEquals(listOf("folder", "notes.txt"), moved.path)
            assertFalse(files.inspect(current.ref) is MaterialResult.Success)
            val renamed = files.rename(moved.ref, "renamed.txt", { true }).value()
            assertEquals("renamed.txt", renamed.name)
            assertEquals(MaterialResult.Success(Unit), files.delete(renamed.ref, { true }))
            assertEquals(MaterialResult.Success(Unit), files.delete(files.inspect(folder.ref).value().ref, { true }))

            val later = provider.add("a", "later.txt", "text/plain", "later")
            val listed = files.list(root.ref).value()
            assertTrue(listed.any { it.ref.documentIds.last() == later })
            val snapshot = files.resolve(listOf("later.txt")).value()
            provider.replace(later, "replacement")
            assertEquals(MaterialResult.Conflict, files.inspect(snapshot.ref))
            assertEquals(MaterialResult.Conflict, files.delete(snapshot.ref, { true }))
            assertEquals(MaterialResult.TooLarge, files.resolve(listOf("later.txt"), maxBytes = 3))
            assertEquals(MaterialResult.TooLarge, files.read(files.resolve(listOf("later.txt")).value().ref, 3, { true }) { it.read() })
            assertEquals(MaterialResult.Conflict, files.resolve(listOf("..", "later.txt")))
            try {
                files.createFile(root.ref, "cancelled.txt", "text/plain", 20, { true }) {
                    throw CancellationException("fixture")
                }
                throw AssertionError("Cancellation must propagate")
            } catch (_: CancellationException) { }
            assertFalse(files.list(root.ref).value().any { it.name == "cancelled.txt" })

            space.selectTree(b, FLAGS)
            assertEquals(MaterialResult.Conflict, files.inspect(snapshot.ref))
            permissions.revoke(b)
            assertEquals(MaterialResult.Unavailable, files.root())
            space.clearTree()
            assertEquals(MaterialResult.NoDirectory, files.root())
        }
    }

    @Test
    fun replacementPreservesOriginalOnFailureAndRecoversAfterLostResponses() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value()
            val original = files.createFile(root.ref, "original.txt", "text/plain", 30, { true }) {
                it.write("original".toByteArray())
            }.value()
            val originalId = original.ref.documentIds.last()
            provider.failWrite = true
            assertEquals(MaterialResult.Uncertain, files.modify(original.ref, 30, { true }) { it.write("new".toByteArray()) })
            provider.failWrite = false
            assertEquals("original", provider.text(originalId))

            provider.failAfterRenameAt = 1
            assertEquals(MaterialResult.Uncertain, files.modify(original.ref, 30, { true }) { it.write("new".toByteArray()) })
            assertEquals("original", provider.text(originalId))
            assertTrue(files.recoverPending().value().isEmpty())

            provider.failAfterRenameAt = 2
            val restored = files.resolve(listOf("original.txt")).value()
            assertEquals(MaterialResult.Uncertain, files.modify(restored.ref, 30, { true }) { it.write("new".toByteArray()) })
            assertTrue(files.recoverPending().value().isEmpty())
            val replacement = files.resolve(listOf("original.txt")).value()
            assertEquals("new", files.read(replacement.ref, 30, { true }) { it.reader().readText() }.value())

            val changed = files.modify(replacement.ref, 30, {
                withTimeout(5_000) {
                    files.createDirectory(root.ref, "nested-operation", { true }).value()
                }
                true
            }) { it.write("last".toByteArray()) }.value()
            assertEquals("last", provider.text(changed.ref.documentIds.last()))

            provider.failAfterCreate = true
            assertEquals(MaterialResult.Uncertain, files.createFile(root.ref, "lost.txt", "text/plain", 30, { true }) { it.write(1) })
            provider.failAfterCreate = false
            assertEquals("last", provider.text(changed.ref.documentIds.last()))
        }
    }

    @Test
    fun sharePreservesInspectionFailuresAndOnlyExposesOrdinaryFiles() = runBlocking {
        fixture { provider, _, space, a, _ ->
            val files = space.documents
            val absent = MaterialRef("absent", listOf("a"))
            assertEquals(MaterialResult.NoDirectory, files.share(absent, 10) { true })
            space.selectTree(a, FLAGS)
            val root = files.root().value()
            val source = files.createFile(root.ref, "share.txt", "text/plain", 20, { true }) {
                it.write("payload".toByteArray())
            }.value()
            assertEquals(MaterialResult.TooLarge, files.share(source.ref, 3) { true })
            assertEquals(MaterialResult.Denied, files.share(source.ref, 20) { false })
            val folder = files.createDirectory(root.ref, "folder", { true }).value()
            assertEquals(MaterialResult.Conflict, files.share(files.inspect(folder.ref).value().ref, 20) { true })
            val managed = files.managedDirectory(a, MaterialCategory.CHAT, "session")
            val managedId = provider.add(managed.last(), "record.jsonl", "application/json", "{}")
            val managedRef = MaterialRef(root.ref.rootKey, managed + managedId)
            assertEquals(MaterialResult.Denied, files.share(managedRef, 20) { true })

            val share = files.share(source.ref, 20) { true }.value()
            try {
                assertEquals("content", share.uri.scheme)
                assertEquals("text/plain", share.mimeType)
                assertEquals("payload", context.contentResolver.openInputStream(share.uri)!!.bufferedReader().use { it.readText() })
                assertEquals("payload", provider.text(source.ref.documentIds.last()))
            } finally {
                val parts = share.uri.pathSegments
                assertEquals("materials", parts.first())
                val id = UUID.fromString(parts[1]).toString()
                val directory = File(context.cacheDir, "material-shares/" + id)
                File(directory, share.displayName).delete()
                directory.delete()
            }
            provider.replace(source.ref.documentIds.last(), "changed")
            assertEquals(MaterialResult.Conflict, files.share(source.ref, 20) { true })
            space.clearTree()
            assertEquals(MaterialResult.NoDirectory, files.share(source.ref, 20) { true })
        }
    }

    @Test
    fun executionGuardRechecksWithoutRepeatingApprovalOrMutating() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value().ref
            val original = files.createFile(root, "original.txt", "text/plain", 20, { true }) {
                it.write("original".toByteArray())
            }.value()
            val folder = files.createDirectory(root, "folder", { true }).value()
            val target = files.inspect(folder.ref).value().ref
            var approvals = 0
            var checks = 0
            val approve: suspend (MaterialAction) -> Boolean = { approvals++; true }
            withContext(MaterialExecutionGuard { checks++; false }) {
                assertEquals(MaterialResult.Denied, files.createDirectory(root, "blocked", approve))
                assertEquals(MaterialResult.Denied, files.createFile(root, "blocked.txt", "text/plain", 20, approve) { it.write(1) })
                assertEquals(MaterialResult.Denied, files.modify(original.ref, 20, approve) { it.write(2) })
                assertEquals(MaterialResult.Denied, files.rename(original.ref, "renamed.txt", approve))
                assertEquals(MaterialResult.Denied, files.move(original.ref, target, approve))
                assertEquals(MaterialResult.Denied, files.delete(original.ref, approve))
                assertEquals(MaterialResult.Denied, files.read(original.ref, 20, approve) { it.read() })
            }
            assertEquals(7, approvals)
            assertTrue(checks >= 7)
            assertEquals("original", provider.text(original.ref.documentIds.last()))
            assertFalse(files.list(root).value().any { it.name.startsWith("blocked") })
            val oldTime = requireNotNull(files.inspect(original.ref).value().modifiedEpochMillis)
            var observedTime: Long? = null
            withContext(MaterialExecutionGuard { action -> observedTime = action.source.modifiedEpochMillis; true }) {
                files.read(original.ref, 20, {
                    provider.touch(original.ref.documentIds.last(), oldTime + 10_000)
                    true
                }) { it.read() }.value()
            }
            assertEquals(oldTime + 10_000, observedTime)
        }
    }

    @Test
    fun revocationDuringCreationOrBackupRestoresOnlyVerifiedOriginals() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value().ref
            val original = files.createFile(root, "original.txt", "text/plain", 30, { true }) {
                it.write("original".toByteArray())
            }.value()
            var allowed = true
            provider.onCreated = { allowed = false }
            val denied = withContext(MaterialExecutionGuard { allowed }) {
                files.createFile(root, "new.txt", "text/plain", 30, { true }) { it.write("new".toByteArray()) }
            }
            provider.onCreated = null
            assertEquals(MaterialResult.Denied, denied)
            assertFalse(files.list(root).value().any { it.name == "new.txt" })

            var checks = 0
            val restored = withContext(MaterialExecutionGuard { ++checks < 5 }) {
                files.modify(original.ref, 30, { true }) { it.write("new".toByteArray()) }
            }
            assertEquals(MaterialResult.Denied, restored)
            assertEquals("original", provider.text(original.ref.documentIds.last()))
            assertTrue(files.recoverPending().value().isEmpty())
            assertFalse(files.list(root).value().any { it.name.endsWith(".tmp") || it.name.endsWith(".bak") })

            allowed = true
            provider.onCreated = { allowed = false }
            provider.failDelete = true
            val uncertain = withContext(MaterialExecutionGuard { allowed }) {
                files.createFile(root, "uncertain.txt", "text/plain", 30, { true }) { it.write(1) }
            }
            provider.failDelete = false
            provider.onCreated = null
            assertEquals(MaterialResult.Uncertain, uncertain)
            assertEquals("original", provider.text(original.ref.documentIds.last()))
        }
    }

    @Test
    fun archivePagesLargeHistoryAndFindsExactVisibleAnchors() = runBlocking {
        fixture { _, _, space, _, _ ->
            val dbName = "material-pages-" + UUID.randomUUID() + ".db"
            val db = ElymBotDatabase.open(context, dbName)
            val base = File(space.privateRoot, "pages").apply { mkdirs() }
            val history = JsonlSessionHistoryStore(File(base, "history"))
            val assets = PrivateAssetStore(context, space.resolver, File(base, "assets"), space)
            val results = ToolResultFileStore(File(base, "results"), { db.conversationDao().get(it) != null },
                trustedDataDirectory = context.applicationContext.applicationInfo.dataDir?.let(::File))
            try {
                seed(db)
                val archive = SessionMaterialArchive(context, history, assets, results, db)
                val body = "x".repeat(500_000)
                for (i in 1..10) history.appendMessage(message("m$i", i.toLong(), body + i))
                history.appendMessage(message("hidden", 11, "hidden").copy(historyVisible = false))
                assertEquals(10, archive.counts("session").value()[MaterialCategory.CHAT])
                val tail = archive.page("session", MaterialCategory.CHAT, limit = 4, maxBytes = 2_400_000).value()
                assertEquals(listOf("m9", "m10"), tail.lines.map { it.item.key.messageId })
                assertTrue(tail.hasBefore)
                assertFalse(tail.hasAfter)
                assertTrue(tail.lines.first().jsonl.contains(body))
                val prior = archive.page("session", MaterialCategory.CHAT, cursor = tail.before, limit = 4, maxBytes = 2_400_000).value()
                assertEquals(listOf("m7", "m8"), prior.lines.map { it.item.key.messageId })
                assertTrue(prior.hasAfter)
                val around = archive.page("session", MaterialCategory.CHAT, anchorMessageId = "m3", limit = 3, maxBytes = 3_600_000).value()
                assertEquals(listOf("m2", "m3", "m4"), around.lines.map { it.item.key.messageId })
                assertTrue(around.anchorFound)
                assertFalse(archive.page("session", MaterialCategory.CHAT, anchorMessageId = "hidden").value().anchorFound)
                assertEquals(MaterialResult.TooLarge, archive.page("session", MaterialCategory.CHAT, anchorMessageId = "m3", maxBytes = 20))
                assertEquals(listOf("m2", "m3", "m4"), history.transcriptAround("session", "m3", 1, 1)!!.messages.map { it.id })
                assertEquals(listOf("m4", "m5"), history.transcriptPageAfter("session", "m3", 2).messages.map { it.id })
                assertNull(history.transcriptAround("session", "hidden", 1, 1))
                assertFalse(history.transcriptPageAfter("session", "missing", 2).anchorFound)
                history.appendMessage(message("compact", 12, "small").copy(normalizedMessageJson = " ".repeat(20_000) + "{}"))
                assertTrue(archive.page("session", MaterialCategory.CHAT, anchorMessageId = "compact", limit = 1, maxBytes = 512)
                    .value().lines.single().jsonl.contains("small"))
                history.truncateAfter("session", 1)
                assertEquals(MaterialResult.Conflict, archive.page("session", MaterialCategory.CHAT, cursor = tail.before))
                assertFalse(archive.page("session", MaterialCategory.CHAT, anchorMessageId = "m3").value().anchorFound)
            } finally {
                db.close()
                context.deleteDatabase(dbName)
                base.deleteRecursively()
                val suffix = sha(File(space.privateRoot, "pages/assets").absolutePath).take(24)
                context.getSharedPreferences("asset-names-" + suffix, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    @Test
    fun cancellationAfterProviderCreationRemovesOnlyTheVerifiedNewDocument() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value()
            coroutineScope {
                lateinit var job: Job
                job = launch(start = CoroutineStart.LAZY) {
                    files.createFile(root.ref, "cancelled.txt", "text/plain", 30, { true }) { it.write("data".toByteArray()) }
                }
                provider.onCreated = { job.cancel() }
                job.start()
                job.join()
                provider.onCreated = null
            }
            assertFalse(files.list(root.ref).value().any { it.name == "cancelled.txt" })
        }
    }

    @Test
    fun managedFoldersAreNotAdoptedOrWritableThroughAliases() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val userFolder = provider.add("a", "聊天记录", Document.MIME_TYPE_DIR, "")
            val ids = files.managedDirectory(a, MaterialCategory.CHAT, "session")
            assertFalse(ids[1] == userFolder)
            val managedFile = provider.add(ids.last(), "record.jsonl", "application/json", "{}\n")
            assertTrue(files.registerManagedFile(a, ids, managedFile, MaterialCategory.CHAT, "session"))
            provider.alias("a", managedFile)
            val alias = files.list(files.root().value().ref).value().single { it.ref.documentIds.last() == managedFile }
            assertEquals(MaterialCategory.CHAT, alias.category)
            assertEquals("session", alias.sessionId)
            val inspected = files.inspect(alias.ref).value()
            assertEquals(MaterialResult.Denied, files.delete(inspected.ref, { true }))
            assertEquals(MaterialResult.Denied, files.read(inspected.ref, 20, { true }) { it.read() })
            assertTrue(provider.contains(managedFile))
            val managedParent = files.inspect(MaterialRef(files.root().value().ref.rootKey, ids)).value()
            assertEquals(MaterialCategory.CHAT, managedParent.category)
            assertEquals("session", managedParent.sessionId)
            assertEquals(MaterialResult.Denied, files.createDirectory(managedParent.ref, "bad", { true }))
            val ordinaryFolder = files.createDirectory(files.root().value().ref, "ordinary", { true }).value()
            val renamed = files.rename(files.inspect(ordinaryFolder.ref).value().ref, "renamed", {
                provider.relocate(ids[1], ordinaryFolder.ref.documentIds.last())
                true
            })
            assertEquals(MaterialResult.Denied, renamed)
            provider.relocate(ids[1], "a")
            val ordinaryFile = files.createFile(files.root().value().ref, "ordinary.txt", "text/plain", 20, { true }) {
                it.write("text".toByteArray())
            }.value()
            val read = files.read(ordinaryFile.ref, 20, {
                provider.alias(ids.last(), ordinaryFile.ref.documentIds.last())
                true
            }) { it.read() }
            assertEquals(MaterialResult.Denied, read)
            assertEquals(MaterialResult.Denied, files.modify(ordinaryFile.ref, 20, { true }) { it.write(0) })
        }
    }

    @Test
    fun listingRefreshesManagedIdentitiesBetweenQueries() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value().ref
            val id = provider.add("a", "ordinary.jsonl", "application/json", "{}\n")
            val before = files.list(root).value().single { it.ref.documentIds.last() == id }
            assertEquals(MaterialCategory.USER_FILE, before.category)

            val parents = files.managedDirectory(a, MaterialCategory.CHAT, "session")
            provider.alias(parents.last(), id)
            assertTrue(files.registerManagedFile(a, parents, id, MaterialCategory.CHAT, "session"))
            val after = files.list(root).value().single { it.ref.documentIds.last() == id }
            assertEquals(MaterialCategory.CHAT, after.category)
            assertEquals("session", after.sessionId)
            assertEquals(MaterialResult.Denied, files.delete(files.inspect(after.ref).value().ref, { true }))
            assertTrue(provider.contains(id))
        }
    }

    @Test
    fun videoOpensOneReadOnlyDocumentAndRechecksItsIdentity() = runBlocking {
        fixture { provider, permissions, space, a, b ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val root = files.root().value().ref
            val largeId = provider.add("a", "large.mp4", "video/mp4", "video")
            provider.setLength(largeId, MATERIAL_FINGERPRINT_LIMIT + 1)
            val large = files.list(root).value().single { it.ref.documentIds.last() == largeId }
            assertEquals(MaterialResult.Denied, files.openVideo(large) { false })
            val share = files.openVideo(large) { true }.value()
            assertEquals(context.packageName + ".materials", share.uri.authority)
            assertEquals("video/mp4", share.mimeType)
            assertEquals(2, share.uri.pathSegments.size)
            MaterialVideoUris.open(share.uri).use { assertEquals(MATERIAL_FINGERPRINT_LIMIT + 1, it.statSize) }
            assertTrue(runCatching { MaterialShareFileProvider().openFile(share.uri, "w") }.exceptionOrNull() is FileNotFoundException)

            val smallId = provider.add("a", "small.mp4", "video/mp4", "abcd")
            val small = files.list(root).value().single { it.ref.documentIds.last() == smallId }
            val smallShare = files.openVideo(small) { true }.value()
            provider.rewriteKeepingTime(smallId, "wxyz")
            assertTrue(runCatching { MaterialVideoUris.open(smallShare.uri).close() }.exceptionOrNull() is FileNotFoundException)

            val parents = files.managedDirectory(a, MaterialCategory.CHAT, "session")
            provider.alias(parents.last(), largeId)
            assertTrue(files.registerManagedFile(a, parents, largeId, MaterialCategory.CHAT, "session"))
            assertTrue(runCatching { MaterialVideoUris.open(share.uri).close() }.exceptionOrNull() is FileNotFoundException)
            val managed = files.list(root).value().single { it.ref.documentIds.last() == largeId }
            assertEquals(MaterialResult.Denied, files.openVideo(managed) { true })

            val fresh = files.list(root).value().single { it.ref.documentIds.last() == smallId }
            val freshShare = files.openVideo(fresh) { true }.value()
            space.selectTree(b, FLAGS)
            space.selectTree(a, FLAGS)
            assertTrue(runCatching { MaterialVideoUris.open(freshShare.uri).close() }.exceptionOrNull() is FileNotFoundException)
            val beforeRevocation = files.openVideo(files.list(root).value().single { it.ref.documentIds.last() == smallId }) { true }.value()
            permissions.revoke(a)
            assertTrue(runCatching { MaterialVideoUris.open(beforeRevocation.uri).close() }.exceptionOrNull() is FileNotFoundException)
        }
    }

    @Test
    fun videoRejectsMiddleRewriteWithUnchangedProviderMetadataAndSamples() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val id = provider.add("a", "middle.mp4", "video/mp4", "video")
            provider.setLength(id, 4L * 1024 * 1024)
            val root = files.root().value().ref
            val selected = files.list(root).value().single { it.ref.documentIds.last() == id }
            val sample = provider.openDocument(id, "r", null).use(::materialVideoFingerprint)
            val share = files.openVideo(selected) { true }.value()

            // Allow second resolution filesystems and Android 26 to observe a new ctime.
            delay(1100)
            provider.rewriteMiddleKeepingTime(id)
            val changed = files.list(root).value().single { it.ref.documentIds.last() == id }
            assertEquals(selected.ref.documentIds, changed.ref.documentIds)
            assertEquals(selected.size, changed.size)
            assertEquals(selected.modifiedEpochMillis, changed.modifiedEpochMillis)
            assertEquals(sample, provider.openDocument(id, "r", null).use(::materialVideoFingerprint))
            assertTrue(runCatching { MaterialVideoUris.open(share.uri).close() }.exceptionOrNull() is FileNotFoundException)
        }
    }

    @Test
    fun largeDocumentMoveUsesTheExplicitFingerprintBudget() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val files = space.documents
            val id = provider.add("a", "large.bin", "application/octet-stream", "")
            provider.setLength(id, 65L * 1024 * 1024)
            val root = files.root().value()
            val folder = files.createDirectory(root.ref, "target", { true }).value()
            assertEquals(MaterialResult.TooLarge, files.resolve(listOf("large.bin")))
            val source = files.resolve(listOf("large.bin"), 70L * 1024 * 1024).value()
            val moved = files.move(source.ref, files.inspect(folder.ref).value().ref, { true }).value()
            assertEquals(65L * 1024 * 1024, moved.size)
        }
    }

    @Test
    fun archiveRecoversAfterRevocationRollbackAndExternalSameSizeEdit() = runBlocking {
        fixture { provider, grants, space, a, _ ->
            val dbName = "material-archive-" + UUID.randomUUID() + ".db"
            val db = ElymBotDatabase.open(context, dbName)
            val base = File(space.privateRoot, "archive").apply { mkdirs() }
            val history = JsonlSessionHistoryStore(File(base, "history"))
            val assets = PrivateAssetStore(context, space.resolver, File(base, "assets"), space)
            val results = ToolResultFileStore(File(base, "results"), { db.conversationDao().get(it) != null },
                trustedDataDirectory = context.applicationContext.applicationInfo.dataDir?.let(::File))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                seed(db)
                val archive = SessionMaterialArchive(context, history, assets, results, db)
                space.selectTree(a, FLAGS)
                archive.start(scope)
                history.appendMessage(message("m1", 1, "original"))
                waitUntil { provider.files("对话记录-").values.any { it.contains("\"m1\"") } }

                grants.revoke(a)
                space.refresh()
                archive.onAccessChanged()
                history.appendMessage(message("m2", 2, "second"))
                delay(300)
                grants.take(a, FLAGS)
                space.refresh()
                archive.onAccessChanged()
                waitUntil { provider.files("对话记录-").values.any { it.contains("\"m1\"") && it.contains("\"m2\"") } }

                val current = provider.files("对话记录-").entries.first { it.value.contains("\"m2\"") }
                provider.rewriteKeepingTime(current.key, current.value.replace("original", "tampered"))
                history.appendMessage(message("m3", 3, "third"))
                waitUntil { provider.files("对话记录-").values.any { it.contains("original") && it.contains("\"m3\"") } }
                assertTrue(provider.text(current.key).contains("tampered"))
                assertFalse(provider.text(current.key).contains("\"m3\""))

                history.truncateAfter("session", 1)
                waitUntil {
                    provider.files("对话记录-").values.any {
                        it.contains("original") && it.contains("\"m1\"") && !it.contains("\"m2\"") && !it.contains("\"m3\"")
                    }
                }
                val snapshotStarted = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                coroutineScope {
                    val snapshot = async(Dispatchers.IO) {
                        history.archiveSnapshot("session", MaterialCategory.CHAT) {
                            snapshotStarted.complete(Unit)
                            release.await()
                        }
                    }
                    snapshotStarted.await()
                    try {
                        withTimeout(5_000) { history.appendMessage(message("m4", 4, "after rollback")) }
                    } finally { release.complete(Unit) }
                    assertTrue(snapshot.await() > 0)
                }
                val result = results.persist("session", 4, "x".repeat(20_000))
                history.appendToolTrace(SessionToolTraceStep("session", 4, "trace", "execution", "attempt", 1, 1,
                    "fixture", "completed", 4, artifactRefId = result.ref))
                assertEquals(MaterialResult.TooLarge, archive.readSession("session", MaterialCategory.TOOL_RESULT, 20, { true }) { it.read() })
            } finally {
                scope.coroutineContext[Job]?.cancelAndJoin()
                db.close()
                context.deleteDatabase(dbName)
                base.deleteRecursively()
            }
        }
    }

    @Test
    fun retiredCopiesSurviveDeleteFailuresAndReauthorization() = runBlocking {
        fixture { provider, grants, space, a, _ ->
            space.selectTree(a, FLAGS)
            val stage = File(space.privateRoot, "copy.jsonl").apply { writeText("first\n") }
            fun newCopies() = ManagedMaterialCopies(context, space.resolver, space, space.privateRoot)
            try {
                val initial = newCopies()
                assertTrue(initial.replace(a, MaterialCategory.CHAT, "deleted", 1, stage))
                val deletedId = provider.files("对话记录-").keys.single()
                provider.deleteFault = 1 // DocumentsContract returns false.
                assertFalse(initial.remove(a, MaterialCategory.CHAT, "deleted"))
                assertTrue(provider.contains(deletedId))
                grants.revoke(a)
                space.refresh()
                assertTrue(newCopies().retryCleanup(a).isNotEmpty())
                assertTrue(provider.contains(deletedId))
                grants.take(a, FLAGS)
                space.refresh()
                assertTrue(newCopies().retryCleanup(a).isEmpty())
                assertFalse(provider.contains(deletedId))

                val rollback = newCopies()
                assertTrue(rollback.replace(a, MaterialCategory.CHAT, "rollback", 2, stage))
                val oldId = provider.files("对话记录-").keys.single()
                stage.writeText("restored\n")
                provider.deleteFault = 2 // The provider throws a security exception.
                assertFalse(rollback.replace(a, MaterialCategory.CHAT, "rollback", 3, stage))
                assertTrue(provider.contains(oldId))
                assertTrue(provider.files("对话记录-").values.any { it == "restored\n" })
                assertTrue(newCopies().retryCleanup(a).isEmpty())
                assertFalse(provider.contains(oldId))
            } finally { stage.delete() }
        }
    }

    @Test
    fun cleanupPreservesExternallyChangedReplacedAndAttachmentDocuments() = runBlocking {
        fixture { provider, _, space, a, _ ->
            space.selectTree(a, FLAGS)
            val stage = File(space.privateRoot, "copy.jsonl").apply { writeText("original\n") }
            fun newCopies() = ManagedMaterialCopies(context, space.resolver, space, space.privateRoot)
            try {
                val copies = newCopies()
                assertTrue(copies.replace(a, MaterialCategory.SUMMARY, "edited", 1, stage))
                val edited = provider.files("摘要-").keys.single()
                provider.deleteFault = 1
                assertFalse(copies.remove(a, MaterialCategory.SUMMARY, "edited"))
                provider.rewriteKeepingTime(edited, "modified\n")
                assertTrue(newCopies().retryCleanup(a).isEmpty())
                assertEquals("modified\n", provider.text(edited))

                assertTrue(copies.replace(a, MaterialCategory.CHECKPOINT, "replaced", 2, stage))
                val old = provider.files("检查点-").keys.single()
                val oldName = provider.name(old)
                val parent = provider.parent(old)
                provider.deleteFault = 2
                assertFalse(copies.remove(a, MaterialCategory.CHECKPOINT, "replaced"))
                provider.removeExternally(old)
                val replacement = provider.add(parent, oldName, "application/json", "original\n")
                assertTrue(newCopies().retryCleanup(a).isEmpty())
                assertEquals("original\n", provider.text(replacement))

                assertTrue(copies.replaceAttachment(a, "attached", "key", "photo.txt", "text/plain", stage))
                val originalIds = provider.fileIds()
                assertTrue(copies.remove(a, MaterialCategory.ATTACHMENT, "attached"))
                assertEquals(originalIds, provider.fileIds())
            } finally { stage.delete() }
        }
    }

    @Test
    fun archiveRetriesFailedCleanupAfterRollbackAndSessionDeletion() = runBlocking {
        fixture { provider, _, space, a, _ ->
            val dbName = "material-cleanup-" + UUID.randomUUID() + ".db"
            val db = ElymBotDatabase.open(context, dbName)
            val base = File(space.privateRoot, "cleanup").apply { mkdirs() }
            val history = JsonlSessionHistoryStore(File(base, "history"))
            val assets = PrivateAssetStore(context, space.resolver, File(base, "assets"), space)
            val results = ToolResultFileStore(File(base, "results"), { db.conversationDao().get(it) != null },
                trustedDataDirectory = context.applicationContext.applicationInfo.dataDir?.let(::File))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                seed(db)
                val archive = SessionMaterialArchive(context, history, assets, results, db)
                space.selectTree(a, FLAGS)
                archive.start(scope)
                history.appendMessage(message("m1", 1, "first"))
                history.appendMessage(message("m2", 2, "second"))
                waitUntil { provider.files("对话记录-").values.any { it.contains("\"m2\"") } }
                val old = provider.files("对话记录-").entries.first { it.value.contains("\"m2\"") }.key
                provider.deleteFault = 1
                history.truncateAfter("session", 1)
                waitUntil { provider.failedDeletes > 0 }
                waitUntil {
                    !provider.contains(old) && provider.files("对话记录-").values.any {
                        it.contains("\"m1\"") && !it.contains("\"m2\"")
                    }
                }
                val current = provider.files("对话记录-").keys.single()
                provider.deleteFault = 2
                db.conversationDao().delete(listOf("session"))
                history.deleteSession("session")
                waitUntil { provider.failedDeletes >= 2 }
                waitUntil { !provider.contains(current) }
            } finally {
                scope.coroutineContext[Job]?.cancelAndJoin()
                db.close()
                context.deleteDatabase(dbName)
                base.deleteRecursively()
                val suffix = sha(File(space.privateRoot, "cleanup/assets").absolutePath).take(24)
                context.getSharedPreferences("asset-names-" + suffix, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    @Test
    fun privateAttachmentMovePreservesAllMessageAssociationsAndExternalOriginal() = runBlocking {
        fixture { provider, _, space, a, _ ->
            val dbName = "material-attachment-" + UUID.randomUUID() + ".db"
            val db = ElymBotDatabase.open(context, dbName)
            val base = File(space.privateRoot, "attachment").apply { mkdirs() }
            val history = JsonlSessionHistoryStore(File(base, "history"))
            val assets = PrivateAssetStore(context, space.resolver, File(base, "assets"), space)
            val results = ToolResultFileStore(File(base, "results"), { db.conversationDao().get(it) != null },
                trustedDataDirectory = context.applicationContext.applicationInfo.dataDir?.let(::File))
            try {
                seed(db)
                val archive = SessionMaterialArchive(context, history, assets, results, db)
                val imported = assets.importPlatformMedia("session", "document.txt", 20, "text/plain") { out ->
                    out.write("payload".toByteArray())
                    com.elymbot.core.contract.PlatformMediaReadResult.Copied("text/plain", 7)
                } as PlatformAssetImportResult.Stored
                val attachment = SessionHistoryAttachment("attachment", imported.asset.relativePath, "text/plain", 7)
                history.appendMessage(message("m1", 1, "first").copy(attachments = listOf(attachment)))
                history.appendMessage(message("m2", 2, "second").copy(attachments = listOf(attachment)))
                imported.asset.referenceLease?.close()
                space.selectTree(a, FLAGS)
                val files = space.documents
                val folder = files.createDirectory(files.root().value().ref, "destination", { true }).value()
                val key1 = MaterialArchiveKey("session", MaterialCategory.ATTACHMENT, "attachment", "m1")
                val key2 = key1.copy(messageId = "m2")
                val moved = archive.moveAttachment(key1, files.inspect(folder.ref).value().ref) { _, _ -> true }.value()
                assertEquals(MaterialResult.Denied, files.rename(files.inspect(folder.ref).value().ref, "renamed", { true }))
                assertEquals("payload", archive.read(key1, 20, { true }) { it.reader().readText() }.value())
                assertEquals("payload", archive.read(key2, 20, { true }) { it.reader().readText() }.value())
                val originalId = moved.ref.documentIds.last()
                provider.relocate(originalId, "b")
                assertEquals(MaterialAvailability.UNAVAILABLE, archive.inspect(key1).value().availability)
                assertEquals(MaterialAvailability.UNAVAILABLE, archive.inspect(key2).value().availability)
                assertTrue(provider.contains(originalId))
                db.conversationDao().delete(listOf("session"))
                val paths = history.deleteSession("session")
                assets.removeUnreferenced(emptySet(), paths)
                assertTrue(provider.contains(originalId))
            } finally {
                db.close()
                context.deleteDatabase(dbName)
                base.deleteRecursively()
            }
        }
    }

    private suspend fun seed(db: ElymBotDatabase) {
        val persona = PersonaEntity("persona", "fixture", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0)
        db.personaDao().insert(persona)
        db.conversationDao().insert(ConversationEntity("session", "DEDICATED", persona.id, "fixture", null,
            "checkpoint", 1, false, 1, 1))
    }

    private fun message(id: String, turn: Long, text: String) =
        SessionHistoryMessage(id, "session", turn, 0, "USER", "HISTORY", text, turn)

    private suspend fun waitUntil(predicate: () -> Boolean) = withTimeout(20_000) {
        while (!predicate()) delay(50)
    }

    private suspend fun fixture(
        run: suspend (FixtureProvider, Grants, MediaSpaceStore, Uri, Uri) -> Unit,
    ) {
        val token = UUID.randomUUID().toString()
        val dir = File(context.cacheDir, "material-test-" + token).apply { mkdirs() }
        val authority = "fixture.material." + token
        val provider = FixtureProvider(dir, authority)
        provider.attachInfo(context, ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
        val grants = Grants()
        val space = MediaSpaceStore(context, ContentResolver.wrap(provider), dir, grants)
        try {
            run(provider, grants, space, DocumentsContract.buildTreeDocumentUri(authority, "a"),
                DocumentsContract.buildTreeDocumentUri(authority, "b"))
        } finally {
            space.clearTree()
            context.getSharedPreferences("material-folders-" + sha(dir.absolutePath).take(24), Context.MODE_PRIVATE)
                .edit().clear().commit()
            context.getSharedPreferences("media-space-" + sha(dir.absolutePath).take(24), Context.MODE_PRIVATE)
                .edit().clear().commit()
            context.getSharedPreferences("material-copies-" + sha(dir.absolutePath).take(24), Context.MODE_PRIVATE)
                .edit().clear().commit()
            for (root in listOf(File(dir, "archive/assets"), File(dir, "attachment/assets"))) {
                context.getSharedPreferences("asset-names-" + sha(root.absolutePath).take(24), Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
            dir.deleteRecursively()
        }
    }

    private fun <T> MaterialResult<T>.value(): T =
        (this as? MaterialResult.Success<T>)?.value ?: throw AssertionError("Expected success, got " + this)

    private class Grants : MediaSpacePermissions {
        private val values = mutableMapOf<Uri, Int>()
        private val stamps = mutableMapOf<Uri, Long>()
        override fun flags(tree: Uri): Int = values[tree] ?: 0
        override fun stamp(tree: Uri): Long? = stamps[tree]
        override fun take(tree: Uri, flags: Int) {
            values[tree] = flags(tree) or flags
            stamps[tree] = (stamps[tree] ?: 0) + 1
        }
        override fun release(tree: Uri, flags: Int) {
            values[tree] = flags(tree) and flags.inv()
            stamps[tree] = (stamps[tree] ?: 0) + 1
        }
        fun revoke(tree: Uri) { values[tree] = 0; stamps.remove(tree) }
    }

    private class FixtureProvider(private val dir: File, private val authority: String) : DocumentsProvider() {
        private data class Doc(var parent: String, var name: String, val mime: String, val file: File)
        private val docs = linkedMapOf<String, Doc>()
        private val aliases = mutableMapOf<String, MutableList<String>>()
        private var sequence = 0
        var failWrite = false
        var failDelete = false
        @Volatile var deleteFault = 0
        @Volatile var failedDeletes = 0
        var failAfterCreate = false
        var failAfterRenameAt = 0
        var onCreated: (() -> Unit)? = null
        init {
            add("", "a", Document.MIME_TYPE_DIR, "", "a")
            add("", "b", Document.MIME_TYPE_DIR, "", "b")
        }
        override fun onCreate() = true
        fun add(parent: String, name: String, mime: String, text: String, id: String = "doc-" + ++sequence): String {
            val file = File(dir, "data-" + ++sequence).apply { writeText(text) }
            docs[id] = Doc(parent, name, mime, file)
            return id
        }
        fun alias(parent: String, id: String) { aliases.getOrPut(parent) { mutableListOf() }.add(id) }
        fun text(id: String) = docs.getValue(id).file.readText()
        fun write(id: String, value: String) { docs.getValue(id).file.writeText(value) }
        fun replace(id: String, value: String) { write(id, value) }
        fun touch(id: String, time: Long) { check(docs.getValue(id).file.setLastModified(time)) }
        fun contains(id: String) = id in docs
        fun name(id: String) = docs.getValue(id).name
        fun parent(id: String) = docs.getValue(id).parent
        fun removeExternally(id: String) { docs.remove(id)?.file?.delete() }
        fun fileIds() = docs.filterValues { it.mime != Document.MIME_TYPE_DIR }.keys.toSet()
        fun relocate(id: String, parent: String) { docs.getValue(id).parent = parent }
        fun setLength(id: String, size: Long) { java.io.RandomAccessFile(docs.getValue(id).file, "rw").use { it.setLength(size) } }
        fun files(prefix: String): Map<String, String> = synchronized(this) {
            docs.filterValues { it.mime != Document.MIME_TYPE_DIR && it.name.startsWith(prefix) }.mapValues { it.value.file.readText() }
        }
        fun rewriteKeepingTime(id: String, text: String) {
            val file = docs.getValue(id).file
            val modified = file.lastModified()
            file.writeText(text)
            file.setLastModified(modified)
        }
        fun rewriteMiddleKeepingTime(id: String) {
            val file = docs.getValue(id).file
            val modified = file.lastModified()
            java.io.RandomAccessFile(file, "rw").use {
                it.seek(file.length() / 2)
                it.write("changed middle".toByteArray())
            }
            check(file.setLastModified(modified))
        }
        @Synchronized override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
            val parents = ArrayDeque<String>()
            docs[documentId]?.parent?.let(parents::add)
            aliases.filterValues { documentId in it }.keys.forEach(parents::add)
            val visited = mutableSetOf<String>()
            while (parents.isNotEmpty()) {
                val current = parents.removeFirst()
                if (!visited.add(current)) continue
                if (current == parentDocumentId) return true
                docs[current]?.parent?.let(parents::add)
                aliases.filterValues { current in it }.keys.forEach(parents::add)
            }
            return false
        }
        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: emptyArray())
        @Synchronized override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            cursor(listOf(documentId), projection)
        @Synchronized override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            cursor(docs.filterValues { it.parent == parentDocumentId }.keys + aliases[parentDocumentId].orEmpty(), projection)
        private fun cursor(ids: Collection<String>, projection: Array<out String>?): Cursor {
            val cols = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            return MatrixCursor(cols).apply {
                ids.forEach { id ->
                    val d = docs[id] ?: throw FileNotFoundException(id)
                    addRow(cols.map { col -> when (col) {
                        Document.COLUMN_DOCUMENT_ID -> id
                        Document.COLUMN_DISPLAY_NAME -> d.name
                        Document.COLUMN_MIME_TYPE -> d.mime
                        Document.COLUMN_SIZE -> if (d.mime == Document.MIME_TYPE_DIR) null else d.file.length()
                        Document.COLUMN_LAST_MODIFIED -> d.file.lastModified()
                        Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or
                            Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_MOVE or Document.FLAG_DIR_SUPPORTS_CREATE
                        else -> null
                    } })
                }
            }
        }
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            if (failWrite && 'w' in mode) throw FileNotFoundException("fixture write failure")
            val file = docs[documentId]?.file ?: throw FileNotFoundException(documentId)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }
        @Synchronized override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            val id = add(parentDocumentId, displayName, mimeType, "")
            onCreated?.invoke()
            if (failAfterCreate) throw IllegalStateException("fixture lost create response")
            return id
        }
        @Synchronized override fun renameDocument(documentId: String, displayName: String): String {
            docs.getValue(documentId).name = displayName
            if (failAfterRenameAt > 0 && --failAfterRenameAt == 0) {
                throw IllegalStateException("fixture lost rename response")
            }
            return documentId
        }
        @Synchronized override fun moveDocument(sourceDocumentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String {
            docs.getValue(sourceDocumentId).parent = targetParentDocumentId
            return sourceDocumentId
        }
        @Synchronized override fun deleteDocument(documentId: String) {
            if (failDelete) throw IllegalStateException("fixture delete failure")
            docs.remove(documentId)?.file?.delete()
        }
        @Synchronized override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method == "android:deleteDocument" && deleteFault != 0) {
                val fault = deleteFault
                deleteFault = 0
                failedDeletes++
                if (fault == 1) throw IOException("fixture delete returned false")
                throw SecurityException("fixture delete denied")
            }
            return super.call(method, arg, extras)
        }
    }

    private companion object {
        const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        fun sha(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
