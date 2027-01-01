package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.ui.*
import com.elymbot.core.contract.*
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TaskCenterReadingUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val read = ScheduledTaskToolGrant(ToolInstallationIdentity("community", "test"), "read", "reader")
    private val option = ScheduledReadingOption("community", read, listOf(read.copy(toolId = "mention")))
    private fun label(res: Int) = compose.activity.getString(res)
    private fun tap(res: Int) = compose.onNodeWithText(label(res)).performScrollTo().performClick()
    private fun input(res: Int, text: String) =
        compose.onNodeWithContentDescription(label(res)).performScrollTo().performTextInput(text)

    @Test
    fun readOnlyPlatformHasNoPublicMentionAndNeedsExplicitAppDelivery() {
        var saved: ScheduledTaskReadingPlan? = null
        compose.activityRule.scenario.onActivity { activity ->
            val delegate = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                val service = remember {
                    object : ElymBotUiService by delegate {
                        override fun scheduledTaskMonitorOptions(sessionId: String) = flowOf(emptyList<PlatformMonitorOption>())
                    }
                }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ScheduledTaskEditor(null, false, service, "fixture", {}, readingOption = option.copy(writeGrants = emptyList()),
                        readingKind = ScheduledReadingKind.DELEGATION) { _, plan -> saved = plan }
                }
            }
        }
        compose.onNodeWithText(label(R.string.tc_mention)).assertDoesNotExist()
        input(R.string.tc_tag, "topic")
        compose.onNodeWithText(label(R.string.task_monitor)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.task_condition)).assertDoesNotExist()
        input(R.string.tc_count, "2")
        input(R.string.elym_task_name, "fixture")
        input(R.string.tc_content, "topic")
        compose.onNodeWithText(label(R.string.elym_save)).assertIsNotEnabled()
        tap(R.string.tc_app)
        tap(R.string.elym_save)
        compose.runOnIdle {
            assertEquals(ScheduledReadingDelivery.AppLink, saved?.delivery)
            assertEquals(ScheduledReadingSource.Search("", "topic"), saved?.source)
        }
    }

    @Test
    fun publicMentionRequiresExplicitRecipientAndRealSection() {
        var saved: ScheduledTaskReadingPlan? = null
        compose.activityRule.scenario.onActivity { activity ->
            val delegate = (activity.application as ElymBotApplication).uiService
            activity.setContent {
                val service = remember {
                    object : ElymBotUiService by delegate {
                        override fun scheduledTaskMonitorOptions(sessionId: String) = flowOf(emptyList<PlatformMonitorOption>())
                        override suspend fun scheduledReadingSections(sessionId: String, readGrant: ScheduledTaskToolGrant) =
                            ScheduledReadingSections(listOf("fixture-section"), false)
                    }
                }
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ScheduledTaskEditor(null, false, service, "fixture", {}, readingOption = option,
                        readingKind = ScheduledReadingKind.DELEGATION) { _, plan -> saved = plan }
                }
            }
        }
        tap(R.string.tc_section)
        compose.onNodeWithText(label(R.string.tc_partial)).assertExists()
        compose.onNodeWithText("fixture-section").performScrollTo().performClick()
        input(R.string.tc_count, "3")
        input(R.string.elym_task_name, "fixture")
        input(R.string.tc_content, "topic")
        compose.onNodeWithText(label(R.string.elym_save)).assertIsNotEnabled()
        tap(R.string.tc_mention)
        compose.onNodeWithText(label(R.string.elym_save)).assertIsNotEnabled()
        input(R.string.tc_account, "2345")
        tap(R.string.elym_save)
        compose.runOnIdle {
            assertEquals(ScheduledTaskReadingPlan(ScheduledReadingKind.DELEGATION, read,
                ScheduledReadingSource.Section("fixture-section"), 3,
                ScheduledReadingDelivery.PublicMention("2345", option.writeGrants.single())), saved)
        }
    }
}
