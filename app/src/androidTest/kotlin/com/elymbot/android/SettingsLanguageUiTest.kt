package com.elymbot.android

import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsLanguageUiTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun languageEntrySharesFirstSettingsGroupIsSearchableAndPreservesSettingsAcrossRecreate() {
        val zhSettings = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_settings)
        val zhAppearance = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_appearance)
        val zhMotion = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_motion)
        val zhLanguage = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_language)
        val zhSystem = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_language_system)
        val zhCnEndonym = stringForLocale(Locale.SIMPLIFIED_CHINESE, R.string.elym_language_zh_cn)

        val enSettings = stringForLocale(Locale.ENGLISH, R.string.elym_settings)
        val enAppearance = stringForLocale(Locale.ENGLISH, R.string.elym_appearance)
        val enMotion = stringForLocale(Locale.ENGLISH, R.string.elym_motion)
        val enLanguage = stringForLocale(Locale.ENGLISH, R.string.elym_language)
        val enSystem = stringForLocale(Locale.ENGLISH, R.string.elym_language_system)
        val enEndonym = stringForLocale(Locale.ENGLISH, R.string.elym_language_en)
        val enZhCnEndonym = stringForLocale(Locale.ENGLISH, R.string.elym_language_zh_cn)
        assertEquals(zhCnEndonym, enZhCnEndonym)

        val sysSettings = stringForSystemLocales(R.string.elym_settings)
        val sysLanguage = stringForSystemLocales(R.string.elym_language)
        val sysModeLabel = stringForSystemLocales(R.string.elym_language_system)

        var previousMode: AppLanguageMode? = null
        var restored = false
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                previousMode = readLanguageMode(scenario)

                val initialSettings = activityString(scenario, R.string.elym_settings)
                val initialAppearance = activityString(scenario, R.string.elym_appearance)
                val initialMotion = activityString(scenario, R.string.elym_motion)
                val initialLanguage = activityString(scenario, R.string.elym_language)
                val initialSearch = activityString(scenario, R.string.elym_search)
                val initialCloseSearch = activityString(scenario, R.string.elym_close_search)

                openSettingsTab(initialSettings)

                // Verify Appearance, Motion, and Language appear in order inside the same first group.
                settingsRow(initialAppearance).performScrollTo().assertIsDisplayed()
                val motionNode = settingsRow(initialMotion).performScrollTo().assertIsDisplayed()
                val appearanceBounds = settingsRow(initialAppearance).getUnclippedBoundsInRoot()
                val motionBoundsForAppearance = motionNode.getUnclippedBoundsInRoot()
                assertTrue(motionBoundsForAppearance.top - appearanceBounds.bottom in 0.dp..2.dp)

                val languageNode = settingsRow(initialLanguage).performScrollTo().assertIsDisplayed()
                val motionBoundsForLanguage = settingsRow(initialMotion).getUnclippedBoundsInRoot()
                val languageBounds = languageNode.getUnclippedBoundsInRoot()
                assertTrue(languageBounds.top - motionBoundsForLanguage.bottom in 0.dp..2.dp)

                // Verify Language is searchable through the existing Settings search bar.
                compose.onNodeWithContentDescription(initialSearch).performClick()
                compose.onNode(hasContentDescription(initialSearch) and hasSetTextAction())
                    .performTextInput(initialLanguage)
                settingsRow(initialLanguage).assertIsDisplayed()
                settingsRow(initialAppearance).assertDoesNotExist()
                compose.onNodeWithContentDescription(initialCloseSearch).performClick()
                settingsRow(initialAppearance).performScrollTo().assertIsDisplayed()
                settingsRow(initialLanguage).performScrollTo().assertIsDisplayed()

                // Normalize to Simplified Chinese first so CN -> EN and EN -> CN both exercise real recreate.
                if (readLanguageMode(scenario) != AppLanguageMode.SIMPLIFIED_CHINESE) {
                    settingsRow(initialLanguage).performScrollTo().performClick()
                    languageOption(zhCnEndonym).performScrollTo().performClick()
                    waitUntilSettingsLocalized(zhSettings, zhLanguage, zhCnEndonym)
                }
                assertEquals(AppLanguageMode.SIMPLIFIED_CHINESE, readLanguageMode(scenario))
                settingsRow(zhLanguage, zhCnEndonym).performScrollTo().assertIsDisplayed()
                languageOption(zhCnEndonym).assertDoesNotExist()

                // Selecting the already active mode closes the picker without recreating the Activity.
                val identityBeforeUnchanged = activityIdentity(scenario)
                settingsRow(zhLanguage, zhCnEndonym).performScrollTo().performClick()
                languageOption(zhCnEndonym).performScrollTo().assertIsSelected().performClick()
                compose.waitForIdle()
                languageOption(zhCnEndonym).assertDoesNotExist()
                assertEquals(identityBeforeUnchanged, activityIdentity(scenario))
                assertEquals(AppLanguageMode.SIMPLIFIED_CHINESE, readLanguageMode(scenario))

                // Switch Simplified Chinese -> English and confirm real recreate preserves Settings.
                val cnIdentity = activityIdentity(scenario)
                settingsRow(zhLanguage, zhCnEndonym).performScrollTo().performClick()
                languageOption(zhSystem).performScrollTo().assertIsDisplayed()
                languageOption(zhCnEndonym).performScrollTo().assertIsSelected()
                languageOption(enEndonym).performScrollTo().performClick()

                waitUntilSettingsLocalized(enSettings, enLanguage, enEndonym)
                assertEquals(AppLanguageMode.ENGLISH, readLanguageMode(scenario))
                assertNotEquals(cnIdentity, activityIdentity(scenario))
                languageOption(enEndonym).assertDoesNotExist()
                settingsRow(enAppearance).performScrollTo().assertIsDisplayed()
                settingsRow(enMotion).performScrollTo().assertIsDisplayed()
                settingsRow(enLanguage, enEndonym).performScrollTo().assertIsDisplayed()

                // Switch English -> Simplified Chinese and confirm real recreate preserves Settings.
                val enIdentity = activityIdentity(scenario)
                settingsRow(enLanguage, enEndonym).performScrollTo().performClick()
                languageOption(enSystem).performScrollTo().assertIsDisplayed()
                languageOption(zhCnEndonym).performScrollTo().assertIsDisplayed()
                languageOption(enEndonym).performScrollTo().assertIsSelected()
                languageOption(zhCnEndonym).performScrollTo().performClick()

                waitUntilSettingsLocalized(zhSettings, zhLanguage, zhCnEndonym)
                assertEquals(AppLanguageMode.SIMPLIFIED_CHINESE, readLanguageMode(scenario))
                assertNotEquals(enIdentity, activityIdentity(scenario))
                languageOption(zhCnEndonym).assertDoesNotExist()
                settingsRow(zhAppearance).performScrollTo().assertIsDisplayed()
                settingsRow(zhMotion).performScrollTo().assertIsDisplayed()
                settingsRow(zhLanguage, zhCnEndonym).performScrollTo().assertIsDisplayed()

                // Switch Simplified Chinese -> Follow system and confirm truthful row/picker state.
                settingsRow(zhLanguage, zhCnEndonym).performScrollTo().performClick()
                languageOption(zhSystem).performScrollTo().performClick()

                waitUntilSettingsLocalized(sysSettings, sysLanguage, sysModeLabel)
                assertEquals(AppLanguageMode.SYSTEM, readLanguageMode(scenario))
                languageOption(sysModeLabel).assertDoesNotExist()
                settingsRow(sysLanguage, sysModeLabel).performScrollTo().assertIsDisplayed()
                settingsRow(sysLanguage, sysModeLabel).performClick()
                languageOption(sysModeLabel).performScrollTo().assertIsSelected().performClick()
                compose.waitForIdle()
                languageOption(sysModeLabel).assertDoesNotExist()

                val target = previousMode
                if (target != null) {
                    restoreWithinScenario(scenario, target)
                }
                restored = true
            }
        } finally {
            val target = previousMode
            if (!restored && target != null) {
                restoreInFreshScenario(target)
            }
        }
    }

    @Test
    fun selectedEnglishLanguagePersistsAcrossActivityRelaunch() {
        val enPersona = stringForLocale(Locale.ENGLISH, R.string.elym_persona)
        val enSettings = stringForLocale(Locale.ENGLISH, R.string.elym_settings)
        val enLanguage = stringForLocale(Locale.ENGLISH, R.string.elym_language)
        val enEndonym = stringForLocale(Locale.ENGLISH, R.string.elym_language_en)

        var previousMode: AppLanguageMode? = null
        var restored = false
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                previousMode = readLanguageMode(scenario)
                val initialSettings = activityString(scenario, R.string.elym_settings)
                val initialLanguage = activityString(scenario, R.string.elym_language)
                openSettingsTab(initialSettings)
                if (readLanguageMode(scenario) != AppLanguageMode.ENGLISH) {
                    settingsRow(initialLanguage).performScrollTo().performClick()
                    languageOption(enEndonym).performScrollTo().performClick()
                    waitUntilSettingsLocalized(enSettings, enLanguage, enEndonym)
                }
                assertEquals(AppLanguageMode.ENGLISH, readLanguageMode(scenario))
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitUntilCondition {
                    hasNode(hasText(enPersona) and isHeading())
                }
                assertEquals(AppLanguageMode.ENGLISH, readLanguageMode(scenario))
                openSettingsTab(enSettings)
                settingsRow(enLanguage, enEndonym).performScrollTo().assertIsDisplayed()

                val target = previousMode
                if (target != null) {
                    restoreWithinScenario(scenario, target)
                }
                restored = true
            }
        } finally {
            val target = previousMode
            if (!restored && target != null) {
                restoreInFreshScenario(target)
            }
        }
    }

    private fun openSettingsTab(settingsTitle: String) {
        val tabMatcher = hasText(settingsTitle) and hasClickAction()
        waitUntilCondition { hasNode(tabMatcher) }
        compose.onNode(tabMatcher).performClick()
        val headingMatcher = hasText(settingsTitle) and isHeading()
        waitUntilCondition { hasNode(headingMatcher) }
        compose.onNode(headingMatcher).assertIsDisplayed()
    }

    private fun waitUntilSettingsLocalized(
        expectedSettingsTitle: String,
        expectedLanguageTitle: String,
        expectedValueLabel: String,
    ) {
        val headingMatcher = hasText(expectedSettingsTitle) and isHeading()
        val rowMatcher = settingsRowMatcher(expectedLanguageTitle, expectedValueLabel)
        waitUntilCondition {
            hasNode(headingMatcher) && hasNode(rowMatcher)
        }
        compose.onNode(headingMatcher).assertIsDisplayed()
    }

    private fun settingsRow(title: String, valueLabel: String? = null) =
        compose.onNode(settingsRowMatcher(title, valueLabel))

    private fun settingsRowMatcher(title: String, valueLabel: String? = null): SemanticsMatcher {
        val base = hasText(title) and hasClickAction() and !hasSetTextAction()
        return if (valueLabel == null) base else base and hasText(valueLabel)
    }

    private fun languageOption(label: String) =
        compose.onNode(hasText(label) and isSelectable())

    private fun isHeading(): SemanticsMatcher =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun hasNode(matcher: SemanticsMatcher): Boolean = try {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    } catch (_: IllegalStateException) {
        false
    }

    private fun waitUntilCondition(timeoutMillis: Long = 10_000L, condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis) {
            try {
                condition()
            } catch (_: IllegalStateException) {
                false
            }
        }
    }

    private fun readLanguageMode(scenario: ActivityScenario<MainActivity>): AppLanguageMode {
        var mode = AppLanguageMode.SYSTEM
        scenario.onActivity {
            mode = currentAppLanguageMode()
        }
        return mode
    }

    private fun activityIdentity(scenario: ActivityScenario<MainActivity>): Int {
        var identity = 0
        scenario.onActivity { activity ->
            identity = System.identityHashCode(activity)
        }
        return identity
    }

    private fun activityString(scenario: ActivityScenario<MainActivity>, @StringRes resId: Int): String {
        var value = ""
        scenario.onActivity { activity ->
            value = activity.getString(resId)
        }
        return value
    }

    private fun restoreWithinScenario(scenario: ActivityScenario<MainActivity>, target: AppLanguageMode) {
        if (readLanguageMode(scenario) == target) return
        scenario.onActivity {
            if (currentAppLanguageMode() != target) {
                setAppLanguageMode(target)
            }
        }
        waitUntilCondition {
            readLanguageMode(scenario) == target
        }
    }

    private fun restoreInFreshScenario(target: AppLanguageMode) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            restoreWithinScenario(scenario, target)
        }
    }

    private fun stringForSystemLocales(@StringRes resId: Int): String {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply {
            setLocales(Resources.getSystem().configuration.locales)
        }
        return base.createConfigurationContext(config).getString(resId)
    }

    private fun stringForLocale(locale: Locale, @StringRes resId: Int): String {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList(locale))
        }
        return base.createConfigurationContext(config).getString(resId)
    }
}
