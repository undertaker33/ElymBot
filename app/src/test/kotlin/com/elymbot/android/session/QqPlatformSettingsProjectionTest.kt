package com.elymbot.android.session

import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqPlatformSettingsProjectionTest {
    @Test
    fun hostProjectsIndependentAutoLoginChangesAndOptionalLegacyCapability() = runBlocking {
        val identity = ToolInstallationIdentity("qq", "installation-1")
        val settings = MutableStateFlow(QqPlatformSettingsSnapshot(3, QqPlatformSettings()))
        val autoLogin = MutableStateFlow(QqAutoLoginSettingsSnapshot(1, true))
        val host = projectQqPlatformSettings(identity, true, null, settings, flowOf(null), autoLogin)
        assertEquals(QqAutoLoginSettingsSnapshot(1, true), host.first().autoLoginSettings?.snapshot)
        autoLogin.value = QqAutoLoginSettingsSnapshot(2, false)
        val updated = host.first()
        assertEquals(identity, updated.autoLoginSettings?.installationIdentity)
        assertEquals(autoLogin.value, updated.autoLoginSettings?.snapshot)
        assertEquals(settings.value, updated.snapshot)
        assertNull(projectQqPlatformSettings(identity, true, null, settings, flowOf(null), flowOf(null))
            .first().autoLoginSettings)
    }
}
