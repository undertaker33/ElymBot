package com.elymbot.android.heyboxqa

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfiguration
import com.elymbot.android.runtime.pluginpackage.PluginInstanceAvailability
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.ui.CommunityAccount
import com.elymbot.android.ui.CommunityPlatformPage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.PersonaCard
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in QA for a disposable, empty app. No login, model or outbound action is performed. */
@RunWith(AndroidJUnit4::class)
class HeyboxQaPluginFixtureTest {
    @get:Rule
    val compose = createEmptyComposeRule()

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
            val presenter = requireNotNull(ui.botSettingsPresenter(fixture.mainId, live.installation))
            val language = fixture.context.resources.configuration.locales[0].language
            val name = presenter.text(BotLabel.NAME, language).also { check(it.isNotBlank()) }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                click(fixture.context.getString(R.string.elym_platform))
                awaitText(name)
                click(name, scroll = true)
                val login = fixture.context.getString(R.string.pa_web_login)
                awaitText(login)
                awaitText(fixture.context.getString(R.string.pa_signed_out))
                click(fixture.context.getString(R.string.pa_shared), scroll = true)
                compose.onNodeWithText(fixture.context.getString(R.string.pa_shared)).assertIsSelected()
                compose.onNodeWithText(login).assertIsEnabled()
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
                        Log.i(TAG, "UNAUTHENTICATED_START_WAITING_FOR_LOGIN_OR_USER_ACTION")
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

    private data class Fixture(val context: Context, val ui: ElymBotUiService, val mainId: String)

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
            block(Fixture(context, ui, mainId))
        } finally {
            withContext(NonCancellable) {
                try {
                    if (manager.statusSnapshot().any { it.pluginId == PLUGIN_ID }) {
                        check(ui.uninstallPlugin(PLUGIN_ID, deleteData = true) ==
                            com.elymbot.android.ui.PluginManagementActionResult.Completed) { "QA plugin cleanup failed" }
                    }
                } finally {
                    cleanFixtureData(context, personaId, installationId)
                }
            }
        }
    }

    private suspend fun cleanFixtureData(context: Context, personaId: String, installationId: String?) = withContext(Dispatchers.IO) {
        val database = ElymBotDatabase.open(context)
        try {
            val mainId = database.withTransaction {
                val main = database.conversationDao().getMain()?.takeIf { it.personaId == personaId }
                if (main != null) database.conversationDao().delete(listOf(main.id))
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
        const val FIXTURE_DIRECTORY = "t04-45-heybox-qa"
        const val PLUGIN_ID = "heybox"
        const val PUBLISHER_ID = "elymbot"
        const val VERSION = "0.4.0-alpha.5.local.45b-debug"
        const val SYNTHETIC_ACCOUNT = "qa-synthetic"
        const val MAX_PACKAGE_BYTES = 64L * 1024 * 1024
        const val UI_TIMEOUT_MS = 120_000L
        val SHA256 = Regex("[A-F0-9]{64}")
    }
}
