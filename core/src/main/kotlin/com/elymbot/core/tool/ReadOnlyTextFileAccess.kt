package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.FileVisitResult.SKIP_SUBTREE
import java.nio.file.FileVisitResult.TERMINATE
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/** Shared bounded file access used by the three read-only host tools. */
internal class ReadOnlyTextFileAccess(
    private val resolver: ReadOnlyTextFileRootResolver,
) {
    private var nanoTime: () -> Long = System::nanoTime

    internal constructor(resolver: ReadOnlyTextFileRootResolver, nanoTime: () -> Long) : this(resolver) {
        this.nanoTime = nanoTime
    }

    suspend fun readFile(call: ModelToolCall, context: ToolExecutionContext): ToolExecutionResult {
        val args = parseArguments(call, setOf("root", "path", "startLine", "offset", "limit"))
            ?: return rejected(call.callId, "INVALID_ARGUMENTS", "ReadFile arguments are invalid.")
        val rootName = args.string("root")
        val relativePath = args.string("path")
        val startLine = args.long("startLine") ?: 1L
        val requestedOffset = args.long("offset")
        val startLineWasProvided = "startLine" in args
        val offsetWasProvided = "offset" in args
        val limit = args.long("limit") ?: DEFAULT_READ_LINE_LIMIT.toLong()
        if (rootName == null || relativePath == null || rootName !in ROOT_NAMES || startLine !in 1..MAX_LINE_NUMBER ||
            (requestedOffset != null && requestedOffset !in 0..MAX_FILE_BYTES) || limit !in 1..MAX_READ_LINE_LIMIT.toLong()
        ) {
            return rejected(call.callId, "INVALID_ARGUMENTS", "ReadFile arguments are invalid.")
        }
        if (offsetWasProvided && requestedOffset == null) {
            return rejected(call.callId, "INVALID_ARGUMENTS", "ReadFile cursor arguments are invalid.")
        }
        if (requestedOffset != null && requestedOffset > 0 && !startLineWasProvided) {
            return rejected(call.callId, "INVALID_CURSOR", "A byte offset requires its matching line number.")
        }
        val validRootName = rootName
        val validRelativePath = relativePath
        if (!isSafeRelativePath(validRelativePath)) {
            return rejected(call.callId, "INVALID_PATH", "The requested path is not available.")
        }
        val authorizedRoots = resolveRoots(context)
            ?: return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        if (validRootName == WORKSPACE_ROOT &&
            (context.scope != ToolScope.MAIN_SESSION || authorizedRoots.mainWorkspaceRoot == null)
        ) {
            return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        }
        return withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            jobContext.ensureActive()
            val isToolResultContent = validRootName == SESSION_ROOT && isToolResultLogicalPath(validRelativePath)
            val configuredRoot = if (validRootName == WORKSPACE_ROOT) {
                authorizedRoots.mainWorkspaceRoot
            } else if (isToolResultContent) {
                authorizedRoots.toolResultTextRoot?.directory
            } else {
                authorizedRoots.sessionTextRoot
            }
            val root = configuredRoot?.let(::canonicalRoot)
                ?: return@withContext if (validRootName == SESSION_ROOT &&
                    (isToolResultContent || authorizedRoots.sessionTextRoot == null)
                ) {
                    rejected(call.callId, "FILE_UNAVAILABLE", "The requested text file is not available.")
                } else {
                    rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
                }
            val target = if (isToolResultContent) {
                resolveSafeToolResultFile(root, validRelativePath)
            } else {
                resolveSafeFile(root, validRelativePath)
            } ?: return@withContext rejected(call.callId, "FILE_UNAVAILABLE", "The requested text file is not available.")
            try {
                val offset = when {
                    requestedOffset != null -> requestedOffset
                    startLine == 1L -> 0L
                    else -> findLineOffset(root, target, startLine, jobContext, isToolResultContent)
                        ?: return@withContext rejected(call.callId, "LINE_UNAVAILABLE", "The requested line is outside the safe read range.")
                }
                if ((offset == 0L && startLine != 1L && requestedOffset != null) ||
                    (offset > 0L && startLine == 1L)
                ) {
                    return@withContext rejected(call.callId, "INVALID_CURSOR", "ReadFile cursor arguments are inconsistent.")
                }
                readPage(
                    call.callId,
                    root,
                    validRootName,
                    validRelativePath,
                    target,
                    startLine,
                    offset,
                    limit.toInt(),
                    jobContext,
                    isToolResultContent,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TextFileFailure) {
                rejected(call.callId, "TEXT_LIMIT_EXCEEDED", "The requested text page exceeds a safe read limit.")
            } catch (_: Exception) {
                rejected(call.callId, "FILE_UNAVAILABLE", "The requested text file is not available.")
            }
        }
    }

    suspend fun glob(call: ModelToolCall, context: ToolExecutionContext): ToolExecutionResult {
        val args = parseArguments(call, setOf("root", "pattern", "offset", "limit"))
            ?: return rejected(call.callId, "INVALID_ARGUMENTS", "Glob arguments are invalid.")
        val rootName = args.string("root")
        val pattern = args.string("pattern")
        val offset = args.long("offset") ?: 0L
        val limit = args.long("limit") ?: DEFAULT_MATCH_LIMIT.toLong()
        if (rootName == null || pattern == null || rootName !in ROOT_NAMES || offset !in 0..MAX_PAGE_OFFSET ||
            limit !in 1..MAX_MATCH_LIMIT.toLong()
        ) {
            return rejected(call.callId, "INVALID_ARGUMENTS", "Glob arguments are invalid.")
        }
        val validRootName = rootName
        val matcher = compileGlob(pattern)
            ?: return rejected(call.callId, "INVALID_GLOB", "The glob pattern is invalid or unsupported.")
        val authorizedRoots = resolveRoots(context)
            ?: return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        if (validRootName == WORKSPACE_ROOT &&
            (context.scope != ToolScope.MAIN_SESSION || authorizedRoots.mainWorkspaceRoot == null)
        ) {
            return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        }
        return withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            jobContext.ensureActive()
            try {
                val listing = listTextFiles(validRootName, authorizedRoots, jobContext)
                val matches = listing.files.asSequence()
                    .filter { matcher.matches(it.logicalPath) }
                    .map { it.logicalPath }
                    .sorted()
                    .toList()
                if (offset > matches.size || (offset > 0 && offset.toInt() == matches.size)) {
                    return@withContext rejected(
                        call.callId,
                        if (listing.truncated) "SCAN_INCOMPLETE" else "CURSOR_OUT_OF_RANGE",
                        if (listing.truncated) "The bounded path scan could not confirm this page." else "The requested path page is unavailable.",
                    )
                }
                val start = offset.toInt()
                val requestedEnd = (start + limit.toInt()).coerceAtMost(matches.size)
                val page = matches.subList(start, requestedEnd).toMutableList()
                var nextOffset: Long? = if (requestedEnd < matches.size) requestedEnd.toLong() else null
                var hasMore: Boolean? = when {
                    nextOffset != null -> true
                    listing.truncated && page.isNotEmpty() -> null
                    else -> false
                }
                while (page.isNotEmpty() && jsonBytes(encodeGlob(validRootName, page, nextOffset, hasMore, listing.truncated)) > MAX_RESPONSE_BYTES) {
                    page.removeAt(page.lastIndex)
                    nextOffset = if (page.isNotEmpty()) offset + page.size else null
                    hasMore = true
                }
                if (page.isEmpty() && requestedEnd > start) {
                    return@withContext rejected(call.callId, "RESPONSE_LIMIT_EXCEEDED", "The matching path page is too large.")
                }
                if (page.isEmpty() && listing.truncated) {
                    return@withContext rejected(call.callId, "SCAN_INCOMPLETE", "The bounded path scan found no complete page.")
                }
                success(call.callId, encodeGlob(validRootName, page, nextOffset, hasMore, listing.truncated))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
            }
        }
    }

    suspend fun grep(call: ModelToolCall, context: ToolExecutionContext): ToolExecutionResult {
        val args = parseArguments(call, setOf("root", "pattern", "pathGlob", "offset", "limit"))
            ?: return rejected(call.callId, "INVALID_ARGUMENTS", "Grep arguments are invalid.")
        val rootName = args.string("root")
        val pattern = args.string("pattern")
        val pathGlob = args.string("pathGlob") ?: DEFAULT_GREP_GLOB
        val offset = args.long("offset") ?: 0L
        val limit = args.long("limit") ?: DEFAULT_MATCH_LIMIT.toLong()
        if (rootName == null || pattern == null || rootName !in ROOT_NAMES || pattern.isEmpty() ||
            pattern.toByteArray(StandardCharsets.UTF_8).size > MAX_REGEX_BYTES ||
            offset !in 0..MAX_PAGE_OFFSET || limit !in 1..MAX_MATCH_LIMIT.toLong()
        ) {
            return rejected(call.callId, "INVALID_ARGUMENTS", "Grep arguments are invalid.")
        }
        val validRootName = rootName
        val matcher = try {
            Pattern.compile(pattern)
        } catch (_: PatternSyntaxException) {
            return rejected(call.callId, "INVALID_PATTERN", "The regular expression is invalid or unsupported.")
        }
        val pathMatcher = compileGlob(pathGlob)
            ?: return rejected(call.callId, "INVALID_GLOB", "The path glob is invalid or unsupported.")
        val authorizedRoots = resolveRoots(context)
            ?: return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        if (validRootName == WORKSPACE_ROOT &&
            (context.scope != ToolScope.MAIN_SESSION || authorizedRoots.mainWorkspaceRoot == null)
        ) {
            return rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
        }
        return withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            jobContext.ensureActive()
            try {
                search(call.callId, validRootName, authorizedRoots, matcher, pathMatcher, offset.toInt(), limit.toInt(), jobContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                rejected(call.callId, "ROOT_UNAVAILABLE", "The requested read-only root is not available.")
            }
        }
    }

    private suspend fun resolveRoots(context: ToolExecutionContext): AuthorizedReadOnlyTextRoots? {
        val roots = try {
            resolver.resolve(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (roots.sessionId != context.sessionId || roots.sessionId.isBlank()) return null
        return roots
    }

    private fun canonicalRoot(configured: Path): Path? {
        return try {
            val absolute = configured.toAbsolutePath().normalize()
            if (Files.isSymbolicLink(absolute)) return null
            val attributes = Files.readAttributes(absolute, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attributes.isDirectory || attributes.isSymbolicLink) return null
            absolute.toRealPath()
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveSafeFile(root: Path, relativePath: String): Path? {
        val components = relativePath.split('/')
        var current = root
        for ((index, component) in components.withIndex()) {
            if (isDeniedComponent(component)) return null
            current = current.resolve(component)
            val attributes = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                return null
            }
            if (attributes.isSymbolicLink) return null
            if (index < components.lastIndex && !attributes.isDirectory) return null
            if (index == components.lastIndex && !attributes.isRegularFile) return null
        }
        val normalized = current.normalize()
        if (!normalized.startsWith(root) || !isAllowedTextName(components.last())) return null
        val resolvedWithoutFollowingFinal = try {
            normalized.toRealPath(LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        return resolvedWithoutFollowingFinal.takeIf { it.startsWith(root) }
    }

    private fun resolveSafeToolResultFile(root: Path, logicalPath: String): Path? {
        val components = logicalPath.split('/')
        if (components.size != 2 || components[0] != TOOL_RESULTS_LOGICAL_DIRECTORY ||
            !components[1].endsWith(TOOL_RESULT_LOGICAL_SUFFIX)
        ) return null
        val ref = components[1].removeSuffix(TOOL_RESULT_LOGICAL_SUFFIX)
        if (!ToolResultReferences.isValid(ref)) return null

        val entryDirectory = root.resolve(ref)
        val directoryAttributes = try {
            Files.readAttributes(entryDirectory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        if (!directoryAttributes.isDirectory || directoryAttributes.isSymbolicLink) return null
        val entryNames = try {
            Files.newDirectoryStream(entryDirectory).use { entries -> entries.map { it.fileName.toString() }.toSet() }
        } catch (_: Exception) {
            return null
        }
        if (entryNames != setOf(TOOL_RESULT_CONTENT_FILE, TOOL_RESULT_METADATA_FILE)) return null

        val metadataAttributes = try {
            Files.readAttributes(
                entryDirectory.resolve(TOOL_RESULT_METADATA_FILE),
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: Exception) {
            return null
        }
        if (!metadataAttributes.isRegularFile || metadataAttributes.isSymbolicLink) return null
        val content = entryDirectory.resolve(TOOL_RESULT_CONTENT_FILE)
        val attributes = try {
            Files.readAttributes(content, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        if (!attributes.isRegularFile || attributes.isSymbolicLink) return null
        val resolved = try {
            content.toRealPath(LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        return resolved.takeIf { it.startsWith(root) }
    }

    private fun isToolResultLogicalPath(path: String): Boolean =
        path == TOOL_RESULTS_LOGICAL_DIRECTORY || path.startsWith("$TOOL_RESULTS_LOGICAL_DIRECTORY/")

    private fun isToolResultContentRelativePath(relative: Path): Boolean =
        relative.nameCount == 2 &&
            ToolResultReferences.isValid(relative.getName(0).toString()) &&
            relative.getName(1).toString() == TOOL_RESULT_CONTENT_FILE

    private fun findLineOffset(
        root: Path,
        path: Path,
        targetLine: Long,
        jobContext: kotlin.coroutines.CoroutineContext,
        isToolResultContent: Boolean,
    ): Long? {
        val channel = openChannelUnderRoot(root, path, isToolResultContent) ?: return null
        channel.use { file ->
            val fileSize = file.size()
            if (fileSize > MAX_FILE_BYTES) throw TextFileFailure()
            val input = BufferedInputStream(Channels.newInputStream(file), IO_BUFFER_BYTES)
            var offset = 0L
            var lineNumber = 1L
            while (lineNumber < targetLine) {
                jobContext.ensureActive()
                if (offset >= MAX_READ_SEEK_BYTES) throw TextFileFailure()
                val remaining = fileSize - offset
                val line = readLine(input, jobContext, expectedBytesInFile = remaining)
                    ?: return null
                if (!line.terminated) return null
                offset += line.bytesRead
                if (offset > MAX_READ_SEEK_BYTES) throw TextFileFailure()
                lineNumber += 1
            }
            return offset.takeIf { it < fileSize }
        }
    }

    private fun readPage(
        callId: String,
        root: Path,
        rootName: String,
        logicalPath: String,
        path: Path,
        startLine: Long,
        offset: Long,
        requestedLimit: Int,
        jobContext: kotlin.coroutines.CoroutineContext,
        isToolResultContent: Boolean,
    ): ToolExecutionResult {
        val channel = openChannelUnderRoot(root, path, isToolResultContent)
            ?: return rejected(callId, "FILE_UNAVAILABLE", "The requested text file is not available.")
        channel.use { file ->
            val fileSize = file.size()
            if (fileSize > MAX_FILE_BYTES || offset > fileSize) throw TextFileFailure()
            if ((offset == 0L && startLine != 1L) || (offset > 0L && startLine == 1L)) throw TextFileFailure()
            if (offset > 0L) {
                val previous = ByteBuffer.allocate(1)
                file.position(offset - 1)
                if (file.read(previous) != 1) throw TextFileFailure()
                if (previous.array()[0] != '\n'.code.toByte()) {
                    if (offset == fileSize) {
                        return rejected(callId, "LINE_UNAVAILABLE", "The requested line is outside the file.")
                    }
                    throw TextFileFailure()
                }
            }
            file.position(offset)
            val input = BufferedInputStream(java.nio.channels.Channels.newInputStream(file), IO_BUFFER_BYTES)
            val pageLines = mutableListOf<ReadLine>()
            var nextLine = startLine
            var nextOffset = offset
            var eof = false
            for (index in 0 until requestedLimit) {
                jobContext.ensureActive()
                val line = readLine(input, jobContext, expectedBytesInFile = fileSize - nextOffset)
                if (line == null) {
                    eof = true
                    break
                }
                val decoded = decodeUtf8(line.bytes) ?: throw TextFileFailure()
                if ('\u0000' in decoded) throw TextFileFailure()
                pageLines += ReadLine(nextLine, nextOffset, nextOffset + line.bytesRead, decoded)
                nextLine += 1
                nextOffset += line.bytesRead
                if (!line.terminated) eof = true
                if (eof || index == requestedLimit - 1) break
            }
            if (!eof) {
                input.mark(1)
                eof = input.read() < 0
                input.reset()
            }
            while (pageLines.isNotEmpty() && jsonBytes(encodeReadFile(rootName, logicalPath, pageLines, nextLine, nextOffset, eof)) > MAX_RESPONSE_BYTES) {
                val removed = pageLines.removeAt(pageLines.lastIndex)
                nextLine = removed.lineNumber
                nextOffset = removed.startOffset
                eof = false
            }
            if (pageLines.isEmpty() && requestedLimit > 0 && nextOffset < fileSize) throw TextFileFailure()
            return success(callId, encodeReadFile(rootName, logicalPath, pageLines, nextLine, nextOffset, eof))
        }
    }

    private fun search(
        callId: String,
        rootName: String,
        roots: AuthorizedReadOnlyTextRoots,
        regex: Pattern,
        pathGlob: Pattern,
        offset: Int,
        requestedLimit: Int,
        jobContext: kotlin.coroutines.CoroutineContext,
    ): ToolExecutionResult {
        val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_GREP_MILLIS)
        val listing = listTextFiles(rootName, roots, jobContext)
        val page = mutableListOf<GrepMatch>()
        val pageLimit = minOf(requestedLimit, (MAX_PAGE_OFFSET - offset).toInt())
        var matchesSkipped = 0
        var scannedFiles = 0
        var scannedBytes = 0L
        var scannedLines = 0
        var truncated = listing.truncated || nanoTime() >= deadline
        var hasMore: Boolean? = null
        for (entry in listing.files.sortedBy { it.logicalPath }) {
            jobContext.ensureActive()
            if (nanoTime() >= deadline) {
                truncated = true
                break
            }
            if (!pathGlob.matcher(entry.logicalPath).matches()) continue
            if (scannedFiles >= MAX_GREP_FILES) {
                truncated = true
                break
            }
            val channel = openChannelUnderRoot(entry.root, entry.path, entry.isToolResultContent)
            if (channel == null) {
                truncated = true
                continue
            }
            var stopSearch = false
            var skipCurrentFile = false
            channel.use { file ->
                val size = file.size()
                if (size > MAX_FILE_BYTES) {
                    truncated = true
                    skipCurrentFile = true
                } else {
                    scannedFiles += 1
                    val input = BufferedInputStream(Channels.newInputStream(file), IO_BUFFER_BYTES)
                    var lineNumber = 0L
                    var fileBytesRead = 0L
                    while (true) {
                        jobContext.ensureActive()
                        val remainingFileBytes = size - fileBytesRead
                        if (remainingFileBytes <= 0L) break
                        if (nanoTime() >= deadline || scannedLines >= MAX_GREP_LINES) {
                            truncated = true
                            stopSearch = true
                            break
                        }
                        val remainingBudget = MAX_GREP_BYTES - scannedBytes
                        if (remainingBudget <= 0L) {
                            truncated = true
                            stopSearch = true
                            break
                        }
                        val maximumLineBytes = minOf(MAX_LINE_RAW_BYTES.toLong(), remainingBudget, remainingFileBytes).toInt()
                        val budgetLimitsLine = remainingBudget < MAX_LINE_RAW_BYTES && remainingBudget < remainingFileBytes
                        val line = try {
                            readLine(input, jobContext, maximumLineBytes, remainingFileBytes)
                        } catch (limit: LineReadLimitReached) {
                            scannedBytes += limit.bytesRead
                            fileBytesRead += limit.bytesRead
                            truncated = true
                            if (budgetLimitsLine) stopSearch = true else skipCurrentFile = true
                            null
                        } catch (_: TextFileFailure) {
                            truncated = true
                            skipCurrentFile = true
                            null
                        } ?: break
                        lineNumber += 1
                        scannedLines += 1
                        scannedBytes += line.bytesRead
                        fileBytesRead += line.bytesRead
                        val text = decodeUtf8(line.bytes)
                        if (text == null || '\u0000' in text) {
                            truncated = true
                            skipCurrentFile = true
                            break
                        }
                        if (regex.matcher(text).find()) {
                            if (matchesSkipped < offset) {
                                matchesSkipped += 1
                            } else if (page.size < pageLimit) {
                                page += GrepMatch(entry.logicalPath, lineNumber, truncateCodePoints(text, MAX_SNIPPET_CODE_POINTS))
                            } else {
                                hasMore = true
                                stopSearch = true
                                break
                            }
                        }
                        if (fileBytesRead < size && nanoTime() >= deadline) {
                            truncated = true
                            stopSearch = true
                            break
                        }
                        if (!line.terminated) break
                    }
                }
            }
            if (stopSearch) {
                break
            }
            if (skipCurrentFile) continue
        }
        if (hasMore == null && !truncated) hasMore = false
        var nextOffset: Long? = if (hasMore == true) offset.toLong() + page.size else null
        while (page.isNotEmpty() && jsonBytes(encodeGrep(rootName, page, nextOffset, hasMore, truncated)) > MAX_RESPONSE_BYTES) {
            page.removeAt(page.lastIndex)
            nextOffset = if (page.isNotEmpty()) offset.toLong() + page.size else null
            hasMore = true
        }
        if (hasMore == true && offset >= MAX_PAGE_OFFSET) {
            return rejected(callId, "CURSOR_LIMIT_REACHED", "The search result cursor limit has been reached.")
        }
        if (page.isEmpty() && offset > 0 && hasMore != true) {
            return rejected(
                callId,
                if (truncated) "SCAN_INCOMPLETE" else "CURSOR_OUT_OF_RANGE",
                if (truncated) "The bounded search ended before this page could be confirmed." else "The requested search page is unavailable.",
            )
        }
        if (page.isEmpty() && offset == 0 && truncated) {
            return rejected(callId, "SCAN_INCOMPLETE", "The bounded search found no complete result page.")
        }
        if (page.isEmpty() && matchesSkipped == offset && hasMore == true) {
            return rejected(callId, "RESPONSE_LIMIT_EXCEEDED", "The matching search item exceeds the response limit.")
        }
        return success(callId, encodeGrep(rootName, page, nextOffset, hasMore, truncated))
    }

    private fun listTextFiles(
        rootName: String,
        roots: AuthorizedReadOnlyTextRoots,
        jobContext: kotlin.coroutines.CoroutineContext,
    ): TextFileListing {
        val files = mutableListOf<SafeTextFile>()
        var truncated = false
        fun appendRoot(configuredRoot: Path?, logicalPrefix: String = "", toolResults: Boolean = false) {
            if (configuredRoot == null) return
            val root = canonicalRoot(configuredRoot)
            if (root == null) {
                truncated = true
                return
            }
            val listing = if (toolResults) {
                listToolResultTextFiles(root, jobContext)
            } else {
                listRegularTextFiles(root, logicalPrefix, jobContext)
            }
            files += listing.files
            truncated = truncated || listing.truncated
        }

        if (rootName == WORKSPACE_ROOT) {
            appendRoot(roots.mainWorkspaceRoot)
        } else {
            appendRoot(roots.sessionTextRoot)
            appendRoot(
                roots.toolResultTextRoot?.directory,
                toolResults = true,
            )
        }
        val ordered = files.sortedBy { it.logicalPath }
        if (ordered.size > MAX_DIRECTORY_ENTRIES) truncated = true
        return TextFileListing(ordered.take(MAX_DIRECTORY_ENTRIES), truncated)
    }

    private fun listRegularTextFiles(
        root: Path,
        logicalPrefix: String,
        jobContext: kotlin.coroutines.CoroutineContext,
    ): TextFileListing {
        val files = mutableListOf<SafeTextFile>()
        var visited = 0
        var truncated = false
        Files.walkFileTree(root, emptySet<java.nio.file.FileVisitOption>(), MAX_DEPTH, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                jobContext.ensureActive()
                val relative = root.relativize(dir)
                if (attrs.isSymbolicLink || (dir != root &&
                        (isDeniedRelative(relative) || relative.getName(0).toString() == TOOL_RESULTS_LOGICAL_DIRECTORY))
                ) return SKIP_SUBTREE
                visited += 1
                if (visited > MAX_DIRECTORY_ENTRIES) {
                    truncated = true
                    return TERMINATE
                }
                return CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                jobContext.ensureActive()
                visited += 1
                if (visited > MAX_DIRECTORY_ENTRIES) {
                    truncated = true
                    return TERMINATE
                }
                if (attrs.isDirectory) {
                    truncated = true
                    return CONTINUE
                }
                if (attrs.isRegularFile && !attrs.isSymbolicLink) {
                    val relative = root.relativize(file)
                    val isReservedToolResultsPath = relative.nameCount > 0 &&
                        relative.getName(0).toString() == TOOL_RESULTS_LOGICAL_DIRECTORY
                    val localPath = logicalPath(relative)
                    val logical = if (logicalPrefix.isEmpty()) localPath else "$logicalPrefix/$localPath"
                    if (!isReservedToolResultsPath && !isDeniedRelative(relative) &&
                        isAllowedTextName(relative.fileName.toString())
                    ) {
                        files += SafeTextFile(root, logical, file, isToolResultContent = false)
                    }
                }
                return CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                truncated = true
                return CONTINUE
            }
        })
        return TextFileListing(files.sortedBy { it.logicalPath }.take(MAX_DIRECTORY_ENTRIES), truncated)
    }

    private fun listToolResultTextFiles(
        root: Path,
        jobContext: kotlin.coroutines.CoroutineContext,
    ): TextFileListing {
        val files = mutableListOf<SafeTextFile>()
        var visited = 0
        var truncated = false
        try {
            Files.newDirectoryStream(root).use { entries ->
                for (entry in entries) {
                    jobContext.ensureActive()
                    visited += 1
                    if (visited > MAX_DIRECTORY_ENTRIES) {
                        truncated = true
                        break
                    }
                    val ref = entry.fileName.toString()
                    if (!ToolResultReferences.isValid(ref) || Files.isSymbolicLink(entry)) continue
                    val attributes = try {
                        Files.readAttributes(entry, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    } catch (_: Exception) {
                        truncated = true
                        continue
                    }
                    if (!attributes.isDirectory || attributes.isSymbolicLink) continue
                    val names = try {
                        Files.newDirectoryStream(entry).use { childEntries ->
                            childEntries.map { it.fileName.toString() }.toSet()
                        }
                    } catch (_: Exception) {
                        truncated = true
                        continue
                    }
                    if (names != setOf(TOOL_RESULT_CONTENT_FILE, TOOL_RESULT_METADATA_FILE)) continue
                    val metadataAttributes = try {
                        Files.readAttributes(
                            entry.resolve(TOOL_RESULT_METADATA_FILE),
                            BasicFileAttributes::class.java,
                            LinkOption.NOFOLLOW_LINKS,
                        )
                    } catch (_: Exception) {
                        truncated = true
                        continue
                    }
                    if (!metadataAttributes.isRegularFile || metadataAttributes.isSymbolicLink) continue
                    val content = entry.resolve(TOOL_RESULT_CONTENT_FILE)
                    val contentAttributes = try {
                        Files.readAttributes(content, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    } catch (_: Exception) {
                        truncated = true
                        continue
                    }
                    if (!contentAttributes.isRegularFile || contentAttributes.isSymbolicLink) continue
                    val safeContent = try {
                        content.toRealPath(LinkOption.NOFOLLOW_LINKS)
                    } catch (_: Exception) {
                        truncated = true
                        continue
                    }
                    if (!safeContent.startsWith(root)) continue
                    files += SafeTextFile(
                        root = root,
                        logicalPath = "$TOOL_RESULTS_LOGICAL_DIRECTORY/$ref$TOOL_RESULT_LOGICAL_SUFFIX",
                        path = safeContent,
                        isToolResultContent = true,
                    )
                }
            }
        } catch (_: Exception) {
            truncated = true
        }
        return TextFileListing(files.sortedBy { it.logicalPath }, truncated)
    }

    private fun compileGlob(value: String): Pattern? {
        if (value.isEmpty() || value.toByteArray(StandardCharsets.UTF_8).size > MAX_GLOB_BYTES ||
            value.startsWith('/') || '\\' in value || ':' in value || value.any(Char::isISOControl)
        ) return null
        val segments = value.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val expression = StringBuilder("^")
        var index = 0
        while (index < value.length) {
            val character = value[index]
            when {
                character == '*' && index + 1 < value.length && value[index + 1] == '*' -> {
                    index += 2
                    if (index < value.length && value[index] == '/') {
                        expression.append("(?:.*/)?")
                        index += 1
                    } else {
                        expression.append(".*")
                    }
                    continue
                }
                character == '*' -> expression.append("[^/]*")
                character == '?' -> expression.append("[^/]")
                character in GLOB_REGEX_META -> expression.append('\\').append(character)
                else -> expression.append(character)
            }
            index += 1
        }
        expression.append('$')
        return try {
            Pattern.compile(expression.toString())
        } catch (_: PatternSyntaxException) {
            null
        }
    }

    private fun isSafeRelativePath(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_RELATIVE_PATH_CHARS || value.startsWith('/') ||
            '\\' in value || ':' in value || value.any(Char::isISOControl)
        ) return false
        val parts = value.split('/')
        return parts.all { it.isNotEmpty() && it != "." && it != ".." && !isDeniedComponent(it) }
    }

    private fun isDeniedRelative(path: Path): Boolean = path.any { isDeniedComponent(it.toString()) }

    private fun isDeniedComponent(value: String): Boolean {
        val name = value.lowercase()
        if (name.startsWith('.')) return true
        if (name in INTERNAL_DIRECTORY_NAMES) return true
        if (CREDENTIAL_MARKERS.any(name::contains)) return true
        if (name in CREDENTIAL_FILE_NAMES) return true
        return CREDENTIAL_EXTENSIONS.any(name::endsWith)
    }

    private fun isAllowedTextName(value: String): Boolean {
        if (isDeniedComponent(value)) return false
        val extension = value.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return extension.isEmpty() || extension in SAFE_TEXT_EXTENSIONS
    }

    /**
     * Revalidates every component just before opening. SecureDirectoryStream anchors nested opens
     * where the filesystem provider supports it; the path-based fallback is best-effort and relies
     * on the host supplying a private trusted root that cannot be concurrently replaced.
     */
    private fun openChannelUnderRoot(
        root: Path,
        path: Path,
        isToolResultContent: Boolean = false,
    ): SeekableByteChannel? {
        val canonicalRoot = canonicalRoot(root) ?: return null
        if (canonicalRoot != root || !path.startsWith(root)) return null
        val relative = root.relativize(path)
        if (relative.nameCount == 0 || !revalidatePath(root, relative, isToolResultContent)) return null

        val rootStream = try {
            Files.newDirectoryStream(root)
        } catch (_: Exception) {
            return null
        }
        if (rootStream !is SecureDirectoryStream<*>) {
            try {
                rootStream.close()
            } catch (_: Exception) {
                return null
            }
            if (!revalidatePath(root, relative, isToolResultContent)) return null
            return try {
                Files.newByteChannel(path, setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))
            } catch (_: Exception) {
                null
            }
        }

        @Suppress("UNCHECKED_CAST")
        val secureRoot = rootStream as SecureDirectoryStream<Path>
        val nested = mutableListOf<SecureDirectoryStream<Path>>()
        try {
            var current = secureRoot
            for (index in 0 until relative.nameCount - 1) {
                val component = root.fileSystem.getPath(relative.getName(index).toString())
                val child = current.newDirectoryStream(component, LinkOption.NOFOLLOW_LINKS)
                nested += child
                current = child
            }
            val leaf = root.fileSystem.getPath(relative.getName(relative.nameCount - 1).toString())
            val attributes = current.getFileAttributeView(
                leaf,
                BasicFileAttributeView::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )?.readAttributes() ?: return null
            if (!attributes.isRegularFile || attributes.isSymbolicLink) return null
            return current.newByteChannel(
                leaf,
                setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS),
            )
        } catch (_: Exception) {
            return null
        } finally {
            nested.asReversed().forEach { runCatching { it.close() } }
            runCatching { rootStream.close() }
        }
    }

    private fun revalidatePath(root: Path, relative: Path, isToolResultContent: Boolean): Boolean {
        if (isToolResultContent && !isToolResultContentRelativePath(relative)) return false
        var current = root
        for (index in 0 until relative.nameCount) {
            val component = relative.getName(index).toString()
            if (isDeniedComponent(component) || component == "." || component == "..") return false
            current = current.resolve(component)
            val attributes = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                return false
            }
            if (attributes.isSymbolicLink) return false
            if (index < relative.nameCount - 1 && !attributes.isDirectory) return false
            if (index == relative.nameCount - 1 &&
                (!attributes.isRegularFile ||
                    if (isToolResultContent) component != TOOL_RESULT_CONTENT_FILE else !isAllowedTextName(component))
            ) return false
            val realPath = try {
                current.toRealPath(LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                return false
            }
            if (!realPath.startsWith(root)) return false
        }
        return true
    }

    private fun encodeReadFile(
        root: String,
        path: String,
        lines: List<ReadLine>,
        nextLine: Long,
        nextOffset: Long,
        eof: Boolean,
    ): String = buildJsonObject {
        put("ok", true)
        put("root", root)
        put("path", path)
        put("line_start", lines.firstOrNull()?.lineNumber ?: nextLine)
        put("next_line", nextLine)
        put("next_offset", nextOffset)
        put("eof", eof)
        put("lines", kotlinx.serialization.json.buildJsonArray {
            lines.forEach { line ->
                add(buildJsonObject {
                    put("number", line.lineNumber)
                    put("text", line.text)
                })
            }
        })
    }.toString()

    private fun encodeGlob(
        root: String,
        paths: List<String>,
        nextOffset: Long?,
        hasMore: Boolean?,
        truncated: Boolean,
    ): String = buildJsonObject {
        put("ok", true)
        put("root", root)
        put("paths", kotlinx.serialization.json.buildJsonArray { paths.forEach { add(JsonPrimitive(it)) } })
        nextOffset?.let { put("next_offset", it) }
        hasMore?.let { put("has_more", it) }
        put("incomplete", truncated)
    }.toString()

    private fun encodeGrep(
        root: String,
        matches: List<GrepMatch>,
        nextOffset: Long?,
        hasMore: Boolean?,
        truncated: Boolean,
    ): String = buildJsonObject {
        put("ok", true)
        put("root", root)
        put("matches", kotlinx.serialization.json.buildJsonArray {
            matches.forEach { match ->
                add(buildJsonObject {
                    put("path", match.path)
                    put("line", match.lineNumber)
                    put("text", match.text)
                })
            }
        })
        nextOffset?.let { put("next_offset", it) }
        hasMore?.let { put("has_more", it) }
        put("incomplete", truncated)
    }.toString()

    private fun parseArguments(call: ModelToolCall, allowed: Set<String>): JsonObject? {
        val value = runCatching { Json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull() ?: return null
        if (value.keys.any { it !in allowed }) return null
        return value
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun jsonBytes(value: String): Int = value.toByteArray(StandardCharsets.UTF_8).size

    private fun success(callId: String, content: String) = ToolExecutionResult(callId, ToolResultStatus.SUCCESS, content)

    private fun rejected(callId: String, code: String, message: String): ToolExecutionResult =
        ToolExecutionResult(callId, ToolResultStatus.REJECTED, buildJsonObject {
            put("ok", false)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        }.toString())

    private fun readLine(
        input: BufferedInputStream,
        jobContext: kotlin.coroutines.CoroutineContext,
        maxBytes: Int = MAX_LINE_RAW_BYTES,
        expectedBytesInFile: Long? = null,
    ): RawLine? {
        val bytes = ByteArrayOutputStream()
        var consumed = 0
        while (true) {
            if (consumed % CANCEL_CHECK_BYTES == 0) jobContext.ensureActive()
            if (expectedBytesInFile != null && consumed.toLong() >= expectedBytesInFile) {
                if (bytes.size() == 0) return null
                return finishLine(bytes.toByteArray(), consumed, terminated = false)
            }
            if (consumed >= maxBytes) throw LineReadLimitReached(consumed)
            val value = input.read()
            if (value < 0) {
                if (bytes.size() == 0) return null
                return finishLine(bytes.toByteArray(), consumed, terminated = false)
            }
            consumed += 1
            if (value == '\n'.code) return finishLine(bytes.toByteArray(), consumed, terminated = true)
            if (bytes.size() > MAX_LINE_BYTES) throw LineReadLimitReached(consumed)
            bytes.write(value)
        }
    }

    private fun finishLine(bytes: ByteArray, bytesRead: Int, terminated: Boolean): RawLine {
        val content = if (terminated && bytes.lastOrNull() == '\r'.code.toByte()) bytes.copyOf(bytes.size - 1) else bytes
        if (content.size > MAX_LINE_BYTES) throw LineReadLimitReached(bytesRead)
        return RawLine(content, bytesRead, terminated)
    }

    private fun truncateCodePoints(value: String, maximumCodePoints: Int): String {
        if (value.codePointCount(0, value.length) <= maximumCodePoints) return value
        return value.substring(0, value.offsetByCodePoints(0, maximumCodePoints))
    }

    private fun decodeUtf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: Exception) {
        null
    }

    private fun logicalPath(path: Path): String = path.joinToString("/") { it.toString() }

    private data class SafeTextFile(
        val root: Path,
        val logicalPath: String,
        val path: Path,
        val isToolResultContent: Boolean,
    )
    private data class TextFileListing(val files: List<SafeTextFile>, val truncated: Boolean)
    private data class RawLine(val bytes: ByteArray, val bytesRead: Int, val terminated: Boolean)
    private data class ReadLine(val lineNumber: Long, val startOffset: Long, val nextOffset: Long, val text: String)
    private data class GrepMatch(val path: String, val lineNumber: Long, val text: String)
    private open class TextFileFailure : RuntimeException()
    private class LineReadLimitReached(val bytesRead: Int) : TextFileFailure()

    companion object {
        const val SESSION_ROOT = "session"
        const val WORKSPACE_ROOT = "workspace"
        val ROOT_NAMES = setOf(SESSION_ROOT, WORKSPACE_ROOT)
        private const val TOOL_RESULTS_LOGICAL_DIRECTORY = "tool-results"
        private const val TOOL_RESULT_LOGICAL_SUFFIX = ".txt"
        private const val TOOL_RESULT_CONTENT_FILE = "content.bin"
        private const val TOOL_RESULT_METADATA_FILE = "metadata.json"
        private const val DEFAULT_READ_LINE_LIMIT = 40
        private const val MAX_READ_LINE_LIMIT = 120
        private const val MAX_LINE_NUMBER = 1_000_000L
        private const val MAX_FILE_BYTES = 64L * 1024L * 1024L
        private const val MAX_READ_SEEK_BYTES = 8L * 1024L * 1024L
        private const val MAX_RESPONSE_BYTES = ToolResultPolicy.DEFAULT_INLINE_THRESHOLD_BYTES
        private const val MAX_LINE_BYTES = 4 * 1024
        private const val MAX_LINE_RAW_BYTES = MAX_LINE_BYTES + 2
        private const val MAX_RELATIVE_PATH_CHARS = 1_024
        private const val DEFAULT_MATCH_LIMIT = 50
        private const val MAX_MATCH_LIMIT = 100
        private const val MAX_PAGE_OFFSET = 10_000L
        private const val MAX_GLOB_BYTES = 256
        private const val MAX_REGEX_BYTES = 512
        private const val MAX_DEPTH = 9
        private const val MAX_DIRECTORY_ENTRIES = 4_000
        private const val MAX_GREP_FILES = 500
        private const val MAX_GREP_LINES = 200_000
        private const val MAX_GREP_BYTES = 8L * 1024L * 1024L
        private const val MAX_GREP_MILLIS = 2_000L
        private const val MAX_SNIPPET_CODE_POINTS = 240
        private const val IO_BUFFER_BYTES = 8 * 1024
        private const val CANCEL_CHECK_BYTES = 1_024
        private const val DEFAULT_GREP_GLOB = "**/*"
        private val GLOB_REGEX_META = setOf('.', '^', '$', '|', '+', '(', ')', '[', ']', '{', '}')
        private val INTERNAL_DIRECTORY_NAMES = setOf(
            "build", ".git", ".gradle", ".idea", ".codex", "node_modules", "vendor", "cache",
            "diagnostics", "internal", "databases", "shared_prefs", "files-private",
        )
        private val CREDENTIAL_MARKERS = listOf("credential", "secret", "token", "password", "passwd", "private-key")
        private val CREDENTIAL_FILE_NAMES = setOf("id_rsa", "id_ed25519", "authorized_keys", "known_hosts")
        private val CREDENTIAL_EXTENSIONS = listOf(".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".sqlite", ".db")
        private val SAFE_TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "csv", "log", "xml", "yaml", "yml", "html", "htm",
            "kt", "kts", "java", "properties", "toml", "ini", "conf", "sh", "py", "ts", "tsx", "js",
            "css", "sql", "diff", "patch", "rst", "text",
        )
    }
}
