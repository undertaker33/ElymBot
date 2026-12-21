package com.elymbot.android.session

import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoppedOwnerProjectionTest {
    @Test
    fun projectionRequiresTheExactStoppedAccountAndInstallation() {
        val installation = ToolInstallationIdentity("telegram", "install-1")
        val binding = PlatformOwnerBindingEntity("telegram", "install-1", "telegram", "bot-1", "", "owner",
            ownerBound = true, updatedAtEpochMillis = 1)
        assertEquals(PlatformOwnerIdentity(installation, "bot-1", "owner"),
            binding.stoppedOwnerProjection(installation, "bot-1", "telegram"))
        assertNull(binding.stoppedOwnerProjection(installation, null, "telegram"))
        assertNull(binding.stoppedOwnerProjection(installation, "bot-2", "telegram"))
        assertNull(binding.stoppedOwnerProjection(ToolInstallationIdentity("telegram", "install-2"), "bot-1", "telegram"))
        assertNull(binding.copy(ownerBound = false).stoppedOwnerProjection(installation, "bot-1", "telegram"))
        assertNull(binding.stoppedOwnerProjection(installation, "bot-1", "other"))
    }
}
