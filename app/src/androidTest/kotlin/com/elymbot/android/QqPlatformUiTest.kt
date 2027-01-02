package com.elymbot.android

import com.elymbot.core.contract.PlatformLoginException.Reason
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isEnabled
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionCatalogItem
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
import com.elymbot.android.ui.AppGuideState
import com.elymbot.android.ui.AppGuideStatus
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotApp
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.ExternalConversationKind
import com.elymbot.android.ui.InstalledPluginSummary
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformBatchActionResult
import com.elymbot.android.ui.PlatformBatchSkipReason
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.android.ui.PlatformPage
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.platformAccountDefaults
import com.elymbot.android.session.toPlatformAdmissionRules
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.ui.PluginTrustConfigurationStatus
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.android.ui.QqPlatformAutoLoginSettingsUiState
import com.elymbot.android.ui.QqPlatformCommandSettingsUiState
import com.elymbot.android.ui.QqPlatformPage
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.android.ui.QqPlatformSettingsUiResult
import com.elymbot.android.ui.QqPluginId
import com.elymbot.android.ui.QqPolicyEditor
import com.elymbot.android.ui.QqRulesScreen
import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformQrMatrix
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqDirectoryEntry
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.ToolInstallationIdentity
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqPlatformUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun installedQqWithoutMainOffersThePersonaLibrary() {
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val personas = flowOf(emptyList<PersonaCard>())
                override val mainSession = flowOf<ConversationSummary?>(null)
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override val pluginManagement = flowOf(
                    PluginManagementState(
                        trustConfigurationStatus = PluginTrustConfigurationStatus.Ready,
                        restorationComplete = true,
                        directoryStatus = PluginDistributionStatus.Ready,
                        installed = listOf(
                            InstalledPluginSummary(
                                QqPluginId, "test-publisher", "1.0", enabled = true,
                                availability = PluginRuntimeAvailability.Active, cleanupPending = false,
                            ),
                        ),
                    ),
                )
            }
            activity.setContent {
                ElymBotApp(service, AppearanceMode.LIGHT, darkTheme = false, motionMode = MotionMode.REDUCED,
                    onAppearanceModeChange = {})
            }
        }

        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText(label(R.string.elym_platform))).performClick()
        compose.onNodeWithText("napcatqq").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_no_platforms)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_platform_find_plugins)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_guide_activate_persona)).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_create_persona)).assertIsDisplayed()
    }

    @Test
    fun unsavedIdentityBlocksQqStartAndOfflinePauseIsDisabled() {
        val state = mutableStateOf(qqAccount().copy(policy = null))
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel((activity.application as ElymBotApplication).uiService)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqPlatformPage(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, onPlugins = null, accountState = state.value,
                    )
                }
            }
        }
        compose.onNodeWithText(label(R.string.pa_start)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.pa_begin)).performClick()
        compose.onNodeWithText(label(R.string.pa_first)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pa_shared)).assertExists()
        compose.onNodeWithText(label(R.string.pa_bot)).assertExists()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.runOnIdle { state.value = qqAccount() }
        compose.onNodeWithText(label(R.string.pa_start)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.pa_shared)).assertExists()
        compose.onNodeWithText(label(R.string.pa_host_page)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.pa_pause_hosting)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.pa_auto)).assertExists()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.pa_persona_page)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.pa_follow)).assertExists()
    }

    private fun botDetail(reduced: Boolean, back: () -> Unit = {}) {
        val base = qqAccount().connectedFixture()
        val live = base.copy(
            policy = PlatformAccountPolicySnapshot(1, platformAccountDefaults(PlatformAccountType.BOT)),
            ownerActorId = "2001",
        )
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel((activity.application as ElymBotApplication).uiService)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = reduced) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active,
                        live.runtime), current = true, back = back, onPlugins = null, accountState = live)
                }
            }
        }
    }

    @Test
    fun ownerDirectBindingValidatesQqFormatAppliesImmediatelyAndPreservesOnFailure() {
        val live = MutableStateFlow(qqAccount().connectedFixture().copy(
            policy = PlatformAccountPolicySnapshot(1, platformAccountDefaults(PlatformAccountType.BOT)),
        ))
        val first = live.value
        val submitted = mutableListOf<String?>()
        var nextFailure: PlatformUiFailure? = null
        val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val connections = MutableStateFlow(PlatformConnectionsState(
            authorized = true, restorationComplete = true,
            connections = listOf(PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, first.runtime)),
        ))
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val mainSession = flowOf(ConversationSummary("main", "test-persona", "Test conversation"))
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override fun platformConnections(sessionId: String) = connections
                override fun platformAccountSettings(sessionId: String, pluginId: String) = live
                override fun qqPlatformSettings(sessionId: String) = flowOf(QqPlatformSettingsUiState())
                override suspend fun bindPlatformOwner(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String, actorId: String?,
                ): PlatformUiActionResult {
                    check(installation == live.value.installation && accountId == live.value.accountId)
                    submitted.add(actorId)
                    nextFailure?.let { reason ->
                        nextFailure = null
                        return PlatformUiActionResult.Rejected(reason)
                    }
                    live.value = live.value.copy(ownerActorId = actorId)
                    return PlatformUiActionResult.Completed
                }
            }
            activity.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                    ElymBotApp(service, AppearanceMode.LIGHT, darkTheme = false, onAppearanceModeChange = {})
                }
            }
        }
        try {
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onNode(tab and hasText(label(R.string.elym_platform))).performClick()
            compose.onNodeWithText(label(R.string.pa_qq)).performClick()
            compose.onNodeWithText(label(R.string.pa_owner)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.pa_unbound)).assertIsDisplayed()
            val field = compose.onNodeWithContentDescription(label(R.string.pa_owner_qq_id))
            field.assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_bind_owner)).assertIsNotEnabled()
            field.performTextReplacement("abc")
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_bind_owner)).assertIsNotEnabled()
            field.performTextReplacement("0100")
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_bind_owner)).assertIsNotEnabled()
            field.performTextReplacement("1000")
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_bind_owner)).assertIsNotEnabled()
            field.performScrollTo().performTextReplacement(" 231 ")
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.pa_bind_owner)).performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText("231").assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_replace)).assertIsNotEnabled()
            compose.onNodeWithText(label(R.string.pa_unbind)).assertIsEnabled()
            compose.runOnIdle { assertEquals(listOf("231"), submitted) }
            field.performScrollTo().performTextReplacement("231")
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.pa_replace)).assertIsNotEnabled()
            nextFailure = PlatformUiFailure.InvalidBinding
            field.performScrollTo().performTextReplacement("345")
            compose.onNodeWithText(label(R.string.pa_replace)).performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText(label(R.string.pa_owner_operation_failed)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_invalid_input)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.qq_type_required)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_close)).performClick()
            compose.onNodeWithText("231").assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_replace)).performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText("345").assertIsDisplayed()
            compose.onNodeWithText("231").assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf("231", "345", "345"), submitted) }
            field.performTextReplacement("456")
            val second = first.copy(accountId = "2000", editingAccountId = "2000",
                runtime = first.runtime.copy(accountId = "2000"))
            compose.runOnIdle {
                connections.value = connections.value.copy(connections = listOf(
                    PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, second.runtime),
                ))
                live.value = second
            }
            compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertExists()
            compose.onNodeWithText("456").assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf("231", "345", "345"), submitted) }
        } finally {
            compose.runOnIdle { owner.viewModelStore.clear() }
        }
    }

    @Test
    fun ownerUnlinkRequiresConfirmationAndCancelPreservesBinding() {
        val live = mutableStateOf(qqAccount().connectedFixture().copy(
            policy = PlatformAccountPolicySnapshot(1, platformAccountDefaults(PlatformAccountType.BOT)),
            ownerActorId = "2001",
        ))
        val submitted = mutableListOf<String?>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override suspend fun bindPlatformOwner(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String, actorId: String?,
                ): PlatformUiActionResult {
                    check(installation == live.value.installation && accountId == live.value.accountId)
                    submitted.add(actorId)
                    live.value = live.value.copy(ownerActorId = actorId)
                    return PlatformUiActionResult.Completed
                }
            })
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active,
                        live.value.runtime), current = true, back = {}, onPlugins = null, accountState = live.value)
                }
            }
        }
        fun tap(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()
        tap(R.string.pa_owner)
        compose.onNodeWithText("2001").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.pa_owner_qq_id)).performTextReplacement("2002")
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText("2001").assertExists()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
        tap(R.string.pa_owner)
        compose.onNodeWithText(label(R.string.pa_replace)).assertIsNotEnabled()
        tap(R.string.pa_unbind)
        compose.onNodeWithText(label(R.string.pa_unbind_warning)).assertIsDisplayed()
        holdAccountFrame("unbind")
        compose.onNodeWithText(label(R.string.elym_cancel)).performClick()
        compose.onNodeWithText("2001").assertIsDisplayed()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
        tap(R.string.pa_unbind)
        compose.onNode(
            hasText(label(R.string.pa_unbind)) and hasClickAction() and
                hasAnyAncestor(hasAnyDescendant(hasText(label(R.string.pa_unbind_warning)))),
        ).performClick()
        compose.onNodeWithText(label(R.string.pa_unbound)).assertIsDisplayed()
        compose.onNodeWithText("2001").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf<String?>(null), submitted) }
    }

    private fun holdAccountFrame(name: String) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("accountScreen") == name) {
            compose.waitForIdle()
            android.os.SystemClock.sleep(6000)
        }
    }

    @Test
    fun hostingAndTypeMoveOnEnterAndReturn() {
        botDetail(reduced = false)
        fun backX() = compose.onNodeWithContentDescription(label(R.string.elym_back))
            .fetchSemanticsNode().boundsInRoot.center.x
        fun sample(name: String, navigate: () -> Unit) {
            compose.mainClock.autoAdvance = false
            try {
                navigate()
                compose.mainClock.advanceTimeBy(64)
                val early = backX()
                holdAccountFrame(name)
                compose.mainClock.advanceTimeBy(80)
                val middle = backX()
                compose.mainClock.advanceTimeBy(800)
                val settled = backX()
                assertTrue("$name back position: $early, $middle, $settled", early > middle && early > settled)
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
        for ((id, name) in listOf(R.string.pa_host_page to "hosting", R.string.pa_type to "type")) {
            val entry = compose.onNodeWithText(label(id)).performScrollTo()
            compose.waitForIdle()
            sample("${name}Enter") { entry.performClick() }
            compose.onNodeWithText(label(if (id == R.string.pa_type) R.string.pa_shared else R.string.pa_always))
                .assertIsDisplayed()
            sample("${name}Return") {
                compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            }
            compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertExists()
        }
    }

    @Test
    fun accountNavigationReturnsLocallyAndDiscardsEdits() {
        var outerReturns = 0
        botDetail(reduced = false) { outerReturns++ }
        fun tap(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()
        fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tap(R.string.pa_type)
        tap(R.string.pa_shared)
        compose.onNodeWithText(label(R.string.elym_cancel)).performClick()
        compose.onNodeWithText(label(R.string.pa_bot)).assertIsSelected()
        back()
        compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertExists()
        tap(R.string.pa_type)
        compose.onNodeWithText(label(R.string.pa_bot)).assertIsSelected()
        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        tap(R.string.pa_host_page)
        compose.onNodeWithText(label(R.string.pa_pause_hosting)).assertIsEnabled()
        back()
        compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertExists()
        compose.runOnIdle { assertEquals(0, outerReturns) }
    }

    @Test
    fun temporaryPauseIsImmediateAndIndependentOfReplySettings() {
        val live = mutableStateOf(qqAccount().connectedFixture())
        val firstWrite = CompletableDeferred<Unit>()
        val writes = mutableListOf<Long>()
        val requests = mutableListOf<Long?>()
        var reject = false
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    val policy = requireNotNull(live.value.policy)
                    check(expectedRevision == policy.revision)
                    writes += policy.revision
                    if (writes.size == 1) firstWrite.await()
                    if (reject) return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                    live.value = live.value.copy(policy = PlatformAccountPolicySnapshot(policy.revision + 1, settings))
                    return PlatformUiActionResult.Completed
                }
                override suspend fun setPlatformAccountHostingPause(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String, minutes: Long?,
                ): PlatformUiActionResult {
                    check(installation == live.value.installation && accountId == live.value.accountId)
                    requests.add(minutes)
                    if (reject) return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                    live.value = live.value.copy(hostingPausedUntil = minutes?.let { System.currentTimeMillis() + it * 60000L })
                    return PlatformUiActionResult.Completed
                }
            })
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    androidx.compose.material3.Surface(androidx.compose.ui.Modifier.safeDrawingPadding(), color = com.elymbot.android.ui.Paper) {
                        QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active,
                            live.value.runtime), current = true, back = {}, onPlugins = null, accountState = live.value)
                    }
                }
            }
        }
        fun tap(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()
        tap(R.string.pa_host_page)
        tap(R.string.pa_pause_hosting)
        compose.onNodeWithText(label(R.string.pa_pause_all)).assertIsDisplayed()
        for (minutes in listOf(15, 30)) {
            compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.pa_preset_minutes, minutes, minutes))
                .assertIsDisplayed()
        }
        holdAccountFrame("pausePicker")
        tap(R.string.pa_one_hour)
        tap(R.string.elym_cancel)
        compose.runOnIdle { assertTrue(requests.isEmpty()) }
        tap(R.string.pa_pause_hosting)
        tap(R.string.pa_custom)
        val number = compose.onNodeWithContentDescription(label(R.string.pa_custom_minutes))
        for (invalid in listOf("0", "-1", "99999999999999999999")) {
            number.performTextReplacement(invalid)
            compose.onNodeWithText(label(R.string.pa_confirm_pause)).assertIsNotEnabled()
        }
        number.performTextReplacement("7")
        holdAccountFrame("pauseCustom")
        tap(R.string.pa_confirm_pause)
        compose.onNodeWithText(label(R.string.pa_resume_now)).performScrollTo().assertIsDisplayed()
        val until = compose.runOnIdle { requireNotNull(live.value.hostingPausedUntil) }
        val end = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(until))
        compose.onNodeWithText(compose.activity.getString(R.string.pa_paused_until, end)).assertIsDisplayed()
        holdAccountFrame("pauseActive")
        tap(R.string.pa_resume_now)
        val auto = compose.onNodeWithContentDescription(label(R.string.pa_auto))
        auto.assertIsOff().performClick()
        tap(R.string.pa_timeout)
        tap(R.string.pa_window)
        compose.onNodeWithText(label(R.string.pa_window)).assertIsSelected()
        firstWrite.complete(Unit)
        compose.waitUntil { live.value.policy?.revision == 5L }
        compose.runOnIdle {
            assertEquals(listOf(3L, 4L), writes)
            reject = true
        }
        auto.performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        auto.assertIsOn()
        compose.runOnIdle { reject = false }
        auto.performClick()
        auto.assertIsOff().performClick()
        compose.onNodeWithText(label(R.string.pa_window)).assertIsSelected()
        tap(R.string.pa_pause_hosting)
        tap(R.string.pa_one_hour)
        tap(R.string.pa_confirm_pause)
        compose.onNodeWithText(label(R.string.pa_window)).assertIsSelected()
        compose.onNodeWithText(label(R.string.elym_save)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(7L, null, 60L), requests)
            reject = true
        }
        tap(R.string.pa_resume_now)
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        compose.onNodeWithText(label(R.string.pa_resume_now)).assertExists()
        compose.runOnIdle { live.value = live.value.copy(hostingPausedUntil = System.currentTimeMillis() - 1) }
        tap(R.string.pa_pause_hosting)
        compose.runOnIdle {
            live.value = live.value.copy(accountId = "other", editingAccountId = "other",
                runtime = live.value.runtime.copy(accountId = "other"), hostingPausedUntil = null)
        }
        compose.onNodeWithText(label(R.string.pa_pause_all)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(7L, null, 60L, null), requests) }
    }

    @Test
    fun reconnectShowsFullServiceCardBeforeProgressArrives() {
        val done = CompletableDeferred<Unit>()
        val live = qqAccount().connectedFixture()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override suspend fun reconnectPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                    done.await()
                    return PlatformUiActionResult.Completed
                }
            })
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active,
                        live.runtime), current = true, back = {}, onPlugins = null, accountState = live)
                }
            }
        }
        compose.onNodeWithText(label(R.string.pa_reconnect)).performScrollTo().performClick()
        try {
            compose.onNodeWithText(label(R.string.elym_qq_stage_starting_guest)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_qq_startup_notice_foreground)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_cancel)).assertIsEnabled()
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertIsDisplayed()
            compose.onNodeWithText("%", substring = true).assertDoesNotExist()
        } finally {
            done.complete(Unit)
        }
        compose.onNodeWithText(label(R.string.pa_reconnect)).assertIsEnabled()
    }

    @Test
    fun completedStartWithoutRuntimeUpdateRestoresRetry() {
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override suspend fun startPlatform(sessionId: String, pluginId: String) = PlatformUiActionResult.Completed
            })
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active,
                        PlatformRuntimeState(PlatformRuntimePhase.STOPPED)),
                        current = true, back = {}, onPlugins = null, accountState = qqAccount())
                }
            }
        }
        compose.onNodeWithText(label(R.string.pa_start)).performClick()
        compose.onNodeWithText(label(R.string.pa_auth)).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_500)
        compose.onNodeWithText(label(R.string.pa_start)).assertIsEnabled()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
    }

    @Test
    fun cancelDuringStartupStopsBeforeReturningToDetail() {
        val stopped = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                override suspend fun stopPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                    check(cancelled.isCompleted)
                    stopped.complete(Unit)
                    return PlatformUiActionResult.Completed
                }
            })
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, null),
                        current = true, back = {}, onPlugins = null, accountState = qqAccount())
                }
            }
        }
        compose.onNodeWithText(label(R.string.pa_start)).performClick()
        compose.onNodeWithText(label(R.string.elym_cancel)).assertIsEnabled().performClick()
        compose.waitUntil("host stop after cancellation", timeoutMillis = 5_000) { stopped.isCompleted }
        compose.onNodeWithText(label(R.string.pa_start)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.pa_auth)).assertDoesNotExist()
    }

    @Test
    fun manualLoginWaitUsesLoginActionWhileQrWaitKeepsRefresh() {
        val runtime = mutableStateOf(PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN))
        val requested = AtomicReference<String?>(null)
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult {
                    requested.set("$sessionId:$pluginId")
                    return PlatformUiActionResult.Completed
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, runtime.value),
                        current = true, back = {}, onPlugins = null, accountState = qqAccount())
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_qq_waiting_manual_login)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_qq_refresh_login)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_qq_login)).performClick()
        compose.waitUntil("manual login is requested", timeoutMillis = 5_000) { requested.get() != null }
        assertEquals("main:$QqPluginId", requested.get())

        compose.runOnIdle {
            runtime.value = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, progressPercent = 100)
        }
        compose.onNodeWithText(label(R.string.elym_qq_waiting_login)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_qq_refresh_login)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_qq_login)).assertDoesNotExist()

        compose.runOnIdle {
            runtime.value = PlatformRuntimeState(
                PlatformRuntimePhase.WAITING_FOR_LOGIN,
                progressPercent = 100,
                loginChallenge = PlatformLoginChallenge(PlatformQrMatrix.copyOf(21, List(21 * 21) { it % 9 == 0 })),
            )
        }
        compose.onNodeWithContentDescription(label(R.string.elym_qq_login_qr)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_qq_refresh_login)).assertIsDisplayed()
    }

    @Test
    fun manualLoginShowsSpecificRejectionAndOnlyKnownDelay() {
        val requests = AtomicInteger()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult =
                    when (requests.incrementAndGet()) {
                        1 -> PlatformUiActionResult.Rejected(PlatformUiFailure.LoginFailed, Reason.COOLDOWN, 12)
                        2 -> PlatformUiActionResult.Rejected(PlatformUiFailure.LoginFailed, Reason.ACCESS_DENIED)
                        else -> PlatformUiActionResult.Rejected(PlatformUiFailure.LoginFailed)
                    }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(
                        model, "main", PlatformConnectionState(
                            QqPluginId, true, PlatformAvailability.Active,
                            PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN),
                        ), current = true, back = {}, onPlugins = null, accountState = qqAccount(),
                    )
                }
            }
        }
        val login = compose.onNodeWithText(label(R.string.elym_qq_login))
        val close = compose.onNodeWithText(label(R.string.elym_close))
        val timed = compose.activity.resources.getQuantityString(R.plurals.elym_qq_login_retry_after, 12, 12)
        login.performScrollTo().performClick()
        compose.onNodeWithText(timed).assertIsDisplayed()
        close.performClick()
        login.performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_login_access_denied)).assertIsDisplayed()
        close.performClick()
        login.performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_login_failed)).assertIsDisplayed()
        assertEquals(3, requests.get())
    }

    @Test
    fun changingFromLoginToConnectedRemovesTheQr() {
        val challenge = PlatformLoginChallenge(PlatformQrMatrix.copyOf(21, List(21 * 21) { it % 9 == 0 }))
        val runtime = mutableStateOf(PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = challenge))
        compose.activityRule.scenario.onActivity { activity ->
            val service = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, runtime.value),
                        current = true, back = {}, onPlugins = null, accountState = qqAccount())
                }
            }
        }
        val qr = compose.onNodeWithContentDescription(label(R.string.elym_qq_login_qr))
        qr.assertIsDisplayed()
        compose.runOnIdle {
            runtime.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING, accountId = "1000")
        }
        qr.assertDoesNotExist()
        compose.onNodeWithText(label(R.string.pa_auth)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertDoesNotExist()
        compose.runOnIdle {
            runtime.value = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "1000")
        }
        compose.onNodeWithText(label(R.string.elym_qq_connected)).assertIsDisplayed()
        qr.assertDoesNotExist()
    }

    @Test
    fun externalConversationKeepsHistoryVisibleWithoutComposerOrEditMenu() {
        val message = "External test history"
        val persona = PersonaCard(id = "test-persona", name = "Test Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override fun conversation(sessionId: String) = flowOf(Conversation(
                    readOnly = true, platformChannelId = QqPluginId,
                    messages = listOf(ChatMessage(id = "test-message", text = message)),
                ))
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    ChatPage(model, persona, "test-session", "External test conversation", false, listOf(persona), {}, true,
                        onSessions = {}, onEdit = {}, onDelete = {}, onRename = {})
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_qq_read_only)).assertIsDisplayed()
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_type_message)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.elym_send)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.elym_chat_menu)).assertDoesNotExist()
    }

    @Test
    fun mentionOnlySwitchSavesOnlyItsPolicyFieldImmediately() {
        val settings = QqPlatformSettings(wakeWords = listOf("wake"))
        val saved = AtomicReference<QqPlatformSettingsSnapshot?>()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPolicyEditor(QqPlatformSettingsSnapshot(3, settings), busy = false, failure = null, dismiss = {}) { revision, draft ->
                        val snapshot = QqPlatformSettingsSnapshot(revision + 1, draft)
                        saved.set(snapshot)
                        QqPlatformSettingsUiResult.Saved(snapshot)
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.qr_wake)).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_group_at)).performScrollTo()
            .assertIsOn().performClick().assertIsOff()
        compose.waitUntil("QQ policy change is saved", timeoutMillis = 5_000) { saved.get() != null }
        compose.runOnIdle {
            assertEquals(QqPlatformSettingsSnapshot(4, settings.copy(replyOnAtOnlyEnabled = false)), saved.get())
        }
    }

    @Test
    fun externalPolicyUpdateConflictsAndReloadsLatestSettingsWhenRulesReopen() {
        val initial = QqPlatformSettingsSnapshot(3, QqPlatformSettings())
        val latest = initial.copy(
            revision = 4,
            settings = initial.settings.copy(
                allowedUserIds = setOf("2000"),
                whitelistEnabled = false,
            ),
        )
        val policy = MutableStateFlow(qqAccount(initial))
        val request = AtomicReference<PlatformAccountPolicySnapshot>()
        val current = mutableStateOf(true)
        val entry = mutableIntStateOf(0)
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun listQqObservedUsers(sessionId: String) =
                    QqDirectoryResult.Available(listOf(QqDirectoryEntry("1000", "Test friend")))

                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    request.set(PlatformAccountPolicySnapshot(requireNotNull(expectedRevision), settings))
                    return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    val policyState = policy.collectAsState()
                    key(entry.intValue) {
                        QqRulesScreen(
                            model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                            current = current.value, back = { current.value = false }, accountState = policyState.value,
                        )
                    }
                }
            }
        }

        val whitelist = compose.onNodeWithContentDescription(label(R.string.elym_qq_allow_list))
        whitelist.performScrollTo().assertIsOn()
        compose.onNodeWithText(label(R.string.elym_qq_allowed_senders)).performScrollTo().performClick()
        compose.onNodeWithText("Test friend").performScrollTo().performClick()
        compose.runOnIdle { policy.value = qqAccount(latest) }
        compose.onNodeWithText("Test friend").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.qr_save)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).performScrollTo().assertIsDisplayed()
        whitelist.performScrollTo().assertIsOff()
        assertEquals(
            qqAccount(initial.copy(settings = initial.settings.copy(allowedUserIds = setOf("1000")))).policy,
            request.get(),
        )

        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            entry.intValue += 1
            current.value = true
        }
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertDoesNotExist()
        whitelist.performScrollTo().assertIsOff()
    }

    @Test
    fun stoppedQqOpensRulesFromTheExistingSubscriptionAndSavesAManualId() {
        val initial = QqPlatformSettingsSnapshot(3, QqPlatformSettings(
            commandAliases = mapOf("guide" to "help"),
            privateRateLimit = QqPlatformRateLimitSettings(1000L, 2, QqPlatformRateLimitStrategy.DROP, 0, 1L),
            groupRateLimit = QqPlatformRateLimitSettings(5000L, 3, QqPlatformRateLimitStrategy.STASH, 10, 60000L),
        ))
        val policy = MutableStateFlow(qqAccount(initial).copy(editingAccountId = "2000"))
        val subscriptions = AtomicInteger()
        val request = AtomicReference<PlatformAccountPolicySnapshot>()
        val modelOwner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val mainSession = flowOf(ConversationSummary("main", "test-persona", "Test conversation"))
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))

                override fun platformConnections(sessionId: String) = flowOf(
                    PlatformConnectionsState(
                        authorized = true,
                        restorationComplete = true,
                        connections = listOf(
                            PlatformConnectionState(
                                QqPluginId, enabled = true, availability = PlatformAvailability.Active,
                                runtime = PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
                            ),
                        ),
                    ),
                )

                override fun platformAccountSettings(sessionId: String, pluginId: String) = flow {
                    subscriptions.incrementAndGet()
                    emitAll(policy)
                }

                override suspend fun listQqObservedUsers(sessionId: String) =
                    QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)

                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    assertEquals("main", sessionId)
                    assertEquals("2000", accountId)
                    request.set(PlatformAccountPolicySnapshot(requireNotNull(expectedRevision), settings))
                    val saved = PlatformAccountPolicySnapshot(requireNotNull(expectedRevision) + 1, settings)
                    policy.value = policy.value.copy(policy = saved)
                    return PlatformUiActionResult.Completed
                }
            }
            activity.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides modelOwner) {
                    ElymBotApp(service, AppearanceMode.LIGHT, darkTheme = false, onAppearanceModeChange = {})
                }
            }
        }

        try {
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onNode(tab and hasText(label(R.string.elym_platform))).performClick()
            compose.onNodeWithText(label(R.string.pa_qq)).performClick()
            compose.onNodeWithText(label(R.string.pa_start)).assertIsDisplayed()

            compose.onNodeWithText("2000").assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_tools)).assertDoesNotExist()
            val editRules = compose.onNodeWithText(label(R.string.pa_rules)).performScrollTo()
            compose.mainClock.autoAdvance = false
            try {
                editRules.performClick()
                compose.mainClock.advanceTimeBy(64)
                compose.onNodeWithContentDescription(label(R.string.elym_qq_allow_list)).assertExists()
                compose.onNodeWithText(label(R.string.elym_qq_settings_unavailable)).assertDoesNotExist()
                assertEquals(1, subscriptions.get())
            } finally {
                compose.mainClock.autoAdvance = true
            }

            compose.onNodeWithText(label(R.string.elym_qq_allowed_senders)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(label(R.string.elym_qq_dir_search_or_add_user)).performTextInput("1000")
            compose.onNode(hasText(label(R.string.elym_qq_dir_add)) and isEnabled()).performClick()
            compose.onNodeWithText(label(R.string.qr_save)).performScrollTo().performClick()
            compose.waitUntil("manual QQ sender is saved", timeoutMillis = 5_000) { request.get() != null }
            compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
            compose.onNodeWithText(label(R.string.pa_rules)).assertIsDisplayed()
            assertEquals(qqAccount(initial.copy(settings = initial.settings.copy(allowedUserIds = setOf("1000")))).policy, request.get())
        } finally {
            compose.runOnIdle { modelOwner.viewModelStore.clear() }
        }
    }

    @Test
    fun aliasesAndRateUseHostRevisionAndPreserveDisabledCommands() {
        val account = qqAccount()
        val initial = requireNotNull(account.policy)
        val prior = initial.settings.rules.copy(commandsTrigger = false, commandsAdminOnly = false)
        val live = MutableStateFlow(account.copy(policy = initial.copy(settings = initial.settings.copy(rules = prior))))
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    val current = requireNotNull(live.value.policy)
                    check(installation == account.installation && expectedRevision == current.revision)
                    live.value = live.value.copy(policy = current.copy(revision = current.revision + 1, settings = settings))
                    return PlatformUiActionResult.Completed
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqRulesScreen(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, accountState = live.collectAsState().value,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(label(R.string.elym_qq_hint_alias)).performScrollTo().performTextInput("guide")
        compose.onNodeWithContentDescription(label(R.string.elym_qq_hint_command)).performScrollTo().performTextInput("help")
        compose.onNodeWithText(label(R.string.elym_qq_dir_add)).performScrollTo().performClick()
        compose.waitUntil(5000) { live.value.policy?.revision == 4L }
        compose.onNodeWithText("guide=help").assertExists()
        compose.onNodeWithText(label(R.string.qr_rate)).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_private_rate)).performScrollTo().performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_rate_window)).performScrollTo().performTextInput("1000")
        compose.onNodeWithContentDescription(label(R.string.elym_qq_rate_messages)).performScrollTo().performTextInput("3")
        compose.waitUntil(5000) { live.value.policy?.revision == 5L }
        val rate = QqPlatformRateLimitSettings(1000L, 3, QqPlatformRateLimitStrategy.DROP, 0, 1L)
        assertEquals(
            prior.copy(commandAliases = mapOf("guide" to "help"),
                privateRateLimit = QqPlatformSettings(privateRateLimit = rate).toPlatformAdmissionRules().privateRateLimit),
            live.value.policy?.settings?.rules,
        )
    }

    @Test
    fun commandSwitchesRequireSavedTypeAndRetryFromLatestRevision() {
        val base = qqAccount()
        val initial = requireNotNull(base.policy)
        val rules = initial.settings.rules
        val live = MutableStateFlow(base.copy(policy = null))
        var stored = PlatformAccountPolicySnapshot(4, initial.settings.copy(rules = rules.copy(commandsAdminOnly = false)))
        val requests = mutableListOf<PlatformAccountPolicySnapshot>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    check(sessionId == "main" && installation == base.installation && accountId == null)
                    requests += PlatformAccountPolicySnapshot(requireNotNull(expectedRevision), settings)
                    val accepted = expectedRevision == stored.revision
                    if (accepted) stored = PlatformAccountPolicySnapshot(stored.revision + 1, settings)
                    live.value = base.copy(policy = stored)
                    return if (accepted) PlatformUiActionResult.Completed
                    else PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    QqRulesScreen(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, accountState = live.collectAsState().value,
                    )
                }
            }
        }
        val admins = compose.onNodeWithContentDescription(label(R.string.elym_qq_plugin_commands_admin_only))
        val denied = compose.onNodeWithContentDescription(label(R.string.elym_qq_reply_permission_denied))
        val enabled = compose.onNodeWithContentDescription(label(R.string.qq_commands_enabled))
        admins.assertDoesNotExist()
        denied.assertDoesNotExist()
        compose.runOnIdle { live.value = base }
        admins.performScrollTo().assertIsOn()
        denied.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).performScrollTo().assertIsDisplayed()
        admins.performScrollTo().assertIsOff()
        denied.performScrollTo().assertIsOff().performClick().assertIsOn()
        admins.performScrollTo().performClick().assertIsOn()
        denied.assertIsOn()
        enabled.performScrollTo().assertIsOn().performClick().assertIsOff()
        admins.assertIsNotEnabled()
        denied.assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf(3L, 4L, 5L, 6L), requests.map { it.revision })
            assertEquals(rules.copy(commandsAdminOnly = false, replyWhenPermissionDenied = true), requests[1].settings.rules)
            assertEquals(initial.settings.copy(rules = rules.copy(commandsTrigger = false, replyWhenPermissionDenied = true)), stored.settings)
        }
    }

    @Test
    fun autoLoginSwitchRequiresCapabilityFollowsPersistentSnapshotAndTracksRevisionAndInstallation() {
        data class AutoLoginRequest(
            val sessionId: String,
            val installation: ToolInstallationIdentity,
            val revision: Long,
            val enabled: Boolean,
        )

        val identity1 = ToolInstallationIdentity(QqPluginId, "test-installation-1")
        val identity2 = ToolInstallationIdentity(QqPluginId, "test-installation-2")
        val rules = QqPlatformSettingsSnapshot(3, QqPlatformSettings())
        val commandSnapshot = QqPlatformCommandSettingsSnapshot(7, QqPlatformCommandSettings())
        val staleInitial = QqAutoLoginSettingsSnapshot(revision = 5, enabled = true)
        var currentIdentity = identity1
        var stored = QqAutoLoginSettingsSnapshot(revision = 6, enabled = true)
        val policy = MutableStateFlow(
            QqPlatformSettingsUiState(
                available = true,
                snapshot = rules,
                commandSettings = QqPlatformCommandSettingsUiState(identity1, commandSnapshot),
                autoLoginSettings = null,
            ),
        )
        val requests = mutableListOf<AutoLoginRequest>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun updateQqAutoLoginSettings(
                    sessionId: String,
                    expectedInstallation: ToolInstallationIdentity,
                    expectedRevision: Long,
                    enabled: Boolean,
                ): PlatformUiActionResult {
                    requests += AutoLoginRequest(sessionId, expectedInstallation, expectedRevision, enabled)
                    val accepted = expectedInstallation == currentIdentity && expectedRevision == stored.revision
                    if (accepted) stored = QqAutoLoginSettingsSnapshot(expectedRevision + 1, enabled)
                    policy.value = policy.value.copy(
                        autoLoginSettings = QqPlatformAutoLoginSettingsUiState(currentIdentity, stored),
                    )
                    return if (accepted) PlatformUiActionResult.Completed
                    else PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, onPlugins = null,
                        policyState = policy.collectAsState().value,
                        accountState = qqAccount(), onEditRules = {},
                    )
                }
            }
        }

        val denied = compose.onNodeWithContentDescription(label(R.string.elym_qq_reply_permission_denied))
        val autoLogin = compose.onNodeWithContentDescription(label(R.string.elym_qq_auto_login))
        compose.onNodeWithText(label(R.string.pa_rules)).performScrollTo().assertIsDisplayed()
        denied.assertDoesNotExist()
        autoLogin.assertDoesNotExist()

        compose.runOnIdle {
            policy.value = policy.value.copy(
                autoLoginSettings = QqPlatformAutoLoginSettingsUiState(identity1, staleInitial),
            )
        }
        autoLogin.performScrollTo().assertIsDisplayed().assertIsOn()
        autoLogin.performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        autoLogin.performScrollTo().assertIsOn()

        autoLogin.performClick()
        autoLogin.performScrollTo().assertIsOff()

        compose.runOnIdle {
            currentIdentity = identity2
            stored = QqAutoLoginSettingsSnapshot(revision = 1, enabled = false)
            policy.value = policy.value.copy(
                commandSettings = null,
                autoLoginSettings = QqPlatformAutoLoginSettingsUiState(identity2, stored),
            )
        }
        autoLogin.performScrollTo().assertIsDisplayed().assertIsOff()
        autoLogin.performClick()
        autoLogin.performScrollTo().assertIsOn()

        compose.runOnIdle {
            policy.value = policy.value.copy(available = false)
        }
        compose.onNodeWithText(label(R.string.pa_rules)).assertExists()
        autoLogin.performScrollTo().assertIsDisplayed().assertIsOn().assertIsEnabled()
        compose.runOnIdle {
            policy.value = policy.value.copy(autoLoginSettings = null)
        }
        autoLogin.assertDoesNotExist()

        compose.runOnIdle {
            assertEquals(
                listOf(
                    AutoLoginRequest("main", identity1, 5L, false),
                    AutoLoginRequest("main", identity1, 6L, false),
                    AutoLoginRequest("main", identity2, 1L, true),
                ),
                requests,
            )
        }
    }

    @Test
    fun autoLoginSwitchDeduplicatesInFlightSubmitAndKeepsHostSnapshotOnRejection() {
        val identity = ToolInstallationIdentity(QqPluginId, "test-installation")
        val initial = QqAutoLoginSettingsSnapshot(revision = 2, enabled = true)
        val policy = MutableStateFlow(
            QqPlatformSettingsUiState(
                available = false,
                autoLoginSettings = QqPlatformAutoLoginSettingsUiState(identity, initial),
            ),
        )
        val pendingResult = CompletableDeferred<PlatformUiActionResult>()
        val requestCount = AtomicInteger()
        val lastEnabled = AtomicReference<Boolean?>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun updateQqAutoLoginSettings(
                    sessionId: String,
                    expectedInstallation: ToolInstallationIdentity,
                    expectedRevision: Long,
                    enabled: Boolean,
                ): PlatformUiActionResult {
                    assertEquals("main", sessionId)
                    assertEquals(identity, expectedInstallation)
                    assertEquals(initial.revision, expectedRevision)
                    lastEnabled.set(enabled)
                    requestCount.incrementAndGet()
                    return pendingResult.await()
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, onPlugins = null,
                        policyState = policy.collectAsState().value,
                        accountState = qqAccount(), onEditRules = {},
                    )
                }
            }
        }

        val autoLogin = compose.onNodeWithContentDescription(label(R.string.elym_qq_auto_login))
        autoLogin.performScrollTo().assertIsDisplayed().assertIsOn().assertIsEnabled().performClick()
        compose.waitUntil("auto-login request is in flight", timeoutMillis = 5_000) { requestCount.get() == 1 }

        autoLogin.assertIsOn().assertIsNotEnabled()
        assertEquals(false, lastEnabled.get())
        assertEquals(1, requestCount.get())

        pendingResult.complete(PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable))
        compose.onNodeWithText(label(R.string.elym_qq_settings_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        autoLogin.performScrollTo().assertIsOn().assertIsEnabled()
        assertEquals(1, requestCount.get())
    }

    @Test
    fun externalReadOnlyConversationAlignsIncomingLeftAndAgentRight() {
        val incoming = "Incoming QQ message"
        val reply = "Agent QQ reply"
        val persona = PersonaCard(id = "test-persona", name = "Test Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override fun conversation(sessionId: String) = flowOf(
                    Conversation(
                        readOnly = true,
                        platformChannelId = QqPluginId,
                        externalConversationKind = ExternalConversationKind.GROUP,
                        messages = listOf(
                            ChatMessage(id = "in-1", text = incoming, assistant = false, author = "Alice"),
                            ChatMessage(id = "out-1", text = reply, assistant = true, author = persona.name),
                        ),
                    ),
                )
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    ChatPage(
                        model, persona, "group-1", "Test Group", false, listOf(persona), {}, true,
                        onSessions = {}, onEdit = {}, onDelete = {}, onRename = {},
                    )
                }
            }
        }
        val incomingBounds = compose.onNodeWithText(incoming).getUnclippedBoundsInRoot()
        val replyBounds = compose.onNodeWithText(reply).getUnclippedBoundsInRoot()
        assertTrue(incomingBounds.left < replyBounds.left)
        compose.onNodeWithText("Alice").assertIsDisplayed()
    }

    @Test
    fun policyEditorDisplaysSpecificRejectionReason() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPolicyEditor(
                        original = QqPlatformSettingsSnapshot(1, QqPlatformSettings()),
                        busy = false,
                        failure = PlatformUiFailure.InvalidBinding,
                        rejection = QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS,
                        dismiss = {},
                    ) { _, _ ->
                        QqPlatformSettingsUiResult.Rejected(
                            PlatformUiFailure.InvalidBinding,
                            QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_qq_reject_invalid_alias))
            .assertExists()
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun platformSplitFabSurfacesSkipAndFailureOutcomesTruthfully() {
        val state = PlatformConnectionsState(
            authorized = true,
            restorationComplete = true,
            connections = listOf(
                PlatformConnectionState(QqPluginId, enabled = true, availability = PlatformAvailability.Active),
            ),
        )
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun startSelectedPlatforms(sessionId: String) = PlatformBatchActionResult(
                    PlatformBatchAction.Start,
                    listOf(PlatformBatchActionOutcome.Skipped(null, PlatformBatchSkipReason.NoSelection)),
                )
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    PlatformPage(
                        state = state,
                        current = true,
                        footerClearance = 0.dp,
                        onQq = {},
                        onPlugins = null,
                        model = model,
                        sessionId = "main",
                        selectedLaunchIds = emptySet(),
                    )
                }
            }
        }
        compose.onNodeWithText(label(R.string.elym_platform_quick_start)).performClick()
        compose.onNodeWithText(label(R.string.elym_platform_skip_no_selection)).assertIsDisplayed()
    }

    @Test
    fun emptyPlatformListShowsAdviceWithoutLaunchControls() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        compose.activityRule.scenario.onActivity { activity ->
            val model = ElymBotViewModel((activity.application as ElymBotApplication).uiService)
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    androidx.compose.material3.Surface(
                        androidx.compose.ui.Modifier.safeDrawingPadding(), color = com.elymbot.android.ui.Paper,
                    ) {
                        PlatformPage(
                            PlatformConnectionsState(authorized = true, restorationComplete = true),
                            current = true, footerClearance = 0.dp, onQq = {}, onPlugins = null,
                            model = model, sessionId = "main",
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(label(R.string.elym_platform_pick_desc)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.pa_performance)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.pa_performance)).performClick()
        compose.onNodeWithText(label(R.string.pa_chip_8_elite_gen_5), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_save)).assertDoesNotExist()
        if (args.getString("accountScreen") == "performance") {
            android.os.SystemClock.sleep(6000)
        }
    }

    @Test
    fun overlappingPlatformSelectionsBothPersist() {
        val another = "test-platform"
        val selected = MutableStateFlow(emptySet<String>())
        val releaseFirstWrite = CompletableDeferred<Unit>()
        val state = PlatformConnectionsState(
            authorized = true,
            restorationComplete = true,
            connections = listOf(QqPluginId, another).map { id ->
                PlatformConnectionState(id, enabled = true, availability = PlatformAvailability.Active)
            },
        )
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val selectedLaunchPlatformIds = selected

                override suspend fun setSelectedLaunchPlatformIds(
                    sessionId: String,
                    pluginIds: Set<String>,
                ): PlatformUiActionResult {
                    if (pluginIds == setOf(QqPluginId)) releaseFirstWrite.await()
                    selected.value = pluginIds
                    return PlatformUiActionResult.Completed
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    PlatformPage(
                        state, current = true, footerClearance = 0.dp, onQq = {}, onPlugins = null,
                        model = model, sessionId = "main", selectedLaunchIds = emptySet(),
                    )
                }
            }
        }

        compose.onNodeWithContentDescription(label(R.string.elym_platform_pick_desc)).performClick()
        val choice = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        compose.onNode(choice and hasText(label(R.string.pa_qq))).performClick()
        compose.onNode(choice and hasText(another)).performClick()
        releaseFirstWrite.complete(Unit)
        compose.waitUntil { selected.value == setOf(QqPluginId, another) }
    }

    @Test
    fun syntheticAccountPages() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val screen = args.getString("accountScreen")
        if (screen == "platform") {
            showPlatformList(args.getString("accountDark") == "true")
            return
        }
        val ready = CompletableDeferred<Unit>()
        val shared = screen in setOf("sharedHosting", "sharedManual", "sharedWindow", "sharedAlways", "online")
        val expectedType = if (shared) PlatformAccountType.SHARED else PlatformAccountType.BOT
        val scope = ToolPermissionAccountScope(QqPluginId, "test-installation", "1000")
        val ids = listOf("qq_friends", "qq_group_members", "qq_send", "qq_share", "qq_resource_read")
        val account = mutableStateOf(qqAccount().copy(policy = null, capabilities = PlatformCapabilities(
            accountTypes = PlatformAccountType.entries.toSet(),
            scenes = listOf(com.elymbot.core.contract.PlatformMessageScene.PRIVATE, com.elymbot.core.contract.PlatformMessageScene.GROUP)
                .associateWith { com.elymbot.core.contract.PlatformSceneCapability(receive = true, send = true) },
        )))
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(object : ElymBotUiService by origin {
                override val personas = flowOf(listOf(PersonaCard(id = "fixture", name = "Test persona")))
                override val toolPermissionCatalog = flowOf(ids.map { id ->
                    ToolPermissionCatalogItem(id, id, ToolScope.entries.toSet(), PluginToolAvailability.AVAILABLE,
                        if (id == "qq_send") PluginToolAccess.PLATFORM_ACTION else PluginToolAccess.ACCOUNT_READ, scope, accountEnabled = id != "qq_share")
                })
                override val toolPermissions = flowOf(ids.filterNot { it == "qq_send" }.associate {
                    ToolPermissionKey(it, ToolPermissionSource.PLATFORM_OWNER, scope) to ToolPermissionLevel.ALLOW
                })
                override suspend fun savePlatformAccountSettings(
                    sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
                    expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean,
                ): PlatformUiActionResult {
                    check(settings.type == expectedType && expectedRevision == account.value.policy?.revision)
                    if (expectedRevision == null) check(settings == platformAccountDefaults(expectedType, qq = true))
                    account.value = account.value.copy(policy = PlatformAccountPolicySnapshot((expectedRevision ?: 0) + 1, settings))
                    return PlatformUiActionResult.Completed
                }
                override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
                    check(account.value.policy?.settings?.type == expectedType)
                    ready.await()
                    account.value = account.value.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN,
                        loginChallenge = PlatformLoginChallenge(PlatformQrMatrix.copyOf(21, List(441) { it % 9 == 0 }))))
                    return PlatformUiActionResult.Completed
                }
            })
            activity.setContent {
                ElymBotTheme(dark = args.getString("accountDark") == "true", reducedMotion = true) {
                    androidx.compose.material3.Surface(androidx.compose.ui.Modifier.safeDrawingPadding(), color = com.elymbot.android.ui.Paper) {
                        val live = account.value
                        QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, live.runtime),
                            current = true, back = {}, onPlugins = null, accountState = live, onEditRules = {},
                            policyState = QqPlatformSettingsUiState(available = true, autoLoginSettings =
                                QqPlatformAutoLoginSettingsUiState(live.installation, QqAutoLoginSettingsSnapshot(1, true))))
                    }
                }
            }
        }
        fun show(name: String) {
            if (name != screen) return
            compose.waitForIdle()
            android.os.SystemClock.sleep(6000)
        }
        fun tap(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.pa_first)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pa_special)).assertIsDisplayed()
        show("detail")
        tap(R.string.pa_begin)
        compose.onNodeWithText(label(R.string.pa_shared)).assertExists()
        show("first")
        tap(if (shared) R.string.pa_shared else R.string.pa_bot)
        val meter = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        fun loading() {
            compose.onNode(meter).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_type)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.pa_start)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_cancel)).assertIsEnabled()
        }
        fun serviceStage() {
            compose.onNodeWithText(label(R.string.elym_qq_stage_starting_guest)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_qq_startup_notice_foreground)).assertIsDisplayed()
        }
        fun cancelBounds() = compose.onNodeWithText(label(R.string.elym_cancel)).fetchSemanticsNode().boundsInRoot
        loading()
        serviceStage()
        val initialCancel = cancelBounds()
        val initialBar = compose.onNode(meter).fetchSemanticsNode()
        val barCenter = initialBar.boundsInRoot.center
        assertEquals(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate,
            initialBar.config[SemanticsProperties.ProgressBarRangeInfo])
        compose.onNodeWithText("%", substring = true).assertDoesNotExist()
        show("loading")
        for (phase in listOf(PlatformRuntimePhase.PREPARING, PlatformRuntimePhase.STARTING, PlatformRuntimePhase.CONNECTING)) {
            compose.runOnIdle { account.value = account.value.copy(runtime = PlatformRuntimeState(phase)) }
            loading()
            if (phase == PlatformRuntimePhase.STARTING) serviceStage()
            val notice = if (phase == PlatformRuntimePhase.CONNECTING) R.string.elym_qq_startup_notice_connecting
                else R.string.elym_qq_startup_notice_foreground
            compose.onNodeWithText(label(notice)).assertIsDisplayed()
        }
        compose.runOnIdle {
            account.value = account.value.copy(runtime = PlatformRuntimeState(PlatformRuntimePhase.STARTING, 45))
        }
        loading()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_progress_approx_percent, 45)).assertIsDisplayed()
        serviceStage()
        assertEquals(initialCancel, cancelBounds())
        assertEquals(barCenter, compose.onNode(meter).fetchSemanticsNode().boundsInRoot.center)
        show("starting")
        ready.complete(Unit)
        compose.onNode(meter).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_login_qr)).assertIsDisplayed()
        show("login")
        compose.runOnIdle {
            account.value = account.value.connectedFixture()
        }
        compose.onNodeWithText("1000").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_login_qr)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_auto_login)).assertIsOn()
        compose.onNodeWithText(compose.activity.getString(R.string.qr_granted, 4, 5)).assertExists()
        show("online")
        if (shared) {
            tap(R.string.pa_host_page)
            val auto = compose.onNodeWithContentDescription(label(R.string.pa_auto))
            auto.assertIsOff()
            compose.onNodeWithText(label(R.string.pa_always)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.pa_unsaved)).assertDoesNotExist()
            show("sharedManual")
            auto.performClick()
            auto.assertIsOn()
            compose.onNodeWithText(label(R.string.pa_always)).assertIsSelected()
            show("sharedAlways")
            tap(R.string.pa_window)
            compose.onNodeWithText(label(R.string.pa_from)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_until)).assertIsDisplayed()
            show("sharedWindow")
            tap(R.string.pa_timeout)
            compose.onNodeWithText(label(R.string.pa_from)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.pa_timeout)).assertIsSelected()
            compose.onNodeWithText(label(R.string.pa_unanswered)).assertExists()
            compose.onNodeWithText(label(R.string.pa_pause_hosting)).assertIsEnabled()
            compose.onNodeWithText(label(R.string.pa_unanswered)).performScrollTo()
            show("sharedHosting")
            compose.onNodeWithText(label(R.string.elym_save)).assertDoesNotExist()
            auto.performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.pa_timeout)).assertDoesNotExist()
            compose.runOnIdle { check(!requireNotNull(account.value.policy).settings.hosting.autoReplyEnabled) }
            auto.performClick()
            compose.onNodeWithText(label(R.string.pa_timeout)).assertIsSelected()
            return
        }
        for ((id, name) in listOf(R.string.pa_type to "type", R.string.pa_owner to "owner",
            R.string.pa_persona_page to "persona", R.string.pa_host_page to "hosting")) {
            tap(id)
            compose.onNodeWithText(label(if (id == R.string.pa_type) R.string.pa_shared else id)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.pa_signed_out)).assertDoesNotExist()
            if (name == "owner") compose.onNodeWithText("1000").assertIsDisplayed()
            if (name == "hosting") {
                compose.onNodeWithText(label(R.string.pa_always)).assertIsSelected()
                tap(R.string.pa_window)
                tap(R.string.pa_always)
                compose.onNodeWithText(label(R.string.pa_timeout)).assertExists()
                compose.onNodeWithText(label(R.string.pa_pause_hosting)).assertIsEnabled()
            }
            show(name)
            if (name == "type") {
                tap(R.string.pa_shared)
                show("typeConfirm")
                compose.onNodeWithText(label(R.string.elym_cancel)).performClick()
            }
            compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
            compose.onNodeWithText(label(R.string.elym_qq_account_connection)).assertExists()
        }
    }

    private fun PlatformAccountUiState.connectedFixture() = copy(
        accountId = "1000",
        editingAccountId = "1000",
        runtime = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "1000"),
    )

    private fun showPlatformList(dark: Boolean) {
        val live = qqAccount().connectedFixture()
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val mainSession = flowOf(ConversationSummary("main", "fixture", "Fixture"))
                override val personas = flowOf(listOf(PersonaCard(id = "fixture", name = "Test persona")))
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override val selectedLaunchPlatformIds = flowOf(setOf(QqPluginId))
                override fun platformAccountSettings(sessionId: String, pluginId: String) = flowOf(live)
                override fun qqPlatformSettings(sessionId: String) = flowOf(QqPlatformSettingsUiState())
                override fun platformConnections(sessionId: String) = flowOf(
                    PlatformConnectionsState(true, true, listOf(
                        PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, live.runtime),
                    )),
                )
            }
            activity.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                    ElymBotApp(service, if (dark) AppearanceMode.DARK else AppearanceMode.LIGHT,
                        darkTheme = dark, onAppearanceModeChange = {})
                }
            }
        }
        try {
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onNode(tab and hasText(label(R.string.elym_platform))).performClick()
            compose.onNodeWithText(label(R.string.pa_qq)).assertIsDisplayed()
            compose.onNodeWithText("1000").assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.elym_platform_pick_desc)).assertIsDisplayed()
            compose.waitForIdle()
            android.os.SystemClock.sleep(6000)
        } finally {
            compose.runOnIdle { owner.viewModelStore.clear() }
        }
    }

    private fun qqAccount(snapshot: QqPlatformSettingsSnapshot = QqPlatformSettingsSnapshot(3, QqPlatformSettings())) =
        PlatformAccountUiState(
            ToolInstallationIdentity(QqPluginId, "test-installation"), null,
            PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            PlatformCapabilities(accountTypes = PlatformAccountType.entries.toSet()),
            PlatformAccountPolicySnapshot(snapshot.revision, platformAccountDefaults(PlatformAccountType.SHARED, qq = true).copy(
                rules = snapshot.settings.toPlatformAdmissionRules(),
            )), null,
        )

    private fun label(resource: Int) = compose.activity.getString(resource)
}
