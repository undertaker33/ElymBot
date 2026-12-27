package com.elymbot.android.plugins.qqofficial

import android.util.Log

internal enum class QqOfficialLoginFailureStage {
    QR_TASK,
    QR_RESULT,
    QR_PAYLOAD,
    SECRET_DECRYPTION,
    TOKEN_EXCHANGE,
    CURRENT_BOT,
    GATEWAY_REQUEST,
    WSS_CONNECTION,
    READY_IDENTITY,
    RESUME_CONFIRMATION,
    HEARTBEAT_ACK,
    CREDENTIAL_STORE,
    ONLINE_SESSION,
}

internal class QqOfficialLoginDiagnostics(
    private val isEnabled: () -> Boolean = { Log.isLoggable(TAG, Log.DEBUG) },
    private val write: (String) -> Unit = { Log.d(TAG, it) },
) {
    fun failure(stage: QqOfficialLoginFailureStage) {
        try {
            if (isEnabled()) write(stage.name)
        } catch (_: Exception) {
            // Diagnostics must never change authentication or connection results.
        }
    }

    internal companion object {
        const val TAG = "ElymQqAuth"
    }
}
