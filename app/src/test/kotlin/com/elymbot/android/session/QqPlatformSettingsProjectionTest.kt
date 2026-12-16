package com.elymbot.android.session

import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.android.data.PlatformOwnerBindingEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class QqPlatformSettingsProjectionTest {
    @Test
    fun hostProjectsIndependentAutoLoginChangesAndOptionalLegacyCapability() = runBlocking {
        val identity = ToolInstallationIdentity("qq", "installation-1")
        val settings = MutableStateFlow(QqPlatformSettingsSnapshot(3, QqPlatformSettings()))
        val autoLogin = MutableStateFlow(QqAutoLoginSettingsSnapshot(1, true))
        val runtime = flowOf(PlatformRuntimeState(PlatformRuntimePhase.STOPPED))
        val host = projectQqPlatformSettings(identity, true, emptyList(), runtime, settings, flowOf(null), autoLogin)
        assertEquals(QqAutoLoginSettingsSnapshot(1, true), host.first().autoLoginSettings?.snapshot)
        autoLogin.value = QqAutoLoginSettingsSnapshot(2, false)
        val updated = host.first()
        assertEquals(identity, updated.autoLoginSettings?.installationIdentity)
        assertEquals(autoLogin.value, updated.autoLoginSettings?.snapshot)
        assertEquals(settings.value, updated.snapshot)
        assertNull(projectQqPlatformSettings(identity, true, emptyList(), runtime, settings, flowOf(null), flowOf(null))
            .first().autoLoginSettings)
    }

    @Test
    fun projectsOnlyTheVerifiedAccountOfTheSameInstallation() = runBlocking {
        val identity = ToolInstallationIdentity("qq", "installation-1")
        val runtime = MutableStateFlow(PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "a"))
        val owners = listOf(
            PlatformOwnerBindingEntity("qq", "installation-1", "qq", "a", "private:x", "x", updatedAtEpochMillis = 2),
            PlatformOwnerBindingEntity("qq", "other-installation", "qq", "b", "private:z", "z", updatedAtEpochMillis = 1),
        )
        val host = projectQqPlatformSettings(identity, true, owners, runtime,
            flowOf(QqPlatformSettingsSnapshot(1, QqPlatformSettings())), flowOf(null), flowOf(null))
        assertEquals("x", host.first().ownerBinding?.userId)
        runtime.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "b")
        assertNull(host.first().ownerBinding)
        runtime.value = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
        assertNull(host.first().ownerBinding)
    }

    @Test
    fun automaticGrantsCannotAuthorizeAnotherInstallationOrAccount() {
        val identity = ToolInstallationIdentity("qq", "current")
        val old = PlatformOwnerBindingEntity(
            "qq", "old", "qq", "a", "private:x", "x",
            autoGrantedPrivatePermission = true, updatedAtEpochMillis = 1,
        )
        assertTrue(hasStaleAutomaticOwnerGrant(listOf(old), identity, "a", "x", "private:x", true))
        assertFalse(hasStaleAutomaticOwnerGrant(listOf(old), identity, "b", "x", "private:x", true))
        assertTrue(hasStaleAutomaticOwnerGrant(listOf(old), identity, "b", "x", "private:x", false))
        val confirmed = old.copy(installationInstanceId = "current", updatedAtEpochMillis = 2)
        assertFalse(hasStaleAutomaticOwnerGrant(listOf(old, confirmed), identity, "a", "x", "private:x", true))
        assertTrue(hasStaleAutomaticOwnerGrant(listOf(confirmed.copy(ownerBound = false)), identity, "a", "x", "private:x", true))
    }
}
