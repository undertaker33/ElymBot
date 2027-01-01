package com.elymbot.android

import android.Manifest
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.rule.GrantPermissionRule
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.ui.CommunityAccount
import com.elymbot.android.ui.CommunityPlatformPage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.communityDefaults
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class CommunityAccountSettingsUiTest {
    private val notifications: TestRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else TestRule { base, _ -> base }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notifications).around(compose)

    private fun label(id: Int) = compose.activity.getString(id)
    private fun row(id: Int) = compose.onNodeWithText(label(id))

    @Test
    fun sharedAccountRoutesTasksRequiresOpenReplyLimitAndKeepsLogoutInManagement() {
        val identity = ToolInstallationIdentity("heybox", "fixture")
        val account = "fixture-user"
        val defaults = communityDefaults(PlatformAccountType.SHARED)
        val initial = defaults.copy(
            hosting = defaults.hosting.copy(autoReplyEnabled = true),
            rules = defaults.rules.copy(whitelistEnabled = true),
        )
        val live = mutableStateOf(
            PlatformAccountUiState(
                installation = identity, accountId = account,
                runtime = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = account),
                capabilities = PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()),
                policy = PlatformAccountPolicySnapshot(1, initial), ownerActorId = null,
            ),
        )
        val routes = mutableListOf<Boolean>()
        var logoutCalls = 0
        compose.activityRule.scenario.onActivity { host ->
            val origin = (host.application as ElymBotApplication).uiService
            val fake = object : ElymBotUiService by origin {
                override val personas = flowOf(emptyList<PersonaCard>())
                override fun platformObservedDirectory(sessionId: String, pluginId: String) =
                    flowOf(emptyList<PlatformDirectoryEntry>())
                override fun platformAccountSettings(sessionId: String, pluginId: String) = flowOf(live.value)
                override suspend fun logoutPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                    logoutCalls++
                    return PlatformUiActionResult.Completed
                }
                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    assertEquals("fixture-main", sessionId)
                    assertEquals(identity, installation)
                    assertEquals(account, accountId)
                    assertEquals(1L, expectedRevision)
                    assertFalse(confirmPublicFull)
                    live.value = live.value.copy(policy = PlatformAccountPolicySnapshot(2, settings))
                    return PlatformUiActionResult.Completed
                }
            }
            host.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    CommunityPlatformPage(
                        fake, "fixture-main", CommunityAccount("小黑盒", live.value), current = true,
                        openTaskCenter = { routes += it }, back = {},
                    )
                }
            }
        }

        row(R.string.pa_shared).assertIsSelected()
        row(R.string.community_owner).assertDoesNotExist()
        row(R.string.community_context).assertDoesNotExist()
        row(R.string.pa_logout).assertDoesNotExist()
        row(R.string.community_daily).performScrollTo().performClick()
        row(R.string.community_tasks).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), routes) }

        row(R.string.community_rules).performScrollTo().performClick()
        row(R.string.community_open).performScrollTo().performClick()
        row(R.string.community_limit_required).performScrollTo().assertIsDisplayed()
        row(R.string.elym_save).assertIsNotEnabled()
        val field = compose.onNode(hasSetTextAction() and hasContentDescription(label(R.string.community_limit)))
        field.performScrollTo().performTextReplacement("0")
        row(R.string.elym_save).assertIsNotEnabled()
        field.performTextReplacement("5")
        row(R.string.elym_save).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            val policy = requireNotNull(live.value.policy)
            assertEquals(2L, policy.revision)
            assertTrue(policy.settings.hosting.autoReplyEnabled)
            assertFalse(policy.settings.rules.whitelistEnabled)
            assertEquals(5, policy.settings.communityReplyLimit)
        }

        row(R.string.pa_manage).performScrollTo().performClick()
        row(R.string.pa_logout).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.pa_confirm_logout, account)).assertIsDisplayed()
        row(R.string.elym_cancel).performClick()
        row(R.string.pa_logout).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, logoutCalls) }
    }
}
