package com.elymbot.android.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Derived, one-way JSONL copies. No external document is ever read back into session history. */
internal class ManagedMaterialCopies(
    context: android.content.Context,
    private val resolver: ContentResolver,
    private val space: MediaSpaceStore,
    private val privateRoot: File,
) {
    private val documents get() = space.documents
    private val prefs = context.applicationContext.getSharedPreferences(
        "material-copies-" + hash(privateRoot.absolutePath).take(24), android.content.Context.MODE_PRIVATE,
    )
    private val lock = Mutex()

    private data class Copy(
        val tree: Uri, val session: String, val category: MaterialCategory, val parents: List<String>, val id: String, val name: String,
        val digest: String, val size: Long, val sourceLength: Long, val pending: Boolean = false,
    ) {
        fun encode(): String = JSONObject().put("tree", tree.toString()).put("session", session).put("category", category.name)
            .put("parents", JSONArray(parents))
            .put("id", id).put("name", name).put("digest", digest).put("size", size)
            .put("sourceLength", sourceLength).put("pending", pending).toString()
    }

    /** Returns false when a fresh snapshot is needed. The caller serializes changes per session. */
    suspend fun append(tree: Uri, category: MaterialCategory, session: String, lines: List<Pair<Long, String>>): Boolean =
        withContext(Dispatchers.IO) { lock.withLock {
            val key = key(tree, category, session)
            val copy = get(key) ?: return@withLock false
            if (copy.pending || !space.isCurrentTreeAuthorized(tree, write = true)) return@withLock false
            val remaining = lines.filter { it.first > copy.sourceLength }
            if (remaining.isEmpty()) return@withLock true
            val sourceLength = remaining.maxOf { it.first }
            val bytes = remaining.joinToString("") { it.second + "\n" }.toByteArray(Charsets.UTF_8)
            try {
                // Full verification is necessary even when size, time and the tail are unchanged.
                val digest = verifiedDigest(copy) ?: return@withLock false
                digest.update(bytes)
                val expected = digest.digest().hex()
                if (!put(key, copy.copy(pending = true))) return@withLock false
                check(space.isCurrentTreeAuthorized(tree, write = true))
                resolver.openOutputStream(uri(copy), "wa")?.use { it.write(bytes) } ?: throw IOException("Append unavailable")
                val updated = copy.copy(digest = expected, size = copy.size + bytes.size, sourceLength = sourceLength)
                if (stat(updated) == null || !verifyRange(updated, copy.size, bytes)) {
                    if (verifiedDigest(updated) == null) return@withLock false
                }
                if (!put(key, updated)) return@withLock false
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
        } }

    /** Publishes a new verified document before removing an unchanged, app-owned prior copy. */
    suspend fun replace(
        tree: Uri, category: MaterialCategory, session: String, sourceLength: Long, staged: File,
        attachmentKey: String? = null, attachmentName: String? = null, mime: String = "application/json",
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (!space.isCurrentTreeAuthorized(tree, write = true)) return@withContext false
            val parents = try { documents.managedDirectory(tree, category, session) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@withContext false }
            lock.withLock {
                val key = key(tree, category, session) + (attachmentKey?.let { "/" + hash(it) } ?: "")
                val old = get(key)
                val digest = staged.inputStream().use { digest(it, staged.length()) }.first.digest().hex()
                if (old != null && old.digest == digest && old.size == staged.length() && verifiedDigest(old) != null) {
                    return@withLock put(key, old.copy(sourceLength = sourceLength, pending = false))
                }
                var created: Copy? = null
                var published = false
                try {
                    check(space.isCurrentTreeAuthorized(tree, write = true))
                    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parents.last())
                    val before = children(tree, parents.last())
                    val token = UUID.randomUUID().toString()
                    val temporaryName = "elymbot-" + token + ".pending"
                    val result = DocumentsContract.createDocument(resolver, parent, mime, temporaryName)
                        ?: throw IOException("Copy creation unavailable")
                    val id = DocumentsContract.getDocumentId(result)
                    if (id in before || id !in children(tree, parents.last())) throw IOException("Copy identity unavailable")
                    created = Copy(tree, session, category, parents, id, documentName(tree, id) ?: throw IOException("Copy name unavailable"),
                        digest, staged.length(), sourceLength, pending = true)
                    // An interrupted temporary document is never treated as the current copy.
                    if (!put("temporary/" + token, created)) throw IOException("Copy journal unavailable")
                    check(space.isCurrentTreeAuthorized(tree, write = true))
                    resolver.openOutputStream(result, "wt")?.use { output ->
                        staged.inputStream().use { input -> copy(input, output, staged.length()) }
                    } ?: throw IOException("Copy output unavailable")
                    if (verifiedDigest(created) == null) throw IOException("Copy verification failed")
                    val finalName = if (category == MaterialCategory.ATTACHMENT) {
                        val safe = MediaSpaceStore.safeName(attachmentName ?: "attachment")
                        token.take(8) + "-" + safe
                    } else when (category) {
                        MaterialCategory.CHAT -> "对话记录"
                        MaterialCategory.SUMMARY -> "摘要"
                        MaterialCategory.CHECKPOINT -> "检查点"
                        MaterialCategory.TOOL_RESULT -> "工具结果"
                        else -> error("Unsupported JSONL category")
                    } + "-" + token + ".jsonl"
                    check(space.isCurrentTreeAuthorized(tree, write = true))
                    val renamed = DocumentsContract.renameDocument(resolver, result, finalName)
                        ?: throw IOException("Copy publication unavailable")
                    val renamedId = DocumentsContract.getDocumentId(renamed)
                    if (renamedId in before || renamedId !in children(tree, parents.last())) throw IOException("Copy identity changed")
                    created = created.copy(id = renamedId, name = documentName(tree, renamedId) ?: throw IOException("Copy name unavailable"),
                        pending = false)
                    put("temporary/" + token, created)
                    if (verifiedDigest(created) == null) throw IOException("Copy publication failed")
                    if (!documents.registerManagedFile(tree, parents, created.id, category, session)) {
                        throw IOException("Copy identity registration failed")
                    }
                    if (!put(key, created)) {
                        if (old != null) put(key, old) else prefs.edit().remove(key).commit()
                        throw IOException("Copy publication failed")
                    }
                    published = true
                    prefs.edit().remove("temporary/" + token).commit()
                    if (old != null && old.id != created.id) deleteVerified(old)
                    true
                } catch (cancelled: CancellationException) {
                    if (!published) withContext(NonCancellable) { created?.let { cleanupPartial(it, staged) } }
                    throw cancelled
                } catch (_: Exception) {
                    if (!published) created?.let { cleanupPartial(it, staged) }
                    false
                }
            }
        }

    suspend fun replaceAttachment(tree: Uri, session: String, key: String, name: String, mime: String, staged: File): Boolean =
        replace(tree, MaterialCategory.ATTACHMENT, session, 0, staged, key, name, mime)

    /** Reclaims only complete, journaled temporary copies after an interrupted publication. */
    suspend fun recoverTemporary(tree: Uri) = withContext(Dispatchers.IO) {
        lock.withLock {
            val active = prefs.all.filterKeys { it.startsWith("copy/") }.values.filterIsInstance<String>()
                .mapNotNull(::decode).filter { it.tree == tree }.mapTo(mutableSetOf()) { it.id }
            for ((key, value) in prefs.all.filterKeys { it.startsWith("temporary/") }) {
                val temp = (value as? String)?.let(::decode) ?: continue
                if (temp.tree != tree) continue
                if (temp.id in active) prefs.edit().remove(key).commit()
                else if (verifiedDigest(temp) != null) {
                    deleteVerified(temp)
                    prefs.edit().remove(key).commit()
                }
            }
        }
    }

    /** Reauthorization also removes verified JSONL copies of sessions deleted while access was absent. */
    suspend fun removeMissingSessions(tree: Uri, exists: suspend (String) -> Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            for ((key, value) in prefs.all.filterKeys { it.startsWith("copy/") }) {
                val copy = (value as? String)?.let(::decode) ?: continue
                if (copy.tree == tree && copy.category != MaterialCategory.ATTACHMENT && !exists(copy.session)) {
                    deleteVerified(copy)
                    prefs.edit().remove(key).commit()
                }
            }
        }
    }

    /** Deletes only a verified derived copy in the current tree. Changed documents remain untouched. */
    suspend fun remove(tree: Uri, category: MaterialCategory, session: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = key(tree, category, session)
            val old = get(key) ?: return@withLock
            deleteVerified(old)
            prefs.edit().remove(key).commit()
        }
    }

    private suspend fun deleteVerified(copy: Copy) {
        try {
            if (verifiedDigest(copy) == null || !space.isCurrentTreeAuthorized(copy.tree, write = true)) return
            if (DocumentsContract.deleteDocument(resolver, uri(copy))) documents.unregisterManagedFile(copy.tree, copy.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* Preserve an unverified external document. */ }
    }

    private suspend fun cleanupPartial(copy: Copy, staged: File) {
        try {
            if (statName(copy) == null || !space.isCurrentTreeAuthorized(copy.tree, write = true)) return
            val equalPrefix = resolver.openInputStream(uri(copy))?.buffered()?.use { input ->
                staged.inputStream().buffered().use { expected ->
                    val context = currentCoroutineContext()
                    var count = 0L
                    var equal = true
                    while (equal) {
                        context.ensureActive()
                        val byte = input.read()
                        if (byte < 0) break
                        if (count >= staged.length() || expected.read() != byte) equal = false
                        count++
                    }
                    equal
                }
            } ?: false
            if (equalPrefix && statName(copy) != null && space.isCurrentTreeAuthorized(copy.tree, write = true)) {
                if (DocumentsContract.deleteDocument(resolver, uri(copy))) documents.unregisterManagedFile(copy.tree, copy.id)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Preserve an unverified document. */ }
    }

    private suspend fun verifiedDigest(copy: Copy): MessageDigest? {
        val before = stat(copy) ?: return null
        val first = MessageDigest.getInstance("SHA-256")
        val next = MessageDigest.getInstance("SHA-256")
        val count = resolver.openInputStream(uri(copy))?.use { input ->
            val context = currentCoroutineContext()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var size = 0L
            while (true) {
                context.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (size > copy.size - read) return null
                first.update(buffer, 0, read)
                next.update(buffer, 0, read)
                size += read
            }
            size
        } ?: return null
        val after = stat(copy) ?: return null
        if (first.digest().hex() != copy.digest || count != copy.size ||
            before.modifiedEpochMillis != after.modifiedEpochMillis) return null
        return next
    }

    private suspend fun stat(copy: Copy): MaterialEntry? {
        return statName(copy)?.takeIf { it.size == null || it.size == copy.size }
    }

    private suspend fun statName(copy: Copy): MaterialEntry? {
        if (!space.isCurrentTreeAuthorized(copy.tree)) return null
        val list = documents.list(MaterialRef(hash(copy.tree.toString()), copy.parents)) as? MaterialResult.Success ?: return null
        return list.value.singleOrNull { it.ref.documentIds.last() == copy.id && it.name == copy.name }
    }

    /** Seekable providers allow bounded checks of appended bytes. Others use a full verification. */
    private suspend fun verifyRange(copy: Copy, offset: Long, expected: ByteArray): Boolean {
        if (offset < 0 || !space.isCurrentTreeAuthorized(copy.tree)) return false
        return try {
            val descriptor = resolver.openFileDescriptor(uri(copy), "r") ?: return false
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                input.channel.position(offset)
                val context = currentCoroutineContext()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var at = 0
                while (at < expected.size) {
                    context.ensureActive()
                    val n = input.read(buffer, 0, minOf(buffer.size, expected.size - at))
                    if (n <= 0) return false
                    for (i in 0 until n) if (buffer[i] != expected[at + i]) return false
                    at += n
                }
                input.read() < 0 && space.isCurrentTreeAuthorized(copy.tree)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    private fun uri(copy: Copy): Uri = DocumentsContract.buildDocumentUriUsingTree(copy.tree, copy.id)
    private fun documentName(tree: Uri, id: String): String? =
        resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    private fun children(tree: Uri, id: String): Set<String> {
        check(space.isCurrentTreeAuthorized(tree))
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        return resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        } ?: throw IOException("Directory unavailable")
    }

    private suspend fun digest(input: java.io.InputStream, limit: Long): Pair<MessageDigest, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val count = copy(input, null, limit, digest)
        return digest to count
    }

    private suspend fun copy(input: java.io.InputStream, output: java.io.OutputStream?, limit: Long, digest: MessageDigest? = null): Long {
        val context = currentCoroutineContext()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            context.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            if (count > limit - read) throw IOException("Copy exceeds expected size")
            output?.write(buffer, 0, read)
            digest?.update(buffer, 0, read)
            count += read
        }
        return count
    }

    private fun key(tree: Uri, category: MaterialCategory, session: String): String =
        "copy/" + hash(tree.toString() + "\u0000" + category.name + "\u0000" + session)
    private fun put(key: String, copy: Copy): Boolean = prefs.edit().putString(key, copy.encode()).commit()
    private fun get(key: String): Copy? {
        return prefs.getString(key, null)?.let(::decode)
    }

    private fun decode(value: String): Copy? {
        return try {
            val json = JSONObject(value)
            val ids = json.getJSONArray("parents")
        Copy(Uri.parse(json.getString("tree")), json.getString("session"), MaterialCategory.valueOf(json.getString("category")),
            (0 until ids.length()).map(ids::getString), json.getString("id"),
                json.getString("name"), json.getString("digest"), json.getLong("size"), json.getLong("sourceLength"),
                json.optBoolean("pending"))
        } catch (_: Exception) { null }
    }

    private companion object {
        fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).hex()
        fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
