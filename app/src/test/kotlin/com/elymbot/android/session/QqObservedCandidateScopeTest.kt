package com.elymbot.android.session

import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqObservedCandidateScopeTest {
    private val identity = ToolInstallationIdentity("qq", "instance-1")

    @Test
    fun onlyActiveConnectedMatchingInstallationAndAccountPass() {
        assertTrue(
            isCurrentQqObservedCandidateScope(
                identity = identity,
                expectedPluginId = "qq",
                installationIsActive = true,
                runtimePlatformId = "qq",
                runtimeState = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account-1"),
                accountId = "account-1",
            ),
        )
    }

    @Test
    fun staleAccountDisconnectedOrReplacedInstallationIsRejected() {
        val connected = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account-1")

        assertFalse(isCurrent(identity, connected, accountId = "account-2"))
        assertFalse(
            isCurrent(
                identity,
                connected.copy(phase = PlatformRuntimePhase.CONNECTING),
                accountId = "account-1",
            ),
        )
        assertFalse(isCurrent(identity, connected, active = false, accountId = "account-1"))
        assertFalse(isCurrent(identity, connected, platformId = "other", accountId = "account-1"))
        assertFalse(isCurrent(identity.copy(instanceId = "old-instance"), connected, accountId = "account-1", active = false))
    }

    private fun isCurrent(
        identity: ToolInstallationIdentity,
        state: PlatformRuntimeState,
        platformId: String = "qq",
        active: Boolean = true,
        accountId: String,
    ): Boolean = isCurrentQqObservedCandidateScope(
        identity = identity,
        expectedPluginId = "qq",
        installationIsActive = active,
        runtimePlatformId = platformId,
        runtimeState = state,
        accountId = accountId,
    )
}
