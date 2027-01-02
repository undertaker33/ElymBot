package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.ui.*
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageResult
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class PluginUsageAndWechatTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun render(content: @Composable (ElymBotUiService) -> Unit) {
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) { content(origin) }
            }
        }
    }

    private fun label(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun refreshQuotaReplacesPreviousEstimateWithFailure() {
        var requests = 0
        render {
            PluginUsageActions(true) {
                if (++requests == 1) PluginUsageResult.Success(null, 300, 150, null, 23, 50, 3)
                else PluginUsageResult.Failure(PluginUsageError.RATE_LIMITED)
            }
        }
        label(R.string.su_quota).performClick()
        val estimate = compose.activity.getString(R.string.su_search, 150L)
        compose.onNodeWithText(estimate).assertExists()
        label(R.string.su_none).assertExists()
        label(R.string.su_paygo).assertExists()
        label(R.string.su_refresh).performScrollTo().performClick()
        label(R.string.su_rate).assertExists()
        compose.onNodeWithText(estimate).assertDoesNotExist()
    }

    @Test
    fun probeShowsSuccessThenInvalidAndNetworkFailure() {
        var requests = 0
        render {
            PluginUsageActions(true) {
                when (++requests) {
                    1 -> PluginUsageResult.Success("Free", 300, 150, 100, 10, null, null)
                    2 -> PluginUsageResult.Failure(PluginUsageError.INVALID_KEY)
                    else -> PluginUsageResult.Failure(PluginUsageError.NETWORK)
                }
            }
        }
        label(R.string.su_probe).performClick()
        label(R.string.su_ok).assertExists()
        label(R.string.su_probe).performClick()
        label(R.string.su_invalid).assertExists()
        label(R.string.su_ok).assertDoesNotExist()
        label(R.string.su_probe).performClick()
        label(R.string.su_network).assertExists()
        label(R.string.su_invalid).assertDoesNotExist()
        compose.runOnIdle { org.junit.Assert.assertEquals(3, requests) }
    }

    @Test
    fun unknownPlanDoesNotEstimateFromKeyOrPaygo() {
        render {
            PluginUsageActions(true) {
                PluginUsageResult.Success(null, null, null, 100, 77, 500, 2)
            }
        }
        label(R.string.su_quota).performClick()
        org.junit.Assert.assertTrue(
            compose.onAllNodesWithText(compose.activity.getString(R.string.su_unknown)).fetchSemanticsNodes().isNotEmpty(),
        )
        label(R.string.su_paygo).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.su_search, 23L)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.su_search, 498L)).assertDoesNotExist()
    }

    @Test
    fun revokedKeyRoutesToConfigurationWithoutQuerying() {
        val configured = mutableStateOf(true)
        var requests = 0
        var configurations = 0
        render {
            key(configured.value) {
                PluginUsageActions(
                    enabled = true,
                    configured = configured.value,
                    webTools = listOf("web_search"),
                    configure = { configurations++ },
                ) {
                    requests++
                    PluginUsageResult.Success("Free", 300, 150, null, 23, null, null)
                }
            }
        }
        label(R.string.su_probe).performClick()
        label(R.string.su_valid).assertExists()
        compose.runOnIdle { configured.value = false }
        label(R.string.pc_missing_key).assertExists()
        label(R.string.su_probe).performClick()
        label(R.string.su_quota).performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(1, requests)
            org.junit.Assert.assertEquals(2, configurations)
        }
    }

    @Test
    fun waitingWithoutQrShowsPendingAndOnlyOffersPinWhenRequested() {
        val pin = mutableStateOf(false)
        render { service ->
            val model = remember {
                ElymBotViewModel(object : ElymBotUiService by service {
                    override fun platformAccountSettings(sessionId: String, pluginId: String) =
                        flowOf<PlatformAccountUiState?>(null)
                })
            }
            WechatPlatformPage(model, "main", PlatformConnectionState(
                WechatPluginId, true, PlatformAvailability.Active,
                PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN),
                verificationRequired = pin.value,
            ), true, {}, {})
        }
        assertEquals("ClawBot", compose.activity.getString(R.string.wx_name))
        assertEquals("ClawBot", compose.activity.getString(R.string.tp_wechat))
        compose.onAllNodesWithText("ClawBot").assertCountEquals(1)
        label(R.string.wx_pending).assertExists()
        label(R.string.wx_submit).assertDoesNotExist()
        label(R.string.pa_owner).assertDoesNotExist()
        compose.runOnIdle { pin.value = true }
        label(R.string.wx_pending).assertDoesNotExist()
        label(R.string.wx_submit).assertIsNotEnabled()
    }
}
