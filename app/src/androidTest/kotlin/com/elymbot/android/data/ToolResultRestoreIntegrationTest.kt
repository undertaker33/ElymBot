package com.elymbot.android.data

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolResultRestoreIntegrationTest {
    @Test
    fun realApplicationDirectoriesAllowIsolatedResultRoundTrip() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext
        val data = File(requireNotNull(app.applicationInfo.dataDir)).absoluteFile.toPath().normalize()
        val files = app.filesDir.absoluteFile.toPath().normalize()
        val session = "instrumentation-${UUID.randomUUID()}"
        val sessionPath = files.resolve(session)
        val results = sessionPath.resolve("tool-results")
        val ancestors = generateSequence(data.parent) { it.parent }.map(::nodeFlags).toList()
        reportPathFlags("ancestorLink=${ancestors.any { it.link }} ancestorNoFollowLink=${ancestors.any { it.noFollowLink }} ancestorMetadataUnavailable=${ancestors.any { !it.available }}")
        printNodeFlags("data", data)
        printNodeFlags("files", files)
        printNodeFlags("cache", app.cacheDir.toPath())

        // Reserve a new directory so cleanup can only affect this synthetic session.
        Files.createDirectory(sessionPath)
        val store = ToolResultFileStore(files.toFile(), { it == session }, trustedDataDirectory = data.toFile())
        try {
            printNodeFlags("session", sessionPath)
            val result = store.persist(session, 1, "instrumentation result")
            printNodeFlags("results", results)
            printNodeFlags("entry", results.resolve(result.ref))
            assertEquals("instrumentation result", store.readPage(session, result.ref, 0, 64).content)
        } finally {
            // Files.walk does not follow links unless explicitly requested.
            Files.walk(sessionPath).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    private data class NodeFlags(val available: Boolean, val link: Boolean, val noFollowLink: Boolean, val directory: Boolean)

    private fun nodeFlags(path: Path): NodeFlags {
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        return NodeFlags(attributes != null, Files.isSymbolicLink(path), attributes?.isSymbolicLink == true, attributes?.isDirectory == true)
    }

    private fun printNodeFlags(label: String, path: Path) {
        val flags = nodeFlags(path)
        reportPathFlags("$label available=${flags.available} link=${flags.link} noFollowLink=${flags.noFollowLink} directory=${flags.directory}")
    }

    private fun reportPathFlags(flags: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("stream", "\ntoolResultPaths $flags\n") })
    }

    @Test
    fun startupReclaimsPendingResultsWithAliasedDataDirectory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val sandbox = File(app.cacheDir, "startup-alias-${UUID.randomUUID()}").apply { mkdirs() }
        val physical = File(sandbox, "physical").apply { mkdirs() }
        val data = File(physical, "data").apply { mkdirs() }
        val files = File(data, "files").apply { mkdirs() }
        val alias = File(sandbox, "alias").toPath()
        val db = Room.inMemoryDatabaseBuilder(app, ElymBotDatabase::class.java).build()
        try {
            Files.createSymbolicLink(alias, physical.toPath())
            val context = aliasedContext(app, File(alias.toFile(), "data"))
            val previous = ToolResultFileStore(files, { true }, sessionSuspended = { true }, trustedDataDirectory = data)
            val pending = previous.persist("session", 1, "pending")
            previous.reclaimAfterRestore("session", 0, emptySet())
            val repository = ElymBotDataRepository(context, database = db, historyStore = JsonlSessionHistoryStore(File(sandbox, "history")))
            db.personaDao().insert(PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            db.conversationDao().insert(ConversationEntity("session", "MAIN", "persona", null, "main", "point", 1, false, 0, 0))

            // Synthetic Android path alias exercises the same repository initialization call chain.
            repository.initialize()
            val failure = runCatching { repository.toolResultFileStore.readPage("session", pending.ref, 0, 32) }.exceptionOrNull()
            assertEquals(ToolResultStoreErrorCode.NOT_FOUND, (failure as? ToolResultStoreException)?.code)
            assertEquals(false, File(files, "session/tool-results/${pending.ref}").exists())
            val next = repository.toolResultFileStore.persist("session", "next")
            assertEquals("next", repository.toolResultFileStore.readPage("session", next.ref, 0, 32).content)
        } finally {
            db.close()
            Files.deleteIfExists(alias)
            check(!sandbox.exists() || sandbox.deleteRecursively())
        }
    }

    @Test
    fun startupContinuesWhenToolResultFilesRootIsLinked() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val sandbox = File(app.cacheDir, "startup-linked-root-${UUID.randomUUID()}").apply { mkdirs() }
        val data = File(sandbox, "data").apply { mkdirs() }
        val outside = File(sandbox, "outside").apply { mkdirs() }
        val sentinel = File(outside, "sentinel").apply { writeText("untouched") }
        val link = File(data, "files").toPath()
        val db = Room.inMemoryDatabaseBuilder(app, ElymBotDatabase::class.java).build()
        try {
            Files.createSymbolicLink(link, outside.toPath())
            val repository = ElymBotDataRepository(
                aliasedContext(app, data), database = db, historyStore = JsonlSessionHistoryStore(File(sandbox, "history")),
            )
            db.personaDao().insert(PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            db.conversationDao().insert(ConversationEntity("session", "MAIN", "persona", null, "main", "point", 1, false, 0, 0))
            repository.initialize()
            repository.initialize()
            val failure = runCatching { repository.toolResultFileStore.persist("session", "payload") }.exceptionOrNull()
            assertEquals(ToolResultStoreErrorCode.INTEGRITY_FAILURE, (failure as? ToolResultStoreException)?.code)
            assertEquals("untouched", sentinel.readText())
            assertEquals(setOf("sentinel"), outside.list()?.toSet())
        } finally {
            db.close()
            Files.deleteIfExists(link)
            check(!sandbox.exists() || sandbox.deleteRecursively())
        }
    }

    private fun aliasedContext(app: Context, data: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo(app.applicationInfo).apply { dataDir = data.absolutePath }
        override fun getFilesDir(): File = File(data, "files")
    }

    @Test
    fun startupCompletesInterruptedRestoreUsingSurvivingHistory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val data = File(app.cacheDir, "restore-${UUID.randomUUID()}").apply { mkdirs() }
        val root = File(data, "files")
        val context = aliasedContext(app, data)
        val db = Room.inMemoryDatabaseBuilder(app, ElymBotDatabase::class.java).build()
        try {
            val history = JsonlSessionHistoryStore(File(root, "history"))
            val repository = ElymBotDataRepository(context, database = db, historyStore = history)
            db.personaDao().insert(
                PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0),
            )
            db.conversationDao().insert(
                ConversationEntity("session", "MAIN", "persona", null, "main", "point", 3, false, 0, 0)
                    .copy(historyRestoreCheckpointId = "point"),
            )
            val store = repository.toolResultFileStore
            val previous = ToolResultFileStore(root, sessionExists = { true }, sessionSuspended = { true }, trustedDataDirectory = data)
            val pending = previous.persist("session", 1, "pending")
            previous.reclaimAfterRestore("session", 0, emptySet())
            assertEquals("pending", previous.readPage("session", pending.ref, 0, 32).content)
            val kept = store.persist("session", 2, "kept")
            val discarded = store.persist("session", 2, "discarded")
            history.appendMessage(
                SessionHistoryMessage("first", "session", 1, 0, "user", "text", kept.ref, 1),
            )
            history.appendCheckpoint(SessionHistoryCheckpoint("point", "session", 1, 1, 1, 1))
            history.appendMessage(
                SessionHistoryMessage("second", "session", 2, 0, "user", "text", discarded.ref, 2),
            )
            repository.initialize()
            assertNull(requireNotNull(db.conversationDao().get("session")).historyRestoreCheckpointId)
            assertEquals(listOf("first"), history.messages("session").map { it.id })
            assertEquals("kept", store.readPage("session", kept.ref, 0, 32).content)
            for (reference in listOf(discarded, pending)) {
                val failure = runCatching { store.readPage("session", reference.ref, 0, 32) }.exceptionOrNull()
                assertEquals(ToolResultStoreErrorCode.NOT_FOUND, (failure as? ToolResultStoreException)?.code)
            }
        } finally {
            db.close()
            check(!data.exists() || data.deleteRecursively())
        }
    }
}
