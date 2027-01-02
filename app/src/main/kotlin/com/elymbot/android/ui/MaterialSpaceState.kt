package com.elymbot.android.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.ImageBitmap
import com.elymbot.android.R
import com.elymbot.android.data.MATERIAL_FINGERPRINT_LIMIT
import com.elymbot.android.data.MaterialArchive
import com.elymbot.android.data.MaterialArchiveCursor
import com.elymbot.android.data.MaterialArchiveItem
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialAvailability
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialFiles
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialRecent
import com.elymbot.android.data.MaterialRef
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.MaterialSession
import com.elymbot.android.data.MaterialShare
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.Collator
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal const val MATERIAL_PREVIEW_TEXT_MAX_BYTES: Long = 256L * 1024L
internal const val MATERIAL_PREVIEW_MEDIA_MAX_BYTES: Long = 24L * 1024L * 1024L
internal const val MATERIAL_THUMBNAIL_MAX_BYTES: Long = 12L * 1024L * 1024L
internal const val MATERIAL_RECENT_SNIPPET_MAX_FILE_BYTES: Long = 512L * 1024L
internal const val MATERIAL_RECENT_SNIPPET_READ_BYTES: Long = 1024L
internal const val MATERIAL_EDIT_MAX_BYTES: Long = 2L * 1024L * 1024L
internal const val MATERIAL_EXPORT_SHARE_MAX_BYTES: Long = MATERIAL_FINGERPRINT_LIMIT
internal const val MATERIAL_CHAT_JSONL_MAX_BYTES: Long = 4L * 1024L * 1024L
internal const val MATERIAL_LAZY_INSPECT_BATCH: Int = 12
internal const val MATERIAL_SCAN_INITIAL_BATCH: Int = 12
internal const val MATERIAL_RECENT_DISPLAY_CAP: Int = 6

internal val MaterialArchiveCategories: List<MaterialCategory> = listOf(
    MaterialCategory.CHAT,
    MaterialCategory.SUMMARY,
    MaterialCategory.CHECKPOINT,
    MaterialCategory.TOOL_RESULT,
    MaterialCategory.ATTACHMENT,
)

internal enum class MaterialSpaceTab(@param:StringRes val labelRes: Int) {
    DIRECTORY(R.string.ms_tab_directory),
    SESSION(R.string.ms_tab_session),
    TYPE(R.string.ms_tab_type),
}

internal enum class MaterialSortOrder(@param:StringRes val labelRes: Int) {
    DEFAULT(R.string.ms_sort_default),
    NAME(R.string.ms_sort_name),
    MODIFIED(R.string.ms_sort_modified),
}

internal enum class MaterialTypeFilter(@param:StringRes val labelRes: Int) {
    IMAGE(R.string.ms_type_image),
    AUDIO(R.string.ms_type_audio),
    VIDEO(R.string.ms_type_video),
    DOCUMENT(R.string.ms_type_document),
    CHAT(R.string.ms_cat_chat),
    SUMMARY(R.string.ms_cat_summary),
    CHECKPOINT(R.string.ms_cat_checkpoint),
    TOOL_RESULT(R.string.ms_cat_tool_result),
}

internal enum class MaterialNameValidation {
    VALID,
    INVALID,
    DUPLICATE,
}

internal sealed interface MaterialNode {
    val stableKey: String
    val displayName: String
    val modifiedEpochMillis: Long?
    val sizeBytes: Long?
    val mimeType: String
    val category: MaterialCategory
    val sessionId: String?

    data class File(val entry: MaterialEntry) : MaterialNode {
        override val stableKey: String get() = "doc:${entry.ref.rootKey}:${entry.ref.documentIds.joinToString("/")}"
        override val displayName: String get() = entry.name
        override val modifiedEpochMillis: Long? get() = entry.modifiedEpochMillis
        override val sizeBytes: Long? get() = entry.size
        override val mimeType: String get() = entry.mimeType
        override val category: MaterialCategory get() = entry.category
        override val sessionId: String? get() = entry.sessionId
    }

    data class ArchiveRecord(
        val item: MaterialArchiveItem,
        val sessionTitle: String?,
        val sessionKind: String?,
        val resolvedAvailability: MaterialAvailability = item.availability,
    ) : MaterialNode {
        override val stableKey: String
            get() = "arc:${item.key.sessionId}:${item.key.category.name}:${item.key.messageId.orEmpty()}:${item.key.recordId}"
        override val displayName: String get() = item.label?.takeIf { it.isNotBlank() } ?: item.key.recordId
        override val modifiedEpochMillis: Long? get() = item.modifiedEpochMillis
        override val sizeBytes: Long? get() = item.size
        override val mimeType: String get() = item.mimeType
        override val category: MaterialCategory get() = item.key.category
        override val sessionId: String get() = item.key.sessionId
    }

    data class SessionTranscript(
        val session: MaterialSession,
        val messageCount: Int,
        val latestModifiedEpochMillis: Long?,
    ) : MaterialNode {
        override val stableKey: String get() = "chat:${session.id}"
        override val displayName: String get() = session.title?.takeIf { it.isNotBlank() } ?: session.id
        override val modifiedEpochMillis: Long? get() = latestModifiedEpochMillis ?: session.lastActivityAt
        override val sizeBytes: Long? get() = null
        override val mimeType: String get() = "application/x-ndjson"
        override val category: MaterialCategory get() = MaterialCategory.CHAT
        override val sessionId: String get() = session.id
    }
}

internal sealed interface MaterialRoute {
    data object Home : MaterialRoute
    data object Search : MaterialRoute
    data class DocumentFolder(val entry: MaterialEntry) : MaterialRoute
    data class ArchiveCategory(val category: MaterialCategory) : MaterialRoute
    data class SessionDetail(val session: MaterialSession) : MaterialRoute
    data class TypeList(val filter: MaterialTypeFilter) : MaterialRoute
    data class FilePreview(val entry: MaterialEntry) : MaterialRoute
    data class ArchivePreview(val item: MaterialArchiveItem, val session: MaterialSession?) : MaterialRoute
    data class SessionChatPreview(
        val session: MaterialSession,
        val initialRaw: Boolean = false,
        val anchorMessageId: String? = null,
        val anchorRecordId: String? = null,
    ) : MaterialRoute
}

internal data class MaterialRecentCard(
    val recent: MaterialRecent,
    val title: String,
    val typeFilter: MaterialTypeFilter,
    val category: MaterialCategory,
    val unavailable: Boolean,
    val entry: MaterialEntry? = null,
    val archiveItem: MaterialArchiveItem? = null,
    val session: MaterialSession? = null,
)

/** Root identity includes the provider tree and its root document, never the display name. */
internal fun sameMaterialRoot(first: MaterialRef?, second: MaterialRef?): Boolean =
    first != null && second != null && first.rootKey == second.rootKey && first.documentIds == second.documentIds

internal fun materialAccessLost(result: MaterialResult<*>): Boolean =
    result == MaterialResult.Unavailable || result == MaterialResult.NoDirectory || result == MaterialResult.Denied

internal fun isCurrentMaterialDirectoryCheck(expected: Long, current: Long?): Boolean = expected == current

/** Providers do not guarantee child ordering. Keep snapshots stable across identical queries. */
internal fun stableMaterialChildren(children: List<MaterialEntry>): List<MaterialEntry> =
    children.sortedBy { it.ref.documentIds.lastOrNull().orEmpty() }

/** A directory's cached descendants cannot survive a replacement or a rename. */
internal fun replacedMaterialDirectories(
    previous: List<MaterialEntry>,
    updated: List<MaterialEntry>,
): List<MaterialRef> {
    val directories = updated.filter { it.directory }.associateBy { it.ref.documentIds }
    return previous.filter { old ->
        old.directory && directories[old.ref.documentIds]?.let {
            it.ref.rootKey == old.ref.rootKey && it.name == old.name
        } != true
    }.map { it.ref }
}

/** Match a recent by document identity and observed name, without reading its contents. */
internal fun findRecentMaterialEntry(ref: MaterialRef, children: List<MaterialEntry>): MaterialEntry? =
    children.firstOrNull {
        sameMaterialRoot(it.ref, ref) && (ref.observedName == null || it.name == ref.observedName) &&
            !it.directory && !it.category.managed
    }?.let { it.copy(ref = ref) }

/** Resolve visible file rows to their already loaded parent directories, in display order. */
internal fun materialRefreshParentRefs(
    nodes: List<MaterialNode>,
    root: MaterialRef?,
    children: Map<List<String>, List<MaterialEntry>>,
    limit: Int = MATERIAL_LAZY_INSPECT_BATCH,
): List<MaterialRef> {
    if (root == null || limit <= 0) return emptyList()
    return nodes.asSequence().filterIsInstance<MaterialNode.File>().mapNotNull { node ->
        val ref = node.entry.ref
        val ids = ref.documentIds
        if (ref.rootKey != root.rootKey || ids.size !in 3..64 || ids.first() != root.documentIds.firstOrNull() ||
            ids.distinct().size != ids.size
        ) return@mapNotNull null
        val parentIds = ids.dropLast(1)
        if (children[parentIds].orEmpty().none { it.ref.documentIds == ids && it.name == node.entry.name }) {
            return@mapNotNull null
        }
        children[parentIds.dropLast(1)].orEmpty().firstOrNull {
            it.directory && !it.category.managed && it.ref.rootKey == root.rootKey && it.ref.documentIds == parentIds
        }?.ref
    }.distinctBy { it.documentIds }.take(limit).toList()
}

internal data class MaterialChatAttachmentRef(
    val id: String,
    val mimeType: String,
    val size: Long?,
)

internal data class MaterialChatRecord(
    val sessionId: String,
    val messageId: String,
    val turnSequence: Long?,
    val messageIndex: Int?,
    val role: String,
    val text: String,
    val createdAtEpochMillis: Long?,
    val status: String?,
    val author: String?,
    val attachments: List<MaterialChatAttachmentRef>,
) {
    val isUser: Boolean get() = role.equals("USER", ignoreCase = true)
}

internal data class MaterialChatAnchorResult(
    val requested: Boolean,
    val anchorFound: Boolean,
    val messageIndex: Int?,
    val matchedAttachmentId: String?,
)

internal data class MaterialParsedSummary(
    val fromTurnInclusive: Long?,
    val toTurnInclusive: Long?,
    val text: String,
)

internal data class MaterialParsedCheckpoint(
    val displayNumber: Int?,
    val boundaryTurnSequence: Long?,
    val createdAtEpochMillis: Long?,
)

internal data class MaterialParsedToolResult(
    val toolName: String,
    val state: String?,
    val argumentsSummary: String?,
    val resultSummary: String?,
    val resultText: String?,
    val resultAvailable: Boolean,
)

internal data class ExportDocumentRequest(
    val suggestedName: String,
    val mimeType: String,
)

internal class CreateMaterialDocumentContract : ActivityResultContract<ExportDocumentRequest, Uri?>() {
    override fun createIntent(context: Context, input: ExportDocumentRequest): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_TITLE, input.suggestedName)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

internal sealed interface MaterialActionTarget {
    data class OrdinaryFile(val entry: MaterialEntry) : MaterialActionTarget
    data class ArchiveItem(val item: MaterialArchiveItem, val session: MaterialSession?) : MaterialActionTarget
    data class SessionJsonl(val session: MaterialSession, val category: MaterialCategory) : MaterialActionTarget
}

internal class MaterialPendingPicker {
    var treeRequestId by mutableStateOf<String?>(null)
    var treeLaunched = false
    var exportTarget: MaterialActionTarget? = null

    companion object {
        val Saver = Saver<MaterialPendingPicker, Bundle>(
            save = { pending ->
                Bundle().apply {
                    putString("treeId", pending.treeRequestId)
                    putBoolean("treeLaunched", pending.treeLaunched)
                    when (val target = pending.exportTarget) {
                        is MaterialActionTarget.OrdinaryFile -> {
                            val ref = target.entry.ref
                            putString("kind", "file")
                            putString("root", ref.rootKey)
                            putStringArrayList("ids", ArrayList(ref.documentIds))
                            putString("fingerprint", ref.fingerprint)
                            putString("name", ref.observedName ?: target.entry.name)
                            ref.fingerprintLimit?.let { putLong("limit", it) }
                        }
                        is MaterialActionTarget.ArchiveItem -> {
                            val key = target.item.key
                            putString("kind", "archive")
                            putString("session", key.sessionId)
                            putString("category", key.category.name)
                            putString("record", key.recordId)
                            putString("message", key.messageId)
                        }
                        is MaterialActionTarget.SessionJsonl -> {
                            putString("kind", "session")
                            putString("session", target.session.id)
                            putString("category", target.category.name)
                        }
                        null -> Unit
                    }
                }
            },
            restore = { bundle ->
                MaterialPendingPicker().apply {
                    treeRequestId = bundle.getString("treeId")
                    treeLaunched = bundle.getBoolean("treeLaunched")
                    val category = MaterialCategory.entries.firstOrNull { it.name == bundle.getString("category") }
                    val session = bundle.getString("session")?.let { MaterialSession(it, null, "", 0L) }
                    exportTarget = when (bundle.getString("kind")) {
                        "file" -> {
                            val root = bundle.getString("root")
                            val ids = bundle.getStringArrayList("ids")
                            val name = bundle.getString("name")
                            if (root == null || ids == null || name == null) null else {
                                val ref = MaterialRef(root, ids, bundle.getString("fingerprint"), name,
                                    if (bundle.containsKey("limit")) bundle.getLong("limit") else null)
                                MaterialActionTarget.OrdinaryFile(MaterialEntry(ref, emptyList(), name, "application/octet-stream",
                                    MaterialCategory.USER_FILE, null, null, null))
                            }
                        }
                        "archive" -> {
                            val record = bundle.getString("record")
                            if (session == null || category == null || record == null) null else {
                                val key = MaterialArchiveKey(session.id, category, record, bundle.getString("message"))
                                MaterialActionTarget.ArchiveItem(MaterialArchiveItem(key, null, "application/octet-stream", null), session)
                            }
                        }
                        "session" -> if (session != null && category != null) MaterialActionTarget.SessionJsonl(session, category) else null
                        else -> null
                    }
                }
            },
        )
    }
}

private val PreviewableTextExtensions = setOf(
    "txt", "md", "markdown", "json", "jsonl", "ndjson", "csv", "tsv", "log",
    "xml", "yaml", "yml", "ini", "conf", "cfg", "properties", "toml",
    "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "htm", "css", "sql", "sh", "ps1",
)

private val MonospaceExtensions = setOf(
    "json", "jsonl", "ndjson", "xml", "yaml", "yml", "toml", "ini", "conf",
    "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "sql", "sh", "ps1", "log",
)

internal fun fileExtensionLower(name: String): String =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { '.' in name } ?: ""

internal fun isPdfFile(mimeType: String, name: String): Boolean =
    mimeType.equals("application/pdf", ignoreCase = true) || fileExtensionLower(name) == "pdf"

internal fun isImageFile(mimeType: String, name: String): Boolean =
    mimeType.startsWith("image/", ignoreCase = true) ||
        fileExtensionLower(name) in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

internal fun isAudioFile(mimeType: String, name: String): Boolean =
    mimeType.startsWith("audio/", ignoreCase = true) ||
        fileExtensionLower(name) in setOf("mp3", "m4a", "wav", "ogg", "opus", "aac", "flac", "amr")

internal fun isVideoFile(mimeType: String, name: String): Boolean =
    mimeType.startsWith("video/", ignoreCase = true) ||
        fileExtensionLower(name) in setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp")

internal fun isMarkdownFile(mimeType: String, name: String): Boolean {
    val lowerMime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    if (lowerMime == "text/markdown" || lowerMime == "text/x-markdown" || lowerMime == "application/markdown") {
        return true
    }
    return fileExtensionLower(name) in setOf("md", "markdown")
}

internal fun resolveVideoMimeType(mimeType: String, name: String): String? {
    val normalized = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    if (normalized.startsWith("video/") && normalized != "video/*" && normalized.length > "video/".length) {
        return normalized
    }
    return when (fileExtensionLower(name)) {
        "mp4" -> "video/mp4"
        "m4v" -> "video/x-m4v"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "3gp" -> "video/3gpp"
        else -> null
    }
}

internal fun isPreviewableTextFile(mimeType: String, name: String): Boolean {
    if (isPdfFile(mimeType, name) || isImageFile(mimeType, name) || isAudioFile(mimeType, name) || isVideoFile(mimeType, name)) {
        return false
    }
    if (isMarkdownFile(mimeType, name)) return true
    val lowerMime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    if (lowerMime.startsWith("text/") ||
        lowerMime == "application/json" ||
        lowerMime == "application/x-ndjson" ||
        lowerMime == "application/xml" ||
        lowerMime == "application/javascript"
    ) {
        return true
    }
    return fileExtensionLower(name) in PreviewableTextExtensions
}

internal fun isEditableTextFile(mimeType: String, name: String): Boolean =
    isPreviewableTextFile(mimeType, name)

internal fun isMonospacePreviewFile(mimeType: String, name: String): Boolean {
    val lowerMime = mimeType.lowercase(Locale.ROOT)
    return lowerMime == "application/json" ||
        lowerMime == "application/x-ndjson" ||
        lowerMime == "application/xml" ||
        fileExtensionLower(name) in MonospaceExtensions
}

internal fun formatRecentTextSnippet(raw: String): String? {
    val lines = raw.lineSequence()
        .map { line ->
            buildString(line.length) {
                for (ch in line) {
                    if (!ch.isISOControl() || ch == '\t') append(if (ch == '\t') ' ' else ch)
                }
            }.trim()
        }
        .filter { it.isNotEmpty() }
        .take(4)
        .toList()
    if (lines.isEmpty()) return null
    return lines.joinToString("\n").take(140).trim().takeIf { it.isNotEmpty() }
}

internal fun guessMimeTypeForNewFile(name: String): String = when (fileExtensionLower(name)) {
    "md", "markdown" -> "text/markdown"
    "json" -> "application/json"
    "jsonl", "ndjson" -> "application/x-ndjson"
    "csv" -> "text/csv"
    "xml" -> "application/xml"
    "html", "htm" -> "text/html"
    else -> "text/plain"
}

internal fun classifyMaterialType(
    mimeType: String,
    name: String,
    category: MaterialCategory,
): MaterialTypeFilter = when (category) {
    MaterialCategory.CHAT -> MaterialTypeFilter.CHAT
    MaterialCategory.SUMMARY -> MaterialTypeFilter.SUMMARY
    MaterialCategory.CHECKPOINT -> MaterialTypeFilter.CHECKPOINT
    MaterialCategory.TOOL_RESULT -> MaterialTypeFilter.TOOL_RESULT
    MaterialCategory.USER_FILE, MaterialCategory.WORKSPACE, MaterialCategory.ATTACHMENT -> when {
        isImageFile(mimeType, name) -> MaterialTypeFilter.IMAGE
        isAudioFile(mimeType, name) -> MaterialTypeFilter.AUDIO
        isVideoFile(mimeType, name) -> MaterialTypeFilter.VIDEO
        else -> MaterialTypeFilter.DOCUMENT
    }
}

internal fun validateMaterialName(
    rawName: String,
    siblingNames: Collection<String>,
    currentName: String? = null,
): MaterialNameValidation {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty() ||
        trimmed == "." ||
        trimmed == ".." ||
        trimmed.length > 120 ||
        trimmed.any { it == '/' || it == '\\' || it.isISOControl() }
    ) {
        return MaterialNameValidation.INVALID
    }
    if (currentName != null && trimmed == currentName) {
        return MaterialNameValidation.VALID
    }
    if (siblingNames.any { it == trimmed }) {
        return MaterialNameValidation.DUPLICATE
    }
    return MaterialNameValidation.VALID
}

internal fun sortMaterialEntries(
    entries: List<MaterialEntry>,
    order: MaterialSortOrder,
    locale: Locale = Locale.getDefault(),
): List<MaterialEntry> = when (order) {
    MaterialSortOrder.DEFAULT -> entries.sortedWith(
        compareByDescending<MaterialEntry> { it.directory }
            .thenByDescending { it.modifiedEpochMillis ?: Long.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )
    MaterialSortOrder.NAME -> {
        val collator = Collator.getInstance(locale)
        entries.sortedWith(
            compareByDescending<MaterialEntry> { it.directory }
                .thenComparator { a, b -> collator.compare(a.name, b.name) },
        )
    }
    MaterialSortOrder.MODIFIED -> entries.sortedWith(
        compareByDescending<MaterialEntry> { it.directory }
            .thenByDescending { it.modifiedEpochMillis ?: Long.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )
}

internal fun sortMaterialNodes(
    nodes: List<MaterialNode>,
    order: MaterialSortOrder,
    locale: Locale = Locale.getDefault(),
): List<MaterialNode> = when (order) {
    MaterialSortOrder.DEFAULT -> nodes.sortedWith(
        compareByDescending<MaterialNode> { it.modifiedEpochMillis ?: Long.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName },
    )
    MaterialSortOrder.NAME -> {
        val collator = Collator.getInstance(locale)
        nodes.sortedWith { a, b -> collator.compare(a.displayName, b.displayName) }
    }
    MaterialSortOrder.MODIFIED -> nodes.sortedWith(
        compareByDescending<MaterialNode> { it.modifiedEpochMillis ?: Long.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName },
    )
}

internal fun filterMaterialNodes(
    nodes: List<MaterialNode>,
    query: String,
): List<MaterialNode> {
    val normalized = query.trim()
    if (normalized.isEmpty()) return nodes
    return nodes.filter { node ->
        when (node) {
            is MaterialNode.File -> node.entry.name.contains(normalized, ignoreCase = true) ||
                node.entry.path.any { it.contains(normalized, ignoreCase = true) } ||
                node.entry.mimeType.contains(normalized, ignoreCase = true)
            is MaterialNode.ArchiveRecord -> node.displayName.contains(normalized, ignoreCase = true) ||
                node.sessionTitle?.contains(normalized, ignoreCase = true) == true ||
                node.item.mimeType.contains(normalized, ignoreCase = true) ||
                node.item.key.recordId.contains(normalized, ignoreCase = true)
            is MaterialNode.SessionTranscript -> node.displayName.contains(normalized, ignoreCase = true) ||
                node.session.id.contains(normalized, ignoreCase = true)
        }
    }
}

private val MaterialJson = Json { ignoreUnknownKeys = true }

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.longVal(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.intVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.boolVal(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun parseSessionChatJsonl(jsonl: String): List<MaterialChatRecord> {
    if (jsonl.isBlank()) return emptyList()
    return jsonl.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line ->
            val obj = runCatching { MaterialJson.parseToJsonElement(line) as? JsonObject }.getOrNull()
                ?: return@mapNotNull null
            val messageId = obj.str("messageId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val sessionId = obj.str("sessionId").orEmpty()
            val role = obj.str("role").orEmpty()
            val text = obj.str("text").orEmpty()
            val attachments = (obj["attachments"] as? JsonArray).orEmpty().mapNotNull { elem: JsonElement ->
                val aObj = elem as? JsonObject ?: return@mapNotNull null
                val id = aObj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MaterialChatAttachmentRef(
                    id = id,
                    mimeType = aObj.str("mimeType").orEmpty(),
                    size = aObj.longVal("size"),
                )
            }
            MaterialChatRecord(
                sessionId = sessionId,
                messageId = messageId,
                turnSequence = obj.longVal("turnSequence"),
                messageIndex = obj.intVal("messageIndex"),
                role = role,
                text = text,
                createdAtEpochMillis = obj.longVal("createdAtEpochMillis"),
                status = obj.str("status"),
                author = obj.str("author"),
                attachments = attachments,
            )
        }
        .toList()
}

/**
 * Resolves an exact message anchor inside a session transcript.
 * Never falls back to the last message when anchorMessageId is missing (anchorFound == false).
 */
internal fun resolveMaterialChatAnchor(
    records: List<MaterialChatRecord>,
    anchorMessageId: String?,
    anchorRecordId: String?,
): MaterialChatAnchorResult {
    val targetMessageId = anchorMessageId?.takeIf { it.isNotBlank() }
        ?: return MaterialChatAnchorResult(
            requested = false,
            anchorFound = false,
            messageIndex = null,
            matchedAttachmentId = null,
        )
    val index = records.indexOfFirst { it.messageId == targetMessageId }
    if (index < 0) {
        return MaterialChatAnchorResult(
            requested = true,
            anchorFound = false,
            messageIndex = null,
            matchedAttachmentId = null,
        )
    }
    val record = records[index]
    val targetAttachmentId = anchorRecordId?.takeIf { it.isNotBlank() && it != targetMessageId }
    if (targetAttachmentId != null && record.attachments.isNotEmpty() &&
        record.attachments.none { it.id == targetAttachmentId }
    ) {
        return MaterialChatAnchorResult(
            requested = true,
            anchorFound = false,
            messageIndex = null,
            matchedAttachmentId = null,
        )
    }
    return MaterialChatAnchorResult(
        requested = true,
        anchorFound = true,
        messageIndex = index,
        matchedAttachmentId = targetAttachmentId?.takeIf { id -> record.attachments.any { it.id == id } },
    )
}

internal fun parseSummaryJson(rawJson: String): MaterialParsedSummary? {
    val obj = runCatching { MaterialJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
    val text = obj.str("text") ?: return null
    return MaterialParsedSummary(
        fromTurnInclusive = obj.longVal("fromTurnInclusive"),
        toTurnInclusive = obj.longVal("toTurnInclusive"),
        text = text,
    )
}

internal fun parseCheckpointJson(rawJson: String): MaterialParsedCheckpoint? {
    val obj = runCatching { MaterialJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
    return MaterialParsedCheckpoint(
        displayNumber = obj.intVal("displayNumber"),
        boundaryTurnSequence = obj.longVal("boundaryTurnSequence"),
        createdAtEpochMillis = obj.longVal("createdAtEpochMillis"),
    )
}

internal fun parseToolResultJson(rawJson: String): MaterialParsedToolResult? {
    val obj = runCatching { MaterialJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
    val toolName = obj.str("toolName") ?: return null
    return MaterialParsedToolResult(
        toolName = toolName,
        state = obj.str("state"),
        argumentsSummary = obj.str("argumentsSummary"),
        resultSummary = obj.str("resultSummary"),
        resultText = obj.str("result"),
        resultAvailable = obj.boolVal("resultAvailable") ?: (obj.str("result") != null),
    )
}

/**
 * Builds a system share chooser intent with read-only URI grant scoped strictly to the user-selected target.
 */
internal fun buildMaterialShareIntent(share: MaterialShare, chooserTitle: String): Intent {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = share.mimeType.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_STREAM, share.uri)
        putExtra(Intent.EXTRA_TITLE, share.displayName)
        clipData = ClipData.newRawUri(share.displayName, share.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun isAllowedExternalVideoContentUri(
    scheme: String?,
    authority: String?,
    path: String?,
    expectedAuthority: String? = null,
): Boolean {
    if (!scheme.equals("content", ignoreCase = true)) return false
    val cleanAuthority = authority?.trim().orEmpty()
    if (cleanAuthority.isEmpty()) return false
    if (expectedAuthority != null && cleanAuthority != expectedAuthority) return false
    val cleanPath = path.orEmpty()
    if (cleanPath.isBlank()) return false
    val segments = cleanPath.split('/').filter { it.isNotEmpty() }
    if (segments.any { it.equals("tree", ignoreCase = true) || it == ".." }) return false
    return true
}

/**
 * Builds a system ACTION_VIEW chooser intent for an app-verified read-only video content URI.
 * Rejects file:// URIs, SAF tree URIs, unexpected authorities, and non-video MIME types.
 */
internal fun buildMaterialVideoViewIntent(
    share: MaterialShare,
    chooserTitle: String,
    expectedAuthority: String? = null,
): Intent? {
    val view = buildMaterialVideoTargetIntent(share, expectedAuthority) ?: return null
    return Intent.createChooser(view, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun buildMaterialVideoTargetIntent(share: MaterialShare, expectedAuthority: String?): Intent? {
    val uri = share.uri
    if (DocumentsContract.isTreeUri(uri)) return null
    if (!isAllowedExternalVideoContentUri(uri.scheme, uri.authority, uri.path, expectedAuthority)) return null
    val resolvedMime = resolveVideoMimeType(share.mimeType, share.displayName) ?: return null
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, resolvedMime)
        clipData = ClipData.newRawUri(share.displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun hasMaterialVideoHandler(context: Context, view: Intent): Boolean = try {
    context.packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
} catch (_: Exception) {
    false
}

private fun isMaterialVideoShareForTarget(share: MaterialShare, target: MaterialActionTarget): Boolean {
    val segments = share.uri.pathSegments
    fun isUuid(value: String): Boolean = try {
        UUID.fromString(value).toString() == value
    } catch (_: IllegalArgumentException) {
        false
    }
    return when (target) {
        is MaterialActionTarget.OrdinaryFile ->
            segments.size == 2 && segments[0] == "video" && isUuid(segments[1])
        is MaterialActionTarget.ArchiveItem ->
            segments.size == 3 && segments[0] == "materials" && isUuid(segments[1]) && segments[2] == share.displayName
        is MaterialActionTarget.SessionJsonl -> false
    }
}

@StringRes
internal fun materialCategoryLabelRes(category: MaterialCategory): Int = when (category) {
    MaterialCategory.CHAT -> R.string.ms_cat_chat
    MaterialCategory.SUMMARY -> R.string.ms_cat_summary
    MaterialCategory.CHECKPOINT -> R.string.ms_cat_checkpoint
    MaterialCategory.TOOL_RESULT -> R.string.ms_cat_tool_result
    MaterialCategory.ATTACHMENT -> R.string.ms_cat_attachment
    MaterialCategory.WORKSPACE -> R.string.ms_cat_workspace
    MaterialCategory.USER_FILE -> R.string.ms_cat_user_file
}

@StringRes
internal fun materialResultMessageRes(result: MaterialResult<*>): Int = when (result) {
    is MaterialResult.Success -> R.string.ms_toast_saved
    MaterialResult.NoDirectory -> R.string.ms_err_no_directory
    MaterialResult.Denied -> R.string.ms_err_denied
    MaterialResult.Unavailable -> R.string.ms_err_unavailable
    MaterialResult.Conflict -> R.string.ms_err_conflict
    MaterialResult.TooLarge -> R.string.ms_err_too_large
    MaterialResult.Uncertain -> R.string.ms_err_uncertain
    MaterialResult.Failed -> R.string.ms_err_failed
}

internal suspend fun readBoundedText(input: InputStream, maxBytes: Long): Pair<String, Boolean> =
    withContext(Dispatchers.IO) {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        var truncated = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            val remaining = maxBytes - total
            if (remaining <= 0L) {
                truncated = true
                break
            }
            val take = minOf(n.toLong(), remaining).toInt()
            out.write(buf, 0, take)
            total += take
            if (take < n) {
                truncated = true
                break
            }
        }
        out.toString(Charsets.UTF_8.name()) to truncated
    }

internal suspend fun copyStreamBounded(input: InputStream, output: java.io.OutputStream, maxBytes: Long) {
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buf)
        if (n < 0) break
        if (n == 0) continue
        if (total > maxBytes - n) throw IOException("Stream exceeds limit")
        output.write(buf, 0, n)
        total += n
    }
    output.flush()
}

@Stable
internal class MaterialSpaceController(
    private val context: Context,
    private val service: ElymBotUiService,
    private val scope: CoroutineScope,
    private val launchExportPicker: (ExportDocumentRequest) -> Unit,
    private val launchShareIntent: (Intent) -> Boolean,
    private val pendingPicker: MaterialPendingPicker = MaterialPendingPicker(),
    private val launchViewIntent: (Intent) -> Boolean = launchShareIntent,
    private val canLaunchViewIntent: (Intent) -> Boolean = { hasMaterialVideoHandler(context, it) },
) {
    val files: MaterialFiles? get() = service.materialFiles
    val archive: MaterialArchive? get() = service.materialArchive

    var tab by mutableStateOf(MaterialSpaceTab.DIRECTORY)
    var sortOrder by mutableStateOf(MaterialSortOrder.DEFAULT)
    var routeStack by mutableStateOf<List<MaterialRoute>>(listOf(MaterialRoute.Home))
        private set
    val currentRoute: MaterialRoute get() = routeStack.lastOrNull() ?: MaterialRoute.Home

    var loading by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    var rootEntry by mutableStateOf<MaterialEntry?>(null)
        private set
    var rootAccessError by mutableStateOf<MaterialResult<*>?>(null)
        private set
    val directoryChildren = mutableStateMapOf<List<String>, List<MaterialEntry>>()
    val loadingDirectories = mutableStateMapOf<List<String>, Boolean>()
    private var scanQueue by mutableStateOf<List<MaterialRef>?>(null)
    private val scannedDirectories = mutableSetOf<List<String>>()
    var scanning by mutableStateOf(false)
        private set

    var sessions by mutableStateOf<List<MaterialSession>>(emptyList())
        private set
    val archiveItems = mutableStateMapOf<Pair<String, MaterialCategory>, List<MaterialArchiveItem>>()
    private val archiveBefore = mutableStateMapOf<Pair<String, MaterialCategory>, MaterialArchiveCursor>()
    private val archiveCounts = mutableStateMapOf<String, Map<MaterialCategory, Int>>()
    private val archiveSignatures = mutableMapOf<Pair<String, MaterialCategory>, String>()
    var archiveRevision by mutableIntStateOf(0)
        private set
    var fileRefreshRevision by mutableIntStateOf(0)
        private set
    var nodeRevision by mutableIntStateOf(0)
        private set
    val availabilityByKey = mutableStateMapOf<MaterialArchiveKey, MaterialAvailability>()
    var recentCards by mutableStateOf<List<MaterialRecentCard>>(emptyList())
        private set

    var dataRevision by mutableIntStateOf(0)
        private set

    @get:StringRes
    var toastMessageRes by mutableStateOf<Int?>(null)
        private set
    var toastTick by mutableIntStateOf(0)
        private set

    @get:StringRes
    var errorMessageRes by mutableStateOf<Int?>(null)
        private set

    val pickingTree: Boolean get() = pendingPicker.treeRequestId != null
    private var pendingExportTarget: MaterialActionTarget?
        get() = pendingPicker.exportTarget
        set(value) { pendingPicker.exportTarget = value }
    private var refreshJob: Job? = null
    private var refreshGeneration = 0
    var archiveLoading by mutableStateOf(false)
        private set
    private val archiveLock = Mutex()
    private val scanLock = Mutex()
    private val previewCacheLock = Any()
    private val thumbnailCache = LruCache<String, ImageBitmap>(24)
    private val thumbnailFailed = LinkedHashMap<String, Boolean>(32, 0.75f, true)
    private val snippetCache = LruCache<String, String>(8)
    private val snippetFailed = LinkedHashMap<String, Boolean>(16, 0.75f, true)
    private val previewLoadSemaphore = Semaphore(2)
    var previewGeneration by mutableIntStateOf(0)
        private set
    private var rootGeneration = 0
    private var directoryRequestSequence = 0L
    private val directoryRequests = mutableMapOf<List<String>, Long>()
    private var directoryCheckSequence = 0L
    private val directoryChecks = mutableMapOf<List<String>, Long>()
    private val unavailableDirectories = mutableSetOf<List<String>>()
    private var directoryTopologyGeneration = 0
    private data class VisibleNodes(
        val owner: Any,
        val provider: (() -> List<MaterialNode>)?,
        val lastParents: List<MaterialRef> = emptyList(),
    )
    private val visibleNodes = mutableMapOf<MaterialRoute, VisibleNodes>()

    fun setVisibleMaterialNodesProvider(route: MaterialRoute, owner: Any, provider: () -> List<MaterialNode>) {
        if (route in routeStack) visibleNodes[route] = VisibleNodes(owner, provider)
    }

    fun clearVisibleMaterialNodesProvider(route: MaterialRoute, owner: Any) {
        val current = visibleNodes[route] ?: return
        if (current.owner !== owner) return
        if (route !in routeStack) {
            visibleNodes.remove(route)
            return
        }
        val parents = try {
            materialRefreshParentRefs(current.provider?.invoke().orEmpty(), rootEntry?.ref, directoryChildren)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            current.lastParents
        }
        visibleNodes[route] = VisibleNodes(owner, null, parents)
    }

    private fun pruneVisibleNodes() {
        visibleNodes.keys.removeAll { it !in routeStack }
    }

    fun clearPreviewCaches() {
        synchronized(previewCacheLock) {
            previewGeneration++
            thumbnailCache.evictAll()
            thumbnailFailed.clear()
            snippetCache.evictAll()
            snippetFailed.clear()
        }
    }

    var navigationGeneration by mutableIntStateOf(0)
        private set

    private fun invalidateRoot(error: MaterialResult<*>? = null) {
        if (rootEntry != null) navigationGeneration++
        rootGeneration++
        directoryTopologyGeneration++
        clearPreviewCaches()
        rootEntry = null
        rootAccessError = error
        directoryChildren.clear()
        loadingDirectories.clear()
        directoryRequests.clear()
        directoryChecks.clear()
        unavailableDirectories.clear()
        scanQueue = null
        scannedDirectories.clear()
        availabilityByKey.clear()
        recentCards = emptyList()
        if (routeStack.any { it is MaterialRoute.DocumentFolder || it is MaterialRoute.FilePreview }) {
            routeStack = listOf(MaterialRoute.Home)
            pruneVisibleNodes()
        }
        nodeRevision++
    }

    private fun replaceDirectorySnapshot(parent: MaterialRef, children: List<MaterialEntry>) {
        val key = parent.documentIds
        beginDirectoryCheck(parent)
        unavailableDirectories.remove(key)
        val stableChildren = stableMaterialChildren(children)
        val previous = directoryChildren[key]
        if (previous == stableChildren) return
        val discarded = mutableListOf<MaterialEntry>()
        if (previous != null) {
            val current = stableChildren.associateBy { it.ref.documentIds }
            val invalid = previous.filter { old ->
                val new = current[old.ref.documentIds]
                new == null || new.ref.rootKey != old.ref.rootKey || new.name != old.name ||
                    new.directory != old.directory || new.category != old.category
            }.map { it.ref }
            val invalidRoute = routeStack.indexOfFirst { route ->
                val ref = when (route) {
                    is MaterialRoute.DocumentFolder -> route.entry.ref
                    is MaterialRoute.FilePreview -> route.entry.ref
                    else -> null
                }
                ref != null && invalid.any {
                    it.rootKey == ref.rootKey && ref.documentIds.take(it.documentIds.size) == it.documentIds
                }
            }
            if (invalidRoute > 0) {
                routeStack = routeStack.take(invalidRoute)
                pruneVisibleNodes()
            }
            discarded += previous.filter { current[it.ref.documentIds] != it && !it.directory }
            for (removed in replacedMaterialDirectories(previous, stableChildren)) {
                directoryTopologyGeneration++
                val prefix = removed.documentIds
                scanQueue = scanQueue?.filterNot { it.documentIds.take(prefix.size) == prefix }
                scannedDirectories.removeAll { it.take(prefix.size) == prefix }
                loadingDirectories.keys.filter { it.take(prefix.size) == prefix }.forEach { loadingDirectories.remove(it) }
                directoryRequests.keys.filter { it.take(prefix.size) == prefix }.forEach { directoryRequests.remove(it) }
                directoryChecks.keys.filter { it.take(prefix.size) == prefix }.forEach { directoryChecks.remove(it) }
                unavailableDirectories.removeAll { it.take(prefix.size) == prefix }
                val subtreeKeys = directoryChildren.keys.filter { it.size >= prefix.size && it.take(prefix.size) == prefix }
                for (subtree in subtreeKeys) {
                    discarded += directoryChildren.remove(subtree).orEmpty().filterNot { it.directory }
                    loadingDirectories.remove(subtree)
                    scannedDirectories.remove(subtree)
                }
            }
        }
        discardDocumentPreviews(discarded)
        directoryChildren[key] = stableChildren
        nodeRevision++
    }

    private fun beginDirectoryCheck(ref: MaterialRef): Long = (++directoryCheckSequence).also {
        directoryChecks[ref.documentIds] = it
    }

    private fun isCurrentDirectoryCheck(ref: MaterialRef, check: Long): Boolean =
        isCurrentMaterialDirectoryCheck(check, directoryChecks[ref.documentIds]) && isCurrentDirectory(ref)

    private fun discardDocumentPreviews(discarded: List<MaterialEntry>) {
        if (discarded.isNotEmpty()) {
            synchronized(previewCacheLock) {
                for (entry in discarded) {
                    for (dimension in listOf(128, 360)) {
                        val cacheKey = documentThumbnailKey(entry, dimension)
                        thumbnailCache.remove(cacheKey)
                        thumbnailFailed.remove(cacheKey)
                    }
                    val cacheKey = documentSnippetKey(entry)
                    snippetCache.remove(cacheKey)
                    snippetFailed.remove(cacheKey)
                }
                // Discard in-flight loads of the removed content while retaining other cached previews.
                previewGeneration++
            }
        }
    }

    private fun markDirectoryUnavailable(ref: MaterialRef) {
        if (!isCurrentDirectory(ref)) return
        val key = ref.documentIds
        val firstFailure = key !in unavailableDirectories
        val previousPreviewGeneration = previewGeneration
        directoryTopologyGeneration++
        recentLoadGeneration++
        directoryRequests.remove(key)
        loadingDirectories.remove(key)
        val affectedRecents = recentCards.mapNotNull { it.entry }.filter {
            it.ref.rootKey == ref.rootKey && it.ref.documentIds.take(key.size) == key
        }
        if (affectedRecents.isNotEmpty()) {
            recentCards = recentCards.filterNot { card -> card.entry in affectedRecents }
            discardDocumentPreviews(affectedRecents)
        }
        // An empty snapshot prevents the folder screen from automatically retrying in a loop.
        replaceDirectorySnapshot(ref, emptyList())
        unavailableDirectories.add(key)
        if (firstFailure && previewGeneration == previousPreviewGeneration) {
            synchronized(previewCacheLock) { previewGeneration++ }
        }
        if (firstFailure) showToast(R.string.ms_err_unavailable)
    }

    private fun isBlockedDocument(ref: MaterialRef): Boolean = unavailableDirectories.any {
        ref.documentIds.take(it.size) == it
    }

    private suspend fun handleDirectoryAccessLost(ref: MaterialRef, result: MaterialResult<*>, check: Long) {
        val generation = rootGeneration
        val root = rootEntry ?: return
        val checked = try {
            files?.root() ?: MaterialResult.NoDirectory
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MaterialResult.Failed
        }
        currentCoroutineContext().ensureActive()
        if (generation != rootGeneration || !isCurrentDirectoryCheck(ref, check)) return
        when {
            materialAccessLost(checked) -> invalidateRoot(checked)
            checked is MaterialResult.Success && !sameMaterialRoot(root.ref, checked.value.ref) -> {
                invalidateRoot()
                loadRootAndWorkspace()
            }
            sameMaterialRoot(ref, root.ref) -> invalidateRoot(result)
            else -> markDirectoryUnavailable(ref)
        }
    }

    private fun replaceRootSnapshot(root: MaterialEntry, children: List<MaterialEntry>) {
        val previous = directoryChildren[root.ref.documentIds]
        if (previous != null && previous != stableMaterialChildren(children)) {
            // Results started against the old root listing must not restore removed subtrees.
            rootGeneration++
            loadingDirectories.clear()
            directoryRequests.clear()
            scanQueue = null
            scannedDirectories.clear()
        }
        rootEntry = root
        rootAccessError = null
        replaceDirectorySnapshot(root.ref, children)
    }

    private fun isCurrentDirectory(ref: MaterialRef): Boolean {
        val root = rootEntry ?: return false
        if (ref.rootKey != root.ref.rootKey) return false
        if (ref.documentIds == root.ref.documentIds) return true
        val parent = ref.documentIds.dropLast(1)
        return directoryChildren[parent].orEmpty().any {
            it.directory && it.ref.documentIds == ref.documentIds &&
                (ref.observedName == null || it.name == ref.observedName)
        }
    }

    fun documentThumbnailKey(entry: MaterialEntry, maxDimension: Int): String =
        "doc:${entry.ref.rootKey}:${entry.ref.documentIds.joinToString("/")}:${entry.modifiedEpochMillis}:${entry.size}:${entry.name}:$maxDimension"

    fun archiveThumbnailKey(item: MaterialArchiveItem, maxDimension: Int): String =
        "arc:${item.key.sessionId}:${item.key.messageId.orEmpty()}:${item.key.recordId}:${item.modifiedEpochMillis}:${item.size}:${item.label.orEmpty()}:$maxDimension"

    fun documentSnippetKey(entry: MaterialEntry): String =
        "snip:${entry.ref.rootKey}:${entry.ref.documentIds.joinToString("/")}:${entry.modifiedEpochMillis}:${entry.size}:${entry.name}"

    fun cachedThumbnail(cacheKey: String): ImageBitmap? = synchronized(previewCacheLock) {
        thumbnailCache.get(cacheKey)
    }

    fun cachedSnippet(cacheKey: String): String? = synchronized(previewCacheLock) {
        snippetCache.get(cacheKey)
    }

    private fun markThumbnailFailed(cacheKey: String, generation: Int) {
        synchronized(previewCacheLock) {
            if (generation != previewGeneration) return
            thumbnailCache.remove(cacheKey)
            thumbnailFailed[cacheKey] = true
            while (thumbnailFailed.size > 48) {
                val oldest = thumbnailFailed.keys.firstOrNull() ?: break
                thumbnailFailed.remove(oldest)
            }
        }
    }

    private fun markSnippetFailed(cacheKey: String, generation: Int) {
        synchronized(previewCacheLock) {
            if (generation != previewGeneration) return
            snippetCache.remove(cacheKey)
            snippetFailed[cacheKey] = true
            while (snippetFailed.size > 24) {
                val oldest = snippetFailed.keys.firstOrNull() ?: break
                snippetFailed.remove(oldest)
            }
        }
    }

    suspend fun loadDocumentThumbnail(entry: MaterialEntry, maxDimension: Int): ImageBitmap? {
        if (rootEntry?.ref?.rootKey != entry.ref.rootKey || isBlockedDocument(entry.ref)) return null
        if (entry.directory || entry.category.managed || !isImageFile(entry.mimeType, entry.name)) return null
        if (entry.size != null && entry.size > MATERIAL_THUMBNAIL_MAX_BYTES) return null
        val cacheKey = documentThumbnailKey(entry, maxDimension)
        val generation = synchronized(previewCacheLock) {
            thumbnailCache.get(cacheKey)?.let { return it }
            if (thumbnailFailed.containsKey(cacheKey)) return null
            previewGeneration
        }
        val mf = files ?: return null
        return previewLoadSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            synchronized(previewCacheLock) {
                if (generation != previewGeneration) return@withPermit null
                thumbnailCache.get(cacheKey)?.let { return@withPermit it }
                if (thumbnailFailed.containsKey(cacheKey)) return@withPermit null
            }
            val inspection = mf.inspect(entry.ref, MATERIAL_THUMBNAIL_MAX_BYTES)
            currentCoroutineContext().ensureActive()
            val inspected = when (val res = inspection) {
                is MaterialResult.Success -> res.value
                else -> {
                    markThumbnailFailed(cacheKey, generation)
                    return@withPermit null
                }
            }
            if (inspected.directory || inspected.category.managed) {
                markThumbnailFailed(cacheKey, generation)
                return@withPermit null
            }
            val decoded = when (
                val res = mf.read(inspected.ref, MATERIAL_THUMBNAIL_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_THUMBNAIL_MAX_BYTES)
                    try {
                        decodeSampledBitmapFromFile(temp, maxDimension)
                    } finally {
                        temp.delete()
                    }
                }
            ) {
                is MaterialResult.Success -> res.value
                else -> null
            }
            currentCoroutineContext().ensureActive()
            if (decoded != null) {
                synchronized(previewCacheLock) {
                    if (generation != previewGeneration) return@withPermit null
                    thumbnailFailed.remove(cacheKey)
                    thumbnailCache.put(cacheKey, decoded)
                }
            } else {
                markThumbnailFailed(cacheKey, generation)
            }
            synchronized(previewCacheLock) { decoded.takeIf { generation == previewGeneration } }
        }
    }

    suspend fun loadArchiveImageThumbnail(item: MaterialArchiveItem, maxDimension: Int): ImageBitmap? {
        if (item.key.category != MaterialCategory.ATTACHMENT) return null
        val resolvedAvailability = availabilityByKey[item.key] ?: item.availability
        if (resolvedAvailability == MaterialAvailability.UNAVAILABLE) return null
        if (!isImageFile(item.mimeType, item.label.orEmpty())) return null
        if (item.size != null && item.size > MATERIAL_THUMBNAIL_MAX_BYTES) return null
        val cacheKey = archiveThumbnailKey(item, maxDimension)
        val generation = synchronized(previewCacheLock) {
            thumbnailCache.get(cacheKey)?.let { return it }
            if (thumbnailFailed.containsKey(cacheKey)) return null
            previewGeneration
        }
        val arc = archive ?: return null
        return previewLoadSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            synchronized(previewCacheLock) {
                if (generation != previewGeneration) return@withPermit null
                thumbnailCache.get(cacheKey)?.let { return@withPermit it }
                if (thumbnailFailed.containsKey(cacheKey)) return@withPermit null
            }
            if ((availabilityByKey[item.key] ?: item.availability) == MaterialAvailability.UNAVAILABLE) {
                markThumbnailFailed(cacheKey, generation)
                return@withPermit null
            }
            val res = try {
                arc.read(item.key, MATERIAL_THUMBNAIL_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_THUMBNAIL_MAX_BYTES)
                    try {
                        decodeSampledBitmapFromFile(temp, maxDimension)
                    } finally {
                        temp.delete()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MaterialResult.Unavailable
            }
            currentCoroutineContext().ensureActive()
            when (res) {
                is MaterialResult.Success -> {
                    val bmp = res.value
                    if (bmp != null) {
                        synchronized(previewCacheLock) {
                            if (generation != previewGeneration) return@withPermit null
                            thumbnailFailed.remove(cacheKey)
                            thumbnailCache.put(cacheKey, bmp)
                        }
                    } else {
                        markThumbnailFailed(cacheKey, generation)
                    }
                    synchronized(previewCacheLock) { bmp.takeIf { generation == previewGeneration } }
                }
                MaterialResult.Unavailable -> {
                    synchronized(previewCacheLock) {
                        if (generation == previewGeneration) {
                            availabilityByKey[item.key] = MaterialAvailability.UNAVAILABLE
                            nodeRevision++
                        }
                    }
                    markThumbnailFailed(cacheKey, generation)
                    null
                }
                else -> {
                    markThumbnailFailed(cacheKey, generation)
                    null
                }
            }
        }
    }

    suspend fun loadRecentDocumentSnippet(entry: MaterialEntry): String? {
        if (rootEntry?.ref?.rootKey != entry.ref.rootKey || isBlockedDocument(entry.ref)) return null
        if (entry.directory || entry.category.managed || !isPreviewableTextFile(entry.mimeType, entry.name)) return null
        if (entry.size != null && entry.size > MATERIAL_RECENT_SNIPPET_MAX_FILE_BYTES) return null
        val cacheKey = documentSnippetKey(entry)
        val generation = synchronized(previewCacheLock) {
            snippetCache.get(cacheKey)?.let { return it }
            if (snippetFailed.containsKey(cacheKey)) return null
            previewGeneration
        }
        val mf = files ?: return null
        return previewLoadSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            synchronized(previewCacheLock) {
                if (generation != previewGeneration) return@withPermit null
                snippetCache.get(cacheKey)?.let { return@withPermit it }
                if (snippetFailed.containsKey(cacheKey)) return@withPermit null
            }
            val inspection = mf.inspect(entry.ref, MATERIAL_RECENT_SNIPPET_MAX_FILE_BYTES)
            currentCoroutineContext().ensureActive()
            val inspected = when (val res = inspection) {
                is MaterialResult.Success -> res.value
                else -> {
                    markSnippetFailed(cacheKey, generation)
                    return@withPermit null
                }
            }
            if (inspected.directory || inspected.category.managed) {
                markSnippetFailed(cacheKey, generation)
                return@withPermit null
            }
            val snippet = when (
                val res = mf.read(inspected.ref, MATERIAL_RECENT_SNIPPET_MAX_FILE_BYTES, { true }) { input ->
                    readBoundedText(input, MATERIAL_RECENT_SNIPPET_READ_BYTES).first
                }
            ) {
                is MaterialResult.Success -> formatRecentTextSnippet(res.value)
                else -> null
            }
            currentCoroutineContext().ensureActive()
            if (snippet != null) {
                synchronized(previewCacheLock) {
                    if (generation != previewGeneration) return@withPermit null
                    snippetFailed.remove(cacheKey)
                    snippetCache.put(cacheKey, snippet)
                }
            } else {
                markSnippetFailed(cacheKey, generation)
            }
            synchronized(previewCacheLock) { snippet.takeIf { generation == previewGeneration } }
        }
    }

    fun showToast(@StringRes res: Int) {
        toastMessageRes = res
        toastTick++
    }

    fun clearToast() {
        toastMessageRes = null
    }

    fun showError(@StringRes res: Int) {
        clearToast()
        errorMessageRes = res
    }

    fun dismissError() {
        errorMessageRes = null
    }

    fun push(route: MaterialRoute) {
        if (currentRoute == route) return
        routeStack = routeStack + route
        if (route is MaterialRoute.DocumentFolder) {
            loadDirectory(route.entry.ref, retryUnavailable = true)
        }
    }

    fun replaceTop(route: MaterialRoute) {
        routeStack = routeStack.dropLast(1) + route
        pruneVisibleNodes()
    }

    fun pop(): Boolean {
        if (routeStack.size <= 1) return false
        routeStack = routeStack.dropLast(1)
        pruneVisibleNodes()
        return true
    }

    fun selectTab(next: MaterialSpaceTab) {
        tab = next
        if (currentRoute !is MaterialRoute.Home) {
            routeStack = listOf(MaterialRoute.Home)
            pruneVisibleNodes()
        }
    }

    fun openFile(entry: MaterialEntry) {
        if (entry.directory) {
            push(MaterialRoute.DocumentFolder(entry))
            return
        }
        push(MaterialRoute.FilePreview(entry))
        scope.launch {
            val arc = archive ?: return@launch
            runCatching { arc.markRecent(MaterialRecent.Document(entry.ref)) }
            reloadRecents()
        }
    }

    fun openArchiveItem(item: MaterialArchiveItem) {
        val session = sessions.firstOrNull { it.id == item.key.sessionId }
        if (item.key.category == MaterialCategory.CHAT && session != null) {
            openSessionChat(session, initialRaw = false, anchorMessageId = item.key.messageId, anchorRecordId = item.key.recordId)
            return
        }
        push(MaterialRoute.ArchivePreview(item, session))
        scope.launch {
            val arc = archive ?: return@launch
            runCatching { arc.markRecent(MaterialRecent.Archive(item.key)) }
            reloadRecents()
        }
    }

    fun openSessionChat(
        session: MaterialSession,
        initialRaw: Boolean = false,
        anchorMessageId: String? = null,
        anchorRecordId: String? = null,
    ) {
        push(
            MaterialRoute.SessionChatPreview(
                session = session,
                initialRaw = initialRaw,
                anchorMessageId = anchorMessageId,
                anchorRecordId = anchorRecordId,
            ),
        )
        scope.launch {
            val arc = archive ?: return@launch
            val anchorKey = MaterialArchiveKey(
                sessionId = session.id,
                category = MaterialCategory.CHAT,
                recordId = anchorMessageId.orEmpty(),
                messageId = anchorMessageId,
            )
            if (anchorMessageId != null) {
                runCatching { arc.markRecent(MaterialRecent.Archive(anchorKey)) }
                reloadRecents()
            }
        }
    }

    fun refreshAll() {
        refreshJob?.cancel()
        val generation = ++refreshGeneration
        refreshJob = scope.launch {
            loading = rootEntry == null
            try {
                loadRootAndWorkspace()
                currentCoroutineContext().ensureActive()
                refreshVisibleDirectories()
                currentCoroutineContext().ensureActive()
                if (currentRoute is MaterialRoute.FilePreview) fileRefreshRevision++
                loadArchiveMetadata()
                currentCoroutineContext().ensureActive()
                reloadRecents(refreshDocuments = true)
                currentCoroutineContext().ensureActive()
                archive?.let { arc -> archiveLock.withLock { refreshLoadedArchive(arc) } }
            } finally {
                if (generation == refreshGeneration) loading = false
            }
        }
    }

    private suspend fun loadArchiveMetadata() {
        val arc = archive ?: run {
            sessions = emptyList()
            archiveItems.clear()
            archiveBefore.clear()
            archiveCounts.clear()
            archiveSignatures.clear()
            return
        }
        val loadedSessions = try {
            arc.sessions()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        archiveLock.withLock {
        if (sessions != loadedSessions) {
            val currentIds = loadedSessions.mapTo(mutableSetOf()) { it.id }
            val removedIds = sessions.filterNot { it.id in currentIds }.mapTo(mutableSetOf()) { it.id }
            sessions = loadedSessions
            archiveItems.keys.filter { it.first in removedIds }.forEach { archiveItems.remove(it) }
            archiveBefore.keys.filter { it.first in removedIds }.forEach { archiveBefore.remove(it) }
            archiveSignatures.keys.removeAll { it.first in removedIds }
            removedIds.forEach { archiveCounts.remove(it) }
            availabilityByKey.keys.filter { it.sessionId in removedIds }.forEach { availabilityByKey.remove(it) }
            archiveRevision++
            nodeRevision++
        }
        }
    }

    private suspend fun archivePageSignature(previous: String?, lines: List<String>): String = withContext(Dispatchers.Default) {
        val digest = MessageDigest.getInstance("SHA-256")
        if (previous != null) digest.update(previous.toByteArray(Charsets.UTF_8))
        for (line in lines) {
            digest.update(line.toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /** Revalidate only pages already requested, keeping their old contents until a full replacement is ready. */
    private suspend fun refreshLoadedArchive(arc: MaterialArchive) {
        val keys = archiveItems.keys.toList()
        if (keys.isEmpty()) return
        val currentSessions = sessions.associateBy { it.id }
        for (sessionId in keys.map { it.first }.distinct()) {
            currentCoroutineContext().ensureActive()
            val counts = try {
                arc.counts(sessionId) as? MaterialResult.Success
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            archiveCounts[sessionId] = counts.value
        }
        for (key in keys) {
            currentCoroutineContext().ensureActive()
            val session = currentSessions[key.first] ?: continue
            val previous = archiveItems[key] ?: continue
            if (key.second == MaterialCategory.CHAT) {
                val count = archiveCounts[key.first]?.get(MaterialCategory.CHAT) ?: continue
                val updated = if (count == 0) emptyList() else listOf(
                    MaterialArchiveItem(MaterialArchiveKey(session.id, key.second, session.id), session.title,
                        "application/x-ndjson", session.lastActivityAt),
                )
                if (updated != previous) {
                    archiveItems[key] = updated
                    nodeRevision++
                }
                val page = try {
                    arc.page(key.first, key.second) as? MaterialResult.Success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (page != null) {
                    val signature = archivePageSignature(null, page.value.lines.map { it.jsonl })
                    if (archiveSignatures[key] != signature) {
                        archiveSignatures[key] = signature
                        archiveRevision++
                    }
                }
                continue
            }
            val refreshed = mutableListOf<MaterialArchiveItem>()
            var cursor: MaterialArchiveCursor? = null
            var signature: String? = null
            var complete = false
            val seenCursors = mutableSetOf<MaterialArchiveCursor>()
            do {
                val page = try {
                    arc.page(key.first, key.second, cursor) as? MaterialResult.Success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: break
                val next = page.value.before
                if (next != null && !seenCursors.add(next)) break
                refreshed += page.value.lines.map { it.item }
                signature = archivePageSignature(signature, page.value.lines.map { it.jsonl })
                cursor = next
                complete = cursor == null || refreshed.size >= previous.size
            } while (!complete)
            if (!complete) continue
            val contentChanged = archiveSignatures[key] != signature
            if (previous != refreshed || contentChanged) {
                archiveItems[key] = refreshed
                if (cursor != null) archiveBefore[key] = cursor else archiveBefore.remove(key)
                if (signature != null) archiveSignatures[key] = signature
                if (contentChanged) {
                    availabilityByKey.keys.filter { it.sessionId == key.first && it.category == key.second }
                        .forEach { availabilityByKey.remove(it) }
                    if (key.second == MaterialCategory.ATTACHMENT) clearPreviewCaches()
                    archiveRevision++
                }
                nodeRevision++
            }
        }
    }

    suspend fun loadArchiveCategories(categories: List<MaterialCategory>, sessionId: String? = null) {
        loadArchiveBatch(categories, sessionId, includeOlder = false)
    }

    fun hasMoreArchive(categories: List<MaterialCategory>, sessionId: String? = null): Boolean =
        archive != null && sessions.any { session ->
            (sessionId == null || session.id == sessionId) && categories.any { category ->
                val key = session.id to category
                !archiveItems.containsKey(key) || archiveBefore.containsKey(key)
            }
        }

    suspend fun loadArchiveBatch(categories: List<MaterialCategory>, sessionId: String? = null, includeOlder: Boolean = true) {
        archiveLock.withLock {
        val arc = archive ?: return
        val needInitial = sessions.any { session ->
            (sessionId == null || session.id == sessionId) && categories.any { !archiveItems.containsKey(session.id to it) }
        }
        val loadOlder = includeOlder && !needInitial
        archiveLoading = true
        try {
        var remaining = MATERIAL_LAZY_INSPECT_BATCH
        for (session in sessions) {
            if (sessionId != null && session.id != sessionId) continue
            for (cat in categories) {
                currentCoroutineContext().ensureActive()
                val key = session.id to cat
                val loaded = archiveItems.containsKey(key)
                val cursor = archiveBefore[key]
                if (loaded && (!loadOlder || cursor == null)) continue
                if (remaining-- == 0) return
                try {
                    if (!archiveCounts.containsKey(session.id)) {
                        val counts = arc.counts(session.id)
                        if (counts is MaterialResult.Success) archiveCounts[session.id] = counts.value
                        else { handleFailure(counts); return }
                    }
                    if (cat == MaterialCategory.CHAT) {
                        val count = archiveCounts[session.id]?.get(cat) ?: continue
                        archiveItems[key] = if (count == 0) emptyList() else listOf(
                            MaterialArchiveItem(MaterialArchiveKey(session.id, cat, session.id), session.title,
                                "application/x-ndjson", session.lastActivityAt),
                        )
                    } else {
                        when (val result = arc.page(session.id, cat, cursor)) {
                            is MaterialResult.Success -> {
                                archiveSignatures[key] = archivePageSignature(archiveSignatures[key], result.value.lines.map { it.jsonl })
                                archiveItems[key] = archiveItems[key].orEmpty() + result.value.lines.map { it.item }
                                result.value.before?.let { archiveBefore[key] = it } ?: archiveBefore.remove(key)
                            }
                            else -> { handleFailure(result); return }
                        }
                    }
                    nodeRevision++
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    showError(R.string.ms_err_unavailable)
                    return
                }
            }
        }
        } finally {
            archiveLoading = false
        }
        }
    }

    private suspend fun loadRootAndWorkspace() {
        currentCoroutineContext().ensureActive()
        var generation = rootGeneration
        val previousRoot = rootEntry?.ref
        val rootCheck = previousRoot?.let(::beginDirectoryCheck)
        val mf = files ?: run {
            if (rootEntry != null || rootAccessError != MaterialResult.NoDirectory) {
                invalidateRoot(MaterialResult.NoDirectory)
            }
            return
        }
        val rootRes = try {
            mf.root()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MaterialResult.Failed
        }
        currentCoroutineContext().ensureActive()
        if (generation != rootGeneration || (previousRoot != null && rootCheck != null &&
                !isCurrentDirectoryCheck(previousRoot, rootCheck))) return
        when (rootRes) {
            is MaterialResult.Success -> {
                val root = rootRes.value
                if (!sameMaterialRoot(rootEntry?.ref, root.ref)) {
                    // A different tree may have the same display name. Remove the old data
                    // as soon as the new identity is known, before reading its children.
                    invalidateRoot()
                    generation = rootGeneration
                }
                val check = beginDirectoryCheck(root.ref)
                val listRes = try {
                    mf.list(root.ref)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    MaterialResult.Failed
                }
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration || !isCurrentMaterialDirectoryCheck(check, directoryChecks[root.ref.documentIds])) return
                when (listRes) {
                    is MaterialResult.Success -> {
                        replaceRootSnapshot(root, listRes.value)
                    }
                    else -> {
                        if (materialAccessLost(listRes)) invalidateRoot(listRes)
                        else if (rootEntry == null) rootAccessError = listRes
                    }
                }
            }
            else -> {
                if (materialAccessLost(rootRes)) {
                    if (rootEntry != null || rootAccessError != rootRes) invalidateRoot(rootRes)
                } else if (rootEntry == null) rootAccessError = rootRes
            }
        }
    }

    private suspend fun refreshVisibleDirectories() {
        val mf = files ?: return
        val root = rootEntry ?: return
        val generation = rootGeneration
        val candidates = linkedMapOf<List<String>, MaterialRef>()
        fun add(ref: MaterialRef) {
            if (ref.documentIds != root.ref.documentIds && isCurrentDirectory(ref)) candidates[ref.documentIds] = ref
        }
        routeStack.asReversed().forEach { route ->
            when (route) {
                is MaterialRoute.DocumentFolder -> add(route.entry.ref)
                is MaterialRoute.FilePreview -> {
                    val ids = route.entry.ref.documentIds.dropLast(1)
                    directoryChildren[ids.dropLast(1)].orEmpty().firstOrNull { it.ref.documentIds == ids }?.let { add(it.ref) }
                }
                MaterialRoute.Search, is MaterialRoute.TypeList -> {
                    val visible = visibleNodes[route] ?: return@forEach
                    val parents = if (visible.provider == null) visible.lastParents else try {
                        materialRefreshParentRefs(visible.provider.invoke(), root.ref, directoryChildren)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    parents.forEach(::add)
                }
                else -> Unit
            }
        }
        for (ref in candidates.values.take(MATERIAL_LAZY_INSPECT_BATCH)) {
            currentCoroutineContext().ensureActive()
            if (generation != rootGeneration) return
            if (!isCurrentDirectory(ref)) continue
            val previous = directoryChildren[ref.documentIds]
            val check = beginDirectoryCheck(ref)
            val result = try {
                mf.list(ref)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MaterialResult.Failed
            }
            currentCoroutineContext().ensureActive()
            if (generation != rootGeneration) return
            if (!isCurrentDirectoryCheck(ref, check)) continue
            if (!isCurrentDirectory(ref) || directoryChildren[ref.documentIds] != previous) continue
            when (result) {
                is MaterialResult.Success -> replaceDirectorySnapshot(ref, result.value)
                MaterialResult.Unavailable, MaterialResult.NoDirectory, MaterialResult.Denied, MaterialResult.Conflict -> {
                    val checkedRoot = try {
                        mf.root()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MaterialResult.Failed
                    }
                    currentCoroutineContext().ensureActive()
                    if (generation != rootGeneration) return
                    if (!isCurrentDirectoryCheck(ref, check)) continue
                    if (checkedRoot !is MaterialResult.Success && !materialAccessLost(checkedRoot)) {
                        if (materialAccessLost(result)) markDirectoryUnavailable(ref)
                        continue
                    }
                    if (checkedRoot !is MaterialResult.Success || !sameMaterialRoot(root.ref, checkedRoot.value.ref)) {
                        invalidateRoot(if (checkedRoot is MaterialResult.Success) null else checkedRoot)
                        if (checkedRoot is MaterialResult.Success) loadRootAndWorkspace()
                        return
                    }
                    if (materialAccessLost(result)) markDirectoryUnavailable(ref)
                    val parentIds = ref.documentIds.dropLast(1)
                    val parentRef = if (parentIds == root.ref.documentIds) root.ref else {
                        directoryChildren[parentIds.dropLast(1)].orEmpty().firstOrNull {
                            it.directory && it.ref.rootKey == root.ref.rootKey && it.ref.documentIds == parentIds
                        }?.ref ?: continue
                    }
                    val parentPrevious = directoryChildren[parentIds]
                    val parentCheck = beginDirectoryCheck(parentRef)
                    val parentResult = try {
                        mf.list(parentRef)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MaterialResult.Failed
                    }
                    currentCoroutineContext().ensureActive()
                    if (generation != rootGeneration) return
                    if (!isCurrentDirectoryCheck(parentRef, parentCheck) || directoryChildren[parentIds] != parentPrevious) continue
                    if (parentResult is MaterialResult.Success) {
                        if (sameMaterialRoot(parentRef, root.ref)) replaceRootSnapshot(root, parentResult.value)
                        else replaceDirectorySnapshot(parentRef, parentResult.value)
                    }
                }
                else -> Unit
            }
        }
    }

    fun loadDirectory(parent: MaterialRef, retryUnavailable: Boolean = false) {
        val mf = files ?: return
        if (!isCurrentDirectory(parent)) return
        val generation = rootGeneration
        val key = parent.documentIds
        val wasUnavailable = key in unavailableDirectories
        if (wasUnavailable && !retryUnavailable) return
        if (loadingDirectories[key] == true) return
        val request = ++directoryRequestSequence
        val previous = directoryChildren[key]
        val check = beginDirectoryCheck(parent)
        directoryRequests[key] = request
        loadingDirectories[key] = true
        scope.launch {
            try {
                val res = try {
                    mf.list(parent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    MaterialResult.Failed
                }
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration || directoryRequests[key] != request || !isCurrentDirectoryCheck(parent, check)) return@launch
                if (directoryChildren[key] != previous) return@launch
                when (res) {
                    is MaterialResult.Success -> {
                        if (isCurrentDirectory(parent) && directoryChildren[key] == previous) {
                            replaceDirectorySnapshot(parent, res.value)
                        }
                    }
                    MaterialResult.Unavailable, MaterialResult.NoDirectory, MaterialResult.Denied -> {
                        handleDirectoryAccessLost(parent, res, check)
                        if (retryUnavailable && wasUnavailable && key in unavailableDirectories) showToast(R.string.ms_err_unavailable)
                    }
                    else -> showError(materialResultMessageRes(res))
                }
            } finally {
                if (generation == rootGeneration && directoryRequests[key] == request) {
                    directoryRequests.remove(key)
                    loadingDirectories.remove(key)
                }
            }
        }
    }

    fun hasMoreDirectories(): Boolean {
        val root = rootEntry ?: return false
        if (rootAccessError != null) return false
        return scanQueue?.isNotEmpty() ?: directoryChildren[root.ref.documentIds].orEmpty()
            .any { it.directory && !it.category.managed }
    }

    /**
     * Triggered only on explicit search query entry or file-type view open.
     * Refreshes the root directory snapshot to observe newly placed or externally deleted files,
     * then scans one bounded batch of ordinary subdirectories without reading file contents.
     */
    suspend fun prepareAndScanDirectories(refreshFromRoot: Boolean = true) {
        val requestedGeneration = rootGeneration
        scanLock.withLock {
            if (requestedGeneration != rootGeneration) return
            val mf = files ?: return
            val root = rootEntry ?: return
            var generation = rootGeneration
            scanning = true
            try {
                if (refreshFromRoot) {
                    val rootCheck = beginDirectoryCheck(root.ref)
                    val checkedRoot = mf.root()
                    currentCoroutineContext().ensureActive()
                    if (generation != rootGeneration || !isCurrentDirectoryCheck(root.ref, rootCheck)) return
                    if (checkedRoot !is MaterialResult.Success || !sameMaterialRoot(root.ref, checkedRoot.value.ref)) {
                        // Revalidate the currently authorized tree and drop the old identity immediately.
                        if (checkedRoot !is MaterialResult.Success) {
                            if (materialAccessLost(checkedRoot)) invalidateRoot(checkedRoot)
                        }
                        else {
                            invalidateRoot()
                            loadRootAndWorkspace()
                        }
                        return
                    }
                    val listCheck = beginDirectoryCheck(root.ref)
                    val rootList = try {
                        mf.list(root.ref)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MaterialResult.Failed
                    }
                    currentCoroutineContext().ensureActive()
                    if (generation != rootGeneration || !isCurrentDirectoryCheck(root.ref, listCheck)) return
                    if (rootList !is MaterialResult.Success) {
                        if (materialAccessLost(rootList)) {
                            invalidateRoot(rootList)
                        }
                        handleFailure(rootList)
                        return
                    }
                    val rootChildren = rootList.value
                    replaceRootSnapshot(checkedRoot.value, rootChildren)
                    generation = rootGeneration
                    // An explicit new scan may retry previously inaccessible directories once.
                    unavailableDirectories.clear()
                    scannedDirectories.clear()
                    scannedDirectories.add(root.ref.documentIds)
                    scanQueue = rootChildren
                        .filter { it.directory && !it.category.managed }
                        .map { it.ref }
                }
                scanNextBatchLocked(mf, root, generation, limit = MATERIAL_SCAN_INITIAL_BATCH)
            } finally {
                scanning = false
            }
        }
    }

    suspend fun scanNextDirectories() {
        val requestedGeneration = rootGeneration
        scanLock.withLock {
            if (requestedGeneration != rootGeneration) return
            val mf = files ?: return
            val root = rootEntry ?: return
            val generation = rootGeneration
            scanning = true
            try {
                scanNextBatchLocked(mf, root, generation, limit = MATERIAL_LAZY_INSPECT_BATCH)
            } finally {
                scanning = false
            }
        }
    }

    private suspend fun scanNextBatchLocked(mf: MaterialFiles, root: MaterialEntry, generation: Int, limit: Int) {
        if (generation != rootGeneration) return
        if (scanQueue == null) {
            scannedDirectories.add(root.ref.documentIds)
            scanQueue = directoryChildren[root.ref.documentIds].orEmpty()
                .filter { it.directory && !it.category.managed }.map { it.ref }
        }
        repeat(limit) {
            currentCoroutineContext().ensureActive()
            val queue = scanQueue.orEmpty()
            val next = queue.firstOrNull() ?: return
            if (!isCurrentDirectory(next) || next.documentIds in unavailableDirectories) {
                scanQueue = queue.drop(1)
                return@repeat
            }
            val topology = directoryTopologyGeneration
            val previous = directoryChildren[next.documentIds]
            val check = beginDirectoryCheck(next)
            val result = try {
                mf.list(next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MaterialResult.Failed
            }
            currentCoroutineContext().ensureActive()
            if (generation != rootGeneration || topology != directoryTopologyGeneration || !isCurrentDirectoryCheck(next, check)) return
            if (!isCurrentDirectory(next)) return
            if (directoryChildren[next.documentIds] != previous) return
            if (result !is MaterialResult.Success) {
                if (materialAccessLost(result)) {
                    handleDirectoryAccessLost(next, result, check)
                    if (generation != rootGeneration) return
                    scanQueue = scanQueue.orEmpty().filterNot { it.documentIds == next.documentIds }
                    return@repeat
                }
                handleFailure(result)
                return
            }
            val children = result.value
            replaceDirectorySnapshot(next, children)
            scannedDirectories.add(next.documentIds)
            scanQueue = (queue.drop(1) + children.filter { it.directory && !it.category.managed }.map { it.ref })
                .distinctBy { it.documentIds }.filter { it.documentIds !in scannedDirectories }
        }
    }

    suspend fun inspectAttachment(item: MaterialArchiveItem) {
        if (item.key.category != MaterialCategory.ATTACHMENT || availabilityByKey.containsKey(item.key)) return
        val generation = previewGeneration
        val arc = archive ?: return
        val result = try {
            arc.inspect(item.key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MaterialResult.Unavailable
        }
        currentCoroutineContext().ensureActive()
        if (generation != previewGeneration) return
        val availability = (result as? MaterialResult.Success)?.value?.availability ?: MaterialAvailability.UNAVAILABLE
        availabilityByKey[item.key] = availability
        if (availability == MaterialAvailability.UNAVAILABLE) {
            clearPreviewCaches()
        }
        nodeRevision++
    }

    fun archiveCount(sessionId: String, category: MaterialCategory): Int? = archiveCounts[sessionId]?.get(category)

    private var recentLoadGeneration = 0

    private suspend fun reloadRecents(refreshDocuments: Boolean = false) {
        val generation = rootGeneration
        val recentGeneration = ++recentLoadGeneration
        val arc = archive ?: run {
            recentCards = emptyList()
            return
        }
        val mf = files
        val raw = try {
            arc.recent().take(MATERIAL_RECENT_DISPLAY_CAP)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
        val listings = mutableMapOf<List<String>, List<MaterialEntry>?>()
        val resolved = buildList {
            for (item in raw) {
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration || recentGeneration != recentLoadGeneration) return
                when (item) {
                    is MaterialRecent.Document -> {
                        if (mf == null || rootEntry?.ref?.rootKey != item.ref.rootKey || isBlockedDocument(item.ref)) continue
                        val parentIds = item.ref.documentIds.dropLast(1)
                        if (parentIds.isEmpty() || parentIds.first() != rootEntry?.ref?.documentIds?.firstOrNull()) continue
                        if (!listings.containsKey(parentIds)) {
                            val cached = directoryChildren[parentIds]
                            val rootIds = rootEntry?.ref?.documentIds
                            listings[parentIds] = if (cached != null && (!refreshDocuments || parentIds == rootIds)) cached else {
                                val result = try {
                                    mf.list(MaterialRef(item.ref.rootKey, parentIds))
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    MaterialResult.Unavailable
                                }
                                (result as? MaterialResult.Success)?.value
                            }
                        }
                        if (generation != rootGeneration || recentGeneration != recentLoadGeneration) return
                        val entry = findRecentMaterialEntry(item.ref, listings[parentIds].orEmpty())
                        if (entry != null) {
                            add(
                                MaterialRecentCard(
                                    recent = item,
                                    title = entry.name,
                                    typeFilter = classifyMaterialType(entry.mimeType, entry.name, entry.category),
                                    category = entry.category,
                                    unavailable = false,
                                    entry = entry,
                                ),
                            )
                        }
                    }
                    is MaterialRecent.Archive -> {
                        val session = sessions.firstOrNull { it.id == item.key.sessionId }
                        val inspected = try {
                            arc.inspect(item.key)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            MaterialResult.Unavailable
                        }
                        if (generation != rootGeneration || recentGeneration != recentLoadGeneration) return
                        if (inspected is MaterialResult.Success) {
                            val arcItem = inspected.value
                            availabilityByKey[arcItem.key] = arcItem.availability
                            val title = arcItem.label?.takeIf { it.isNotBlank() }
                                ?: session?.title?.takeIf { it.isNotBlank() }
                                ?: arcItem.key.recordId
                            add(
                                MaterialRecentCard(
                                    recent = item,
                                    title = title,
                                    typeFilter = classifyMaterialType(arcItem.mimeType, title, arcItem.key.category),
                                    category = arcItem.key.category,
                                    unavailable = arcItem.availability == MaterialAvailability.UNAVAILABLE,
                                    archiveItem = arcItem,
                                    session = session,
                                ),
                            )
                        } else if (item.key.category == MaterialCategory.CHAT && session != null) {
                            add(
                                MaterialRecentCard(
                                    recent = item,
                                    title = session.title?.takeIf { it.isNotBlank() } ?: session.id,
                                    typeFilter = MaterialTypeFilter.CHAT,
                                    category = MaterialCategory.CHAT,
                                    unavailable = false,
                                    session = session,
                                ),
                            )
                        }
                    }
                }
            }
        }
        if (generation != rootGeneration || recentGeneration != recentLoadGeneration) return
        recentCards = resolved
    }

    // --- Unified views ---

    fun archiveCountForCategory(category: MaterialCategory): Int =
        if (category == MaterialCategory.CHAT) {
            sessions.count { session -> archiveItems[session.id to MaterialCategory.CHAT].orEmpty().isNotEmpty() }
        } else {
            sessions.sumOf { session -> archiveItems[session.id to category].orEmpty().size }
        }

    fun sessionTotalItems(sessionId: String): Int {
        archiveCounts[sessionId]?.let { counts ->
            return (if ((counts[MaterialCategory.CHAT] ?: 0) > 0) 1 else 0) +
                listOf(MaterialCategory.SUMMARY, MaterialCategory.CHECKPOINT, MaterialCategory.TOOL_RESULT, MaterialCategory.ATTACHMENT)
                    .sumOf { counts[it] ?: 0 }
        }
        val chatCount = if (archiveItems[sessionId to MaterialCategory.CHAT].orEmpty().isNotEmpty()) 1 else 0
        val others = listOf(
            MaterialCategory.SUMMARY,
            MaterialCategory.CHECKPOINT,
            MaterialCategory.TOOL_RESULT,
            MaterialCategory.ATTACHMENT,
        ).sumOf { archiveItems[sessionId to it].orEmpty().size }
        return chatCount + others
    }

    fun ordinaryRootFolders(): List<MaterialEntry> {
        val root = rootEntry ?: return emptyList()
        val children = directoryChildren[root.ref.documentIds].orEmpty()
        return sortMaterialEntries(
            children.filter { it.directory && !it.category.managed },
            sortOrder,
        )
    }

    fun ordinaryRootFiles(): List<MaterialEntry> {
        val root = rootEntry ?: return emptyList()
        val children = directoryChildren[root.ref.documentIds].orEmpty()
        return sortMaterialEntries(
            children.filter { !it.directory && !it.category.managed },
            sortOrder,
        )
    }

    fun workspaceEntry(): MaterialEntry? {
        val root = rootEntry ?: return null
        return directoryChildren[root.ref.documentIds].orEmpty()
            .firstOrNull { it.directory && it.category == MaterialCategory.WORKSPACE }
    }

    fun allLoadedOrdinaryFiles(): List<MaterialEntry> =
        directoryChildren.values
            .asSequence()
            .flatten()
            .filter { !it.directory && !it.category.managed }
            .distinctBy { it.ref.rootKey to it.ref.documentIds }
            .toList()

    fun allUnifiedNodes(): List<MaterialNode> {
        val sessionMap = sessions.associateBy { it.id }
        val result = ArrayList<MaterialNode>()
        for (file in allLoadedOrdinaryFiles()) {
            result.add(MaterialNode.File(file))
        }
        for (session in sessions) {
            val chats = archiveItems[session.id to MaterialCategory.CHAT].orEmpty()
            if (chats.isNotEmpty()) {
                result.add(
                    MaterialNode.SessionTranscript(
                        session = session,
                        messageCount = archiveCount(session.id, MaterialCategory.CHAT) ?: chats.size,
                        latestModifiedEpochMillis = chats.maxOfOrNull { it.modifiedEpochMillis ?: 0L }?.takeIf { it > 0L },
                    ),
                )
            }
            for (cat in listOf(
                MaterialCategory.SUMMARY,
                MaterialCategory.CHECKPOINT,
                MaterialCategory.TOOL_RESULT,
                MaterialCategory.ATTACHMENT,
            )) {
                for (item in archiveItems[session.id to cat].orEmpty()) {
                    val s = sessionMap[item.key.sessionId]
                    result.add(
                        MaterialNode.ArchiveRecord(
                            item = item,
                            sessionTitle = s?.title,
                            sessionKind = s?.kind,
                            resolvedAvailability = availabilityByKey[item.key] ?: item.availability,
                        ),
                    )
                }
            }
        }
        return sortMaterialNodes(result, sortOrder)
    }

    fun nodesForArchiveCategory(category: MaterialCategory): List<MaterialNode> {
        val sessionMap = sessions.associateBy { it.id }
        val list = if (category == MaterialCategory.CHAT) {
            sessions.mapNotNull { session ->
                val msgs = archiveItems[session.id to MaterialCategory.CHAT].orEmpty()
                if (msgs.isEmpty()) null else MaterialNode.SessionTranscript(
                    session = session,
                    messageCount = archiveCount(session.id, MaterialCategory.CHAT) ?: msgs.size,
                    latestModifiedEpochMillis = msgs.maxOfOrNull { it.modifiedEpochMillis ?: 0L }?.takeIf { it > 0L },
                )
            }
        } else {
            sessions.flatMap { session ->
                archiveItems[session.id to category].orEmpty().map { item ->
                    val s = sessionMap[item.key.sessionId]
                    MaterialNode.ArchiveRecord(
                        item = item,
                        sessionTitle = s?.title,
                        sessionKind = s?.kind,
                        resolvedAvailability = availabilityByKey[item.key] ?: item.availability,
                    )
                }
            }
        }
        return sortMaterialNodes(list, sortOrder)
    }

    fun nodesForType(filter: MaterialTypeFilter): List<MaterialNode> =
        allUnifiedNodes().filter { node ->
            classifyMaterialType(node.mimeType, node.displayName, node.category) == filter
        }

    fun moveDestinations(
        excludeDocumentId: String? = null,
        excludeParentIds: List<String>? = null,
    ): List<MaterialEntry> {
        val root = rootEntry ?: return emptyList()
        val candidates = buildList {
            add(root)
            directoryChildren.values.asSequence().flatten()
                .filter { it.directory && !it.category.managed }
                .distinctBy { it.ref.documentIds }
                .forEach { add(it) }
        }
        return candidates.filter { dest ->
            val destIds = dest.ref.documentIds
            (excludeDocumentId == null || excludeDocumentId !in destIds) &&
                (excludeParentIds == null || destIds != excludeParentIds)
        }
    }

    // --- System Directory Picker & Revoke ---

    fun requestPickRootDirectory() {
        if (busy || pickingTree) return
        pendingPicker.treeLaunched = false
        pendingPicker.treeRequestId = UUID.randomUUID().toString()
    }

    fun onTreePickerLaunchFailed(requestId: String) {
        if (pendingPicker.treeRequestId == requestId) {
            pendingPicker.treeRequestId = null
            pendingPicker.treeLaunched = false
            showError(R.string.media_space_picker_unavailable)
        }
    }

    fun onTreePickerResult(requestId: String, result: MediaSpaceTreePickResult) {
        if (pendingPicker.treeRequestId != requestId) return
        pendingPicker.treeRequestId = null
        pendingPicker.treeLaunched = false
        when (result) {
            MediaSpaceTreePickResult.Cancelled -> Unit
            MediaSpaceTreePickResult.Invalid -> showError(R.string.media_space_update_failed)
            is MediaSpaceTreePickResult.Selected -> {
                if (busy) return
                busy = true
                scope.launch {
                    try {
                        val updated = try {
                            service.setMediaSpace(result.treeUri, result.grantFlags)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: UiServiceException) {
                            showError(if (e.issue == UiIssue.Busy) issueLabel(UiIssue.Busy) else R.string.media_space_update_failed)
                            return@launch
                        } catch (_: Exception) {
                            showError(R.string.media_space_update_failed)
                            return@launch
                        }
                        if (updated) {
                            if (currentRoute is MaterialRoute.DocumentFolder || currentRoute is MaterialRoute.FilePreview) {
                                routeStack = listOf(MaterialRoute.Home)
                            }
                            invalidateRoot()
                            loadRootAndWorkspace()
                            reloadRecents()
                            dataRevision++
                        } else {
                            showError(R.string.media_space_update_failed)
                        }
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }

    fun revokeRootAccess() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                try {
                    service.clearMediaSpace()
                } catch (c: CancellationException) {
                    throw c
                } catch (e: UiServiceException) {
                    showError(if (e.issue == UiIssue.Busy) issueLabel(UiIssue.Busy) else R.string.media_space_clear_failed)
                    return@launch
                } catch (_: Exception) {
                    showError(R.string.media_space_clear_failed)
                    return@launch
                }
                if (currentRoute is MaterialRoute.DocumentFolder || currentRoute is MaterialRoute.FilePreview) {
                    routeStack = listOf(MaterialRoute.Home)
                }
                invalidateRoot(MaterialResult.NoDirectory)
                reloadRecents()
                dataRevision++
                showToast(R.string.ms_toast_revoked)
            } finally {
                busy = false
            }
        }
    }

    // --- File & Directory Mutations ---

    fun createDirectory(parent: MaterialEntry, name: String, onSuccess: () -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        val siblings = directoryChildren[parent.ref.documentIds].orEmpty().map { it.name }
        when (validateMaterialName(name, siblings)) {
            MaterialNameValidation.INVALID -> { showError(R.string.ms_err_invalid_name); return }
            MaterialNameValidation.DUPLICATE -> { showError(R.string.ms_err_duplicate_name); return }
            MaterialNameValidation.VALID -> Unit
        }
        val cleanName = name.trim()
        busy = true
        scope.launch {
            try {
                val inspectedParent = when (val res = mf.inspect(parent.ref)) {
                    is MaterialResult.Success -> res.value
                    else -> { handleFailure(res); return@launch }
                }
                when (val created = mf.createDirectory(inspectedParent.ref, cleanName) { true }) {
                    is MaterialResult.Success -> {
                        reloadDirectorySync(inspectedParent.ref)
                        dataRevision++
                        showToast(R.string.ms_toast_created)
                        onSuccess()
                    }
                    else -> handleFailure(created)
                }
            } finally {
                busy = false
            }
        }
    }

    fun createTextFile(parent: MaterialEntry, name: String, initialContent: String = "", onSuccess: (MaterialEntry) -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        val siblings = directoryChildren[parent.ref.documentIds].orEmpty().map { it.name }
        when (validateMaterialName(name, siblings)) {
            MaterialNameValidation.INVALID -> { showError(R.string.ms_err_invalid_name); return }
            MaterialNameValidation.DUPLICATE -> { showError(R.string.ms_err_duplicate_name); return }
            MaterialNameValidation.VALID -> Unit
        }
        val cleanName = name.trim()
        val mime = guessMimeTypeForNewFile(cleanName)
        busy = true
        scope.launch {
            try {
                val inspectedParent = when (val res = mf.inspect(parent.ref)) {
                    is MaterialResult.Success -> res.value
                    else -> { handleFailure(res); return@launch }
                }
                val bytes = initialContent.toByteArray(Charsets.UTF_8)
                when (val created = mf.createFile(inspectedParent.ref, cleanName, mime, MATERIAL_EDIT_MAX_BYTES, { true }) { out ->
                    out.write(bytes)
                }) {
                    is MaterialResult.Success -> {
                        reloadDirectorySync(inspectedParent.ref)
                        dataRevision++
                        showToast(R.string.ms_toast_created)
                        onSuccess(created.value)
                    }
                    else -> handleFailure(created)
                }
            } finally {
                busy = false
            }
        }
    }

    fun modifyTextFile(entry: MaterialEntry, newContent: String, onSuccess: (MaterialEntry) -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        busy = true
        scope.launch {
            try {
                val bytes = newContent.toByteArray(Charsets.UTF_8)
                when (val modified = mf.modify(entry.ref, MATERIAL_EDIT_MAX_BYTES, { true }) { out ->
                    out.write(bytes)
                }) {
                    is MaterialResult.Success -> {
                        val updated = modified.value
                        clearPreviewCaches()
                        refreshParentOf(entry.ref)
                        if (currentRoute is MaterialRoute.FilePreview &&
                            (currentRoute as MaterialRoute.FilePreview).entry.ref.documentIds == entry.ref.documentIds
                        ) {
                            replaceTop(MaterialRoute.FilePreview(updated))
                        }
                        dataRevision++
                        showToast(R.string.ms_toast_saved)
                        onSuccess(updated)
                    }
                    else -> handleFailure(modified)
                }
            } finally {
                busy = false
            }
        }
    }

    fun renameEntry(entry: MaterialEntry, newName: String, onSuccess: (MaterialEntry) -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        val parentIds = entry.ref.documentIds.dropLast(1)
        val siblings = directoryChildren[parentIds].orEmpty().map { it.name }
        when (validateMaterialName(newName, siblings, currentName = entry.name)) {
            MaterialNameValidation.INVALID -> { showError(R.string.ms_err_invalid_name); return }
            MaterialNameValidation.DUPLICATE -> { showError(R.string.ms_err_duplicate_name); return }
            MaterialNameValidation.VALID -> Unit
        }
        val cleanName = newName.trim()
        if (cleanName == entry.name) return
        busy = true
        scope.launch {
            try {
                when (val renamed = mf.rename(entry.ref, cleanName) { true }) {
                    is MaterialResult.Success -> {
                        val updated = renamed.value
                        clearPreviewCaches()
                        refreshParentOf(entry.ref)
                        if (entry.directory) {
                            directoryChildren.remove(entry.ref.documentIds)
                        }
                        val top = currentRoute
                        if (top is MaterialRoute.FilePreview && top.entry.ref.documentIds == entry.ref.documentIds) {
                            replaceTop(MaterialRoute.FilePreview(updated))
                        } else if (top is MaterialRoute.DocumentFolder && top.entry.ref.documentIds == entry.ref.documentIds) {
                            replaceTop(MaterialRoute.DocumentFolder(updated))
                        }
                        reloadRecents()
                        dataRevision++
                        showToast(R.string.ms_toast_renamed)
                        onSuccess(updated)
                    }
                    else -> handleFailure(renamed)
                }
            } finally {
                busy = false
            }
        }
    }

    fun moveEntry(entry: MaterialEntry, destination: MaterialEntry, onSuccess: (MaterialEntry) -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        val destSiblings = directoryChildren[destination.ref.documentIds].orEmpty().map { it.name }
        if (destSiblings.any { it == entry.name }) {
            showError(R.string.ms_err_duplicate_name)
            return
        }
        busy = true
        scope.launch {
            try {
                when (val moved = mf.move(entry.ref, destination.ref) { true }) {
                    is MaterialResult.Success -> {
                        val updated = moved.value
                        clearPreviewCaches()
                        refreshParentOf(entry.ref)
                        reloadDirectorySync(destination.ref)
                        if (entry.directory) {
                            directoryChildren.remove(entry.ref.documentIds)
                        }
                        val top = currentRoute
                        if (top is MaterialRoute.FilePreview && top.entry.ref.documentIds == entry.ref.documentIds) {
                            replaceTop(MaterialRoute.FilePreview(updated))
                        }
                        reloadRecents()
                        dataRevision++
                        showToast(R.string.ms_toast_moved)
                        onSuccess(updated)
                    }
                    else -> handleFailure(moved)
                }
            } finally {
                busy = false
            }
        }
    }

    fun moveAttachment(item: MaterialArchiveItem, destination: MaterialEntry, onSuccess: (MaterialEntry) -> Unit = {}) {
        val arc = archive ?: run { showError(R.string.ms_err_unavailable); return }
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        val expectedName = item.label
        if (!expectedName.isNullOrBlank()) {
            val destSiblings = directoryChildren[destination.ref.documentIds].orEmpty().map { it.name }
            if (destSiblings.any { it == expectedName }) {
                showError(R.string.ms_err_duplicate_name)
                return
            }
        }
        busy = true
        scope.launch {
            try {
                val current = when (val res = arc.inspect(item.key)) {
                    is MaterialResult.Success -> res.value
                    else -> { handleFailure(res); return@launch }
                }
                if (current.label != item.label || current.size != item.size ||
                    current.modifiedEpochMillis != item.modifiedEpochMillis ||
                    current.availability == MaterialAvailability.UNAVAILABLE
                ) {
                    showError(R.string.ms_err_conflict)
                    return@launch
                }
                when (val moved = arc.moveAttachment(item.key, destination.ref) { key, target ->
                    key == item.key && target.ref == destination.ref
                }) {
                    is MaterialResult.Success -> {
                        clearPreviewCaches()
                        reloadDirectorySync(destination.ref)
                        val refreshed = (arc.inspect(item.key) as? MaterialResult.Success)?.value
                        if (refreshed != null) {
                            availabilityByKey[item.key] = refreshed.availability
                            val key = item.key.sessionId to MaterialCategory.ATTACHMENT
                            archiveItems[key] = archiveItems[key].orEmpty().map { if (it.key == item.key) refreshed else it }
                        }
                        nodeRevision++
                        dataRevision++
                        showToast(R.string.ms_toast_moved)
                        onSuccess(moved.value)
                    }
                    else -> handleFailure(moved)
                }
            } finally {
                busy = false
            }
        }
    }

    fun deleteEntry(entry: MaterialEntry, onSuccess: () -> Unit = {}) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        if (busy) return
        busy = true
        scope.launch {
            try {
                when (val deleted = mf.delete(entry.ref) { true }) {
                    is MaterialResult.Success -> {
                        clearPreviewCaches()
                        refreshParentOf(entry.ref)
                        if (entry.directory) {
                            directoryChildren.remove(entry.ref.documentIds)
                        }
                        val top = currentRoute
                        if ((top is MaterialRoute.FilePreview && top.entry.ref.documentIds == entry.ref.documentIds) ||
                            (top is MaterialRoute.DocumentFolder && top.entry.ref.documentIds == entry.ref.documentIds)
                        ) {
                            pop()
                        }
                        reloadRecents()
                        dataRevision++
                        showToast(R.string.ms_toast_deleted)
                        onSuccess()
                    }
                    else -> handleFailure(deleted)
                }
            } finally {
                busy = false
            }
        }
    }

    // --- Save As (to Workspace), Export (ACTION_CREATE_DOCUMENT), and Share (read-only URI grant) ---

    fun saveTargetToWorkspace(
        target: MaterialActionTarget,
        fileName: String,
        overrideTextContent: String? = null,
        onSuccess: () -> Unit = {},
    ) {
        val mf = files ?: run { showError(R.string.ms_err_no_directory); return }
        val destination = workspaceEntry() ?: rootEntry ?: run {
            showError(R.string.ms_err_no_directory)
            return
        }
        if (busy) return
        val siblings = directoryChildren[destination.ref.documentIds].orEmpty().map { it.name }
        when (validateMaterialName(fileName, siblings)) {
            MaterialNameValidation.INVALID -> { showError(R.string.ms_err_invalid_name); return }
            MaterialNameValidation.DUPLICATE -> { showError(R.string.ms_err_duplicate_name); return }
            MaterialNameValidation.VALID -> Unit
        }
        val cleanName = fileName.trim()
        busy = true
        scope.launch {
            try {
                val inspectedDest = when (val res = mf.inspect(destination.ref)) {
                    is MaterialResult.Success -> res.value
                    else -> { handleFailure(res); return@launch }
                }
                val createdResult: MaterialResult<MaterialEntry> = if (overrideTextContent != null) {
                    val mime = guessMimeTypeForNewFile(cleanName)
                    val bytes = overrideTextContent.toByteArray(Charsets.UTF_8)
                    mf.createFile(inspectedDest.ref, cleanName, mime, MATERIAL_EXPORT_SHARE_MAX_BYTES, { true }) { out ->
                        out.write(bytes)
                    }
                } else {
                    when (target) {
                        is MaterialActionTarget.OrdinaryFile -> {
                            val inspectedSrc = when (val res = mf.inspect(target.entry.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES)) {
                                is MaterialResult.Success -> res.value
                                else -> { handleFailure(res); return@launch }
                            }
                            var innerResult: MaterialResult<MaterialEntry> = MaterialResult.Failed
                            val readRes = mf.read(inspectedSrc.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES, { true }) { input ->
                                innerResult = mf.createFile(
                                    inspectedDest.ref,
                                    cleanName,
                                    inspectedSrc.mimeType.ifBlank { "application/octet-stream" },
                                    MATERIAL_EXPORT_SHARE_MAX_BYTES,
                                    { true },
                                ) { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                            }
                            if (readRes is MaterialResult.Success) innerResult else {
                                @Suppress("UNCHECKED_CAST")
                                readRes as MaterialResult<MaterialEntry>
                            }
                        }
                        is MaterialActionTarget.ArchiveItem -> {
                            val arc = archive ?: run { showError(R.string.ms_err_unavailable); return@launch }
                            var innerResult: MaterialResult<MaterialEntry> = MaterialResult.Failed
                            val readRes = arc.read(target.item.key, MATERIAL_EXPORT_SHARE_MAX_BYTES, { true }) { input ->
                                innerResult = mf.createFile(
                                    inspectedDest.ref,
                                    cleanName,
                                    target.item.mimeType.ifBlank { "application/octet-stream" },
                                    MATERIAL_EXPORT_SHARE_MAX_BYTES,
                                    { true },
                                ) { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                            }
                            if (readRes is MaterialResult.Success) innerResult else {
                                @Suppress("UNCHECKED_CAST")
                                readRes as MaterialResult<MaterialEntry>
                            }
                        }
                        is MaterialActionTarget.SessionJsonl -> {
                            val arc = archive ?: run { showError(R.string.ms_err_unavailable); return@launch }
                            var innerResult: MaterialResult<MaterialEntry> = MaterialResult.Failed
                            val readRes = arc.readSession(
                                target.session.id,
                                target.category,
                                MATERIAL_EXPORT_SHARE_MAX_BYTES,
                                { true },
                            ) { input ->
                                innerResult = mf.createFile(
                                    inspectedDest.ref,
                                    cleanName,
                                    "application/x-ndjson",
                                    MATERIAL_EXPORT_SHARE_MAX_BYTES,
                                    { true },
                                ) { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                            }
                            if (readRes is MaterialResult.Success) innerResult else {
                                @Suppress("UNCHECKED_CAST")
                                readRes as MaterialResult<MaterialEntry>
                            }
                        }
                    }
                }
                when (createdResult) {
                    is MaterialResult.Success -> {
                        reloadDirectorySync(inspectedDest.ref)
                        dataRevision++
                        showToast(R.string.ms_toast_saved_workspace)
                        onSuccess()
                    }
                    else -> handleFailure(createdResult)
                }
            } finally {
                busy = false
            }
        }
    }

    fun requestExport(target: MaterialActionTarget, suggestedName: String, mimeType: String) {
        if (busy) return
        if (target is MaterialActionTarget.OrdinaryFile) {
            busy = true
            scope.launch {
                try {
                    val mf = files ?: run { showError(R.string.ms_err_no_directory); return@launch }
                    when (val result = mf.inspect(target.entry.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES)) {
                        is MaterialResult.Success -> launchPreparedExport(MaterialActionTarget.OrdinaryFile(result.value), suggestedName, mimeType)
                        else -> handleFailure(result)
                    }
                } finally {
                    busy = false
                }
            }
        } else launchPreparedExport(target, suggestedName, mimeType)
    }

    private fun launchPreparedExport(target: MaterialActionTarget, suggestedName: String, mimeType: String) {
        pendingExportTarget = target
        try {
            launchExportPicker(ExportDocumentRequest(suggestedName, mimeType.ifBlank { "*/*" }))
        } catch (_: ActivityNotFoundException) {
            pendingExportTarget = null
            showError(R.string.ms_err_export_unavailable)
        } catch (_: SecurityException) {
            pendingExportTarget = null
            showError(R.string.ms_err_export_unavailable)
        } catch (_: IllegalStateException) {
            pendingExportTarget = null
            showError(R.string.ms_err_export_unavailable)
        }
    }

    fun onExportPickerResult(uri: Uri?) {
        val target = pendingExportTarget ?: return
        pendingExportTarget = null
        if (uri == null) return // User cancelled; do not show success or error.
        if (busy) return
        busy = true
        scope.launch {
            try {
                val writeResult: MaterialResult<Unit> = withContext(Dispatchers.IO) {
                    try {
                        when (target) {
                            is MaterialActionTarget.OrdinaryFile -> {
                                val mf = files ?: return@withContext MaterialResult.NoDirectory
                                mf.read(target.entry.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES, { true }) { input ->
                                    val output = context.contentResolver.openOutputStream(uri, "w")
                                        ?: throw IOException("Export output unavailable")
                                    output.use { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                                }
                            }
                            is MaterialActionTarget.ArchiveItem -> {
                                val arc = archive ?: return@withContext MaterialResult.Unavailable
                                arc.read(target.item.key, MATERIAL_EXPORT_SHARE_MAX_BYTES, { true }) { input ->
                                    val output = context.contentResolver.openOutputStream(uri, "w")
                                        ?: throw IOException("Export output unavailable")
                                    output.use { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                                }
                            }
                            is MaterialActionTarget.SessionJsonl -> {
                                val arc = archive ?: return@withContext MaterialResult.Unavailable
                                arc.readSession(
                                    target.session.id,
                                    target.category,
                                    MATERIAL_EXPORT_SHARE_MAX_BYTES,
                                    { true },
                                ) { input ->
                                    val output = context.contentResolver.openOutputStream(uri, "w")
                                        ?: throw IOException("Export output unavailable")
                                    output.use { out -> copyStreamBounded(input, out, MATERIAL_EXPORT_SHARE_MAX_BYTES) }
                                }
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        MaterialResult.Failed
                    }
                }
                when (writeResult) {
                    is MaterialResult.Success -> showToast(R.string.ms_toast_exported)
                    MaterialResult.Failed -> showError(R.string.ms_err_export_failed)
                    else -> handleFailure(writeResult)
                }
            } finally {
                busy = false
            }
        }
    }

    fun openVideoExternally(target: MaterialActionTarget, chooserTitle: String) {
        if (busy) return
        val expectedAuthority = "${context.packageName}.materials"
        busy = true
        scope.launch {
            try {
                val shareResult: MaterialResult<MaterialShare> = when (target) {
                    is MaterialActionTarget.OrdinaryFile -> {
                        if (target.entry.directory || target.entry.category.managed ||
                            !isVideoFile(target.entry.mimeType, target.entry.name)
                        ) {
                            showError(R.string.ms_err_denied)
                            return@launch
                        }
                        val mf = files ?: run { showError(R.string.ms_err_no_directory); return@launch }
                        mf.openVideo(target.entry) { action ->
                            action.operation == MaterialOperation.READ &&
                                sameMaterialRoot(action.source.ref, target.entry.ref) &&
                                action.source.name == target.entry.name && !action.source.directory &&
                                !action.source.category.managed && isVideoFile(action.source.mimeType, action.source.name)
                        }
                    }
                    is MaterialActionTarget.ArchiveItem -> {
                        val item = target.item
                        val displayName = item.label.orEmpty()
                        if (item.key.category != MaterialCategory.ATTACHMENT || !isVideoFile(item.mimeType, displayName)) {
                            showError(R.string.ms_err_denied)
                            return@launch
                        }
                        val arc = archive ?: run { showError(R.string.ms_err_unavailable); return@launch }
                        val inspected = when (val res = arc.inspect(item.key)) {
                            is MaterialResult.Success -> res.value
                            else -> {
                                availabilityByKey[item.key] = MaterialAvailability.UNAVAILABLE
                                nodeRevision++
                                handleFailure(res)
                                return@launch
                            }
                        }
                        availabilityByKey[item.key] = inspected.availability
                        if (inspected.availability == MaterialAvailability.UNAVAILABLE) {
                            nodeRevision++
                            showError(R.string.ms_err_unavailable)
                            return@launch
                        }
                        if (inspected.key != item.key || !isVideoFile(inspected.mimeType, inspected.label.orEmpty())) {
                            showError(R.string.ms_err_denied)
                            return@launch
                        }
                        arc.share(item.key, MATERIAL_EXPORT_SHARE_MAX_BYTES) { key -> key == item.key }
                    }
                    is MaterialActionTarget.SessionJsonl -> {
                        showError(R.string.ms_err_denied)
                        return@launch
                    }
                }
                when (shareResult) {
                    is MaterialResult.Success -> {
                        if (!isMaterialVideoShareForTarget(shareResult.value, target)) {
                            showError(R.string.ms_err_video_open_unavailable)
                            return@launch
                        }
                        val view = buildMaterialVideoTargetIntent(shareResult.value, expectedAuthority)
                        val hasHandler = view != null && try {
                            canLaunchViewIntent(view)
                        } catch (_: Exception) {
                            false
                        }
                        if (!hasHandler) {
                            showError(R.string.ms_err_video_open_unavailable)
                            return@launch
                        }
                        val intent = buildMaterialVideoViewIntent(
                            share = shareResult.value,
                            chooserTitle = chooserTitle,
                            expectedAuthority = expectedAuthority,
                        )
                        if (intent == null) {
                            showError(R.string.ms_err_video_open_unavailable)
                            return@launch
                        }
                        val launched = try {
                            launchViewIntent(intent)
                        } catch (_: Exception) {
                            false
                        }
                        if (!launched) {
                            showError(R.string.ms_err_video_open_unavailable)
                            return@launch
                        }
                        val recent = when (target) {
                            is MaterialActionTarget.OrdinaryFile -> MaterialRecent.Document(target.entry.ref)
                            is MaterialActionTarget.ArchiveItem -> MaterialRecent.Archive(target.item.key)
                            is MaterialActionTarget.SessionJsonl -> return@launch
                        }
                        archive?.let { arc ->
                            try {
                                arc.markRecent(recent)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                return@let
                            }
                            reloadRecents()
                        }
                    }
                    else -> {
                        if (target is MaterialActionTarget.ArchiveItem && shareResult == MaterialResult.Unavailable) {
                            availabilityByKey[target.item.key] = MaterialAvailability.UNAVAILABLE
                            nodeRevision++
                        }
                        handleFailure(shareResult)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showError(R.string.ms_err_video_open_unavailable)
            } finally {
                busy = false
            }
        }
    }

    fun shareTarget(target: MaterialActionTarget, chooserTitle: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val shareResult: MaterialResult<MaterialShare> = when (target) {
                    is MaterialActionTarget.OrdinaryFile -> {
                        val mf = files ?: run { showError(R.string.ms_err_no_directory); return@launch }
                        val inspected = when (val res = mf.inspect(target.entry.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES)) {
                            is MaterialResult.Success -> res.value
                            else -> { handleFailure(res); return@launch }
                        }
                        mf.share(inspected.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES) { true }
                    }
                    is MaterialActionTarget.ArchiveItem -> {
                        val arc = archive ?: run { showError(R.string.ms_err_unavailable); return@launch }
                        arc.share(target.item.key, MATERIAL_EXPORT_SHARE_MAX_BYTES) { true }
                    }
                    is MaterialActionTarget.SessionJsonl -> {
                        val arc = archive ?: run { showError(R.string.ms_err_unavailable); return@launch }
                        arc.shareSession(target.session.id, target.category, MATERIAL_EXPORT_SHARE_MAX_BYTES) { true }
                    }
                }
                when (shareResult) {
                    is MaterialResult.Success -> {
                        val intent = buildMaterialShareIntent(shareResult.value, chooserTitle)
                        val launched = try {
                            launchShareIntent(intent)
                        } catch (_: Exception) {
                            false
                        }
                        if (!launched) {
                            showError(R.string.ms_err_share_unavailable)
                        }
                    }
                    else -> handleFailure(shareResult)
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun refreshParentOf(ref: MaterialRef) {
        val parentIds = ref.documentIds.dropLast(1)
        if (parentIds.isEmpty()) return
        reloadDirectorySync(MaterialRef(ref.rootKey, parentIds))
    }

    private suspend fun reloadDirectorySync(parentRef: MaterialRef) {
        val mf = files ?: return
        if (!isCurrentDirectory(parentRef)) return
        val generation = rootGeneration
        val topology = directoryTopologyGeneration
        val previous = directoryChildren[parentRef.documentIds]
        val check = beginDirectoryCheck(parentRef)
        val listRes = mf.list(parentRef)
        if (generation != rootGeneration || topology != directoryTopologyGeneration || !isCurrentDirectory(parentRef) ||
            directoryChildren[parentRef.documentIds] != previous || !isCurrentDirectoryCheck(parentRef, check)
        ) return
        when (listRes) {
            is MaterialResult.Success -> {
                if (sameMaterialRoot(parentRef, rootEntry?.ref)) {
                    replaceRootSnapshot(requireNotNull(rootEntry), listRes.value)
                } else {
                    replaceDirectorySnapshot(parentRef, listRes.value)
                }
            }
            MaterialResult.Unavailable, MaterialResult.NoDirectory -> {
                handleFailure(listRes)
            }
            else -> Unit
        }
    }

    private suspend fun handleFailure(result: MaterialResult<*>) {
        if (materialAccessLost(result)) {
            val generation = rootGeneration
            try {
                service.refreshMediaSpace()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A refresh failure alone does not establish that access was revoked.
            }
            if (generation != rootGeneration) return
            if (generation == rootGeneration) {
                val root = try {
                    files?.root() ?: MaterialResult.NoDirectory
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    MaterialResult.Failed
                }
                if (generation != rootGeneration) return
                if (materialAccessLost(root)) invalidateRoot(root)
                else if (root is MaterialResult.Success && !sameMaterialRoot(root.value.ref, rootEntry?.ref)) {
                    invalidateRoot()
                    loadRootAndWorkspace()
                }
            }
        }
        showError(materialResultMessageRes(result))
    }

    fun dispose() {
        refreshJob?.cancel()
        invalidateRoot()
    }
}
