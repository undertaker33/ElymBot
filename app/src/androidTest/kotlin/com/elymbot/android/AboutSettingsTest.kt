package com.elymbot.android

import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.formatFullVersionLabel
import com.elymbot.android.ui.shortDisplayVersion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Suppress("DEPRECATION")
    fun searchableAboutShowsInstalledVersionAndBothBackActionsReturnToSettings() {
        val activity = compose.activity
        val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
        val version = checkNotNull(packageInfo.versionName)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }
        val settings = hasText(activity.getString(R.string.elym_settings))
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val about = hasText(activity.getString(R.string.elym_about))
        val search = activity.getString(R.string.elym_search)
        val searchField = compose.onNode(hasContentDescription(search) and hasSetTextAction())
        val aboutMatcher = about and hasClickAction() and !hasSetTextAction()
        val aboutEntry = compose.onNode(aboutMatcher)

        compose.onNode(settings and hasClickAction()).performClick()
        compose.onNodeWithContentDescription(search).performClick()
        searchField.performTextInput(activity.getString(R.string.elym_about))
        aboutEntry.assertIsDisplayed().performClick()
        compose.onNode(about and heading).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.app_name)).assertIsDisplayed()
        val versionLabel = activity.getString(R.string.elym_about_version, shortDisplayVersion(version))
        val fullVersionLabel = formatFullVersionLabel(
            versionName = version,
            versionCode = versionCode,
            releaseChannel = BuildConfig.RELEASE_CHANNEL,
            isDebug = BuildConfig.DEBUG,
        )
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(versionLabel)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(versionLabel).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.elym_about_version_number)).assertIsDisplayed()
        val fullVersion = compose.onNodeWithText(fullVersionLabel)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(fullVersionLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(activity.getString(R.string.elym_about_mit)).assertIsDisplayed()
        fullVersion.performScrollTo().assertIsDisplayed()

        compose.onNodeWithContentDescription(activity.getString(R.string.elym_back)).performClick()
        compose.onNode(settings and heading).assertIsDisplayed()
        searchField.assertDoesNotExist()
        val settingsScrollContainer = compose.onNode(hasScrollAction() and hasAnyDescendant(aboutMatcher))
        val maximumScrollOffset = settingsScrollContainer.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
        settingsScrollContainer
            .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
                scrollBy(0f, 4096f)
            }
        compose.waitForIdle()
        val finalScrollPosition = settingsScrollContainer.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(maximumScrollOffset, finalScrollPosition, 1f)
        aboutEntry.assertIsDisplayed().performTouchInput { click() }
        compose.onNode(about and heading).assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNode(about and heading).assertDoesNotExist()
        settingsScrollContainer.assertIsDisplayed()
        settingsScrollContainer
            .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
                scrollBy(0f, -4096f)
            }
        compose.waitForIdle()
        val topScrollPosition = settingsScrollContainer.fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(0f, topScrollPosition, 1f)
        compose.onNode(settings and heading).assertIsDisplayed()
    }
}
