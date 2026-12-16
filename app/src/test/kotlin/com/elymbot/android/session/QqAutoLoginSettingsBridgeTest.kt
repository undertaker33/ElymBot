package com.elymbot.android.session

import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.QqPlatformAutoLoginSettingsUiState
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.core.contract.QqAutoLoginSettingsRejection
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqAutoLoginSettingsBridgeTest {
    @Test
    fun mapsSavedConflictAndUnavailableResults() {
        assertEquals(
            PlatformUiActionResult.Completed,
            QqAutoLoginSettingsUpdateResult.Saved(QqAutoLoginSettingsSnapshot(revision = 5, enabled = false))
                .toPlatformUiActionResult(),
        )
        assertEquals(
            PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict),
            QqAutoLoginSettingsUpdateResult.Conflict(QqAutoLoginSettingsSnapshot(revision = 6, enabled = true))
                .toPlatformUiActionResult(),
        )
        assertEquals(
            PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable),
            QqAutoLoginSettingsUpdateResult.Rejected(QqAutoLoginSettingsRejection.STORE_UNAVAILABLE)
                .toPlatformUiActionResult(),
        )
    }

    @Test
    fun uiProjectionCarriesTheTypedInstallGenerationAndIndependentRevision() {
        val identity = ToolInstallationIdentity("qq", "install-generation-2")
        val snapshot = QqAutoLoginSettingsSnapshot(revision = 9, enabled = false)
        val projection = QqPlatformAutoLoginSettingsUiState(identity, snapshot)

        assertEquals(identity, projection.installationIdentity)
        assertEquals(snapshot, projection.snapshot)
        assertNull(QqPlatformSettingsUiState(available = true).autoLoginSettings)
    }
}
