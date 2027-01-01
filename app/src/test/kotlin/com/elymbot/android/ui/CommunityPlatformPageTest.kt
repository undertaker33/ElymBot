package com.elymbot.android.ui

import androidx.compose.runtime.saveable.SaverScope
import com.elymbot.android.R
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.selectPlatformStartupSettings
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
    fun firstLoginPreselectsSharedAndBatchStartPreservesStoredBot() {
        val fresh = stopped.copy(editingAccountId = null)
        assertEquals(PlatformAccountType.SHARED, CommunityAccount("Platform", fresh).initialType)
        val waiting = fresh.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN))
        assertEquals(PlatformAccountType.SHARED, CommunityAccount("Platform", waiting).initialType)
        assertEquals(R.string.pa_waiting, CommunityAccount("Platform", waiting).status)
        val configured = waiting.copy(policy = PlatformAccountPolicySnapshot(1, communityDefaults(PlatformAccountType.BOT)))
        assertEquals(PlatformAccountType.BOT, CommunityAccount("Platform", configured).initialType)
        val botOnly = fresh.copy(capabilities = PlatformCapabilities(accountTypes = setOf(PlatformAccountType.BOT)))
        assertEquals(PlatformAccountType.BOT, CommunityAccount("Platform", botOnly).initialType)
    }

    @Test
    fun pendingBotSaveBlocksReturnUntilCommitOrFailure() = runBlocking {
        val guard = CommunityTypeSave()
        val fresh = CommunityAccount("Platform", stopped.copy(editingAccountId = null))
        val conflict = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
        for (result in listOf(conflict, PlatformUiActionResult.Completed)) {
            val release = CompletableDeferred<Unit>()
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                guard.run {
                    fresh.saveLoginType(PlatformAccountType.BOT) {
                        release.await()
                        result
                    }
                }
            }
            assertTrue(guard.saving)
            release.complete(Unit)
            assertEquals(result, pending.await())
            assertFalse(guard.saving)
        }
        val failure = runCatching { guard.run { error("storage") } }
        assertTrue(failure.isFailure)
        assertFalse(guard.saving)
    }

    @Test
    fun explicitBotChoiceSurvivesLeavingBeforeBatchStart() = runBlocking {
        val fresh = CommunityAccount("Platform", stopped.copy(editingAccountId = null))
        var stored: PlatformAccountSettings? = null
        val result = fresh.saveLoginType(PlatformAccountType.BOT) {
            stored = it
            PlatformUiActionResult.Completed
        }
        assertEquals(PlatformUiActionResult.Completed, result)
        val startup = selectPlatformStartupSettings(fresh.live.supportedAccountTypes, stored) {
            communityDefaults(PlatformAccountType.SHARED)
        }
        assertEquals(PlatformAccountType.BOT, startup?.type)
    }

    @Test
    fun failedTypeSavePreservesSelectionAndExistingRules() = runBlocking {
        val defaults = communityDefaults(PlatformAccountType.SHARED)
        val previous = defaults.copy(hosting = defaults.hosting.copy(autoReplyEnabled = true))
        val account = CommunityAccount("Platform", stopped.copy(
            editingAccountId = null, policy = PlatformAccountPolicySnapshot(3, previous),
        ))
        val conflict = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
        val result = account.saveLoginType(PlatformAccountType.BOT) {
            assertEquals(previous.copy(type = PlatformAccountType.BOT), it)
            conflict
        }
        assertEquals(conflict, result)
        assertEquals(PlatformAccountType.SHARED, account.initialType)
    }

    @Test
    fun incompleteHistorySyncPreservesLoginAndShowsWarning() {
        val runtime = PlatformRuntimeState(
            PlatformRuntimePhase.CONNECTED, accountId = "live",
            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.PROTOCOL, true),
        )
        val live = stopped.copy(accountId = "live", editingAccountId = "live", runtime = runtime)
        assertEquals(R.string.community_sync_pending, CommunityAccount("Platform", live).status)
        assertEquals(R.string.pa_signed_in, CommunityAccount("Platform", live.copy(runtime = runtime.copy(failure = null))).status)
    }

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
