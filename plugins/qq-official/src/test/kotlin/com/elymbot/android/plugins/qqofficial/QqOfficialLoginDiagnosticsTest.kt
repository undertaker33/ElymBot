package com.elymbot.android.plugins.qqofficial

import org.junit.Assert.assertEquals
import org.junit.Test

class QqOfficialLoginDiagnosticsTest {
    @Test
    fun disabledDiagnosticsWriteNothing() {
        val written = mutableListOf<String>()
        val diagnostics = QqOfficialLoginDiagnostics(isEnabled = { false }, write = { written += it })

        diagnostics.failure(QqOfficialLoginFailureStage.CURRENT_BOT)

        assertEquals(emptyList<String>(), written)
    }

    @Test
    fun enabledDiagnosticsWritesOneExactFixedStageString() {
        val written = mutableListOf<String>()
        val diagnostics = QqOfficialLoginDiagnostics(isEnabled = { true }, write = { written += it })

        diagnostics.failure(QqOfficialLoginFailureStage.HEARTBEAT_ACK)

        assertEquals(listOf("HEARTBEAT_ACK"), written)
    }

    @Test
    fun everyFailureStageWritesOnlyItsFixedEnumName() {
        val written = mutableListOf<String>()
        val diagnostics = QqOfficialLoginDiagnostics(isEnabled = { true }, write = { written += it })

        QqOfficialLoginFailureStage.entries.forEach(diagnostics::failure)

        assertEquals(
            QqOfficialLoginFailureStage.entries.map { it.name },
            written,
        )
    }
}
