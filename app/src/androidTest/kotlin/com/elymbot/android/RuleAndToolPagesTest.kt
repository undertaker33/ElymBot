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
import kotlinx.coroutines.CompletableDeferred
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
            PlatformAccountPolicySnapshot(1, policy), null,
        )
        val scope = ToolPermissionAccountScope(QqPluginId, account.installation.instanceId, "9000")
        val tools = mutableStateOf(false)
        val changes = MutableStateFlow(0L)
        val names = listOf(QqDirectoryEntry("1000", "Direct"), QqDirectoryEntry("1002", "Sam"))
        var observed: QqDirectoryResult = QqDirectoryResult.Available(emptyList())
        val firstWrite = CompletableDeferred<Unit>()
        val writes = mutableListOf<Boolean>()
        val permissions = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val catalog = listOf("qq_friends", "qq_group_members", "qq_send", "qq_share", "qq_resource_read").map {
            ToolPermissionCatalogItem(it, it, ToolScope.entries.toSet(), PluginToolAvailability.AVAILABLE,
                PluginToolAccess.ACCOUNT_READ, scope)
        }
        val live = MutableStateFlow(catalog + listOf(
            catalog.first().copy(toolId = "other", name = "Other account", accountScope = scope.copy(accountId = "9001")),
            catalog.first().copy(toolId = "old", name = "Older install", accountScope = scope.copy(installationId = "old")),
        ))
        val expectedScope = scope
        val currentAccount = mutableStateOf(account)
        val held = CompletableDeferred<Unit>()
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel(object : ElymBotUiService by (activity.application as ElymBotApplication).uiService {
                override val toolPermissionCatalog = live
                override val toolPermissions = permissions
                override val qqObservedCandidatesVersion = changes
                override suspend fun listQqObservedUsers(sessionId: String) = observed
                override suspend fun listQqFriends(sessionId: String) = QqDirectoryResult.Available(names.take(1))
                override suspend fun setToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel) {
                    error("Unexpected source permission change")
                }
                override suspend fun setPlatformToolEnabled(
                    sessionId: String, scope: ToolPermissionAccountScope, toolId: String, enabled: Boolean,
                ): PlatformUiActionResult {
                    check(sessionId == "main" && scope == expectedScope && toolId == "qq_friends")
                    writes += enabled
                    if (writes.size == 5) held.await()
                    if (writes.size == 1) firstWrite.await()
                    if (writes.size == 3) return PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
                    live.value = live.value.map {
                        if (it.toolId == toolId && it.accountScope == scope) it.copy(accountEnabled = enabled) else it
                    }
                    return PlatformUiActionResult.Completed
                }
                override suspend fun listQqGroups(sessionId: String) =
                    QqDirectoryResult.Available(listOf(QqDirectoryEntry("2000", "Group"), QqDirectoryEntry("2001", "Second")))
                override suspend fun listQqGroupMembers(sessionId: String, groupId: String) =
                    if (groupId == "2000") {
                        QqDirectoryResult.Available(listOf(QqDirectoryEntry("1001", "Alice"), QqDirectoryEntry("1002", "Sam")))
                    } else {
                        QqDirectoryResult.Available(listOf(QqDirectoryEntry("1002", "Other name")))
                    }
            })
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    Surface(Modifier.safeDrawingPadding(), color = Paper) {
                        if (tools.value) ToolPermissionsPage(
                            live, permissions, model.service::setToolPermission, {},
                            installed = setOf(QqPluginId), initial = PermissionTarget.Qq,
                            account = currentAccount.value, model = model, sessionId = "main", qqActive = true,
                        ) else QqRulesScreen(
                            model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, account.runtime),
                            current = true, back = {}, accountState = currentAccount.value,
                        )
                    }
                }
            }
        }
        show("access")
        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        tap(R.string.elym_qq_allowed_senders)
        text(R.string.elym_qq_dir_empty).assertExists()
        compose.runOnIdle {
            observed = QqDirectoryResult.Available(names)
            changes.value++
        }
        compose.onNodeWithText("Direct").assertIsOn()
        compose.onNodeWithText("Sam").performClick().assertIsOn()
        compose.runOnIdle { changes.value++ }
        compose.onNodeWithText("Sam").assertIsOn()
        val search = compose.onNodeWithContentDescription(compose.activity.getString(R.string.elym_qq_dir_search_or_add_user))
        search.performTextInput("unknown")
        text(R.string.elym_no_search_results).assertExists()
        search.performTextClearance()
        compose.runOnIdle { observed = QqDirectoryResult.Failed(QqDirectoryFailure.QUERY_FAILED) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.elym_qq_dir_refresh)).performClick()
        text(R.string.elym_qq_dir_query_failed).assertExists()
        compose.runOnIdle {
            observed = QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
            changes.value++
        }
        text(R.string.elym_qq_dir_not_connected).assertExists()
        tap(R.string.elym_cancel)
        compose.runOnIdle { observed = QqDirectoryResult.Available(names) }
        tap(R.string.elym_qq_allowed_private)
        compose.onNodeWithText("Direct").assertExists()
        compose.onNodeWithText("Sam").assertDoesNotExist()
        tap(R.string.elym_cancel)
        compose.onNode(hasText(compose.activity.getString(R.string.elym_qq_admins)) and hasClickAction())
            .performScrollTo().performClick()
        compose.onNodeWithText("Sam").assertExists()
        tap(R.string.elym_cancel)
        tap(R.string.elym_qq_group_members)
        compose.onNodeWithText("Group").performScrollTo().performClick()
        compose.onNodeWithText("Alice").assertIsOn()
        show("members")
        compose.onNodeWithText("Sam").performClick().assertIsOn()
        tap(R.string.elym_qq_dir_back_groups)
        compose.onNodeWithText("Second").performScrollTo().performClick()
        compose.onNodeWithText("Other name").assertIsOff()
        compose.onNodeWithText("Alice").assertDoesNotExist()
        compose.onNodeWithText("Sam").assertDoesNotExist()
        tap(R.string.elym_cancel)
        tap(R.string.qr_wake)
        show("wake")
        tap(R.string.qr_history)
        show("history")
        tap(R.string.qr_rate)
        show("rate")
        compose.runOnIdle { tools.value = true }
        tap(R.string.tp_platform_switch)
        compose.onNodeWithText("Other account").assertDoesNotExist()
        compose.onNodeWithText("Older install").assertDoesNotExist()
        compose.onNodeWithText("qq_friends").assertDoesNotExist()
        text(R.string.tp_main).assertDoesNotExist()
        text(R.string.tp_owner).assertDoesNotExist()
        text(R.string.tp_other).assertDoesNotExist()
        val friends = text(R.string.pa_friends)
        friends.assertIsOn().performClick().assertIsOff()
        text(R.string.pa_group_members).assertIsEnabled()
        friends.performClick().assertIsOn()
        compose.runOnIdle { firstWrite.complete(Unit) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf(false, true), writes) }
        friends.assertIsOn().performClick().assertIsOn()
        text(R.string.tp_error).assertExists()
        friends.performClick().assertIsOff()
        text(R.string.tp_error).assertDoesNotExist()
        show("permissions")
        assertEquals(listOf(false, true, false, false), writes)
        assertEquals(emptyMap<ToolPermissionKey, ToolPermissionLevel>(), permissions.value)
        compose.runOnIdle {
            live.value = live.value + catalog.first().copy(toolId = "extra", name = "Additional tool")
        }
        compose.onNodeWithText("Additional tool").assertIsOn()
        friends.performClick().assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            currentAccount.value = account.copy(accountId = "9001", editingAccountId = "9001")
            live.value = catalog.map { it.copy(accountScope = scope.copy(accountId = "9001")) }
        }
        friends.assertIsOn()
        compose.runOnIdle { held.complete(Unit) }
        compose.waitForIdle()
        friends.assertIsOn()
        assertEquals(listOf(false, true, false, false, true), writes)
    }

    @Test
    fun syntheticConfiguration() {
        val settings = PluginConfigurationUiState(
            ToolInstallationIdentity("web-search", "installation"),
            listOf(PluginConfigurationField("api_key", secret = true, configured = false)),
            toolIds = listOf("web_fetch", "web_search", "web_extract"),
            supportsUsage = true,
        )
        val permissions = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel(object : ElymBotUiService by (activity.application as ElymBotApplication).uiService {
                override fun pluginConfiguration(sessionId: String, pluginId: String) = flowOf(settings)
                override val toolPermissions = permissions
                override suspend fun setToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel) {
                    permissions.value = permissions.value + (key to level)
                }
            })
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    Surface(Modifier.safeDrawingPadding(), color = Paper) {
                        PluginConfigurationPage(model, "web-search", "main", true) {}
                    }
                }
            }
        }
        fun label(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        label(R.string.su_fetch).assertExists()
        label(R.string.su_available).assertExists()
        label(R.string.su_extract).assertExists()
        label(R.string.su_extract).performScrollTo()
        val searchName = compose.activity.getString(R.string.elym_plugin_web_search)
        val missingKey = compose.activity.getString(R.string.pc_missing_key)
        val searchLabels = compose.onAllNodesWithText(searchName, useUnmergedTree = true).fetchSemanticsNodes()
        val missingLabels = compose.onAllNodesWithText(missingKey, useUnmergedTree = true).fetchSemanticsNodes()
        // The section heading shares the service name. Match the service row by its status.
        val serviceRows = searchLabels.filter { name ->
            val bounds = name.boundsInRoot
            bounds.height > 0 && missingLabels.any { status ->
                status.boundsInRoot.height > 0 && kotlin.math.abs(status.boundsInRoot.center.y - bounds.center.y) < 4f
            }
        }
        assertEquals(1, serviceRows.size)
        label(R.string.su_quota).assertIsEnabled()
        show("configuration")
        label(R.string.su_probe).performScrollTo().performClick()
        label(R.string.elym_save).assertIsNotEnabled()
        assertEquals(emptyMap<ToolPermissionKey, ToolPermissionLevel>(), permissions.value)
    }
}
