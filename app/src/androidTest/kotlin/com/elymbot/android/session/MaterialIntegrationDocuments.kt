package com.elymbot.android.session

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import com.elymbot.android.data.MediaSpacePermissions
import com.elymbot.android.data.MediaSpaceStore
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** A disposable provider, scoped resolver, and preferences. No system or user tree is opened. */
internal class MaterialIntegrationDocuments(private val base: Context) : AutoCloseable {
    private val token = UUID.randomUUID().toString()
    val root = File(base.cacheDir, "material-integration-$token").apply { check(mkdirs()) }
    private val preferenceNames = mutableSetOf<String>()
    val context: Context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("$name-$token".also { synchronized(preferenceNames) { preferenceNames += it } }, mode)
    }
    val provider = FixtureMaterialProvider(File(root, "provider").apply { mkdirs() })
    private val authority = "fixture.material.$token"
    private val grants = FixtureMaterialGrants()
    val space: MediaSpaceStore
    val tree: Uri = DocumentsContract.buildTreeDocumentUri(authority, "a")
    val otherTree: Uri = DocumentsContract.buildTreeDocumentUri(authority, "b")

    init {
        provider.attachInfo(context, ProviderInfo().apply {
            this.authority = this@MaterialIntegrationDocuments.authority
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
        space = MediaSpaceStore(context, ContentResolver.wrap(provider), File(root, "assets"), grants)
    }

    suspend fun select(treeUri: Uri = tree) = space.selectTree(treeUri, FLAGS)

    override fun close() {
        preferenceNames.toList().forEach { base.deleteSharedPreferences(it) }
        root.deleteRecursively()
    }

    companion object {
        private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

private class FixtureMaterialGrants : MediaSpacePermissions {
    private val flags = mutableMapOf<Uri, Int>()
    private val stamps = mutableMapOf<Uri, Long>()
    @Synchronized override fun flags(tree: Uri): Int = flags[tree] ?: 0
    @Synchronized override fun stamp(tree: Uri): Long? = stamps[tree]
    @Synchronized override fun take(tree: Uri, flags: Int) {
        this.flags[tree] = (this.flags[tree] ?: 0) or flags
        stamps[tree] = (stamps[tree] ?: 0L) + 1
    }
    @Synchronized override fun release(tree: Uri, flags: Int) {
        this.flags[tree] = (this.flags[tree] ?: 0) and flags.inv()
        stamps[tree] = (stamps[tree] ?: 0L) + 1
    }
}

internal class FixtureMaterialProvider(private val directory: File) : DocumentsProvider() {
    private data class Doc(var parent: String, var name: String, val mime: String, val file: File)
    private val docs = linkedMapOf<String, Doc>()
    private var nextId = 0

    init {
        add("", "a", Document.MIME_TYPE_DIR, "a")
        add("", "b", Document.MIME_TYPE_DIR, "b")
    }

    private fun add(parent: String, name: String, mime: String, id: String = "doc-${++nextId}"): String {
        val file = File(directory, "data-${++nextId}").apply { check(createNewFile()) }
        docs[id] = Doc(parent, name, mime, file)
        return id
    }

    @Synchronized fun bytes(id: String): ByteArray = docs.getValue(id).file.readBytes()
    @Synchronized fun replace(id: String, bytes: ByteArray) { docs.getValue(id).file.writeBytes(bytes) }
    @Synchronized fun childNames(parent: String): Set<String> = docs.values.filter { it.parent == parent }.map { it.name }.toSet()
    @Synchronized fun hasCopy(suffix: String, fragment: String): Boolean = docs.values.any {
        it.name.endsWith(suffix) && it.mime != Document.MIME_TYPE_DIR && it.file.readText().contains(fragment)
    }

    override fun onCreate() = true
    @Synchronized override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        var parent = docs[documentId]?.parent
        val seen = mutableSetOf<String>()
        while (parent != null && seen.add(parent)) {
            if (parent == parentDocumentId) return true
            parent = docs[parent]?.parent
        }
        return false
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: emptyArray())
    @Synchronized override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        cursor(listOf(documentId), projection)
    @Synchronized override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        cursor(docs.filterValues { it.parent == parentDocumentId }.keys, projection)

    private fun cursor(ids: Collection<String>, projection: Array<out String>?): Cursor {
        val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        return MatrixCursor(columns).apply {
            ids.forEach { id ->
                val doc = docs[id] ?: throw FileNotFoundException(id)
                addRow(columns.map { column -> when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> doc.name
                    Document.COLUMN_MIME_TYPE -> doc.mime
                    Document.COLUMN_SIZE -> if (doc.mime == Document.MIME_TYPE_DIR) null else doc.file.length()
                    Document.COLUMN_LAST_MODIFIED -> doc.file.lastModified()
                    Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or
                        Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_MOVE or Document.FLAG_DIR_SUPPORTS_CREATE
                    else -> null
                } })
            }
        }
    }

    @Synchronized override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = docs[documentId]?.file ?: throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }
    @Synchronized override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
        add(parentDocumentId, displayName, mimeType)
    @Synchronized override fun renameDocument(documentId: String, displayName: String): String {
        docs.getValue(documentId).name = displayName
        return documentId
    }
    @Synchronized override fun moveDocument(sourceDocumentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String {
        docs.getValue(sourceDocumentId).parent = targetParentDocumentId
        return sourceDocumentId
    }
    @Synchronized override fun deleteDocument(documentId: String) {
        docs.remove(documentId)?.file?.delete()
    }
}
