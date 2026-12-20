package com.elymbot.core.contract

import kotlinx.coroutines.flow.StateFlow

/** Optional identity obtained from the platform's authenticated pairing response. */
interface PlatformAuthenticatedPeerProvider {
    /** The peer paired with the currently connected account, or null while disconnected. */
    val authenticatedPeerId: StateFlow<String?>
}

/** Optional interactive verification required by a platform's pairing protocol. */
interface PlatformLoginVerificationHandle {
    /** True only while the current pairing attempt awaits a verification code. */
    val verificationRequired: StateFlow<Boolean>

    /** Submit a code for the current attempt. Codes must remain transient and private. */
    suspend fun submitVerificationCode(code: String)
}

/** Optional delivery using the exact inbound message's protocol context without requiring a native quote. */
interface PlatformContextReplyHandle {
    /** Reject when the specified message's context is unavailable. Never substitute another message's context. */
    suspend fun sendWithContext(request: PlatformOutboundMessage, contextMessageId: String): PlatformDeliveryResult
}
