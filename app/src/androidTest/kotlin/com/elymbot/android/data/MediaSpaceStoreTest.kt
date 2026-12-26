package com.elymbot.android.data

import android.content.Context
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class MediaSpaceStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun namesCannotEscapeTheSessionDirectory() {
        val name = MediaSpaceStore.safeName(" ../folder\\file:?.txt ")
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains(':'))
        assertFalse(name.startsWith('.'))
        assertEquals("附件", MediaSpaceStore.safeName(" ... "))
    }

    @Test
    fun noSelectedTreeKeepsLegacyAssetsBoundedAndLeased() = runBlocking {
        val root = File(context.cacheDir, "media-space-test-${UUID.randomUUID()}")
        val prefs = preferences(root)
        try {
            val assets = PrivateAssetStore(context, root = root)
            val bytes = byteArrayOf(1, 2, 3)
            val result = assets.importPlatformMedia("session", "test.bin", 3) { output ->
                output.write(bytes)
                PlatformMediaReadResult.Copied("application/octet-stream", bytes.size.toLong())
            } as PlatformAssetImportResult.Stored
            assertTrue(result.asset.relativePath.startsWith("media/"))
            assertTrue(assets.isAvailable(result.asset.relativePath))
            assertEquals(bytes.toList(), assets.withAssetInput(result.asset.relativePath, 3) { it.readBytes().toList() })
            try {
                assets.withAssetInput(result.asset.relativePath, 2) { it.read() }
                throw AssertionError("Expected a bounded read to fail")
            } catch (_: IOException) { }
            assets.delete(result.asset.relativePath)
            assertTrue(assets.isAvailable(result.asset.relativePath))
            result.asset.referenceLease?.close()
            assets.delete(result.asset.relativePath)
            assertFalse(assets.isAvailable(result.asset.relativePath))
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    @Test
    fun lostTreePermissionDoesNotWritePrivateCopiesOrResolveByName() = runBlocking {
        val root = File(context.cacheDir, "media-space-test-${UUID.randomUUID()}")
        val prefs = preferences(root)
        try {
            val tree = Uri.parse("content://unavailable.documents/tree/root")
            assertTrue(prefs.edit().putString("tree", tree.toString()).putString("name", "Unavailable").commit())
            val assets = PrivateAssetStore(context, root = root)
            assertEquals(tree, assets.mediaSpace.state.value.treeUri)
            assertFalse(assets.mediaSpace.state.value.available)
            var copied = false
            val result = assets.importPlatformMedia("session", "test.bin", 3) { output ->
                copied = true
                output.write(byteArrayOf(1, 2, 3))
                PlatformMediaReadResult.Copied("application/octet-stream", 3)
            }
            assertTrue(result is PlatformAssetImportResult.Rejected)
            assertFalse(copied)
            assertFalse(root.exists())
            val missing = "space/${UUID.randomUUID()}"
            assertFalse(assets.isAvailable(missing))
            assertNull(assets.uri(missing))
            assets.delete(missing)
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    @Test
    fun cancelledPrivateImportRemovesPartialFile() = runBlocking {
        val root = File(context.cacheDir, "media-space-test-${UUID.randomUUID()}")
        val prefs = preferences(root)
        try {
            val assets = PrivateAssetStore(context, root = root)
            try {
                assets.importPlatformMedia("session", "test.bin", 10) { output ->
                    output.write(1)
                    throw CancellationException("Synthetic cancellation")
                }
                throw AssertionError("Expected cancellation")
            } catch (_: CancellationException) { }
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun archiveIdentityControlsReadsAndRollback() = runBlocking {
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "media-space-test-$token")
        root.mkdirs()
        val prefs = preferences(root)
        val tree = Uri.parse("content://test.media.$token/tree/root")
        val original = File(root, "document")
        val bytes = byteArrayOf(7, 8, 9)
        original.writeBytes(bytes)
        val provider = FixtureDocuments(original)
        provider.attachInfo(context, ProviderInfo().apply { authority = tree.authority })
        val resolver = ContentResolver.wrap(provider)
        val id = "space/${UUID.randomUUID()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val record = JSONObject().put("tree", tree.toString()).put("parents", JSONArray(listOf("root", "parent")))
            .put("document", "doc").put("name", "doc").put("session", "session").put("mime", "application/octet-stream")
            .put("size", bytes.size).put("digest", digest).put("published", false)
        try {
            assertTrue(prefs.edit().putString("tree", tree.toString()).putString(id, record.toString()).commit())
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val permissions = FixturePermissions().apply { grants[tree] = flags }
            val space = MediaSpaceStore(context, resolver, root, permissions)
            assertTrue(space.isAvailable(id))
            val privateStore = PrivateAssetStore(context, resolver, root)
            val reused = StoredAsset(id, "application/octet-stream", 3, privateStore.retainReferenceLease(id))
            privateStore.discardImport(reused)
            assertTrue(original.exists())
            assertTrue(prefs.contains(id))
            var temporary: File? = null
            space.withVerifiedFile(id, 3) { file ->
                temporary = file
                assertEquals(bytes.toList(), file.readBytes().toList())
            }
            assertFalse(temporary!!.exists())
            try {
                space.withVerifiedFile(id, 3) { file ->
                    temporary = file
                    throw CancellationException("Synthetic cancellation")
                }
                throw AssertionError("Expected cancellation")
            } catch (_: CancellationException) { }
            assertFalse(temporary!!.exists())
            try {
                space.withVerifiedFile(id, 2) { it.readBytes() }
                throw AssertionError("Expected size limit")
            } catch (_: IOException) { }
            provider.moved = true
            assertFalse(space.isAvailable(id))
            space.discardCreated(id)
            assertTrue(original.exists())
            provider.moved = false
            original.writeBytes(byteArrayOf(1, 2, 3))
            assertFalse(space.isAvailable(id))
            space.discardCreated(id)
            assertTrue(original.exists())
            original.writeBytes(bytes)
            space.clearTree()
            assertFalse(space.isAvailable(id))
            space.discardCreated(id)
            assertTrue(original.exists())
            assertTrue(prefs.edit().putString("tree", tree.toString()).remove("revoked/${sha256(tree.toString().toByteArray())}").commit())
            val selectedAgain = MediaSpaceStore(context, resolver, root, permissions)
            selectedAgain.discardCreated(id)
            assertFalse(original.exists())
            assertFalse(prefs.contains(id))
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    private class FixtureDocuments(private val file: File) : ContentProvider() {
        var moved = false
        override fun onCreate() = true
        override fun getType(uri: Uri): String = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID)
            val cursor = MatrixCursor(columns)
            val id = DocumentsContract.getDocumentId(uri)
            val children = uri.lastPathSegment == "children"
            val result = if (children) when (id) {
                "root" -> "parent"
                "parent" -> if (moved || !file.exists()) null else "doc"
                else -> null
            } else id.takeIf { it in setOf("root", "parent", "doc") }
            if (result != null) cursor.addRow(columns.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> result
                    Document.COLUMN_DISPLAY_NAME -> result
                    Document.COLUMN_MIME_TYPE -> if (result == "doc") "application/octet-stream" else Document.MIME_TYPE_DIR
                    else -> null
                }
            })
            return cursor
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "android:deleteDocument") return null
            file.delete()
            return Bundle()
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    }

    private class FixturePermissions : MediaSpacePermissions {
        val grants = mutableMapOf<Uri, Int>()
        private val stamps = mutableMapOf<Uri, Long>()
        var failReleaseFor: Uri? = null
        override fun flags(tree: Uri): Int = grants[tree] ?: 0
        override fun stamp(tree: Uri): Long? = if (flags(tree) == 0) null else stamps[tree] ?: 1L
        fun external(tree: Uri, flags: Int) {
            grants[tree] = flags
            stamps[tree] = (stamps[tree] ?: 1L) + 1
        }
        override fun take(tree: Uri, flags: Int) { external(tree, this.flags(tree) or flags) }
        override fun release(tree: Uri, flags: Int) {
            if (tree == failReleaseFor) throw SecurityException("Synthetic release failure")
            external(tree, this.flags(tree) and flags.inv())
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun createImportRollbackMoveAndRevokeAcrossTrees() = runBlocking {
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "media-space-test-$token").apply { mkdirs() }
        val prefs = preferences(root)
        val authority = "fixture.media.$token"
        val provider = WritableDocuments(root, authority)
        provider.attachInfo(context, ProviderInfo().apply { this.authority = authority })
        val resolver = ContentResolver.wrap(provider)
        val a = Uri.parse("content://$authority/tree/a")
        val b = Uri.parse("content://$authority/tree/b")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val permissions = FixturePermissions().apply { grants[a] = Intent.FLAG_GRANT_READ_URI_PERMISSION }
        try {
            val space = MediaSpaceStore(context, resolver, root, permissions)
            val assets = PrivateAssetStore(context, resolver, root, space)
            val unknownSize = provider.add("outside", "unknown", "picture.png", "application/octet-stream", byteArrayOf(1, 2, 3))
            val privateImport = assets.import(unknownSize, "session", 3)
            assertEquals("picture.png", privateImport.displayName)
            assertEquals("image/png", privateImport.mediaType)
            assets.discardImport(privateImport)
            try {
                assets.import(unknownSize, "session", 2)
                throw AssertionError("Expected actual stream size to exceed the limit")
            } catch (_: AssetTooLargeException) { }
            space.selectTree(a, flags)
            val before = provider.documents.keys.toSet()
            val failed = assets.importPlatformMedia("session", "clip", 10, "audio/ogg") { output ->
                output.write(byteArrayOf(1, 2))
                PlatformMediaReadResult.Failed
            }
            assertTrue(failed is PlatformAssetImportResult.Rejected)
            val createdFolders = provider.documents.filterKeys { it !in before }
            assertEquals(2, createdFolders.size)
            assertTrue(createdFolders.values.all { it.mime == Document.MIME_TYPE_DIR })
            val attachmentFolder = createdFolders.entries.single { it.value.parent == "a" }
            assertEquals("附件", attachmentFolder.value.name)
            assertEquals(attachmentFolder.key, createdFolders.values.single { it.parent != "a" }.parent)
            val afterFailure = provider.documents.size
            val tooLarge = assets.importPlatformMedia("session", "large", 1) { output ->
                output.write(byteArrayOf(1, 2))
                PlatformMediaReadResult.Copied("application/octet-stream", 2)
            }
            assertTrue(tooLarge is PlatformAssetImportResult.Rejected)
            assertEquals(afterFailure, provider.documents.size)
            try {
                assets.importPlatformMedia("session", "cancel", 10) { output ->
                    output.write(1)
                    throw CancellationException("Synthetic cancellation")
                }
                throw AssertionError("Expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(afterFailure, provider.documents.size)
            val source = provider.add("outside", "source", "recording", "audio/ogg", byteArrayOf(4, 5, 6))
            val rootFile = provider.add("a", "root-file", "root.ogg", "audio/ogg", byteArrayOf(4, 5, 6))
            val fromRoot = assets.import(rootFile, "main", 3)
            val mainDoc = DocumentsContract.getDocumentId(assets.verifiedUri(fromRoot.relativePath)!!)
            val mainParent = provider.documents.getValue(mainDoc).parent
            assertEquals("main", provider.documents.getValue(mainParent).name)
            assertFalse(mainDoc == "root-file")
            assets.discardImport(fromRoot)
            assertTrue(provider.documents.containsKey("root-file"))
            val imported = assets.import(source, "session", 3)
            val originalUri = assets.verifiedUri(imported.relativePath)!!
            val originalId = DocumentsContract.getDocumentId(originalUri)
            assertEquals("audio/ogg", provider.documents.getValue(originalId).mime)
            assertEquals("recording", imported.displayName)
            val sessionParent = provider.documents.getValue(originalId).parent
            val manual = provider.add(sessionParent, "manual", "manual.ogg", "audio/ogg", byteArrayOf(9, 8, 7))
            val countBeforeManual = provider.documents.size
            val selectedManual = assets.import(manual, "session", 3)
            assertEquals(countBeforeManual, provider.documents.size)
            assertEquals("manual", DocumentsContract.getDocumentId(assets.verifiedUri(selectedManual.relativePath)!!))
            assets.discardImport(selectedManual)
            assertTrue(provider.documents.containsKey("manual"))
            try {
                assets.import(manual, "session", 2)
                throw AssertionError("Expected manually selected document to exceed limit")
            } catch (_: AssetTooLargeException) { }
            provider.documents.remove("manual")?.file?.delete()
            provider.add(sessionParent, "manual-replacement", "manual.ogg", "audio/ogg", byteArrayOf(9, 8, 7))
            assertFalse(assets.isAvailable(selectedManual.relativePath))
            val beforeCommit = assets.import(originalUri, "session", 3)
            assertFalse(imported.relativePath == beforeCommit.relativePath)
            assets.discardImport(beforeCommit)
            val held = assets.import(source, "held-session", 3)
            val heldUri = assets.verifiedUri(held.relativePath)!!
            val otherLease = assets.retainReferenceLease(held.relativePath)
            assets.discardImport(held)
            otherLease.close()
            val afterDiscard = assets.import(heldUri, "held-session", 3)
            assertFalse(held.relativePath == afterDiscard.relativePath)
            assets.discardImport(afterDiscard)
            imported.referenceLease?.close() // Publish only after the original import commits.
            try {
                assets.import(originalUri, "session", 2)
                throw AssertionError("Expected archived document to exceed limit")
            } catch (_: AssetTooLargeException) { }
            val reused = assets.import(originalUri, "session", 3)
            assertEquals(imported.relativePath, reused.relativePath)
            assets.discardImport(reused)
            assertTrue(assets.isAvailable(imported.relativePath))
            val original = provider.documents.getValue(originalId)
            val parent = original.parent
            original.parent = "outside"
            provider.add(parent, "replacement", original.name, original.mime, byteArrayOf(4, 5, 6))
            assertFalse(assets.isAvailable(imported.relativePath))
            assets.discardImport(imported)
            assertTrue(provider.documents.containsKey(originalId))
            original.parent = parent
            val rollback = assets.import(source, "other-session", 3)
            val rollbackId = DocumentsContract.getDocumentId(assets.verifiedUri(rollback.relativePath)!!)
            assets.discardImport(rollback)
            assertFalse(provider.documents.containsKey(rollbackId))
            space.selectTree(b, flags)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, permissions.flags(a))
            assertTrue(assets.isAvailable(imported.relativePath))
            val folders = provider.documents.filterValues { it.mime == Document.MIME_TYPE_DIR }.keys.toSet()
            space.selectTree(a, flags)
            val sameSession = assets.import(source, "session", 3)
            assets.discardImport(sameSession)
            assertEquals(folders, provider.documents.filterValues { it.mime == Document.MIME_TYPE_DIR }.keys.toSet())
            space.selectTree(b, flags)
            space.clearTree()
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, permissions.flags(a)) // Preexisting grant belongs to another feature.
            assertEquals(0, permissions.flags(b))
            assertFalse(assets.isAvailable(imported.relativePath))
            assertTrue(provider.documents.containsKey(originalId))
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun failedSelectionTracksUnreleasedGrantWithoutChangingSelectedTree() = runBlocking {
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "media-space-test-$token").apply { mkdirs() }
        val prefs = preferences(root)
        val authority = "fixture.media.$token"
        val provider = WritableDocuments(root, authority)
        provider.attachInfo(context, ProviderInfo().apply { this.authority = authority })
        val a = Uri.parse("content://$authority/tree/a")
        val invalid = Uri.parse("content://$authority/tree/missing")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val permissions = FixturePermissions()
        try {
            val space = MediaSpaceStore(context, ContentResolver.wrap(provider), root, permissions)
            space.selectTree(a, flags)
            permissions.failReleaseFor = invalid
            try {
                space.selectTree(invalid, flags)
                throw AssertionError("Expected an unavailable directory")
            } catch (_: IOException) { }
            assertEquals(a, space.selectedTree())
            assertEquals(flags, permissions.flags(invalid))
            permissions.failReleaseFor = null
            space.clearTree()
            assertEquals(0, permissions.flags(invalid))
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun revokedAndReacquiredExternalGrantSurvivesReleaseRetry() = runBlocking {
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "media-space-test-$token").apply { mkdirs() }
        val prefs = preferences(root)
        val authority = "fixture.media.$token"
        val provider = WritableDocuments(root, authority)
        provider.attachInfo(context, ProviderInfo().apply { this.authority = authority })
        val a = Uri.parse("content://$authority/tree/a")
        val b = Uri.parse("content://$authority/tree/b")
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val flags = read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val permissions = FixturePermissions()
        try {
            val space = MediaSpaceStore(context, ContentResolver.wrap(provider), root, permissions)
            val assets = PrivateAssetStore(context, ContentResolver.wrap(provider), root, space)
            space.selectTree(a, flags)
            val imported = assets.importPlatformMedia("session", "file", 3) { output ->
                output.write(byteArrayOf(1, 2, 3))
                PlatformMediaReadResult.Copied("application/octet-stream", 3)
            } as PlatformAssetImportResult.Stored
            imported.asset.referenceLease?.close()
            space.selectTree(b, flags)
            assertEquals(read, permissions.flags(a))
            permissions.external(a, 0)
            permissions.external(a, read) // Another feature acquired read after the OS revoked our grant.
            space.selectTree(a, flags)
            permissions.failReleaseFor = a
            space.clearTree()
            assertEquals(flags, permissions.flags(a))
            assertFalse(assets.isAvailable(imported.asset.relativePath))
            permissions.failReleaseFor = null
            space.clearTree()
            assertEquals(read, permissions.flags(a))
        } finally {
            prefs.edit().clear().commit()
            clearMaterialPreferences(root)
            root.deleteRecursively()
        }
    }

    private class WritableDocuments(private val root: File, private val authority: String) : ContentProvider() {
        data class Entry(var parent: String, val name: String, val mime: String, val file: File)
        val documents = linkedMapOf<String, Entry>()
        private var sequence = 0
        fun add(parent: String, id: String, name: String, mime: String, bytes: ByteArray): Uri {
            val file = File(root, "fixture-${++sequence}").apply { writeBytes(bytes) }
            documents[id] = Entry(parent, name, mime, file)
            return DocumentsContract.buildDocumentUri(authority, id)
        }
        override fun onCreate() = true
        override fun getType(uri: Uri): String = documents[DocumentsContract.getDocumentId(uri)]?.mime ?: Document.MIME_TYPE_DIR
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID)
            val cursor = MatrixCursor(columns)
            val id = DocumentsContract.getDocumentId(uri)
            val entries = if (uri.lastPathSegment == "children") documents.filterValues { it.parent == id }.keys
                else if (id in setOf("a", "b") || documents.containsKey(id)) setOf(id) else emptySet()
            for (entryId in entries) {
                val entry = documents[entryId]
                cursor.addRow(columns.map { column -> when (column) {
                    Document.COLUMN_DOCUMENT_ID -> entryId
                    Document.COLUMN_DISPLAY_NAME -> entry?.name ?: entryId
                    Document.COLUMN_MIME_TYPE -> entry?.mime ?: Document.MIME_TYPE_DIR
                    else -> null
                } })
            }
            return cursor
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = documents.getValue(DocumentsContract.getDocumentId(uri)).file
            val access = if ('w' in mode) ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                else ParcelFileDescriptor.MODE_READ_ONLY
            return ParcelFileDescriptor.open(file, access)
        }
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            val uri = extras?.getParcelable<Uri>("uri") ?: return null
            val parent = DocumentsContract.getDocumentId(uri)
            return when (method) {
                "android:createDocument" -> {
                    val id = "doc-${++sequence}"
                    add(parent, id, extras.getString(Document.COLUMN_DISPLAY_NAME)!!,
                        extras.getString(Document.COLUMN_MIME_TYPE)!!, byteArrayOf())
                    Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, id)) }
                }
                "android:deleteDocument" -> {
                    documents.remove(parent)?.file?.delete()
                    Bundle()
                }
                else -> null
            }
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun preferences(root: File) = context.getSharedPreferences(
        "media-space-${sha256(root.absolutePath.toByteArray()).take(24)}",
        Context.MODE_PRIVATE,
    )

    private fun clearMaterialPreferences(root: File) {
        val suffix = sha256(root.absolutePath.toByteArray()).take(24)
        for (prefix in listOf("material-folders-", "asset-names-")) {
            context.getSharedPreferences(prefix + suffix, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
