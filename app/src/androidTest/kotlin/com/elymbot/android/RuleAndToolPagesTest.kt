package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.*
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.session.platformAccountDefaults
import com.elymbot.android.session.toPlatformAdmissionRules
import com.elymbot.android.ui.*
import com.elymbot.core.contract.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RuleAndToolPagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val args = InstrumentationRegistry.getArguments()
    private fun show(name: String) {
        compose.waitForIdle()
        if (args.getString("accountScreen") == name) android.os.SystemClock.sleep(6000)
    }

    private fun tap(id: Int) = compose.onNodeWithText(compose.activity.getString(id)).performScrollTo().performClick()

    @Test
    fun syntheticRulesAndTools() {
        val settings = QqPlatformSettings(
            allowedUserIds = setOf("1000"), allowedGroupIds = setOf("2000"),
            allowedPrivateUserIds = setOf("1001"), adminUserIds = setOf("1000"),
            allowedGroupMembers = setOf(QqGroupMember(userId = "1001", groupId = "2000")),
            privateRateLimit = QqPlatformRateLimitSettings(10000, 5, QqPlatformRateLimitStrategy.DROP, 0, 1),
        )
        val policy = platformAccountDefaults(PlatformAccountType.BOT).copy(rules = settings.toPlatformAdmissionRules())
        val account = PlatformAccountUiState(
            ToolInstallationIdentity(QqPluginId, "fixture-install"), "9000",
            PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "9000"),
            PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()),
            PlatformAccountPolicySnapshot(1, policy), null, emptyList(),
        )
        val scope = ToolPermissionAccountScope(QqPluginId, account.installation.instanceId, "9000")
        val tools = mutableStateOf(false)
        val permissions = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val catalog = listOf("qq_friends", "qq_group_members", "qq_send", "qq_share", "qq_resource_read").map {
            ToolPermissionCatalogItem(it, it, ToolScope.entries.toSet(), PluginToolAvailability.AVAILABLE,
                PluginToolAccess.ACCOUNT_READ, scope)
        }
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel(object : ElymBotUiService by (activity.application as ElymBotApplication).uiService {
                override val toolPermissionCatalog = flowOf(catalog + catalog.first().copy(
                    toolId = "other", name = "Other account", accountScope = scope.copy(accountId = "9001"),
                ))
                override val toolPermissions = permissions
                override suspend fun setToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel) {
                    permissions.value = permissions.value + (key to level)
                }
                override suspend fun listQqGroups(sessionId: String) =
                    QqDirectoryResult.Available(listOf(QqDirectoryEntry("2000", "Group")))
                override suspend fun listQqGroupMembers(sessionId: String, groupId: String) =
                    QqDirectoryResult.Available(listOf(QqDirectoryEntry("1001", "Alice"), QqDirectoryEntry("1002", "Sam")))
            })
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    Surface(Modifier.safeDrawingPadding(), color = Paper) {
                        QqRulesScreen(
                            model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, account.runtime),
                            current = true, back = {}, accountState = account, tools = tools.value,
                        )
                    }
                }
            }
        }
        show("access")
        tap(R.string.elym_qq_group_members)
        compose.onNodeWithText("Group").performScrollTo().performClick()
        compose.onNodeWithText("Alice").assertIsOn()
        show("members")
        compose.onNodeWithText("Sam").performClick().assertIsOn()
        tap(R.string.elym_cancel)
        tap(R.string.qr_wake)
        show("wake")
        tap(R.string.qr_history)
        show("history")
        tap(R.string.qr_rate)
        show("rate")
        compose.runOnIdle { tools.value = true }
        compose.onNodeWithText("Other account").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.pa_friends)).assertIsOff().performClick().assertIsOn()
        show("permissions")
        tap(R.string.tp_main)
        compose.onNodeWithText(compose.activity.getString(R.string.pa_friends)).assertIsOff()
        assertEquals(
            mapOf(ToolPermissionKey("qq_friends", ToolPermissionSource.PLATFORM_OWNER, scope) to ToolPermissionLevel.ALLOW),
            permissions.value,
        )
    }

    @Test
    fun syntheticConfiguration() {
        val settings = PluginConfigurationUiState(
            ToolInstallationIdentity("fixture", "installation"),
            listOf(PluginConfigurationField("api_key", secret = true, configured = false)),
            toolIds = listOf("read", "search", "extract"),
        )
        val permissions = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val tools = settings.toolIds.map { id ->
            ToolPermissionCatalogItem(
                id, id, ToolScope.entries.toSet(),
                if (id == "read") PluginToolAvailability.AVAILABLE else PluginToolAvailability.PRECONDITION_MISSING,
                PluginToolAccess.PUBLIC_READ,
            )
        }
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel(object : ElymBotUiService by (activity.application as ElymBotApplication).uiService {
                override fun pluginConfiguration(sessionId: String, pluginId: String) = flowOf(settings)
                override val toolPermissionCatalog = flowOf(tools + tools.first().copy(toolId = "other", name = "Other plugin"))
                override val toolPermissions = permissions
                override suspend fun setToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel) {
                    permissions.value = permissions.value + (key to level)
                }
            })
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    Surface(Modifier.safeDrawingPadding(), color = Paper) {
                        PluginConfigurationPage(model, "fixture", "main", true) {}
                    }
                }
            }
        }
        compose.onNodeWithText("Other plugin").assertDoesNotExist()
        compose.onNodeWithText("read").assertIsOn()
        compose.onNodeWithText("search").assertIsNotEnabled()
        compose.onNodeWithText("extract").assertIsNotEnabled()
        show("configuration")
        compose.onNodeWithText("read").performClick().assertIsOff()
        assertEquals(mapOf(ToolPermissionKey("read", ToolPermissionSource.APP_MAIN) to ToolPermissionLevel.DENY), permissions.value)
    }
}
