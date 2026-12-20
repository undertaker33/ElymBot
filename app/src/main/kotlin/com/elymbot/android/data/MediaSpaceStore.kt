package com.elymbot.android.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.EmptyCoroutineContext

data class MediaSpaceState(
    val treeUri: Uri?,
    val displayName: String?,
    val available: Boolean,
)

internal interface MediaSpacePermissions {
    fun flags(tree: Uri): Int
    fun stamp(tree: Uri): Long?
    fun take(tree: Uri, flags: Int)
    fun release(tree: Uri, flags: Int)
}

/** Owns the selected SAF tree and the identities of archived documents. Never scans for imports. */
class MediaSpaceStore internal constructor(
    context: Context,
    private val resolver: ContentResolver,
    privateRoot: File,
    private val permissions: MediaSpacePermissions? = null,
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("media-space-${sha256(privateRoot.absolutePath.toByteArray()).take(24)}", Context.MODE_PRIVATE)
    private val imports = Mutex()
    private val settingsLock = Any()
    private val readyToPublish = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    init { stagingDirectory(app) }
    private val mutableState = MutableStateFlow(readState())
    val state: StateFlow<MediaSpaceState> = mutableState.asStateFlow()

    fun selectedTree(): Uri? = state.value.treeUri

    /** Refresh after returning from system settings or after an access failure. */
    fun refresh() {
        synchronized(settingsLock) {
            trackedTrees().forEach { tree ->
                val key = ownedKey(tree)
                val owned = prefs.getInt(key, 0)
                val observed = if (prefs.getLong(stampKey(tree), -1) == grantStamp(tree)) owned and persistedFlags(tree) else 0
                if (owned != observed) prefs.edit().putInt(key, observed).commit()
            }
            mutableState.value = readState(checkProvider = true)
        }
    }

    /** The caller supplies the flags returned by the system tree picker. */
    suspend fun selectTree(treeUri: Uri, grantFlags: Int): Unit = withContext(Dispatchers.IO) { imports.withLock {
        require(treeUri.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(treeUri))
        val flags = grantFlags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        require(flags == (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        synchronized(settingsLock) {
            val previous = selectedTree()
            val priorFlags = persistedFlags(treeUri)
            val priorStamp = grantStamp(treeUri)
            val retained = if (priorStamp != null && prefs.getLong(stampKey(treeUri), -1) == priorStamp)
                prefs.getInt(ownedKey(treeUri), 0) and priorFlags else 0
            val acquiredFlags = flags and priorFlags.inv()
            if (permissions == null) resolver.takePersistableUriPermission(treeUri, flags) else permissions.take(treeUri, flags)
            try {
                val root = DocumentsContract.getTreeDocumentId(treeUri)
                val info = document(treeUri, root) ?: throw IOException("Selected directory is unavailable")
                require(info.mimeType == Document.MIME_TYPE_DIR)
                val owned = retained or acquiredFlags
                if (!prefs.edit().putString(TREE, treeUri.toString()).putString(NAME, info.name)
                        .putInt(ownedKey(treeUri), owned).putString(trackedKey(treeUri), treeUri.toString())
                        .putLong(stampKey(treeUri), grantStamp(treeUri) ?: -1)
                        .remove(revokedKey(treeUri)).commit()) {
                    throw IOException("Unable to save directory")
                }
            } catch (failure: Exception) {
                val remaining = if (releaseGrant(treeUri, acquiredFlags)) retained else retained or acquiredFlags
                val edit = prefs.edit()
                if (remaining != 0) {
                    edit.putInt(ownedKey(treeUri), remaining)
                        .putLong(stampKey(treeUri), grantStamp(treeUri) ?: -1)
                        .putString(trackedKey(treeUri), treeUri.toString())
                } else {
                    edit.remove(ownedKey(treeUri)).remove(stampKey(treeUri)).remove(trackedKey(treeUri))
                }
                edit.commit()
                throw failure
            }
            mutableState.value = readState()
            if (previous != null && previous != treeUri) {
                if (hasReferences(previous)) releaseOwnedWrite(previous) else releaseOwnedGrant(previous)
            }
        }
    } }

    /** Explicitly revoke this tree for the media space, including its existing references. */
    suspend fun clearTree(): Unit = withContext(Dispatchers.IO) { imports.withLock {
        synchronized(settingsLock) {
            val previous = selectedTree()
            val trees = trackedTrees().toMutableSet()
            if (previous != null) trees.add(previous)
            prefs.all.filterKeys { it.startsWith("space/") }.values.filterIsInstance<String>()
                .mapNotNull(::decode).forEach { trees.add(it.tree) }
            val edit = prefs.edit().remove(TREE).remove(NAME)
            trees.forEach { edit.putBoolean(revokedKey(it), true).putString(trackedKey(it), it.toString()) }
            if (!edit.commit()) throw IOException("Unable to clear directory")
            trees.forEach(::releaseOwnedGrant)
            mutableState.value = readState()
        }
    } }

    internal suspend fun archive(
        sessionId: String,
        displayName: String,
        maxBytes: Long,
        mediaType: String? = null,
        copy: suspend (OutputStream) -> PlatformMediaReadResult,
    ): PlatformAssetImportResult = withContext(Dispatchers.IO) {
        if (maxBytes <= 0 || sessionId.isBlank()) return@withContext rejected()
        imports.withLock {
            val tree = selectedTree() ?: return@withLock rejected()
            var created: Uri? = null
            var createdParent: String? = null
            var createdRoot: String? = null
            var output: LimitedDigestOutput? = null
            val digest = MessageDigest.getInstance("SHA-256")
            var expectedDigest: String? = null
            try {
                if (!hasGrant(tree)) throw IOException("Directory permission is unavailable")
                val rootId = DocumentsContract.getTreeDocumentId(tree)
                val parentId = sessionDirectory(tree, rootId, sessionId)
                createdParent = parentId
                createdRoot = rootId
                val name = safeName(displayName)
                val uri = DocumentsContract.createDocument(
                    resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, parentId),
                    mediaType?.takeIf { it.matches(Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")) } ?: mimeForName(name),
                    name,
                ) ?: throw IOException("Unable to create document")
                created = uri
                val raw = resolver.openOutputStream(uri, "wt") ?: throw IOException("Unable to open document")
                val writer = LimitedDigestOutput(raw, maxBytes, digest)
                output = writer
                val result = writer.use { copy(it) }
                if (result !is PlatformMediaReadResult.Copied || result.sizeBytes != writer.count || writer.count <= 0) {
                    return@withLock if (result is PlatformMediaReadResult.Copied) rejected()
                    else PlatformAssetImportResult.Rejected(result)
                }
                val docId = DocumentsContract.getDocumentId(uri)
                val id = "space/${UUID.randomUUID()}"
                val hash = digest.digest().hex()
                expectedDigest = hash
                val record = Record(tree, rootId, parentId, docId, sessionId, result.contentType, writer.count, hash, false, true)
                if (!isChild(tree, rootId, parentId) || !isChild(tree, parentId, docId)) throw IOException("Document moved")
                synchronized(settingsLock) {
                    if (selectedTree() != tree || !prefs.edit().putString(id, record.encode()).commit()) {
                        throw IOException("Unable to save document identity")
                    }
                }
                created = null
                PlatformAssetImportResult.Stored(
                    StoredAsset(id, result.contentType, writer.count, createdArchive = true), result.contentType,
                )
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: LimitExceeded) {
                PlatformAssetImportResult.Rejected(PlatformMediaReadResult.TooLarge)
            } catch (_: Exception) {
                refresh()
                rejected()
            } finally {
                // Only remove the new document created by this invocation, before publication.
                val unfinished = created
                if (unfinished != null) withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        val parent = createdParent
                        val root = createdRoot
                        val hash = expectedDigest ?: digest.digest().hex()
                        if (parent != null && root != null && selectedTree() == tree && hasGrant(tree) &&
                            matchesUnpublished(tree, root, parent, unfinished, output?.count ?: 0, hash)) {
                            DocumentsContract.deleteDocument(resolver, unfinished)
                        }
                    } catch (_: Exception) { }
                }
            }
        }
    }

    private suspend fun matchesUnpublished(tree: Uri, root: String, parent: String, uri: Uri, size: Long, hash: String): Boolean {
        val id = DocumentsContract.getDocumentId(uri)
        if (!isChild(tree, root, parent) || !isChild(tree, parent, id)) return false
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        val coroutine = currentCoroutineContext()
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                coroutine.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (count > size - read) return false
                count += read
                digest.update(buffer, 0, read)
            }
        } ?: return false
        return count == size && digest.digest().hex() == hash && isChild(tree, root, parent) && isChild(tree, parent, id)
    }

    /** Reuse only a verified archive belonging to this session and the selected tree. */
    internal suspend fun existing(uri: Uri, sessionId: String): StoredAsset? = withContext(Dispatchers.IO) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
        val id = try { DocumentsContract.getDocumentId(uri) } catch (_: Exception) { return@withContext null }
        val tree = selectedTree() ?: return@withContext null
        if (uri.authority != tree.authority) return@withContext null
        val records = synchronized(settingsLock) { prefs.all }
        for ((key, value) in records) {
            currentCoroutineContext().ensureActive()
            if (!key.startsWith("space/") || value !is String) continue
            var record = decode(value) ?: continue
            if (record.tree != tree || record.session != sessionId || record.documentId != id) continue
            if (!record.published && key in readyToPublish) {
                publish(key)
                record = this@MediaSpaceStore.record(key) ?: continue
            }
            if (!record.published) continue
            if (verify(record, record.size, null)) return@withContext StoredAsset(key, record.mime, record.size)
        }
        null
    }

    /** Register only the explicitly selected document already inside this session's directory. */
    internal suspend fun registerSelected(uri: Uri, session: String, mime: String, maxBytes: Long): StoredAsset? =
        withContext(Dispatchers.IO) { imports.withLock {
            val tree = selectedTree() ?: return@withLock null
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != tree.authority || !hasGrant(tree)) return@withLock null
            val doc = try { DocumentsContract.getDocumentId(uri) } catch (_: Exception) { return@withLock null }
            val pending = synchronized(settingsLock) { prefs.all }
                .filterKeys { it.startsWith("space/") }.values.filterIsInstance<String>().mapNotNull(::decode)
                .any { it.tree == tree && it.documentId == doc && !it.published }
            if (pending) return@withLock null
            val root = DocumentsContract.getTreeDocumentId(tree)
            val parent = sessionDirectoryId(tree, session) ?: return@withLock null
            if (!isChild(tree, root, parent) || !isChild(tree, parent, doc)) return@withLock null
            val source = DocumentsContract.buildDocumentUriUsingTree(tree, doc)
            val digest = MessageDigest.getInstance("SHA-256")
            val coroutine = currentCoroutineContext()
            var size = 0L
            val input = resolver.openInputStream(source) ?: throw IOException("Selected document is unavailable")
            input.use {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    coroutine.ensureActive()
                    val read = it.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (size > maxBytes - read) throw AssetTooLargeException()
                    size += read
                    digest.update(buffer, 0, read)
                }
            }
            if (size == 0L || !hasReadGrant(tree) || !isChild(tree, root, parent) || !isChild(tree, parent, doc)) {
                throw IOException("Selected document moved or is unavailable")
            }
            val id = "space/${UUID.randomUUID()}"
            val record = Record(tree, root, parent, doc, session, mime, size, digest.digest().hex(), true, false)
            synchronized(settingsLock) {
                if (selectedTree() != tree || !prefs.edit().putString(id, record.encode()).commit()) {
                    throw IOException("Unable to save document identity")
                }
            }
            StoredAsset(id, mime, size)
        } }

    /** The block receives a verified, bounded temporary file, removed on every exit. */
    internal suspend fun <T> withVerifiedFile(id: String, maxBytes: Long, block: suspend (File) -> T): T =
        withContext(Dispatchers.IO) {
            val record = record(id) ?: throw IOException("Archived document is unavailable")
            if (maxBytes <= 0 || record.size > maxBytes) throw IOException("Archived document exceeds limit")
            val directory = stagingDirectory(app)
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Unable to create temporary directory")
            val temporary = File(directory, "${UUID.randomUUID()}.tmp")
            activeTemporary.add(temporary.absolutePath)
            try {
                if (!verify(record, maxBytes, temporary)) throw IOException("Archived document is unavailable")
                currentCoroutineContext().ensureActive()
                block(temporary)
            } finally {
                temporary.delete()
                activeTemporary.remove(temporary.absolutePath)
            }
        }

    internal suspend fun isAvailable(id: String): Boolean = withContext(Dispatchers.IO) {
        val record = record(id) ?: return@withContext false
        verify(record, record.size, null)
    }

    /** Used only for an uncommitted import created by this app. Changed or moved documents are preserved. */
    internal suspend fun discardCreated(id: String) = withContext(Dispatchers.IO) {
        imports.withLock {
            val record = record(id) ?: return@withLock
            if (!record.createdByApp || record.published || selectedTree() != record.tree || !verify(record, record.size, null)) return@withLock
            synchronized(settingsLock) {
                if (selectedTree() != record.tree || !hasGrant(record.tree)) return@synchronized
                try {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(record.tree, record.documentId)
                    if (DocumentsContract.deleteDocument(resolver, uri)) prefs.edit().remove(id).commit()
                } catch (_: Exception) { }
            }
        }
    }

    /** A new archive becomes reusable only after its creation lease is released normally. */
    internal fun publish(id: String) {
        readyToPublish.add(id)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { publish(id) })
            return
        }
        synchronized(settingsLock) {
            val record = record(id) ?: run { readyToPublish.remove(id); return }
            if (record.published || prefs.edit().putString(id, record.copy(published = true).encode()).commit()) {
                readyToPublish.remove(id)
            } else {
                // SharedPreferences changes its in-memory values even when commit fails.
                prefs.edit().putString(id, record.encode()).commit()
            }
        }
    }

    /** For display only. Consumers reading bytes must use withVerifiedFile. */
    internal suspend fun verifiedUri(id: String): Uri? = withContext(Dispatchers.IO) {
        val record = record(id) ?: return@withContext null
        if (verify(record, record.size, null)) DocumentsContract.buildDocumentUriUsingTree(record.tree, record.documentId) else null
    }

    private suspend fun verify(record: Record, maxBytes: Long, destination: File?): Boolean {
        val coroutine = currentCoroutineContext()
        return try {
            if (record.size <= 0 || record.size > maxBytes || !hasReadGrant(record.tree) ||
                !isChild(record.tree, record.rootId, record.parentId) ||
                !isChild(record.tree, record.parentId, record.documentId)
            ) return false
            val uri = DocumentsContract.buildDocumentUriUsingTree(record.tree, record.documentId)
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            resolver.openInputStream(uri)?.use { input ->
                val output = destination?.outputStream()
                try {
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutine.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        if (count > maxBytes - read || count > record.size - read) return false
                        count += read
                        digest.update(buffer, 0, read)
                        output?.write(buffer, 0, read)
                    }
                } finally { output?.close() }
            } ?: return false
            count == record.size && digest.digest().hex() == record.digest && hasReadGrant(record.tree) &&
                isChild(record.tree, record.rootId, record.parentId) && isChild(record.tree, record.parentId, record.documentId)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) { false }
    }

    private fun sessionDirectory(tree: Uri, rootId: String, session: String): String {
        val sessionHash = sha256(session.toByteArray())
        val key = "directory/${sha256("$tree\u0000$session".toByteArray())}"
        val stored = prefs.getString(key, null)
        val old = stored?.let { runCatching { JSONObject(it) }.getOrNull() }
        val existing = old?.takeIf { it.optString("tree") == tree.toString() }?.optString("id")
        if (existing != null && isChild(tree, rootId, existing) && document(tree, existing)?.mimeType == Document.MIME_TYPE_DIR) {
            return existing
        }
        val name = if (session == "main") "main" else "会话-${sessionHash.take(12)}"
        val uri = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, rootId), Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Unable to create session directory")
        val id = DocumentsContract.getDocumentId(uri)
        if (!isChild(tree, rootId, id)) throw IOException("Session directory is unavailable")
        val value = JSONObject().put("tree", tree.toString()).put("id", id).toString()
        if (!prefs.edit().putString(key, value).commit()) throw IOException("Unable to save session directory")
        return id
    }

    private fun sessionDirectoryId(tree: Uri, session: String): String? {
        val key = "directory/${sha256("$tree\u0000$session".toByteArray())}"
        val value = prefs.getString(key, null) ?: return null
        val json = try { JSONObject(value) } catch (_: Exception) { return null }
        return json.optString("id").takeIf { json.optString("tree") == tree.toString() && it.isNotBlank() }
    }

    private fun readState(checkProvider: Boolean = false): MediaSpaceState {
        val uri = prefs.getString(TREE, null)?.let(Uri::parse)
        val available = try {
            uri != null && hasGrant(uri) && (!checkProvider ||
                document(uri, DocumentsContract.getTreeDocumentId(uri))?.mimeType == Document.MIME_TYPE_DIR)
        } catch (_: Exception) { false }
        return MediaSpaceState(uri, prefs.getString(NAME, null), available)
    }

    private fun persistedFlags(tree: Uri): Int = permissions?.flags(tree) ?: resolver.persistedUriPermissions
        .filter { it.uri == tree }.fold(0) { flags, permission ->
            flags or (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        }

    private fun grantStamp(tree: Uri): Long? = if (permissions != null) permissions.stamp(tree)
        else resolver.persistedUriPermissions.firstOrNull { it.uri == tree }?.persistedTime

    private fun ownedFlags(tree: Uri): Int {
        val stamp = grantStamp(tree) ?: return 0
        if (prefs.getLong(stampKey(tree), -1) != stamp) return 0
        return prefs.getInt(ownedKey(tree), 0) and persistedFlags(tree)
    }

    private fun hasGrant(tree: Uri): Boolean {
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return !prefs.getBoolean(revokedKey(tree), false) && (persistedFlags(tree) and required) == required
    }

    private fun hasReadGrant(tree: Uri): Boolean = !prefs.getBoolean(revokedKey(tree), false) &&
        (persistedFlags(tree) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0

    private fun releaseGrant(tree: Uri, flags: Int): Boolean {
        if (flags == 0) return true
        return try {
            if (permissions == null) resolver.releasePersistableUriPermission(tree, flags) else permissions.release(tree, flags)
            true
        } catch (_: Exception) { false }
    }

    private fun releaseOwnedGrant(tree: Uri) {
        val key = ownedKey(tree)
        val flags = ownedFlags(tree)
        if (releaseGrant(tree, flags)) prefs.edit().remove(key).remove(stampKey(tree)).remove(trackedKey(tree)).commit()
    }

    private fun releaseOwnedWrite(tree: Uri) {
        val key = ownedKey(tree)
        val flags = ownedFlags(tree)
        val write = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (write != 0 && releaseGrant(tree, write)) prefs.edit().putInt(key, flags and write.inv())
            .putLong(stampKey(tree), grantStamp(tree) ?: -1).commit()
    }

    private fun ownedKey(tree: Uri): String = "owned/${sha256(tree.toString().toByteArray())}"
    private fun stampKey(tree: Uri): String = "stamp/${sha256(tree.toString().toByteArray())}"
    private fun revokedKey(tree: Uri): String = "revoked/${sha256(tree.toString().toByteArray())}"
    private fun trackedKey(tree: Uri): String = "tracked/${sha256(tree.toString().toByteArray())}"
    private fun trackedTrees(): Set<Uri> = prefs.all.filterKeys { it.startsWith("tracked/") }.values
        .filterIsInstance<String>().map { Uri.parse(it) }.toSet()

    private fun hasReferences(tree: Uri): Boolean = prefs.all.any { (key, value) ->
        key.startsWith("space/") && value is String && decode(value)?.tree == tree
    }

    private fun record(id: String): Record? = if (!id.startsWith("space/")) null
        else prefs.getString(id, null)?.let(::decode)

    private data class DocumentInfo(val name: String, val mimeType: String)

    private fun document(tree: Uri, id: String): DocumentInfo? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        return resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use {
            if (it.moveToFirst()) DocumentInfo(it.getString(0).orEmpty(), it.getString(1).orEmpty()) else null
        }
    }

    private fun isChild(tree: Uri, parent: String, child: String): Boolean {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        return resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(0) == child) { found = true; break }
            }
            found
        } ?: false
    }

    private data class Record(
        val tree: Uri, val rootId: String, val parentId: String, val documentId: String,
        val session: String, val mime: String, val size: Long, val digest: String, val published: Boolean,
        val createdByApp: Boolean,
    ) {
        fun encode(): String = JSONObject().put("tree", tree.toString()).put("root", rootId)
            .put("parent", parentId).put("document", documentId).put("session", session)
            .put("mime", mime).put("size", size).put("digest", digest).put("published", published)
            .put("createdByApp", createdByApp).toString()
    }

    private fun decode(value: String): Record? = try {
        val json = JSONObject(value)
        Record(Uri.parse(json.getString("tree")), json.getString("root"), json.getString("parent"),
            json.getString("document"), json.getString("session"), json.getString("mime"),
            json.getLong("size"), json.getString("digest"), json.optBoolean("published", true), json.optBoolean("createdByApp", true))
    } catch (_: Exception) { null }

    private class LimitExceeded : IOException()

    private class LimitedDigestOutput(output: OutputStream, private val limit: Long, private val digest: MessageDigest) : FilterOutputStream(output) {
        var count = 0L
            private set
        override fun write(value: Int) {
            if (count >= limit) throw LimitExceeded()
            out.write(value)
            digest.update(value.toByte())
            count++
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length < 0 || count > limit - length) throw LimitExceeded()
            out.write(buffer, offset, length)
            digest.update(buffer, offset, length)
            count += length
        }
    }

    private fun rejected() = PlatformAssetImportResult.Rejected(PlatformMediaReadResult.Failed)

    private fun mimeForName(name: String): String = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    companion object {
        private const val TREE = "tree"
        private const val NAME = "name"
        private val activeTemporary = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private var stagingInitialized = false

        private fun stagingDirectory(context: Context): File = synchronized(this) {
            val directory = File(context.cacheDir, "media-space-staging")
            if (!stagingInitialized) {
                directory.listFiles()?.forEach { if (it.isFile && it.absolutePath !in activeTemporary) it.delete() }
                stagingInitialized = true
            }
            directory
        }

        internal fun isSpacePath(path: String): Boolean = path.startsWith("space/")

        internal fun safeName(name: String): String = name.trim().replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]"), "_")
            .trim('.', ' ').take(120).ifBlank { "附件" }

        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
