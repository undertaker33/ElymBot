package com.elymbot.android.data

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.tool.GlobToolSource
import com.elymbot.core.tool.GrepToolSource
import com.elymbot.core.tool.ReadFileToolSource
import com.elymbot.core.tool.ToolRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeNoException
import java.nio.file.Files
import java.nio.file.Path

class AppReadOnlyTextFileRootResolverTest {
    private val temporaryRoots = mutableListOf<Path>()

    @After
    fun cleanup() {
        temporaryRoots.forEach { root ->
            if (Files.exists(root)) {
                Files.walk(root).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
                }
            }
        }
    }

    @Test
    fun resultRootMatchesTheRealToolResultFileStoreAndOnlyExistingPrivateDirectoriesAreReturned() = runBlocking {
        val filesRoot = newRoot()
        val sessionId = "session-1"
        val store = ToolResultFileStore(filesRoot.toFile(), sessionExists = { it == sessionId })
        val reference = store.persist(sessionId, "result text\n")
        assertTrue(ToolResultReferences.isValid(reference.ref))
        val resolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == sessionId },
            isWorkspaceAuthorized = { false },
        )

        val resolved = resolver.resolve(context(sessionId, ToolScope.PERSONA_SESSION))
        assertEquals(sessionId, resolved.sessionId)
        assertNull(resolved.sessionTextRoot)
        assertNull(resolved.mainWorkspaceRoot)
        assertEquals(
            filesRoot.resolve("$sessionId/tool-results"),
            resolved.toolResultTextRoot?.directory,
        )
        assertEquals(
            "result text\n",
            Files.readString(filesRoot.resolve("$sessionId/tool-results/${reference.ref}/content.bin")),
        )

        val registrations = readOnlyTextFileToolRegistrations(resolver)
        assertEquals(
            setOf(ReadFileToolSource.TOOL_NAME, GlobToolSource.TOOL_NAME, GrepToolSource.TOOL_NAME),
            registrations.map { it.source.definition.name }.toSet(),
        )
        assertTrue(registrations.all { it.owner == ToolRegistrationOwner.Host })
        val registry = ToolRegistry(sources = emptyList(), registrations = registrations)
        assertEquals(
            registrations.map { it.source.definition.name }.toSet(),
            registry.definitionsFor(ToolAccessContext(ToolScope.PERSONA_SESSION))
                .map { it.name }.toSet(),
        )
        val logicalPath = "tool-results/${reference.ref}.txt"
        val executionContext = context(sessionId, ToolScope.PERSONA_SESSION)
        val read = registry.execute(
            ModelToolCall("read-1", ReadFileToolSource.TOOL_NAME, """{"root":"session","path":"$logicalPath"}"""),
            executionContext,
        )
        assertEquals(ToolResultStatus.SUCCESS, read.status)
        assertTrue(read.content.contains(logicalPath))
        assertTrue(read.content.contains("result text"))

        val glob = registry.execute(
            ModelToolCall("glob-1", GlobToolSource.TOOL_NAME, """{"root":"session","pattern":"tool-results/*.txt"}"""),
            executionContext,
        )
        assertTrue(glob.content.contains(logicalPath))

        val grep = registry.execute(
            ModelToolCall("grep-1", GrepToolSource.TOOL_NAME, """{"root":"session","pattern":"result","pathGlob":"tool-results/*.txt"}"""),
            executionContext,
        )
        assertTrue(grep.content.contains(logicalPath))
        assertTrue(grep.content.contains("result text"))

        val missingResolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == sessionId },
            isWorkspaceAuthorized = { false },
        )
        val missing = missingResolver.resolve(context("another-session", ToolScope.PERSONA_SESSION))
        assertNull(missing.sessionTextRoot)
        assertNull(missing.toolResultTextRoot)
        assertNull(missing.mainWorkspaceRoot)
    }

    @Test
    fun workspaceRequiresThePersistedMainIdentityAndMainExecutionScope() = runBlocking {
        val filesRoot = newRoot()
        val workspace = Files.createDirectories(filesRoot.resolve("workspace"))
        Files.writeString(workspace.resolve("notes.md"), "private workspace")
        val resolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == "main" },
            isWorkspaceAuthorized = { it.sessionId == "main" },
        )

        val main = resolver.resolve(context("main", ToolScope.MAIN_SESSION))
        assertEquals(workspace, main.mainWorkspaceRoot)

        val persona = resolver.resolve(context("main", ToolScope.PERSONA_SESSION))
        assertNull(persona.mainWorkspaceRoot)

        val otherSession = resolver.resolve(context("other", ToolScope.MAIN_SESSION))
        assertNull(otherSession.mainWorkspaceRoot)
        assertNull(otherSession.toolResultTextRoot)

        val staleMainResolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == "main" },
            isWorkspaceAuthorized = { false },
        )
        val noLongerMain = staleMainResolver.resolve(context("main", ToolScope.MAIN_SESSION))
        assertNull(noLongerMain.mainWorkspaceRoot)
    }

    @Test
    fun absentWorkspaceOrResultsAreNotCreatedAndAreReturnedAsNoContent() = runBlocking {
        val filesRoot = newRoot()
        val resolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == "main" },
            isWorkspaceAuthorized = { true },
        )

        val resolved = resolver.resolve(context("main", ToolScope.MAIN_SESSION))
        assertNull(resolved.sessionTextRoot)
        assertNull(resolved.toolResultTextRoot)
        assertNull(resolved.mainWorkspaceRoot)
        assertTrue(Files.list(filesRoot).use { it.findAny().isEmpty })
    }

    @Test
    fun workspaceGrantIsRecheckedForEveryResolutionAndFailsClosed() = runBlocking {
        val filesRoot = newRoot()
        Files.createDirectory(filesRoot.resolve("workspace"))
        var authorized = true
        val resolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { it == "main" },
            isWorkspaceAuthorized = { authorized },
        )
        assertEquals(filesRoot.resolve("workspace"), resolver.resolve(context("main", ToolScope.MAIN_SESSION)).mainWorkspaceRoot)
        authorized = false
        assertNull(resolver.resolve(context("main", ToolScope.MAIN_SESSION)).mainWorkspaceRoot)
        val failing = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { true },
            isWorkspaceAuthorized = { error("Unavailable binding") },
        )
        assertNull(failing.resolve(context("main", ToolScope.MAIN_SESSION)).mainWorkspaceRoot)
    }

    @Test
    fun publicProjectionNeverExposesMainWorkspaceOrStoredResults() = runBlocking {
        val filesRoot = newRoot()
        Files.createDirectory(filesRoot.resolve("workspace"))
        ToolResultFileStore(filesRoot.toFile(), sessionExists = { true }).persist("main", "private result")
        val resolver = AppReadOnlyTextFileRootResolver(filesRoot.toFile(), { true }, { true })
        val public = resolver.resolve(context("main", ToolScope.MAIN_SESSION).copy(publicScopeId = "public-scope"))
        assertNull(public.mainWorkspaceRoot)
        assertNull(public.toolResultTextRoot)
        val mismatched = resolver.resolve(context("main", ToolScope.PERSONA_SESSION))
        assertNull(mismatched.toolResultTextRoot)
    }

    @Test
    fun linkedWorkspaceAndSessionDirectoriesAreNeverGranted() = runBlocking {
        val filesRoot = newRoot()
        val outside = newRoot()
        Files.createDirectory(outside.resolve("tool-results"))
        try {
            Files.createSymbolicLink(filesRoot.resolve("workspace"), outside)
            Files.createSymbolicLink(filesRoot.resolve("main"), outside)
        } catch (failure: Exception) {
            assumeNoException("Symbolic links are unavailable on this file system", failure)
        }
        val resolver = AppReadOnlyTextFileRootResolver(
            filesDirectory = filesRoot.toFile(),
            sessionExists = { true },
            isWorkspaceAuthorized = { true },
        )
        val resolved = resolver.resolve(context("main", ToolScope.MAIN_SESSION))
        assertNull(resolved.mainWorkspaceRoot)
        assertNull(resolved.toolResultTextRoot)
    }

    private fun context(sessionId: String, scope: ToolScope) = ToolExecutionContext(
        sessionId = sessionId,
        turnSequence = 1,
        attemptId = "attempt-1",
        historyUpperBoundExclusive = 2,
        scope = scope,
        executionId = "execution-1",
    )

    private fun newRoot(): Path = Files.createTempDirectory("elymbot-app-readonly-roots-").also(temporaryRoots::add)
}
