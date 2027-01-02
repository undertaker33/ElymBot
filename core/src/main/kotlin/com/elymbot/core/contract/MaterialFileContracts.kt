package com.elymbot.core.contract

import kotlinx.serialization.json.JsonElement

/** Paths contain display-name components relative to the selected material tree. They are not URIs. */
sealed interface MaterialFileRequest {
    val path: List<String>

    data class ListEntries(override val path: List<String>, val offset: Int, val limit: Int) : MaterialFileRequest
    data class Search(override val path: List<String>, val query: String, val contents: Boolean, val afterPath: List<String>?) : MaterialFileRequest
    data class Read(override val path: List<String>, val offset: Long, val limit: Int, val page: Int? = null) : MaterialFileRequest
    data class Create(override val path: List<String>, val name: String, val directory: Boolean, val content: String?, val mimeType: String) : MaterialFileRequest
    data class Modify(override val path: List<String>, val content: String) : MaterialFileRequest
    /** Exactly one of destination or name is provided. */
    data class Move(override val path: List<String>, val destination: List<String>?, val name: String?) : MaterialFileRequest
    data class Delete(override val path: List<String>) : MaterialFileRequest
}

enum class MaterialFileStatus { SUCCESS, DENIED, UNAVAILABLE, CONFLICT, TOO_LARGE, FAILED, UNCERTAIN }

data class MaterialFileResult(val status: MaterialFileStatus, val data: JsonElement? = null)

/** The host resolves every path and authorizes the exact operation against the current tree. */
fun interface MaterialFileAccess {
    suspend fun execute(context: ToolExecutionContext, request: MaterialFileRequest): MaterialFileResult
}

/** Reopens an exact host-issued image locator before model delivery. */
interface MaterialFileImageReader : MaterialFileAccess {
    suspend fun readMaterialImage(context: ToolExecutionContext, request: MaterialFileRequest.Read, locator: String): ModelContentPart.Image?
}
