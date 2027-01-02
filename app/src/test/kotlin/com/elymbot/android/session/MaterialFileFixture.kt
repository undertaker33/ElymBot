package com.elymbot.android.session

import com.elymbot.android.data.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext

/** In-memory provider fixture with the same identity and callback boundaries as MaterialFiles. */
internal class MaterialFileFixture : MaterialFiles {
    private data class Node(val id: String, var parent: String?, var name: String, val directory: Boolean,
        val category: MaterialCategory = MaterialCategory.USER_FILE, val session: String? = null,
        var text: String = "", val mime: String? = null)
    private val nodes = linkedMapOf("root" to Node("root", null, "root", true))
    private var nextId = 0
    var generation = "first"
    var beforeCommit: suspend () -> Unit = {}
    val unreadable = mutableSetOf<String>()
    val effects = mutableListOf<String>()

    private suspend fun canCommit(action: MaterialAction): Boolean {
        beforeCommit()
        return currentCoroutineContext()[MaterialExecutionGuard]?.check?.invoke(action) ?: true
    }

    fun add(name: String, text: String = "", parent: String = "root", directory: Boolean = false,
        category: MaterialCategory = MaterialCategory.USER_FILE, session: String? = null, mime: String? = null): String {
        val id = "node-${++nextId}"
        nodes[id] = Node(id, parent, name, directory, category, session, text, mime)
        return id
    }

    fun text(name: String): String? = nodes.values.firstOrNull { it.name == name }?.text
    fun replace(name: String, value: String) { nodes.values.first { it.name == name }.text = value }
    fun parent(name: String): String? = nodes.values.firstOrNull { it.name == name }?.parent

    private fun chain(node: Node): List<Node> = node.parent?.let { chain(requireNotNull(nodes[it])) + node } ?: listOf(node)
    private fun entry(node: Node, fingerprint: Boolean): MaterialEntry {
        val chain = chain(node)
        val digest = if (node.directory) "dir-${node.id}-${node.name}" else "file-${node.text.hashCode()}-${node.name}"
        return MaterialEntry(MaterialRef(generation, chain.map { it.id }, digest.takeIf { fingerprint }, node.name,
            MATERIAL_FINGERPRINT_LIMIT.takeIf { fingerprint }), chain.drop(1).map { it.name }, node.name,
            if (node.directory) "vnd.android.document/directory" else node.mime ?: "text/plain", node.category, node.session,
            if (node.directory) null else node.text.toByteArray().size.toLong(), null)
    }
    private fun checked(ref: MaterialRef): MaterialEntry? {
        val node = nodes[ref.documentIds.lastOrNull()] ?: return null
        val current = entry(node, true)
        return current.takeIf { ref.rootKey == generation && ref.documentIds == it.ref.documentIds &&
            (ref.fingerprint == null || ref.fingerprint == it.ref.fingerprint) && (ref.observedName == null || ref.observedName == it.name) }
    }
    override suspend fun root(): MaterialResult<MaterialEntry> = MaterialResult.Success(entry(nodes.getValue("root"), true))
    override suspend fun list(parent: MaterialRef): MaterialResult<List<MaterialEntry>> {
        val source = checked(parent) ?: return MaterialResult.Conflict
        if (!source.directory) return MaterialResult.Conflict
        return MaterialResult.Success(nodes.values.filter { it.parent == source.ref.documentIds.last() }.map { entry(it, false) })
    }
    override suspend fun resolve(path: List<String>, maxBytes: Long): MaterialResult<MaterialEntry> {
        var current = nodes.getValue("root")
        for (part in path) current = nodes.values.singleOrNull { it.parent == current.id && it.name == part } ?: return MaterialResult.Unavailable
        return inspect(entry(current, false).ref, maxBytes)
    }
    override suspend fun inspect(ref: MaterialRef, maxBytes: Long): MaterialResult<MaterialEntry> {
        val current = checked(ref) ?: return MaterialResult.Conflict
        return if ((current.size ?: 0) > maxBytes) MaterialResult.TooLarge else MaterialResult.Success(current)
    }
    override suspend fun <T> read(ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
        consume: suspend (InputStream) -> T): MaterialResult<T> {
        val source = checked(ref) ?: return MaterialResult.Conflict
        if (source.name in unreadable) return MaterialResult.Conflict
        if (!authorize(MaterialAction(MaterialOperation.READ, source))) return MaterialResult.Denied
        if (checked(ref) == null) return MaterialResult.Conflict
        val bytes = nodes.getValue(ref.documentIds.last()).text.toByteArray()
        if (bytes.size > maxBytes) return MaterialResult.TooLarge
        return MaterialResult.Success(consume(ByteArrayInputStream(bytes)))
    }
    override suspend fun createDirectory(parent: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<MaterialEntry> =
        create(parent, name, true, authorize, "")
    override suspend fun createFile(parent: MaterialRef, name: String, mimeType: String, maxBytes: Long,
        authorize: suspend (MaterialAction) -> Boolean, write: suspend (OutputStream) -> Unit): MaterialResult<MaterialEntry> {
        val output = ByteArrayOutputStream(); write(output)
        return create(parent, name, false, authorize, output.toString("UTF-8"))
    }
    private suspend fun create(parent: MaterialRef, name: String, directory: Boolean, authorize: suspend (MaterialAction) -> Boolean,
        text: String): MaterialResult<MaterialEntry> {
        val source = checked(parent) ?: return MaterialResult.Conflict
        val id = source.ref.documentIds.last()
        val action = MaterialAction(if (directory) MaterialOperation.CREATE_DIRECTORY else MaterialOperation.CREATE_FILE, source, name = name)
        if (!authorize(action) || !canCommit(action)) return MaterialResult.Denied
        if (checked(parent) == null || nodes.values.any { it.parent == id && it.name == name }) return MaterialResult.Conflict
        val created = add(name, text, id, directory)
        effects += "create:$name"
        return MaterialResult.Success(entry(nodes.getValue(created), true))
    }
    override suspend fun modify(ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean,
        write: suspend (OutputStream) -> Unit): MaterialResult<MaterialEntry> {
        val source = checked(ref) ?: return MaterialResult.Conflict
        val action = MaterialAction(MaterialOperation.MODIFY, source)
        if (!authorize(action) || !canCommit(action)) return MaterialResult.Denied
        if (checked(ref) == null) return MaterialResult.Conflict
        val output = ByteArrayOutputStream(); write(output)
        val node = nodes.getValue(ref.documentIds.last()); node.text = output.toString("UTF-8")
        effects += "modify:${node.name}"
        return MaterialResult.Success(entry(node, true))
    }
    override suspend fun rename(ref: MaterialRef, name: String, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<MaterialEntry> {
        val source = checked(ref) ?: return MaterialResult.Conflict
        val action = MaterialAction(MaterialOperation.RENAME, source, name = name)
        if (!authorize(action) || !canCommit(action)) return MaterialResult.Denied
        if (checked(ref) == null) return MaterialResult.Conflict
        val node = nodes.getValue(ref.documentIds.last()); node.name = name
        effects += "rename:${source.name}"
        return MaterialResult.Success(entry(node, true))
    }
    override suspend fun move(ref: MaterialRef, destination: MaterialRef, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<MaterialEntry> {
        val source = checked(ref) ?: return MaterialResult.Conflict
        val target = checked(destination) ?: return MaterialResult.Conflict
        val action = MaterialAction(MaterialOperation.MOVE, source, target)
        if (!authorize(action) || !canCommit(action)) return MaterialResult.Denied
        if (checked(ref) == null || checked(destination) == null) return MaterialResult.Conflict
        val node = nodes.getValue(ref.documentIds.last()); node.parent = destination.documentIds.last()
        effects += "move:${source.name}"
        return MaterialResult.Success(entry(node, true))
    }
    override suspend fun delete(ref: MaterialRef, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<Unit> {
        val source = checked(ref) ?: return MaterialResult.Conflict
        val action = MaterialAction(MaterialOperation.DELETE, source)
        if (!authorize(action) || !canCommit(action)) return MaterialResult.Denied
        if (checked(ref) == null) return MaterialResult.Conflict
        nodes.remove(ref.documentIds.last()); effects += "delete:${source.name}"
        return MaterialResult.Success(Unit)
    }
    override suspend fun share(ref: MaterialRef, maxBytes: Long, authorize: suspend (MaterialAction) -> Boolean): MaterialResult<MaterialShare> = MaterialResult.Denied
    override suspend fun recoverPending(): MaterialResult<List<MaterialPendingChange>> = MaterialResult.Success(emptyList())
}
