package com.elymbot.android.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.json.JSONArray
import org.json.JSONObject

/** The five managed categories cannot be accessed or changed through ordinary file operations. */
enum class MaterialCategory {
    USER_FILE, WORKSPACE, CHAT, SUMMARY, CHECKPOINT, TOOL_RESULT, ATTACHMENT;

    val managed: Boolean get() = this != USER_FILE && this != WORKSPACE
}

/**
 * A provider identity and its observed chain from the currently selected tree. A name is never
 * used to recover a missing identity. A fingerprint is required for operations on existing files.
 */
data class MaterialRef(
    val rootKey: String,
    val documentIds: List<String>,
    val fingerprint: String? = null,
    val observedName: String? = null,
    val fingerprintLimit: Long? = null,
)

data class MaterialEntry(
    val ref: MaterialRef,
    val path: List<String>,
    val name: String,
    val mimeType: String,
    val category: MaterialCategory,
    val sessionId: String?,
    val size: Long?,
    val modifiedEpochMillis: Long?,
) {
    val directory: Boolean get() = mimeType == Document.MIME_TYPE_DIR
}

enum class MaterialOperation { READ, CREATE_FILE, CREATE_DIRECTORY, MODIFY, MOVE, RENAME, DELETE }

data class MaterialAction(
    val operation: MaterialOperation,
    val source: MaterialEntry,
    val destination: MaterialEntry? = null,
    val name: String? = null,
)

/**
 * Optional non-interactive policy recheck for one execution. The approval callback runs once
 * outside the write lock. This check may only read current policy and the approved action.
 */
class MaterialExecutionGuard(
    internal val check: suspend (MaterialAction) -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<MaterialExecutionGuard>
}

sealed interface MaterialResult<out T> {
    data class Success<T>(val value: T) : MaterialResult<T>
    data object NoDirectory : MaterialResult<Nothing>
    data object Denied : MaterialResult<Nothing>
    data object Unavailable : MaterialResult<Nothing>
    data object Conflict : MaterialResult<Nothing>
    data object TooLarge : MaterialResult<Nothing>
    data object Failed : MaterialResult<Nothing>
    /** A provider may have performed a mutation, but its result could not be verified. */
    data object Uncertain : MaterialResult<Nothing>
}

/** File access for the App and the host. Managed history is read through the archive service. */
interface MaterialFiles {
    suspend fun root(): MaterialResult<MaterialEntry>
    suspend fun list(parent: MaterialRef): MaterialResult<List<MaterialEntry>>
    suspend fun resolve(path: List<String>, maxBytes: Long = MATERIAL_FINGERPRINT_LIMIT): MaterialResult<MaterialEntry>
    suspend fun inspect(ref: MaterialRef, maxBytes: Long = MATERIAL_FINGERPRINT_LIMIT): MaterialResult<MaterialEntry>
    suspend fun <T> read(
        ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
        consume: suspend (InputStream) -> T,
    ): MaterialResult<T>
    suspend fun createDirectory(
        parent: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry>
    suspend fun createFile(
        parent: MaterialRef, name: String, mimeType: String, maxBytes: Long,
        authorize: suspend (MaterialAction) -> Boolean, write: suspend (OutputStream) -> Unit,
    ): MaterialResult<MaterialEntry>
    suspend fun modify(
        ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
        write: suspend (OutputStream) -> Unit,
    ): MaterialResult<MaterialEntry>
    suspend fun rename(
        ref: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry>
    suspend fun move(
        ref: MaterialRef, destination: MaterialRef, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry>
    suspend fun delete(ref: MaterialRef, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<Unit>
    suspend fun share(ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<MaterialShare>
    /** Opens one selected ordinary video through a short lived, read-only URI. */
    suspend fun openVideo(
        entry: MaterialEntry, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialShare> = MaterialResult.Unavailable
    suspend fun recoverPending(): MaterialResult<List<MaterialPendingChange>>
}

data class MaterialPendingChange(val id: String, val rootKey: String, val path: List<String>, val operation: MaterialOperation)

/** Explicit inspections stream at most this many bytes unless the caller supplies a larger budget. */
const val MATERIAL_FINGERPRINT_LIMIT: Long = 64L * 1024 * 1024

/**
 * On-demand access to the selected SAF tree. All paths are resolved through provider identities;
 * no URI is converted to a filesystem path. The authorization callback runs after inspection
 * and the identity and grant are checked again immediately before the operation.
 */
internal class MaterialDocumentStore(
    context: Context,
    private val resolver: ContentResolver,
    private val space: MediaSpaceStore,
    private val privateRoot: File,
) : MaterialFiles {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("material-folders-" + hash(privateRoot.absolutePath).take(24), Context.MODE_PRIVATE)
    private val operations = Mutex()
    private val staging = File(app.cacheDir, "material-staging")
    private val shares = MaterialShareStore(app)

    private data class Node(val id: String, val name: String, val mime: String, val size: Long?, val modified: Long?)
    private data class Managed(val category: MaterialCategory, val sessionId: String?)
    private class Problem(val result: MaterialResult<*>) : Exception()
    private class MutationUncertain : Exception()

    override suspend fun root(): MaterialResult<MaterialEntry> = attempt {
        val tree = tree()
        entry(tree, listOf(rootId(tree)), fingerprint = true)
    }

    override suspend fun list(parent: MaterialRef): MaterialResult<List<MaterialEntry>> = attempt {
        val tree = treeFor(parent)
        val nodes = chain(tree, parent.documentIds)
        if (nodes.last().mime != Document.MIME_TYPE_DIR) problem(MaterialResult.Conflict)
        if (parent.observedName != null && parent.observedName != nodes.last().name) problem(MaterialResult.Conflict)
        val children = children(tree, parent.documentIds.last())
        // Use one metadata snapshot for this listing. Individual documents still require
        // their own ancestry and attachment checks, and the next listing reads it again.
        val registry = managed(tree)
        val current = makeEntry(tree, parent.documentIds, nodes, fingerprint = false, registry = registry)
        if (!current.directory) problem(MaterialResult.Conflict)
        if (parent.observedName != null && parent.observedName != current.name) problem(MaterialResult.Conflict)
        children.map { child ->
            makeEntry(tree, parent.documentIds + child.id, nodes + child, fingerprint = false, registry = registry)
        }
    }

    /** Resolves an explicit logical path. Ambiguous names and path traversal are rejected. */
    override suspend fun resolve(path: List<String>, maxBytes: Long): MaterialResult<MaterialEntry> = attempt {
        if (path.any { !validName(it) }) problem(MaterialResult.Conflict)
        val tree = tree()
        var ids = listOf(rootId(tree))
        for (part in path) {
            val matches = children(tree, ids.last()).filter { it.name == part }
            if (matches.size != 1) problem(if (matches.isEmpty()) MaterialResult.Unavailable else MaterialResult.Conflict)
            ids = ids + matches.single().id
        }
        entry(tree, ids, fingerprint = true, maxBytes = maxBytes)
    }

    /** Streams a content fingerprint only when an operation or explicit inspection needs it. */
    override suspend fun inspect(ref: MaterialRef, maxBytes: Long): MaterialResult<MaterialEntry> = attempt {
        val result = entry(treeFor(ref), ref.documentIds, fingerprint = true, maxBytes = maxBytes)
        if (ref.fingerprint != null && (ref.fingerprint != result.ref.fingerprint ||
                ref.observedName != result.name)) problem(MaterialResult.Conflict)
        result
    }

    override suspend fun <T> read(
        ref: MaterialRef,
        maxBytes: Long,
        authorize: suspend (MaterialAction) -> Boolean,
        consume: suspend (InputStream) -> T,
    ): MaterialResult<T> = attempt {
        if (maxBytes < 0) problem(MaterialResult.Conflict)
        val tree = treeFor(ref)
        val source = checked(tree, ref, maxBytes)
        ordinary(source, directory = false)
        if (!authorize(MaterialAction(MaterialOperation.READ, source))) problem(MaterialResult.Denied)
        val current = checked(treeFor(ref), ref, maxBytes)
        ordinary(current, directory = false)
        executionAllowed(MaterialAction(MaterialOperation.READ, current))
        val temp = temporary()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val count = open(tree, source.ref.documentIds.last()).use { input ->
                temp.outputStream().use { output -> copy(input, output, maxBytes, digest) }
            }
            if (count > maxBytes || digest.digest().hex() != ref.fingerprint) problem(MaterialResult.Conflict)
            val latest = checked(treeFor(ref), ref, maxBytes)
            ordinary(latest, directory = false)
            executionAllowed(MaterialAction(MaterialOperation.READ, latest))
            temp.inputStream().use { consume(it) }
        } finally {
            temp.delete()
        }
    }

    override suspend fun share(
        ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialShare> {
        val inspected = inspect(ref, maxBytes)
        val entry = if (inspected is MaterialResult.Success) inspected.value else {
            @Suppress("UNCHECKED_CAST")
            return inspected as MaterialResult<MaterialShare>
        }
        if (entry.category.managed) return MaterialResult.Denied
        if (entry.directory) return MaterialResult.Conflict
        return shares.prepare(entry.name, entry.mimeType) { output ->
            read(ref, maxBytes, authorize) { input -> copy(input, output, maxBytes); Unit }
        }
    }

    override suspend fun openVideo(
        entry: MaterialEntry, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialShare> = attempt {
        val generation = MaterialVideoUris.generation()
        val selected = entry.copy(ref = entry.ref.copy(documentIds = entry.ref.documentIds.toList()), path = entry.path.toList())
        val current = videoCurrent(selected)
        val mime = materialVideoMimeType(current.mimeType, current.name) ?: problem(MaterialResult.Conflict)
        if (!authorize(MaterialAction(MaterialOperation.READ, current))) problem(MaterialResult.Denied)
        val guard = currentCoroutineContext()[MaterialExecutionGuard]
        val (descriptor, stamp) = videoDescriptor(selected, guard)
        descriptor.close()
        val share = MaterialVideoUris.issue(
            app, generation, MaterialVideoUris.Metadata(current.name, mime, current.size),
            validate = { videoCurrent(selected, guard); Unit },
            open = { videoDescriptor(selected, guard, stamp).first },
        ) ?: problem(MaterialResult.Unavailable)
        share
    }

    private suspend fun videoCurrent(
        selected: MaterialEntry, guard: MaterialExecutionGuard? = null,
    ): MaterialEntry {
        if (selected.ref.observedName != selected.name || selected.directory || selected.category.managed) {
            problem(MaterialResult.Denied)
        }
        val tree = treeFor(selected.ref)
        val current = entry(tree, selected.ref.documentIds, fingerprint = false)
        ordinary(current, directory = false)
        if (current.name != selected.name || current.path != selected.path || current.mimeType != selected.mimeType ||
            current.size != selected.size || current.modifiedEpochMillis != selected.modifiedEpochMillis ||
            current.category != selected.category || current.sessionId != selected.sessionId ||
            materialVideoMimeType(current.mimeType, current.name) == null) problem(MaterialResult.Conflict)
        guard?.let { if (!it.check(MaterialAction(MaterialOperation.READ, current))) problem(MaterialResult.Denied) }
        return current
    }

    private suspend fun videoDescriptor(
        selected: MaterialEntry, guard: MaterialExecutionGuard?, expectedStamp: MaterialVideoStamp? = null,
    ): Pair<ParcelFileDescriptor, MaterialVideoStamp> {
        videoCurrent(selected, guard)
        val tree = treeFor(selected.ref)
        val descriptor = resolver.openFileDescriptor(doc(tree, selected.ref.documentIds.last()), "r")
            ?: problem(MaterialResult.Unavailable)
        try {
            val version = materialVideoVersion(descriptor)
            if (expectedStamp != null && version != expectedStamp.version) problem(MaterialResult.Conflict)
            selected.ref.fingerprint?.let { expected ->
                val limit = selected.ref.fingerprintLimit ?: MATERIAL_FINGERPRINT_LIMIT
                if (descriptor.statSize > limit) problem(MaterialResult.TooLarge)
                if (materialVideoContentFingerprint(descriptor, limit) != expected) problem(MaterialResult.Conflict)
            }
            val fingerprint = materialVideoFingerprint(descriptor)
            if (expectedStamp != null && fingerprint != expectedStamp.sample) problem(MaterialResult.Conflict)
            videoCurrent(selected, guard)
            if (materialVideoVersion(descriptor) != version) problem(MaterialResult.Conflict)
            return descriptor to MaterialVideoStamp(version, fingerprint)
        } catch (failure: Throwable) {
            descriptor.close()
            throw failure
        }
    }

    override suspend fun createDirectory(
        parent: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry> = create(parent, name, Document.MIME_TYPE_DIR, null, 0, authorize)

    override suspend fun createFile(
        parent: MaterialRef, name: String, mimeType: String, maxBytes: Long,
        authorize: suspend (MaterialAction) -> Boolean, write: suspend (OutputStream) -> Unit,
    ): MaterialResult<MaterialEntry> = create(parent, name, mimeType, write, maxBytes, authorize)

    private suspend fun create(
        parent: MaterialRef, name: String, mime: String, write: (suspend (OutputStream) -> Unit)?,
        maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry> = attempt {
        if (!validName(name) || maxBytes < 0 || mime.isBlank() || (write == null) != (mime == Document.MIME_TYPE_DIR)) {
            problem(MaterialResult.Conflict)
        }
        val directory = checked(treeFor(parent, write = true), parent)
        ordinary(directory, directory = true)
        val action = if (write == null) MaterialOperation.CREATE_DIRECTORY else MaterialOperation.CREATE_FILE
        if (!authorize(MaterialAction(action, directory, name = name))) problem(MaterialResult.Denied)
        val temp = if (write != null) stage(maxBytes, write) else null
        try {
            operations.withLock {
                val tree = treeFor(parent, write = true)
                val current = checked(treeFor(parent, write = true), parent)
                ordinary(current, directory = true)
                val before = children(tree, parent.documentIds.last())
                if (before.any { it.name == name }) problem(MaterialResult.Conflict)
                executionAllowed(MaterialAction(action, current, name = name))
                val uri = mutate { DocumentsContract.createDocument(resolver, doc(tree, parent.documentIds.last()), mime, name) }
                val id = DocumentsContract.getDocumentId(uri)
                if (before.any { it.id == id }) throw MutationUncertain()
                try {
                    if (children(tree, parent.documentIds.last()).none { it.id == id }) throw MutationUncertain()
                    val created = entry(tree, parent.documentIds + id, fingerprint = false)
                    if (created.name != name || created.mimeType != mime || created.category.managed) throw MutationUncertain()
                    if (temp != null) {
                        requireCurrent(tree, write = true)
                        executionAllowed(MaterialAction(action, current, name = name))
                        resolver.openOutputStream(doc(tree, id), "wt")?.use { out ->
                            temp.inputStream().use { input -> copy(input, out, maxBytes) }
                        } ?: throw IOException("Document output unavailable")
                        val result = entry(tree, parent.documentIds + id, fingerprint = true, maxBytes = maxBytes)
                        if (result.ref.fingerprint != fileHash(temp)) throw MutationUncertain()
                        result
                    } else created
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) { cleanupCreated(tree, parent.documentIds, id, name, temp) }
                    throw cancelled
                } catch (failure: Problem) {
                    val restored = withContext(NonCancellable) { cleanupCreated(tree, parent.documentIds, id, name, temp) }
                    if (failure.result == MaterialResult.Denied && restored) throw failure
                    throw MutationUncertain()
                } catch (_: Exception) {
                    withContext(NonCancellable) { cleanupCreated(tree, parent.documentIds, id, name, temp) }
                    throw MutationUncertain()
                }
            }
        } finally {
            temp?.delete()
        }
    }

    override suspend fun modify(
        ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
        write: suspend (OutputStream) -> Unit,
    ): MaterialResult<MaterialEntry> = attempt {
        val source = checked(treeFor(ref, write = true), ref)
        ordinary(source, directory = false)
        if (ref.documentIds.size < 2) problem(MaterialResult.Denied)
        if (!authorize(MaterialAction(MaterialOperation.MODIFY, source))) problem(MaterialResult.Denied)
        val temp = stage(maxBytes, write)
        try {
            operations.withLock {
                val tree = treeFor(ref, write = true)
                val current = checked(treeFor(ref, write = true), ref)
                ordinary(current, directory = false)
                executionAllowed(MaterialAction(MaterialOperation.MODIFY, current))
                replaceSafely(tree, current, temp, maxBytes)
            }
        } finally { temp.delete() }
    }

    override suspend fun rename(
        ref: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry> = attempt {
        if (!validName(name)) problem(MaterialResult.Conflict)
        val tree = treeFor(ref, write = true)
        val source = checked(tree, ref)
        ordinary(source)
        if (ref.documentIds.size < 2) problem(MaterialResult.Denied)
        protectDescendants(tree, source)
        if (!authorize(MaterialAction(MaterialOperation.RENAME, source, name = name))) problem(MaterialResult.Denied)
        operations.withLock {
            val current = checked(treeFor(ref, write = true), ref)
            ordinary(current)
            protectDescendants(tree, current)
            val parent = ref.documentIds.dropLast(1)
            if (children(tree, parent.last()).any { it.name == name && it.id != ref.documentIds.last() }) {
                problem(MaterialResult.Conflict)
            }
            executionAllowed(MaterialAction(MaterialOperation.RENAME, current, name = name))
            val uri = mutate { DocumentsContract.renameDocument(resolver, doc(tree, ref.documentIds.last()), name) }
            verifyMoved(tree, parent, source, uri, name)
        }
    }

    override suspend fun move(
        ref: MaterialRef, destination: MaterialRef, authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry> = attempt {
        val tree = treeFor(ref, write = true)
        val source = checked(tree, ref)
        val target = checked(treeFor(destination, write = true), destination)
        ordinary(source)
        ordinary(target, directory = true)
        if (ref.documentIds.size < 2 || ref.documentIds.last() in destination.documentIds ||
            ref.documentIds.dropLast(1) == destination.documentIds) problem(MaterialResult.Conflict)
        protectDescendants(tree, source)
        if (!authorize(MaterialAction(MaterialOperation.MOVE, source, target))) problem(MaterialResult.Denied)
        operations.withLock {
            val current = checked(treeFor(ref, write = true), ref)
            val currentTarget = checked(treeFor(destination, write = true), destination)
            ordinary(current)
            ordinary(currentTarget, directory = true)
            protectDescendants(tree, current)
            if (children(tree, destination.documentIds.last()).any { it.name == source.name }) problem(MaterialResult.Conflict)
            executionAllowed(MaterialAction(MaterialOperation.MOVE, current, currentTarget))
            val uri = mutate { DocumentsContract.moveDocument(
                resolver, doc(tree, ref.documentIds.last()), doc(tree, ref.documentIds[ref.documentIds.lastIndex - 1]),
                doc(tree, destination.documentIds.last()),
            ) }
            verifyMoved(tree, destination.documentIds, source, uri, source.name)
        }
    }

    override suspend fun delete(ref: MaterialRef, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<Unit> = attempt {
        val tree = treeFor(ref, write = true)
        val source = checked(tree, ref)
        ordinary(source)
        if (ref.documentIds.size < 2) problem(MaterialResult.Denied)
        if (source.directory && children(tree, ref.documentIds.last()).isNotEmpty()) problem(MaterialResult.Conflict)
        protectDescendants(tree, source)
        if (!authorize(MaterialAction(MaterialOperation.DELETE, source))) problem(MaterialResult.Denied)
        operations.withLock {
            val current = checked(treeFor(ref, write = true), ref)
            ordinary(current)
            protectDescendants(tree, current)
            if (source.directory && children(tree, ref.documentIds.last()).isNotEmpty()) problem(MaterialResult.Conflict)
            executionAllowed(MaterialAction(MaterialOperation.DELETE, current))
            if (!mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(tree, ref.documentIds.last())) }) throw MutationUncertain()
            try {
                if (children(tree, ref.documentIds[ref.documentIds.lastIndex - 1]).any { it.id == ref.documentIds.last() }) {
                    throw MutationUncertain()
                }
            } catch (_: Exception) { throw MutationUncertain() }
            Unit
        }
    }

    /** Retries only journaled replacements whose exact identities and contents still match. */
    override suspend fun recoverPending(): MaterialResult<List<MaterialPendingChange>> = attempt {
        operations.withLock {
            val journals = prefs.all.filterKeys { it.startsWith("pending/") }.mapNotNull { (key, value) ->
                (value as? String)?.let { decodeJournal(key.removePrefix("pending/"), it) }
            }
            for (journal in journals) {
                currentCoroutineContext().ensureActive()
                if (space.isCurrentTreeAuthorized(journal.tree, write = true)) recover(journal)
            }
            prefs.all.filterKeys { it.startsWith("pending/") }.mapNotNull { (key, value) ->
                val j = (value as? String)?.let { decodeJournal(key.removePrefix("pending/"), it) } ?: return@mapNotNull null
                MaterialPendingChange(j.id, hash(j.tree.toString()), j.parentNames, MaterialOperation.MODIFY)
            }
        }
    }

    private data class Journal(
        val id: String, val tree: Uri, val parents: List<String>, val parentNames: List<String>,
        val originalId: String, val originalName: String, val originalHash: String, val originalLimit: Long,
        val temporaryId: String, val temporaryName: String, val replacementHash: String, val replacementLimit: Long,
        val backupName: String, val backupId: String? = null, val replacementId: String? = null,
    )

    /**
     * SAF has no atomic replace operation. Keep the original intact until a verified replacement
     * exists, journal each rename, and retain the backup whenever its identity is uncertain.
     */
    private suspend fun replaceSafely(tree: Uri, source: MaterialEntry, staged: File, maxBytes: Long): MaterialEntry {
        val parent = source.ref.documentIds.dropLast(1)
        val before = children(tree, parent.last())
        val token = java.util.UUID.randomUUID().toString()
        val temporaryName = "elymbot-" + token + ".tmp"
        val backupName = "elymbot-" + token + ".bak"
        if (before.any { it.name == temporaryName || it.name == backupName }) problem(MaterialResult.Conflict)
        executionAllowed(MaterialAction(MaterialOperation.MODIFY, source))
        val created = mutate {
            DocumentsContract.createDocument(resolver, doc(tree, parent.last()), source.mimeType, temporaryName)
        }
        val tempId = DocumentsContract.getDocumentId(created)
        if (before.any { it.id == tempId }) throw MutationUncertain()
        var journal: Journal? = null
        try {
            val temp = entry(tree, parent + tempId, fingerprint = false)
            if (temp.name != temporaryName || temp.category.managed) throw MutationUncertain()
            requireCurrent(tree, write = true)
            executionAllowed(MaterialAction(MaterialOperation.MODIFY, source))
            resolver.openOutputStream(doc(tree, tempId), "wt")?.use { output ->
                staged.inputStream().use { input -> copy(input, output, maxBytes) }
            } ?: throw IOException("Document output unavailable")
            val newHash = fileHash(staged)
            val verified = entry(tree, parent + tempId, fingerprint = true, maxBytes = maxBytes)
            if (verified.ref.fingerprint != newHash || verified.name != temporaryName || verified.category.managed) {
                throw MutationUncertain()
            }
            ordinary(checked(treeFor(source.ref, write = true), source.ref), directory = false)
            executionAllowed(MaterialAction(MaterialOperation.MODIFY, source))
            journal = Journal(
                token, tree, parent, source.path.dropLast(1), source.ref.documentIds.last(), source.name,
                requireNotNull(source.ref.fingerprint), source.ref.fingerprintLimit ?: MATERIAL_FINGERPRINT_LIMIT,
                tempId, temporaryName, newHash, maxBytes, backupName,
            )
            save(journal)
            val backup = mutate { DocumentsContract.renameDocument(resolver, doc(tree, source.ref.documentIds.last()), backupName) }
            journal = journal.copy(backupId = DocumentsContract.getDocumentId(backup))
            save(journal)
            if (!matches(journal, journal.backupId, backupName, journal.originalHash, journal.originalLimit)) throw MutationUncertain()
            executionAllowed(MaterialAction(MaterialOperation.MODIFY, source))
            val replacement = mutate { DocumentsContract.renameDocument(resolver, doc(tree, tempId), source.name) }
            journal = journal.copy(replacementId = DocumentsContract.getDocumentId(replacement))
            save(journal)
            if (!matches(journal, journal.replacementId, source.name, newHash, maxBytes)) throw MutationUncertain()
            val result = entry(tree, parent + requireNotNull(journal.replacementId), fingerprint = true, maxBytes = maxBytes)
            if (!matches(journal, journal.backupId, backupName, journal.originalHash, journal.originalLimit) ||
                !mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(tree, requireNotNull(journal.backupId))) }) {
                throw MutationUncertain()
            }
            forget(journal)
            return result
        } catch (failure: Throwable) {
            val restored = withContext(NonCancellable) {
                val saved = journal
                if (saved != null) recover(saved)
                else cleanupCreated(tree, parent, tempId, temporaryName, staged)
            }
            if (failure is CancellationException) throw failure
            if (failure is Problem && failure.result == MaterialResult.Denied && restored) throw failure
            throw MutationUncertain()
        }
    }

    /** True only when the original is verified restored and the temporary document is gone. */
    private suspend fun recover(j: Journal): Boolean {
        if (!space.isCurrentTreeAuthorized(j.tree, write = true)) return false
        return try {
            if (matches(j, j.replacementId ?: j.temporaryId, j.originalName, j.replacementHash, j.replacementLimit)) {
                if (matches(j, j.backupId, j.backupName, j.originalHash, j.originalLimit)) {
                    if (!mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(j.tree, requireNotNull(j.backupId))) }) return false
                }
                forget(j)
                return false
            }
            if (matches(j, j.originalId, j.originalName, j.originalHash, j.originalLimit)) {
                if (children(j.tree, j.parents.last()).any { it.id == j.temporaryId }) {
                    if (!matches(j, j.temporaryId, j.temporaryName, j.replacementHash, j.replacementLimit) ||
                        !mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(j.tree, j.temporaryId)) }) return false
                }
                if (children(j.tree, j.parents.last()).any { it.id == j.temporaryId }) return false
                forget(j)
                return true
            }
            val backupId = j.backupId ?: j.originalId
            if (!matches(j, backupId, j.backupName, j.originalHash, j.originalLimit) ||
                children(j.tree, j.parents.last()).any { it.name == j.originalName }) return false
            val restored = mutate { DocumentsContract.renameDocument(resolver, doc(j.tree, backupId), j.originalName) }
            if (!matches(j, DocumentsContract.getDocumentId(restored), j.originalName, j.originalHash, j.originalLimit)) return false
            if (children(j.tree, j.parents.last()).any { it.id == j.temporaryId }) {
                if (!matches(j, j.temporaryId, j.temporaryName, j.replacementHash, j.replacementLimit) ||
                    !mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(j.tree, j.temporaryId)) }) return false
            }
            if (children(j.tree, j.parents.last()).any { it.id == j.temporaryId }) return false
            forget(j)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the journal and every unverified document for a later recovery attempt.
            false
        }
    }

    private suspend fun matches(j: Journal, id: String?, name: String, digest: String, limit: Long): Boolean {
        if (id == null || !space.isCurrentTreeAuthorized(j.tree, write = true)) return false
        return try {
            if (children(j.tree, j.parents.last()).none { it.id == id && it.name == name }) return false
            val current = entry(j.tree, j.parents + id, fingerprint = true, maxBytes = limit)
            !current.category.managed && current.ref.fingerprint == digest
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
    }

    private suspend fun cleanupCreated(tree: Uri, parents: List<String>, id: String, name: String, staged: File?): Boolean {
        if (!space.isCurrentTreeAuthorized(tree, write = true)) return false
        try {
            val child = children(tree, parents.last()).singleOrNull { it.id == id && it.name == name } ?: return false
            if (entry(tree, parents + id, fingerprint = false).category.managed) return false
            if (child.mime == Document.MIME_TYPE_DIR) {
                if (children(tree, id).isNotEmpty()) return false
            } else {
                if (staged == null) return false
                val matchesPrefix = open(tree, id).use { actual ->
                    staged.inputStream().use { expected ->
                        val context = currentCoroutineContext()
                        val actualBuffer = actual.buffered()
                        val expectedBuffer = expected.buffered()
                        var count = 0L
                        var same = true
                        while (same) {
                            context.ensureActive()
                            val byte = actualBuffer.read()
                            if (byte < 0) break
                            if (count >= staged.length() || expectedBuffer.read() != byte) same = false
                            count++
                        }
                        same
                    }
                }
                if (!matchesPrefix) return false
            }
            requireCurrent(tree, write = true)
            return mutateBoolean { DocumentsContract.deleteDocument(resolver, doc(tree, id)) } &&
                children(tree, parents.last()).none { it.id == id }
        } catch (_: Exception) { return false /* Preserve an unverified document. */ }
    }

    private fun save(j: Journal) {
        val value = JSONObject().put("tree", j.tree.toString()).put("parents", JSONArray(j.parents))
            .put("parentNames", JSONArray(j.parentNames)).put("originalId", j.originalId)
            .put("originalName", j.originalName).put("originalHash", j.originalHash).put("originalLimit", j.originalLimit)
            .put("temporaryId", j.temporaryId).put("temporaryName", j.temporaryName)
            .put("replacementHash", j.replacementHash).put("replacementLimit", j.replacementLimit)
            .put("backupName", j.backupName).put("backupId", j.backupId).put("replacementId", j.replacementId)
        if (!prefs.edit().putString("pending/" + j.id, value.toString()).commit()) throw MutationUncertain()
    }

    private fun decodeJournal(id: String, value: String): Journal? = try {
        val json = JSONObject(value)
        fun strings(key: String): List<String> = json.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
        Journal(id, Uri.parse(json.getString("tree")), strings("parents"), strings("parentNames"),
            json.getString("originalId"), json.getString("originalName"), json.getString("originalHash"), json.getLong("originalLimit"),
            json.getString("temporaryId"), json.getString("temporaryName"), json.getString("replacementHash"),
            json.getLong("replacementLimit"), json.getString("backupName"),
            json.optString("backupId").ifBlank { null }, json.optString("replacementId").ifBlank { null })
    } catch (_: Exception) { null }

    private fun forget(j: Journal) {
        if (!prefs.edit().remove("pending/" + j.id).commit()) throw MutationUncertain()
    }

    private inline fun mutate(block: () -> Uri?): Uri = try {
        block() ?: throw MutationUncertain()
    } catch (_: Exception) { throw MutationUncertain() }

    private inline fun mutateBoolean(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: Exception) { throw MutationUncertain() }

    /** Creates only app-owned folders. Existing same-name user folders are never adopted. */
    internal suspend fun managedDirectory(tree: Uri, category: MaterialCategory, session: String? = null): List<String> =
        withContext(Dispatchers.IO) { operations.withLock {
            require(category != MaterialCategory.USER_FILE)
            requireCurrent(tree, write = true)
            val root = rootId(tree)
            val rootKey = hash(tree.toString())
            val categoryKey = "active/" + rootKey + "/" + category.name
            val folder = managedFolder(tree, listOf(root), categoryKey, categoryName(category), category, null)
            if (session == null) return@withLock listOf(root, folder)
            val key = categoryKey + "/" + hash(session)
            val name = if (session == "main") "main" else "session-" + hash(session).take(16)
            val child = managedFolder(tree, listOf(root, folder), key, name, category, session)
            listOf(root, folder, child)
        } }

    internal fun existingManagedDirectory(tree: Uri, category: MaterialCategory, session: String): List<String>? {
        if (!space.isCurrentTreeAuthorized(tree)) return null
        val key = "active/" + hash(tree.toString()) + "/" + category.name
        val folder = prefs.getString(key, null) ?: return null
        val child = prefs.getString(key + "/" + hash(session), null) ?: return null
        val root = rootId(tree)
        return try {
            if (children(tree, root).any { it.id == folder && it.mime == Document.MIME_TYPE_DIR } &&
                children(tree, folder).any { it.id == child && it.mime == Document.MIME_TYPE_DIR }) listOf(root, folder, child)
            else null
        } catch (_: Exception) { null }
    }

    /** Only the attachment owner may invoke this after verifying its stored original identity. */
    internal suspend fun moveAttachment(source: MaterialEntry, destination: MaterialRef): MaterialResult<MaterialEntry> = attempt {
        operations.withLock {
            val tree = treeFor(source.ref, write = true)
            val current = checked(tree, source.ref)
            val target = checked(treeFor(destination, write = true), destination)
            if (current.category.managed && current.category != MaterialCategory.ATTACHMENT || current.directory) problem(MaterialResult.Denied)
            ordinary(target, directory = true)
            if (current.ref.documentIds.dropLast(1) == destination.documentIds ||
                children(tree, destination.documentIds.last()).any { it.name == current.name }) problem(MaterialResult.Conflict)
            val uri = mutate {
                DocumentsContract.moveDocument(resolver, doc(tree, current.ref.documentIds.last()),
                    doc(tree, current.ref.documentIds[current.ref.documentIds.lastIndex - 1]), doc(tree, destination.documentIds.last()))
            }
            verifyMoved(tree, destination.documentIds, current, uri, current.name, allowAttachment = true)
        }
    }

    private fun managedFolder(
        tree: Uri, parent: List<String>, key: String, name: String, category: MaterialCategory, session: String?,
    ): String {
        val old = prefs.getString(key, null)
        val before = children(tree, parent.last())
        if (old != null && before.any { it.id == old && it.mime == Document.MIME_TYPE_DIR }) return old
        requireCurrent(tree, write = true)
        val uri = DocumentsContract.createDocument(resolver, doc(tree, parent.last()), Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Managed directory creation failed")
        val id = DocumentsContract.getDocumentId(uri)
        if (before.any { it.id == id } || children(tree, parent.last()).none { it.id == id && it.mime == Document.MIME_TYPE_DIR }) {
            throw IOException("Managed directory identity could not be verified")
        }
        val rootKey = hash(tree.toString())
        val metadata = JSONObject().put("id", id).put("category", category.name).put("session", session).toString()
        if (!prefs.edit().putString(key, id).putString("protected/" + rootKey + "/" + hash(id), metadata).commit()) {
            throw IOException("Managed directory identity could not be stored")
        }
        return id
    }

    private suspend fun checked(tree: Uri, ref: MaterialRef, maxBytes: Long = Long.MAX_VALUE): MaterialEntry {
        if (ref.fingerprint == null || ref.observedName == null) problem(MaterialResult.Conflict)
        val result = entry(tree, ref.documentIds, fingerprint = true,
            maxBytes = minOf(maxBytes, ref.fingerprintLimit ?: MATERIAL_FINGERPRINT_LIMIT))
        if (ref.fingerprint != result.ref.fingerprint || ref.observedName != result.name) problem(MaterialResult.Conflict)
        return result
    }

    private fun ordinary(entry: MaterialEntry, directory: Boolean? = null) {
        if (entry.category.managed) problem(MaterialResult.Denied)
        if (directory != null && entry.directory != directory) problem(MaterialResult.Conflict)
    }

    private suspend fun executionAllowed(action: MaterialAction) {
        val guard = currentCoroutineContext()[MaterialExecutionGuard] ?: return
        if (!guard.check(action)) problem(MaterialResult.Denied)
    }

    private fun protectDescendants(tree: Uri, source: MaterialEntry) {
        if (!source.directory) return
        val id = source.ref.documentIds.last()
        val protectedIds = managed(tree).filter { it.second.category.managed }.map { it.first } + space.attachmentDocuments(tree)
        for (managedId in protectedIds) {
            if (managedId == id || descendant(tree, id, managedId)) problem(MaterialResult.Denied)
        }
    }

    private suspend fun verifyMoved(
        tree: Uri, parent: List<String>, source: MaterialEntry, uri: Uri, name: String, allowAttachment: Boolean = false,
    ): MaterialEntry {
        try {
            requireCurrent(tree, write = true)
            val id = DocumentsContract.getDocumentId(uri)
            val result = entry(tree, parent + id, fingerprint = true,
                maxBytes = source.ref.fingerprintLimit ?: MATERIAL_FINGERPRINT_LIMIT)
            if (result.name != name || result.mimeType != source.mimeType ||
                result.category.managed && !(allowAttachment && result.category == MaterialCategory.ATTACHMENT) ||
                (!source.directory && result.ref.fingerprint != source.ref.fingerprint)) throw MutationUncertain()
            return result
        } catch (_: Exception) { throw MutationUncertain() }
    }

    private fun tree(write: Boolean = false): Uri =
        space.currentTreeForAccess(write) ?: problem(
            if (space.selectedTree() == null) MaterialResult.NoDirectory else MaterialResult.Unavailable,
        )

    private fun treeFor(ref: MaterialRef, write: Boolean = false): Uri = tree(write).also {
        if (ref.rootKey != hash(it.toString()) || ref.documentIds.firstOrNull() != rootId(it) ||
            ref.documentIds.size > 64 || ref.documentIds.distinct().size != ref.documentIds.size) problem(MaterialResult.Conflict)
    }

    private fun requireCurrent(tree: Uri, write: Boolean = false) {
        if (!space.isCurrentTreeAuthorized(tree, write)) problem(MaterialResult.Unavailable)
    }

    private fun chain(tree: Uri, ids: List<String>): List<Node> {
        requireCurrent(tree)
        if (ids.isEmpty() || ids.first() != rootId(tree) || ids.size > 64 || ids.distinct().size != ids.size) {
            problem(MaterialResult.Conflict)
        }
        val nodes = mutableListOf(node(tree, ids.first()) ?: problem(MaterialResult.Unavailable))
        for (index in 1 until ids.size) {
            val child = children(tree, ids[index - 1]).singleOrNull { it.id == ids[index] }
                ?: problem(MaterialResult.Unavailable)
            nodes.add(child)
        }
        return nodes
    }

    private suspend fun entry(
        tree: Uri, ids: List<String>, fingerprint: Boolean, maxBytes: Long = MATERIAL_FINGERPRINT_LIMIT,
    ): MaterialEntry = makeEntry(tree, ids, chain(tree, ids), fingerprint, maxBytes)

    private suspend fun makeEntry(
        tree: Uri, ids: List<String>, nodes: List<Node>, fingerprint: Boolean,
        maxBytes: Long = MATERIAL_FINGERPRINT_LIMIT,
        registry: List<Pair<String, Managed>> = managed(tree),
    ): MaterialEntry {
        val last = nodes.last()
        // A provider may expose one ID through multiple parents. Only an exact registered
        // identity can establish a session owner. Conflicting owners remain protected.
        val direct = ids.asReversed().mapNotNull { id -> registry.firstOrNull { it.first == id }?.second }
        val exact = registry.firstOrNull { it.first == last.id }?.second
        val owners = space.registeredAttachment(tree, last.id)
        val categories = mutableSetOf<MaterialCategory>()
        direct.filter { it.category.managed }.forEach { categories.add(it.category) }
        registry.filter { it.second.sessionId == null && it.second.category.managed }.forEach { (id, item) ->
            if (id in ids || descendant(tree, id, last.id)) categories.add(item.category)
        }
        if (owners.isNotEmpty()) categories.add(MaterialCategory.ATTACHMENT)
        val classification = if (categories.isNotEmpty()) {
            val sessionOwners = (direct.mapNotNull { it.sessionId } + listOfNotNull(exact?.sessionId) + owners).toSet()
            val owner = if (categories.size == 1 && sessionOwners.size == 1 &&
                (exact?.sessionId != null || owners.size == 1)) sessionOwners.single() else null
            Managed(categories.first(), owner)
        } else direct.firstOrNull()
        val category = classification?.category ?: MaterialCategory.USER_FILE
        if (maxBytes < 0 || fingerprint && last.mime != Document.MIME_TYPE_DIR && (last.size ?: 0) > maxBytes) {
            problem(MaterialResult.TooLarge)
        }
        val digest = if (!fingerprint) null else if (last.mime == Document.MIME_TYPE_DIR) {
            hash(last.id + "\u0000" + last.name)
        } else open(tree, last.id).use { input -> streamHash(input, maxBytes) }
        requireCurrent(tree)
        return MaterialEntry(
            MaterialRef(hash(tree.toString()), ids.toList(), digest, last.name, if (fingerprint) maxBytes else null),
            nodes.drop(1).map { it.name }, last.name, last.mime, category, classification?.sessionId, last.size, last.modified,
        )
    }

    private fun managed(tree: Uri): List<Pair<String, Managed>> =
        prefs.all.filterKeys { it.startsWith("protected/" + hash(tree.toString()) + "/") }.values
            .filterIsInstance<String>().mapNotNull { value ->
                try {
                    val json = JSONObject(value)
                    json.getString("id") to Managed(MaterialCategory.valueOf(json.getString("category")), json.optString("session").ifBlank { null })
                } catch (_: Exception) { null }
            }

    /** Registers only a verified document created by the archive publisher. */
    internal fun registerManagedFile(tree: Uri, parents: List<String>, id: String, category: MaterialCategory, session: String): Boolean {
        if (!category.managed || !space.isCurrentTreeAuthorized(tree, write = true)) return false
        return try {
            val expected = existingManagedDirectory(tree, category, session) ?: return false
            if (parents != expected || children(tree, parents.last()).none { it.id == id }) return false
            val metadata = JSONObject().put("id", id).put("category", category.name).put("session", session).put("file", true)
            prefs.edit().putString("protected/" + hash(tree.toString()) + "/" + hash(id), metadata.toString()).commit()
        } catch (_: Exception) { false }
    }

    internal fun unregisterManagedFile(tree: Uri, id: String) {
        val key = "protected/" + hash(tree.toString()) + "/" + hash(id)
        val json = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        if (json.optBoolean("file")) prefs.edit().remove(key).commit()
    }

    private fun descendant(tree: Uri, parent: String, child: String): Boolean {
        if (parent == child) return true
        return try {
            DocumentsContract.isChildDocument(resolver, doc(tree, parent), doc(tree, child))
        } catch (_: Exception) {
            // A provider that cannot verify ancestry cannot safely classify an alias.
            problem(MaterialResult.Unavailable)
        }
    }

    private fun children(tree: Uri, parent: String): List<Node> {
        requireCurrent(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val result = resolver.query(uri, COLUMNS, null, null, null)?.use { cursor ->
            buildList<Node> { while (cursor.moveToNext()) add(cursor.node()) }
        } ?: problem(MaterialResult.Unavailable)
        requireCurrent(tree)
        return result
    }

    private fun node(tree: Uri, id: String): Node? =
        resolver.query(doc(tree, id), COLUMNS, null, null, null)?.use { if (it.moveToFirst()) it.node() else null }

    private fun android.database.Cursor.node(): Node = Node(
        getString(0), getString(1).orEmpty(), getString(2).orEmpty(),
        if (isNull(3)) null else getLong(3), if (isNull(4)) null else getLong(4),
    )

    private fun doc(tree: Uri, id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private fun rootId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)
    private fun open(tree: Uri, id: String): InputStream =
        resolver.openInputStream(doc(tree, id)) ?: throw IOException("Document input unavailable")

    private fun temporary(): File {
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("Staging unavailable")
        return File(staging, java.util.UUID.randomUUID().toString() + ".tmp")
    }

    private suspend fun stage(maxBytes: Long, write: suspend (OutputStream) -> Unit): File {
        if (maxBytes < 0) problem(MaterialResult.Conflict)
        val file = temporary()
        try {
            file.outputStream().use { raw ->
                val bounded = object : java.io.FilterOutputStream(raw) {
                    var count = 0L
                    override fun write(value: Int) {
                        if (count >= maxBytes) problem(MaterialResult.TooLarge)
                        out.write(value); count++
                    }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (length < 0 || count > maxBytes - length) problem(MaterialResult.TooLarge)
                        out.write(bytes, offset, length); count += length
                    }
                }
                write(bounded)
                bounded.flush()
            }
            currentCoroutineContext().ensureActive()
            return file
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    private suspend fun copy(input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null): Long {
        val context = currentCoroutineContext()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            context.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            if (count > limit - read) problem(MaterialResult.TooLarge)
            output.write(buffer, 0, read)
            digest?.update(buffer, 0, read)
            count += read
        }
        return count
    }

    private suspend fun streamHash(input: InputStream, limit: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val context = currentCoroutineContext()
        val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            context.ensureActive()
            val read = input.read(bytes)
            if (read < 0) break
            if (read > 0) {
                if (count > limit - read) problem(MaterialResult.TooLarge)
                digest.update(bytes, 0, read)
                count += read
            }
        }
        return digest.digest().hex()
    }

    private suspend fun fileHash(file: File): String = file.inputStream().use { streamHash(it, file.length()) }
    private fun validName(name: String): Boolean = name.isNotBlank() && name != "." && name != ".." &&
        name.length <= 120 && name.none { it == '/' || it == '\\' || it.isISOControl() }
    private fun categoryName(category: MaterialCategory): String = when (category) {
        MaterialCategory.WORKSPACE -> "工作区"
        MaterialCategory.CHAT -> "聊天记录"
        MaterialCategory.SUMMARY -> "摘要"
        MaterialCategory.CHECKPOINT -> "检查点"
        MaterialCategory.TOOL_RESULT -> "工具结果"
        MaterialCategory.ATTACHMENT -> "附件"
        MaterialCategory.USER_FILE -> error("User files have no managed folder")
    }

    private fun problem(result: MaterialResult<*>): Nothing = throw Problem(result)

    private suspend fun <T> attempt(block: suspend () -> T): MaterialResult<T> = withContext(Dispatchers.IO) {
        try {
            MaterialResult.Success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Problem) {
            @Suppress("UNCHECKED_CAST")
            (problem.result as MaterialResult<T>)
        } catch (_: MutationUncertain) {
            MaterialResult.Uncertain
        } catch (_: SecurityException) {
            MaterialResult.Unavailable
        } catch (_: Exception) {
            MaterialResult.Failed
        }
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
        fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).hex()
        fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
