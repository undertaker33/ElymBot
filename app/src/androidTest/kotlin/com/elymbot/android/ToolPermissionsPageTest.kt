package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.data.*
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ToolPermissionsPage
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
        compose.onNode(entry).performScrollTo().performClick()
        val builtIn = label(R.string.tp_builtin)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(builtIn).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun fileToolLimitsDependOnSourceAndRespondToStoredChanges() {
        val tool = AppToolPermissionMatrix.builtInCatalog().single { it.toolId == "core.read_file" }
        val catalog = MutableStateFlow(emptyList<ToolPermissionCatalogItem>())
        val settings = MutableStateFlow(emptyMap<ToolPermissionKey, ToolPermissionLevel>())
        val activity = compose.activity
        compose.runOnIdle {
            activity.setContent {
                ElymBotTheme(dark = false) {
                    ToolPermissionsPage(catalog, settings, { _, _ -> error("unexpected save") }, {})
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
        compose.onAllNodesWithText(label(R.string.tp_allow)).assertCountEquals(2)
        val sessions = compose.onAllNodesWithText(label(R.string.tp_session))
        sessions.assertCountEquals(5)
        sessions[0].assertIsSelected()
        sessions[1].assertIsSelected()
        sessions[2].assertIsNotSelected()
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
        val activity = compose.activity
        compose.runOnIdle {
            activity.setContent {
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
        val deny = compose.onAllNodesWithText(label(R.string.tp_deny))[0]
        deny.assertIsNotEnabled()
        for ((state, labelId) in listOf(
            PluginToolAvailability.UNINSTALLED to R.string.tp_uninstalled,
            PluginToolAvailability.DENIED to R.string.tp_denied,
            PluginToolAvailability.INSTALLATION_UNAVAILABLE to R.string.tp_unavailable,
            PluginToolAvailability.PRECONDITION_MISSING to R.string.tp_missing,
        )) {
            compose.runOnIdle { catalog.value = listOf(tool.copy(availability = state)) }
            compose.onAllNodesWithText(label(labelId))[0].assertExists()
            deny.assertIsNotEnabled()
        }
        compose.onAllNodesWithText(label(R.string.tp_unsupported)).assertCountEquals(3)
        compose.runOnIdle { catalog.value = listOf(tool.copy(availability = PluginToolAvailability.AVAILABLE)) }
        deny.assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.tp_error)).assertExists()
        deny.assertIsNotSelected().performClick()
        deny.assertIsSelected()
        compose.runOnIdle {
            assertEquals(
                mapOf(ToolPermissionKey(tool.toolId, ToolPermissionSource.APP_MAIN) to ToolPermissionLevel.DENY),
                settings.value,
            )
        }
    }
}
