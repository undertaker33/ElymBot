package com.elymbot.android.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.ModelServiceDraft
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.PluginDistributionStatus
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginRuntimeAvailability
import com.elymbot.android.runtime.pluginpackage.PluginInstanceAvailability
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.QqAutoLoginSettingsHandle
import com.elymbot.core.contract.QqPlatformCommandSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActiveLegacyQqPluginCompatibilityTest {
    @Test
    fun activeOfficialLegacyQqPluginDegradesOptionalSettingsAndKeepsCredentialFreeProjection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue("Run against the Stable host channel", BuildConfig.RELEASE_CHANNEL == "stable")
        assumeTrue(
            "Pass -e t03LegacyQqPluginProbe true to install the official legacy plugin in this isolated user",
            InstrumentationRegistry.getArguments().getString("t03LegacyQqPluginProbe") == "true",
        )
        val app = context.applicationContext as ElymBotApplication
        val service = app.uiService
        val beforePersonas = withTimeout(30_000L) { service.personas.first() }
        val beforeMain = withTimeout(30_000L) { service.mainSession.first() }
        val beforeModels = withTimeout(30_000L) { service.models.first() }
        val beforePlugins = withTimeout(30_000L) {
            service.pluginManagement.first { it.restorationComplete }
        }
        assumeTrue(
            "Run in a fresh isolated Android user with no App data or installed QQ plugin",
            beforePersonas.isEmpty() && beforeMain == null && beforeModels.services.isEmpty() &&
                beforePlugins.installed.none { it.pluginId == QQ_PLUGIN_ID },
        )

        var personaId: String? = null
        var modelServiceSaved = false
        var pluginInstalled = false
        val modelServiceId = "legacy-qq-compat-${System.nanoTime()}"
        val credentialMarker = "legacy-qq-credential-${System.nanoTime()}"
        try {
            val personaName = "Legacy QQ compatibility ${System.nanoTime()}"
            personaId = service.savePersona(
                PersonaCard(name = personaName, description = "", prompt = ""),
                makeGlobal = true,
            )
            val main = withTimeout(15_000L) {
                service.mainSession.first { it?.personaId == personaId }
            } ?: error("The isolated App user did not create its main session")
            assertEquals(
                PlatformUiActionResult.Completed,
                service.setSelectedLaunchPlatformIds(main.id, emptySet()),
            )

            val modelId = "legacy-qq-status-model"
            service.saveModelService(
                ModelServiceDraft(
                    id = modelServiceId,
                    provider = "openai-compatible",
                    name = "Legacy QQ status probe",
                    baseUrl = "https://legacy-qq-status.invalid/v1",
                    apiKey = credentialMarker,
                    modelId = modelId,
                    catalog = listOf(modelId),
                ),
            )
            modelServiceSaved = true
            service.setModel(ModelRole.Text, ModelChoice(modelServiceId, modelId))
            val modelProjection = withTimeout(15_000L) {
                service.models.first { it.text?.serviceId == modelServiceId }
            }
            val projectedModel = modelProjection.services.single { it.id == modelServiceId }
            assertTrue("The synthetic credential must be stored for the negative projection checks", projectedModel.hasKey)
            assertFalse("The models projection must not expose the saved credential", modelProjection.toString().contains(credentialMarker))

            service.refreshPluginDirectory()
            val directory = withTimeout(120_000L) {
                service.pluginManagement.first { it.directoryStatus == PluginDistributionStatus.Ready }
            }
            val legacyRelease = directory.releases.singleOrNull {
                it.reference.pluginId == QQ_PLUGIN_ID && it.reference.version == LEGACY_QQ_VERSION
            } ?: error("The verified official directory does not contain QQ $LEGACY_QQ_VERSION")
            assertTrue("QQ $LEGACY_QQ_VERSION must be compatible with this host", legacyRelease.compatible)
            assertFalse("QQ $LEGACY_QQ_VERSION must not require a host update", legacyRelease.requiresHostUpdate)

            pluginInstalled = true
            assertEquals(
                PluginManagementActionResult.Completed,
                service.installPlugin(legacyRelease.reference),
            )
            withTimeout(60_000L) {
                service.pluginManagement.first { state ->
                    state.installed.any {
                        it.pluginId == QQ_PLUGIN_ID && it.version == LEGACY_QQ_VERSION &&
                            it.enabled && it.availability == PluginRuntimeAvailability.Active
                    }
                }
            }

            val runtimeManager = activeRuntimeManager(service)
            val pluginStatus = runtimeManager.statusSnapshot().single { it.pluginId == QQ_PLUGIN_ID }
            assertEquals(PluginInstanceAvailability.ACTIVE, pluginStatus.availability)
            val identity = pluginStatus.installationIdentity
            val supportsAutoLogin = runtimeManager.withActivePluginHandle<PluginHandle, Boolean>(
                pluginId = QQ_PLUGIN_ID,
                installationIdentity = identity,
                handleType = PluginHandle::class.java,
            ) { handle -> handle is QqAutoLoginSettingsHandle }
            assertEquals(false, supportsAutoLogin)

            val settings = withTimeout(15_000L) {
                service.qqPlatformSettings(main.id).first { it.available && it.snapshot != null }
            }
            assertNull("The old plugin has no optional auto-login projection", settings.autoLoginSettings)
            val commandSettings = requireNotNull(settings.commandSettings) {
                "QQ $LEGACY_QQ_VERSION must retain its existing command-settings capability"
            }
            assertEquals(identity, commandSettings.installationIdentity)
            assertTrue(commandSettings.snapshot.revision >= 0L)
            assertEquals(QqPlatformCommandSettings(), commandSettings.snapshot.settings)
            assertFalse("The settings projection must not expose the saved credential", settings.toString().contains(credentialMarker))
            assertEquals(
                PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable),
                service.updateQqAutoLoginSettings(
                    sessionId = main.id,
                    expectedInstallation = identity,
                    expectedRevision = 0,
                    enabled = false,
                ),
            )

            service.send(main.id, "/status", null)
            val statusText = withTimeout(15_000L) {
                service.conversation(main.id).first().messages.last { it.localReceipt }.text
            }
            assertTrue("The status command must identify the synthetic persona", statusText.contains(personaName))
            assertTrue("The status command must identify the configured model", statusText.contains(modelId))
            assertFalse("The status command must not expose the saved credential", statusText.contains(credentialMarker))

            val platformProjection = withTimeout(15_000L) {
                service.platformConnections(main.id).first { state ->
                    state.authorized && state.connections.any {
                        it.pluginId == QQ_PLUGIN_ID && it.availability == PlatformAvailability.Active
                    }
                }
            }
            val qqProjection = platformProjection.connections.single { it.pluginId == QQ_PLUGIN_ID }
            assertEquals(PlatformAvailability.Active, qqProjection.availability)
            assertNotNull("The active legacy plugin state must be projected", qqProjection.runtime)
            assertFalse(
                "The platform status projection must not expose the saved credential",
                platformProjection.toString().contains(credentialMarker),
            )
            assertEquals(
                "The plugin remains stopped; this selector must not start login",
                com.elymbot.core.contract.PlatformRuntimePhase.STOPPED,
                qqProjection.runtime?.phase,
            )
        } finally {
            if (pluginInstalled) {
                runCatching {
                    withTimeout(60_000L) { service.uninstallPlugin(QQ_PLUGIN_ID, deleteData = true) }
                }
            }
            if (modelServiceSaved) runCatching { service.deleteModelService(modelServiceId) }
        }
    }

    private fun activeRuntimeManager(service: Any): PluginRuntimeManager {
        val field = ElymBotSessionService::class.java.getDeclaredField("pluginRuntimeManager")
        field.isAccessible = true
        return requireNotNull(field.get(service as ElymBotSessionService) as PluginRuntimeManager?)
    }

    private companion object {
        const val QQ_PLUGIN_ID = "qq"
        const val LEGACY_QQ_VERSION = "0.1.0"
    }
}
