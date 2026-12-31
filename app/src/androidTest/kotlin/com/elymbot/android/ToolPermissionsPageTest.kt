package com.elymbot.android

import android.Manifest
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.rule.GrantPermissionRule
import com.elymbot.android.data.*
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.ToolPermissionsPage
import com.elymbot.android.ui.PermissionTarget
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class ToolPermissionsPageTest {
    private val notificationPermission: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermission).around(compose)

    private fun label(id: Int) = compose.activity.getString(id)

    @Test
    fun installedButOfflinePlatformCannotEditSourcePermissions() {
        val catalog = MutableStateFlow(AppToolPermissionMatrix.builtInCatalog())
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false) {
                    ToolPermissionsPage(catalog, settings, { _, _ -> error("Unexpected write") }, {},
                        installed = setOf("qq"), initial = PermissionTarget.Qq, qqActive = true, qqOnline = false)
                }
            }
        }
        compose.onNodeWithText(label(R.string.tp_unavailable)).assertExists()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
    }

    @Test
    fun settingsOpensToolsAndReturns() {
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
            hasText(label(R.string.elym_settings))
        val entry = hasText(label(R.string.tp_title)) and hasClickAction()
        compose.waitUntil(5_000) { compose.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(tab).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(entry).performScrollTo()
        compose.waitForIdle()
        val scroll = hasScrollAction() and hasAnyDescendant(entry)
        val viewport = compose.onNode(scroll).fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNode(entry).fetchSemanticsNode().boundsInRoot
        val offset = bounds.center.y - viewport.center.y
        if (offset > 0f) {
            compose.onNode(scroll).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                it(0f, offset)
            }
            compose.waitForIdle()
        }
        compose.onNode(entry).assertIsDisplayed().assertIsEnabled().performClick()
        val back = label(R.string.elym_back)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(back).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(back).assertIsDisplayed()
        val builtIn = label(R.string.tp_main)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(builtIn).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun materialChoicesSavePerSourceAndFollowExternalUpdatesOnNarrowScreen() {
        val catalog = MutableStateFlow(AppToolPermissionMatrix.builtInCatalog().filter {
            it.toolId in setOf("core.material_read", "core.material_modify")
        })
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val wechat = ToolPermissionSourceSnapshot("wechat", "install-w", "account-w", "owner-w", 1)
        val qq = ToolPermissionSourceSnapshot("qq", "install-q", "account-q", "owner-q", 1)
        val sources = MutableStateFlow(mapOf("wechat" to wechat, "qq" to qq))
        val platformWrites = mutableListOf<Triple<ToolPermissionKey, ToolPermissionLevel, ToolPermissionSourceSnapshot>>()
        val account = PlatformAccountUiState(
            ToolInstallationIdentity("qq", "install-q"), "account-q",
            PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account-q"),
            PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()), null, "owner-q",
        )
        compose.activityRule.scenario.onActivity { host ->
            val origin = (host.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val toolPermissionSourceSnapshots = sources
                override suspend fun setPlatformToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel, source: ToolPermissionSourceSnapshot) {
                    platformWrites += Triple(key, level, source)
                    settings.value = settings.value + (key to level)
                }
            }
            host.setContent {
                val model = androidx.compose.runtime.remember { ElymBotViewModel(service) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                        Box(Modifier.width(300.dp)) {
                            ToolPermissionsPage(catalog, settings, { key, level -> settings.value = settings.value + (key to level) }, {},
                                installed = setOf("wechat", "qq", "scheduled-tasks"), account = account, model = model,
                                qqActive = true, qqOnline = true, wechatActive = true, wechatOnline = true)
                        }
                    }
                }
            }
        }
        fun openTool() = compose.onNodeWithText(label(R.string.ms_tool_modify)).performScrollTo().performClick()
        fun choice(source: Int, level: Int) = compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.tp_choice, label(source), label(level)),
        )
        fun back() = compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.tp_main)).performScrollTo().performClick()
        openTool()
        choice(R.string.tp_main, R.string.ms_perm_ask).assertIsSelected()
        choice(R.string.tp_main, R.string.ms_perm_allow).performClick()
        val main = ToolPermissionKey("core.material_modify", ToolPermissionSource.APP_MAIN)
        compose.runOnIdle { assertEquals(ToolPermissionLevel.ALLOW, settings.value[main]) }
        compose.runOnIdle { settings.value = mapOf(main to ToolPermissionLevel.DENY) }
        openTool()
        choice(R.string.tp_main, R.string.tp_deny).assertIsSelected()
        choice(R.string.tp_main, R.string.ms_perm_ask).performClick()
        back()
        compose.onNodeWithText(label(R.string.tp_wechat)).performScrollTo().performClick()
        openTool()
        choice(R.string.tp_owner, R.string.tp_deny).performClick()
        val ownerW = ToolPermissionKey("core.material_modify", ToolPermissionSource.PLATFORM_OWNER, platformId = "wechat")
        compose.runOnIdle {
            assertEquals(Triple(ownerW, ToolPermissionLevel.DENY, wechat), platformWrites.single())
            assertEquals(ToolPermissionLevel.ASK, settings.value[main])
        }
        openTool()
        choice(R.string.tp_owner, R.string.tp_deny).assertIsSelected()
        compose.runOnIdle { sources.value = sources.value + ("wechat" to wechat.copy(revision = 2)) }
        choice(R.string.tp_owner, R.string.tp_deny).assertDoesNotExist()
        back()
        compose.onNodeWithText(label(R.string.pa_qq)).performScrollTo().performClick()
        openTool()
        choice(R.string.tp_owner, R.string.ms_perm_ask).assertIsSelected()
        choice(R.string.tp_owner, R.string.ms_perm_allow).performClick()
        compose.runOnIdle {
            assertEquals(ToolPermissionKey("core.material_modify", ToolPermissionSource.PLATFORM_OWNER, platformId = "qq"), platformWrites.last().first)
            assertEquals(wechat, platformWrites.first().third)
            assertEquals(qq, platformWrites.last().third)
        }
        compose.onNodeWithText(label(R.string.tp_other)).performClick()
        compose.onNodeWithText(label(R.string.ms_tool_modify)).assertDoesNotExist()
        back()
        compose.onNodeWithText(label(R.string.tp_persona)).performScrollTo().performClick()
        openTool()
        choice(R.string.tp_persona, R.string.ms_perm_ask).assertIsSelected()
        choice(R.string.tp_persona, R.string.tp_deny).performClick()
        back()
        compose.onNodeWithText(label(R.string.tp_scheduled)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.ms_tool_modify)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.ms_tool_read)).assertDoesNotExist()
    }
    @Test
    fun accountPublicReadUsesDisplayedSnapshotAndSeparateAppSources() {
        val scope = ToolPermissionAccountScope("example", "installation", "first")
        val first = ToolPermissionSourceSnapshot(scope.pluginId, scope.installationId, scope.accountId, null, 1)
        val tool = ToolPermissionCatalogItem(
            "example.read", "Read", setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
            PluginToolAvailability.AVAILABLE, PluginToolAccess.PUBLIC_READ, scope, requiresAccount = true,
        )
        val catalog = MutableStateFlow(listOf(tool))
        val sources = MutableStateFlow(emptyMap<String, ToolPermissionSourceSnapshot>())
        val settings = MutableStateFlow(
            mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN) to ToolPermissionLevel.ALLOW),
        )
        val writes = mutableListOf<Pair<ToolPermissionKey, ToolPermissionSourceSnapshot>>()
        compose.activityRule.scenario.onActivity { host ->
            val service = object : ElymBotUiService by (host.application as ElymBotApplication).uiService {
                override val toolPermissionSourceSnapshots = sources
                override suspend fun setPlatformToolPermission(
                    key: ToolPermissionKey, level: ToolPermissionLevel, source: ToolPermissionSourceSnapshot,
                ) {
                    writes += key to source
                    settings.value = settings.value + (key to level)
                }
            }
            host.setContent {
                val model = androidx.compose.runtime.remember { ElymBotViewModel(service) }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ToolPermissionsPage(catalog, settings, { _, _ -> error("Unexpected unscoped write") }, {}, model = model)
                }
            }
        }
        fun row(id: String) = compose.onNodeWithText(compose.activity.getString(R.string.tp_account_tool, tool.name, id))
        compose.onNodeWithText(label(R.string.tp_main)).performClick()
        row("first").performScrollTo().assertIsNotEnabled().assertIsOff()
        compose.runOnIdle { sources.value = mapOf(scope.pluginId to first) }
        row("first").assertIsEnabled().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.tp_persona)).performClick()
        row("first").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.runOnIdle {
            assertEquals(listOf(
                ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN, scope) to first,
                ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_PERSONA, scope) to first,
            ), writes)
            sources.value = mapOf(scope.pluginId to first.copy(accountId = "next", revision = 2))
        }
        row("first").assertIsNotEnabled().assertIsOff()
        compose.runOnIdle { catalog.value = listOf(tool.copy(accountScope = scope.copy(accountId = "next"))) }
        row("next").assertIsEnabled().assertIsOff()
    }

    @Test
    fun accountActionStartsOffAndNeverTransfersToAnotherAccount() {
        val first = ToolPermissionAccountScope("example", "install", "first")
        val second = first.copy(accountId = "second")
        val tool = ToolPermissionCatalogItem(
            "example.action", "Action", setOf(ToolScope.MAIN_SESSION),
            PluginToolAvailability.AVAILABLE, PluginToolAccess.PLATFORM_ACTION, first,
        )
        val catalog = MutableStateFlow(listOf(tool, tool.copy(accountScope = second)))
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val activity = compose.activity
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false) {
                    ToolPermissionsPage(catalog, settings, { key, level ->
                        settings.value = settings.value + (key to level)
                    }, {})
                }
            }
        }
        fun row(account: ToolPermissionAccountScope) =
            compose.onNodeWithText(activity.getString(R.string.tp_account_tool, tool.name, account.accountId))
        compose.onNodeWithText(label(R.string.tp_main)).performClick()
        val main = row(second).performScrollTo()
        main.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.tp_owner)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(
                mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN, second) to ToolPermissionLevel.ALLOW),
                settings.value,
            )
            catalog.value = listOf(tool)
        }
        row(second).assertDoesNotExist()
        row(first).assertIsOff()
    }

    @Test
    fun pluginRemainsReadOnlyUntilAvailableAndSaveFailureRetainsSelection() {
        val tool = ToolPermissionCatalogItem(
            "elymbot.scheduled-tasks", "ScheduledTasks", setOf(ToolScope.MAIN_SESSION),
            PluginToolAvailability.DISABLED,
        )
        val catalog = MutableStateFlow(listOf(tool))
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        var attempts = 0
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false) {
                    ToolPermissionsPage(catalog, settings, { key, level ->
                        attempts++
                        if (attempts == 1) error("failed")
                        settings.value = mapOf(key to level)
                    }, {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.tp_main)).performClick()
        val main = compose.onNodeWithText(label(R.string.tp_manage))
        main.assertIsNotEnabled().assertIsOff()
        for ((state, labelId) in listOf(
            PluginToolAvailability.UNINSTALLED to R.string.tp_uninstalled,
            PluginToolAvailability.DENIED to R.string.tp_denied,
            PluginToolAvailability.INSTALLATION_UNAVAILABLE to R.string.tp_unavailable,
            PluginToolAvailability.PRECONDITION_MISSING to R.string.tp_missing,
        )) {
            compose.runOnIdle { catalog.value = listOf(tool.copy(availability = state)) }
            compose.onAllNodesWithText(label(labelId))[0].assertExists()
            main.assertIsNotEnabled().assertIsOff()
        }
        compose.onAllNodesWithText(label(R.string.tp_unsupported)).assertCountEquals(0)
        compose.runOnIdle { catalog.value = listOf(tool.copy(availability = PluginToolAvailability.AVAILABLE)) }
        main.assertIsEnabled().assertIsOn().performClick()
        compose.onNodeWithText(label(R.string.tp_error)).assertExists()
        main.assertIsOn().performClick()
        main.assertIsOff()
        compose.onNodeWithText(label(R.string.tp_error)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(
                mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN) to ToolPermissionLevel.DENY),
                settings.value,
            )
        }
    }

    @Test
    fun platformSwitchStatusAndSourceGrantRemainIndependent() {
        val scope = ToolPermissionAccountScope("qq", "fixture", "1000")
        val item = ToolPermissionCatalogItem(
            "qq_friends", "Contacts", ToolScope.entries.toSet(), PluginToolAvailability.AVAILABLE,
            PluginToolAccess.ACCOUNT_READ, scope, accountEnabled = false,
        )
        val catalog = MutableStateFlow(listOf(item))
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val account = PlatformAccountUiState(
            ToolInstallationIdentity("qq", "fixture"), "1000",
            PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "1000"),
            PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()),
            null, "owner",
        )
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ToolPermissionsPage(
                        catalog, settings, { key, level -> settings.value = mapOf(key to level) }, {},
                        account = account, installed = setOf("qq", "wechat"), qqActive = true, wechatActive = true, wechatOnline = true,
                    )
                }
            }
        }
        compose.onNodeWithText(label(R.string.tp_main)).performClick()
        val main = compose.onNodeWithText(label(R.string.pa_friends))
        main.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.tp_platform_off)).assertExists()
        compose.runOnIdle {
            assertEquals(false, catalog.value.single().accountEnabled)
            catalog.value = listOf(item.copy(accountEnabled = true))
        }
        main.assertIsOn()
        fun back() = compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        back()
        compose.onNodeWithText(label(R.string.tp_wechat)).performClick()
        compose.onNodeWithText(label(R.string.tp_empty)).assertExists()
        compose.onNodeWithText(label(R.string.tp_other)).assertDoesNotExist()
        back()
        compose.onNodeWithText(label(R.string.pa_qq)).performClick()
        compose.onNodeWithText(label(R.string.tp_other)).performClick()
        compose.onNodeWithText(label(R.string.tp_empty)).assertExists()
        compose.onNodeWithText(label(R.string.tp_owner)).performClick()
        compose.onNodeWithText(label(R.string.pa_friends)).performScrollTo().assertIsOff().performClick()
        compose.runOnIdle {
            assertEquals(ToolPermissionLevel.ALLOW,
                settings.value[ToolPermissionKey(item.toolId, ToolPermissionSource.PLATFORM_OWNER, scope, "qq")])
        }
    }

    @Test
    fun webSwitchUsesRealPlatformAndRespondsToUninstall() {
        val item = ToolPermissionCatalogItem(
            "web_search", "Search", ToolScope.entries.toSet(), PluginToolAvailability.AVAILABLE,
            PluginToolAccess.PUBLIC_READ,
        )
        val catalog = MutableStateFlow(listOf(item))
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val installed = androidx.compose.runtime.mutableStateOf(setOf("qq", "wechat", "web-search"))
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ToolPermissionsPage(
                        catalog, settings, { key, level -> settings.value = settings.value + (key to level) }, {},
                        installed = installed.value, qqActive = true, wechatActive = true, wechatOnline = true,
                    )
                }
            }
        }
        val toggle = compose.onNode(isToggleable() and hasText(label(R.string.elym_plugin_web_search)))
        compose.onNodeWithText(label(R.string.tp_wechat)).performScrollTo().performClick()
        toggle.performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            assertEquals(mapOf(ToolPermissionKey(item.toolId, ToolPermissionSource.PLATFORM_OWNER,
                platformId = "wechat") to ToolPermissionLevel.DENY), settings.value)
        }
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.pa_qq)).performClick()
        compose.onNodeWithText(label(R.string.pa_unbound)).assertExists()
        compose.onNodeWithText(label(R.string.tp_other)).performClick()
        toggle.assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            assertEquals(ToolPermissionLevel.DENY, settings.value[ToolPermissionKey(
                item.toolId, ToolPermissionSource.PLATFORM_OTHER, platformId = "qq",
            )])
            catalog.value = listOf(item.copy(availability = PluginToolAvailability.PRECONDITION_MISSING))
        }
        toggle.assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.pc_missing_key)).assertExists()
        compose.runOnIdle { installed.value = setOf("qq", "wechat") }
        toggle.assertDoesNotExist()
    }
}
