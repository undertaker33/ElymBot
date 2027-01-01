package com.elymbot.android.heyboxqa

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.AppToolPermissionMatrix
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.ToolPermissionSourceSnapshot
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfiguration
import com.elymbot.android.runtime.pluginpackage.PluginInstanceAvailability
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.ui.CommunityAccount
import com.elymbot.android.ui.CommunityPlatformPage
import com.elymbot.android.ui.ChatToolTraceState
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.MessageStatus
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.communityDefaults
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** Opt-in QA for a disposable app, including explicitly selected manual login and read-only stages. */
@RunWith(AndroidJUnit4::class)
class HeyboxQaPluginFixtureTest {
    private val compose by lazy { createEmptyComposeRule() }

    // Manual stages never initialize Compose testing or its UI synchronization.
    @get:Rule
    val composeOnlyForOfflineUi = object : TestRule {
        override fun apply(base: Statement, description: Description): Statement {
            val stage = InstrumentationRegistry.getArguments().getString(STAGE_ARGUMENT)
            return if (description.methodName == "offlinePlatformUi" && stage == "offline") {
                compose.apply(base, description)
            } else base
        }
    }

    @Test
    fun offlinePlatformUi() = runBlocking {
        withFixture("offline") { fixture ->
            val ui = fixture.ui
            val live = withTimeout(UI_TIMEOUT_MS) {
                ui.platformAccountSettings(fixture.mainId, PLUGIN_ID).first { it != null }
            } ?: error("The installed platform account page is unavailable")
            assertEquals(PlatformRuntimePhase.STOPPED, live.runtime.phase)
            assertNull(live.accountId)
            assertNull(live.ownerActorId)
            assertEquals(setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT), live.supportedAccountTypes)
            val name = accountName(fixture, live)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openSharedAccount(fixture, name)
                assertAbsent(fixture.context, R.string.pa_owner, R.string.pa_bind_owner, R.string.pa_unbind,
                    R.string.pa_manual, R.string.pa_takeover, R.string.pa_manage, R.string.pa_logout)

                // Only the connected presentation is synthetic. The installation and prior navigation are real.
                val connected = live.copy(
                    accountId = SYNTHETIC_ACCOUNT,
                    editingAccountId = SYNTHETIC_ACCOUNT,
                    runtime = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = SYNTHETIC_ACCOUNT),
                    policy = PlatformAccountPolicySnapshot(1, communityDefaults(PlatformAccountType.SHARED)),
                )
                scenario.onActivity { activity ->
                    activity.setContent {
                        ElymBotTheme(dark = false, reducedMotion = true) {
                            CommunityPlatformPage(ui, fixture.mainId, CommunityAccount(name, connected), true) {}
                        }
                    }
                }
                click(fixture.context.getString(R.string.pa_manage))
                click(fixture.context.getString(R.string.pa_logout))
                awaitText(fixture.context.getString(R.string.pa_confirm_logout, SYNTHETIC_ACCOUNT))
                click(fixture.context.getString(R.string.elym_cancel))
                assertAbsent(fixture.context, R.string.pa_owner, R.string.pa_bind_owner, R.string.pa_unbind,
                    R.string.pa_manual, R.string.pa_takeover)
            }
        }
    }

    @Test
    fun unauthenticatedStartup() = runBlocking {
        withFixture("unauthenticated-start") { fixture ->
            val ui = fixture.ui
            val live = withTimeout(UI_TIMEOUT_MS) {
                ui.platformAccountSettings(fixture.mainId, PLUGIN_ID).first { it != null }
            } ?: error("The installed platform account page is unavailable")
            check(live.runtime.phase == PlatformRuntimePhase.STOPPED && live.accountId == null &&
                live.ownerActorId == null && live.policy == null) { "Startup QA requires a fresh signed-out installation" }
            var startRequested = false
            try {
                assertEquals(PlatformUiActionResult.Completed, ui.savePlatformAccountSettings(
                    fixture.mainId, live.installation, null, null, communityDefaults(PlatformAccountType.SHARED),
                ))
                // This checks the startup gate only. It does not establish that public posts are readable.
                // The host may show WAITING_FOR_LOGIN for login, verification or an unverified identity.
                startRequested = true
                val result = withTimeout(UI_TIMEOUT_MS) { ui.startPlatform(fixture.mainId, PLUGIN_ID) }
                check(result == PlatformUiActionResult.Completed) { "Unauthenticated start was rejected: $result" }
                // Observe the runtime projection even if the account projection rejects an unverified identity.
                val connections = withTimeout(UI_TIMEOUT_MS) {
                    ui.platformConnections(fixture.mainId).first { state -> state.connections.any {
                        it.pluginId == PLUGIN_ID && it.runtime?.phase in setOf(
                            PlatformRuntimePhase.CONNECTED, PlatformRuntimePhase.WAITING_FOR_LOGIN, PlatformRuntimePhase.FAILED,
                        )
                    } }
                }
                val runtime = requireNotNull(connections.connections.single { it.pluginId == PLUGIN_ID }.runtime)
                when (runtime.phase) {
                    PlatformRuntimePhase.CONNECTED -> error("Unexpected connected state in an empty QA installation")
                    PlatformRuntimePhase.WAITING_FOR_LOGIN -> {
                        check(runtime.accountId == null)
                        signal(StageSignal.UNAUTHENTICATED_START_WAITING_FOR_LOGIN_OR_USER_ACTION)
                    }
                    else -> error("Unauthenticated start is restricted or failed: ${runtime.failure?.reason}")
                }
            } finally {
                if (startRequested) withContext(NonCancellable) {
                    assertEquals(PlatformUiActionResult.Completed, ui.stopPlatform(fixture.mainId, PLUGIN_ID))
                }
            }
        }
    }

    @Test
    fun userLogin() = runBlocking {
        requireUserAction("user-login", "login")
        withManualFixture("user-login", StageSignal.USER_LOGIN_VERIFIED) { fixture ->
            withManualLogin(fixture) {}
        }
    }

    @Test
    fun userReadOnce() = runBlocking {
        requireUserAction("user-read", "read-once")
        withManualFixture("user-read", StageSignal.READ_ONCE_TRACE_COMPLETED) { fixture ->
            val input = HeyboxQaModelInput.consume(fixture.context)
            val ui = fixture.ui
            val rollback = requireNotNull(fixture.permissionRollback)
            withManualLogin(fixture) { snapshot ->
                val scope = ToolPermissionAccountScope(PLUGIN_ID, snapshot.installationId, snapshot.accountId)
                val keys = READ_TOOLS.map { ToolPermissionKey(it, ToolPermissionSource.APP_MAIN, scope) }
                try {
                    // Only the two account-bound reads may be used by this fresh app's main session.
                    AppToolPermissionMatrix.builtInCatalog().filter {
                        AppToolPermissionMatrix.scope(ToolPermissionSource.APP_MAIN) in it.scopes
                    }.forEach { item ->
                        val key = ToolPermissionKey(item.toolId, ToolPermissionSource.APP_MAIN)
                        rollback.own(key)
                        ui.setToolPermission(key, ToolPermissionLevel.DENY)
                    }
                    keys.forEach {
                        rollback.own(it)
                        ui.setPlatformToolPermission(it, ToolPermissionLevel.ALLOW, snapshot)
                    }
                    signal(StageSignal.READ_PERMISSIONS_GRANTED)
                    input.withModel(ui) {
                        try {
                            val current = ui.toolPermissionSourceSnapshots.first()[PLUGIN_ID]
                                ?: error("QA permission authority is unavailable for revocation")
                            check(current == snapshot) { "The QA account authority changed" }
                            val permissions = ui.toolPermissions.first()
                            check(keys.all { permissions[it] == ToolPermissionLevel.ALLOW } && permissions.none { (key, level) ->
                                key.source == ToolPermissionSource.APP_MAIN && level != ToolPermissionLevel.DENY && key !in keys
                            }) { "The QA main-session permissions are not restricted to the two reads" }
                            check(ui.conversation(fixture.mainId).first().messages.isEmpty()) { "The QA main session is not empty" }
                            // This is the only submitted message. The proxy enforces the same fixed input and tool allowlist.
                            withTimeout(READ_TIMEOUT_MS) {
                                signal(StageSignal.READ_TURN_STARTED)
                                ui.send(fixture.mainId, READ_PROMPT, null)
                                awaitReadTrace(ui, fixture.mainId)
                            }
                        } finally {
                            withContext(NonCancellable) {
                                withTimeout(CLEANUP_TIMEOUT_MS) { ui.stop(fixture.mainId) }
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        val granted = ui.toolPermissions.first().let { permissions -> keys.filter {
                            permissions[it] == ToolPermissionLevel.ALLOW
                        } }
                        if (granted.isNotEmpty()) {
                            val current = ui.toolPermissionSourceSnapshots.first()[PLUGIN_ID]
                            check(current == snapshot) { "QA permission authority changed before revocation" }
                            granted.forEach { ui.setPlatformToolPermission(it, ToolPermissionLevel.DENY, current) }
                        }
                    }
                }
            }
        }
    }

    private suspend fun withManualFixture(stage: String, success: StageSignal, block: suspend (Fixture) -> Unit) {
        try {
            withFixture(stage, block)
            signal(success)
        } catch (failure: Throwable) {
            signal(StageSignal.MANUAL_STAGE_FAILED)
            throw failure
        }
    }

    private fun requireUserAction(stage: String, action: String) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Manual Heybox QA is opt-in", args.getString(STAGE_ARGUMENT) == stage)
        check(args.getString(USER_ACTION_ARGUMENT) == action) { "The manual QA action was not explicitly requested" }
    }

    private suspend fun withManualLogin(fixture: Fixture, block: suspend (ToolPermissionSourceSnapshot) -> Unit) {
        val ui = fixture.ui
        val live = withTimeout(UI_TIMEOUT_MS) {
            ui.platformAccountSettings(fixture.mainId, PLUGIN_ID).first { it != null }
        } ?: error("The QA platform account page is unavailable")
        check(live.runtime.phase == PlatformRuntimePhase.STOPPED && live.accountId == null && live.policy == null) {
            "Manual QA requires a fresh signed-out platform"
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                withTimeout(UI_TIMEOUT_MS) {
                    ui.mainSession.first { it?.id == fixture.mainId }
                    ui.platformConnections(fixture.mainId).first { state -> state.authorized && state.connections.any {
                        it.pluginId == PLUGIN_ID && it.enabled && it.availability == com.elymbot.android.ui.PlatformAvailability.Active
                    } }
                    accountName(fixture, live)
                    awaitResumedFocus(scenario)
                }
                signal(StageSignal.READY_FOR_MANUAL_NAVIGATION)
                // The user navigates and opens the official login. No UI is read during login.
                var waitingSignalled = false
                val snapshot = withTimeout(MANUAL_LOGIN_TIMEOUT_MS) {
                    combine(ui.platformAccountSettings(fixture.mainId, PLUGIN_ID), ui.toolPermissionSourceSnapshots) { state, sources ->
                        val source = sources[PLUGIN_ID]
                        check(state?.runtime?.phase != PlatformRuntimePhase.FAILED) { "The QA platform connection failed" }
                        if (state?.runtime?.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && !waitingSignalled) {
                            waitingSignalled = true
                            signal(StageSignal.WAITING_FOR_LOGIN)
                        }
                        if (state == null || state.runtime.phase != PlatformRuntimePhase.CONNECTED || source == null) null
                        else {
                            check(state.policy?.settings?.type == PlatformAccountType.SHARED && state.ownerActorId == null &&
                                source.ownerActorId == null && source.installationId == state.installation.instanceId &&
                                source.accountId == state.accountId && source.accountId.isNotBlank()
                            ) { "The connected QA account is not the current shared account" }
                            source
                        }
                    }.first { it != null }
                } ?: error("The verified QA account is unavailable")
                signal(StageSignal.SHARED_ACCOUNT_CONNECTED)
                block(snapshot)
            }
        } finally {
            withContext(NonCancellable) {
                withTimeout(CLEANUP_TIMEOUT_MS) {
                    check(ui.stopPlatform(fixture.mainId, PLUGIN_ID) == PlatformUiActionResult.Completed) { "QA platform stop failed" }
                }
            }
        }
    }

    /** Wait for the real Activity to be resumed and focused without querying its UI. */
    private suspend fun awaitResumedFocus(scenario: ActivityScenario<MainActivity>) {
        val ready = CompletableDeferred<Unit>()
        var removeListeners: (() -> Unit)? = null
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            fun checkReady() {
                if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && activity.hasWindowFocus()) {
                    ready.complete(Unit)
                }
            }
            val focus = ViewTreeObserver.OnWindowFocusChangeListener { checkReady() }
            val lifecycle = LifecycleEventObserver { _, _ -> checkReady() }
            decor.viewTreeObserver.addOnWindowFocusChangeListener(focus)
            activity.lifecycle.addObserver(lifecycle)
            removeListeners = {
                if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
                activity.lifecycle.removeObserver(lifecycle)
            }
            checkReady()
        }
        try {
            ready.await()
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { removeListeners?.invoke() }
        }
    }

    private suspend fun accountName(fixture: Fixture, live: PlatformAccountUiState): String {
        val presenter = requireNotNull(fixture.ui.botSettingsPresenter(fixture.mainId, live.installation))
        val language = fixture.context.resources.configuration.locales[0].language
        return presenter.text(BotLabel.NAME, language).also { check(it.isNotBlank()) }
    }

    /** Navigates the real UI and selects the shared type. The login action remains with the user. */
    private fun openSharedAccount(fixture: Fixture, name: String) {
        click(fixture.context.getString(R.string.elym_platform))
        awaitText(name)
        click(name, scroll = true)
        val login = fixture.context.getString(R.string.pa_web_login)
        awaitText(login)
        awaitText(fixture.context.getString(R.string.pa_signed_out))
        val shared = fixture.context.getString(R.string.pa_shared)
        click(shared, scroll = true)
        compose.onNodeWithText(shared).assertIsSelected()
        compose.onNodeWithText(login).performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    private enum class StageSignal {
        READY_FOR_MANUAL_NAVIGATION, WAITING_FOR_LOGIN, SHARED_ACCOUNT_CONNECTED, READ_PERMISSIONS_GRANTED,
        READ_TURN_STARTED, READ_ONCE_TRACE_COMPLETED, USER_LOGIN_VERIFIED, MANUAL_STAGE_FAILED,
        UNAUTHENTICATED_START_WAITING_FOR_LOGIN_OR_USER_ACTION,
    }

    private fun signal(stage: StageSignal) {
        Log.i(TAG, stage.name)
    }

    private suspend fun awaitReadTrace(ui: ElymBotUiService, mainId: String) {
        ui.conversation(mainId).first { conversation ->
            val messages = conversation.messages
            val users = messages.filter { !it.assistant && !it.localReceipt && it.toolTrace == null }
            check(users.size <= 1 && users.all { it.text == READ_PROMPT }) { "Unexpected QA user input" }
            check(conversation.issue == null && messages.none {
                it.status == MessageStatus.Stopped || it.status == MessageStatus.Interrupted
            }) { "The QA read turn failed or stopped" }
            check(conversation.platformChannelId == null && conversation.detachedDeliveryReceipts.isEmpty() &&
                messages.all { message -> message.deliveryTargets.all { it.kind == "APP_TRANSCRIPT" } } &&
                conversation.pendingDeliveries.all { it.kind == "APP_TRANSCRIPT" }
            ) { "The QA reply must remain in the App transcript" }
            val traces = messages.mapNotNull { it.toolTrace }
            check(traces.size <= 1 && traces.none { it.state == ChatToolTraceState.Failed }) {
                "The QA tool trace failed or contains multiple executions"
            }
            val trace = traces.singleOrNull()
            val answered = messages.any { it.assistant && it.toolTrace == null && it.text.isNotBlank() }
            if (trace == null || conversation.generating || trace.state != ChatToolTraceState.Succeeded || !answered) false
            else {
                val steps = trace.steps
                val names = steps.map { it.toolName }
                check(steps.all { it.state == ChatToolTraceState.Succeeded } && names.firstOrNull() == "ToolQuery" &&
                    names.lastOrNull() == "reply" &&
                    names.filterNot { it == "ToolQuery" } == listOf("heybox_search", "heybox_read", "reply")
                ) { "The QA turn did not follow the permitted query, search and read sequence" }
                users.size == 1
            }
        }
    }

    private data class Fixture(
        val context: Context, val ui: ElymBotUiService, val mainId: String,
        val permissionRollback: HeyboxQaPermissionRollback?,
    )

    private suspend fun withFixture(stage: String, block: suspend (Fixture) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Heybox QA is opt-in", args.getString(STAGE_ARGUMENT) == stage)
        val context = instrumentation.targetContext
        check(context.packageName == QA_APPLICATION_ID && BuildConfig.DEBUG && BuildConfig.RELEASE_CHANNEL == "alpha") {
            "Heybox QA requires the isolated alpha debug application"
        }
        @Suppress("DEPRECATION")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        check(args.getString(VERSION_ARGUMENT) == VERSION && packageInfo.versionName == VERSION && packageInfo.versionCode == 13) {
            "The QA application version did not match"
        }
        val expectedFingerprint = requireNotNull(args.getString(KEY_ARGUMENT)).uppercase()
        check(SHA256.matches(expectedFingerprint)) { "The QA publisher fingerprint is invalid" }
        val directory = File(context.cacheDir, FIXTURE_DIRECTORY).canonicalFile
        val keyFile = File(directory, "fixture.der").canonicalFile
        val packageFile = File(directory, "$PLUGIN_ID.elymbot-plugin").canonicalFile
        check(keyFile.parentFile == directory && keyFile.isFile && keyFile.length() in 1..8192) {
            "The QA publisher key is missing or invalid"
        }
        check(packageFile.parentFile == directory && packageFile.isFile && packageFile.length() in 1..MAX_PACKAGE_BYTES) {
            "The QA plugin package is missing or invalid"
        }
        val keyBytes = keyFile.readBytes()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(keyBytes)
            .joinToString("") { "%02X".format(it.toInt() and 0xff) }
        check(fingerprint == expectedFingerprint) { "The QA publisher fingerprint did not match" }
        val expectation = PluginPackageExpectation(
            publisherId = PUBLISHER_ID, pluginId = PLUGIN_ID, version = VERSION,
            hostApi = OfficialPluginDistributionConfiguration.CURRENT_HOST_API,
            supportedAbis = Build.SUPPORTED_ABIS.toSet(),
            trustedPublisherKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes)),
        )
        val application = context.applicationContext as? ElymBotApplication ?: error("Unexpected target application")
        val manager = application.pluginRuntimeManagerForQa()
        if (!manager.isRestorationComplete) {
            manager.restore { ref -> expectation.takeIf {
                ref.pluginId == PLUGIN_ID && ref.publisherId == PUBLISHER_ID && ref.version == VERSION
            } }
        }
        check(manager.statusSnapshot().isEmpty()) { "The isolated QA application has existing plugins" }
        val ui = application.uiService
        check(ui.mainSession.first() == null && ui.personas.first().isEmpty()) { "The isolated QA application is not empty" }
        val manual = stage == "user-login" || stage == "user-read"
        if (manual) {
            val models = ui.models.first()
            check(models.services.isEmpty() && models.text == null && models.vision == null &&
                ui.toolPermissions.first().isEmpty()
            ) { "Manual QA requires an empty model and permission configuration" }
        }
        val permissionRollback = if (stage == "user-read") HeyboxQaPermissionRollback.create(context, ui) else null
        val personaId = "t04-45-qa-${UUID.randomUUID()}"
        var installationId: String? = null
        try {
            val installed = manager.install(packageFile, expectation)
            check(installed.pluginId == PLUGIN_ID && installed.publisherId == PUBLISHER_ID && installed.version == VERSION &&
                installed.enabled && installed.availability == PluginInstanceAvailability.ACTIVE &&
                manager.isActive(installed.installationIdentity) && manager.isPlatformInstallation(installed.installationIdentity)
            ) { "The signed Heybox platform did not activate" }
            installationId = requireNotNull(manager.activeInstallationId(installed.installationIdentity))
            application.publishPluginManagementForQa()
            withTimeout(UI_TIMEOUT_MS) {
                ui.pluginManagement.first { state -> state.installed.any { it.pluginId == PLUGIN_ID && it.enabled } }
            }
            check(ui.savePersona(PersonaCard(id = personaId, name = "T04.45 QA"), makeGlobal = true,
                createMissingTags = false) == personaId)
            val mainId = withTimeout(UI_TIMEOUT_MS) { ui.mainSession.first { it?.personaId == personaId } }!!.id
            withTimeout(UI_TIMEOUT_MS) {
                ui.platformConnections(mainId).first { state -> state.authorized && state.connections.any {
                    it.pluginId == PLUGIN_ID && it.enabled && it.availability == com.elymbot.android.ui.PlatformAvailability.Active
                } }
            }
            block(Fixture(context, ui, mainId, permissionRollback))
        } finally {
            withContext(NonCancellable) {
                try {
                    if (manager.statusSnapshot().any { it.pluginId == PLUGIN_ID }) {
                        val result = if (manual) withTimeout(CLEANUP_TIMEOUT_MS) {
                            ui.uninstallPlugin(PLUGIN_ID, deleteData = true)
                        } else ui.uninstallPlugin(PLUGIN_ID, deleteData = true)
                        check(result == com.elymbot.android.ui.PluginManagementActionResult.Completed) { "QA plugin cleanup failed" }
                    }
                } finally {
                    try {
                        cleanFixtureData(context, personaId, installationId, stage == "user-read")
                    } finally {
                        permissionRollback?.restore()
                    }
                }
            }
        }
    }

    private suspend fun cleanFixtureData(
        context: Context, personaId: String, installationId: String?, clearToolResults: Boolean,
    ) = withContext(Dispatchers.IO) {
        val database = ElymBotDatabase.open(context)
        try {
            val mainId = database.withTransaction {
                val main = database.conversationDao().getMain()?.takeIf { it.personaId == personaId }
                if (main != null) {
                    database.conversationDao().delete(listOf(main.id))
                    if (clearToolResults) {
                        database.retiredReplyDao().deleteExecutionsForSessions(listOf(main.id))
                        database.retiredReplyDao().deleteReceiptsForSessions(listOf(main.id))
                    }
                }
                database.personaDao().delete(personaId)
                if (installationId != null) {
                    database.openHelper.writableDatabase.delete(
                        "platform_account_policies", "pluginId = ? AND installationInstanceId = ?",
                        arrayOf(PLUGIN_ID, installationId),
                    )
                }
                main?.id
            }
            if (mainId != null) {
                JsonlSessionHistoryStore(File(context.filesDir, "session-history")).deleteSession(mainId)
                if (clearToolResults) {
                    ToolResultFileStore(context.filesDir, sessionExists = { false },
                        trustedDataDirectory = context.applicationInfo.dataDir?.let(::File))
                        .withDeletedSessions { Unit to listOf(mainId) }
                }
            }
        } finally {
            database.close()
        }
    }

    private fun ElymBotApplication.pluginRuntimeManagerForQa(): PluginRuntimeManager {
        val field = javaClass.getDeclaredField("pluginRuntimeManager\$delegate").apply { isAccessible = true }
        return (field.get(this) as Lazy<*>).value as PluginRuntimeManager
    }

    private suspend fun ElymBotApplication.publishPluginManagementForQa() {
        val field = javaClass.getDeclaredField("appHostManagementUiService\$delegate").apply { isAccessible = true }
        ((field.get(this) as Lazy<*>).value as AppHostManagementUiService).restorePlugins()
    }

    private fun awaitText(text: String) = compose.waitUntil(UI_TIMEOUT_MS) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(text: String, scroll: Boolean = false) {
        awaitText(text)
        val node = compose.onNode(hasText(text) and hasClickAction())
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun assertAbsent(context: Context, vararg labels: Int) {
        labels.forEach { label ->
            compose.onAllNodes(hasText(context.getString(label))).assertCountEquals(0)
        }
    }

    private companion object {
        const val TAG = "T04.45-HeyboxQA"
        const val QA_APPLICATION_ID = "com.elymbot.android.alpha.debug.qa45b"
        const val STAGE_ARGUMENT = "t04HeyboxQa"
        const val VERSION_ARGUMENT = "t04HeyboxQaVersion"
        const val KEY_ARGUMENT = "t04HeyboxQaPublisherSha256"
        const val USER_ACTION_ARGUMENT = "t04HeyboxQaUserAction"
        const val FIXTURE_DIRECTORY = "t04-45-heybox-qa"
        const val PLUGIN_ID = "heybox"
        const val PUBLISHER_ID = "elymbot"
        const val VERSION = "0.4.0-alpha.5.local.45b-debug"
        const val SYNTHETIC_ACCOUNT = "qa-synthetic"
        const val MAX_PACKAGE_BYTES = 64L * 1024 * 1024
        const val UI_TIMEOUT_MS = 120_000L
        const val MANUAL_LOGIN_TIMEOUT_MS = 10 * 60 * 1000L
        const val READ_TIMEOUT_MS = 5 * 60 * 1000L
        const val CLEANUP_TIMEOUT_MS = 60_000L
        const val READ_PROMPT = "请用小黑盒搜索星露谷物语，从本轮候选中选一篇有图片的公开帖子，阅读正文、图片和评论，用中文概述并附原帖链接。只读，不要评论、回复他人、发帖或创建任务。"
        val READ_TOOLS = listOf("heybox_search", "heybox_read")
        val SHA256 = Regex("[A-F0-9]{64}")
    }
}
