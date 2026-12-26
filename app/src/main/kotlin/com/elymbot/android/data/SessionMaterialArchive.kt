package com.elymbot.android.data

import android.content.Context
import android.net.Uri
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.AgentMessageSegment
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The message ID is part of attachment identity, including when a file is referenced twice. */
data class MaterialArchiveKey(
    val sessionId: String, val category: MaterialCategory, val recordId: String, val messageId: String? = null,
)

data class MaterialArchiveItem(
    val key: MaterialArchiveKey,
    val label: String?,
    val mimeType: String,
    val modifiedEpochMillis: Long?,
    val size: Long? = null,
    val ordinal: Int? = null,
    val availability: MaterialAvailability = MaterialAvailability.UNCHECKED,
)

enum class MaterialAvailability { UNCHECKED, AVAILABLE, UNAVAILABLE }
data class MaterialSession(val id: String, val title: String?, val kind: String, val lastActivityAt: Long)

enum class MaterialPageDirection { BEFORE, AFTER }
data class MaterialArchiveCursor(val key: MaterialArchiveKey, val direction: MaterialPageDirection)
/** A JSONL record without attachment bytes or the full tool-result artifact. */
data class MaterialArchiveLine(val item: MaterialArchiveItem, val jsonl: String)
data class MaterialArchivePage(
    val lines: List<MaterialArchiveLine>,
    val before: MaterialArchiveCursor?,
    val after: MaterialArchiveCursor?,
    val hasBefore: Boolean,
    val hasAfter: Boolean,
    val anchorFound: Boolean,
)

sealed interface MaterialRecent {
    data class Document(val ref: MaterialRef) : MaterialRecent
    data class Archive(val key: MaterialArchiveKey) : MaterialRecent
}

/** Reads always use current internal facts and exact message/attachment identities. */
interface MaterialArchive {
    suspend fun sessions(): List<MaterialSession>
    suspend fun items(sessionId: String, category: MaterialCategory): List<MaterialArchiveItem>
    /** Pages are ordered oldest first. Cursors exclude their key and an explicit missing anchor never falls back. */
    suspend fun page(
        sessionId: String, category: MaterialCategory, cursor: MaterialArchiveCursor? = null,
        anchorMessageId: String? = null, limit: Int = 50, maxBytes: Long = 262_144,
    ): MaterialResult<MaterialArchivePage> = MaterialResult.Unavailable
    suspend fun counts(sessionId: String): MaterialResult<Map<MaterialCategory, Int>> = MaterialResult.Unavailable
    suspend fun inspect(key: MaterialArchiveKey): MaterialResult<MaterialArchiveItem>
    suspend fun <T> read(
        key: MaterialArchiveKey, maxBytes: Long, authorize: suspend (MaterialArchiveKey) -> Boolean,
        consume: suspend (InputStream) -> T,
    ): MaterialResult<T>
    suspend fun <T> readSession(
        sessionId: String, category: MaterialCategory, maxBytes: Long,
        authorize: suspend (MaterialArchiveKey) -> Boolean, consume: suspend (InputStream) -> T,
    ): MaterialResult<T>
    suspend fun share(
        key: MaterialArchiveKey, maxBytes: Long, authorize: suspend (MaterialArchiveKey) -> Boolean,
    ): MaterialResult<MaterialShare>
    suspend fun shareSession(
        sessionId: String, category: MaterialCategory, maxBytes: Long,
        authorize: suspend (MaterialArchiveKey) -> Boolean,
    ): MaterialResult<MaterialShare>
    suspend fun moveAttachment(
        key: MaterialArchiveKey, destination: MaterialRef, authorize: suspend (MaterialArchiveKey, MaterialEntry) -> Boolean,
    ): MaterialResult<MaterialEntry>
    suspend fun recent(): List<MaterialRecent>
    suspend fun markRecent(item: MaterialRecent)
}

internal val ARCHIVE_CATEGORIES = setOf(
    MaterialCategory.CHAT, MaterialCategory.SUMMARY, MaterialCategory.CHECKPOINT,
    MaterialCategory.TOOL_RESULT, MaterialCategory.ATTACHMENT,
)

internal sealed interface SessionArchiveChange {
    val session: String
    data class Append(override val session: String, val category: MaterialCategory, val id: String, val length: Long) : SessionArchiveChange
    data class Attachments(override val session: String, val messageId: String) : SessionArchiveChange
    data class Rebuild(override val session: String, val categories: Set<MaterialCategory>, val retry: Int = 0) : SessionArchiveChange
    data class Delete(override val session: String, val retry: Int = 0) : SessionArchiveChange
}

internal data class SessionArchiveRow(
    val item: MaterialArchiveItem,
    val json: () -> JSONObject,
    val attachmentPath: String? = null,
    val artifactRef: String? = null,
    val minimumJsonBytes: Long = 0,
)

internal data class SessionArchiveWindow(
    val rows: List<SessionArchiveRow>,
    val hasBefore: Boolean,
    val hasAfter: Boolean,
    val anchorFound: Boolean,
    val focus: Int,
)

internal fun archiveMessageRow(message: SessionHistoryMessage): SessionArchiveRow {
    val key = MaterialArchiveKey(message.sessionId, MaterialCategory.CHAT, message.id, message.id)
    val item = MaterialArchiveItem(key, message.text.take(120).ifBlank { null }, "application/json",
        message.displayedAtEpochMillis ?: message.createdAtEpochMillis, ordinal = message.messageIndex)
    return SessionArchiveRow(item, {
        JSONObject().put("sessionId", message.sessionId).put("messageId", message.id)
            .put("turnSequence", message.turnSequence).put("messageIndex", message.messageIndex)
            .put("role", message.role).put("text", message.text).put("createdAtEpochMillis", message.createdAtEpochMillis)
            .put("status", message.status).put("author", message.author)
            .put("attachments", JSONArray().apply {
                message.attachments.forEach { a ->
                    put(JSONObject().put("id", a.id).put("mimeType", a.mediaType).put("size", a.byteSize))
                }
            })
            .put("parts", archiveMessageParts(message))
    }, minimumJsonBytes = message.text.length.toLong() + message.attachments.sumOf { it.id.length.toLong() })
}

/** Keeps display order and attachment identities without exposing resource routes or private paths. */
private fun archiveMessageParts(message: SessionHistoryMessage): JSONArray {
    val decoded = message.normalizedMessageJson?.let {
        runCatching { MessageHistoryContent.decode(it) }.getOrNull()
    }
    val attachments = message.attachments.mapNotNull { attachment ->
        attachment.id.substringAfterLast(':').toIntOrNull()?.let { it to attachment }
    }.toMap()
    fun attachmentPart(type: String, attachment: SessionHistoryAttachment?): JSONObject =
        JSONObject().put("type", type).put("attachmentId", attachment?.id).put("mimeType", attachment?.mediaType)
    return JSONArray().apply {
        if (decoded == null) {
            if (message.text.isNotEmpty()) put(JSONObject().put("type", "text").put("text", message.text))
            message.attachments.forEach { put(attachmentPart("file", it)) }
        } else {
            decoded.first.segments.forEachIndexed { index, segment ->
                val details = decoded.second[index]
                val part = when (segment) {
                    is AgentMessageSegment.Image -> attachmentPart("image", attachments[index])
                    is AgentMessageSegment.Audio -> attachmentPart(if (details?.voice == true) "voice" else "audio", attachments[index])
                    is AgentMessageSegment.Video -> attachmentPart("video", attachments[index])
                    is AgentMessageSegment.File -> attachmentPart("file", attachments[index])
                    else -> JSONObject().put("type", "text").put("text", AgentMessageJson.describe(segment))
                }
                if (details?.inlineQuote == true) part.put("inlineQuote", true)
                put(part)
            }
        }
    }
}

internal fun archiveSummaryRow(summary: HistorySummary): SessionArchiveRow = SessionArchiveRow(
    MaterialArchiveItem(MaterialArchiveKey(summary.sessionId, MaterialCategory.SUMMARY, summary.id),
        summary.text.take(120), "application/json", null),
    { JSONObject().put("sessionId", summary.sessionId).put("summaryId", summary.id)
        .put("fromTurnInclusive", summary.fromTurnInclusive).put("toTurnInclusive", summary.toTurnInclusive).put("text", summary.text) },
    minimumJsonBytes = summary.text.length.toLong(),
)

internal fun archiveCheckpointRow(point: SessionHistoryCheckpoint): SessionArchiveRow = SessionArchiveRow(
    MaterialArchiveItem(MaterialArchiveKey(point.sessionId, MaterialCategory.CHECKPOINT, point.id),
        null, "application/json", point.createdAtEpochMillis, ordinal = point.displayNumber),
    { JSONObject().put("sessionId", point.sessionId).put("checkpointId", point.id)
        .put("displayNumber", point.displayNumber).put("boundaryTurnSequence", point.boundaryTurnSequence)
        .put("createdAtEpochMillis", point.createdAtEpochMillis) },
)

internal fun archiveToolRow(step: SessionToolTraceStep): SessionArchiveRow = SessionArchiveRow(
    MaterialArchiveItem(MaterialArchiveKey(step.sessionId, MaterialCategory.TOOL_RESULT, step.id),
        step.toolName, "application/json", step.createdAt),
    { JSONObject().put("sessionId", step.sessionId).put("id", step.id).put("turnSequence", step.turnSequence)
        .put("toolName", step.toolName).put("state", step.state).put("createdAt", step.createdAt)
        .put("argumentsSummary", step.argumentsSummary).put("resultSummary", step.resultSummary) },
    artifactRef = step.artifactRefId,
    minimumJsonBytes = (step.argumentsSummary?.length ?: 0).toLong() + (step.resultSummary?.length ?: 0),
)

internal fun archiveAttachmentRow(message: SessionHistoryMessage, attachment: SessionHistoryAttachment): SessionArchiveRow =
    SessionArchiveRow(
        MaterialArchiveItem(MaterialArchiveKey(message.sessionId, MaterialCategory.ATTACHMENT, attachment.id, message.id),
            null, attachment.mediaType, message.displayedAtEpochMillis ?: message.createdAtEpochMillis, attachment.byteSize),
        { JSONObject().put("sessionId", message.sessionId).put("messageId", message.id).put("attachmentId", attachment.id)
            .put("mimeType", attachment.mediaType).put("size", attachment.byteSize) },
        attachmentPath = attachment.privatePath,
    )

/** Owns the one-way copy worker and the UI/host view of authoritative session data. */
internal class SessionMaterialArchive(
    context: Context,
    private val history: JsonlSessionHistoryStore,
    private val assets: PrivateAssetStore,
    private val results: ToolResultFileStore,
    private val database: ElymBotDatabase,
) : MaterialArchive {
    private val app = context.applicationContext
    private val space get() = assets.mediaSpace
    private val copies = ManagedMaterialCopies(app, space.resolver, space, space.privateRoot)
    private val queue = Channel<SessionArchiveChange>(Channel.UNLIMITED)
    private val started = AtomicBoolean()
    @Volatile private var lastTree: Uri? = null
    private val recentPrefs = app.getSharedPreferences("material-recent", Context.MODE_PRIVATE)
    private val shares = MaterialShareStore(app)

    init {
        history.archiveListener = { change ->
            if (space.selectedTree() != null) queue.trySend(change)
            Unit
        }
    }

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            for (first in queue) {
                // Coalesce nearby writes and prioritize rollback or deletion over older appends.
                delay(100)
                val batch = mutableListOf(first)
                while (batch.size < 256) batch.add(queue.tryReceive().getOrNull() ?: break)
                for ((session, changes) in batch.groupBy { it.session }) {
                    val categories = changes.flatMapTo(mutableSetOf()) {
                        when (it) {
                            is SessionArchiveChange.Append -> listOf(it.category)
                            is SessionArchiveChange.Attachments -> listOf(MaterialCategory.ATTACHMENT)
                            is SessionArchiveChange.Rebuild -> it.categories
                            is SessionArchiveChange.Delete -> ARCHIVE_CATEGORIES
                        }
                    }
                    val retry = maxOf(
                        changes.filterIsInstance<SessionArchiveChange.Rebuild>().maxOfOrNull { it.retry } ?: 0,
                        changes.filterIsInstance<SessionArchiveChange.Delete>().maxOfOrNull { it.retry } ?: 0,
                    )
                    val ok = try { processBatch(session, changes) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                    if (!ok) lastTree = null
                    if (!ok && retry < 3 && space.currentTreeForAccess(true) != null) {
                        launch {
                            delay(1_000L shl retry)
                            if (changes.any { it is SessionArchiveChange.Delete }) {
                                queue.trySend(SessionArchiveChange.Delete(session, retry + 1))
                            } else queue.trySend(SessionArchiveChange.Rebuild(session, categories, retry + 1))
                        }
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) { reconcileAll() }
    }

    /** Called on selection or restoration of a grant. It enumerates internal sessions only. */
    suspend fun reconcileAll() {
        val tree = space.currentTreeForAccess(write = true) ?: run { lastTree = null; return }
        lastTree = tree
        space.documents.recoverPending()
        copies.recoverTemporary(tree)
        try { space.documents.managedDirectory(tree, MaterialCategory.WORKSPACE) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* An unavailable provider is retried on the next access change. */ }
        val sessions = sessions()
        val missing = copies.removeMissingSessions(tree) { database.conversationDao().get(it) != null }
        for (session in missing) queue.trySend(SessionArchiveChange.Delete(session))
        for ((session, category) in copies.retryCleanup(tree)) {
            if (database.conversationDao().get(session) == null) queue.trySend(SessionArchiveChange.Delete(session))
            else queue.trySend(SessionArchiveChange.Rebuild(session, setOf(category)))
        }
        for (session in sessions) queue.trySend(SessionArchiveChange.Rebuild(session.id, ARCHIVE_CATEGORIES))
    }

    suspend fun onAccessChanged() {
        if (!started.get()) return
        val current = space.currentTreeForAccess(write = true)
        if (current == lastTree) return
        lastTree = current
        if (current != null) reconcileAll()
    }

    override suspend fun sessions(): List<MaterialSession> = withContext(Dispatchers.IO) {
        (listOfNotNull(database.conversationDao().getMain()) + database.conversationDao().getAllDedicated())
            .map { MaterialSession(it.id, it.title, it.kind, it.lastActivityAt) }.sortedByDescending { it.lastActivityAt }
    }

    override suspend fun items(sessionId: String, category: MaterialCategory): List<MaterialArchiveItem> =
        if (category !in ARCHIVE_CATEGORIES || database.conversationDao().get(sessionId) == null) emptyList()
        else if (category == MaterialCategory.ATTACHMENT) history.archiveItemRows(sessionId, category).map { row ->
            row.item.copy(label = row.attachmentPath?.let(assets::displayName))
        } else history.archiveItems(sessionId, category)

    override suspend fun counts(sessionId: String): MaterialResult<Map<MaterialCategory, Int>> = guarded {
        if (database.conversationDao().get(sessionId) == null) return@guarded MaterialResult.Unavailable
        MaterialResult.Success(history.archiveCounts(sessionId))
    }

    override suspend fun page(
        sessionId: String, category: MaterialCategory, cursor: MaterialArchiveCursor?,
        anchorMessageId: String?, limit: Int, maxBytes: Long,
    ): MaterialResult<MaterialArchivePage> = guarded {
        if (category !in ARCHIVE_CATEGORIES || limit !in 1..200 || maxBytes !in 1..4_194_304L ||
            cursor != null && anchorMessageId != null) return@guarded MaterialResult.Conflict
        if (database.conversationDao().get(sessionId) == null) return@guarded MaterialResult.Unavailable
        val window = history.archiveWindow(sessionId, category, cursor, anchorMessageId, limit)
            ?: return@guarded MaterialResult.Conflict
        if (!window.anchorFound || window.rows.isEmpty()) {
            return@guarded MaterialResult.Success(MaterialArchivePage(
                emptyList(), null, null, window.hasBefore, window.hasAfter, window.anchorFound,
            ))
        }
        val rows = window.rows
        val lines = arrayOfNulls<MaterialArchiveLine>(rows.size)
        var remaining = maxBytes
        fun add(index: Int): Boolean {
            val row = rows[index]
            if (row.minimumJsonBytes > remaining) return false
            val json = row.json().toString()
            val bytes = json.toByteArray(Charsets.UTF_8).size.toLong() + 1
            if (bytes > remaining) return false
            val item = if (category == MaterialCategory.ATTACHMENT) {
                row.item.copy(label = row.attachmentPath?.let(assets::displayName))
            } else row.item
            lines[index] = MaterialArchiveLine(item, json)
            remaining -= bytes
            return true
        }
        val focus = window.focus
        if (!add(focus)) return@guarded MaterialResult.TooLarge
        var first = focus
        var last = focus
        var leftOpen = first > 0
        var rightOpen = last < rows.lastIndex
        while (leftOpen || rightOpen) {
            currentCoroutineContext().ensureActive()
            if (leftOpen) {
                if (add(first - 1)) first-- else leftOpen = false
                if (first == 0) leftOpen = false
            }
            if (rightOpen) {
                if (add(last + 1)) last++ else rightOpen = false
                if (last == rows.lastIndex) rightOpen = false
            }
        }
        val selected = (first..last).map { requireNotNull(lines[it]) }
        val hasBefore = window.hasBefore || first > 0
        val hasAfter = window.hasAfter || last < rows.lastIndex
        MaterialResult.Success(MaterialArchivePage(
            selected,
            selected.first().item.key.takeIf { hasBefore }?.let { MaterialArchiveCursor(it, MaterialPageDirection.BEFORE) },
            selected.last().item.key.takeIf { hasAfter }?.let { MaterialArchiveCursor(it, MaterialPageDirection.AFTER) },
            hasBefore, hasAfter, true,
        ))
    }

    override suspend fun inspect(key: MaterialArchiveKey): MaterialResult<MaterialArchiveItem> = guarded {
        val row = row(key) ?: return@guarded MaterialResult.Unavailable
        val available = row.attachmentPath?.let { assets.isAvailable(it) }
        val name = row.attachmentPath?.let(assets::displayName)
        MaterialResult.Success(row.item.copy(label = name ?: row.item.label, availability = when (available) {
            true, null -> MaterialAvailability.AVAILABLE
            false -> MaterialAvailability.UNAVAILABLE
        }))
    }

    override suspend fun <T> read(
        key: MaterialArchiveKey, maxBytes: Long, authorize: suspend (MaterialArchiveKey) -> Boolean,
        consume: suspend (InputStream) -> T,
    ): MaterialResult<T> = guarded {
        val before = row(key) ?: return@guarded MaterialResult.Unavailable
        if (maxBytes < 0 || (before.item.size ?: 0) > maxBytes) return@guarded MaterialResult.TooLarge
        if (!authorize(key)) return@guarded MaterialResult.Denied
        val current = row(key) ?: return@guarded MaterialResult.Unavailable
        if (before.attachmentPath != current.attachmentPath || before.json().toString() != current.json().toString()) {
            return@guarded MaterialResult.Conflict
        }
        if (current.attachmentPath != null) {
            if (maxBytes <= 0) return@guarded MaterialResult.TooLarge
            MaterialResult.Success(assets.withAssetInput(current.attachmentPath, maxBytes, consume))
        } else {
            val bytes = render(current, maxBytes).toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) return@guarded MaterialResult.TooLarge
            MaterialResult.Success(bytes.inputStream().use { consume(it) })
        }
    }

    override suspend fun <T> readSession(
        sessionId: String, category: MaterialCategory, maxBytes: Long,
        authorize: suspend (MaterialArchiveKey) -> Boolean, consume: suspend (InputStream) -> T,
    ): MaterialResult<T> = guarded {
        if (category !in ARCHIVE_CATEGORIES || maxBytes < 0) return@guarded MaterialResult.Conflict
        val key = MaterialArchiveKey(sessionId, category, "")
        if (database.conversationDao().get(sessionId) == null) return@guarded MaterialResult.Unavailable
        if (!authorize(key)) return@guarded MaterialResult.Denied
        val stage = stageFile()
        try {
            snapshot(sessionId, category, stage, maxBytes)
            MaterialResult.Success(stage.inputStream().use { consume(it) })
        } finally { stage.delete() }
    }

    override suspend fun share(
        key: MaterialArchiveKey, maxBytes: Long, authorize: suspend (MaterialArchiveKey) -> Boolean,
    ): MaterialResult<MaterialShare> {
        val row = row(key) ?: return MaterialResult.Unavailable
        val item = row.item.copy(label = row.attachmentPath?.let(assets::displayName) ?: row.item.label)
        val name = item.label?.takeIf { key.category == MaterialCategory.ATTACHMENT } ?: key.recordId + ".jsonl"
        return shares.prepare(name, item.mimeType) { output ->
            read(key, maxBytes, authorize) { input -> copy(input, output, maxBytes); Unit }
        }
    }

    override suspend fun shareSession(
        sessionId: String, category: MaterialCategory, maxBytes: Long,
        authorize: suspend (MaterialArchiveKey) -> Boolean,
    ): MaterialResult<MaterialShare> = shares.prepare(category.name.lowercase() + ".jsonl", "application/x-ndjson") { output ->
        readSession(sessionId, category, maxBytes, authorize) { input -> copy(input, output, maxBytes); Unit }
    }

    override suspend fun moveAttachment(
        key: MaterialArchiveKey, destination: MaterialRef, authorize: suspend (MaterialArchiveKey, MaterialEntry) -> Boolean,
    ): MaterialResult<MaterialEntry> = guarded {
        val before = row(key) ?: return@guarded MaterialResult.Unavailable
        val path = before.attachmentPath ?: return@guarded MaterialResult.Conflict
        val external = assets.externalId(path)
        if (external == null) {
            val target = (space.documents.inspect(destination) as? MaterialResult.Success)?.value
                ?: return@guarded MaterialResult.Unavailable
            if (!authorize(key, target)) return@guarded MaterialResult.Denied
            if (row(key)?.attachmentPath != path) return@guarded MaterialResult.Conflict
            return@guarded assets.movePrivateAttachment(path, key.sessionId, before.item.mimeType,
                before.item.size ?: 0, destination) { action ->
                val current = action.source.ref
                row(key)?.attachmentPath == path && current.rootKey == target.ref.rootKey &&
                    current.documentIds == target.ref.documentIds && current.fingerprint == target.ref.fingerprint &&
                    current.observedName == target.ref.observedName
            }
        }
        space.moveAttachment(external, destination) { action ->
            val now = row(key)
            now?.attachmentPath == path && action.destination != null && authorize(key, action.destination)
        }
    }

    override suspend fun recent(): List<MaterialRecent> = withContext(Dispatchers.IO) {
        try {
            val array = JSONArray(recentPrefs.getString("items", "[]"))
            (0 until array.length()).mapNotNull { index -> decodeRecent(array.getJSONObject(index)) }
        } catch (_: Exception) { emptyList() }
    }

    override suspend fun markRecent(item: MaterialRecent) = withContext(Dispatchers.IO) {
        synchronized(recentPrefs) {
            val current = try {
                val array = JSONArray(recentPrefs.getString("items", "[]"))
                (0 until array.length()).mapNotNull { decodeRecent(array.getJSONObject(it)) }
            } catch (_: Exception) { emptyList() }
            val next = (listOf(item) + current.filter { it != item }).take(20)
            recentPrefs.edit().putString("items", JSONArray(next.map(::encodeRecent)).toString()).commit()
            Unit
        }
    }

    private suspend fun row(key: MaterialArchiveKey): SessionArchiveRow? =
        if (key.category in ARCHIVE_CATEGORIES && database.conversationDao().get(key.sessionId) != null) history.archiveRow(key) else null

    private suspend fun processBatch(session: String, changes: List<SessionArchiveChange>): Boolean {
        val tree = space.currentTreeForAccess(write = true) ?: run { lastTree = null; return true }
        if (changes.any { it is SessionArchiveChange.Delete }) {
            var complete = true
            ARCHIVE_CATEGORIES.filter { it != MaterialCategory.ATTACHMENT }.forEach {
                complete = copies.remove(tree, it, session) && complete
            }
            return complete
        }
        if (database.conversationDao().get(session) == null) return true
        val rebuilds = changes.filterIsInstance<SessionArchiveChange.Rebuild>().flatMapTo(mutableSetOf()) { it.categories }
        var ok = if (rebuilds.isEmpty()) true else rebuild(tree, session, rebuilds)
        for ((category, appends) in changes.filterIsInstance<SessionArchiveChange.Append>().groupBy { it.category }) {
            if (category in rebuilds) continue
            val lines = mutableListOf<Pair<Long, String>>()
            var missing = false
            for (change in appends) {
                val key = MaterialArchiveKey(session, category, change.id, if (category == MaterialCategory.CHAT) change.id else null)
                val row = row(key)
                if (row == null) { missing = true; break }
                lines.add(change.length to render(row))
            }
            if (missing || !copies.append(tree, category, session, lines)) ok = rebuild(tree, session, setOf(category)) && ok
        }
        if (MaterialCategory.ATTACHMENT !in rebuilds) {
            for (change in changes.filterIsInstance<SessionArchiveChange.Attachments>().distinctBy { it.messageId }) {
                ok = syncAttachments(tree, session, change.messageId) && ok
            }
        }
        return ok
    }

    private suspend fun rebuild(tree: Uri, session: String, categories: Set<MaterialCategory>): Boolean {
        var ok = true
        for (category in categories) {
            if (!space.isCurrentTreeAuthorized(tree, write = true)) {
                lastTree = null
                return false
            }
            if (category == MaterialCategory.ATTACHMENT) {
                ok = syncAttachments(tree, session, null) && ok
                continue
            }
            val stage = stageFile()
            try {
                val length = snapshot(session, category, stage, Long.MAX_VALUE)
                if (stage.length() == 0L) ok = copies.remove(tree, category, session) && ok
                else ok = copies.replace(tree, category, session, length, stage) && ok
            } finally { stage.delete() }
        }
        return ok
    }

    private suspend fun syncAttachments(tree: Uri, session: String, messageId: String?): Boolean {
        val rows = if (messageId == null) {
            history.archiveItems(session, MaterialCategory.ATTACHMENT).mapNotNull { row(it.key) }
        } else {
            history.message(session, messageId)?.let { message -> message.attachments.map { archiveAttachmentRow(message, it) } }.orEmpty()
        }
        var ok = true
        for (row in rows) {
            val path = row.attachmentPath ?: continue
            if (assets.isExternalPath(path)) continue
            val stage = stageFile()
            try {
                assets.withAssetInput(path, row.item.size?.coerceAtLeast(1) ?: 1) { input ->
                    stage.outputStream().use { output -> copy(input, output, row.item.size ?: 0) }
                }
                val key = row.item.key
                val name = assets.displayName(path) ?: "attachment-" + key.recordId.take(16)
                ok = copies.replaceAttachment(tree, session, key.messageId.orEmpty() + "/" + key.recordId, name,
                    row.item.mimeType, stage) && ok
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ok = false }
            finally { stage.delete() }
        }
        return ok
    }

    private suspend fun snapshot(session: String, category: MaterialCategory, stage: File, limit: Long): Long {
        if (limit < 0) throw IOException("Invalid archive limit")
        return stage.outputStream().use { output ->
            var count = 0L
            val sourceLength = history.archiveSnapshot(session, category) { row ->
                val bytes = (render(row, limit - count) + "\n").toByteArray(Charsets.UTF_8)
                if (count > limit - bytes.size) throw ArchiveLimit()
                output.write(bytes)
                count += bytes.size
            }
            sourceLength
        }
    }

    private suspend fun render(row: SessionArchiveRow, maxBytes: Long = Long.MAX_VALUE): String {
        val json = row.json()
        val ref = row.artifactRef
        if (ref != null) {
            try {
                var offset = 0L
                val text = StringBuilder()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page = results.readPage(row.item.key.sessionId, ref, offset, 4096)
                    if (page.totalBytes > minOf(maxBytes, ToolResultPolicy.DEFAULT_SINGLE_RESULT_HARD_CAP_BYTES.toLong())) {
                        throw ArchiveLimit()
                    }
                    text.append(page.content)
                    if (page.eof) break
                    if (page.nextOffset <= offset) throw IOException("Invalid result page")
                    offset = page.nextOffset
                }
                val content = text.toString()
                json.put("result", "").put("resultAvailable", true)
                val baseBytes = json.toString().toByteArray(Charsets.UTF_8).size.toLong()
                if (escapedJsonBytes(content) > maxBytes - baseBytes) throw ArchiveLimit()
                json.put("result", content)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (limit: ArchiveLimit) { throw limit }
            catch (_: Exception) { json.put("resultAvailable", false) }
        }
        val text = json.toString()
        if (text.toByteArray(Charsets.UTF_8).size > maxBytes) throw ArchiveLimit()
        return text
    }

    /** Android's JSONStringer escapes quotes, slashes, backslashes and control characters. */
    private fun escapedJsonBytes(value: String): Long {
        var bytes = 0L
        var index = 0
        while (index < value.length) {
            val c = value[index++]
            bytes += when {
                c == '"' || c == '\\' || c == '/' || c in "\t\b\n\r\u000c" -> 2
                c.code <= 0x1f -> 6
                c.code <= 0x7f -> 1
                c.code <= 0x7ff -> 2
                c.isHighSurrogate() && index < value.length && value[index].isLowSurrogate() -> { index++; 4 }
                c.isSurrogate() -> 1
                else -> 3
            }
        }
        return bytes
    }

    private fun stageFile(): File = File.createTempFile("material-", ".tmp", app.cacheDir)
    private suspend fun copy(input: InputStream, output: OutputStream, limit: Long) {
        val context = currentCoroutineContext()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            context.ensureActive()
            val n = input.read(buffer)
            if (n < 0) return
            if (n == 0) continue
            if (count > limit - n) throw ArchiveLimit()
            output.write(buffer, 0, n)
            count += n
        }
    }

    private fun encodeRecent(item: MaterialRecent): JSONObject = when (item) {
        is MaterialRecent.Document -> JSONObject().put("kind", "document").put("root", item.ref.rootKey)
            .put("ids", JSONArray(item.ref.documentIds)).put("fingerprint", item.ref.fingerprint)
            .put("name", item.ref.observedName).put("limit", item.ref.fingerprintLimit)
        is MaterialRecent.Archive -> JSONObject().put("kind", "archive").put("session", item.key.sessionId)
            .put("category", item.key.category.name).put("record", item.key.recordId).put("message", item.key.messageId)
    }

    private fun decodeRecent(json: JSONObject): MaterialRecent? = try {
        when (json.getString("kind")) {
            "document" -> {
                val ids = json.getJSONArray("ids")
                MaterialRecent.Document(MaterialRef(json.getString("root"), (0 until ids.length()).map(ids::getString),
                    json.optString("fingerprint").ifBlank { null }, json.optString("name").ifBlank { null },
                    if (json.has("limit")) json.optLong("limit") else null))
            }
            "archive" -> MaterialRecent.Archive(MaterialArchiveKey(json.getString("session"),
                MaterialCategory.valueOf(json.getString("category")), json.getString("record"), json.optString("message").ifBlank { null }))
            else -> null
        }
    } catch (_: Exception) { null }

    private class ArchiveLimit : IOException()
    private suspend fun <T> guarded(block: suspend () -> MaterialResult<T>): MaterialResult<T> = withContext(Dispatchers.IO) {
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: ArchiveLimit) { MaterialResult.TooLarge }
        catch (_: Exception) { MaterialResult.Unavailable }
    }
}
