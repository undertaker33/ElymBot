package com.elymbot.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AppToolPermissionMatrix
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MaterialAction
import com.elymbot.android.data.MaterialArchive
import com.elymbot.android.data.MaterialArchiveCursor
import com.elymbot.android.data.MaterialArchiveItem
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialArchiveLine
import com.elymbot.android.data.MaterialArchivePage
import com.elymbot.android.data.MaterialPageDirection
import com.elymbot.android.data.MaterialAvailability
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialFiles
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialPendingChange
import com.elymbot.android.data.MaterialRecent
import com.elymbot.android.data.MaterialRef
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.MaterialSession
import com.elymbot.android.data.MaterialShare
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.FileOperationConfirmation
import com.elymbot.android.ui.FileOperationPrompt
import com.elymbot.android.ui.MaterialSpacePage
import com.elymbot.android.ui.MaterialSpaceController
import com.elymbot.android.ui.MediaSpaceUiState
import com.elymbot.android.ui.PermissionTarget
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.SettingsPage
import com.elymbot.android.ui.ToolPermissionsPage
import com.elymbot.android.ui.buildMaterialVideoViewIntent
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class MaterialSpaceUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun text(id: Int, vararg args: Any): String =
        if (args.isEmpty()) compose.activity.getString(id) else compose.activity.getString(id, *args)

    private fun localizedResources(locale: Locale) = compose.activity.createConfigurationContext(
        Configuration(compose.activity.resources.configuration).apply { setLocale(locale) },
    ).resources

    private fun generationController(files: InMemoryMaterialFiles, scope: CoroutineScope): MaterialSpaceController {
        val origin = (compose.activity.application as ElymBotApplication).uiService
        val service = object : ElymBotUiService by origin {
            override val materialFiles: MaterialFiles = files
            override val materialArchive: MaterialArchive? = null
            override suspend fun refreshMediaSpace() = Unit
            override suspend fun clearMediaSpace() { files.configured = false }
        }
        return MaterialSpaceController(compose.activity, service, scope, launchExportPicker = {}, launchShareIntent = { false })
    }

    @Test
    fun revokedRootDropsAnInFlightDirectoryScan() = runBlocking {
        val files = InMemoryMaterialFiles()
        val controller = generationController(files, this)
        controller.refreshAll()
        withTimeout(5_000) { while (controller.loading || controller.rootEntry == null) yield() }
        val gate = CompletableDeferred<Unit>()
        files.listGateId = "ws-1"
        files.listGate = gate
        val scan = launch { controller.prepareAndScanDirectories(refreshFromRoot = false) }
        withTimeout(5_000) { files.listEntered.await() }
        controller.revokeRootAccess()
        withTimeout(5_000) { while (controller.rootEntry != null) yield() }
        gate.complete(Unit)
        scan.join()
        assertFalse(controller.hasMoreDirectories())
        assertTrue(controller.directoryChildren.isEmpty())
        controller.dispose()
    }

    @Test
    fun staleThumbnailFailureDoesNotPoisonTheNewCacheGeneration() = runBlocking {
        val files = InMemoryMaterialFiles()
        files.nodes["image-1"] = InMemoryMaterialFiles.Node(
            "image-1", "root-0", "photo.png", "image/png", MaterialCategory.USER_FILE, byteArrayOf(1),
        )
        val root = (files.root() as MaterialResult.Success).value
        val image = (files.list(root.ref) as MaterialResult.Success).value.single { it.name == "photo.png" }
        val controller = generationController(files, this)
        controller.refreshAll()
        withTimeout(5_000) { while (controller.loading || controller.rootEntry == null) yield() }
        val gate = CompletableDeferred<Unit>()
        files.inspectGate = gate
        files.failInspect = true
        val first = async { controller.loadDocumentThumbnail(image, 128) }
        withTimeout(5_000) { files.inspectEntered.await() }
        controller.clearPreviewCaches()
        files.inspectGate = null
        gate.complete(Unit)
        assertNull(first.await())
        assertNull(controller.loadDocumentThumbnail(image, 128))
        assertNull(controller.loadDocumentThumbnail(image, 128))
        assertEquals(2, files.inspectCalls.get())
        controller.dispose()
    }

    @Test
    fun staleSnippetFailureDoesNotPoisonTheNewCacheGeneration() = runBlocking {
        val files = InMemoryMaterialFiles()
        val root = (files.root() as MaterialResult.Success).value
        val entry = (files.list(root.ref) as MaterialResult.Success).value.single { it.name == "plan.md" }
        val controller = generationController(files, this)
        controller.refreshAll()
        withTimeout(5_000) { while (controller.loading || controller.rootEntry == null) yield() }
        val gate = CompletableDeferred<Unit>()
        files.inspectGate = gate
        files.failInspect = true
        val first = async { controller.loadRecentDocumentSnippet(entry) }
        withTimeout(5_000) { files.inspectEntered.await() }
        controller.clearPreviewCaches()
        files.inspectGate = null
        gate.complete(Unit)
        assertNull(first.await())
        assertNull(controller.loadRecentDocumentSnippet(entry))
        assertNull(controller.loadRecentDocumentSnippet(entry))
        assertEquals(2, files.inspectCalls.get())
        controller.dispose()
    }

    private class FakePickerRegistry(
        private val contextProvider: () -> Context,
    ) : ActivityResultRegistry() {
        data class Launch(val requestCode: Int, val intent: Intent)

        val launches = CopyOnWriteArrayList<Launch>()
        var onLaunchHandler: ((Launch) -> Unit)? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val intent = contract.createIntent(contextProvider(), input)
            val record = Launch(requestCode, intent)
            launches += record
            onLaunchHandler?.invoke(record)
        }

        fun deliver(requestCode: Int, resultCode: Int, data: Intent?) {
            dispatchResult(requestCode, resultCode, data)
        }
    }

    private class InMemoryMaterialFiles(
        var configured: Boolean = true,
        var rootName: String = "ElymBot",
        var shareAuthority: String = "com.elymbot.android.alpha.debug.materials",
    ) : MaterialFiles {
        private val rootKey = "fake-root"
        private val rootId = "root-0"
        private val seq = AtomicInteger(10)
        var forceNextModifyResult: MaterialResult<MaterialEntry>? = null
        val rootLists = AtomicInteger()
        var listGateId: String? = null
        var listGate: CompletableDeferred<Unit>? = null
        val listEntered = CompletableDeferred<Unit>()
        var inspectGate: CompletableDeferred<Unit>? = null
        val inspectEntered = CompletableDeferred<Unit>()
        val inspectCalls = AtomicInteger()
        var failInspect = false

        data class Node(
            val id: String,
            var parentId: String?,
            var name: String,
            val mimeType: String,
            val category: MaterialCategory,
            var bytes: ByteArray = ByteArray(0),
            var modified: Long = System.currentTimeMillis(),
        ) {
            val isDir: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
        }

        val nodes = LinkedHashMap<String, Node>().apply {
            put(rootId, Node(rootId, null, rootName, DocumentsContract.Document.MIME_TYPE_DIR, MaterialCategory.USER_FILE))
            put("ws-1", Node("ws-1", rootId, "工作区", DocumentsContract.Document.MIME_TYPE_DIR, MaterialCategory.WORKSPACE))
            put(
                "doc-1",
                Node(
                    "doc-1",
                    rootId,
                    "plan.md",
                    "text/markdown",
                    MaterialCategory.USER_FILE,
                    "Original plan content".toByteArray(Charsets.UTF_8),
                ),
            )
            put(
                "doc-2",
                Node(
                    "doc-2",
                    "ws-1",
                    "checklist.txt",
                    "text/plain",
                    MaterialCategory.WORKSPACE,
                    "Boots, raincoat".toByteArray(Charsets.UTF_8),
                ),
            )
        }

        private fun idChain(id: String): List<String>? {
            val chain = ArrayList<String>()
            var cur: String? = id
            while (cur != null) {
                val n = nodes[cur] ?: return null
                chain.add(n.id)
                cur = n.parentId
            }
            return chain.asReversed()
        }

        private fun toEntry(node: Node, withFingerprint: Boolean): MaterialEntry {
            val ids = idChain(node.id) ?: listOf(rootId, node.id)
            val path = ids.drop(1).mapNotNull { nodes[it]?.name }
            val fp = if (withFingerprint) "fp:${node.id}:${node.bytes.contentHashCode()}:${node.name}" else null
            return MaterialEntry(
                ref = MaterialRef(rootKey, ids, fp, node.name, if (withFingerprint) 1024L * 1024L else null),
                path = path,
                name = node.name,
                mimeType = node.mimeType,
                category = node.category,
                sessionId = null,
                size = if (node.isDir) null else node.bytes.size.toLong(),
                modifiedEpochMillis = node.modified,
            )
        }

        override suspend fun root(): MaterialResult<MaterialEntry> {
            if (!configured) return MaterialResult.NoDirectory
            val rootNode = nodes[rootId] ?: return MaterialResult.Unavailable
            rootNode.name = rootName
            return MaterialResult.Success(toEntry(rootNode, withFingerprint = true))
        }

        override suspend fun list(parent: MaterialRef): MaterialResult<List<MaterialEntry>> {
            if (!configured) return MaterialResult.NoDirectory
            val pid = parent.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            if (pid == rootId) rootLists.incrementAndGet()
            val pNode = nodes[pid] ?: return MaterialResult.Unavailable
            if (!pNode.isDir) return MaterialResult.Conflict
            val children = nodes.values.filter { it.parentId == pid }.map { toEntry(it, withFingerprint = false) }
            if (pid == listGateId) {
                listEntered.complete(Unit)
                listGate?.await()
            }
            return MaterialResult.Success(children)
        }

        override suspend fun resolve(path: List<String>, maxBytes: Long): MaterialResult<MaterialEntry> =
            MaterialResult.Unavailable

        override suspend fun inspect(ref: MaterialRef, maxBytes: Long): MaterialResult<MaterialEntry> {
            inspectCalls.incrementAndGet()
            val fail = failInspect
            val gate = inspectGate
            if (gate != null) {
                inspectEntered.complete(Unit)
                gate.await()
            }
            if (fail) return MaterialResult.Unavailable
            if (!configured) return MaterialResult.NoDirectory
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            return MaterialResult.Success(toEntry(n, withFingerprint = true))
        }

        override suspend fun <T> read(
            ref: MaterialRef,
            maxBytes: Long,
            authorize: suspend (MaterialAction) -> Boolean,
            consume: suspend (InputStream) -> T,
        ): MaterialResult<T> {
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            val entry = toEntry(n, withFingerprint = true)
            if (ref.fingerprint != entry.ref.fingerprint || ref.observedName != entry.name) return MaterialResult.Conflict
            if (!authorize(MaterialAction(MaterialOperation.READ, entry))) return MaterialResult.Denied
            return MaterialResult.Success(n.bytes.inputStream().use { consume(it) })
        }

        override suspend fun createDirectory(
            parent: MaterialRef,
            name: String,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<MaterialEntry> {
            if (!configured) return MaterialResult.NoDirectory
            if (parent.fingerprint == null) return MaterialResult.Conflict
            val pid = parent.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            if (nodes.values.any { it.parentId == pid && it.name == name }) return MaterialResult.Conflict
            val newId = "dir-${seq.incrementAndGet()}"
            val node = Node(newId, pid, name, DocumentsContract.Document.MIME_TYPE_DIR, MaterialCategory.USER_FILE)
            nodes[newId] = node
            return MaterialResult.Success(toEntry(node, withFingerprint = true))
        }

        override suspend fun createFile(
            parent: MaterialRef,
            name: String,
            mimeType: String,
            maxBytes: Long,
            authorize: suspend (MaterialAction) -> Boolean,
            write: suspend (OutputStream) -> Unit,
        ): MaterialResult<MaterialEntry> {
            if (!configured) return MaterialResult.NoDirectory
            if (parent.fingerprint == null) return MaterialResult.Conflict
            val pid = parent.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            if (nodes.values.any { it.parentId == pid && it.name == name }) return MaterialResult.Conflict
            val out = ByteArrayOutputStream()
            write(out)
            val newId = "file-${seq.incrementAndGet()}"
            val parentCat = nodes[pid]?.category ?: MaterialCategory.USER_FILE
            val cat = if (parentCat == MaterialCategory.WORKSPACE) MaterialCategory.WORKSPACE else MaterialCategory.USER_FILE
            val node = Node(newId, pid, name, mimeType, cat, out.toByteArray())
            nodes[newId] = node
            return MaterialResult.Success(toEntry(node, withFingerprint = true))
        }

        override suspend fun modify(
            ref: MaterialRef,
            maxBytes: Long,
            authorize: suspend (MaterialAction) -> Boolean,
            write: suspend (OutputStream) -> Unit,
        ): MaterialResult<MaterialEntry> {
            forceNextModifyResult?.let { forced ->
                forceNextModifyResult = null
                return forced
            }
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            val current = toEntry(n, withFingerprint = true)
            if (ref.fingerprint != current.ref.fingerprint || ref.observedName != current.name) return MaterialResult.Conflict
            val out = ByteArrayOutputStream()
            write(out)
            n.bytes = out.toByteArray()
            n.modified = System.currentTimeMillis()
            return MaterialResult.Success(toEntry(n, withFingerprint = true))
        }

        override suspend fun rename(
            ref: MaterialRef,
            name: String,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<MaterialEntry> {
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            if (nodes.values.any { it.parentId == n.parentId && it.name == name && it.id != id }) return MaterialResult.Conflict
            n.name = name
            n.modified = System.currentTimeMillis()
            return MaterialResult.Success(toEntry(n, withFingerprint = true))
        }

        override suspend fun move(
            ref: MaterialRef,
            destination: MaterialRef,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<MaterialEntry> {
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null || destination.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val destId = destination.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            if (nodes.values.any { it.parentId == destId && it.name == n.name }) return MaterialResult.Conflict
            n.parentId = destId
            n.modified = System.currentTimeMillis()
            return MaterialResult.Success(toEntry(n, withFingerprint = true))
        }

        override suspend fun delete(
            ref: MaterialRef,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<Unit> {
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            if (n.isDir && nodes.values.any { it.parentId == id }) return MaterialResult.Conflict
            nodes.remove(id)
            return MaterialResult.Success(Unit)
        }

        override suspend fun share(
            ref: MaterialRef,
            maxBytes: Long,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<MaterialShare> {
            if (!configured) return MaterialResult.NoDirectory
            if (ref.fingerprint == null) return MaterialResult.Conflict
            val id = ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val n = nodes[id] ?: return MaterialResult.Unavailable
            return MaterialResult.Success(
                MaterialShare(
                    uri = Uri.parse("content://$shareAuthority/material-shares/${n.name}"),
                    displayName = n.name,
                    mimeType = n.mimeType,
                ),
            )
        }

        override suspend fun openVideo(
            entry: MaterialEntry,
            authorize: suspend (MaterialAction) -> Boolean,
        ): MaterialResult<MaterialShare> {
            if (!configured) return MaterialResult.NoDirectory
            val id = entry.ref.documentIds.lastOrNull() ?: return MaterialResult.Conflict
            val node = nodes[id] ?: return MaterialResult.Unavailable
            val current = toEntry(node, withFingerprint = false)
            if (entry.name != current.name || entry.mimeType != current.mimeType ||
                entry.size != current.size || entry.modifiedEpochMillis != current.modifiedEpochMillis
            ) return MaterialResult.Conflict
            if (!authorize(MaterialAction(MaterialOperation.READ, current))) return MaterialResult.Denied
            return MaterialResult.Success(
                MaterialShare(
                    Uri.parse("content://$shareAuthority/video/${java.util.UUID.randomUUID()}"),
                    current.name,
                    current.mimeType,
                ),
            )
        }

        override suspend fun recoverPending(): MaterialResult<List<MaterialPendingChange>> =
            MaterialResult.Success(emptyList())
    }

    private class FakeMaterialArchive(
        var shareAuthority: String = "com.elymbot.android.alpha.debug.materials",
    ) : MaterialArchive {
        val mainSession = MaterialSession("main", "主会话", "MAIN", 9000L)
        val extraAttachments = CopyOnWriteArrayList<MaterialArchiveItem>()
        val extraAvailabilityOverrides = LinkedHashMap<String, MaterialAvailability>()
        val chatJsonl = listOf(
            """{"sessionId":"main","messageId":"m1","turnSequence":1,"messageIndex":0,"role":"USER","text":"Look at first note","createdAtEpochMillis":1000,"attachments":[{"id":"att-1","mimeType":"text/plain","size":12}]}""",
            """{"sessionId":"main","messageId":"m2","turnSequence":1,"messageIndex":1,"role":"ASSISTANT","text":"First reply","createdAtEpochMillis":2000,"attachments":[]}""",
            """{"sessionId":"main","messageId":"m3","turnSequence":2,"messageIndex":0,"role":"USER","text":"Missing original message","createdAtEpochMillis":3000,"attachments":[{"id":"att-lost","mimeType":"image/jpeg","size":1024}]}""",
            """{"sessionId":"main","messageId":"m4","turnSequence":3,"messageIndex":0,"role":"USER","text":"Look at second note","createdAtEpochMillis":4000,"attachments":[{"id":"att-2","mimeType":"text/plain","size":14}]}""",
        ).joinToString("\n")

        val att1 = MaterialArchiveItem(
            key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-1", "m1"),
            label = "first-note.txt",
            mimeType = "text/plain",
            modifiedEpochMillis = 1000L,
            size = 12L,
            availability = MaterialAvailability.AVAILABLE,
        )
        val attLost = MaterialArchiveItem(
            key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-lost", "m3"),
            label = "lost-photo.jpg",
            mimeType = "image/jpeg",
            modifiedEpochMillis = 3000L,
            size = 1024L,
            availability = MaterialAvailability.UNAVAILABLE,
        )
        val att2 = MaterialArchiveItem(
            key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-2", "m4"),
            label = "second-note.txt",
            mimeType = "text/plain",
            modifiedEpochMillis = 4000L,
            size = 14L,
            availability = MaterialAvailability.AVAILABLE,
        )
        val recents = mutableListOf<MaterialRecent>()

        override suspend fun sessions(): List<MaterialSession> = listOf(mainSession)

        override suspend fun items(sessionId: String, category: MaterialCategory): List<MaterialArchiveItem> {
            if (sessionId != "main") return emptyList()
            return when (category) {
                MaterialCategory.CHAT -> listOf("m1", "m2", "m3", "m4").mapIndexed { idx, mid ->
                    MaterialArchiveItem(
                        key = MaterialArchiveKey("main", MaterialCategory.CHAT, mid, mid),
                        label = "Message $mid",
                        mimeType = "application/json",
                        modifiedEpochMillis = (idx + 1) * 1000L,
                    )
                }
                MaterialCategory.ATTACHMENT -> listOf(
                    att1.copy(availability = MaterialAvailability.UNCHECKED),
                    attLost.copy(availability = MaterialAvailability.UNCHECKED),
                    att2.copy(availability = MaterialAvailability.UNCHECKED),
                ) + extraAttachments.map { it.copy(availability = MaterialAvailability.UNCHECKED) }
                else -> emptyList()
            }
        }

        override suspend fun counts(sessionId: String): MaterialResult<Map<MaterialCategory, Int>> =
            MaterialResult.Success(MaterialCategory.entries.associateWith { items(sessionId, it).size })

        override suspend fun page(
            sessionId: String, category: MaterialCategory, cursor: MaterialArchiveCursor?,
            anchorMessageId: String?, limit: Int, maxBytes: Long,
        ): MaterialResult<MaterialArchivePage> {
            val entries = items(sessionId, category)
            val json = chatJsonl.lines()
            val lines = entries.mapIndexed { index, item -> MaterialArchiveLine(item, if (category == MaterialCategory.CHAT) json[index] else "{}") }
            val anchor = anchorMessageId?.let { id -> lines.indexOfFirst { it.item.key.messageId == id } }
            if (anchor != null && anchor < 0) return MaterialResult.Success(MaterialArchivePage(emptyList(), null, null, false, false, false))
            val cursorIndex = cursor?.let { c -> lines.indexOfFirst { it.item.key == c.key } }
            if (cursor != null && (cursorIndex ?: -1) < 0) return MaterialResult.Conflict
            val end = when (cursor?.direction) {
                MaterialPageDirection.BEFORE -> cursorIndex!!
                MaterialPageDirection.AFTER -> minOf(lines.size, cursorIndex!! + 1 + limit)
                null -> if (anchor == null) lines.size else minOf(lines.size, anchor + limit / 2 + 1)
            }
            val start = when (cursor?.direction) {
                MaterialPageDirection.AFTER -> cursorIndex!! + 1
                else -> maxOf(0, end - limit)
            }
            val selected = lines.subList(start, end)
            val before = selected.firstOrNull()?.item?.key?.takeIf { start > 0 }?.let { MaterialArchiveCursor(it, MaterialPageDirection.BEFORE) }
            val after = selected.lastOrNull()?.item?.key?.takeIf { end < lines.size }?.let { MaterialArchiveCursor(it, MaterialPageDirection.AFTER) }
            return MaterialResult.Success(MaterialArchivePage(selected, before, after, before != null, after != null, true))
        }

        override suspend fun inspect(key: MaterialArchiveKey): MaterialResult<MaterialArchiveItem> = when (key.recordId) {
            "att-1" -> MaterialResult.Success(att1)
            "att-lost" -> MaterialResult.Success(attLost)
            "att-2" -> MaterialResult.Success(att2)
            else -> extraAttachments.firstOrNull { it.key == key }?.let { item ->
                val availability = extraAvailabilityOverrides[key.recordId] ?: item.availability
                MaterialResult.Success(item.copy(availability = availability))
            } ?: MaterialResult.Unavailable
        }

        override suspend fun <T> read(
            key: MaterialArchiveKey,
            maxBytes: Long,
            authorize: suspend (MaterialArchiveKey) -> Boolean,
            consume: suspend (InputStream) -> T,
        ): MaterialResult<T> = when (key.recordId) {
            "att-1" -> MaterialResult.Success("Hello first!".toByteArray(Charsets.UTF_8).inputStream().use { consume(it) })
            "att-2" -> MaterialResult.Success("Hello second!!".toByteArray(Charsets.UTF_8).inputStream().use { consume(it) })
            else -> extraAttachments.firstOrNull { it.key == key }?.let { item ->
                val availability = extraAvailabilityOverrides[key.recordId] ?: item.availability
                if (availability == MaterialAvailability.UNAVAILABLE) {
                    MaterialResult.Unavailable
                } else {
                    MaterialResult.Success(byteArrayOf(0, 0, 0, 24).inputStream().use { consume(it) })
                }
            } ?: MaterialResult.Unavailable
        }

        override suspend fun <T> readSession(
            sessionId: String,
            category: MaterialCategory,
            maxBytes: Long,
            authorize: suspend (MaterialArchiveKey) -> Boolean,
            consume: suspend (InputStream) -> T,
        ): MaterialResult<T> {
            if (sessionId != "main" || category != MaterialCategory.CHAT) return MaterialResult.Unavailable
            return MaterialResult.Success(chatJsonl.toByteArray(Charsets.UTF_8).inputStream().use { consume(it) })
        }

        override suspend fun share(
            key: MaterialArchiveKey,
            maxBytes: Long,
            authorize: suspend (MaterialArchiveKey) -> Boolean,
        ): MaterialResult<MaterialShare> {
            if (!authorize(key)) return MaterialResult.Denied
            return when (key.recordId) {
                "att-1" -> MaterialResult.Success(
                    MaterialShare(
                        uri = Uri.parse("content://$shareAuthority/material-shares/first-note.txt"),
                        displayName = "first-note.txt",
                        mimeType = "text/plain",
                    ),
                )
                else -> extraAttachments.firstOrNull { it.key == key }?.let { item ->
                    val availability = extraAvailabilityOverrides[key.recordId] ?: item.availability
                    if (availability == MaterialAvailability.UNAVAILABLE) {
                        MaterialResult.Unavailable
                    } else {
                        val name = item.label ?: item.key.recordId
                        MaterialResult.Success(
                            MaterialShare(
                                uri = Uri.parse("content://$shareAuthority/materials/${java.util.UUID.randomUUID()}/$name"),
                                displayName = name,
                                mimeType = item.mimeType,
                            ),
                        )
                    }
                } ?: MaterialResult.Unavailable
            }
        }

        override suspend fun shareSession(
            sessionId: String,
            category: MaterialCategory,
            maxBytes: Long,
            authorize: suspend (MaterialArchiveKey) -> Boolean,
        ): MaterialResult<MaterialShare> = MaterialResult.Success(
            MaterialShare(
                uri = Uri.parse("content://com.elymbot.android.alpha.debug.materials/material-shares/chat.jsonl"),
                displayName = "chat.jsonl",
                mimeType = "application/x-ndjson",
            ),
        )

        override suspend fun moveAttachment(
            key: MaterialArchiveKey,
            destination: MaterialRef,
            authorize: suspend (MaterialArchiveKey, MaterialEntry) -> Boolean,
        ): MaterialResult<MaterialEntry> = MaterialResult.Unavailable

        override suspend fun recent(): List<MaterialRecent> = recents.toList()

        override suspend fun markRecent(item: MaterialRecent) {
            recents.removeAll { it == item }
            recents.add(0, item)
        }
    }

    @Test
    fun settingsEntryOpensMaterialSpaceAndUnconfiguredStillShowsInternalArchive() {
        val fakeFiles = InMemoryMaterialFiles(configured = false)
        val fakeArchive = FakeMaterialArchive()
        val mediaState = MutableStateFlow(MediaSpaceUiState(directoryName = null, configured = false, available = false))
        val registry = FakePickerRegistry { compose.activity }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        var openMaterialSpace by mutableStateOf(false)

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = fakeFiles
                override val materialArchive: MaterialArchive = fakeArchive
                override val mediaSpace = mediaState
                override suspend fun setMediaSpace(treeUri: Uri, grantFlags: Int): Boolean {
                    fakeFiles.configured = true
                    mediaState.value = MediaSpaceUiState("ElymBot", configured = true, available = true)
                    return true
                }
                override suspend fun clearMediaSpace() {
                    fakeFiles.configured = false
                    mediaState.value = MediaSpaceUiState()
                }
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        if (openMaterialSpace) {
                            MaterialSpacePage(
                                model = model,
                                current = true,
                                back = { openMaterialSpace = false },
                                onOpenSessionMessage = { _, _, _ -> true },
                            )
                        } else {
                            SettingsPage(
                                model = model,
                                names = emptyMap(),
                                current = true,
                                appearanceMode = AppearanceMode.LIGHT,
                                onAppearanceModeChange = {},
                                footerClearance = 0.dp,
                                onAbout = {},
                                onFaq = {},
                                onCacheSettings = null,
                                onMaterialSpace = { openMaterialSpace = true },
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        // Navigate from Settings entry into MaterialSpacePage
        compose.onNode(hasText(text(R.string.media_space_title)) and button).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_page_root").assertIsDisplayed()

        // Unconfigured root still displays internal archive categories and sessions!
        compose.onNodeWithText(text(R.string.ms_select_directory)).assertIsDisplayed()
        compose.onNodeWithTag("ms_home_list").performScrollToNode(hasTestTag("ms_cat_attachment"))
        compose.onNodeWithTag("ms_cat_attachment").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.ms_tab_session)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_session_main").assertIsDisplayed()

        // Back to Directory tab and test picker cancel keeps unconfigured state
        compose.onNodeWithText(text(R.string.ms_tab_directory)).performClick()
        compose.waitForIdle()
        registry.onLaunchHandler = { launch ->
            registry.deliver(launch.requestCode, Activity.RESULT_CANCELED, null)
        }
        compose.onNode(hasText(text(R.string.ms_select_directory)) and button).performClick()
        compose.waitForIdle()
        assertEquals(1, registry.launches.size)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, registry.launches.first().intent.action)
        assertFalse(fakeFiles.configured)

        // Select root succeeds and displays ordinary files
        registry.onLaunchHandler = { launch ->
            registry.deliver(
                launch.requestCode,
                Activity.RESULT_OK,
                Intent().apply {
                    data = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AElymBot")
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                },
            )
        }
        compose.onNode(hasText(text(R.string.ms_select_directory)) and button).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("plan.md").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("plan.md").assertIsDisplayed()
    }

    @Test
    fun distinctMultiAttachmentAnchorsJsonlToggleLostOriginalAndShareReadOnlyGrant() {
        val fakeFiles = InMemoryMaterialFiles(configured = true)
        val fakeArchive = FakeMaterialArchive()
        val mediaState = MutableStateFlow(MediaSpaceUiState("ElymBot", configured = true, available = true))
        val launchedShares = CopyOnWriteArrayList<Intent>()
        val jumpedTargets = CopyOnWriteArrayList<Triple<String, String?, String?>>()
        val registry = FakePickerRegistry { compose.activity }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        val restoration = MaterialTestSaveableRestoration()
        val origin = (compose.activity.application as ElymBotApplication).uiService
        val fakeService = object : ElymBotUiService by origin {
            override val materialFiles: MaterialFiles = fakeFiles
            override val materialArchive: MaterialArchive = fakeArchive
            override val mediaSpace = mediaState
        }

        val exportTemp = File(compose.activity.cacheDir, "w22-export-${UUID.randomUUID()}.txt")
        try {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    restoration.Content {
                    val model = remember { ElymBotViewModel(fakeService) }
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                        ElymBotTheme(dark = false, reducedMotion = true) {
                            MaterialSpacePage(
                                model = model,
                                current = true,
                                back = {},
                                onOpenSessionMessage = { s, m, r ->
                                    jumpedTargets += Triple(s, m, r)
                                    true
                                },
                                onLaunchShare = { intent ->
                                    launchedShares += intent
                                    true
                                },
                            )
                        }
                    }
                    }
                }
            }
            compose.waitForIdle()

            // Go to Session tab -> open Main session
            compose.onNodeWithText(text(R.string.ms_tab_session)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ms_session_main").performClick()
            compose.waitForIdle()

            // Open first attachment -> locate m1 + att-1
            compose.onNodeWithTag("ms_attachment_att-1").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Hello first!").assertIsDisplayed()

            // Verify Share grants read-only URI permission without write permission
            compose.onNodeWithTag("ms_footer_share").performClick()
            compose.waitUntil(5_000) { launchedShares.isNotEmpty() }
            val chooser = launchedShares.single()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(0, chooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            @Suppress("DEPRECATION")
            val sendIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertNotNull(sendIntent)
            assertEquals(Intent.ACTION_SEND, sendIntent?.action)
            assertTrue(((sendIntent?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(0, (sendIntent?.flags ?: 0) and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertNotNull(sendIntent?.clipData)

            // Export uses the system create-document contract and writes only the selected synthetic destination.
            compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
            compose.onNodeWithText(text(R.string.ms_export)).performClick()
            val export = registry.launches.last()
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, export.intent.action)
            assertEquals("first-note.txt", export.intent.getStringExtra(Intent.EXTRA_TITLE))
            compose.runOnIdle { restoration.unmount() }
            compose.waitForIdle()
            compose.runOnIdle { restoration.remount() }
            compose.waitForIdle()
            compose.runOnIdle { registry.deliver(export.requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(exportTemp))) }
            compose.waitUntil(5_000) { exportTemp.exists() && exportTemp.readText() == "Hello first!" }
            exportTemp.writeText("preserved")
            // Route state is recreated independently of the pending system result.
            compose.onNodeWithText(text(R.string.ms_tab_session)).performClick()
            compose.onNodeWithTag("ms_session_main").performClick()
            compose.onNodeWithTag("ms_attachment_att-1").performClick()
            compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
            compose.onNodeWithText(text(R.string.ms_export)).performClick()
            compose.runOnIdle { registry.deliver(registry.launches.last().requestCode, Activity.RESULT_CANCELED, null) }
            assertEquals("preserved", exportTemp.readText())

            // View original message for att-1 -> focuses m1 + att-1
            compose.onNodeWithTag("ms_view_original_message_row").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("ms_chat_anchor_focused").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ms_chat_attachment_focused_att-1").assertIsDisplayed()

            // Switch to JSONL and verify real JSONL text
            compose.onNodeWithText("JSONL").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ms_jsonl_preview").assertIsDisplayed()
            compose.onNodeWithText("\"messageId\":\"m1\"", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Look at first note", substring = true).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.ms_tab_conversation)).performClick()
            compose.waitForIdle()

            // Jump to original live Chat session records exact (main, m1, att-1)
            compose.onNodeWithTag("ms_jump_to_chat_action").performClick()
            compose.waitUntil(5_000) { jumpedTargets.isNotEmpty() }
            assertEquals(Triple("main", "m1", "att-1"), jumpedTargets.last())

            // Navigate back to session detail and open att-2 -> must locate m4 + att-2 (distinct from att-1)
            compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
            compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ms_attachment_att-2").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ms_view_original_message_row").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("ms_chat_attachment_focused_att-2").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ms_chat_attachment_focused_att-2").assertIsDisplayed()

            // Navigate back and open lost attachment -> shows 原件失效, hides Share footer, keeps 关联消息
            compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
            compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ms_attachment_att-lost").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("ms_original_unavailable_card").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ms_original_unavailable_card").assertIsDisplayed()
            compose.onAllNodesWithTag("ms_footer_share").assertCountEquals(0)
            compose.onNodeWithTag("ms_view_original_message_row").assertIsDisplayed()
        } finally {
            exportTemp.delete()
        }
    }

    @Test
    fun delayedRootAndReturningFromSearchPreviewKeepResultsAndScrollWithoutRescanning() {
        val files = InMemoryMaterialFiles()
        repeat(36) { index ->
            val id = "report-$index"
            files.nodes[id] = InMemoryMaterialFiles.Node(
                id, "root-0", "$id.txt", "text/plain", MaterialCategory.USER_FILE,
                bytes = "body $index".toByteArray(), modified = index.toLong(),
            )
        }
        val snapshots = kotlinx.coroutines.flow.MutableSharedFlow<MediaSpaceUiState>(replay = 1)
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = files
                override val materialArchive: MaterialArchive? = null
                override val mediaSpace = snapshots
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(service) }
                ElymBotTheme(dark = false, reducedMotion = false) {
                    MaterialSpacePage(model, current = true, back = {}, onOpenSessionMessage = { _, _, _ -> true })
                }
            }
        }
        compose.onNodeWithTag("ms_page_root").assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.ms_directory_not_selected)).assertCountEquals(0)
        assertEquals(0, files.rootLists.get())
        assertTrue(snapshots.tryEmit(MediaSpaceUiState("ElymBot", configured = true, available = true)))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_create_button").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, files.rootLists.get())
        compose.onNodeWithContentDescription(text(R.string.elym_search)).performClick()
        compose.onNodeWithTag("ms_search_input").performTextInput("report-")
        compose.onNodeWithTag("ms_search_input").performImeAction()
        compose.onNodeWithTag("ms_node_list").performScrollToNode(hasText("report-15.txt"))
        val row = compose.onNodeWithText("report-15.txt")
        val before = row.fetchSemanticsNode().boundsInRoot.top
        val scans = files.rootLists.get()
        assertTrue(scans > 1)
        row.performClick()
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.onNodeWithTag("ms_search_input").assertTextContains("report-")
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot.top, 1f)
        assertEquals(scans, files.rootLists.get())
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.onNodeWithContentDescription(text(R.string.elym_search)).performClick()
        compose.onNodeWithTag("ms_search_input").performTextInput("report-")
        compose.waitUntil(5_000) { files.rootLists.get() > scans }
    }

    @Test
    fun createDuplicateConflictUncertainAndThreeViewConsistency() {
        val fakeFiles = InMemoryMaterialFiles(configured = true)
        val fakeArchive = FakeMaterialArchive()
        val mediaState = MutableStateFlow(MediaSpaceUiState("ElymBot", configured = true, available = true))

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = fakeFiles
                override val materialArchive: MaterialArchive = fakeArchive
                override val mediaSpace = mediaState
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    MaterialSpacePage(
                        model = model,
                        current = true,
                        back = {},
                        onOpenSessionMessage = { _, _, _ -> true },
                    )
                }
            }
        }
        compose.waitForIdle()

        // Duplicate name creation must be rejected cleanly without overwriting original
        compose.onNodeWithTag("ms_create_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.ms_create_text_file)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_name_input").performTextInput("plan.md")
        compose.onNode(hasText(text(R.string.ms_confirm)) and button).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.ms_err_duplicate_name)).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.waitForIdle()

        // Create a valid new file and verify it appears in Directory AND Type -> Documents
        compose.onNodeWithTag("ms_create_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.ms_create_text_file)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_name_input").performTextInput("trip-notes.md")
        compose.onNode(hasText(text(R.string.ms_confirm)) and button).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("trip-notes.md").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("trip-notes.md").assertIsDisplayed()

        // Visit the session view and return before editing the same document from the type view.
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.onNodeWithText(text(R.string.ms_tab_session)).performClick()
        compose.onNodeWithTag("ms_session_main").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.ms_tab_directory)).performClick()
        compose.onNodeWithText(text(R.string.ms_tab_type)).performClick()
        compose.onNodeWithTag("ms_type_document").performClick()
        compose.onNodeWithText("trip-notes.md").assertIsDisplayed()

        // An external change after opening the editor must preserve both the new source and the draft.
        compose.onNodeWithText("trip-notes.md").performClick()
        compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
        compose.onNodeWithText(text(R.string.ms_edit_content)).performClick()
        compose.onNodeWithTag("ms_text_editor_input").performTextClearance()
        compose.onNodeWithTag("ms_text_editor_input").performTextInput("Unsaved draft")
        compose.runOnIdle {
            fakeFiles.nodes.values.single { it.name == "trip-notes.md" }.bytes = "External change".toByteArray()
        }
        compose.onNode(hasText(text(R.string.elym_save)) and button).performClick()
        compose.onNodeWithText(text(R.string.ms_err_conflict)).assertIsDisplayed()
        assertEquals("External change", fakeFiles.nodes.values.single { it.name == "trip-notes.md" }.bytes.decodeToString())
        compose.onNodeWithTag("ms_text_editor_input").assertTextContains("Unsaved draft")
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.onNode(hasText(text(R.string.elym_cancel)) and button).performClick()
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()

        // Switch to Type tab -> Documents -> must show trip-notes.md
        compose.onNodeWithText(text(R.string.ms_tab_type)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_type_document").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("trip-notes.md").assertIsDisplayed()

        // Trigger Uncertain on modify -> must display uncertain dialog and NOT show saved toast
        fakeFiles.forceNextModifyResult = MaterialResult.Uncertain
        compose.onNodeWithText("trip-notes.md").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.ms_edit_content)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_text_editor_input").performTextClearance()
        compose.onNodeWithTag("ms_text_editor_input").performTextInput("Edited body")
        compose.onNode(hasText(text(R.string.elym_save)) and button).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text(R.string.ms_err_uncertain)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text(R.string.ms_err_uncertain)).assertIsDisplayed()
        compose.onAllNodesWithTag("ms_toast").assertCountEquals(0)
    }

    @Test
    fun anchoredChatHighlightsExactAttachmentAndNeverFakesMissingAnchor() {
        val older = (1..15).map { idx ->
            ChatMessage(
                id = "old-$idx", text = "Older message #$idx", assistant = idx % 2 == 0,
                parts = if (idx == 2) listOf(
                    ChatDisplayPart.Attachment(null, ChatMediaKind.FILE, recordId = "other"),
                    ChatDisplayPart.Attachment(null, ChatMediaKind.FILE, recordId = "att-old-2"),
                ) else emptyList(),
            )
        }
        val recent = (16..30).map { idx ->
            ChatMessage(id = "rec-$idx", text = "Recent message #$idx", assistant = idx % 2 == 0)
        }
        val convFlow = MutableStateFlow(Conversation(messages = older + recent, hasOlderMessages = false))
        val loadOlderCalls = AtomicInteger(0)
        val persona = PersonaCard(id = "p1", name = "Test")

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override fun conversation(sessionId: String) = convFlow
                override val commandNames = flowOf(emptyMap<ChatCommand, String>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override suspend fun loadOlderMessages(sessionId: String) {
                    loadOlderCalls.incrementAndGet()
                    convFlow.value = Conversation(messages = older + recent, hasOlderMessages = false)
                }
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model,
                        persona = persona,
                        id = "main",
                        title = "Main",
                        main = true,
                        personas = listOf(persona),
                        back = {},
                        current = true,
                        onSessions = {},
                        onEdit = {},
                        onDelete = {},
                        onRename = {},
                        anchorMessageId = "old-2",
                        anchorRecordId = "att-old-2",
                        anchorAvailable = true,
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("chat_anchor_highlighted_old-2").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, loadOlderCalls.get())
        compose.onNodeWithTag("chat_anchor_highlighted_old-2").assertIsDisplayed()
        compose.onNodeWithTag("chat_anchor_attachment_att-old-2").assertIsDisplayed()
        compose.onAllNodesWithTag("chat_anchor_attachment_other").assertCountEquals(0)

        // Missing anchor must show not-found banner and never highlight or jump to end
        val missingFlow = MutableStateFlow(Conversation(messages = recent, hasOlderMessages = false))
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override fun conversation(sessionId: String) = missingFlow
                override val commandNames = flowOf(emptyMap<ChatCommand, String>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model,
                        persona = persona,
                        id = "main",
                        title = "Main",
                        main = true,
                        personas = listOf(persona),
                        back = {},
                        current = true,
                        onSessions = {},
                        onEdit = {},
                        onDelete = {},
                        onRename = {},
                        anchorMessageId = "nonexistent-msg",
                        anchorRecordId = null,
                        anchorAvailable = false,
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("chat_anchor_not_found_banner").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("chat_anchor_not_found_banner").assertIsDisplayed()
        compose.onAllNodesWithTag("chat_anchor_highlighted_nonexistent-msg").assertCountEquals(0)
    }

    @Test
    fun englishLocaleResourcesRenderCleanly() {
        val resources = localizedResources(Locale.ENGLISH)
        val fakeFiles = InMemoryMaterialFiles(configured = false)
        val fakeArchive = FakeMaterialArchive()
        val mediaState = MutableStateFlow(MediaSpaceUiState())
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = fakeFiles
                override val materialArchive: MaterialArchive = fakeArchive
                override val mediaSpace = mediaState
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                CompositionLocalProvider(LocalResources provides resources) {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        MaterialSpacePage(
                            model = model,
                            current = true,
                            back = {},
                            onOpenSessionMessage = { _, _, _ -> true },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(resources.getString(R.string.media_space_title)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.ms_tab_directory)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.ms_tab_session)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.ms_tab_type)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.ms_select_directory)).assertIsDisplayed()
    }

    @Test
    fun toolPermissionsShowsAskLevelForMaterialWriteToolsAndFileOperationPromptHandlesApproveAndReject() {
        val savedPermissions = MutableStateFlow<Map<ToolPermissionKey, ToolPermissionLevel>>(emptyMap())
        val catalogFlow = MutableStateFlow(AppToolPermissionMatrix.builtInCatalog())
        val confirmQueue = MutableStateFlow(
            listOf(
                FileOperationConfirmation(
                    id = "op-1",
                    sessionId = "main",
                    operation = MaterialOperation.DELETE,
                    sourcePath = "notes/draft.md",
                    destinationPath = null,
                    contentPreview = null,
                    contentTruncated = false,
                    expiresAtEpochMillis = System.currentTimeMillis() + 60_000L,
                ),
            ),
        )
        val decisions = CopyOnWriteArrayList<Pair<String, Boolean>>()

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val fileOperationConfirmations = confirmQueue
                override suspend fun confirmFileOperation(id: String, approved: Boolean): PlatformUiActionResult {
                    decisions += id to approved
                    confirmQueue.value = confirmQueue.value.filterNot { it.id == id }
                    return PlatformUiActionResult.Completed
                }
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ToolPermissionsPage(
                        catalogFlow = catalogFlow,
                        settingsFlow = savedPermissions,
                        save = { key, level -> savedPermissions.value = savedPermissions.value + (key to level) },
                        back = {},
                        installed = emptySet(),
                        initial = PermissionTarget.Main,
                        model = model,
                        sessionId = "main",
                        current = true,
                    )
                    FileOperationPrompt(model, "main")
                }
            }
        }
        compose.waitForIdle()

        // FileOperationPrompt shows operation details and records rejection cleanly on Cancel
        compose.onNodeWithText(text(R.string.ms_op_confirm_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.ms_op_source, "notes/draft.md")).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_cancel)) and button).performClick()
        compose.waitUntil(5_000) { decisions.isNotEmpty() }
        assertEquals(listOf("op-1" to false), decisions.toList())

        // Material write tool defaults to ASK ("每次询问") and opens 3-way selector
        compose.onNodeWithText(text(R.string.ms_tool_modify)).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.tp_choice, text(R.string.tp_main), text(R.string.ms_perm_ask))).assertIsSelected()
        compose.onNodeWithContentDescription(text(R.string.tp_choice, text(R.string.tp_main), text(R.string.ms_perm_allow))).performClick()
        compose.waitForIdle()
        assertEquals(
            ToolPermissionLevel.ALLOW,
            savedPermissions.value[ToolPermissionKey("core.material_modify", ToolPermissionSource.APP_MAIN)],
        )

        // Second file operation confirmation records approval cleanly
        confirmQueue.value = listOf(
            FileOperationConfirmation(
                id = "op-2",
                sessionId = "main",
                operation = MaterialOperation.MODIFY,
                sourcePath = "工作区/plan.md",
                destinationPath = null,
                contentPreview = "updated content",
                contentTruncated = true,
                expiresAtEpochMillis = System.currentTimeMillis() + 60_000L,
            ),
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("updated content").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(text(R.string.ms_op_confirm_action)) and button).performClick()
        compose.waitUntil(5_000) { decisions.size == 2 }
        assertEquals(listOf("op-1" to false, "op-2" to true), decisions.toList())
    }

    @Test
    fun markdownRendersFormattedByDefaultAndPreservesRawSourceAcrossEditCancelSaveAndConflict() {
        val rawMarkdown = """
            # Release Plan

            Summary with **bold text** and `codeToken()`.

            - First milestone
            > Important note

            <script>literal()</script>
        """.trimIndent()
        val fakeFiles = InMemoryMaterialFiles(configured = true).apply {
            nodes["doc-md"] = InMemoryMaterialFiles.Node(
                id = "doc-md",
                parentId = "root-0",
                name = "guide.md",
                mimeType = "text/markdown",
                category = MaterialCategory.USER_FILE,
                bytes = rawMarkdown.toByteArray(Charsets.UTF_8),
            )
            nodes["doc-txt"] = InMemoryMaterialFiles.Node(
                id = "doc-txt",
                parentId = "root-0",
                name = "plain.txt",
                mimeType = "text/plain",
                category = MaterialCategory.USER_FILE,
                bytes = "# Raw Plain Line".toByteArray(Charsets.UTF_8),
            )
        }
        val fakeArchive = FakeMaterialArchive()
        val mediaState = MutableStateFlow(MediaSpaceUiState("ElymBot", configured = true, available = true))

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = fakeFiles
                override val materialArchive: MaterialArchive = fakeArchive
                override val mediaSpace = mediaState
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    MaterialSpacePage(
                        model = model,
                        current = true,
                        back = {},
                        onOpenSessionMessage = { _, _, _ -> true },
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_create_button").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_home_list").performScrollToNode(hasText("guide.md"))

        // Open Markdown file -> rendered by default with formatted blocks and safe literal HTML
        compose.onNodeWithText("guide.md").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Release Plan").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_markdown_preview").assertIsDisplayed()
        compose.onNodeWithText("Release Plan").assertIsDisplayed()
        compose.onNodeWithText("First milestone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Important note").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("<script>literal()</script>").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("# Release Plan").assertCountEquals(0)

        // Switching to edit preserves raw Markdown; Cancel keeps original rendered preview intact
        compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
        compose.onNodeWithText(text(R.string.ms_edit_content)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_text_editor_input").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_text_editor_input").assertTextContains("# Release Plan", substring = true)
        compose.onNodeWithTag("ms_text_editor_input").assertTextContains("**bold text**", substring = true)
        compose.onNodeWithTag("ms_text_editor_input").performTextClearance()
        compose.onNodeWithTag("ms_text_editor_input").performTextInput("# Discarded Title")
        compose.onNode(hasText(text(R.string.elym_cancel)) and button).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Release Plan").assertIsDisplayed()
        assertEquals(rawMarkdown, fakeFiles.nodes["doc-md"]?.bytes?.decodeToString())

        // Saving updated raw Markdown updates rendered preview consistently
        val updatedMarkdown = "# Updated Plan\n\n- Shipped item"
        compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
        compose.onNodeWithText(text(R.string.ms_edit_content)).performClick()
        compose.onNodeWithTag("ms_text_editor_input").performTextClearance()
        compose.onNodeWithTag("ms_text_editor_input").performTextInput(updatedMarkdown)
        compose.onNode(hasText(text(R.string.elym_save)) and button).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Updated Plan").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Updated Plan").assertIsDisplayed()
        compose.onNodeWithText("Shipped item").assertIsDisplayed()
        assertEquals(updatedMarkdown, fakeFiles.nodes["doc-md"]?.bytes?.decodeToString())

        // External conflict preserves both external content and raw Markdown draft
        compose.onNodeWithContentDescription(text(R.string.ms_more_actions)).performClick()
        compose.onNodeWithText(text(R.string.ms_edit_content)).performClick()
        compose.onNodeWithTag("ms_text_editor_input").performTextClearance()
        compose.onNodeWithTag("ms_text_editor_input").performTextInput("# Conflicting Draft")
        compose.runOnIdle {
            fakeFiles.nodes["doc-md"]?.bytes = "# External Edit".toByteArray(Charsets.UTF_8)
        }
        compose.onNode(hasText(text(R.string.elym_save)) and button).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text(R.string.ms_err_conflict)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("# External Edit", fakeFiles.nodes["doc-md"]?.bytes?.decodeToString())
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.onNodeWithTag("ms_text_editor_input").assertTextContains("# Conflicting Draft")
        compose.onNode(hasText(text(R.string.elym_cancel)) and button).performClick()

        // Plain TXT must remain unrendered raw text
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_home_list").performScrollToNode(hasText("plain.txt"))
        compose.onNodeWithText("plain.txt").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("# Raw Plain Line").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("# Raw Plain Line").assertIsDisplayed()
        compose.onAllNodesWithTag("ms_markdown_preview").assertCountEquals(0)
    }

    @Test
    fun videoExternalOpenUsesReadOnlyActionViewAndHandlesErrorsAndReturnPosition() {
        val expectedAuthority = "${compose.activity.packageName}.materials"
        val chooserTitle = text(R.string.ms_video_open_chooser_title)

        // Direct guard checks: reject file://, SAF tree URI, wrong authority, and non-video MIME
        assertNull(
            buildMaterialVideoViewIntent(
                MaterialShare(Uri.parse("file:///sdcard/Movies/demo.mp4"), "demo.mp4", "video/mp4"),
                chooserTitle,
                expectedAuthority,
            ),
        )
        assertNull(
            buildMaterialVideoViewIntent(
                MaterialShare(
                    Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AElymBot"),
                    "demo.mp4",
                    "video/mp4",
                ),
                chooserTitle,
                expectedAuthority,
            ),
        )
        assertNull(
            buildMaterialVideoViewIntent(
                MaterialShare(
                    Uri.parse("content://other.authority.materials/material-shares/demo.mp4"),
                    "demo.mp4",
                    "video/mp4",
                ),
                chooserTitle,
                expectedAuthority,
            ),
        )
        assertNull(
            buildMaterialVideoViewIntent(
                MaterialShare(
                    Uri.parse("content://$expectedAuthority/material-shares/notes.txt"),
                    "notes.txt",
                    "text/plain",
                ),
                chooserTitle,
                expectedAuthority,
            ),
        )

        val fakeFiles = InMemoryMaterialFiles(configured = true, shareAuthority = expectedAuthority).apply {
            nodes["vid-1"] = InMemoryMaterialFiles.Node(
                id = "vid-1",
                parentId = "root-0",
                name = "demo.mp4",
                mimeType = "video/mp4",
                category = MaterialCategory.USER_FILE,
                bytes = byteArrayOf(0, 0, 0, 24),
            )
        }
        val attVideo = MaterialArchiveItem(
            key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-vid", "m1"),
            label = "clip.webm",
            mimeType = "video/webm",
            modifiedEpochMillis = 5000L,
            size = 4096L,
            availability = MaterialAvailability.AVAILABLE,
        )
        val attVideoLost = MaterialArchiveItem(
            key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-vid-lost", "m3"),
            label = "gone.mp4",
            mimeType = "video/mp4",
            modifiedEpochMillis = 6000L,
            size = 2048L,
            availability = MaterialAvailability.UNAVAILABLE,
        )
        val fakeArchive = FakeMaterialArchive(shareAuthority = expectedAuthority).apply {
            extraAttachments += attVideo
            extraAttachments += attVideoLost
        }
        val mediaState = MutableStateFlow(MediaSpaceUiState("ElymBot", configured = true, available = true))
        val launchedViews = CopyOnWriteArrayList<Intent>()
        val launchedShares = CopyOnWriteArrayList<Intent>()
        var allowViewLaunch = true

        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val fakeService = object : ElymBotUiService by origin {
                override val materialFiles: MaterialFiles = fakeFiles
                override val materialArchive: MaterialArchive = fakeArchive
                override val mediaSpace = mediaState
            }
            activity.setContent {
                val model = remember { ElymBotViewModel(fakeService) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    MaterialSpacePage(
                        model = model,
                        current = true,
                        back = {},
                        onOpenSessionMessage = { _, _, _ -> true },
                        onLaunchShare = { intent ->
                            launchedShares += intent
                            true
                        },
                        onLaunchView = { intent ->
                            if (!allowViewLaunch) {
                                false
                            } else {
                                launchedViews += intent
                                true
                            }
                        },
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_create_button").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_home_list").performScrollToNode(hasText("demo.mp4"))

        assertTrue(launchedViews.isEmpty())
        compose.onNodeWithText("demo.mp4").performClick()
        compose.waitUntil(5_000) { launchedViews.size == 1 }
        val ordinaryChooser = launchedViews.last()
        assertEquals(Intent.ACTION_CHOOSER, ordinaryChooser.action)
        assertTrue((ordinaryChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(0, ordinaryChooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(0, ordinaryChooser.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        @Suppress("DEPRECATION")
        val ordinaryView = ordinaryChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(ordinaryView)
        assertEquals(Intent.ACTION_VIEW, ordinaryView?.action)
        assertEquals("video/mp4", ordinaryView?.type)
        assertEquals("content", ordinaryView?.data?.scheme)
        assertEquals(expectedAuthority, ordinaryView?.data?.authority)
        assertTrue(((ordinaryView?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(0, (ordinaryView?.flags ?: 0) and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertNotNull(ordinaryView?.clipData)
        assertTrue(launchedShares.isEmpty())
        // Returning from the chooser keeps the list visible. Details are an independent action.
        val fileMenu = hasContentDescription(text(R.string.ms_more_actions)) and hasAnyAncestor(hasText("demo.mp4"))
        compose.onNodeWithTag("ms_home_list").performScrollToNode(fileMenu)
        compose.onNode(fileMenu).assertIsDisplayed()
        compose.onAllNodesWithTag("ms_video_open_external").assertCountEquals(0)
        compose.onAllNodesWithTag("ms_toast").assertCountEquals(0)
        compose.onNode(fileMenu).performClick()
        compose.onNodeWithText(text(R.string.ms_video_details)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_video_open_external").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_footer_share").assertIsDisplayed()
        compose.onNodeWithTag("ms_footer_save_as").assertIsDisplayed()
        assertEquals(1, launchedViews.size)

        // No player app available shows clear error without crashing or leaving preview
        allowViewLaunch = false
        compose.onNodeWithTag("ms_video_open_external").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text(R.string.ms_err_video_open_unavailable)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.onNodeWithTag("ms_video_open_external").assertIsDisplayed()

        // Revoked root blocks external open and reports directory unavailable
        allowViewLaunch = true
        fakeFiles.configured = false
        compose.onNodeWithTag("ms_video_open_external").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text(R.string.ms_err_no_directory)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, launchedViews.size)
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()

        // Navigate back to Session -> available session video attachment launches ACTION_VIEW + keeps original message links
        fakeFiles.configured = true
        compose.onNodeWithTag("ms_home_list").performScrollToIndex(0)
        compose.onNodeWithText(text(R.string.ms_tab_session)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_session_main").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_session_detail_list").performScrollToNode(hasTestTag("ms_attachment_att-vid"))
        compose.onNodeWithTag("ms_attachment_att-vid").performClick()
        compose.waitUntil(5_000) { launchedViews.size == 2 }
        val archiveChooser = launchedViews.last()
        @Suppress("DEPRECATION")
        val archiveView = archiveChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_VIEW, archiveView?.action)
        assertEquals("video/webm", archiveView?.type)
        assertEquals("content", archiveView?.data?.scheme)
        assertEquals(expectedAuthority, archiveView?.data?.authority)
        assertTrue(((archiveView?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(0, (archiveView?.flags ?: 0) and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

        compose.onNodeWithTag("ms_attachment_att-vid").assertIsDisplayed()
        compose.onNode(
            hasContentDescription(text(R.string.ms_more_actions)) and hasAnyAncestor(hasTestTag("ms_attachment_att-vid")),
        ).performClick()
        compose.onNodeWithText(text(R.string.ms_video_details)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_video_open_external").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ms_view_original_message_row").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ms_open_original_session_row").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ms_footer_share").assertIsDisplayed()
        assertEquals(2, launchedViews.size)

        // Attachment becoming unavailable right before open blocks launch and updates UI state
        fakeArchive.extraAvailabilityOverrides["att-vid"] = MaterialAvailability.UNAVAILABLE
        compose.onNodeWithTag("ms_video_open_external").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text(R.string.ms_err_unavailable)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, launchedViews.size)
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.onNodeWithTag("ms_original_unavailable_card").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithTag("ms_video_open_external").assertCountEquals(0)
        compose.onAllNodesWithTag("ms_footer_share").assertCountEquals(0)
        compose.onNodeWithTag("ms_view_original_message_row").performScrollTo().assertIsDisplayed()

        // Unavailable session video attachment hides external open & share while preserving original message link
        compose.onNodeWithContentDescription(text(R.string.elym_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ms_session_detail_list").performScrollToNode(hasTestTag("ms_attachment_att-vid-lost"))
        compose.onNodeWithTag("ms_attachment_att-vid-lost").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("ms_original_unavailable_card").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithTag("ms_video_open_external").assertCountEquals(0)
        compose.onAllNodesWithTag("ms_footer_share").assertCountEquals(0)
        compose.onNodeWithTag("ms_view_original_message_row").performScrollTo().assertIsDisplayed()
    }
}
