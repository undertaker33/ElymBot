package com.elymbot.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.MediaSpaceUiState
import com.elymbot.android.ui.SettingsPage
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaSpaceSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun text(id: Int, vararg args: Any): String =
        if (args.isEmpty()) compose.activity.getString(id) else compose.activity.getString(id, *args)

    private fun localizedResources(locale: Locale) = compose.activity.createConfigurationContext(
        Configuration(compose.activity.resources.configuration).apply { setLocale(locale) },
    ).resources

    private class FakeTreePickerRegistry(
        private val contextProvider: () -> Context,
    ) : ActivityResultRegistry() {
        data class LaunchRecord(
            val requestCode: Int,
            val intent: Intent,
        )

        val launches = mutableListOf<LaunchRecord>()
        var onLaunchAction: ((LaunchRecord) -> Unit)? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val intent = contract.createIntent(contextProvider(), input)
            val record = LaunchRecord(requestCode = requestCode, intent = intent)
            launches += record
            onLaunchAction?.invoke(record)
        }

        fun deliver(requestCode: Int, resultCode: Int, data: Intent?) {
            dispatchResult(requestCode, resultCode, data)
        }
    }

    private class FakeMediaSpaceHarness(
        initialState: MediaSpaceUiState = MediaSpaceUiState(),
        val current: MutableState<Boolean> = mutableStateOf(true),
        contextProvider: () -> Context,
    ) {
        val state = MutableStateFlow(initialState)
        val setCalls = mutableListOf<Pair<Uri, Int>>()
        var clearCalls = 0
        var onSetMediaSpace: suspend (Uri, Int) -> Boolean = { _, _ -> true }
        var onClearMediaSpace: suspend () -> Unit = { state.value = MediaSpaceUiState() }
        val registry = FakeTreePickerRegistry(contextProvider)
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }

        fun createService(origin: ElymBotUiService): ElymBotUiService =
            object : ElymBotUiService by origin {
                override val mediaSpace = state

                override suspend fun setMediaSpace(treeUri: Uri, grantFlags: Int): Boolean {
                    setCalls += treeUri to grantFlags
                    return onSetMediaSpace(treeUri, grantFlags)
                }

                override suspend fun clearMediaSpace() {
                    clearCalls += 1
                    onClearMediaSpace()
                }
            }
    }

    private fun renderSettings(
        initialState: MediaSpaceUiState = MediaSpaceUiState(),
        locale: Locale? = null,
    ): FakeMediaSpaceHarness {
        val harness = FakeMediaSpaceHarness(
            initialState = initialState,
            contextProvider = { compose.activity },
        )
        val resources = locale?.let(::localizedResources)
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                val model = remember(harness) { ElymBotViewModel(harness.createService(origin)) }
                val providers = buildList {
                    add(LocalActivityResultRegistryOwner provides harness.registryOwner)
                    if (resources != null) {
                        add(LocalResources provides resources)
                    }
                }.toTypedArray()
                CompositionLocalProvider(*providers) {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        SettingsPage(
                            model = model,
                            names = emptyMap(),
                            current = harness.current.value,
                            appearanceMode = AppearanceMode.LIGHT,
                            onAppearanceModeChange = {},
                            footerClearance = 0.dp,
                            onAbout = {},
                            onFaq = {},
                            onCacheSettings = null,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        return harness
    }

    private fun mediaSpaceRow(title: String = text(R.string.media_space_title)) =
        compose.onNode(hasText(title) and button)

    @Test
    fun unconfiguredRowDirectlyLaunchesDocumentTreeAndForwardsUriAndFlags() {
        val harness = renderSettings(MediaSpaceUiState())
        val expectedUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AElymBot")
        val returnedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        harness.onSetMediaSpace = { _, _ ->
            harness.state.value = MediaSpaceUiState(
                directoryName = "ElymBot",
                configured = true,
                available = true,
            )
            true
        }
        harness.registry.onLaunchAction = { launch ->
            val resultIntent = Intent().apply {
                data = expectedUri
                flags = returnedFlags
            }
            harness.registry.deliver(launch.requestCode, Activity.RESULT_OK, resultIntent)
        }

        mediaSpaceRow().performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_not_selected)))
            .assertExists()
        compose.onNode(hasContentDescription(text(R.string.media_space_unavailable_badge)), useUnmergedTree = true)
            .assertDoesNotExist()

        mediaSpaceRow().performClick()
        compose.waitForIdle()

        assertEquals(1, harness.registry.launches.size)
        val launchedIntent = harness.registry.launches.single().intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, launchedIntent.action)
        assertNotEquals("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", launchedIntent.action)
        assertEquals(listOf(expectedUri to returnedFlags), harness.setCalls)
        assertEquals(0, harness.clearCalls)
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).assertDoesNotExist()
        compose.onNode(
            hasText(text(R.string.media_space_title)) and
                hasText(text(R.string.media_space_status_available_named, "ElymBot")),
        ).assertExists()
    }

    @Test
    fun cancelPickerKeepsPreviousStateWithoutCallingService() {
        val harness = renderSettings(MediaSpaceUiState())
        harness.registry.onLaunchAction = { launch ->
            harness.registry.deliver(launch.requestCode, Activity.RESULT_CANCELED, null)
        }

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(1, harness.registry.launches.size)
        assertTrue(harness.setCalls.isEmpty())
        assertEquals(0, harness.clearCalls)
        compose.onNode(hasText(text(R.string.media_space_update_failed))).assertDoesNotExist()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_not_selected)))
            .assertExists()

        compose.runOnIdle {
            harness.state.value = MediaSpaceUiState(
                directoryName = "Archive",
                configured = true,
                available = true,
            )
        }
        compose.waitForIdle()

        mediaSpaceRow().performScrollTo().performClick()
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).performClick()
        compose.waitForIdle()

        assertEquals(2, harness.registry.launches.size)
        assertTrue(harness.setCalls.isEmpty())
        assertEquals(0, harness.clearCalls)
        compose.onNode(hasText(text(R.string.media_space_update_failed))).assertDoesNotExist()
        compose.onNode(hasText("Archive")).assertIsDisplayed()
    }

    @Test
    fun configuredRowOpensSheetAndSupportsChangeDirectoryAndRevokeAccess() {
        val harness = renderSettings(
            MediaSpaceUiState(
                directoryName = "Archive",
                configured = true,
                available = true,
            ),
        )
        val nextUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocs")
        val nextFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        harness.onSetMediaSpace = { _, _ ->
            harness.state.value = MediaSpaceUiState(
                directoryName = "Docs",
                configured = true,
                available = true,
            )
            true
        }
        harness.registry.onLaunchAction = { launch ->
            val resultIntent = Intent().apply {
                data = nextUri
                flags = nextFlags
            }
            harness.registry.deliver(launch.requestCode, Activity.RESULT_OK, resultIntent)
        }

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue(harness.registry.launches.isEmpty())
        compose.onNode(hasText("Archive")).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.media_space_status_available))).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).performClick()
        compose.waitForIdle()

        assertEquals(1, harness.registry.launches.size)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, harness.registry.launches.single().intent.action)
        assertEquals(listOf(nextUri to nextFlags), harness.setCalls)
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).assertDoesNotExist()
        compose.onNode(
            hasText(text(R.string.media_space_title)) and
                hasText(text(R.string.media_space_status_available_named, "Docs")),
        ).assertExists()

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_revoke_access)) and button).performClick()
        compose.waitForIdle()

        assertEquals(1, harness.clearCalls)
        compose.onNode(hasText(text(R.string.media_space_revoke_access)) and button).assertDoesNotExist()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_not_selected)))
            .assertExists()
    }

    @Test
    fun unavailableConfiguredStateShowsWarningBadgeAndClosesWhenClearedExternally() {
        val harness = renderSettings(
            MediaSpaceUiState(
                directoryName = "MovedFolder",
                configured = true,
                available = false,
            ),
        )

        mediaSpaceRow().performScrollTo().assertIsDisplayed()
        compose.onNode(
            hasText(text(R.string.media_space_title)) and
                hasText(text(R.string.media_space_status_unavailable_named, "MovedFolder")),
        ).assertExists()
        compose.onNode(hasContentDescription(text(R.string.media_space_unavailable_badge)), useUnmergedTree = true)
            .assertExists()

        mediaSpaceRow().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("MovedFolder")).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.media_space_status_unavailable))).assertIsDisplayed()

        compose.runOnIdle {
            harness.state.value = MediaSpaceUiState()
        }
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_revoke_access)) and button).assertDoesNotExist()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_not_selected)))
            .assertExists()
    }

    @Test
    fun pickerLaunchAndServiceFailuresShowDialogWithoutCorruptingState() {
        val harness = renderSettings(MediaSpaceUiState())

        harness.registry.onLaunchAction = {
            throw ActivityNotFoundException("No document tree picker")
        }
        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNode(hasText(text(R.string.media_space_picker_unavailable))).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.waitForIdle()
        mediaSpaceRow().assertIsEnabled()

        harness.registry.onLaunchAction = { launch ->
            harness.registry.deliver(launch.requestCode, Activity.RESULT_OK, Intent())
        }
        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(harness.setCalls.isEmpty())
        compose.onNode(hasText(text(R.string.media_space_update_failed))).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.waitForIdle()

        val targetUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABroken")
        harness.onSetMediaSpace = { _, _ -> false }
        harness.registry.onLaunchAction = { launch ->
            val resultIntent = Intent().apply {
                data = targetUri
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            harness.registry.deliver(launch.requestCode, Activity.RESULT_OK, resultIntent)
        }
        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, harness.setCalls.size)
        compose.onNode(hasText(text(R.string.media_space_update_failed))).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_not_selected)))
            .assertExists()

        compose.runOnIdle {
            harness.state.value = MediaSpaceUiState(
                directoryName = "KeepMe",
                configured = true,
                available = true,
            )
        }
        harness.onClearMediaSpace = { throw IllegalStateException("Clear failed") }
        compose.waitForIdle()

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_revoke_access)) and button).performClick()
        compose.waitForIdle()

        assertEquals(1, harness.clearCalls)
        compose.onNode(hasText(text(R.string.media_space_clear_failed))).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.elym_close)) and button).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("KeepMe")).assertIsDisplayed()
    }

    @Test
    fun inFlightAndDuplicateResponsesPreventConflictingMutations() {
        val harness = renderSettings(MediaSpaceUiState())
        val firstSaveGate = CompletableDeferred<Boolean>()
        val firstUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AFirst")
        val duplicateUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADuplicate")
        harness.onSetMediaSpace = { _, _ ->
            val ok = firstSaveGate.await()
            if (ok) {
                harness.state.value = MediaSpaceUiState(
                    directoryName = "First",
                    configured = true,
                    available = true,
                )
            }
            ok
        }

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, harness.registry.launches.size)
        mediaSpaceRow().assertIsNotEnabled()
        compose.onNode(hasText(text(R.string.media_space_title)) and hasText(text(R.string.media_space_updating)))
            .assertExists()

        val requestCode = harness.registry.launches.single().requestCode
        compose.runOnIdle {
            harness.registry.deliver(
                requestCode,
                Activity.RESULT_OK,
                Intent().apply {
                    data = firstUri
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                },
            )
        }
        compose.waitForIdle()
        assertEquals(1, harness.setCalls.size)
        mediaSpaceRow().assertIsNotEnabled()

        compose.runOnIdle {
            harness.registry.deliver(
                requestCode,
                Activity.RESULT_OK,
                Intent().apply {
                    data = duplicateUri
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                },
            )
        }
        compose.waitForIdle()
        assertEquals(1, harness.setCalls.size)

        compose.runOnIdle { firstSaveGate.complete(true) }
        compose.waitForIdle()

        assertEquals(1, harness.setCalls.size)
        assertEquals(firstUri, harness.setCalls.single().first)
        mediaSpaceRow().assertIsEnabled()
        compose.onNode(
            hasText(text(R.string.media_space_title)) and
                hasText(text(R.string.media_space_status_available_named, "First")),
        ).assertExists()
    }

    @Test
    fun inactivePageClosesSheetAndIgnoresLatePickerResult() {
        val harness = renderSettings(
            MediaSpaceUiState(
                directoryName = "Original",
                configured = true,
                available = true,
            ),
        )

        mediaSpaceRow().performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).performClick()
        compose.waitForIdle()
        assertEquals(1, harness.registry.launches.size)

        compose.runOnIdle {
            harness.current.value = false
        }
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.media_space_change_directory)) and button).assertDoesNotExist()

        val requestCode = harness.registry.launches.single().requestCode
        compose.runOnIdle {
            harness.registry.deliver(
                requestCode,
                Activity.RESULT_OK,
                Intent().apply {
                    data = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ALate")
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                },
            )
        }
        compose.waitForIdle()
        assertTrue(harness.setCalls.isEmpty())

        compose.runOnIdle {
            harness.current.value = true
        }
        compose.waitForIdle()
        mediaSpaceRow().performScrollTo().assertIsEnabled()
        compose.onNode(
            hasText(text(R.string.media_space_title)) and
                hasText(text(R.string.media_space_status_available_named, "Original")),
        ).assertExists()
    }

    @Test
    fun chineseResourcesAndAccessibility() = verifyLocale(Locale.SIMPLIFIED_CHINESE)

    @Test
    fun englishResourcesAndAccessibility() = verifyLocale(Locale.ENGLISH)

    private fun verifyLocale(locale: Locale) {
        val resources = localizedResources(locale)
        val harness = renderSettings(MediaSpaceUiState(), locale = locale)
        val title = resources.getString(R.string.media_space_title)
        val notSelected = resources.getString(R.string.media_space_not_selected)
        val unavailableNamed = resources.getString(R.string.media_space_status_unavailable_named, "MediaDir")
        val unavailableBadge = resources.getString(R.string.media_space_unavailable_badge)
        val unavailableStatus = resources.getString(R.string.media_space_status_unavailable)
        val changeFolder = resources.getString(R.string.media_space_change_directory)
        val revokeAccess = resources.getString(R.string.media_space_revoke_access)
        val closeLabel = resources.getString(R.string.elym_close)

        compose.onNode(hasText(title) and hasText(notSelected) and button)
            .performScrollTo()
            .assertIsDisplayed()

        compose.runOnIdle {
            harness.state.value = MediaSpaceUiState(
                directoryName = "MediaDir",
                configured = true,
                available = false,
            )
        }
        compose.waitForIdle()

        compose.onNode(hasText(title) and hasText(unavailableNamed) and button)
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNode(hasContentDescription(unavailableBadge), useUnmergedTree = true)
            .assertExists()

        mediaSpaceRow(title).performClick()
        compose.waitForIdle()

        compose.onNode(hasText("MediaDir")).assertIsDisplayed()
        compose.onNode(hasText(unavailableStatus)).assertIsDisplayed()
        compose.onNode(hasText(changeFolder) and button).assertIsDisplayed()
        compose.onNode(hasText(revokeAccess) and button).assertIsDisplayed()
        compose.onNode(hasContentDescription(closeLabel)).assertExists()
    }
}
