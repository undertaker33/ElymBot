package com.elymbot.android

import androidx.activity.compose.setContent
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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollTo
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
import com.elymbot.android.ui.QqAccountManagementUiState
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.core.contract.QqAccountDirectorySnapshot
import com.elymbot.core.contract.QqAccountRecord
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
        compose.onNodeWithText(label(R.string.elym_plugin_qq)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_no_platforms)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_platform_find_plugins)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_guide_activate_persona)).performClick()
        compose.onNodeWithContentDescription(label(R.string.elym_create_persona)).assertIsDisplayed()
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
                        current = true, back = {}, onPlugins = null)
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
    fun changingFromLoginToConnectedRemovesTheQr() {
        val challenge = PlatformLoginChallenge(PlatformQrMatrix.copyOf(21, List(21 * 21) { it % 9 == 0 }))
        val runtime = mutableStateOf(PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = challenge))
        compose.activityRule.scenario.onActivity { activity ->
            val service = (activity.application as ElymBotApplication).uiService
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active, runtime.value),
                        current = true, back = {}, onPlugins = null)
                }
            }
        }
        val qr = compose.onNodeWithContentDescription(label(R.string.elym_qq_login_qr))
        qr.assertIsDisplayed()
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
        compose.onNodeWithText(label(R.string.elym_qq_wake)).performClick()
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
                ignoreSelfMessageEnabled = true,
            ),
        )
        val policy = MutableStateFlow(QqPlatformSettingsUiState(available = true, snapshot = initial))
        val request = AtomicReference<QqPlatformSettingsSnapshot>()
        val current = mutableStateOf(true)
        val entry = mutableIntStateOf(0)
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun listQqFriends(sessionId: String) =
                    QqDirectoryResult.Available(listOf(QqDirectoryEntry("1000", "Test friend")))

                override suspend fun updateQqPlatformSettings(
                    sessionId: String,
                    expectedRevision: Long,
                    settings: QqPlatformSettings,
                ): QqPlatformSettingsUiResult {
                    request.set(QqPlatformSettingsSnapshot(expectedRevision, settings))
                    return QqPlatformSettingsUiResult.Conflict(latest)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    val policyState = policy.collectAsState()
                    key(entry.intValue) {
                        QqRulesScreen(
                            model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                            current = current.value, back = { current.value = false }, policyState = policyState.value,
                        )
                    }
                }
            }
        }

        val ignoreSelf = compose.onNodeWithContentDescription(label(R.string.elym_qq_ignore_self))
        ignoreSelf.performScrollTo().assertIsOff()
        compose.onNodeWithText(label(R.string.elym_qq_allowed_senders)).performScrollTo().performClick()
        compose.onNodeWithText("Test friend").performScrollTo().performClick()
        compose.runOnIdle { policy.value = policy.value.copy(snapshot = latest) }
        compose.onNodeWithText("Test friend").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_done)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).performScrollTo().assertIsDisplayed()
        ignoreSelf.performScrollTo().assertIsOn()
        assertEquals(
            initial.copy(settings = initial.settings.copy(allowedUserIds = setOf("1000"))),
            request.get(),
        )

        compose.onNodeWithContentDescription(label(R.string.elym_back)).performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            entry.intValue += 1
            current.value = true
        }
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertDoesNotExist()
        ignoreSelf.performScrollTo().assertIsOn()
    }

    @Test
    fun stoppedQqOpensRulesFromTheExistingSubscriptionAndSavesAManualId() {
        val initial = QqPlatformSettingsSnapshot(3, QqPlatformSettings())
        val policy = MutableStateFlow(QqPlatformSettingsUiState(available = true, snapshot = initial))
        val subscriptions = AtomicInteger()
        val request = AtomicReference<QqPlatformSettingsSnapshot>()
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

                override fun qqPlatformSettings(sessionId: String) = flow {
                    subscriptions.incrementAndGet()
                    emitAll(policy)
                }

                override suspend fun listQqFriends(sessionId: String) =
                    QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)

                override suspend fun updateQqPlatformSettings(
                    sessionId: String,
                    expectedRevision: Long,
                    settings: QqPlatformSettings,
                ): QqPlatformSettingsUiResult {
                    assertEquals("main", sessionId)
                    request.set(QqPlatformSettingsSnapshot(expectedRevision, settings))
                    val saved = QqPlatformSettingsSnapshot(expectedRevision + 1, settings)
                    policy.value = policy.value.copy(snapshot = saved)
                    return QqPlatformSettingsUiResult.Saved(saved)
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
            compose.onNodeWithText(label(R.string.elym_plugin_qq)).performClick()
            compose.onNodeWithText(label(R.string.elym_qq_start)).assertIsDisplayed()

            val editRules = compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).performScrollTo()
            compose.mainClock.autoAdvance = false
            try {
                editRules.performClick()
                compose.mainClock.advanceTimeBy(64)
                compose.onNodeWithContentDescription(label(R.string.elym_qq_ignore_self)).assertExists()
                compose.onNodeWithText(label(R.string.elym_qq_settings_unavailable)).assertDoesNotExist()
                assertEquals(1, subscriptions.get())
            } finally {
                compose.mainClock.autoAdvance = true
            }

            compose.onNodeWithText(label(R.string.elym_qq_allowed_senders)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(label(R.string.elym_qq_dir_search_or_add_user)).performTextInput("1000")
            compose.onNodeWithText(label(R.string.elym_qq_dir_add)).performClick()
            compose.onNodeWithText(label(R.string.elym_done)).performScrollTo().performClick()
            compose.waitUntil("manual QQ sender is saved", timeoutMillis = 5_000) { request.get() != null }
            compose.onNodeWithText(label(R.string.elym_back)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).assertIsDisplayed()
            assertEquals(initial.copy(settings = initial.settings.copy(allowedUserIds = setOf("1000"))), request.get())
        } finally {
            compose.runOnIdle { modelOwner.viewModelStore.clear() }
        }
    }

    @Test
    fun accountActionsFollowCapabilityAndRetryWithCurrentDirectory() {
        val identity = ToolInstallationIdentity(QqPluginId, "test-installation")
        val first = QqAccountRecord("first", "10001")
        val second = QqAccountRecord("second", "10002")
        val directory = QqAccountDirectorySnapshot(4, listOf(first, second), first.accountId)
        val policy = MutableStateFlow(QqPlatformSettingsUiState(available = true))
        val calls = mutableListOf<String>()
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun switchQqAccount(
                    sessionId: String, expectedInstallation: ToolInstallationIdentity,
                    recordId: String, expectedRevision: Long,
                ): PlatformUiActionResult {
                    assertEquals("main", sessionId)
                    assertEquals(identity, expectedInstallation)
                    calls += "switch:$recordId:$expectedRevision"
                    if (expectedRevision == 4L) {
                        policy.value = policy.value.copy(
                            accountManagement = QqAccountManagementUiState(identity, directory.copy(revision = 5)),
                        )
                        return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                    }
                    return PlatformUiActionResult.Completed
                }

                override suspend fun addQqAccountByQr(
                    sessionId: String, expectedInstallation: ToolInstallationIdentity, expectedRevision: Long,
                ): PlatformUiActionResult {
                    assertEquals(identity, expectedInstallation)
                    calls += "add:$expectedRevision"
                    return PlatformUiActionResult.Completed
                }

                override suspend fun removeQqAccountRecord(
                    sessionId: String, expectedInstallation: ToolInstallationIdentity,
                    recordId: String, expectedRevision: Long,
                ): PlatformUiActionResult {
                    assertEquals(identity, expectedInstallation)
                    calls += "remove:$recordId:$expectedRevision"
                    return PlatformUiActionResult.Completed
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    QqPlatformPage(
                        model, "main", PlatformConnectionState(QqPluginId, true, PlatformAvailability.Active),
                        current = true, back = {}, onPlugins = null, policyState = policy.collectAsState().value,
                    )
                }
            }
        }
        val open = compose.onNodeWithText(label(R.string.elym_qq_switch_account))
        val remove = compose.onNodeWithText(label(R.string.elym_qq_remove_record))
        val select = compose.onNodeWithText(compose.activity.getString(R.string.elym_qq_account, second.accountId))
        open.assertDoesNotExist()
        compose.runOnIdle {
            policy.value = policy.value.copy(
                available = false,
                accountManagement = QqAccountManagementUiState(identity, directory),
                autoLoginSettings = QqPlatformAutoLoginSettingsUiState(identity, QqAutoLoginSettingsSnapshot(1, true)),
            )
        }
        compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.elym_qq_auto_login)).assertIsEnabled().assertIsOn()
        compose.runOnIdle {
            policy.value = policy.value.copy(
                available = true,
                snapshot = QqPlatformSettingsSnapshot(3, QqPlatformSettings()),
            )
        }
        compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).assertDoesNotExist()
        open.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_qq_current_account, first.accountId))
            .assertIsDisplayed()
        remove.assertIsDisplayed()
        select.performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        open.performClick()
        select.performClick()
        open.performClick()
        compose.onNodeWithText(label(R.string.elym_qq_add_qr)).performClick()
        open.performClick()
        remove.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_qq_remove_local, second.accountId))
            .assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_cancel)).performClick()
        remove.performClick()
        remove.performClick()
        compose.runOnIdle {
            assertEquals(listOf("switch:second:4", "switch:second:5", "add:5", "remove:second:5"), calls)
        }
    }

    @Test
    fun commandSwitchesRequireCapabilityAndRetryFromLatestRevision() {
        val identity = ToolInstallationIdentity(QqPluginId, "test-installation")
        val rules = QqPlatformSettingsSnapshot(3, QqPlatformSettings())
        val initial = QqPlatformCommandSettingsSnapshot(7, QqPlatformCommandSettings())
        val current = QqPlatformCommandSettingsSnapshot(8, QqPlatformCommandSettings(pluginCommandsAdminOnlyEnabled = false))
        val policy = MutableStateFlow(QqPlatformSettingsUiState(available = true, snapshot = rules))
        val requests = mutableListOf<Pair<ToolInstallationIdentity, QqPlatformCommandSettingsSnapshot>>()
        var stored = current
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override suspend fun updateQqPlatformCommandSettings(
                    sessionId: String,
                    expectedInstallation: ToolInstallationIdentity,
                    expectedRevision: Long,
                    settings: QqPlatformCommandSettings,
                ): PlatformUiActionResult {
                    assertEquals("main", sessionId)
                    requests += expectedInstallation to QqPlatformCommandSettingsSnapshot(expectedRevision, settings)
                    val accepted = expectedRevision == stored.revision && expectedInstallation == identity
                    if (accepted) stored = QqPlatformCommandSettingsSnapshot(expectedRevision + 1, settings)
                    policy.value = policy.value.copy(commandSettings = QqPlatformCommandSettingsUiState(identity, stored))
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
                    )
                }
            }
        }
        val admins = compose.onNodeWithContentDescription(label(R.string.elym_qq_plugin_commands_admin_only))
        val denied = compose.onNodeWithContentDescription(label(R.string.elym_qq_reply_permission_denied))
        compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).assertIsDisplayed()
        admins.assertDoesNotExist()
        denied.assertDoesNotExist()
        compose.runOnIdle {
            policy.value = policy.value.copy(commandSettings = QqPlatformCommandSettingsUiState(identity, initial))
        }
        admins.performScrollTo().assertIsOn()
        denied.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(label(R.string.elym_qq_settings_conflict)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_close)).performClick()
        admins.performScrollTo().assertIsOff()
        denied.assertIsOff().performClick().assertIsOn()
        admins.performScrollTo().performClick().assertIsOn()
        denied.assertIsOn()
        compose.runOnIdle {
            assertEquals(
                listOf(
                    identity to initial.copy(settings = initial.settings.copy(replyWhenPermissionDenied = true)),
                    identity to current.copy(settings = current.settings.copy(replyWhenPermissionDenied = true)),
                    identity to QqPlatformCommandSettingsSnapshot(
                        9,
                        QqPlatformCommandSettings(
                            pluginCommandsAdminOnlyEnabled = true,
                            replyWhenPermissionDenied = true,
                        ),
                    ),
                ),
                requests,
            )
            assertEquals(rules, policy.value.snapshot)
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
                    )
                }
            }
        }

        val denied = compose.onNodeWithContentDescription(label(R.string.elym_qq_reply_permission_denied))
        val autoLogin = compose.onNodeWithContentDescription(label(R.string.elym_qq_auto_login))
        compose.onNodeWithText(label(R.string.elym_qq_edit_rules)).assertIsDisplayed()
        denied.performScrollTo().assertIsDisplayed()
        autoLogin.assertDoesNotExist()

        compose.runOnIdle {
            policy.value = policy.value.copy(
                autoLoginSettings = QqPlatformAutoLoginSettingsUiState(identity1, staleInitial),
            )
        }
        autoLogin.performScrollTo().assertIsDisplayed().assertIsOn()
        val deniedBounds = denied.getUnclippedBoundsInRoot()
        val autoLoginBounds = autoLogin.getUnclippedBoundsInRoot()
        assertTrue(deniedBounds.bottom <= autoLoginBounds.top)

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
        val rules = QqPlatformSettingsSnapshot(3, QqPlatformSettings())
        val initial = QqAutoLoginSettingsSnapshot(revision = 2, enabled = true)
        val policy = MutableStateFlow(
            QqPlatformSettingsUiState(
                available = true,
                snapshot = rules,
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
        compose.onNode(choice and hasText(label(R.string.elym_plugin_qq))).performClick()
        compose.onNode(choice and hasText(another)).performClick()
        releaseFirstWrite.complete(Unit)
        compose.waitUntil { selected.value == setOf(QqPluginId, another) }
    }

    private fun label(resource: Int) = compose.activity.getString(resource)
}
