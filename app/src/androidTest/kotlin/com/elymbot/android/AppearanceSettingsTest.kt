package com.elymbot.android

import android.content.res.Configuration
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.AppearancePreferences
import com.elymbot.android.data.MotionMode
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.Sheet
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceSettingsTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun appearanceChangesSystemBarContrastAndSurvivesRelaunch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = AppearancePreferences(context)
        val previousMode = preferences.read()
        preferences.write(AppearanceMode.SYSTEM)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAppearance()
                appearanceOption(R.string.elym_appearance_system).assertIsSelected()
                assertSystemBarAppearance(scenario, AppearanceMode.SYSTEM)

                appearanceOption(R.string.elym_appearance_dark).performClick().assertIsSelected()
                assertSystemBarAppearance(scenario, AppearanceMode.DARK)
                appearanceOption(R.string.elym_appearance_light).performClick().assertIsSelected()
                assertSystemBarAppearance(scenario, AppearanceMode.LIGHT)
                appearanceOption(R.string.elym_appearance_dark).performClick().assertIsSelected()
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAppearance()
                appearanceOption(R.string.elym_appearance_dark).assertIsSelected()
                assertSystemBarAppearance(scenario, AppearanceMode.DARK)
                appearanceOption(R.string.elym_appearance_system).performClick().assertIsSelected()
                assertSystemBarAppearance(scenario, AppearanceMode.SYSTEM)
            }
        } finally {
            preferences.write(previousMode)
        }
    }

    @Test
    fun motionSettingShowsOnlyTwoOptionsAndSurvivesRelaunch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = AppearancePreferences(context)
        val previous = preferences.readMotionMode()
        preferences.writeMotionMode(MotionMode.STANDARD)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNode(hasText(label(R.string.elym_settings)) and hasClickAction()).performClick()
                compose.onNode(hasText(label(R.string.elym_motion)) and hasClickAction()).performClick()
                appearanceOption(R.string.elym_motion_standard).assertIsSelected()
                appearanceOption(R.string.elym_motion_reduced).performClick().assertIsSelected()
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNode(hasText(label(R.string.elym_settings)) and hasClickAction()).performClick()
                compose.onNode(hasText(label(R.string.elym_motion)) and hasClickAction()).performClick()
                appearanceOption(R.string.elym_motion_reduced).assertIsSelected()
                appearanceOption(R.string.elym_motion_standard).performClick().assertIsSelected()
            }
        } finally {
            preferences.writeMotionMode(previous)
        }
    }

    @Test
    fun reducedMotionSheetOpensAtItsExpandedPosition() {
        val title = "Reduced motion sheet"
        val open = mutableStateOf(false)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        if (open.value) Sheet(title, { open.value = false }) { Text("Sheet content") }
                    }
                }
            }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            try {
                compose.runOnIdle { open.value = true }
                compose.mainClock.advanceTimeBy(64)
                val heading = compose.onNodeWithText(title)
                val initialTop = heading.getUnclippedBoundsInRoot().top
                compose.mainClock.advanceTimeBy(1_000)
                assertEquals(initialTop, heading.getUnclippedBoundsInRoot().top)
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test
    fun reducedMotionSheetDismissesOnBackWithoutAnimationFrames() {
        val title = "Reduced motion sheet"
        val open = mutableStateOf(true)
        val dialogBack = AtomicReference<OnBackPressedDispatcher>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        if (open.value) Sheet(title, { open.value = false }) {
                            val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
                            SideEffect { dialogBack.set(owner.onBackPressedDispatcher) }
                            Text("Sheet content")
                        }
                    }
                }
            }
            compose.onNodeWithText(title).assertExists()
            compose.mainClock.autoAdvance = false
            try {
                compose.runOnIdle {
                    dialogBack.get().onBackPressed()
                    assertFalse(open.value)
                }
                compose.mainClock.advanceTimeByFrame()
                compose.onNodeWithText(title).assertDoesNotExist()
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    private fun openAppearance() {
        compose.onNode(hasText(label(R.string.elym_settings)) and hasClickAction()).performClick()
        compose.onNode(hasText(label(R.string.elym_appearance)) and hasClickAction()).performClick()
    }

    private fun appearanceOption(resource: Int) = compose.onNode(
        hasText(label(resource)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected),
    )

    private fun label(resource: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(resource)

    private fun assertSystemBarAppearance(scenario: ActivityScenario<MainActivity>, mode: AppearanceMode) {
        scenario.onActivity { activity ->
            val nightMode = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val light = when (mode) {
                AppearanceMode.SYSTEM -> nightMode != Configuration.UI_MODE_NIGHT_YES
                AppearanceMode.LIGHT -> true
                AppearanceMode.DARK -> false
            }
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            assertEquals(light, controller.isAppearanceLightStatusBars)
            assertEquals(light, controller.isAppearanceLightNavigationBars)
        }
    }
}
