package com.elymbot.android.ui

import androidx.compose.runtime.saveable.SaverScope
import com.elymbot.android.R
import com.elymbot.android.session.PlatformHostingMode
import com.elymbot.android.session.PlatformPublicContext
import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.CommunitySettingsPresenter
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityPlatformPageTest {
    private val installation = ToolInstallationIdentity("community", "installed")
    private val stopped = PlatformAccountUiState(
        installation = installation,
        accountId = null,
        runtime = PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
        capabilities = PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()),
        policy = null,
        ownerActorId = null,
        editingAccountId = "previous",
    )

    @Test
    fun webLoginRequiresForegroundAndMatchingInstallationInLoginPhase() {
        val waiting = stopped.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN))
        assertTrue(waiting.canOpenWebLogin(installation, true))
        assertFalse(waiting.canOpenWebLogin(installation, false))
        assertFalse(waiting.canOpenWebLogin(installation.copy(instanceId = "other"), true))
        assertFalse(stopped.canOpenWebLogin(installation, true))
        assertFalse(stopped.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.FAILED)).canOpenWebLogin(installation, true))
    }

    @Test
    fun stoppedIdentityIsNotOnlineAndLogoutCannotFollowAnAccountChange() {
        assertEquals(R.string.elym_stopped, CommunityAccount("Platform", stopped).status)
        assertEquals(R.string.pa_signed_out, CommunityAccount("Platform", stopped.copy(editingAccountId = null)).status)
        assertTrue(stopped.matchesLogout(installation, "previous"))
        assertFalse(stopped.copy(accountId = "different").matchesLogout(installation, "previous"))
        assertFalse(stopped.matchesLogout(installation.copy(instanceId = "other"), "previous"))
    }

    @Test
    fun searchUsesTheSameStoppedAccountAsTheRow() {
        val connection = PlatformConnectionState("community", true, PlatformAvailability.Active, stopped.runtime)
        val accounts = mapOf("community" to CommunityAccount("Platform", stopped))
        val displayed = connection.displayAccount(null, accounts)
        assertEquals("previous", displayed)
        assertTrue("PREV".matchesPageSearch("Platform", displayed.orEmpty()))
    }

    @Test
    fun onlyExplicitCommunityPresentersOptIntoWebLogin() {
        open class Generic : BotSettingsPresenter {
            override val credentialKey = ""
            override val editors = listOf(BotEditor.OWNER)
            override fun acceptsUserId(value: String) = false
            override fun supportsTopics(groupId: String, directory: List<PlatformDirectoryEntry>) = false
            override fun text(label: BotLabel, language: String) = "Platform"
        }
        val generic = Generic()
        val community = object : Generic(), CommunitySettingsPresenter {}
        assertEquals(AccountPageMetadata.Generic, accountMetadata(null, "en"))
        assertEquals(AccountPageMetadata.Generic, accountMetadata(generic, "en"))
        assertEquals(AccountPageMetadata.Community("Platform"), accountMetadata(community, "en"))
    }

    @Test
    fun startupAuthenticationAndNetworkFailuresStayDistinct() {
        fun status(reason: PlatformRuntimeFailureReason) = CommunityAccount("Platform", stopped.copy(
            runtime = PlatformRuntimeState(PlatformRuntimePhase.FAILED, failure = PlatformRuntimeFailure(reason, false)),
        )).status
        assertEquals(R.string.pa_read_limited, status(PlatformRuntimeFailureReason.STARTUP))
        assertEquals(R.string.pa_login_failed, status(PlatformRuntimeFailureReason.AUTHENTICATION))
        assertEquals(R.string.pa_failed, status(PlatformRuntimeFailureReason.CONNECTION))
        val login = PlatformUiActionResult.Rejected(PlatformUiFailure.LoginFailed)
        assertEquals(R.string.pa_login_failed, login.communityError())
        assertEquals(R.string.pa_login_limited, login.copy(loginReason = PlatformLoginException.Reason.RATE_LIMITED).communityError())
        assertEquals(R.string.elym_failed, login.copy(reason = PlatformUiFailure.RuntimeFailure).communityError())
    }

    @Test
    fun bothAccountTypesStartWithoutAutomaticRepliesOrFullContext() {
        for (type in PlatformAccountType.entries) {
            val settings = communityDefaults(type)
            assertEquals(type, settings.type)
            assertEquals(PlatformHostingMode.ALWAYS, settings.hosting.mode)
            assertFalse(settings.hosting.autoReplyEnabled)
            assertFalse(settings.hosting.manualEnabled)
            assertEquals(PlatformPublicContext.Restricted, settings.publicContext)
        }
    }

    @Test
    fun restorationPreservesAllThreeOriginsAndPublisher() {
        val saverScope = SaverScope { true }
        val origins = listOf(
            Destination(Page.Platform),
            Destination(Page.PluginDetail, pluginId = "community", pluginPublisherId = "publisher", backPages = listOf(Page.Settings)),
            Destination(Page.Models, backPages = listOf(Page.Settings)),
        )
        for (origin in origins) {
            val page = Destination(
                Page.Community, mainId = "main", pluginId = "community", pluginPublisherId = "publisher",
                backPages = if (origin.page == Page.Platform) emptyList() else origin.backPages + origin.page,
            )
            val saved = with(Destination.Saver) { saverScope.save(page) }
            val restored = checkNotNull(Destination.Saver.restore(checkNotNull(saved)))
            assertEquals(page, restored)
            assertEquals(origin, restored.back())
            assertEquals(origin.depth + 1, restored.depth)
        }
    }
}
