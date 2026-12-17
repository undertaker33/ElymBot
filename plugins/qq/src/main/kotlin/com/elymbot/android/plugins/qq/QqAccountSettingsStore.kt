package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Projects policy only for the verified account; the login switch remains global. */
internal class QqAccountSettingsStore(
    private val directory: File,
    private val trustedLegacyAccount: String?,
) : QqPolicyStore {
    private val global = QqPlatformSettingsStore(directory)
    private val mutex = Mutex()
    private val gate = Any()
    private val marker = File(directory, "qq-account-policy-migration-v1")
    private val initialRevision = readRevisionBase()
    private var revisionReserved = false
    private var migrated = false
    private var active: Prepared? = null
    private val mutableSettings = MutableStateFlow(QqPlatformSettingsSnapshot(initialRevision ?: 0, QqPlatformSettings()))
    private val mutableCommands = MutableStateFlow(QqPlatformCommandSettingsSnapshot(initialRevision ?: 0, QqPlatformCommandSettings()))
    override val settings = mutableSettings.asStateFlow()
    override val commandSettings = mutableCommands.asStateFlow()
    val autoLoginSettings = global.autoLoginSettings

    data class Prepared(val accountId: String, val store: QqPlatformSettingsStore)

    suspend fun ensureMigrated(): Boolean = withContext(Dispatchers.IO) { mutex.withLock { migrate() } }

    suspend fun prepareAccount(accountId: String): Prepared? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!QqSavedLoginAccount.isValid(accountId) || !migrate()) return@withLock null
            synchronized(gate) { active?.takeIf { it.accountId == accountId } }?.let { return@withLock it }
            val file = accountFile(accountId)
            if (Files.isSymbolicLink(file.toPath())) return@withLock null
            Prepared(accountId, QqPlatformSettingsStore(directory, file.name))
        }
    }

    fun activate(prepared: Prepared) = synchronized(gate) {
        if (active === prepared) return@synchronized
        active = prepared
        mutableSettings.value = prepared.store.settings.value.copy(revision = mutableSettings.value.revision + 1)
        mutableCommands.value = prepared.store.commandSettings.value.copy(revision = mutableCommands.value.revision + 1)
    }

    fun deactivate() = synchronized(gate) {
        if (active == null) return@synchronized
        active = null
        mutableSettings.value = QqPlatformSettingsSnapshot(mutableSettings.value.revision + 1, QqPlatformSettings())
        mutableCommands.value = QqPlatformCommandSettingsSnapshot(mutableCommands.value.revision + 1, QqPlatformCommandSettings())
    }

    override suspend fun updateSettings(expectedRevision: Long, settings: QqPlatformSettings): QqPlatformSettingsUpdateResult =
        mutex.withLock {
            val current = synchronized(gate) {
                if (expectedRevision != mutableSettings.value.revision) return@withLock QqPlatformSettingsUpdateResult.Conflict(mutableSettings.value)
                active ?: return@withLock QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.STORE_UNAVAILABLE)
            }
            val result = current.store.updateSettings(current.store.settings.value.revision, settings)
            synchronized(gate) {
                if (active !== current) return@withLock QqPlatformSettingsUpdateResult.Conflict(mutableSettings.value)
                if (result is QqPlatformSettingsUpdateResult.Saved) {
                    val projected = result.snapshot.copy(revision = mutableSettings.value.revision + 1)
                    mutableSettings.value = projected
                    QqPlatformSettingsUpdateResult.Saved(projected)
                } else result
            }
        }

    override suspend fun updateCommandSettings(
        expectedRevision: Long,
        settings: QqPlatformCommandSettings,
    ): QqPlatformCommandSettingsUpdateResult =
        mutex.withLock {
            val current = synchronized(gate) {
                if (expectedRevision != mutableCommands.value.revision) {
                    return@withLock QqPlatformCommandSettingsUpdateResult.Conflict(mutableCommands.value)
                }
                active ?: return@withLock QqPlatformCommandSettingsUpdateResult.Rejected
            }
            val result = current.store.updateCommandSettings(current.store.commandSettings.value.revision, settings)
            synchronized(gate) {
                if (active !== current) return@withLock QqPlatformCommandSettingsUpdateResult.Conflict(mutableCommands.value)
                if (result is QqPlatformCommandSettingsUpdateResult.Saved) {
                    val projected = result.snapshot.copy(revision = mutableCommands.value.revision + 1)
                    mutableCommands.value = projected
                    QqPlatformCommandSettingsUpdateResult.Saved(projected)
                } else result
            }
        }

    suspend fun updateAutoLogin(enabled: Boolean, revision: Long): QqAutoLoginSettingsUpdateResult =
        mutex.withLock { global.updateAutoLogin(enabled, revision) }

    private fun accountFile(accountId: String) = File(directory, "qq-settings-$accountId.json")

    /** Runs once before projecting any account or deleting any record. */
    private suspend fun migrate(): Boolean {
        if (!revisionReserved) {
            val base = reserveRevisions() ?: return false
            synchronized(gate) {
                mutableSettings.value = mutableSettings.value.copy(revision = base)
                mutableCommands.value = mutableCommands.value.copy(revision = base)
            }
            revisionReserved = true
        }
        if (migrated) return true
        if (Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            migrated = Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)
            return migrated
        }
        return try {
            val owner = trustedLegacyAccount?.takeIf(QqSavedLoginAccount::isValid)
            if (owner != null) {
                val target = accountFile(owner)
                if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    val temporary = File(directory, ".qq-policy-migration-${UUID.randomUUID()}.json")
                    try {
                        val store = QqPlatformSettingsStore(directory, temporary.name)
                        check(store.updateSettings(store.settings.value.revision, global.settings.value.settings)
                            is QqPlatformSettingsUpdateResult.Saved)
                        check(store.updateCommandSettings(store.commandSettings.value.revision, global.commandSettings.value.settings)
                            is QqPlatformCommandSettingsUpdateResult.Saved)
                        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    } finally {
                        Files.deleteIfExists(temporary.toPath())
                    }
                }
                check(global.updateSettings(global.settings.value.revision, QqPlatformSettings())
                    is QqPlatformSettingsUpdateResult.Saved)
                check(global.updateCommandSettings(global.commandSettings.value.revision, QqPlatformCommandSettings())
                    is QqPlatformCommandSettingsUpdateResult.Saved)
            }
            Files.createFile(marker.toPath())
            migrated = true
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun readRevisionBase(): Long? = try {
        val file = File(directory, "qq-policy-revision")
        val path = file.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && file.length() <= 20)
            file.readText().toLong().also { require(it >= 0) }
        } else 0L
    } catch (_: Exception) {
        null
    }

    /** Reserve a durable range on activation so stale revisions cannot match after a reload. */
    private fun reserveRevisions(): Long? = try {
        val file = File(directory, "qq-policy-revision")
        val path = file.toPath()
        val previous = readRevisionBase() ?: throw IllegalStateException("Invalid revision state")
        val limit = Math.addExact(previous, REVISION_RANGE)
        val temporary = Files.createTempFile(directory.toPath(), ".qq-revision-", ".tmp")
        try {
            Files.write(temporary, limit.toString().toByteArray(Charsets.UTF_8))
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        previous
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val REVISION_RANGE = 1_000_000_000L
    }
}
