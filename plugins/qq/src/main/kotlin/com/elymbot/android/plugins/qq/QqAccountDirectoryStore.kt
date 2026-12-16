package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.QqAccountDirectorySnapshot
import com.elymbot.core.contract.QqAccountRecord
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put

/** Local account choices only. NapCat remains responsible for login eligibility. */
internal class QqAccountDirectoryStore(directory: File) {
    private val file = File(directory, "qq-account-directory.json")
    private val legacy = QqSavedLoginAccount(directory)
    private var writable = true
    private var selected: String? = null
    private var manual = false
    private val mutable = MutableStateFlow(QqAccountDirectorySnapshot(0, emptyList(), null))
    val state = mutable.asStateFlow()

    init {
        try {
            if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() <= MAX_BYTES)
                val root = Json.parseToJsonElement(file.readText()).let { it as JsonObject }
                require(root.keys == setOf("revision", "selected", "manual", "accounts"))
                require(!root.getValue("revision").jsonPrimitive.isString && !root.getValue("manual").jsonPrimitive.isString)
                val revision = root.getValue("revision").jsonPrimitive.longOrNull ?: error("Invalid revision")
                require(revision >= 0)
                selected = root.getValue("selected").let {
                    if (it == JsonNull) null else it.jsonPrimitive.takeIf { value -> value.isString }?.contentOrNull
                        ?: error("Invalid selection")
                }
                manual = root.getValue("manual").jsonPrimitive.booleanOrNull ?: error("Invalid mode")
                val records = (root.getValue("accounts") as JsonArray).map { entry ->
                    val item = entry as JsonObject
                    require(item.keys == setOf("recordId", "accountId"))
                    require(item.values.all { it.jsonPrimitive.isString })
                    QqAccountRecord(item.getValue("recordId").jsonPrimitive.content, item.getValue("accountId").jsonPrimitive.content)
                }
                require(records.all { validRecord(it) } && records.map { it.recordId }.distinct().size == records.size &&
                    records.map { it.accountId }.distinct().size == records.size && (selected == null || records.any { it.recordId == selected }))
                mutable.value = QqAccountDirectorySnapshot(revision, records, null)
            } else {
                val old = legacy.read()
                if (old != null) {
                    val record = QqAccountRecord(UUID.randomUUID().toString(), old)
                    check(write(listOf(record), record.recordId, false))
                    runCatching { legacy.clear() }
                }
            }
        } catch (_: Exception) {
            writable = false
            selected = null
            manual = true
        }
    }

    @Synchronized fun selectedAccount(): String? = mutable.value.accounts.find { it.recordId == selected }?.accountId
    @Synchronized fun requiresManual(): Boolean = manual || !writable
    @Synchronized fun isUsable(): Boolean = writable

    @Synchronized fun select(recordId: String?, manualRequired: Boolean): Boolean =
        write(mutable.value.accounts, recordId, manualRequired)

    @Synchronized fun verified(accountId: String): Boolean {
        if (!QqSavedLoginAccount.isValid(accountId)) return false
        val existing = mutable.value.accounts.find { it.accountId == accountId }
        val record = existing ?: QqAccountRecord(UUID.randomUUID().toString(), accountId)
        if (existing != null && selected == existing.recordId && !manual) return true
        return write(if (existing == null) mutable.value.accounts + record else mutable.value.accounts, record.recordId, false)
    }

    @Synchronized fun remove(recordId: String): Boolean {
        if (mutable.value.accounts.none { it.recordId == recordId }) return false
        val removingSelection = recordId == selected
        return write(mutable.value.accounts.filterNot { it.recordId == recordId },
            selected.takeUnless { removingSelection }, manual || removingSelection)
    }

    @Synchronized fun active(accountId: String?) {
        val current = mutable.value
        if (current.activeAccountId != accountId) {
            mutable.value = current.copy(revision = current.revision + 1, activeAccountId = accountId)
        }
    }

    private fun write(records: List<QqAccountRecord>, selection: String?, manualRequired: Boolean): Boolean {
        if (!writable || selection != null && records.none { it.recordId == selection }) return false
        val current = mutable.value
        val revision = current.revision + 1
        val json = buildJsonObject {
            put("revision", revision)
            put("selected", selection?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull)
            put("manual", manualRequired)
            put("accounts", buildJsonArray {
                records.forEach { record ->
                    add(buildJsonObject { put("recordId", record.recordId); put("accountId", record.accountId) })
                }
            })
        }.toString().toByteArray(Charsets.UTF_8)
        if (json.size > MAX_BYTES) return false
        return try {
            val temporary = Files.createTempFile(file.parentFile.toPath(), ".qq-accounts-", ".tmp")
            try {
                Files.write(temporary, json)
                try {
                    Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
            selected = selection
            manual = manualRequired
            mutable.value = QqAccountDirectorySnapshot(revision, records, current.activeAccountId)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun validRecord(record: QqAccountRecord): Boolean =
        runCatching { UUID.fromString(record.recordId).toString() == record.recordId }.getOrDefault(false) &&
            QqSavedLoginAccount.isValid(record.accountId)

    private companion object {
        const val MAX_BYTES = 1024 * 1024L
    }
}
