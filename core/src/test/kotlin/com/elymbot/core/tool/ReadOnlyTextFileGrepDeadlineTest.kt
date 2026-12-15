package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReadOnlyTextFileGrepDeadlineTest {
    @Test
    fun sessionResultsAreIsolatedAndDiagnosticsAreInaccessible() = runBlocking {
        val root = Files.createTempDirectory("elymbot-session-boundary-")
        try {
            val first = Files.createDirectories(root.resolve("session"))
            val second = Files.createDirectories(root.resolve("other"))
            val firstRef = "0123456789abcdef0123456789abcdef"
            val secondRef = "abcdef0123456789abcdef0123456789"
            fun writeResult(sessionRoot: java.nio.file.Path, sessionId: String, ref: String, text: String) {
                val entry = Files.createDirectories(sessionRoot.resolve("tool-results").resolve(ref))
                val bytes = text.toByteArray(Charsets.UTF_8)
                val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
                Files.write(entry.resolve("content.bin"), bytes)
                Files.writeString(
                    entry.resolve("metadata.json"),
                    """{"session_id":"$sessionId","ref":"$ref","size_bytes":${bytes.size},"sha256":"$sha256"}""",
                )
            }
            writeResult(first, "session", firstRef, "current result\n")
            writeResult(second, "other", secondRef, "other result\n")
            val diagnostics = Files.createDirectories(first.resolve("diagnostics"))
            Files.writeString(diagnostics.resolve("report.txt"), "diagnostic marker\n")
            Files.writeString(first.resolve("notes.txt"), "ordinary text\n")
            val resolver = ReadOnlyTextFileRootResolver { execution ->
                val directory = when (execution.sessionId) {
                    "session" -> first
                    "other" -> second
                    else -> null
                }
                AuthorizedReadOnlyTextRoots(execution.sessionId, directory)
                    .let { roots ->
                        if (directory == null) roots else roots.withToolResultTextRoot(directory.resolve("tool-results"))
                    }
            }
            val access = ReadOnlyTextFileAccess(resolver)
            fun read(path: String) = ModelToolCall("read", "ReadFile", """{"root":"session","path":"$path"}""")
            val current = access.readFile(read("tool-results/$firstRef.txt"), context())
            assertEquals(ToolResultStatus.SUCCESS, current.status)
            assertTrue(current.content.contains("current result"))
            val other = access.readFile(read("tool-results/$secondRef.txt"), context())
            assertEquals(ToolResultStatus.REJECTED, other.status)
            assertFalse(other.content.contains("other result"))
            val ownOther = access.readFile(read("tool-results/$secondRef.txt"), context().copy(sessionId = "other"))
            assertEquals(ToolResultStatus.SUCCESS, ownOther.status)
            assertTrue(ownOther.content.contains("other result"))
            val diagnosticRead = access.readFile(read("diagnostics/report.txt"), context())
            assertEquals(ToolResultStatus.REJECTED, diagnosticRead.status)
            val listing = access.glob(
                ModelToolCall("glob", "Glob", """{"root":"session","pattern":"**/*"}"""), context(),
            )
            assertEquals(ToolResultStatus.SUCCESS, listing.status)
            assertTrue(listing.content.contains("notes.txt"))
            assertFalse(listing.content.contains("diagnostics"))
            val search = access.grep(
                ModelToolCall("grep", "Grep", """{"root":"session","pattern":"diagnostic marker"}"""), context(),
            )
            assertEquals(ToolResultStatus.SUCCESS, search.status)
            assertTrue(Json.parseToJsonElement(search.content).jsonObject.getValue("matches").jsonArray.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun deadlineBeforeFirstFileReturnsStructuredIncompleteResult() = runBlocking {
        withTextFile("needle\nsecond needle\n") { resolver ->
            val reads = AtomicInteger()
            val access = ReadOnlyTextFileAccess(resolver) {
                if (reads.incrementAndGet() == 1) 0L else TimeUnit.SECONDS.toNanos(3)
            }
            val result = access.grep(call(), context())
            assertEquals(ToolResultStatus.REJECTED, result.status)
            val error = Json.parseToJsonElement(result.content).jsonObject.getValue("error").jsonObject
            assertEquals("SCAN_INCOMPLETE", error.getValue("code").jsonPrimitive.content)
        }
    }

    @Test
    fun deadlineDuringFileReturnsConfirmedMatchesAndMarksIncomplete() = runBlocking {
        withTextFile("needle\nsecond needle\n") { resolver ->
            val reads = AtomicInteger()
            val access = ReadOnlyTextFileAccess(resolver) {
                if (reads.incrementAndGet() < 5) 0L else TimeUnit.SECONDS.toNanos(3)
            }
            val result = access.grep(call(), context())
            assertEquals(ToolResultStatus.SUCCESS, result.status)
            val body = Json.parseToJsonElement(result.content).jsonObject
            assertTrue(body.getValue("incomplete").jsonPrimitive.booleanOrNull == true)
            val match = body.getValue("matches").jsonArray.single().jsonObject
            assertEquals("needle", match.getValue("text").jsonPrimitive.content)
            assertFalse(body.containsKey("next_offset"))
            assertFalse(body.containsKey("has_more"))
        }
    }

    @Test
    fun finishedFileDoesNotReportDeadlineAfterItsFinalLine() = runBlocking {
        withTextFile("needle\n") { resolver ->
            val reads = AtomicInteger()
            val access = ReadOnlyTextFileAccess(resolver) {
                if (reads.incrementAndGet() < 5) 0L else TimeUnit.SECONDS.toNanos(3)
            }
            val result = access.grep(call(), context())
            assertEquals(ToolResultStatus.SUCCESS, result.status)
            val body = Json.parseToJsonElement(result.content).jsonObject
            assertFalse(body.getValue("incomplete").jsonPrimitive.booleanOrNull == true)
            assertEquals(1, body.getValue("matches").jsonArray.size)
        }
    }

    private suspend fun withTextFile(text: String, test: suspend (ReadOnlyTextFileRootResolver) -> Unit) {
        val root = Files.createTempDirectory("elymbot-grep-deadline-")
        try {
            Files.writeString(root.resolve("sample.txt"), text)
            test(ReadOnlyTextFileRootResolver { AuthorizedReadOnlyTextRoots("session", root) })
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun call() = ModelToolCall("call", "Grep", """{"root":"session","pattern":"needle"}""")

    private fun context() = ToolExecutionContext(
        sessionId = "session",
        turnSequence = 1,
        attemptId = "attempt",
        historyUpperBoundExclusive = 2,
        scope = ToolScope.PERSONA_SESSION,
    )
}
