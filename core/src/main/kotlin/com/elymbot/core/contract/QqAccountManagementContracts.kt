package com.elymbot.core.contract

import kotlinx.coroutines.flow.StateFlow

/** Optional capability for a QQ plugin. Records contain no login credentials. */
interface QqAccountManagementHandle : PluginHandle {
    val accountDirectory: StateFlow<QqAccountDirectorySnapshot>

    /** Select one locally recorded account, using QR login if it is no longer valid. */
    suspend fun switchAccount(recordId: String, expectedRevision: Long): QqAccountActionResult

    /** Start the explicit QR flow for adding an account. */
    suspend fun addAccountByQr(expectedRevision: Long): QqAccountActionResult

    /** Remove only a local record. A currently active account must first be signed out. */
    suspend fun removeAccountRecord(recordId: String, expectedRevision: Long): QqAccountActionResult
}

data class QqAccountDirectorySnapshot(
    val revision: Long,
    val accounts: List<QqAccountRecord>,
    val activeAccountId: String?,
)

data class QqAccountRecord(val recordId: String, val accountId: String)

sealed interface QqAccountActionResult {
    data object Accepted : QqAccountActionResult
    data object Conflict : QqAccountActionResult
    data object Rejected : QqAccountActionResult
}
