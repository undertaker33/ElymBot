package com.elymbot.android.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import com.elymbot.android.data.MaterialRecent
import com.elymbot.android.data.MaterialRef
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.MaterialSession
import com.elymbot.android.data.MaterialShare
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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
        fileExtensionLower(name) in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp")

internal fun isPreviewableTextFile(mimeType: String, name: String): Boolean {
    if (isPdfFile(mimeType, name) || isImageFile(mimeType, name) || isAudioFile(mimeType, name) || isVideoFile(mimeType, name)) {
        return false
    }
    val lowerMime = mimeType.lowercase(Locale.ROOT)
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
) {
    val files: MaterialFiles? get() = service.materialFiles
    val archive: MaterialArchive? get() = service.materialArchive

    var tab by mutableStateOf(MaterialSpaceTab.DIRECTORY)
    var sortOrder by mutableStateOf(MaterialSortOrder.DEFAULT)
    var routeStack by mutableStateOf<List<MaterialRoute>>(listOf(MaterialRoute.Home))
        private set
    val currentRoute: MaterialRoute get() = routeStack.lastOrNull() ?: MaterialRoute.Home
    var searchQuery by mutableStateOf("")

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

    fun clearPreviewCaches() {
        synchronized(previewCacheLock) {
            previewGeneration++
            thumbnailCache.evictAll()
            thumbnailFailed.clear()
            snippetCache.evictAll()
            snippetFailed.clear()
        }
    }

    private fun invalidateRoot(error: MaterialResult<*>? = null) {
        rootGeneration++
        clearPreviewCaches()
        rootEntry = null
        rootAccessError = error
        directoryChildren.clear()
        loadingDirectories.clear()
        scanQueue = null
        scannedDirectories.clear()
        availabilityByKey.clear()
        recentCards = emptyList()
        nodeRevision++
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
        if (rootEntry?.ref?.rootKey != entry.ref.rootKey) return null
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
        if (rootEntry?.ref?.rootKey != entry.ref.rootKey) return null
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
            loadDirectory(route.entry.ref)
        }
    }

    fun replaceTop(route: MaterialRoute) {
        routeStack = routeStack.dropLast(1) + route
    }

    fun pop(): Boolean {
        if (routeStack.size <= 1) return false
        if (currentRoute is MaterialRoute.Search) {
            searchQuery = ""
        }
        routeStack = routeStack.dropLast(1)
        return true
    }

    fun selectTab(next: MaterialSpaceTab) {
        tab = next
        if (currentRoute !is MaterialRoute.Home) {
            routeStack = listOf(MaterialRoute.Home)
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
        invalidateRoot()
        val generation = ++refreshGeneration
        refreshJob = scope.launch {
            loading = true
            try {
                loadArchiveMetadata()
                currentCoroutineContext().ensureActive()
                loadRootAndWorkspace()
                currentCoroutineContext().ensureActive()
                reloadRecents()
                currentCoroutineContext().ensureActive()
                dataRevision++
            } finally {
                if (generation == refreshGeneration) loading = false
            }
        }
    }

    private suspend fun loadArchiveMetadata() {
        val arc = archive ?: run {
            sessions = emptyList()
            archiveItems.clear()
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
        sessions = loadedSessions
        archiveItems.clear()
        archiveBefore.clear()
        archiveCounts.clear()
        nodeRevision++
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
        val generation = rootGeneration
        val mf = files ?: run {
            invalidateRoot(MaterialResult.NoDirectory)
            return
        }
        val rootRes = mf.root()
        currentCoroutineContext().ensureActive()
        if (generation != rootGeneration) return
        when (rootRes) {
            is MaterialResult.Success -> {
                val root = rootRes.value
                val listRes = mf.list(root.ref)
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration) return
                when (listRes) {
                    is MaterialResult.Success -> {
                        rootEntry = root
                        rootAccessError = null
                        directoryChildren.clear()
                        directoryChildren[root.ref.documentIds] = listRes.value
                        scanQueue = null
                        scannedDirectories.clear()
                    }
                    else -> {
                        invalidateRoot(listRes)
                    }
                }
            }
            else -> {
                invalidateRoot(rootRes)
            }
        }
    }

    fun loadDirectory(parent: MaterialRef) {
        val mf = files ?: return
        if (rootEntry?.ref?.rootKey != parent.rootKey) return
        val generation = rootGeneration
        val key = parent.documentIds
        loadingDirectories[key] = true
        scope.launch {
            try {
                val res = mf.list(parent)
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration) return@launch
                when (res) {
                    is MaterialResult.Success -> {
                        directoryChildren[key] = res.value
                        dataRevision++
                    }
                    MaterialResult.Unavailable, MaterialResult.NoDirectory -> {
                        handleFailure(res)
                    }
                    else -> showError(materialResultMessageRes(res))
                }
            } finally {
                if (generation == rootGeneration) loadingDirectories.remove(key)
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
                    val rootList = try {
                        mf.list(root.ref)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MaterialResult.Failed
                    }
                    currentCoroutineContext().ensureActive()
                    if (generation != rootGeneration) return
                    if (rootList !is MaterialResult.Success) {
                        if (rootList == MaterialResult.Unavailable || rootList == MaterialResult.NoDirectory) {
                            invalidateRoot(rootList)
                        }
                        handleFailure(rootList)
                        return
                    }
                    val rootChildren = rootList.value
                    rootGeneration++
                    generation = rootGeneration
                    clearPreviewCaches()
                    loadingDirectories.clear()
                    directoryChildren.clear()
                    directoryChildren[root.ref.documentIds] = rootChildren
                    scannedDirectories.clear()
                    scannedDirectories.add(root.ref.documentIds)
                    scanQueue = rootChildren
                        .filter { it.directory && !it.category.managed }
                        .map { it.ref }
                    nodeRevision++
                    scope.launch { reloadRecents() }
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
            val result = try {
                mf.list(next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MaterialResult.Failed
            }
            currentCoroutineContext().ensureActive()
            if (generation != rootGeneration) return
            if (result !is MaterialResult.Success) {
                handleFailure(result)
                return
            }
            val children = result.value
            directoryChildren[next.documentIds] = children
            nodeRevision++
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

    private suspend fun reloadRecents() {
        val generation = rootGeneration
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
        val resolved = buildList {
            for (item in raw) {
                currentCoroutineContext().ensureActive()
                if (generation != rootGeneration) return
                when (item) {
                    is MaterialRecent.Document -> {
                        if (mf == null || rootEntry?.ref?.rootKey != item.ref.rootKey) continue
                        val cached = directoryChildren.values.asSequence().flatten()
                            .firstOrNull { it.ref.rootKey == item.ref.rootKey && it.ref.documentIds == item.ref.documentIds }
                        val entry = cached ?: (mf.inspect(item.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES) as? MaterialResult.Success)?.value
                        if (generation != rootGeneration) return
                        if (entry != null && !entry.directory && !entry.category.managed) {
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
                        if (generation != rootGeneration) return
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
        if (generation != rootGeneration) return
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
        if (rootEntry?.ref?.rootKey != parentRef.rootKey) return
        val generation = rootGeneration
        val listRes = mf.list(parentRef)
        if (generation != rootGeneration) return
        when (listRes) {
            is MaterialResult.Success -> {
                directoryChildren[parentRef.documentIds] = listRes.value
            }
            MaterialResult.Unavailable, MaterialResult.NoDirectory -> {
                handleFailure(listRes)
            }
            else -> Unit
        }
    }

    private suspend fun handleFailure(result: MaterialResult<*>) {
        if (result == MaterialResult.Unavailable || result == MaterialResult.NoDirectory) {
            val generation = rootGeneration
            service.refreshMediaSpace()
            if (generation != rootGeneration) return
            if (generation == rootGeneration) {
                val root = files?.root()
                if (generation != rootGeneration) return
                if (generation == rootGeneration && (root !is MaterialResult.Success ||
                        root.value.ref.rootKey != rootEntry?.ref?.rootKey)) {
                    invalidateRoot(result)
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
