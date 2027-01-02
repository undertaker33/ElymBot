package com.elymbot.android.session

import com.elymbot.android.data.MaterialAction
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.ui.FileOperationConfirmation
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** One-use UI decisions bound to an immutable operation. The caller revalidates authority and identity. */
internal class FileOperationApprovalQueue(
    private val timeoutMillis: Long = 120_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Pending(val confirmation: FileOperationConfirmation, val decision: CompletableDeferred<Boolean>)
    private val pending = ConcurrentHashMap<String, Pending>()
    private val mutableConfirmations = MutableStateFlow<List<FileOperationConfirmation>>(emptyList())
    val confirmations: StateFlow<List<FileOperationConfirmation>> = mutableConfirmations.asStateFlow()

    suspend fun request(sessionId: String, action: MaterialAction, content: String?): Boolean {
        if (action.operation !in setOf(MaterialOperation.MODIFY, MaterialOperation.MOVE, MaterialOperation.RENAME, MaterialOperation.DELETE)) return false
        fun path(parts: List<String>) = "/" + parts.joinToString("/")
        val destination = when (action.operation) {
            MaterialOperation.MOVE -> action.destination?.let { path(it.path + action.source.name) }
            MaterialOperation.RENAME -> action.name?.let { path(action.source.path.dropLast(1) + it) }
            else -> null
        }
        if ((action.operation == MaterialOperation.MOVE || action.operation == MaterialOperation.RENAME) && destination == null) return false
        val preview = content?.let { value ->
            val end = minOf(1000, value.length).let { if (it < value.length && value[it].isLowSurrogate()) it - 1 else it }
            value.substring(0, end)
        }
        val confirmation = FileOperationConfirmation(UUID.randomUUID().toString(), sessionId, action.operation,
            path(action.source.path), destination, preview, (content?.length ?: 0) > (preview?.length ?: 0), now() + timeoutMillis)
        val decision = CompletableDeferred<Boolean>()
        pending[confirmation.id] = Pending(confirmation, decision)
        mutableConfirmations.update { it + confirmation }
        return try {
            withTimeoutOrNull(timeoutMillis) { decision.await() } == true
        } finally {
            pending.remove(confirmation.id)
            mutableConfirmations.update { list -> list.filterNot { it.id == confirmation.id } }
            decision.cancel()
        }
    }

    fun complete(id: String, approved: Boolean): Boolean {
        val item = pending.remove(id) ?: return false
        mutableConfirmations.update { list -> list.filterNot { it.id == id } }
        if (now() >= item.confirmation.expiresAtEpochMillis) {
            item.decision.complete(false)
            return false
        }
        return item.decision.complete(approved)
    }
}
