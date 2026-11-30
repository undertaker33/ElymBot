package com.elymbot.android.runtime.pluginpackage

import com.elymbot.android.ui.AppUpdateCandidate
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.AppUpdateUiStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateInstallCompletionTest {
    @Test
    fun clearsCandidateOnlyWhenInstalledVersionReachesTicket() {
        val current = state(candidateVersionCode = 2)

        val result = appUpdateStateAfterInstall(
            current = current,
            ticketVersionCode = 2,
            installedVersionCode = 2,
            installedVersionName = "0.2.0",
        )

        assertEquals(AppUpdateUiStatus.UpToDate, result?.status)
        assertEquals(2L, result?.installedVersionCode)
        assertEquals("0.2.0", result?.installedVersionName)
        assertNull(result?.availableUpdate)
    }

    @Test
    fun cancellationOrFailedInstallKeepsCandidate() {
        val current = state(candidateVersionCode = 2)

        val result = appUpdateStateAfterInstall(
            current = current,
            ticketVersionCode = 2,
            installedVersionCode = 1,
            installedVersionName = "0.1.0",
        )

        assertNull(result)
        assertEquals(2L, current.availableUpdate?.versionCode)
    }

    @Test
    fun preservesOfferNewerThanTheInstalledTicket() {
        val current = state(candidateVersionCode = 3)

        val result = appUpdateStateAfterInstall(
            current = current,
            ticketVersionCode = 2,
            installedVersionCode = 2,
            installedVersionName = "0.2.0",
        )

        assertNull(result)
        assertEquals(3L, current.availableUpdate?.versionCode)
    }

    @Test
    fun missingTicketOrInstalledVersionDoesNotClearCandidate() {
        val current = state(candidateVersionCode = 2)

        assertNull(appUpdateStateAfterInstall(current, null, 2, "0.2.0"))
        assertNull(appUpdateStateAfterInstall(current, 2, null, null))
        assertEquals(2L, current.availableUpdate?.versionCode)
    }

    private fun state(candidateVersionCode: Long) = AppUpdateState(
        status = AppUpdateUiStatus.UpdateAvailable,
        availableUpdate = AppUpdateCandidate("offer", candidateVersionCode, "0.$candidateVersionCode.0"),
    )
}
