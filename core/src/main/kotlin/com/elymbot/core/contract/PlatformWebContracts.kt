package com.elymbot.core.contract

/**
 * Optional host capability for a verified, active plugin installation. The host binds the
 * provider to that installation and its current authorization. Each session is confined to one
 * HTTPS origin and the installation's isolated browser data. An anonymous session has no access
 * to the authenticated session's cookies or storage.
 */
interface PlatformWebSessionProvider : PlatformRuntimeHost {
    /**
     * Operations are fixed, reviewed script functions shipped in the signed plugin. The host
     * snapshots them at creation. Neither page content nor model input may supply script bodies.
     */
    suspend fun openWebSession(
        origin: String,
        operations: Map<String, String>,
        anonymous: Boolean = false,
    ): PlatformWebSession

    /**
     * Clear the installation's browser data on an explicitly authorized logout. The host also
     * clears it when removing the installation. Closing a session alone preserves login state.
     */
    suspend fun clearWebSessionData(): PlatformWebResult
}

/** A bounded, cancellable session. The host rechecks access before each operation. */
interface PlatformWebSession {
    /** Navigate only within the registered origin. */
    suspend fun navigate(url: String): PlatformWebResult

    /** Invoke a registered operation with JSON data, safely encoded as an argument. */
    suspend fun evaluate(operationId: String, argumentsJson: String): PlatformWebResult

    /** Present the official page to the user for login or verification. No credentials are returned. */
    suspend fun showLogin(url: String): PlatformWebResult

    /** Release session resources. Subsequent operations must be rejected. */
    suspend fun close()
}

sealed interface PlatformWebResult {
    data object Ready : PlatformWebResult
    data class Data(val json: String) : PlatformWebResult
    data class Restricted(val reason: PlatformWebRestriction) : PlatformWebResult
}

enum class PlatformWebRestriction {
    UNAVAILABLE,
    AUTHENTICATION_REQUIRED,
    VERIFICATION_REQUIRED,
    RATE_LIMITED,
    DENIED,
    FAILED,
}
