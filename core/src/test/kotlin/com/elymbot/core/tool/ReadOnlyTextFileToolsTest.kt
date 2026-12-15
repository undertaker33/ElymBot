package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.io.RandomAccessFile
import java.security.MessageDigest

class ReadOnlyTextFileToolsTest {
    private val tempRoots = mutableListOf<Path>()

    @After
    fun cleanup() {
        tempRoots.forEach { root ->
            if (Files.exists(root)) {
                Files.walk(root).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
                }
            }
        }
    }

    @Test
    fun readFilePagesByLineAndUtf8ByteOffsetWithoutExposingPhysicalRoot() = runTest {
        val root = newRoot()
        Files.writeString(root.resolve("notes.txt"), "first\n第二行\nthird\n")
        val source = ReadFileToolSource(resolver(root, null))

        val first = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"notes.txt","limit":2}"""), mainContext()) {}
        val firstJson = Json.parseToJsonElement(first.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, first.status)
        assertEquals(3, firstJson.getValue("next_line").jsonPrimitive.intOrNull)
        assertEquals("first", firstJson.getValue("lines").jsonArray[0].jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals("第二行", firstJson.getValue("lines").jsonArray[1].jsonObject.getValue("text").jsonPrimitive.content)
        assertFalse(first.content.contains(root.toString()))

        val nextLine = firstJson.getValue("next_line").jsonPrimitive.intOrNull
        val nextOffset = firstJson.getValue("next_offset").jsonPrimitive.content.toLong()
        val second = source.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"notes.txt","startLine":$nextLine,"offset":$nextOffset,"limit":2}"""),
            mainContext(),
        ) {}
        val secondJson = Json.parseToJsonElement(second.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, second.status)
        assertEquals("third", secondJson.getValue("lines").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content)
        assertTrue(secondJson.getValue("eof").jsonPrimitive.booleanOrNull == true)
    }

    @Test
    fun readFileCountsCrLfBytesPreciselyAndSupportsStandaloneStartLine() = runTest {
        val root = newRoot()
        val firstLine = "a".repeat(4 * 1024)
        Files.write(root.resolve("lines.txt"), ("$firstLine\r\nB\r\n").toByteArray(StandardCharsets.UTF_8))
        val source = ReadFileToolSource(resolver(root, null))

        val first = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"lines.txt","limit":1}"""), mainContext()) {}
        val firstJson = Json.parseToJsonElement(first.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, first.status)
        assertEquals(firstLine, firstJson.getValue("lines").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals(firstLine.toByteArray(StandardCharsets.UTF_8).size + 2, firstJson.getValue("next_offset").jsonPrimitive.content.toInt())

        val standaloneStart = source.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"lines.txt","startLine":2}"""),
            mainContext(),
        ) {}
        val secondJson = Json.parseToJsonElement(standaloneStart.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, standaloneStart.status)
        assertEquals(2, secondJson.getValue("line_start").jsonPrimitive.intOrNull)
        assertEquals("B", secondJson.getValue("lines").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content)

        val grep = GrepToolSource(resolver(root, null)).execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"^a+$","pathGlob":"lines.txt","limit":1}"""),
            mainContext(),
        ) {}
        val grepLine = Json.parseToJsonElement(grep.content).jsonObject.getValue("matches").jsonArray.single().jsonObject
        assertEquals(ToolResultStatus.SUCCESS, grep.status)
        assertEquals(1, grepLine.getValue("line").jsonPrimitive.intOrNull)
    }

    @Test
    fun readFileReportsLineUnavailablePastAnUnterminatedFinalLine() = runTest {
        val root = newRoot()
        Files.writeString(root.resolve("unterminated.txt"), "first\nsecond")

        val result = ReadFileToolSource(resolver(root, null)).execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"unterminated.txt","startLine":3}"""),
            mainContext(),
        ) {}

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals("LINE_UNAVAILABLE", errorCode(result.content))
    }

    @Test
    fun readFileRejectsAJsonEscapedSingleLineLargerThanInlineBudget() = runTest {
        val root = newRoot()
        Files.writeString(root.resolve("controls.txt"), "\u0001".repeat(2_000))
        val result = ReadFileToolSource(resolver(root, null)).execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"controls.txt"}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals("TEXT_LIMIT_EXCEEDED", errorCode(result.content))
        assertTrue(result.content.toByteArray(StandardCharsets.UTF_8).size < 8 * 1024)
    }

    @Test
    fun readFileRejectsTraversalAbsolutePathsAndSessionMismatches() = runTest {
        val root = newRoot()
        Files.writeString(root.resolve("safe.txt"), "safe")
        val source = ReadFileToolSource(resolver(root, null))
        val traversal = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"../safe.txt"}"""), mainContext()) {}
        val absolute = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"C:/private.txt"}"""), mainContext()) {}
        assertEquals(ToolResultStatus.REJECTED, traversal.status)
        assertEquals("INVALID_PATH", errorCode(traversal.content))
        assertEquals(ToolResultStatus.REJECTED, absolute.status)

        val mismatched = ReadFileToolSource(resolver(root, null, resolverSessionId = "another-session"))
        val crossSession = mismatched.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"safe.txt"}"""), mainContext()) {}
        assertEquals(ToolResultStatus.REJECTED, crossSession.status)
        assertEquals("ROOT_UNAVAILABLE", errorCode(crossSession.content))
    }

    @Test
    fun workspaceIsAvailableOnlyForHostAttestedMainScopeAndSensitiveNamesAreExcluded() = runTest {
        val session = newRoot()
        val workspace = newRoot()
        Files.writeString(workspace.resolve("readme.md"), "public")
        Files.writeString(workspace.resolve("api-token.txt"), "do-not-read")
        Files.createDirectories(workspace.resolve(".git"))
        Files.writeString(workspace.resolve(".git/config"), "internal")
        val source = ReadFileToolSource(resolver(session, workspace))

        val allowed = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"workspace","path":"readme.md"}"""), mainContext()) {}
        val denied = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"workspace","path":"readme.md"}"""), personaContext()) {}
        val credential = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"workspace","path":"api-token.txt"}"""), mainContext()) {}
        assertEquals(ToolResultStatus.SUCCESS, allowed.status)
        assertEquals(ToolResultStatus.REJECTED, denied.status)
        assertEquals(ToolResultStatus.REJECTED, credential.status)

        val glob = GlobToolSource(resolver(session, workspace)).execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"workspace","pattern":"**/*"}"""), mainContext(),
        ) {}
        val paths = Json.parseToJsonElement(glob.content).jsonObject.getValue("paths").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("readme.md"), paths)
    }

    @Test
    fun globAndGrepArePagedBoundedAndRejectUnsupportedRegexSyntax() = runTest {
        val root = newRoot()
        Files.createDirectories(root.resolve("docs"))
        Files.writeString(root.resolve("docs/a.md"), "alpha first\nplain\n")
        Files.writeString(root.resolve("docs/b.md"), "alpha second\n")
        Files.writeString(root.resolve("notes.txt"), "omega\n")
        val resolver = resolver(root, null)

        val globSource = GlobToolSource(resolver)
        val globPage = globSource.execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"**/*.md","limit":1}"""), mainContext(),
        ) {}
        val globPageJson = Json.parseToJsonElement(globPage.content).jsonObject
        assertEquals(listOf("docs/a.md"), globPageJson.getValue("paths").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(1, globPageJson.getValue("next_offset").jsonPrimitive.intOrNull)
        val globNext = globSource.execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"**/*.md","offset":1,"limit":1}"""), mainContext(),
        ) {}
        assertEquals(listOf("docs/b.md"), Json.parseToJsonElement(globNext.content).jsonObject.getValue("paths").jsonArray.map { it.jsonPrimitive.content })

        val grepSource = GrepToolSource(resolver)
        val grepPage = grepSource.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"alpha","pathGlob":"**/*.md","limit":1}"""), mainContext(),
        ) {}
        val grepJson = Json.parseToJsonElement(grepPage.content).jsonObject
        assertEquals("docs/a.md", grepJson.getValue("matches").jsonArray.first().jsonObject.getValue("path").jsonPrimitive.content)
        assertEquals(1, grepJson.getValue("next_offset").jsonPrimitive.intOrNull)
        val grepNext = grepSource.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"alpha","pathGlob":"**/*.md","offset":1,"limit":1}"""), mainContext(),
        ) {}
        assertEquals("docs/b.md", Json.parseToJsonElement(grepNext.content).jsonObject.getValue("matches").jsonArray.single().jsonObject.getValue("path").jsonPrimitive.content)

        val emptyContinuation = grepSource.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"alpha","pathGlob":"docs/a.md","offset":1,"limit":1}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, emptyContinuation.status)
        assertEquals("CURSOR_OUT_OF_RANGE", errorCode(emptyContinuation.content))

        val unsupported = grepSource.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"(a)\\1"}"""), mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, unsupported.status)
        assertEquals("INVALID_PATTERN", errorCode(unsupported.content))
    }

    @Test
    fun grepSnippetTruncatesAtUnicodeCodePointBoundaryAndStaysInlineThroughRegistry() = runBlocking {
        val root = newRoot()
        val line = "a".repeat(239) + "😀" + "b"
        Files.writeString(root.resolve("unicode.txt"), line)
        val registry = ToolRegistry(listOf(GrepToolSource(resolver(root, null))))
        val result = registry.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":".*","limit":1}"""),
            mainContext(),
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(result.content.toByteArray(StandardCharsets.UTF_8).size <= 8 * 1024)
        val snippet = Json.parseToJsonElement(result.content).jsonObject
            .getValue("matches").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
        assertEquals("a".repeat(239) + "😀", snippet)
        assertEquals(240, snippet.codePointCount(0, snippet.length))
    }

    @Test
    fun grepScansLargeCandidateByActualLinesBeforeReturningIncomplete() = runBlocking {
        val root = newRoot()
        val largeCandidate = root.resolve("a-large.txt")
        Files.newBufferedWriter(largeCandidate).use { writer ->
            writer.append("needle\n")
            val fillerLine = "x".repeat(1_023) + "\n"
            repeat(8_300) { writer.append(fillerLine) }
        }
        assertTrue(Files.size(largeCandidate) > 8L * 1024L * 1024L)

        val result = GrepToolSource(resolver(root, null)).execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"needle|later","pathGlob":"*.txt","limit":10}"""),
            mainContext(),
        ) {}
        val response = Json.parseToJsonElement(result.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals("a-large.txt", response.getValue("matches").jsonArray.first().jsonObject.getValue("path").jsonPrimitive.content)
        assertTrue(response.getValue("incomplete").jsonPrimitive.booleanOrNull == true)
        assertTrue(result.content.toByteArray(StandardCharsets.UTF_8).size <= 8 * 1024)
    }

    @Test
    fun grepAtExactByteBudgetAndEofDoesNotReportIncomplete() = runBlocking {
        val root = newRoot()
        val exactBudgetFile = root.resolve("exact-budget.txt")
        val line = "x".repeat(1_023) + "\n"
        Files.newBufferedWriter(exactBudgetFile).use { writer -> repeat(8_192) { writer.append(line) } }
        assertEquals(8L * 1024L * 1024L, Files.size(exactBudgetFile))

        val result = GrepToolSource(resolver(root, null)).execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"needle","pathGlob":"*.txt","limit":10}"""),
            mainContext(),
        ) {}
        val response = Json.parseToJsonElement(result.content).jsonObject

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(response.getValue("matches").jsonArray.isEmpty())
        assertFalse(response.getValue("incomplete").jsonPrimitive.booleanOrNull == true)
    }

    @Test
    fun grepSkipsOversizeFileAndContinuesToFollowingCandidate() = runBlocking {
        val root = newRoot()
        val tooLarge = root.resolve("a-too-large.txt")
        RandomAccessFile(tooLarge.toFile(), "rw").use { it.setLength(64L * 1024L * 1024L + 1L) }
        Files.writeString(root.resolve("z-small.txt"), "target\n")

        val result = GrepToolSource(resolver(root, null)).execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"target","pathGlob":"*.txt"}"""),
            mainContext(),
        ) {}
        val response = Json.parseToJsonElement(result.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals("z-small.txt", response.getValue("matches").jsonArray.single().jsonObject.getValue("path").jsonPrimitive.content)
        assertTrue(response.getValue("incomplete").jsonPrimitive.booleanOrNull == true)
    }

    @Test
    fun grepCursorsNeverExceedTheMaximumAndOutOfRangePagesAreRejected() = runTest {
        val root = newRoot()
        Files.writeString(root.resolve("hits.txt"), "hit\n".repeat(10_001))
        val source = GrepToolSource(resolver(root, null))

        val lastPage = source.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"hit","offset":9999,"limit":100}"""),
            mainContext(),
        ) {}
        val lastJson = Json.parseToJsonElement(lastPage.content).jsonObject
        assertEquals(ToolResultStatus.SUCCESS, lastPage.status)
        assertEquals(1, lastJson.getValue("matches").jsonArray.size)
        assertEquals(10_000, lastJson.getValue("next_offset").jsonPrimitive.intOrNull)

        val exhausted = source.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"hit","offset":10000,"limit":1}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, exhausted.status)
        assertEquals("CURSOR_LIMIT_REACHED", errorCode(exhausted.content))
        assertFalse(exhausted.content.contains("next_offset"))

        val outOfRange = source.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"hit","offset":10002,"limit":1}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, outOfRange.status)
    }

    @Test
    fun globReportsDepthLimitInsteadOfReturningACompleteEmptyPage() = runTest {
        val root = newRoot()
        var deep = root
        repeat(10) { index -> deep = Files.createDirectory(deep.resolve("d$index")) }
        Files.writeString(deep.resolve("hidden-depth.txt"), "content")

        val result = GlobToolSource(resolver(root, null)).execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"**/*.txt"}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals("SCAN_INCOMPLETE", errorCode(result.content))
    }

    @Test
    fun symlinksAndCredentialFilesAreNeverRead() = runTest {
        val root = newRoot()
        val outside = newRoot()
        Files.writeString(outside.resolve("secret.txt"), "outside")
        try {
            Files.createSymbolicLink(root.resolve("linked.txt"), outside.resolve("secret.txt"))
            Files.createSymbolicLink(root.resolve("linked-dir"), outside)
        } catch (failure: Exception) {
            assumeNoException("This file system does not permit creating a symbolic link in the test", failure)
        }
        val source = ReadFileToolSource(resolver(root, null))
        val result = source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"linked.txt"}"""), mainContext()) {}
        val directoryLink = source.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"linked-dir/secret.txt"}"""),
            mainContext(),
        ) {}
        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals(ToolResultStatus.REJECTED, directoryLink.status)
    }

    @Test
    fun cancellationDuringHostRootResolutionPropagates() = runTest {
        val entered = CompletableDeferred<Unit>()
        val source = ReadFileToolSource(ReadOnlyTextFileRootResolver {
            entered.complete(Unit)
            awaitCancellation()
        })
        val pending = async {
            source.execute(call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"file.txt"}"""), mainContext()) {}
        }
        entered.await()
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
    }

    @Test
    fun deniedRootsAndInvalidPatternsReturnStructuredDiagnosticsWithoutPhysicalPaths() = runBlocking {
        val root = newRoot()
        val sources = listOf(
            ReadFileToolSource(resolver(root, null)),
            GlobToolSource(resolver(root, null)),
            GrepToolSource(resolver(root, null)),
        )
        val arguments = listOf(
            """{"root":"workspace","path":"private.txt"}""",
            """{"root":"workspace","pattern":"*.txt"}""",
            """{"root":"workspace","pattern":"needle"}""",
        )
        sources.zip(arguments).forEach { (source, json) ->
            val result = source.execute(call(source.definition.name, json), mainContext()) {}
            assertEquals(ToolResultStatus.REJECTED, result.status)
            assertEquals("ROOT_UNAVAILABLE", errorCode(result.content))
            assertFalse(result.content.contains(root.toString()))
        }
        val invalid = GrepToolSource(resolver(root, null)).execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"["}"""), mainContext(),
        ) {}
        assertEquals("INVALID_PATTERN", errorCode(invalid.content))
        assertFalse(invalid.content.contains(root.toString()))
    }

    @Test
    fun initiatorMatchRequiresTheOriginalHostStampedRouteAndMessage() {
        val route = com.elymbot.core.contract.MessageRoute("qq", "conversation", "account", "owner")
        val context = mainContext()
        assertFalse(context.matchesHostTurnInitiator(route, "message"))
        val stamped = context.withTurnInitiator(
            com.elymbot.core.contract.AgentTurnInitiator(route, "message"),
        )
        assertTrue(stamped.matchesHostTurnInitiator(route, "message"))
        assertFalse(stamped.matchesHostTurnInitiator(route.copy(actorId = "other"), "message"))
        assertFalse(stamped.matchesHostTurnInitiator(route, "other-message"))
        assertFalse(stamped.copy().matchesHostTurnInitiator(route, "message"))
    }

    @Test
    fun nestedRegexSearchRemainsBounded() = runBlocking {
        val root = newRoot()
        Files.writeString(root.resolve("input.txt"), ("a".repeat(2_000) + "!\n").repeat(2_000))
        val result = kotlinx.coroutines.withTimeout(5_000) {
            GrepToolSource(resolver(root, null)).execute(
                call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"(a+)+$"}"""), mainContext(),
            ) {}
        }
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(Json.parseToJsonElement(result.content).jsonObject.getValue("matches").jsonArray.isEmpty())
    }

    @Test
    fun toolsRegisterThroughTheExistingCoreRegistryAndRemainReadOnly() = runBlocking {
        val root = newRoot()
        Files.writeString(root.resolve("registered.txt"), "registered")
        val sources = listOf(
            ReadFileToolSource(resolver(root, null)),
            GlobToolSource(resolver(root, null)),
            GrepToolSource(resolver(root, null)),
        )
        val registry = ToolRegistry(sources)

        assertEquals(
            setOf("ReadFile", "Glob", "Grep"),
            registry.definitionsFor(ToolScope.MAIN_SESSION).map { it.name }.toSet(),
        )
        val call = call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"registered.txt"}""")
        assertTrue(registry.isReadOnly(call))
        val result = registry.execute(call, mainContext())
        assertEquals(result.content, ToolResultStatus.SUCCESS, result.status)
    }

    @Test
    fun registeredReadOnlyToolsShareTheToolResultReferencePathAndHideStoreMetadata() = runBlocking {
        val filesRoot = newRoot()
        val sessionRoot = Files.createDirectories(filesRoot.resolve(SESSION_ID))
        val resultsRoot = Files.createDirectories(sessionRoot.resolve("tool-results"))
        val reference = "0123456789abcdef0123456789abcdef"
        assertTrue(ToolResultReferences.isValid(reference))
        val resultDirectory = Files.createDirectories(resultsRoot.resolve(reference))
        val resultContent = "first result line\nsecond result line\n"
        Files.writeString(resultDirectory.resolve("content.bin"), resultContent)
        Files.writeString(
            resultDirectory.resolve("metadata.json"),
            """{"session_id":"$SESSION_ID","ref":"$reference","size_bytes":${resultContent.toByteArray(StandardCharsets.UTF_8).size},"sha256":"${sha256(resultContent)}"}""",
        )
        val tempDirectory = Files.createDirectories(resultsRoot.resolve(".tmp-$reference"))
        Files.writeString(tempDirectory.resolve("content.bin"), "pending")
        val malformedDirectory = Files.createDirectories(resultsRoot.resolve("not-a-reference"))
        Files.writeString(malformedDirectory.resolve("content.bin"), "not published")
        Files.writeString(malformedDirectory.resolve("metadata.json"), "{}")

        val roots = AuthorizedReadOnlyTextRoots(SESSION_ID, sessionRoot).withToolResultTextRoot(resultsRoot)
        val resolver = ReadOnlyTextFileRootResolver { roots }
        val registry = ToolRegistry(
            listOf(
                ReadFileToolSource(resolver),
                GlobToolSource(resolver),
                GrepToolSource(resolver),
            ),
        )
        val logicalPath = "tool-results/$reference.txt"

        val read = registry.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"$logicalPath"}"""),
            mainContext(),
        )
        assertEquals(ToolResultStatus.SUCCESS, read.status)
        val readJson = Json.parseToJsonElement(read.content).jsonObject
        assertEquals(logicalPath, readJson.getValue("path").jsonPrimitive.content)
        assertEquals("first result line", readJson.getValue("lines").jsonArray.first().jsonObject
            .getValue("text").jsonPrimitive.content)

        val glob = registry.execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"tool-results/*.txt"}"""),
            mainContext(),
        )
        assertEquals(listOf(logicalPath), Json.parseToJsonElement(glob.content).jsonObject
            .getValue("paths").jsonArray.map { it.jsonPrimitive.content })

        val grep = registry.execute(
            call(GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"second","pathGlob":"tool-results/*.txt"}"""),
            mainContext(),
        )
        val grepMatch = Json.parseToJsonElement(grep.content).jsonObject.getValue("matches").jsonArray.single().jsonObject
        assertEquals(logicalPath, grepMatch.getValue("path").jsonPrimitive.content)
        assertEquals("second result line", grepMatch.getValue("text").jsonPrimitive.content)

        val listing = Json.parseToJsonElement(registry.execute(
            call(GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"**/*"}"""),
            mainContext(),
        ).content).jsonObject.getValue("paths").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(logicalPath), listing)
        val metadataRead = registry.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"tool-results/$reference/metadata.json"}"""),
            mainContext(),
        )
        assertEquals(ToolResultStatus.REJECTED, metadataRead.status)

        val copiedRoots = roots.copy()
        val copiedRegistry = ToolRegistry(listOf(ReadFileToolSource(ReadOnlyTextFileRootResolver { copiedRoots })))
        val copiedRead = copiedRegistry.execute(
            call(ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"$logicalPath"}"""),
            mainContext(),
        )
        assertEquals(ToolResultStatus.REJECTED, copiedRead.status)
    }

    private fun resolver(
        sessionRoot: Path?,
        workspaceRoot: Path?,
        resolverSessionId: String = SESSION_ID,
    ) = ReadOnlyTextFileRootResolver {
        AuthorizedReadOnlyTextRoots(resolverSessionId, sessionRoot, workspaceRoot)
    }

    private fun call(name: String, json: String) = ModelToolCall("call-1", name, json)

    private fun mainContext() = ToolExecutionContext(
        sessionId = SESSION_ID,
        turnSequence = 1,
        attemptId = "attempt-1",
        historyUpperBoundExclusive = 2,
        scope = ToolScope.MAIN_SESSION,
        executionId = "execution-1",
    )

    private fun personaContext() = mainContext().copy(scope = ToolScope.PERSONA_SESSION)

    private fun newRoot(): Path = Files.createTempDirectory("elymbot-readonly-tools-").also(tempRoots::add)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun errorCode(content: String): String? = runCatching {
        Json.parseToJsonElement(content).jsonObject.getValue("error").jsonObject.getValue("code").jsonPrimitive.content
    }.getOrNull()

    companion object {
        private const val SESSION_ID = "session-1"
    }
}
