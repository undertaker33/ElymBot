package com.elymbot.core.tool

import com.elymbot.core.contract.MaterialFileAccess
import com.elymbot.core.contract.MaterialFileImageReader
import com.elymbot.core.contract.MaterialFileRequest
import com.elymbot.core.contract.MaterialFileStatus
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Each operation has its own permission-center entry. The host resolves and authorizes the request. */
enum class MaterialFileToolKind(val id: String, val toolName: String, val readOnly: Boolean) {
    LIST("core.material_list", "MaterialList", true),
    SEARCH("core.material_search", "MaterialSearch", true),
    READ("core.material_read", "MaterialRead", true),
    CREATE("core.material_create", "MaterialCreate", false),
    MODIFY("core.material_modify", "MaterialModify", false),
    MOVE("core.material_move", "MaterialMove", false),
    DELETE("core.material_delete", "MaterialDelete", false),
}

class MaterialFileToolSource(
    private val kind: MaterialFileToolKind,
    private val access: MaterialFileAccess,
) : ReadOnlyToolSource {
    internal val canRequestConfirmation: Boolean = kind in setOf(
        MaterialFileToolKind.MODIFY, MaterialFileToolKind.MOVE, MaterialFileToolKind.DELETE,
    )
    internal suspend fun readImage(context: ToolExecutionContext, arguments: String, locator: String) =
        (parse(kind, arguments) as? MaterialFileRequest.Read)?.let { (access as? MaterialFileImageReader)?.readMaterialImage(context, it, locator) }
    override val definition = ToolDefinition(kind.id, kind.toolName, DESCRIPTIONS.getValue(kind), schema(kind),
        setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION))

    override fun isReadOnly(call: ModelToolCall): Boolean = kind.readOnly

    override suspend fun execute(
        call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val request = parse(kind, call.argumentsJson)
            ?: return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Invalid material operation arguments.")
        val result = access.execute(context, request)
        val content = buildJsonObject {
            put("status", result.status.name)
            result.data?.let { put("data", it) }
            if (result.status == MaterialFileStatus.UNCERTAIN) {
                put("message", "The provider outcome is uncertain. Inspect the file before retrying.")
            }
        }
        return ToolExecutionResult(call.callId, when (result.status) {
            MaterialFileStatus.SUCCESS -> ToolResultStatus.SUCCESS
            MaterialFileStatus.DENIED -> ToolResultStatus.REJECTED
            else -> ToolResultStatus.FAILED
        }, content.toString())
    }

    companion object {
        private const val MAX_CONTENT_BYTES = 64 * 1024
        private const val DEFAULT_READ_BYTES = 2_048
        private const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private val MIME_TYPES = setOf("text/plain", "text/markdown", "text/csv", "application/json")
        private val DESCRIPTIONS = mapOf(
            MaterialFileToolKind.LIST to "List ordinary files and directories in the selected material tree. Paths are relative to that tree.",
            MaterialFileToolKind.SEARCH to "Search ordinary material names or text contents. Continue a bounded search with the returned afterPath.",
            MaterialFileToolKind.READ to "Read an ordinary text file, document or image. Continue text with nextOffset; use page for a PDF image. Managed material is unavailable here.",
            MaterialFileToolKind.CREATE to "Create a new ordinary text file or directory. Existing names are never overwritten.",
            MaterialFileToolKind.MODIFY to "Replace the full contents of an ordinary text file. The host may ask for approval.",
            MaterialFileToolKind.MOVE to "Move an ordinary item to a directory or rename it. Supply exactly one of destination or name.",
            MaterialFileToolKind.DELETE to "Delete an ordinary file or empty directory. The host may ask for approval.",
        )

        private fun schema(kind: MaterialFileToolKind): String {
            fun string(max: Int) = buildJsonObject { put("type", "string"); put("maxLength", max) }
            val properties = buildJsonObject {
                put("path", string(1024))
                when (kind) {
                    MaterialFileToolKind.LIST -> {
                        put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 100000) })
                        put("limit", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 200) })
                    }
                    MaterialFileToolKind.READ -> {
                        put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", MAX_FILE_BYTES) })
                        put("limit", buildJsonObject { put("type", "integer"); put("minimum", 4); put("maximum", MAX_CONTENT_BYTES) })
                        put("page", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 64) })
                    }
                    MaterialFileToolKind.SEARCH -> { put("query", string(256)); put("contents", buildJsonObject { put("type", "boolean") }); put("afterPath", string(1024)) }
                    MaterialFileToolKind.CREATE -> {
                        put("name", string(120)); put("directory", buildJsonObject { put("type", "boolean") })
                        put("content", string(MAX_CONTENT_BYTES)); put("mimeType", string(80))
                    }
                    MaterialFileToolKind.MODIFY -> put("content", string(MAX_CONTENT_BYTES))
                    MaterialFileToolKind.MOVE -> { put("destination", string(1024)); put("name", string(120)) }
                    else -> Unit
                }
            }
            val required = when (kind) {
                MaterialFileToolKind.LIST -> emptyList()
                MaterialFileToolKind.SEARCH -> listOf("query")
                MaterialFileToolKind.CREATE -> listOf("name", "directory")
                MaterialFileToolKind.MODIFY -> listOf("path", "content")
                else -> listOf("path")
            }
            return buildJsonObject {
                put("type", "object"); put("properties", properties)
                put("required", JsonArray(required.map(::JsonPrimitive))); put("additionalProperties", false)
            }.toString()
        }

        internal fun parse(kind: MaterialFileToolKind, json: String): MaterialFileRequest? {
            if (json.length > MAX_CONTENT_BYTES * 6 + 4096) return null
            val args = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            val allowed = when (kind) {
                MaterialFileToolKind.LIST -> setOf("path", "offset", "limit")
                MaterialFileToolKind.READ -> setOf("path", "offset", "limit", "page")
                MaterialFileToolKind.SEARCH -> setOf("path", "query", "contents", "afterPath")
                MaterialFileToolKind.CREATE -> setOf("path", "name", "directory", "content", "mimeType")
                MaterialFileToolKind.MODIFY -> setOf("path", "content")
                MaterialFileToolKind.MOVE -> setOf("path", "destination", "name")
                else -> setOf("path")
            }
            if (args.keys.any { it !in allowed }) return null
            fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun bool(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            fun integer(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
            fun long(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
            fun content() = string("content")?.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_CONTENT_BYTES }
            fun name(key: String) = string(key)?.takeIf(::validName)
            val path = if ("path" in args) parsePath(string("path") ?: return null) ?: return null else emptyList()
            if (kind !in setOf(MaterialFileToolKind.LIST, MaterialFileToolKind.SEARCH, MaterialFileToolKind.CREATE) && path.isEmpty()) return null
            return when (kind) {
                MaterialFileToolKind.LIST -> {
                    val offset = if ("offset" in args) integer("offset") ?: return null else 0
                    val limit = if ("limit" in args) integer("limit") ?: return null else 100
                    if (offset !in 0..100000 || limit !in 1..200) return null
                    MaterialFileRequest.ListEntries(path, offset, limit)
                }
                MaterialFileToolKind.SEARCH -> MaterialFileRequest.Search(path,
                    string("query")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null,
                    if ("contents" in args) bool("contents") ?: return null else false,
                    if ("afterPath" in args) parsePath(string("afterPath") ?: return null)?.takeIf { it.isNotEmpty() } ?: return null else null)
                MaterialFileToolKind.READ -> {
                    val offset = if ("offset" in args) long("offset") ?: return null else 0L
                    val limit = if ("limit" in args) integer("limit") ?: return null else DEFAULT_READ_BYTES
                    val page = if ("page" in args) integer("page") ?: return null else null
                    if (offset !in 0..MAX_FILE_BYTES || limit !in 4..MAX_CONTENT_BYTES || page != null && page !in 1..64) return null
                    MaterialFileRequest.Read(path, offset, limit, page)
                }
                MaterialFileToolKind.CREATE -> {
                    val directory = bool("directory") ?: return null
                    val value = if ("content" in args) content() ?: return null else null
                    val mime = if ("mimeType" in args) string("mimeType") ?: return null else "text/plain"
                    if ((directory && (value != null || "mimeType" in args)) || mime !in MIME_TYPES) return null
                    MaterialFileRequest.Create(path, name("name") ?: return null, directory, value, mime)
                }
                MaterialFileToolKind.MODIFY -> MaterialFileRequest.Modify(path, content() ?: return null)
                MaterialFileToolKind.MOVE -> {
                    if (("destination" in args) == ("name" in args)) return null
                    val destination = if ("destination" in args) parsePath(string("destination") ?: return null) ?: return null else null
                    val newName = if ("name" in args) name("name") ?: return null else null
                    MaterialFileRequest.Move(path, destination, newName)
                }
                MaterialFileToolKind.DELETE -> MaterialFileRequest.Delete(path)
            }
        }

        private fun parsePath(path: String): List<String>? {
            if (path.length > 1024) return null
            if (path.isEmpty()) return emptyList()
            val parts = path.split('/')
            return parts.takeIf { it.size <= 32 && it.all(::validName) }
        }

        private fun validName(name: String): Boolean = name.isNotBlank() && name.length <= 120 && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }
    }
}
