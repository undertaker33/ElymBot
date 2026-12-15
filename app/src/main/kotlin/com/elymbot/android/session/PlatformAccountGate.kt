package com.elymbot.android.session

import com.elymbot.core.contract.PlatformRuntimePhase

/** Decision for comparing a captured QQ route to the account currently reported by its handle. */
internal enum class PlatformAccountGate {
    MATCH,
    WAITING_FOR_ACCOUNT,
    ACCOUNT_CHANGED,
}

internal fun platformAccountGate(activeAccountId: String?, expectedAccountId: String): PlatformAccountGate {
    val activeAccount = activeAccountId?.trim().orEmpty()
    if (activeAccount.isEmpty()) return PlatformAccountGate.WAITING_FOR_ACCOUNT
    return if (activeAccount == expectedAccountId) PlatformAccountGate.MATCH else PlatformAccountGate.ACCOUNT_CHANGED
}

/** A matching account is usable for history only after the platform connects. */
internal fun platformHistoryRestoreGate(
    phase: PlatformRuntimePhase,
    activeAccountId: String?,
    expectedAccountId: String,
): PlatformAccountGate = when (val account = platformAccountGate(activeAccountId, expectedAccountId)) {
    PlatformAccountGate.ACCOUNT_CHANGED -> account
    PlatformAccountGate.WAITING_FOR_ACCOUNT -> account
    PlatformAccountGate.MATCH -> if (phase == PlatformRuntimePhase.CONNECTED) account else PlatformAccountGate.WAITING_FOR_ACCOUNT
}
