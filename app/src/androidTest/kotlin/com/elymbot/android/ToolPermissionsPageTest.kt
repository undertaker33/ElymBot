package com.elymbot.android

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
import com.elymbot.android.data.*
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ToolPermissionsPage
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ToolPermissionsPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun label(id: Int) = compose.activity.getString(id)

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
        val builtIn = label(R.string.tp_builtin)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(builtIn).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun fileToolLimitsDependOnSourceAndRespondToStoredChanges() {
        val tool = AppToolPermissionMatrix.builtInCatalog().single { it.toolId == "core.read_file" }
        val catalog = MutableStateFlow(emptyList<ToolPermissionCatalogItem>())
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val activity = compose.activity
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                        Box(Modifier.width(300.dp)) {
                            ToolPermissionsPage(catalog, settings, { key, level ->
                                settings.value = settings.value + (key to level)
                            }, {})
                        }
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.tp_empty)).assertExists()
        compose.runOnIdle { catalog.value = listOf(tool) }
        compose.onNodeWithText(label(R.string.tp_mixed)).assertExists()
        compose.runOnIdle {
            settings.value = mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN) to
                ToolPermissionLevel.SESSION_ONLY)
        }
        compose.onNodeWithText(label(R.string.tp_limited)).assertExists()
        compose.onNodeWithText(tool.name).performClick()
        fun choice(source: Int, level: Int) = compose.onNodeWithContentDescription(
            activity.getString(R.string.tp_choice, label(source), label(level)),
        )
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertCountEquals(6)
        val mainResults = choice(R.string.tp_main, R.string.tp_session)
        val ownerResults = choice(R.string.tp_owner, R.string.tp_session)
        mainResults.assertIsSelected()
        choice(R.string.tp_owner, R.string.tp_allow).assertIsSelected()
        ownerResults.assertIsNotSelected().performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(
                mapOf(
                    ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN) to ToolPermissionLevel.SESSION_ONLY,
                    ToolPermissionKey(tool.toolId, ToolPermissionSource.PLATFORM_OWNER) to ToolPermissionLevel.SESSION_ONLY,
                ),
                settings.value,
            )
        }
        compose.onNodeWithText(label(R.string.tp_title)).assertDoesNotExist()
        compose.onAllNodes(isToggleable()).assertCountEquals(3)
        compose.onNodeWithText(label(R.string.tp_main_results)).performScrollTo().assertIsDisplayed().assertIsOn()
        compose.runOnIdle {
            settings.value = settings.value + (ToolPermissionKey(tool.toolId, ToolPermissionSource.SCHEDULED) to
                ToolPermissionLevel.DENY)
        }
        compose.onNodeWithText(label(R.string.tp_main_results)).assertIsOff()
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(label(R.string.tp_title)).assertIsDisplayed()
        compose.onNodeWithText(tool.name).performClick()
        mainResults.assertIsSelected()
        ownerResults.assertIsSelected()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.tp_title)).assertIsDisplayed()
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
        fun open(account: ToolPermissionAccountScope) {
            compose.onNodeWithText(activity.getString(R.string.tp_account_tool, tool.name, account.accountId))
                .performScrollTo().performClick()
        }
        open(second)
        val main = compose.onNodeWithText(label(R.string.tp_main))
        main.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.tp_owner)).assertIsOff()
        compose.runOnIdle {
            assertEquals(
                mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN, second) to ToolPermissionLevel.ALLOW),
                settings.value,
            )
            catalog.value = listOf(tool)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label(R.string.tp_title)).fetchSemanticsNodes().isNotEmpty() }
        open(first)
        main.assertIsOff()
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
        compose.onNodeWithText(tool.name).performClick()
        val main = compose.onNodeWithText(label(R.string.tp_main))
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
        compose.onAllNodesWithText(label(R.string.tp_unsupported)).assertCountEquals(3)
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
        var visited = false
        compose.activityRule.scenario.onActivity { host ->
            host.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ToolPermissionsPage(
                        catalog, settings, { key, level -> settings.value = mapOf(key to level) }, {},
                        onOpenQqTools = { visited = true },
                    )
                }
            }
        }
        compose.onNodeWithText(label(R.string.tp_platform_off)).performClick()
        val main = compose.onNodeWithText(label(R.string.tp_main))
        main.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.tp_platform_off)).assertExists()
        compose.onNodeWithText(label(R.string.tp_platform_switch)).performClick()
        compose.runOnIdle {
            assertEquals(true, visited)
            assertEquals(false, catalog.value.single().accountEnabled)
            catalog.value = listOf(item.copy(accountEnabled = true))
        }
        compose.onNodeWithText(label(R.string.tp_platform_on)).assertExists()
        main.assertIsOn()
        compose.onNodeWithText(label(R.string.tp_owner)).assertIsOff()
    }
}
