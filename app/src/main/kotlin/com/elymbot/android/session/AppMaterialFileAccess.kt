package com.elymbot.android.session

import com.elymbot.android.data.MATERIAL_FINGERPRINT_LIMIT
import com.elymbot.android.data.MaterialAction
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialExecutionGuard
import com.elymbot.android.data.MaterialFiles
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.MaterialFileAccess
import com.elymbot.core.contract.MaterialFileImageReader
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.MaterialFileRequest
import com.elymbot.core.contract.MaterialFileResult
import com.elymbot.core.contract.MaterialFileStatus
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.tool.MaterialFileToolKind
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Resolves only ordinary entries in the current SAF tree and rechecks the live grant at each boundary. */
internal class AppMaterialFileAccess(
    private val files: MaterialFiles,
    private val permission: suspend (ToolExecutionContext, String) -> Pair<ToolPermissionSource, ToolPermissionLevel>?,
    private val confirm: suspend (ToolExecutionContext, MaterialAction, String?) -> Boolean,
    private val documents: MaterialDocumentProjection? = null,
) : MaterialFileImageReader {
    override suspend fun execute(context: ToolExecutionContext, request: MaterialFileRequest): MaterialFileResult {
        val kind = when (request) {
            is MaterialFileRequest.ListEntries -> MaterialFileToolKind.LIST
            is MaterialFileRequest.Search -> MaterialFileToolKind.SEARCH
            is MaterialFileRequest.Read -> MaterialFileToolKind.READ
            is MaterialFileRequest.Create -> MaterialFileToolKind.CREATE
            is MaterialFileRequest.Modify -> MaterialFileToolKind.MODIFY
            is MaterialFileRequest.Move -> MaterialFileToolKind.MOVE
            is MaterialFileRequest.Delete -> MaterialFileToolKind.DELETE
        }
        return try {
            val grant = permission(context, kind.id) ?: throw Failure(MaterialFileStatus.DENIED)
            if (grant.first !in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.APP_PERSONA, ToolPermissionSource.PLATFORM_OWNER)) {
                throw Failure(MaterialFileStatus.DENIED)
            }
            val operation = Invocation(context, kind.id, grant)
            val data = operation.run(request)
            MaterialFileResult(MaterialFileStatus.SUCCESS, data)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Failure) {
            MaterialFileResult(failure.status)
        } catch (_: Exception) {
            MaterialFileResult(MaterialFileStatus.FAILED)
        }
    }

    override suspend fun readMaterialImage(context: ToolExecutionContext, request: MaterialFileRequest.Read, locator: String): ModelContentPart.Image? {
        return try {
            val grant = permission(context, MaterialFileToolKind.READ.id) ?: return null
            if (grant.first !in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.APP_PERSONA, ToolPermissionSource.PLATFORM_OWNER)) return null
            Invocation(context, MaterialFileToolKind.READ.id, grant).image(request, locator)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private inner class Invocation(
        private val context: ToolExecutionContext,
        private val toolId: String,
        private val grant: Pair<ToolPermissionSource, ToolPermissionLevel>,
    ) {
        private lateinit var rootKey: String
        private var callbackFailure: MaterialFileStatus? = null
        private var approvedAction: MaterialAction? = null
        private var approvedRequiresRead = false

        private fun executionGuard() = MaterialExecutionGuard { action ->
                val approved = approvedAction
                val matches = approved != null && action.operation == approved.operation && action.name == approved.name &&
                    sameIdentity(approved.source, action.source) &&
                    (if (approved.destination == null) action.destination == null else action.destination?.let { sameIdentity(approved.destination, it) } == true)
                if (!matches) false else try {
                    checkGrant()
                    if (approvedRequiresRead && permission(context, MaterialFileToolKind.READ.id) != (grant.first to ToolPermissionLevel.ALLOW)) {
                        throw Failure(MaterialFileStatus.DENIED)
                    }
                    true
                } catch (failure: Failure) {
                    callbackFailure = failure.status
                    false
                }
            }

        suspend fun run(request: MaterialFileRequest): JsonElement = try {
            withContext(executionGuard()) { perform(request) }
        } catch (failure: Failure) {
            val specific = callbackFailure
            if (failure.status == MaterialFileStatus.DENIED && specific != null) throw Failure(specific)
            throw failure
        }

        suspend fun image(request: MaterialFileRequest.Read, locator: String): ModelContentPart.Image? = withContext(executionGuard()) {
            checkGrant()
            val root = files.root().value(); rootKey = root.ref.rootKey; ordinary(root)
            val entry = resolve(root, request.path, MATERIAL_FINGERPRINT_LIMIT)
            val page = request.page ?: (if (isPdf(entry)) locator.substringAfterLast('-').toIntOrNull() else 0) ?: return@withContext null
            if (locator != imageToken(entry, page) || entry.directory) return@withContext null
            val result = files.read(entry.ref, if (page == 0) IMAGE_LIMIT else DOCUMENT_LIMIT, actionGuard(entry, MaterialOperation.READ)) { input ->
                if (page == 0 && entry.mimeType.startsWith("image/", true)) {
                    val bytes = readBytesBounded(input, IMAGE_LIMIT)
                    ModelContentPart.Image(bytes, entry.mimeType.lowercase())
                } else if (page in 1..64 && isPdf(entry)) {
                    val frame = documents?.page(input, page) { permission(context, toolId) == grant }
                    frame?.let { ModelContentPart.Image(it.bytes, it.mediaType) }
                } else null
            }.value()
            checkGrant()
            result
        }

        private suspend fun perform(request: MaterialFileRequest): JsonElement {
            checkGrant()
            val root = files.root().value()
            rootKey = root.ref.rootKey
            ordinary(root)
            checkGrant()
            val source = resolve(root, request.path, if (request is MaterialFileRequest.Modify) TEXT_LIMIT else MATERIAL_FINGERPRINT_LIMIT)
            return when (request) {
                is MaterialFileRequest.ListEntries -> {
                    val children = list(source).sortedWith(compareBy<MaterialEntry> { it.name.lowercase() }.thenBy { it.name })
                    var budget = RESULT_BYTES
                    val page = children.drop(request.offset.coerceAtLeast(0)).take(request.limit.coerceIn(1, 200)).takeWhile {
                        val size = entryJson(it).toString().toByteArray(Charsets.UTF_8).size + 1
                        if (size > budget) false else { budget -= size; true }
                    }
                    buildJsonObject {
                        put("entries", buildJsonArray { page.forEach { add(entryJson(it)) } })
                        if (request.offset + page.size < children.size) put("nextOffset", request.offset + page.size) else put("nextOffset", JsonNull)
                    }
                }
                is MaterialFileRequest.Search -> search(source, request)
                is MaterialFileRequest.Read -> readPage(source, request)
                is MaterialFileRequest.Create -> {
                    requireDirectory(source)
                    val content = request.content.orEmpty()
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    if (bytes.size > TEXT_LIMIT || request.directory && request.content != null) throw Failure(MaterialFileStatus.TOO_LARGE)
                    val authorize = actionGuard(source, if (request.directory) MaterialOperation.CREATE_DIRECTORY else MaterialOperation.CREATE_FILE,
                        name = request.name)
                    val result = if (request.directory) files.createDirectory(source.ref, request.name, authorize)
                    else files.createFile(source.ref, request.name, request.mimeType, TEXT_LIMIT, authorize) { it.write(bytes) }
                    entryJson(result.value())
                }
                is MaterialFileRequest.Modify -> {
                    if (source.directory || !isText(source)) throw Failure(MaterialFileStatus.CONFLICT)
                    val bytes = request.content.toByteArray(Charsets.UTF_8)
                    if (bytes.size > TEXT_LIMIT) throw Failure(MaterialFileStatus.TOO_LARGE)
                    entryJson(files.modify(source.ref, TEXT_LIMIT, actionGuard(source, MaterialOperation.MODIFY, content = request.content)) {
                        it.write(bytes)
                    }.value())
                }
                is MaterialFileRequest.Move -> {
                    val destination = request.destination?.let { resolve(root, it, MATERIAL_FINGERPRINT_LIMIT).also(::requireDirectory) }
                    val result = if (destination != null && request.name == null) {
                        files.move(source.ref, destination.ref, actionGuard(source, MaterialOperation.MOVE, destination = destination))
                    } else if (destination == null && request.name != null) {
                        val name = request.name ?: throw Failure(MaterialFileStatus.CONFLICT)
                        files.rename(source.ref, name, actionGuard(source, MaterialOperation.RENAME, name = name))
                    } else throw Failure(MaterialFileStatus.CONFLICT)
                    entryJson(result.value())
                }
                is MaterialFileRequest.Delete -> {
                    files.delete(source.ref, actionGuard(source, MaterialOperation.DELETE)).value()
                    buildJsonObject { put("path", display(source.path)) }
                }
            }
        }

        private suspend fun checkGrant() {
            if (permission(context, toolId) != grant) throw Failure(MaterialFileStatus.DENIED)
        }

        private fun ordinary(entry: MaterialEntry): MaterialEntry {
            if (entry.category.managed || entry.sessionId != null && entry.sessionId != context.sessionId ||
                entry.ref.rootKey != rootKey || entry.path.any { !validName(it) } || display(entry.path).length > 1024
            ) throw Failure(MaterialFileStatus.DENIED)
            return entry
        }

        private fun validName(name: String): Boolean = name.isNotBlank() && name.length <= 120 && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }

        private fun requireDirectory(entry: MaterialEntry) {
            if (!entry.directory) throw Failure(MaterialFileStatus.CONFLICT)
        }

        private suspend fun inspect(entry: MaterialEntry, limit: Long): MaterialEntry {
            checkGrant()
            ordinary(entry)
            val current = ordinary(files.inspect(entry.ref, limit).value())
            if (!sameIdentity(entry, current)) throw Failure(MaterialFileStatus.CONFLICT)
            checkGrant()
            return current
        }

        private suspend fun resolve(root: MaterialEntry, path: List<String>, limit: Long): MaterialEntry {
            if (path.size > 32 || path.any { !validName(it) }) throw Failure(MaterialFileStatus.DENIED)
            var current = root
            for (part in path) {
                val matches = list(current).filter { it.name == part }
                if (matches.size != 1) throw Failure(if (matches.isEmpty()) MaterialFileStatus.UNAVAILABLE else MaterialFileStatus.CONFLICT)
                current = ordinary(matches.single())
            }
            return inspect(current, limit)
        }

        private suspend fun list(parent: MaterialEntry): List<MaterialEntry> {
            requireDirectory(parent)
            val current = inspect(parent, MATERIAL_FINGERPRINT_LIMIT)
            val entries = files.list(current.ref).value()
            inspect(current, MATERIAL_FINGERPRINT_LIMIT)
            checkGrant()
            return entries.filter { !it.category.managed && (it.sessionId == null || it.sessionId == context.sessionId) &&
                it.ref.rootKey == rootKey && it.path.all(::validName) && display(it.path).length <= 1024 }
        }

        private fun sameIdentity(a: MaterialEntry, b: MaterialEntry): Boolean =
            a.ref.rootKey == b.ref.rootKey && a.ref.documentIds == b.ref.documentIds && a.name == b.name && a.path == b.path &&
                a.category == b.category && a.sessionId == b.sessionId && a.mimeType == b.mimeType &&
                (a.ref.fingerprint == null || a.ref.fingerprint == b.ref.fingerprint)

        private suspend fun actionGuard(
            source: MaterialEntry, operation: MaterialOperation, destination: MaterialEntry? = null,
            name: String? = null, content: String? = null, requireRead: Boolean = false,
        ): suspend (MaterialAction) -> Boolean = { action ->
            try {
                suspend fun valid(): Boolean {
                    checkGrant()
                    if (requireRead && permission(context, MaterialFileToolKind.READ.id) != (grant.first to ToolPermissionLevel.ALLOW)) return false
                    val checkedSource = inspect(source, source.ref.fingerprintLimit ?: MATERIAL_FINGERPRINT_LIMIT)
                    val checkedDestination = destination?.let { inspect(it, MATERIAL_FINGERPRINT_LIMIT) }
                    return action.operation == operation && sameIdentity(checkedSource, action.source) &&
                        (if (checkedDestination == null) action.destination == null else action.destination?.let { sameIdentity(checkedDestination, it) } == true) &&
                        action.name == name
                }
                if (!valid()) throw Failure(MaterialFileStatus.CONFLICT)
                if (operation in setOf(MaterialOperation.MODIFY, MaterialOperation.MOVE, MaterialOperation.RENAME, MaterialOperation.DELETE) &&
                    grant.second == ToolPermissionLevel.ASK && !confirm(context, action, content)
                ) throw Failure(MaterialFileStatus.DENIED)
                if (!valid()) throw Failure(MaterialFileStatus.CONFLICT)
                approvedAction = action
                approvedRequiresRead = requireRead
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Failure) {
                callbackFailure = failure.status
                false
            }
        }

        private suspend fun readText(entry: MaterialEntry, requireRead: Boolean = false): String {
            if (entry.directory || !isText(entry)) throw Failure(MaterialFileStatus.CONFLICT)
            val result = files.read(entry.ref, TEXT_LIMIT, actionGuard(entry, MaterialOperation.READ, requireRead = requireRead)) { input ->
                readUtf8(input, TEXT_LIMIT)
            }
            val text = result.value()
            checkGrant()
            if (requireRead && permission(context, MaterialFileToolKind.READ.id) != (grant.first to ToolPermissionLevel.ALLOW)) {
                throw Failure(MaterialFileStatus.DENIED)
            }
            return text
        }

        private suspend fun readPage(entry: MaterialEntry, request: MaterialFileRequest.Read): JsonElement {
            if (entry.directory || request.offset !in 0L..MATERIAL_FINGERPRINT_LIMIT || request.limit !in 4..TEXT_LIMIT.toInt()) {
                throw Failure(MaterialFileStatus.CONFLICT)
            }
            if (!isText(entry) || isPdf(entry) || isDocx(entry) || request.page != null) return readMedia(entry, request)
            val result = files.read(entry.ref, MATERIAL_FINGERPRINT_LIMIT, actionGuard(entry, MaterialOperation.READ)) { input ->
                var remaining = request.offset
                while (remaining > 0) {
                    currentCoroutineContext().ensureActive()
                    val skipped = input.skip(remaining)
                    if (skipped > 0) remaining -= skipped else if (input.read() < 0) throw Failure(MaterialFileStatus.CONFLICT) else remaining--
                }
                val bytes = ByteArray(request.limit)
                var count = 0
                while (count < bytes.size) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                val eof = count < bytes.size || input.read() < 0
                val buffer = ByteBuffer.wrap(bytes, 0, count)
                val chars = CharBuffer.allocate(count)
                val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                val decoded = decoder.decode(buffer, chars, eof)
                if (decoded.isError || decoded.isOverflow) throw Failure(MaterialFileStatus.CONFLICT)
                if (eof && decoder.flush(chars).isError) throw Failure(MaterialFileStatus.CONFLICT)
                val consumed = buffer.position()
                if (consumed == 0 && count > 0) throw Failure(MaterialFileStatus.CONFLICT)
                chars.flip()
                val text = chars.toString()
                buildJsonObject {
                    put("entry", entryJson(entry)); put("text", text); put("offset", request.offset)
                    if (eof && consumed == count) put("nextOffset", JsonNull) else put("nextOffset", request.offset + consumed)
                }
            }
            val page = result.value()
            checkGrant()
            return page
        }

        private suspend fun readMedia(entry: MaterialEntry, request: MaterialFileRequest.Read): JsonElement {
            if (entry.mimeType.startsWith("image/", true)) {
                if (request.offset != 0L || request.page != null || (entry.size ?: Long.MAX_VALUE) > IMAGE_LIMIT) throw Failure(MaterialFileStatus.TOO_LARGE)
                return buildJsonObject { put("entry", entryJson(entry)); put("imageLocator", imageToken(entry, 0)) }
            }
            if (!isPdf(entry) && !isDocx(entry)) {
                if (request.page != null || request.offset != 0L) throw Failure(MaterialFileStatus.CONFLICT)
                return buildJsonObject { put("entry", entryJson(entry)); put("contentAvailable", false) }
            }
            val projector = documents ?: throw Failure(MaterialFileStatus.FAILED)
            suspend fun authorized() = permission(context, toolId) == grant
            if (request.page != null) {
                if (!isPdf(entry) || request.offset != 0L) throw Failure(MaterialFileStatus.CONFLICT)
                val page = request.page ?: throw Failure(MaterialFileStatus.CONFLICT)
                files.read(entry.ref, DOCUMENT_LIMIT, actionGuard(entry, MaterialOperation.READ)) { input ->
                    projector.page(input, page) { authorized() }
                }.value() ?: throw Failure(MaterialFileStatus.UNAVAILABLE)
                checkGrant()
                return buildJsonObject { put("entry", entryJson(entry)); put("imageLocator", imageToken(entry, page)) }
            }
            val projection = files.read(entry.ref, DOCUMENT_LIMIT, actionGuard(entry, MaterialOperation.READ)) { input ->
                projector.project(input, entry.name, entry.mimeType) { authorized() }
            }.value() ?: throw Failure(MaterialFileStatus.FAILED)
            checkGrant()
            if (projection.text.isEmpty() && projection.imagePages.isNotEmpty()) {
                val page = projection.imagePages.first()
                return buildJsonObject { put("entry", entryJson(entry)); put("imageLocator", imageToken(entry, page)); put("page", page) }
            }
            if (request.offset > projection.text.length) throw Failure(MaterialFileStatus.CONFLICT)
            val start = request.offset.toInt()
            if (start in 1 until projection.text.length && projection.text[start].isLowSurrogate()) throw Failure(MaterialFileStatus.CONFLICT)
            var end = minOf(projection.text.length, start + request.limit)
            if (end < projection.text.length && end > start && projection.text[end].isLowSurrogate()) end--
            return buildJsonObject {
                put("entry", entryJson(entry)); put("text", projection.text.substring(start, end)); put("offset", start)
                put("offsetUnit", "characters"); put("truncated", projection.truncated)
                put("imagePages", JsonArray(projection.imagePages.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                if (end < projection.text.length) put("nextOffset", end) else put("nextOffset", JsonNull)
            }
        }

        private suspend fun search(root: MaterialEntry, request: MaterialFileRequest.Search): JsonElement {
            requireDirectory(root)
            suspend fun checkSearchGrant() {
                checkGrant()
                if (request.contents && permission(context, MaterialFileToolKind.READ.id) != (grant.first to ToolPermissionLevel.ALLOW)) {
                    throw Failure(MaterialFileStatus.DENIED)
                }
            }
            suspend fun checkTree() {
                checkSearchGrant()
                if (files.root().value().ref.rootKey != rootKey) throw Failure(MaterialFileStatus.CONFLICT)
            }
            val cursor = request.afterPath
            if (cursor != null && (cursor.size <= root.path.size || cursor.take(root.path.size) != root.path || cursor.any { !validName(it) })) {
                throw Failure(MaterialFileStatus.CONFLICT)
            }
            fun comparePath(a: List<String>, b: List<String>): Int {
                for (i in 0 until minOf(a.size, b.size)) {
                    val c = a[i].compareTo(b[i])
                    if (c != 0) return c
                }
                return a.size.compareTo(b.size)
            }
            val stack = ArrayDeque<Pair<MaterialEntry, Int>>()
            var skipped = 0
            var depthLimited = false
            suspend fun enqueue(directory: MaterialEntry, depth: Int) {
                try {
                    val groups = list(directory).groupBy { it.name }
                    skipped += groups.values.count { it.size != 1 }
                    groups.values.filter { it.size == 1 }.map { it.single() }.sortedByDescending { it.name }
                        .forEach { stack.addLast(it to depth) }
                } catch (failure: Failure) {
                    checkTree()
                    if (directory.ref.documentIds == root.ref.documentIds) throw failure
                    skipped++
                }
            }
            checkSearchGrant()
            enqueue(root, 0)
            val matches = mutableListOf<JsonElement>()
            var visited = 0
            var reads = 0
            var budget = RESULT_BYTES
            var last: List<String>? = null
            var stopped = false
            while (stack.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val (entry, depth) = stack.removeLast()
                if (cursor != null && comparePath(entry.path, cursor) <= 0) {
                    if (entry.directory && cursor.take(entry.path.size) == entry.path && depth < SEARCH_DEPTH) enqueue(entry, depth + 1)
                    continue
                }
                if (visited >= SEARCH_VISITS || matches.size >= SEARCH_MATCHES) { stopped = true; break }
                var matched = entry.name.contains(request.query, ignoreCase = true)
                var line: Int? = null
                var snippet: String? = null
                if (!matched && request.contents && !entry.directory && isText(entry)) {
                    if ((entry.size ?: Long.MAX_VALUE) > SEARCH_TEXT_LIMIT) skipped++ else {
                        if (reads >= SEARCH_READS) { stopped = true; break }
                        reads++
                        try {
                            val text = readText(inspect(entry, SEARCH_TEXT_LIMIT), requireRead = true)
                            val index = text.indexOf(request.query, ignoreCase = true)
                            if (index >= 0) {
                                matched = true
                                line = text.take(index).count { it == '\n' } + 1
                                val start = text.lastIndexOf('\n', index).let { if (it < 0) 0 else it + 1 }
                                val end = text.indexOf('\n', index).let { if (it < 0) text.length else it }
                                val value = text.substring(start, minOf(end, start + 160))
                                snippet = if (value.lastOrNull()?.isHighSurrogate() == true) value.dropLast(1) else value
                            }
                        } catch (failure: Failure) {
                            checkTree()
                            skipped++
                        }
                    }
                }
                if (matched) {
                    val hit = buildJsonObject {
                        (entryJson(entry) as JsonObject).forEach { (key, value) -> put(key, value) }
                        line?.let { put("line", it) }; snippet?.let { put("snippet", it) }
                    }
                    val size = hit.toString().toByteArray(Charsets.UTF_8).size + 1
                    if (size > budget) {
                        if (last != null) { stopped = true; break }
                        skipped++
                        visited++
                        last = entry.path
                        if (entry.directory && depth < SEARCH_DEPTH) enqueue(entry, depth + 1)
                        continue
                    }
                    budget -= size
                    matches += hit
                }
                visited++
                last = entry.path
                if (entry.directory) {
                    if (depth < SEARCH_DEPTH) enqueue(entry, depth + 1) else depthLimited = true
                }
            }
            checkSearchGrant()
            return buildJsonObject {
                put("entries", JsonArray(matches)); put("truncated", stopped || skipped > 0 || depthLimited); put("skipped", skipped)
                if (stopped && last != null) put("nextAfterPath", display(last)) else put("nextAfterPath", JsonNull)
            }
        }
    }

    private class Failure(val status: MaterialFileStatus) : Exception()

    private fun <T> MaterialResult<T>.value(): T = when (this) {
        is MaterialResult.Success -> value
        MaterialResult.Denied -> throw Failure(MaterialFileStatus.DENIED)
        MaterialResult.NoDirectory, MaterialResult.Unavailable -> throw Failure(MaterialFileStatus.UNAVAILABLE)
        MaterialResult.Conflict -> throw Failure(MaterialFileStatus.CONFLICT)
        MaterialResult.TooLarge -> throw Failure(MaterialFileStatus.TOO_LARGE)
        MaterialResult.Failed -> throw Failure(MaterialFileStatus.FAILED)
        MaterialResult.Uncertain -> throw Failure(MaterialFileStatus.UNCERTAIN)
    }

    private fun entryJson(entry: MaterialEntry): JsonElement = buildJsonObject {
        put("path", display(entry.path)); put("name", entry.name); put("directory", entry.directory); put("mimeType", entry.mimeType)
        entry.size?.let { put("size", it) }
    }

    private fun display(path: List<String>): String = path.joinToString("/")

    private fun isText(entry: MaterialEntry): Boolean = entry.mimeType.lowercase().let {
        it.startsWith("text/") || it in setOf("application/json", "application/xml", "application/x-ndjson")
    }

    private fun isPdf(entry: MaterialEntry) = entry.mimeType.equals("application/pdf", true) || entry.name.endsWith(".pdf", true)
    private fun isDocx(entry: MaterialEntry) = entry.mimeType.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", true) || entry.name.endsWith(".docx", true)

    private fun imageToken(entry: MaterialEntry, page: Int): String {
        val input = (listOf(entry.ref.rootKey) + entry.ref.documentIds + listOf(entry.ref.fingerprint.orEmpty(), page.toString())).joinToString("\u0000")
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return "$hash-$page"
    }

    private suspend fun readBytesBounded(input: InputStream, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size().toLong() + count > limit) throw Failure(MaterialFileStatus.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private suspend fun readUtf8(input: InputStream, limit: Long): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size().toLong() + count > limit) throw Failure(MaterialFileStatus.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(output.toByteArray())).toString()
        } catch (_: Exception) { throw Failure(MaterialFileStatus.CONFLICT) }
    }

    private companion object {
        const val TEXT_LIMIT = 64L * 1024
        const val SEARCH_TEXT_LIMIT = 32L * 1024
        const val SEARCH_VISITS = 1_000
        const val SEARCH_MATCHES = 100
        const val SEARCH_READS = 20
        const val SEARCH_DEPTH = 8
        const val RESULT_BYTES = 7_000
        const val IMAGE_LIMIT = 12L * 1024 * 1024
        const val DOCUMENT_LIMIT = 32L * 1024 * 1024
    }
}
