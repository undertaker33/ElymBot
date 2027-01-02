package com.elymbot.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.MaterialSpacePage
import com.elymbot.android.ui.MediaSpaceUiState
import com.elymbot.android.ui.SettingsPage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Restores only the hosted subtree, while keeping the activity and result registry alive. */
internal class MaterialTestSaveableRestoration {
    private var saved: Map<String, List<Any?>>? = null
    private var mounted by mutableStateOf(true)
    private var registry by mutableStateOf(SaveableStateRegistry(null) { true })

    fun unmount() {
        saved = registry.performSave()
        mounted = false
    }

    fun remount() {
        registry = SaveableStateRegistry(saved) { true }
        mounted = true
    }

    @Composable
    fun Content(content: @Composable () -> Unit) {
        if (mounted) CompositionLocalProvider(LocalSaveableStateRegistry provides registry, content = content)
    }
}

@OptIn(ExperimentalTestApi::class)
class MediaSpaceSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun label(id: Int) = compose.activity.getString(id)
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    private val selectedUri = Uri.parse("content://example/tree/new-root")

    private inner class Registry : ActivityResultRegistry() {
        val launches = CopyOnWriteArrayList<Pair<Int, Intent>>()
        var failLaunch = false
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            if (failLaunch) throw ActivityNotFoundException()
            launches += requestCode to contract.createIntent(compose.activity as Context, input)
        }
        fun deliver(code: Int, result: Int, intent: Intent? = null) = dispatchResult(code, result, intent)
    }

    private inner class Harness {
        val registry = Registry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        val state = MutableStateFlow(MediaSpaceUiState("Old", configured = true, available = true))
        val writes = CopyOnWriteArrayList<Pair<Uri, Int>>()
        val clears = AtomicInteger()
        var accept = true
        var failClear = false
        var gate: CompletableDeferred<Boolean>? = null
        var showingSpace by mutableStateOf(true)
        val restoration = MaterialTestSaveableRestoration()

        fun mount() {
            val origin = (compose.activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val materialFiles = null
                override val materialArchive = null
                override val mediaSpace = state
                override suspend fun refreshMediaSpace() = Unit
                override suspend fun setMediaSpace(treeUri: Uri, grantFlags: Int): Boolean {
                    writes += treeUri to grantFlags
                    val result = gate?.await() ?: accept
                    if (result) state.value = MediaSpaceUiState("New", configured = true, available = true)
                    return result
                }
                override suspend fun clearMediaSpace() {
                    clears.incrementAndGet()
                    if (failClear) error("fixture failure")
                    state.value = MediaSpaceUiState()
                }
            }
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    restoration.Content {
                        val model = remember { ElymBotViewModel(service) }
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                            ElymBotTheme(dark = false, reducedMotion = true) {
                                if (showingSpace) MaterialSpacePage(model, true, { showingSpace = false }, { _, _, _ -> true })
                                else SettingsPage(model, emptyMap(), true, AppearanceMode.LIGHT, {}, 0.dp, {}, {},
                                    onMaterialSpace = { showingSpace = true })
                            }
                        }
                    }
                }
            }
        }

        fun change() {
            compose.onNodeWithTag("ms_root_selector_button").performClick()
            compose.onNodeWithText(label(R.string.media_space_change_directory)).performClick()
            compose.waitForIdle()
        }

        fun deliver(result: Int, data: Intent? = null) {
            compose.runOnIdle { registry.deliver(registry.launches.last().first, result, data) }
        }
    }

    @Test
    fun changingDirectoryRestoresPendingResultAndRejectsDuplicateOrInvalidResults() {
        val h = Harness().also { it.mount() }
        h.change()
        val (code, intent) = h.registry.launches.single()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
        assertEquals(flags, intent.flags and flags)
        compose.runOnIdle { h.restoration.unmount() }
        compose.waitForIdle()
        compose.runOnIdle { h.restoration.remount() }
        compose.waitForIdle()
        h.deliver(Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags))
        compose.waitUntil(5_000) { h.writes.isNotEmpty() }
        assertEquals(listOf(selectedUri to flags), h.writes.toList())
        compose.runOnIdle { h.registry.deliver(code, Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags)) }
        assertEquals(1, h.writes.size)

        h.change()
        h.deliver(Activity.RESULT_OK, Intent())
        compose.onNodeWithText(label(R.string.media_space_update_failed)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.elym_close)) and hasClickAction()).performClick()
        h.change()
        h.deliver(Activity.RESULT_CANCELED)
        h.deliver(Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags))
        assertEquals(1, h.writes.size)
        compose.onAllNodesWithText(label(R.string.media_space_update_failed)).assertCountEquals(0)
    }

    @Test
    fun aPendingTreePickerCannotBeLaunchedTwice() {
        val h = Harness().also { it.mount() }
        h.change()
        val oldCode = h.registry.launches.single().first
        compose.onNodeWithTag("ms_root_selector_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.media_space_change_directory)).assertIsNotEnabled()
        assertEquals(1, h.registry.launches.size)
        h.deliver(Activity.RESULT_CANCELED)
        assertEquals(0, h.writes.size)
        compose.onNodeWithText(label(R.string.media_space_change_directory)).performClick()
        compose.waitForIdle()
        assertEquals(2, h.registry.launches.size)
        compose.runOnIdle { h.registry.deliver(oldCode, Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags)) }
        assertEquals(0, h.writes.size)
        h.deliver(Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags))
        compose.waitUntil(5_000) { h.writes.size == 1 }
        assertEquals(listOf(selectedUri to flags), h.writes.toList())
    }

    @Test
    fun failureBusyRevocationAndUnavailableStateUseTheRealSpaceEntry() {
        val h = Harness().also { it.mount() }
        compose.runOnIdle { h.registry.failLaunch = true }
        h.change()
        compose.onNodeWithText(label(R.string.media_space_picker_unavailable)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.elym_close)) and hasClickAction()).performClick()
        compose.runOnIdle { h.registry.failLaunch = false; h.accept = false }
        h.change()
        h.deliver(Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags))
        compose.onNodeWithText(label(R.string.media_space_update_failed)).assertIsDisplayed()
        assertEquals("Old", h.state.value.directoryName)
        compose.onNode(hasText(label(R.string.elym_close)) and hasClickAction()).performClick()

        val gate = CompletableDeferred<Boolean>()
        compose.runOnIdle { h.gate = gate }
        h.change()
        h.deliver(Activity.RESULT_OK, Intent().setData(selectedUri).addFlags(flags))
        compose.onNodeWithTag("ms_root_selector_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.media_space_change_directory)).assertIsNotEnabled()
        compose.runOnIdle { gate.complete(true) }
        compose.waitUntil(5_000) { h.state.value.directoryName == "New" }
        compose.onNodeWithText(label(R.string.media_space_revoke_access)).performClick()
        compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).performClick()
        assertEquals(0, h.clears.get())

        compose.onNodeWithTag("ms_root_selector_button").performClick()
        compose.onNodeWithText(label(R.string.media_space_revoke_access)).performClick()
        compose.runOnIdle { h.failClear = true }
        compose.onNode(hasText(label(R.string.ms_confirm)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.media_space_clear_failed)).assertIsDisplayed()
        assertFalse(!h.state.value.configured)
        compose.onNode(hasText(label(R.string.elym_close)) and hasClickAction()).performClick()
        compose.runOnIdle {
            h.failClear = false
            h.state.value = MediaSpaceUiState("New", configured = true, available = false)
            h.showingSpace = false
        }
        compose.onAllNodesWithContentDescription(label(R.string.media_space_unavailable_badge)).assertCountEquals(1)
        compose.onNodeWithText(label(R.string.media_space_title)).performScrollTo().performClick()
        compose.onNodeWithTag("ms_root_selector_button").performClick()
        compose.onNodeWithText(label(R.string.media_space_revoke_access)).performClick()
        compose.onNode(hasText(label(R.string.ms_confirm)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { !h.state.value.configured }
        assertEquals(2, h.clears.get())
        compose.onNodeWithText(label(R.string.ms_select_directory)).assertIsDisplayed()
    }
}
